/*
 * Programs for Android: apps ship them in their native library directory (lib/<abi>/libNAME.so, an executable with
 * the interpreter /system/bin/linker64) and start them with ProcessBuilder or execve(). The kernel cannot start
 * them here, there is no such interpreter; bionic_exec (main_executable/bionic_exec.c) loads them with the shim
 * linker instead. On x86_64 it also takes programs for arm64, which Berberis translates.
 */
#include <alloca.h>
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <link.h>
#include <stdbool.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "dlfcn.h"

#define SYSTEM_BIN "/system/bin/"

/* whether bionic_exec can run the file: an executable for Android and this processor, or on x86_64 any for arm64
 * (static ones too: the kernel cannot run these either). Only async-signal-safe calls here and below:
 * they run between fork() and execve(). */
static bool is_android_program(const char *file)
{
	bool found = false;
	ElfW(Ehdr) header;
	int fd = open(file, O_RDONLY | O_CLOEXEC);
	if (fd < 0)
		return false;
	if (pread(fd, &header, sizeof(header), 0) == sizeof(header) && !memcmp(header.e_ident, ELFMAG, SELFMAG) &&
	    header.e_ident[EI_CLASS] == (sizeof(void *) == 8 ? ELFCLASS64 : ELFCLASS32) &&
#if defined(__x86_64__)
	    (header.e_machine == EM_X86_64 || header.e_machine == EM_AARCH64) &&
#elif defined(__aarch64__)
	    header.e_machine == EM_AARCH64 &&
#elif defined(__i386__)
	    header.e_machine == EM_386 &&
#elif defined(__arm__)
	    header.e_machine == EM_ARM &&
#endif
	    header.e_phentsize == sizeof(ElfW(Phdr))) {
#if defined(__x86_64__)
		if (header.e_machine == EM_AARCH64) {
			close(fd);
			return header.e_type == ET_EXEC || header.e_type == ET_DYN;
		}
#endif
		for (int i = 0; i < header.e_phnum && !found; i++) {
			ElfW(Phdr) segment;
			char interpreter[sizeof(SYSTEM_BIN "linker") - 1];
			if (pread(fd, &segment, sizeof(segment), header.e_phoff + i * sizeof(segment)) != sizeof(segment))
				break;
			if (segment.p_type == PT_INTERP)
				found = pread(fd, interpreter, sizeof(interpreter), segment.p_offset) == sizeof(interpreter) &&
				        !memcmp(interpreter, SYSTEM_BIN "linker", sizeof(interpreter));
		}
	}
	close(fd);
	return found;
}

/* execve() for apps: starts programs for Android with bionic_exec, and the desktop's program for one of
 * /system/bin (sh, ls, ...) that does not exist */
int bionic_execve(const char *file, char *const argv[], char *const envp[])
{
	int argc = 0, envc = 0;
	char *none[] = {NULL};
	if (!argv)
		argv = none;
	if (!envp)
		envp = none;

	/* "/system/bin/linker64 FILE ARGUMENT..." runs a program too */
	if (!strncmp(file, SYSTEM_BIN "linker", sizeof(SYSTEM_BIN "linker") - 1) && argv[0] && argv[1]) {
		argv++;
		file = argv[0];
	}
	if (!strncmp(file, SYSTEM_BIN, sizeof(SYSTEM_BIN) - 1) && access(file, F_OK) != 0) { /* without /system/bin */
		const char *name = file + sizeof(SYSTEM_BIN) - 1;
		char *path = alloca(sizeof("/usr/bin/") + strlen(name));
		strcpy(path, "/usr/bin/");
		strcat(path, name);
		file = path;
	}
	if (!is_android_program(file))
		return execve(file, argv, envp);

	while (argv[argc])
		argc++;
	while (envp[envc])
		envc++;
	char **new_argv = alloca((argc + 4) * sizeof(char *));
	char **new_envp = alloca((envc + 2) * sizeof(char *));
	new_argv[0] = BIONIC_EXEC;
	new_argv[1] = (char *)file;
	new_argv[2] = argc ? argv[0] : (char *)file;
	for (int i = 1; i <= argc; i++)
		new_argv[i + 2] = argv[i];
	if (!argc)
		new_argv[3] = NULL;
	/* the app's LD_LIBRARY_PATH and LD_PRELOAD have libraries for Android, which are not for bionic_exec itself */
	int n = 0;
	bool data_dirs = false;
	for (int i = 0; i < envc; i++) {
		if (!strncmp(envp[i], "BIONIC_LD_", 10))
			continue;
		data_dirs |= !strncmp(envp[i], "XDG_DATA_DIRS=", 14);
		if (!strncmp(envp[i], "LD_LIBRARY_PATH=", 16) || !strncmp(envp[i], "LD_PRELOAD=", 11)) {
			new_envp[n] = alloca(strlen(envp[i]) + sizeof("BIONIC_"));
			strcpy(new_envp[n], "BIONIC_");
			strcat(new_envp[n++], envp[i]);
		} else {
			new_envp[n++] = envp[i];
		}
	}
	/* where the shim linker finds its configuration, also when the app starts with an empty environment */
	if (!data_dirs)
		new_envp[n++] = "XDG_DATA_DIRS=" BIONIC_DATA_DIR ":/usr/local/share:/usr/share";
	new_envp[n] = NULL;
	return execve(BIONIC_EXEC, new_argv, new_envp);
}
