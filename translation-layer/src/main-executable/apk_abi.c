/* PackageManager's choice of an app's ABI (frameworks/base/core/jni/com_android_internal_content_NativeLibraryHelper.cpp
 * findSupportedAbi, androidfw ApkParsing.cpp ValidLibraryPathLastSlash), on the APK's zip central directory, so it
 * is known before the runtime starts (whether the native bridge is needed at all). */

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "apk_abi.h"

static uint16_t le16(const uint8_t *p) { return p[0] | p[1] << 8; }
static uint32_t le32(const uint8_t *p) { return le16(p) | (uint32_t)le16(p + 2) << 16; }
static uint64_t le64(const uint8_t *p) { return le32(p) | (uint64_t)le32(p + 4) << 32; }

/* lib/<abi>/<file>: "lib/", one directory, a file name that is not empty or a path step (ApkParsing.cpp) */
static int library_abi(const char *name, size_t len, const char **abi, size_t *abi_len)
{
	static const size_t min_length = 4 + 2 + 3 + 1 + 3; /* APK_LIB, "x/", "lib", "x", ".so" */
	if (len < min_length || strncmp(name, "lib/", 4))
		return 0;
	const char *slash = memchr(name + 4, '/', len - 4);
	if (!slash || memchr(slash + 1, '/', name + len - slash - 1))
		return 0;
	size_t file_len = name + len - slash - 1;
	if (!file_len || (file_len == 1 && slash[1] == '.') || (file_len == 2 && !strncmp(slash + 1, "..", 2)))
		return 0;
	*abi = name + 4;
	*abi_len = slash - *abi;
	return 1;
}

/* the APK's zip central directory (to be freed), NULL if it cannot be read */
static uint8_t *read_central_directory(const char *path, uint64_t *cd_size_out)
{
	FILE *f = fopen(path, "rb");
	if (!f)
		return NULL;
	uint8_t *buf = NULL, *ret = NULL;
	if (fseeko(f, 0, SEEK_END))
		goto out;
	off_t size = ftello(f);
	size_t tail = size < 65536 + 22 ? (size_t)size : 65536 + 22;
	buf = malloc(tail);
	if (!buf || fseeko(f, size - tail, SEEK_SET) || fread(buf, 1, tail, f) != tail)
		goto out;
	/* end of central directory record, searched backwards (a comment may follow it) */
	ssize_t eocd = -1;
	for (ssize_t i = (ssize_t)tail - 22; i >= 0; i--) {
		if (le32(buf + i) == 0x06054b50) {
			eocd = i;
			break;
		}
	}
	if (eocd < 0)
		goto out;
	uint64_t cd_size = le32(buf + eocd + 12), cd_offset = le32(buf + eocd + 16);
	if ((cd_offset == 0xffffffff || cd_size == 0xffffffff) && eocd >= 20 && le32(buf + eocd - 20) == 0x07064b50) {
		uint8_t z64[56];
		if (fseeko(f, (off_t)le64(buf + eocd - 20 + 8), SEEK_SET) || fread(z64, 1, sizeof(z64), f) != sizeof(z64) || le32(z64) != 0x06064b50)
			goto out;
		cd_size = le64(z64 + 40);
		cd_offset = le64(z64 + 48);
	}
	if (cd_offset > (uint64_t)size || cd_size > (uint64_t)size - cd_offset)
		goto out;
	free(buf);
	buf = malloc(cd_size ? cd_size : 1);
	if (!buf || fseeko(f, (off_t)cd_offset, SEEK_SET) || fread(buf, 1, cd_size, f) != cd_size)
		goto out;
	ret = buf;
	buf = NULL;
	*cd_size_out = cd_size;
out:
	free(buf);
	fclose(f);
	return ret;
}

/* the name of the entry at *pos, which goes on to the next one; NULL at the end */
static const char *next_entry(const uint8_t *cd, uint64_t cd_size, uint64_t *pos, uint16_t *name_len)
{
	const uint8_t *p = cd + *pos;
	if (*pos + 46 > cd_size || le32(p) != 0x02014b50 || *pos + 46 + le16(p + 28) > cd_size)
		return NULL;
	*name_len = le16(p + 28);
	*pos += 46 + *name_len + le16(p + 30) + le16(p + 32);
	return (const char *)p + 46;
}

/* the best (lowest) index among `abis` that this APK has libraries for, or `best` if none is better */
static int scan_apk(const char *path, const char *const *abis, int n_abis, int best)
{
	uint64_t cd_size, pos = 0;
	uint8_t *cd = read_central_directory(path, &cd_size);
	if (!cd)
		return -2;
	const char *name, *abi;
	uint16_t name_len;
	size_t abi_len;
	while ((name = next_entry(cd, cd_size, &pos, &name_len))) {
		if (!library_abi(name, name_len, &abi, &abi_len))
			continue;
		for (int i = 0; i < n_abis && (best < 0 || i < best); i++) {
			if (strlen(abis[i]) == abi_len && !strncmp(abi, abis[i], abi_len))
				best = i;
		}
	}
	free(cd);
	return best;
}

int apk_has_file(const char *apk_paths, const char *file)
{
	int found = 0;
	char *paths = strdup(apk_paths), *save = NULL;
	for (char *path = strtok_r(paths, ":", &save); path && !found; path = strtok_r(NULL, ":", &save)) {
		uint64_t cd_size, pos = 0;
		uint8_t *cd = read_central_directory(path, &cd_size);
		const char *name;
		uint16_t name_len;
		while (cd && !found && (name = next_entry(cd, cd_size, &pos, &name_len)))
			found = strlen(file) == name_len && !memcmp(name, file, name_len);
		free(cd);
	}
	free(paths);
	return found;
}

int apk_find_supported_abi(const char *apk_paths, const char *const *abis, int n_abis)
{
	int best = -1;
	char *paths = strdup(apk_paths), *save = NULL;
	for (char *path = strtok_r(paths, ":", &save); path; path = strtok_r(NULL, ":", &save)) {
		int r = scan_apk(path, abis, n_abis, best);
		if (r == -2) {
			best = -2;
			break;
		}
		best = r;
	}
	free(paths);
	return best;
}

/* Whether the app's native code for abi lacks most of the libraries that it has for other: APKs hold such a rest when
 * one of the app's dependencies ships more ABIs than the app itself was built for (Flutter apps with package:jni). A
 * Flutter app without the Flutter engine is one however many of them there are. */
int apk_abi_is_rest(const char *apk_paths, const char *abi, const char *other)
{
	int missing = 0, total = 0, engine_missing = 0;
	char *paths = strdup(apk_paths), *save = NULL;
	for (char *path = strtok_r(paths, ":", &save); path; path = strtok_r(NULL, ":", &save)) {
		uint64_t cd_size, pos = 0;
		uint8_t *cd = read_central_directory(path, &cd_size);
		char prefix[64], file[512];
		size_t prefix_len = snprintf(prefix, sizeof(prefix), "lib/%s/", other);
		const char *name;
		uint16_t name_len;
		while (cd && (name = next_entry(cd, cd_size, &pos, &name_len))) {
			if (name_len < prefix_len + 3 || memcmp(name, prefix, prefix_len) || memcmp(name + name_len - 3, ".so", 3))
				continue;
			if (snprintf(file, sizeof(file), "lib/%s/%.*s", abi, (int)(name_len - prefix_len), name + prefix_len) >= (int)sizeof(file))
				continue;
			total++;
			int lacks = !apk_has_file(apk_paths, file);
			missing += lacks;
			engine_missing |= lacks && !strcmp(strrchr(file, '/'), "/libflutter.so");
		}
		free(cd);
	}
	free(paths);
	return engine_missing || missing * 2 > total;
}
