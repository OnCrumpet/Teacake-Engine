/* Os.setenv() for the code the native bridge runs: its C library (the bridge's arm64/libc.so) has an environment of
 * its own, taken when it starts. On Android the app has one C library, and what its Java code sets is what its
 * native code finds with getenv(). So setenv() and unsetenv() of this process change the bridged environment too. */

#ifndef _GNU_SOURCE
	#define _GNU_SOURCE
#endif
#include <dlfcn.h>
#include <elf.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <glib.h>
#include <jni.h>

#include "../api-impl-jni/util.h"
#include "bridge_environ.h"

#define BRIDGED_LIBC "/arm64/libc.so"

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static char ***bridged_environ; // the variable `environ` of the bridged C library

/* the value of the symbol `environ` in the library's file, 0 if it has none */
static uintptr_t environ_symbol(const char *path)
{
	int fd = open(path, O_RDONLY | O_CLOEXEC);
	struct stat st;
	uintptr_t value = 0;
	if (fd < 0)
		return 0;
	if (fstat(fd, &st) || st.st_size < (off_t)sizeof(Elf64_Ehdr)) {
		close(fd);
		return 0;
	}
	size_t size = st.st_size;
	const char *file = mmap(NULL, size, PROT_READ, MAP_PRIVATE, fd, 0);
	close(fd);
	if (file == MAP_FAILED)
		return 0;
	const Elf64_Ehdr *header = (const Elf64_Ehdr *)file;
	if (!memcmp(header->e_ident, ELFMAG, SELFMAG) && header->e_shoff + header->e_shnum * sizeof(Elf64_Shdr) <= size) {
		const Elf64_Shdr *section = (const Elf64_Shdr *)(file + header->e_shoff);
		for (int i = 0; i < header->e_shnum && !value; i++) {
			if (section[i].sh_type != SHT_DYNSYM || section[i].sh_link >= header->e_shnum)
				continue;
			const Elf64_Shdr *names = &section[section[i].sh_link];
			if (section[i].sh_offset + section[i].sh_size > size || names->sh_offset + names->sh_size > size)
				break;
			const Elf64_Sym *symbol = (const Elf64_Sym *)(file + section[i].sh_offset);
			for (size_t n = section[i].sh_size / sizeof(*symbol); n--; symbol++) {
				if (symbol->st_shndx != SHN_UNDEF && symbol->st_name + sizeof("environ") <= names->sh_size
				    && !strcmp(file + names->sh_offset + symbol->st_name, "environ")) {
					value = symbol->st_value;
					break;
				}
			}
		}
	}
	munmap((void *)file, size);
	return value;
}

static void bridge_setenv(const char *name, const char *value);

/* What the bridged code finds as bionic_getenv() tells it native code of this processor; the host's libraries (ART
 * looks for its files in ANDROID_ROOT) do not. Chromium's page processes look for the fonts in ANDROID_ROOT. */
static void set_android_environ(void)
{
	bridge_setenv("ANDROID_ROOT", "/system");
	/* Android sets no HOME, and code looks up its user instead, which bionic only knows below 1080 and as an app's */
	uid_t uid = getuid();
	if (uid < 1080 || (uid >= 10000 && uid < 20000)) {
		bridge_setenv("HOME", NULL);
	} else {
		// a folder it can write: Kodi keeps its files there, as it replaces only a HOME that is not set
		char *data_dir = get_app_data_dir();
		bridge_setenv("HOME", data_dir);
		g_free(data_dir);
	}
}

void bridge_environ_init(void)
{
	FILE *maps = fopen("/proc/self/maps", "re");
	char line[4096 + 128];
	if (!maps)
		return;
	while (fgets(line, sizeof(line), maps)) {
		unsigned long start, offset;
		int path = 0;
		line[strcspn(line, "\n")] = '\0';
		if (sscanf(line, "%lx-%*x %*s %lx %*s %*s %n", &start, &offset, &path) != 2 || !path || offset)
			continue;
		size_t length = strlen(line);
		if (length < strlen(BRIDGED_LIBC) || strcmp(line + length - strlen(BRIDGED_LIBC), BRIDGED_LIBC))
			continue;
		uintptr_t symbol = environ_symbol(line + path); // the library's first segment starts at address 0
		if (symbol) {
			pthread_mutex_lock(&lock);
			bridged_environ = (char ***)(start + symbol);
			pthread_mutex_unlock(&lock);
		}
		break;
	}
	fclose(maps);
	if (bridged_environ)
		set_android_environ();
}

/* value NULL: remove the variable. What is replaced is not freed: the bridged code may still read it. */
static void bridge_setenv(const char *name, const char *value)
{
	pthread_mutex_lock(&lock);
	char **old = bridged_environ ? *bridged_environ : NULL;
	if (old) {
		size_t count = 0, length = strlen(name), kept = 0;
		while (old[count])
			count++;
		char **new = calloc(count + 2, sizeof(*new));
		char *entry = NULL;
		if (value && asprintf(&entry, "%s=%s", name, value) < 0)
			entry = NULL;
		if (new && (entry || !value)) {
			for (size_t i = 0; i < count; i++) {
				if (strncmp(old[i], name, length) || old[i][length] != '=')
					new[kept++] = old[i];
			}
			new[kept] = entry;
			__atomic_store_n(bridged_environ, new, __ATOMIC_RELEASE);
		} else {
			free(new);
			free(entry);
		}
	}
	pthread_mutex_unlock(&lock);
}

/* instead of the C library's, for everything in this process */
__attribute__((visibility("default"))) int setenv(const char *name, const char *value, int overwrite)
{
	static int (*libc_setenv)(const char *, const char *, int);
	if (!libc_setenv)
		libc_setenv = dlsym(RTLD_NEXT, "setenv");
	int ret = libc_setenv(name, value, overwrite);
	if (!ret && bridged_environ)
		bridge_setenv(name, getenv(name));
	return ret;
}

__attribute__((visibility("default"))) int unsetenv(const char *name)
{
	static int (*libc_unsetenv)(const char *);
	if (!libc_unsetenv)
		libc_unsetenv = dlsym(RTLD_NEXT, "unsetenv");
	int ret = libc_unsetenv(name);
	if (!ret && bridged_environ)
		bridge_setenv(name, NULL);
	return ret;
}
