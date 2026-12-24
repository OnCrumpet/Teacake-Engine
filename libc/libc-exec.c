/* exec*() of apps' native code: as bionic's (libc/bionic/exec.cpp), on bionic_execve() (linker/exec.c), which also
 * starts programs for Android */
#include <alloca.h>
#include <errno.h>
#include <limits.h>
#include <paths.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "../linker/dlfcn.h"

int bionic_execv(const char *name, char *const *argv)
{
	return bionic_execve(name, argv, environ);
}

int bionic_execvpe(const char *name, char *const *argv, char *const *envp)
{
	int error = ENOENT;
	char file[PATH_MAX];
	const char *path = getenv("PATH") ?: _PATH_DEFPATH;

	if (!*name) {
		errno = ENOENT;
		return -1;
	}
	if (strchr(name, '/'))
		return bionic_execve(name, argv, envp);
	for (;; path++) {
		int length = strcspn(path, ":");
		int size = snprintf(file, sizeof(file), "%.*s%s%s", length, path, length ? "/" : "./", name);
		if (size < (int)sizeof(file)) {
			bionic_execve(file, argv, envp);
			if (errno == EACCES)
				error = EACCES;
			else if (errno != ENOENT && errno != ENOTDIR)
				return -1;
		}
		path += length;
		if (!*path)
			break;
	}
	errno = error;
	return -1;
}

int bionic_execvp(const char *name, char *const *argv)
{
	return bionic_execvpe(name, argv, environ);
}

/* the arguments of execl*() up to the NULL as a vector, envp what follows it */
#define ARGUMENTS(arg, argv, envp_type, envp) \
	va_list list; \
	size_t n = 1; \
	va_start(list, arg); \
	while (va_arg(list, char *)) \
		n++; \
	va_end(list); \
	char **argv = alloca((n + 1) * sizeof(char *)); \
	va_start(list, arg); \
	argv[0] = (char *)arg; \
	for (size_t i = 1; i <= n; i++) \
		argv[i] = va_arg(list, char *); \
	char *const *envp = envp_type; \
	va_end(list);

int bionic_execl(const char *name, const char *arg, ...)
{
	ARGUMENTS(arg, argv, environ, envp)
	return bionic_execve(name, argv, envp);
}

int bionic_execlp(const char *name, const char *arg, ...)
{
	ARGUMENTS(arg, argv, environ, envp)
	return bionic_execvpe(name, argv, envp);
}

int bionic_execle(const char *name, const char *arg, ...)
{
	ARGUMENTS(arg, argv, va_arg(list, char *const *), envp)
	return bionic_execve(name, argv, envp);
}
