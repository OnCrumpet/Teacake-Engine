#define _GNU_SOURCE
#include <assert.h>
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

#define OPEN_NEEDS_MODE(flags) ((flags & O_CREAT) || (flags & O_TMPFILE))

/* nop */
static bool apply_path_overrides(char **path) {
	return false;
}

typedef bool (apply_path_overrides_func_type)(char **);
static apply_path_overrides_func_type *apply_path_overrides_func = apply_path_overrides;

/* call this to set an overrides function */
void libc_bio_set_apply_path_overrides_func(apply_path_overrides_func_type *func)
{
	apply_path_overrides_func = func;
}

/* The hardware address of the router tells where the user is; since Android 10 no app reads it. */
static bool hidden(const char *path)
{
	return path && (!strcmp(path, "/proc/net/arp") || !strcmp(path, "/proc/self/net/arp"));
}

/* open and fopen overrides */
int bionic_open(char *path, int oflag, ...)
{
	int fd;
	int mode;

	if (hidden(path)) {
		errno = EACCES;
		return -1;
	}
	bool free_path = (*apply_path_overrides_func)(&path);

	// Hide TracerPid from /proc/self/status for hideous apps that check for debugger.
	// Note, since /proc/self/status doesn't get updated anymore, this may break some stuff.
	// XXX: Turn this ON/OFF with env var maybe?
	if (!strcmp(path, "/proc/self/status")) {
		static FILE *faked = NULL;

		if (!faked) {
			static char status[4096];

			{
				FILE *f = fopen(path, "rb");
				assert(f && "/proc/self/status failed to open :/");
				const size_t ret = fread(status, 1, sizeof(status), f);
				assert(ret <= sizeof(status) && "/proc/self/status doesn't fit in 4096 bytes :/");
				fclose(f);
			}

			for (char *s, *e; (s = strstr(status, "TracerPid:\t"));) {
				for (e = s; (size_t)(e - status) < sizeof(status) && *e && *e != '\n'; ++e)
					;
				memmove(s, e, sizeof(status) - (e - status));
				break;
			}

			faked = fmemopen(status, sizeof(status), "rb");
			assert(faked && "fmemopen failed :/");
		}

		return fileno(faked);
	}

	if(OPEN_NEEDS_MODE(oflag)) {
		va_list arg;
		va_start(arg, oflag);
		mode = va_arg(arg, int);
		va_end(arg);

		fd = open(path, oflag, mode);
	} else {
		fd = open(path, oflag);
	}

	if(free_path)
		free(path);

	return fd;
}

FILE *bionic_fopen(char *path, const char *restrict mode)
{
	FILE *file;
	if (hidden(path)) {
		errno = EACCES;
		return NULL;
	}
	bool free_path = (*apply_path_overrides_func)(&path);

	file = fopen(path, mode);
	if(free_path)
		free(path);
	return file;
}

#ifdef __x86_64__
/* /proc/self/auxv as a program for arm64 has to see it. Go's runtime takes the processor's features from it, and the
 * bits of an x86 AT_HWCAP mean others on arm64 (FXSR is DIT, whose register Digitalis does not know: SIGILL). */
static int open_arm64_auxv(int oflag)
{
	/* what Digitalis tells its guest linker: fp asimd aes pmull sha1 sha2 crc32 atomics cpuid */
	const uint64_t hwcap = 1 << 0 | 1 << 1 | 1 << 3 | 1 << 4 | 1 << 5 | 1 << 6 | 1 << 7 | 1 << 8 | 1 << 11;
	Elf64_auxv_t auxv[64];
	int host = open("/proc/self/auxv", O_RDONLY | O_CLOEXEC);
	if (host < 0)
		return -1;
	ssize_t size = read(host, auxv, sizeof(auxv));
	close(host);
	if (size < 0)
		return -1;
	size_t n = 0;
	for (size_t i = 0; i < size / sizeof(*auxv); i++) {
		switch (auxv[i].a_type) {
			case AT_HWCAP2:
			case AT_PLATFORM:
			case AT_SYSINFO_EHDR: /* the functions of the kernel, in x86 code */
				continue;
			case AT_HWCAP:
				auxv[i].a_un.a_val = hwcap;
		}
		auxv[n++] = auxv[i];
	}
	int fd = memfd_create("arm64 auxv", oflag & O_CLOEXEC ? MFD_CLOEXEC : 0);
	if (fd < 0)
		return -1;
	if (write(fd, auxv, n * sizeof(*auxv)) < 0 || lseek(fd, 0, SEEK_SET) < 0) {
		close(fd);
		return -1;
	}
	return fd;
}
#endif

int bionic_openat(int dir, const char *path, int oflag, ...)
{
#ifdef __x86_64__
	/* of the libraries for x86_64 only Digitalis reads it with openat(), for the arm64 ones */
	if (path && !strcmp(path, "/proc/self/auxv") && (oflag & O_ACCMODE) == O_RDONLY)
		return open_arm64_auxv(oflag);
#endif
	if (hidden(path)) {
		errno = EACCES;
		return -1;
	}
	mode_t mode = 0;
	if (OPEN_NEEDS_MODE(oflag)) {
		va_list arg;
		va_start(arg, oflag);
		mode = va_arg(arg, int);
		va_end(arg);
	}
	return openat(dir, path, oflag, mode);
}
