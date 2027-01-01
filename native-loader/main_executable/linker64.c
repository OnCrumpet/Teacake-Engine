/*
 * linker64: stands in for Android's /system/bin/linker64, so that the kernel can start programs for Android from
 * anywhere (a shell, a script's #! line, a program of the desktop). The kernel loads it as the interpreter of such
 * a program; it starts the same program with bionic_exec (bionic_exec.c), which loads it with the shim linker.
 * "linker64 FILE ARGUMENT..." starts FILE, as on Android.
 * It runs without a libc: an interpreter gets the auxiliary vector of the program, not its own.
 */
#include <elf.h>
#include <link.h>
#include <stddef.h>
#include <sys/syscall.h>

#define PATH_SIZE 4096
#define AT_FDCWD  -100

#if defined(__x86_64__)
__asm__(".globl _start\n_start:\n\txor %ebp, %ebp\n\tmov %rsp, %rdi\n\tand $-16, %rsp\n\tcall start\n\thlt\n");

static long call(long number, long a, long b, long c, long d)
{
	long result;
	register long r10 __asm__("r10") = d;
	__asm__ volatile("syscall" : "=a"(result) : "a"(number), "D"(a), "S"(b), "d"(c), "r"(r10) : "rcx", "r11", "memory");
	return result;
}
#elif defined(__aarch64__)
__asm__(".globl _start\n_start:\n\tmov x29, xzr\n\tmov x30, xzr\n\tmov x0, sp\n\tb start\n");

static long call(long number, long a, long b, long c, long d)
{
	register long x8 __asm__("x8") = number;
	register long x0 __asm__("x0") = a;
	register long x1 __asm__("x1") = b;
	register long x2 __asm__("x2") = c;
	register long x3 __asm__("x3") = d;
	__asm__ volatile("svc 0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3) : "memory");
	return x0;
}
#endif

static size_t length(const char *text)
{
	size_t n = 0;
	while (text[n])
		n++;
	return n;
}

static int starts_with(const char *text, const char *start)
{
	while (*start)
		if (*text++ != *start++)
			return 0;
	return 1;
}

static void __attribute__((noreturn)) fail(const char *file, const char *message)
{
	call(SYS_write, 2, (long)file, length(file), 0);
	call(SYS_write, 2, (long)message, length(message), 0);
	for (;;)
		call(SYS_exit_group, 126, 0, 0, 0);
}

/* stack: what the kernel left there: argc, argv, envp and the auxiliary vector */
void __attribute__((noreturn, used)) start(long *stack)
{
	long argc = stack[0];
	char **argv = (char **)(stack + 1);
	char **envp = argv + argc + 1;
	long envc = 0;
	while (envp[envc])
		envc++;
	int is_interpreter = 0;
	for (ElfW(auxv_t) *a = (ElfW(auxv_t) *)(envp + envc + 1); a->a_type != AT_NULL; a++)
		if (a->a_type == AT_BASE)
			is_interpreter = a->a_un.a_val != 0;

	char program[PATH_SIZE];
	const char *file = program;
	if (is_interpreter) {
		/* the name the program was started with may be relative to a script or a descriptor */
		long n = call(SYS_readlinkat, AT_FDCWD, (long)"/proc/self/exe", (long)program, sizeof(program) - 1);
		if (n <= 0)
			fail("linker64", ": /proc/self/exe cannot be read\n");
		program[n] = 0;
	} else {
		if (argc < 2)
			fail("linker64", ": the name of a program is missing\n");
		argv++;
		argc--;
		file = argv[0];
	}

	/* the variables for the linker name libraries for Android, which are not for bionic_exec itself: it takes them
	 * from BIONIC_LD_... and gives them back their names */
	size_t names = 0;
	for (long i = 0; i < envc; i++)
		if (starts_with(envp[i], "LD_LIBRARY_PATH=") || starts_with(envp[i], "LD_PRELOAD="))
			names += length(envp[i]) + sizeof("BIONIC_");
	char text[names + 1];
	char *next = text;
	char *new_argv[argc + 4];
	char *new_envp[envc + 2];
	new_argv[0] = BIONIC_EXEC;
	new_argv[1] = (char *)file;
	new_argv[2] = argc ? argv[0] : (char *)file;
	for (long i = 1; i < argc; i++)
		new_argv[i + 2] = argv[i];
	new_argv[(argc ? argc : 1) + 2] = NULL;
	long n = 0;
	int data_dirs = 0;
	for (long i = 0; i < envc; i++) {
		if (starts_with(envp[i], "BIONIC_LD_"))
			continue;
		data_dirs |= starts_with(envp[i], "XDG_DATA_DIRS=");
		if (starts_with(envp[i], "LD_LIBRARY_PATH=") || starts_with(envp[i], "LD_PRELOAD=")) {
			new_envp[n++] = next;
			for (const char *c = "BIONIC_"; *c; c++)
				*next++ = *c;
			for (const char *c = envp[i]; *c; c++)
				*next++ = *c;
			*next++ = 0;
		} else {
			new_envp[n++] = envp[i];
		}
	}
	/* where the shim linker finds its configuration, also when the program starts with an empty environment */
	if (!data_dirs)
		new_envp[n++] = "XDG_DATA_DIRS=" BIONIC_DATA_DIR ":/usr/local/share:/usr/share";
	new_envp[n] = NULL;
	call(SYS_execve, (long)BIONIC_EXEC, (long)new_argv, (long)new_envp, 0);
	fail(file, ": " BIONIC_EXEC " cannot be started\n");
}
