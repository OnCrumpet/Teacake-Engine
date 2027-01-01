/*
 * bionic_exec FILE ARGV0 [ARGUMENT...]: runs a program for Android (see linker/exec.c) in this process: loads it
 * with the shim linker, then starts it as the kernel would. One for arm64 on x86_64 is run by Berberis.
 */
#include <alloca.h>
#include <dlfcn.h>
#include <elf.h>
#include <fcntl.h>
#include <libgen.h>
#include <limits.h>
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

#if defined(__x86_64__)
/* Runs a program for arm64 with Berberis (Digitalis), as its berberis_program_runner does. */
static int run_arm64(const char *file, int argc, char **argv)
{
	char path[PATH_MAX], linker[PATH_MAX], vdso[PATH_MAX], *root = getenv("BERBERIS_SYSTEM_ROOT");
	/* this is <prefix>/bin/bionic_exec */
	ssize_t n = readlink("/proc/self/exe", path, sizeof(path) - 1);
	path[n > 0 ? n : 0] = 0;
	const char *prefix = strdup(dirname(dirname(path)));
	if (!root) { /* the app started it with an environment of its own */
		root = malloc(strlen(prefix) + sizeof("/lib/digitalis"));
		sprintf(root, "%s/lib/digitalis", prefix);
		setenv("BERBERIS_SYSTEM_ROOT", root, 1);
	}
	/* see native_bridge_environment() in ATL's main.c */
	setenv("BERBERIS_FLAGS", "glibc-host-thread-id-handoff", 0);

	/* The guest linker looks for its libraries in /system/lib64 when the program lies in none of the folders that its
	 * configuration names; so they come from LD_LIBRARY_PATH, behind the program's own and those next to it. Berberis hides the linker's
	 * variables from the guest, and takes BERBERIS_GUEST_... in their place. */
	const char *library_path = getenv("LD_LIBRARY_PATH");
	char *program = realpath(file, NULL);
	const char *folder = program ? dirname(program) : ".";
	char *paths = malloc((library_path ? strlen(library_path) : 0) + strlen(folder) + strlen(root) + 32), *end = paths;
	for (const char *next = library_path; next && *next; next += strspn(next, ":")) {
		int length = strcspn(next, ":");
		/* what the app inherited from the desktop: libraries for x86_64, on which the guest linker gives up */
		if (strncmp(next, prefix, strlen(prefix)) || next[strlen(prefix)] != '/')
			end += sprintf(end, "%.*s:", length, next);
		next += length;
	}
	sprintf(end, "%s:%s/system/lib64/arm64", folder, root);
	setenv("BERBERIS_GUEST_LD_LIBRARY_PATH", paths, 1);
	const char *preload = getenv("LD_PRELOAD");
	if (preload)
		setenv("BERBERIS_GUEST_LD_PRELOAD", preload, 1);

	snprintf(path, sizeof(path), "%s/system/lib64", root);
	dl_parse_library_path(path, ":");
	snprintf(path, sizeof(path), "%s/system/lib64/libberberis_arm64.so", root);
	snprintf(vdso, sizeof(vdso), "%s/system/lib64/arm64/libnative_bridge_vdso.so", root);
	snprintf(linker, sizeof(linker), "%s/system/bin/arm64/linker64", root);
	dlopen("libstdc++.so.6", RTLD_NOW | RTLD_GLOBAL); /* Berberis takes the functions of the C++ ABI from the host */
	void *berberis = bionic_dlopen(path, 0);
	if (!berberis) {
		fprintf(stderr, "bionic_exec: %s: %s\n", file, bionic_dlerror());
		return 126;
	}
	/* berberis::InitBerberis() */
	void (*init)(void) = bionic_dlsym(berberis, "_ZN8berberis12InitBerberisEv");
	/* berberis::GuestLoader::StartExecutable(main_executable_path, vdso_path, loader_path, argc, argv, envp, error_msg) */
	void *(*start)(const char *, const char *, const char *, size_t, const char **, char **, void *) =
	    bionic_dlsym(berberis, "_ZN8berberis11GuestLoader15StartExecutableEPKcS2_S2_mPS2_PPcPNSt3__112basic_string"
	                           "IcNS6_11char_traitsIcEENS6_9allocatorIcEEEE");
	if (!init || !start) {
		fprintf(stderr, "bionic_exec: %s: this Berberis cannot run programs\n", file);
		return 126;
	}
	struct { /* an empty std::string of libc++, whose first bit tells a long one, with its text at the end */
		size_t capacity, size;
		char *text;
	} error = {0};
	init();
	start(file, vdso, linker, argc, (const char **)argv, environ, &error);
	fprintf(stderr, "bionic_exec: %s: %s\n", file, error.capacity & 1 ? error.text : (char *)&error + 1);
	return 126;
}
#endif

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
#if defined(__x86_64__)
	if (header.e_machine == EM_AARCH64)
		return run_arm64(file, argc - 2, argv + 2);
#endif
	/* AOSP finds the libraries next to it with an rpath of $ORIGIN or LD_LIBRARY_PATH; here also without */
	char *path = realpath(file, NULL);
	char *folder = dirname(strdup(path));
	char *paths = malloc((library_path ? strlen(library_path) : 0) + strlen(folder) + 5);
	/* a library that the program names with its folder is one for Android wherever it lies, such as Python's modules */
	sprintf(paths, "%s%s%s:/*", library_path ? library_path : "", library_path ? ":" : "", folder);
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
