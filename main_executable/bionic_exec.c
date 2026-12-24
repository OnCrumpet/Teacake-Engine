/*
 * bionic_exec FILE ARGV0 [ARGUMENT...]: runs a program for Android (see linker/exec.c) in this process: loads it
 * with the shim linker, then starts it as the kernel would.
 */
#include <alloca.h>
#include <elf.h>
#include <fcntl.h>
#include <libgen.h>
#include <link.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "../linker/dlfcn.h"

int bionic_dl_iterate_phdr(int (*cb)(struct dl_phdr_info *info, size_t size, void *data), void *data);

extern char **environ;

struct search {
	const char *name;
	uintptr_t base;
};

static int find_base(struct dl_phdr_info *info, size_t size, void *data)
{
	struct search *search = data;
	const char *name = info->dlpi_name ? strrchr(info->dlpi_name, '/') : NULL;
	if (info->dlpi_name && !strcmp(name ? name + 1 : info->dlpi_name, search->name)) {
		search->base = info->dlpi_addr;
		return 1;
	}
	return 0;
}

int main(int argc, char **argv)
{
	if (argc < 3) {
		fprintf(stderr, "usage: bionic_exec FILE ARGV0 [ARGUMENT...]\n");
		return 1;
	}
	/* what the kernel left behind the arguments: the environment, then the auxiliary vector; setenv() moves the first */
	char **end = argv + argc + 1;
	while (*end++)
		;
	const char *file = argv[1];
	ElfW(Ehdr) header;
	int fd = open(file, O_RDONLY | O_CLOEXEC);
	if (fd < 0 || read(fd, &header, sizeof(header)) != sizeof(header)) {
		perror(file);
		return 126;
	}
	close(fd);

	/* the program sees the variable that it was given */
	const char *library_path = getenv("BIONIC_LD_LIBRARY_PATH");
	if (library_path) {
		setenv("LD_LIBRARY_PATH", library_path, 1);
		unsetenv("BIONIC_LD_LIBRARY_PATH");
	}
	const char *preload = getenv("BIONIC_LD_PRELOAD");
	if (preload) {
		setenv("LD_PRELOAD", preload, 1);
		unsetenv("BIONIC_LD_PRELOAD");
	}
	/* AOSP finds the libraries next to it with an rpath of $ORIGIN or LD_LIBRARY_PATH; here also without */
	char *path = realpath(file, NULL);
	char *folder = dirname(strdup(path));
	char *paths = malloc((library_path ? strlen(library_path) : 0) + strlen(folder) + 2);
	sprintf(paths, "%s%s%s", library_path ? library_path : "", library_path ? ":" : "", folder);
	dl_parse_library_path(paths, ":");

	if (!bionic_dlopen(path, 0)) {
		fprintf(stderr, "bionic_exec: %s: %s\n", file, bionic_dlerror());
		return 126;
	}
	struct search search = {.name = basename(strdup(path))};
	bionic_dl_iterate_phdr(find_base, &search);
	if (!search.base) {
		fprintf(stderr, "bionic_exec: %s: not found after loading it\n", file);
		return 126;
	}
	uintptr_t entry = search.base + header.e_entry;

#ifdef __GLIBC__
	/* Programs with gnulib (coreutils) look into bionic's FILE for the characters they have read ahead of stdin, and
	 * follow the pointer to its extension there. That is _IO_save_end in glibc's, which it uses only while characters
	 * are pushed back; no extension reads as no such characters. */
	static long no_extension[16];
	stdin->_IO_save_end = (char *)no_extension;
#endif

	/* what the kernel leaves at the stack pointer: argc, argv, envp and the auxiliary vector */
	int envc = 0, auxc = 0;
	while (environ[envc])
		envc++;
	ElfW(auxv_t) *auxv = (ElfW(auxv_t) *)end;
	while (auxv[auxc].a_type != AT_NULL)
		auxc++;
	size_t size = (1 + (argc - 2) + 1 + envc + 1) * sizeof(uintptr_t) + (auxc + 1) * sizeof(*auxv);
	uintptr_t *stack = (uintptr_t *)(((uintptr_t)alloca(size + 32) + 15) & ~(uintptr_t)15);
	uintptr_t *top = stack;
	*top++ = argc - 2;
	memcpy(top, argv + 2, (argc - 1) * sizeof(char *));
	top += argc - 1;
	memcpy(top, environ, (envc + 1) * sizeof(char *));
	environ = (char **)top;
	top += envc + 1;
	memcpy(top, auxv, (auxc + 1) * sizeof(*auxv));
	for (ElfW(auxv_t) *a = (ElfW(auxv_t) *)top; a->a_type != AT_NULL; a++) {
		if (a->a_type == AT_ENTRY)
			a->a_un.a_val = entry;
		else if (a->a_type == AT_EXECFN)
			a->a_un.a_val = (uintptr_t)file;
	}

#if defined(__x86_64__)
	__asm__ volatile("mov %0, %%rsp; xor %%ebp, %%ebp; xor %%edx, %%edx; jmp *%1" :: "r"(stack), "r"(entry) : "rdx", "memory");
#elif defined(__aarch64__)
	__asm__ volatile("mov sp, %0; mov x29, xzr; mov x30, xzr; mov x0, xzr; br %1" :: "r"(stack), "r"(entry) : "x0", "x30", "memory");
#elif defined(__i386__)
	__asm__ volatile("mov %0, %%esp; xor %%ebp, %%ebp; xor %%edx, %%edx; jmp *%1" :: "r"(stack), "r"(entry) : "edx", "memory");
#elif defined(__arm__)
	__asm__ volatile("mov sp, %0; mov lr, #0; mov r0, #0; bx %1" :: "r"(stack), "r"(entry) : "r0", "lr", "memory");
#endif
	__builtin_unreachable();
}
