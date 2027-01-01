#define _GNU_SOURCE
#include <sched.h>
#include "../wrapper/verbose.h"
#include <assert.h>
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <math.h>
#include <netdb.h> // h_errno
#include <pthread.h>
#include <resolv.h> // res_init
#include <semaphore.h>
#include <setjmp.h>
#include <signal.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#include <sys/stat.h>
#include <sys/syscall.h>
#include <linux/futex.h>
#include <sys/time.h>
#include <sys/types.h>
#include <sys/user.h> // PAGE_SIZE, PAGE_SHIFT

#ifndef PAGE_SIZE
#define PAGE_SIZE PAGESIZE
#endif

struct bionic_dirent {
	uint64_t d_ino;
	int64_t d_off;
	unsigned short d_reclen;
	unsigned char d_type;
	char d_name[256];
};

#ifndef __LP64__
typedef unsigned long bionic_sigset_t;
struct bionic_sigaction {
	union {
		void (*bsa_handler)(int);
		void (*bsa_sigaction)(int, void *, void *);
	};
	bionic_sigset_t sa_mask;
	int sa_flags;
	void (*sa_restorer)(void);
};
#else // for 64bit arches, `sa_flags` is in a different place
typedef unsigned long bionic_sigset_t;
struct bionic_sigaction {
	unsigned int sa_flags;
	union {
		void (*bsa_handler)(int);
		void (*bsa_sigaction)(int, void *, void *);
	};
	bionic_sigset_t sa_mask;
	void (*sa_restorer)(void);
};
#endif

// Stuff that doesn't exist in glibc

pid_t gettid(void)
{
	return syscall(SYS_gettid);
}

int tgkill(int tgid, int tid, int sig)
{
	verbose("%d, %d, %d", tgid, tid, sig);
	return syscall(SYS_tgkill, tgid, tid, sig);
}

int tkill(int tid, int sig)
{
	verbose("%d, %d", tid, sig);
	return syscall(SYS_tkill, tid, sig);
}

// Stuff needed for runtime compatibility, but not neccessary for linking
// Also stuff that exists in glibc, but needs to be wrapped for runtime compatibility

// Some defines from app-stdio.c as per GNU linker's manual for --wrap:
//    You may wish to provide a __real_malloc function as well, so that links without the
//    --wrap option will succeed. If you do this, you should not put the definition of
//    __real_malloc in the same file as __wrap_malloc; if you do, the assembler may resolve
//    the call before the linker has a chance to wrap it to malloc.

size_t __real_IO_file_xsputn(FILE *f, const void *buf, size_t n) { return 0; }

#include "libc-ctype.h"

#ifndef __attribute_const__
#define __attribute_const__ __attribute__((const))
#endif

const unsigned int bionic___page_size = PAGE_SIZE;

__attribute_const__ int *
bionic___errno(void)
{
	return __errno_location();
}

__attribute_const__ int *
bionic___get_h_errno(void)
{
	return &h_errno;
}

// this doesn't seem to be needed for 64bit glibc or musl
// 32bit glibc seems to work without as well but it doesn't hurt
#ifndef __LP64__
typedef uint32_t bionic_time_t;

struct bionic_timespec {
	bionic_time_t tv_sec;
	long tv_nsec;
};

struct bionic_stat {
	unsigned long long st_dev;
	unsigned int pad0;
	unsigned long __st_ino;
	unsigned int st_mode;
	int st_nlink;
	int st_uid;
	int st_gid;
	unsigned long long st_rdev;
	unsigned int pad3;
	long long st_size;
	unsigned long st_blksize;
	unsigned long long st_blocks;
	struct bionic_timespec st_atim;
	struct bionic_timespec st_mtim;
	struct bionic_timespec st_ctim;
	unsigned long long st_ino;
};

int bionic_stat(const char *restrict path, struct bionic_stat *restrict buf)
{
	verbose("%s", path);
	struct stat native_stat;

	int ret = stat(path, &native_stat);
	*buf = (struct bionic_stat) {
		.st_dev = native_stat.st_dev,
		.st_ino = native_stat.st_ino,
		.st_mode = native_stat.st_mode,
		.st_nlink = native_stat.st_nlink,
		.st_uid = native_stat.st_uid,
		.st_gid = native_stat.st_gid,
		.st_rdev = native_stat.st_rdev,
		.st_blksize = native_stat.st_blksize,
		.st_blocks = native_stat.st_blocks,
		.st_atim.tv_sec = (bionic_time_t)native_stat.st_atim.tv_sec,
		.st_atim.tv_nsec = native_stat.st_atim.tv_nsec,
		.st_mtim.tv_sec = (bionic_time_t)native_stat.st_mtim.tv_sec,
		.st_mtim.tv_nsec = native_stat.st_mtim.tv_nsec,
		.st_ctim.tv_sec = (bionic_time_t)native_stat.st_ctim.tv_sec,
		.st_ctim.tv_nsec = native_stat.st_ctim.tv_nsec,
	};
	return ret;
}
#else
int bionic_stat(const char *restrict path, struct stat *restrict buf)
{
	verbose("%s", path);
	return stat(path, buf);
}
#endif

int bionic_lstat(const char *restrict path, struct stat *restrict buf)
{
	verbose("%s", path);
	return lstat(path, buf);
}

int bionic_fstat(int fd, struct stat *buf)
{
	verbose("%d", fd);
	return fstat(fd, buf);
}

int bionic_fstatat(int dirfd, const char *pathname, void *buf, int flags)
{
	verbose("%d, %s", dirfd, pathname);
	return fstatat(dirfd, pathname, buf, flags);
}

static void
glibc_dirent_to_bionic_dirent(const struct dirent *de, struct bionic_dirent *bde)
{
	assert(bde && de);
	*bde = (struct bionic_dirent){
	    .d_ino = de->d_ino,
	    .d_off = de->d_off,
	    .d_reclen = de->d_reclen,
	    .d_type = de->d_type,
	};
	_Static_assert(sizeof(bde->d_name) >= sizeof(de->d_name), "bionic_dirent can't hold dirent's d_name");
	/* glibc's d_name ends with the record (d_reclen), not after 256 bytes: the last entry of the buffer
	 * getdents() filled may end right before an unmapped page, so copy only up to the terminating NUL */
	strncpy(bde->d_name, de->d_name, sizeof(bde->d_name) - 1);
}

/* bionic's dirent is glibc's dirent64 (ino64, off64, reclen, type, name[256]) */
_Static_assert(sizeof(struct bionic_dirent) == sizeof(struct dirent64), "dirent64 layout differs");
_Static_assert(offsetof(struct bionic_dirent, d_ino) == offsetof(struct dirent64, d_ino), "dirent64 layout differs");
_Static_assert(offsetof(struct bionic_dirent, d_off) == offsetof(struct dirent64, d_off), "dirent64 layout differs");
_Static_assert(offsetof(struct bionic_dirent, d_reclen) == offsetof(struct dirent64, d_reclen), "dirent64 layout differs");
_Static_assert(offsetof(struct bionic_dirent, d_type) == offsetof(struct dirent64, d_type), "dirent64 layout differs");
_Static_assert(offsetof(struct bionic_dirent, d_name) == offsetof(struct dirent64, d_name), "dirent64 layout differs");

/* Like bionic, return the entry inside the stream's own buffer: it stays valid until the next readdir() on the
 * same stream. A shared static copy was overwritten by readdir() on any other stream, e.g. a nested one. */
struct bionic_dirent *
bionic_readdir(DIR *dirp)
{
	assert(dirp);
	return (struct bionic_dirent *)readdir64(dirp);
}

// readdir_r is deprecated in glibc, but as long as it exists, it makes sense to use it for implementing the bionic variant
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wdeprecated-declarations"
int bionic_readdir_r(DIR *dirp, struct bionic_dirent *entry, struct bionic_dirent **result)
{
	assert(dirp && entry && result);
	struct dirent de, *der = NULL;

	int ret;
	if ((ret = readdir_r(dirp, &de, &der)) != 0 || !der) {
		*result = NULL;
		return ret;
	}

	glibc_dirent_to_bionic_dirent(der, entry);
	*result = entry;
	return 0;
}
#pragma GCC diagnostic pop

// Need to wrap bunch of signal crap
// https://android.googlesource.com/platform/bionic/+/master/docs/32-bit-abi.md

int bionic_sigaddset(const bionic_sigset_t *set, int sig)
{
	int bit = sig - 1; // Signal numbers start at 1, but bit positions start at 0.
	unsigned long *local_set = (unsigned long *)set;
	if (!set || bit < 0 || bit >= (int)(8 * sizeof(*set))) {
		errno = EINVAL;
		return -1;
	}
	local_set[bit / LONG_BIT] |= 1UL << (bit % LONG_BIT);
	return 0;
}

int bionic_sigismember(const bionic_sigset_t *set, int sig)
{
	int bit = sig - 1; // Signal numbers start at 1, but bit positions start at 0.
	const unsigned long *local_set = (const unsigned long *)set;
	if (!set || bit < 0 || bit >= (int)(8 * sizeof(*set))) {
		errno = EINVAL;
		return -1;
	}
	return (int)((local_set[bit / LONG_BIT] >> (bit % LONG_BIT)) & 1);
}

/* Android: an app's sigaction() goes through ART's libsigchain, which keeps ART's handlers (implicit null checks,
 * stack overflow checks of compiled code) in front of the app's for the signals ART claims. Called straight, glibc's
 * sigaction() lets e.g. Gecko's crash reporter take SIGSEGV from ART, so every NullPointerException raised by an
 * implicit null check becomes a crash. Without ART in the process (no sigchain_sigaction), glibc's sigaction(). */
static int (*chained_sigaction)(int, const struct sigaction *, struct sigaction *);

/* A child of clone() with the memory of its parent, but signal actions of its own (Go starts programs this way): it
 * sets all signals to SIG_DFL before it executes the program, which must not reach the table of ART's signal chain,
 * as the parent would have no handler for SIGSEGV any more. Digitalis calls clone() and sigaction() for the arm64
 * libraries; those for x86_64 use system calls of their own. */
static _Atomic int memory_sharing_children;
static _Atomic pid_t memory_owner;

/* Digitalis runs a new thread of an arm64 program with clone(), and leaves the thread-local data of its parent to it. The
 * C library cannot stand that: two threads then use one malloc() cache, and programs in Go, which are all threads,
 * soon end with "double free detected". So such a thread is made with pthread_create() and gets data of its own. */
struct cloned_thread {
	int (*fn)(void *);
	void *arg;
	int flags;
	pid_t *parent_tid, *child_tid;
	_Atomic pid_t tid;
};

static void *run_cloned_thread(void *data)
{
	struct cloned_thread *shared = data, thread = *shared;
	const pid_t tid = syscall(SYS_gettid);
	if (thread.flags & CLONE_PARENT_SETTID)
		*thread.parent_tid = tid;
	if (thread.flags & CLONE_CHILD_SETTID)
		*thread.child_tid = tid;
	if (thread.flags & CLONE_CHILD_CLEARTID)
		syscall(SYS_set_tid_address, thread.child_tid);
	shared->tid = tid; /* from here on the parent goes on, and *shared is gone */
	syscall(SYS_futex, &shared->tid, FUTEX_WAKE_PRIVATE, 1, NULL, NULL, 0);
	syscall(SYS_exit, thread.fn(thread.arg)); /* only this thread */
	return NULL;
}

static int clone_thread(int (*fn)(void *), int flags, void *arg, pid_t *parent_tid, pid_t *child_tid)
{
	struct cloned_thread thread = {fn, arg, flags, parent_tid, child_tid, 0};
	pthread_t id;
	pthread_attr_t attr;
	pthread_attr_init(&attr);
	pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_DETACHED);
	pthread_attr_setstacksize(&attr, 1024 * 1024);
	const int err = pthread_create(&id, &attr, run_cloned_thread, &thread);
	pthread_attr_destroy(&attr);
	if (err) {
		errno = err;
		return -1;
	}
	while (!thread.tid)
		syscall(SYS_futex, &thread.tid, FUTEX_WAIT_PRIVATE, 0, NULL, NULL, 0);
	return thread.tid;
}

int bionic_clone(int (*fn)(void *), void *stack, int flags, void *arg, ...)
{
	va_list ap;
	va_start(ap, arg);
	pid_t *parent_tid = va_arg(ap, pid_t *);
	void *tls = va_arg(ap, void *);
	pid_t *child_tid = va_arg(ap, pid_t *);
	va_end(ap);
	if ((flags & CLONE_VM) && (flags & CLONE_THREAD) && !(flags & CLONE_SETTLS))
		return clone_thread(fn, flags, arg, parent_tid, child_tid);
	const bool shares = (flags & CLONE_VM) && !(flags & CLONE_SIGHAND);
	if (shares) {
		memory_owner = getpid();
		memory_sharing_children++;
	}
	const int ret = clone(fn, stack, flags, arg, parent_tid, tls, child_tid);
	const int err = errno;
	if (shares && (ret < 0 || (flags & CLONE_VFORK))) /* the child has executed its program or ended */
		memory_sharing_children--;
	errno = err;
	return ret;
}

/* A timer's signal goes to any thread of the process that does not block it. On Android that is harmless, but here it
 * is often one that is just inside glibc's malloc(). The ARM translator allocates in its signal handler, and then waits
 * forever for the lock that the interrupted code holds (the timer of Haskell's runtime in SimpleX, at the start of one
 * in ten). So the handlers of these signals run on a thread that does nothing else. */
static struct sigaction timer_actions[2];
static _Atomic pid_t timer_thread;
static pid_t timer_thread_process;

static struct sigaction *timer_action_of(int sig)
{
	return sig == SIGALRM ? &timer_actions[0] : sig == SIGVTALRM ? &timer_actions[1] : NULL;
}

static void app_timer_signal(int sig, siginfo_t *info, void *context)
{
	const pid_t receiver = timer_thread;
	if ((info->si_code == SI_TIMER || info->si_code == SI_KERNEL) && receiver && gettid() != receiver) {
		const int err = errno;
		siginfo_t forwarded = *info;
		forwarded.si_code = SI_TIMER; // the kernel lets a process send this one
		/* a child of fork() has no such thread */
		const bool sent = getpid() == timer_thread_process && !syscall(SYS_rt_tgsigqueueinfo, timer_thread_process, receiver, sig, &forwarded);
		errno = err;
		if (sent)
			return;
	}
	timer_action_of(sig)->sa_sigaction(sig, info, context);
}

static void *run_timer_handlers(void *ready)
{
	pthread_setname_np(pthread_self(), "app timers");
	timer_thread_process = getpid();
	timer_thread = gettid();
	sem_post(ready);
	for (;;)
		pause();
	return NULL;
}

static void start_timer_thread(void)
{
	sigset_t others, before;
	sigfillset(&others);
	sigdelset(&others, SIGALRM);
	sigdelset(&others, SIGVTALRM);
	pthread_sigmask(SIG_SETMASK, &others, &before);
	pthread_t thread;
	sem_t ready;
	sem_init(&ready, 0, 0);
	if (!pthread_create(&thread, NULL, run_timer_handlers, &ready)) {
		while (sem_wait(&ready) && errno == EINTR)
			;
		pthread_detach(thread);
	}
	sem_destroy(&ready);
	pthread_sigmask(SIG_SETMASK, &before, NULL);
}

int bionic_sigaction(int sig, const struct bionic_sigaction *restrict act, struct bionic_sigaction *restrict oact)
{
	verbose("%d, %p, %p", sig, (void *)act, (void *)oact);

	// THREAD_SIGNAL on android used by libbacktrace
	if (sig == 33)
		sig = SIGRTMIN;

	struct sigaction goact = {0}, gact = {0};
	if (act) {
		gact.sa_handler = act->bsa_handler;
		gact.sa_flags = act->sa_flags;
		gact.sa_restorer = act->sa_restorer;

		// delete reserved signals
		// 32 (__SIGRTMIN + 0)        POSIX timers
		// 33 (__SIGRTMIN + 1)        libbacktrace
		// 34 (__SIGRTMIN + 2)        libcore
		// 35 (__SIGRTMIN + 3)        debuggerd -b
		assert(35 < SIGRTMAX);
		for (int signo = 35; signo < SIGRTMAX; ++signo) {
			if (bionic_sigismember(&act->sa_mask, signo))
				sigaddset(&gact.sa_mask, signo);
		}
	}

	if (!chained_sigaction) {
		chained_sigaction = dlsym(RTLD_DEFAULT, "sigchain_sigaction");
		if (!chained_sigaction)
			chained_sigaction = sigaction;
	}
	const bool in_child = memory_sharing_children && getpid() != memory_owner;
	struct sigaction *timer_action = in_child ? NULL : timer_action_of(sig), before = {0};
	if (timer_action) {
		before = *timer_action;
		if (act && gact.sa_handler != SIG_DFL && gact.sa_handler != SIG_IGN) {
			static pthread_once_t once = PTHREAD_ONCE_INIT;
			pthread_once(&once, start_timer_thread);
			*timer_action = gact;
			gact.sa_sigaction = app_timer_signal;
			gact.sa_flags |= SA_SIGINFO;
		}
	}
	const int ret = (in_child ? sigaction : chained_sigaction)(sig, (act ? &gact : NULL), (oact ? &goact : NULL));

	if (timer_action && oact && goact.sa_sigaction == app_timer_signal) {
		goact.sa_sigaction = before.sa_sigaction;
		goact.sa_flags = before.sa_flags;
	}
	if (oact) {
		*oact = (struct bionic_sigaction){0};
		oact->bsa_handler = goact.sa_handler;
		oact->sa_flags = goact.sa_flags;
		oact->sa_restorer = goact.sa_restorer;

		for (int signo = SIGRTMIN + 3; signo < SIGRTMAX; ++signo) {
			if (sigismember(&goact.sa_mask, signo))
				bionic_sigaddset(&oact->sa_mask, signo);
		}
	}

	return ret;
}

int bionic___isfinitef(float f)
{
	return isfinite(f);
}

int bionic___isfinite(float f)
{
	return isfinite(f);
}

void bionic___assert2(const char *file, int line, const char *function, const char *failed_expression)
{
	fprintf(stderr, "%s:%d: %s: assertion \"%s\" failed\n", file, line, function, failed_expression);
	abort();
}

/* in most if not all cases this is not what the app will use, see main-executable/bionic_compat.c */
uintptr_t bionic___stack_chk_guard = 4;

__attribute__((noreturn))
void bionic___stack_chk_fail(void)
{
	abort();
}

#include "libc-sysconf.h"

long bionic_sysconf(int name)
{
	verbose("0x%x", name);
	return sysconf(bionic_sysconf_to_glibc_sysconf(name));
}

static void
__libc_fini(int signal, void *array)
{
	void **fini_array = (void **)array;

	if (!array || (size_t)fini_array[0] != (size_t)~0)
		return;

	fini_array += 1;

	int count;
	for (count = 0; fini_array[count]; ++count)
		;

	for (; count > 0; --count) {
		const union {
			void *ptr;
			void (*fun)(void);
		} fini = {.ptr = fini_array[count]};

		if ((size_t)fini.ptr != (size_t)~0)
			fini.fun();
	}
}

struct bionic_structors {
	void (**preinit_array)(void);
	void (**init_array)(void);
	void (**fini_array)(void);
};

static const struct bionic_structors *__structors;
static void __atexit_libc_fini() { __libc_fini(0, __structors->fini_array); }

__attribute__((noreturn)) void
bionic___libc_init(void *raw_args, void (*onexit)(void), int (*slingshot)(int, char **, char **), struct bionic_structors const *const structors)
{
	// linker has already called the constructors

	// bionic's KernelArgumentBlock: what the kernel leaves on the stack, argc and then the vectors themselves
	uintptr_t argc = *(uintptr_t *)raw_args;
	char **argv = (char **)raw_args + 1;

	__structors = structors;
	if (structors->fini_array && atexit(__atexit_libc_fini)) {
		fprintf(stderr, "__cxa_atexit failed\n");
		abort();
	}

	exit(slingshot(argc, argv, argv + argc + 1));
}

#ifndef __LP64__
int bionic_clock_gettime(clockid_t clockid, struct bionic_timespec *bionic_tp)
{
	struct timespec tp;
	int ret = clock_gettime(clockid, &tp);
	bionic_tp->tv_sec = (bionic_time_t)tp.tv_sec;
	bionic_tp->tv_nsec = tp.tv_nsec;
	return ret;
}
#endif

/* bionic's time() and gettimeofday() are functions of libc.so that call the vDSO (libc/bionic/vdso.cpp). glibc's are
 * IFUNCs that resolve to the vDSO itself on x86_64, so dlsym() answered with an address in [vdso], outside every
 * library. Code that checks where its imports live (the NetEase protection libnesec) rejects such an address. */
time_t bionic_time(time_t *t)
{
	return time(t);
}

int bionic_gettimeofday(struct timeval *tv, void *tz)
{
	return gettimeofday(tv, tz);
}

/* position of ai_canonname and ai_addr are swapped between bionic and glibc/musl */
struct bionic_addrinfo {
	int ai_flags;           /* AI_PASSIVE, AI_CANONNAME, AI_NUMERICHOST */
	int ai_family;          /* PF_xxx */
	int ai_socktype;        /* SOCK_xxx */
	int ai_protocol;        /* 0 or IPPROTO_xxx for IPv4 and IPv6 */
	socklen_t ai_addrlen;   /* length of ai_addr */
	char *ai_canonname;     /* canonical name for hostname */
	struct sockaddr *ai_addr;    /* binary address */
	struct bionic_addrinfo *ai_next;    /* next structure in linked list */
};

int bionic_address_error(int real); /* libc-abi.c */

int bionic_getaddrinfo(const char *hostname, const char *servname, const struct bionic_addrinfo *bionic_hints, struct bionic_addrinfo **res)
{
	struct addrinfo hints;
	if (bionic_hints) {
		memcpy(&hints, bionic_hints, sizeof(hints));
		hints.ai_canonname = bionic_hints->ai_canonname;
		hints.ai_addr = bionic_hints->ai_addr;
		/* AI_PASSIVE, AI_CANONNAME and AI_NUMERICHOST are the same */
		int flags = bionic_hints->ai_flags;
		hints.ai_flags = (flags & 0x7) | (flags & 0x8 ? AI_NUMERICSERV : 0) | (flags & 0x100 ? AI_ALL : 0) |
		                 (flags & 0x400 ? AI_ADDRCONFIG : 0) | (flags & 0x800 ? AI_V4MAPPED : 0);
	}
	int result = getaddrinfo(hostname, servname, bionic_hints ? &hints : NULL, (struct addrinfo **)res);

	if(result == 0) {
		struct bionic_addrinfo *it = *res;
		while (it) {
			char *ai_canonname = ((struct addrinfo *)it)->ai_canonname;
			struct sockaddr *ai_addr = ((struct addrinfo *)it)->ai_addr;
			it->ai_canonname = ai_canonname;
			it->ai_addr = ai_addr;
			it = it->ai_next;
		}
	}
	return bionic_address_error(result);
}

/* bionic's resolver entry points with a network (netid/mark or a net context): there is only the
 * host's default network, so they resolve like getaddrinfo() */
int bionic_android_getaddrinfofornet(const char *hostname, const char *servname, const struct bionic_addrinfo *hints,
                                     unsigned netid, unsigned mark, struct bionic_addrinfo **res)
{
	(void)netid;
	(void)mark;
	return bionic_getaddrinfo(hostname, servname, hints, res);
}

struct android_net_context;
int bionic_android_getaddrinfofornetcontext(const char *hostname, const char *servname, const struct bionic_addrinfo *hints,
                                            const struct android_net_context *netcontext, struct bionic_addrinfo **res)
{
	(void)netcontext;
	return bionic_getaddrinfo(hostname, servname, hints, res);
}

/* bionic exports res_init() (libc.so, LIBC) and no __res_init()/res_ninit(); it re-reads the resolver
 * configuration of the process, which is what the host's res_init() does */
int bionic_res_init(void)
{
	return res_init();
}

void bionic_freeaddrinfo(struct bionic_addrinfo *ai)
{
	struct bionic_addrinfo *it = ai;
	while (it) {
		char *ai_canonname = it->ai_canonname;
		struct sockaddr *ai_addr = it->ai_addr;
		((struct addrinfo *)it)->ai_canonname = ai_canonname;
		((struct addrinfo *)it)->ai_addr = ai_addr;
		it = it->ai_next;
	}
	freeaddrinfo((struct addrinfo *)ai);
}

#ifdef VERBOSE_FUNCTIONS
#include "libc-verbose.h"
#endif
