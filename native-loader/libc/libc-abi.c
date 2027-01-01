/*
 * Functions whose constants or structures differ between bionic and glibc: an app passes bionic's (the values here
 * are those of the NDK's headers), glibc would misread them, or write past the end of a smaller structure.
 */
#include <sys/syscall.h>
#include <malloc.h>
#include <threads.h>
#include <errno.h>
#include <fnmatch.h>
#include <ftw.h>
#include <glob.h>
#include <libgen.h>
#include <limits.h>
#include <math.h>
#include <poll.h>
#include <langinfo.h>
#include <locale.h>
#include <netdb.h>
#include <pty.h>
#include <regex.h>
#include <signal.h>
#include <spawn.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/epoll.h>
#include <sys/ioctl.h>
#include <sys/select.h>
#include <sys/signalfd.h>
#include <termios.h>
#include <unistd.h>
#include <wchar.h>

#include "libc-stdio.h"

#define COUNT(array) (sizeof(array) / sizeof(*(array)))

/* ---- regex.h ---- */

#define BIONIC_REG_EXTENDED 0001
#define BIONIC_REG_ICASE    0002
#define BIONIC_REG_NOSUB    0004
#define BIONIC_REG_NEWLINE  0010
#define BIONIC_REG_STARTEND 00004

typedef struct {
	int re_magic;
	size_t re_nsub;
	const char *re_endp;
	regex_t *re_g; /* bionic's own part, "none of your business" */
} bionic_regex_t;

typedef struct {
	ssize_t rm_so;
	ssize_t rm_eo;
} bionic_regmatch_t;

/* the error codes are the same */
int bionic_regcomp(bionic_regex_t *regex, const char *pattern, int flags)
{
	memset(regex, 0, sizeof(*regex));
	regex_t *real = calloc(1, sizeof(*real));
	if (!real)
		return REG_ESPACE;
	int result = regcomp(real, pattern, (flags & BIONIC_REG_EXTENDED ? REG_EXTENDED : 0) | (flags & BIONIC_REG_ICASE ? REG_ICASE : 0) |
	                                        (flags & BIONIC_REG_NOSUB ? REG_NOSUB : 0) | (flags & BIONIC_REG_NEWLINE ? REG_NEWLINE : 0));
	if (result) {
		free(real);
		return result;
	}
	regex->re_nsub = real->re_nsub;
	regex->re_g = real;
	return 0;
}

int bionic_regexec(const bionic_regex_t *regex, const char *text, size_t count, bionic_regmatch_t matches[], int flags)
{
	if (!regex->re_g)
		return REG_BADPAT;
	regmatch_t few[16];
	size_t room = count ? count : 1;
	regmatch_t *real = room <= COUNT(few) ? few : malloc(room * sizeof(*real));
	if (!real)
		return REG_ESPACE;
	if (flags & BIONIC_REG_STARTEND) {
		real[0].rm_so = matches[0].rm_so;
		real[0].rm_eo = matches[0].rm_eo;
	}
	/* REG_NOTBOL, REG_NOTEOL and REG_STARTEND are the same */
	int result = regexec(regex->re_g, text, count, real, flags);
	if (!result && matches) {
		for (size_t i = 0; i < count; i++) {
			matches[i].rm_so = real[i].rm_so;
			matches[i].rm_eo = real[i].rm_eo;
		}
	}
	if (real != few)
		free(real);
	return result;
}

size_t bionic_regerror(int error, const bionic_regex_t *regex, char *text, size_t size)
{
	return regerror(error, regex ? regex->re_g : NULL, text, size);
}

void bionic_regfree(bionic_regex_t *regex)
{
	if (!regex->re_g)
		return;
	regfree(regex->re_g);
	free(regex->re_g);
	regex->re_g = NULL;
}

/* ---- termios.h: bionic's structure is the kernel's, glibc's is longer ---- */

struct bionic_termios {
	tcflag_t c_iflag, c_oflag, c_cflag, c_lflag;
	cc_t c_line;
	cc_t c_cc[19];
};

#define BIONIC_CBAUD 0010017

int bionic_tcgetattr(int fd, struct bionic_termios *attributes)
{
	return ioctl(fd, TCGETS, attributes);
}

int bionic_tcsetattr(int fd, int actions, const struct bionic_termios *attributes)
{
	if (actions < TCSANOW || actions > TCSAFLUSH) {
		errno = EINVAL;
		return -1;
	}
	return ioctl(fd, TCSETS + actions, attributes);
}

void bionic_cfmakeraw(struct bionic_termios *attributes)
{
	attributes->c_iflag &= ~(IGNBRK | BRKINT | PARMRK | ISTRIP | INLCR | IGNCR | ICRNL | IXON);
	attributes->c_oflag &= ~OPOST;
	attributes->c_lflag &= ~(ECHO | ECHONL | ICANON | ISIG | IEXTEN);
	attributes->c_cflag &= ~(CSIZE | PARENB);
	attributes->c_cflag |= CS8;
	attributes->c_cc[VMIN] = 1;
	attributes->c_cc[VTIME] = 0;
}

speed_t bionic_cfgetispeed(const struct bionic_termios *attributes)
{
	return attributes->c_cflag & BIONIC_CBAUD;
}

speed_t bionic_cfgetospeed(const struct bionic_termios *attributes)
{
	return attributes->c_cflag & BIONIC_CBAUD;
}

int bionic_cfsetspeed(struct bionic_termios *attributes, speed_t speed)
{
	if (speed & ~BIONIC_CBAUD) {
		errno = EINVAL;
		return -1;
	}
	attributes->c_cflag = (attributes->c_cflag & ~BIONIC_CBAUD) | speed;
	return 0;
}

int bionic_cfsetispeed(struct bionic_termios *attributes, speed_t speed)
{
	return bionic_cfsetspeed(attributes, speed);
}

int bionic_cfsetospeed(struct bionic_termios *attributes, speed_t speed)
{
	return bionic_cfsetspeed(attributes, speed);
}

int bionic_openpty(int *master, int *slave, char *name, const struct bionic_termios *attributes, const struct winsize *size)
{
	int result = openpty(master, slave, name, NULL, size);
	if (!result && attributes)
		bionic_tcsetattr(*slave, TCSANOW, attributes);
	return result;
}

int bionic_forkpty(int *master, char *name, const struct bionic_termios *attributes, const struct winsize *size)
{
	int pid = forkpty(master, name, NULL, size);
	if (!pid && attributes)
		bionic_tcsetattr(0, TCSANOW, attributes);
	return pid;
}

/* ---- langinfo.h ---- */

static nl_item langinfo_item(nl_item item)
{
	static const nl_item others[] = {
		[1] = CODESET, [2] = D_T_FMT, [3] = D_FMT, [4] = T_FMT, [5] = T_FMT_AMPM, [6] = AM_STR, [7] = PM_STR,
		[46] = ERA, [47] = ERA_D_FMT, [48] = ERA_D_T_FMT, [49] = ERA_T_FMT, [50] = ALT_DIGITS, [51] = RADIXCHAR,
		[52] = THOUSEP, [53] = YESEXPR, [54] = NOEXPR, [55] = CRNCYSTR,
	};
	if (item >= 8 && item <= 14)
		return DAY_1 + item - 8;
	if (item >= 15 && item <= 21)
		return ABDAY_1 + item - 15;
	if (item >= 22 && item <= 33)
		return MON_1 + item - 22;
	if (item >= 34 && item <= 45)
		return ABMON_1 + item - 34;
	return item > 0 && item < (nl_item)COUNT(others) ? others[item] : -1;
}

char *bionic_nl_langinfo(nl_item item)
{
	return nl_langinfo(langinfo_item(item));
}

char *bionic_nl_langinfo_l(nl_item item, locale_t locale)
{
	return nl_langinfo_l(langinfo_item(item), locale);
}

/* ---- pathconf() ---- */

static int pathconf_name(int name)
{
	static const int names[] = {
		_PC_FILESIZEBITS, _PC_LINK_MAX, _PC_MAX_CANON, _PC_MAX_INPUT, _PC_NAME_MAX, _PC_PATH_MAX, _PC_PIPE_BUF, _PC_2_SYMLINKS,
		_PC_ALLOC_SIZE_MIN, _PC_REC_INCR_XFER_SIZE, _PC_REC_MAX_XFER_SIZE, _PC_REC_MIN_XFER_SIZE, _PC_REC_XFER_ALIGN,
		_PC_SYMLINK_MAX, _PC_CHOWN_RESTRICTED, _PC_NO_TRUNC, _PC_VDISABLE, _PC_ASYNC_IO, _PC_PRIO_IO, _PC_SYNC_IO,
	};
	return name >= 0 && name < (int)COUNT(names) ? names[name] : -1;
}

long bionic_pathconf(const char *path, int name)
{
	return pathconf(path, pathconf_name(name));
}

long bionic_fpathconf(int fd, int name)
{
	return fpathconf(fd, pathconf_name(name));
}

/* ---- fnmatch.h: FNM_NOESCAPE and FNM_PATHNAME are the other way round ---- */

int bionic_fnmatch(const char *pattern, const char *text, int flags)
{
	return fnmatch(pattern, text, (flags & ~3) | (flags & 1 ? FNM_NOESCAPE : 0) | (flags & 2 ? FNM_PATHNAME : 0));
}

/* ---- glob.h ---- */

typedef struct {
	size_t gl_pathc;
	size_t gl_matchc;
	size_t gl_offs;
	int gl_flags;
	char **gl_pathv;
	int (*gl_errfunc)(const char *, int);
	void (*gl_closedir)(void *);
	struct dirent *(*gl_readdir)(void *);
	void *(*gl_opendir)(const char *);
	int (*gl_lstat)(const char *, struct stat *);
	int (*gl_stat)(const char *, struct stat *);
} bionic_glob_t;

#define BIONIC_GLOB_APPEND     0x0001
#define BIONIC_GLOB_DOOFFS     0x0002
#define BIONIC_GLOB_ALTDIRFUNC 0x0040
#define BIONIC_GLOB_MAGCHAR    0x0100

int bionic_glob(const char *pattern, int flags, int (*error)(const char *, int), bionic_glob_t *result)
{
	static const struct {
		int bionic, real;
	} options[] = {
		{BIONIC_GLOB_APPEND, GLOB_APPEND}, {BIONIC_GLOB_DOOFFS, GLOB_DOOFFS}, {0x0004, GLOB_ERR}, {0x0008, GLOB_MARK},
		{0x0010, GLOB_NOCHECK}, {0x0020, GLOB_NOSORT}, {0x2000, GLOB_NOESCAPE}, {BIONIC_GLOB_ALTDIRFUNC, GLOB_ALTDIRFUNC},
		{0x0080, GLOB_BRACE}, {0x0200, GLOB_NOMAGIC}, {0x0800, GLOB_TILDE},
	};
	glob_t real = {0};
	int real_flags = 0;
	for (size_t i = 0; i < COUNT(options); i++)
		if (flags & options[i].bionic)
			real_flags |= options[i].real;
	size_t before = 0;
	if (flags & BIONIC_GLOB_APPEND) {
		before = result->gl_pathc;
		real.gl_pathc = result->gl_pathc;
		real.gl_pathv = result->gl_pathv;
	}
	if (flags & BIONIC_GLOB_DOOFFS)
		real.gl_offs = result->gl_offs;
	if (flags & BIONIC_GLOB_ALTDIRFUNC) {
		real.gl_closedir = result->gl_closedir;
		real.gl_readdir = (void *)result->gl_readdir;
		real.gl_opendir = result->gl_opendir;
		real.gl_lstat = (void *)result->gl_lstat;
		real.gl_stat = (void *)result->gl_stat;
	}
	int status = glob(pattern, real_flags, error, &real);
	result->gl_pathc = real.gl_pathc;
	result->gl_matchc = real.gl_pathc - before;
	result->gl_offs = flags & BIONIC_GLOB_DOOFFS ? result->gl_offs : 0;
	result->gl_flags = flags | (real.gl_flags & GLOB_MAGCHAR ? BIONIC_GLOB_MAGCHAR : 0);
	result->gl_pathv = real.gl_pathv;
	result->gl_errfunc = error;
	return status == GLOB_NOSPACE ? -1 : status == GLOB_ABORTED ? -2 : status == GLOB_NOMATCH ? -3 : status;
}

void bionic_globfree(bionic_glob_t *result)
{
	glob_t real = {.gl_pathc = result->gl_pathc, .gl_pathv = result->gl_pathv, .gl_offs = result->gl_offs};
	if (result->gl_pathv)
		globfree(&real);
	result->gl_pathv = NULL;
	result->gl_pathc = 0;
}

/* ---- netdb.h ---- */

static const struct {
	int bionic, real;
} address_errors[] = {
	{1, EAI_ADDRFAMILY}, {2, EAI_AGAIN}, {3, EAI_BADFLAGS}, {4, EAI_FAIL}, {5, EAI_FAMILY}, {6, EAI_MEMORY}, {7, EAI_NODATA},
	{8, EAI_NONAME}, {9, EAI_SERVICE}, {10, EAI_SOCKTYPE}, {11, EAI_SYSTEM}, {14, EAI_OVERFLOW},
};

int bionic_address_error(int real)
{
	if (!real)
		return 0;
	for (size_t i = 0; i < COUNT(address_errors); i++)
		if (address_errors[i].real == real)
			return address_errors[i].bionic;
	return 4;
}

const char *bionic_gai_strerror(int error)
{
	for (size_t i = 0; i < COUNT(address_errors); i++)
		if (address_errors[i].bionic == error)
			return gai_strerror(address_errors[i].real);
	return error ? "Unknown error" : "Success";
}

int bionic_getnameinfo(const struct sockaddr *address, socklen_t length, char *host, size_t host_size, char *service, size_t service_size, int flags)
{
	int real = (flags & 0x01 ? NI_NOFQDN : 0) | (flags & 0x02 ? NI_NUMERICHOST : 0) | (flags & 0x04 ? NI_NAMEREQD : 0) |
	           (flags & 0x08 ? NI_NUMERICSERV : 0) | (flags & 0x10 ? NI_DGRAM : 0);
	return bionic_address_error(getnameinfo(address, length, host, host_size, service, service_size, real));
}

/* ---- spawn.h: bionic's types are pointers, glibc's are structures; the flags are the same ---- */

int bionic_posix_spawnattr_init(posix_spawnattr_t **attributes)
{
	*attributes = malloc(sizeof(**attributes));
	return *attributes ? posix_spawnattr_init(*attributes) : ENOMEM;
}

int bionic_posix_spawnattr_destroy(posix_spawnattr_t **attributes)
{
	posix_spawnattr_destroy(*attributes);
	free(*attributes);
	*attributes = NULL;
	return 0;
}

int bionic_posix_spawn_file_actions_init(posix_spawn_file_actions_t **actions)
{
	*actions = malloc(sizeof(**actions));
	return *actions ? posix_spawn_file_actions_init(*actions) : ENOMEM;
}

int bionic_posix_spawn_file_actions_destroy(posix_spawn_file_actions_t **actions)
{
	posix_spawn_file_actions_destroy(*actions);
	free(*actions);
	*actions = NULL;
	return 0;
}

#define ATTRIBUTE(name, type) \
	int bionic_posix_spawnattr_set##name(posix_spawnattr_t **attributes, type value) \
	{ \
		return posix_spawnattr_set##name(*attributes, value); \
	}
#define ATTRIBUTE_READ(name, type) \
	int bionic_posix_spawnattr_get##name(posix_spawnattr_t *const *attributes, type *value) \
	{ \
		return posix_spawnattr_get##name(*attributes, value); \
	}

ATTRIBUTE(pgroup, pid_t)
ATTRIBUTE_READ(pgroup, pid_t)
ATTRIBUTE_READ(flags, short)
ATTRIBUTE(schedparam, const struct sched_param *)
ATTRIBUTE_READ(schedparam, struct sched_param)
ATTRIBUTE(schedpolicy, int)
ATTRIBUTE_READ(schedpolicy, int)

int bionic_posix_spawnattr_setflags(posix_spawnattr_t **attributes, short flags)
{
	return posix_spawnattr_setflags(*attributes, flags & 0xff); /* without POSIX_SPAWN_CLOEXEC_DEFAULT */
}

/* bionic's sigset_t is the kernel's (the first word of glibc's) on 64-bit processors, sigset64_t on all */
#define KERNEL_SIGNALS 8

#define SIGNAL_ATTRIBUTE(function, name) \
	int bionic_posix_spawnattr_set##function(posix_spawnattr_t **attributes, const void *signals) \
	{ \
		sigset_t real; \
		sigemptyset(&real); \
		memcpy(&real, signals, KERNEL_SIGNALS); \
		return posix_spawnattr_set##name(*attributes, &real); \
	} \
	int bionic_posix_spawnattr_get##function(posix_spawnattr_t *const *attributes, void *signals) \
	{ \
		sigset_t real; \
		int result = posix_spawnattr_get##name(*attributes, &real); \
		memcpy(signals, &real, KERNEL_SIGNALS); \
		return result; \
	}

#ifdef __LP64__
SIGNAL_ATTRIBUTE(sigmask, sigmask)
SIGNAL_ATTRIBUTE(sigdefault, sigdefault)
#endif
SIGNAL_ATTRIBUTE(sigmask64, sigmask)
SIGNAL_ATTRIBUTE(sigdefault64, sigdefault)

int bionic_posix_spawn_file_actions_addopen(posix_spawn_file_actions_t **actions, int fd, const char *path, int flags, mode_t mode)
{
	return posix_spawn_file_actions_addopen(*actions, fd, path, flags, mode);
}

int bionic_posix_spawn_file_actions_addclose(posix_spawn_file_actions_t **actions, int fd)
{
	return posix_spawn_file_actions_addclose(*actions, fd);
}

int bionic_posix_spawn_file_actions_adddup2(posix_spawn_file_actions_t **actions, int fd, int new_fd)
{
	return posix_spawn_file_actions_adddup2(*actions, fd, new_fd);
}

int bionic_posix_spawn_file_actions_addchdir_np(posix_spawn_file_actions_t **actions, const char *path)
{
	return posix_spawn_file_actions_addchdir_np(*actions, path);
}

int bionic_posix_spawn_file_actions_addfchdir_np(posix_spawn_file_actions_t **actions, int fd)
{
	return posix_spawn_file_actions_addfchdir_np(*actions, fd);
}

int bionic_posix_spawn(pid_t *pid, const char *path, posix_spawn_file_actions_t *const *actions, posix_spawnattr_t *const *attributes,
                       char *const argv[], char *const envp[])
{
	return posix_spawn(pid, path, actions ? *actions : NULL, attributes ? *attributes : NULL, argv, envp);
}

int bionic_posix_spawnp(pid_t *pid, const char *file, posix_spawn_file_actions_t *const *actions, posix_spawnattr_t *const *attributes,
                        char *const argv[], char *const envp[])
{
	return posix_spawnp(pid, file, actions ? *actions : NULL, attributes ? *attributes : NULL, argv, envp);
}

/* ---- names that mean something else in glibc ---- */

/* glibc's strerror_r() is the GNU one, which returns the text and may leave the buffer as it is; libc++ aborts at a
 * result it does not know (std::error_code::message(), Luanti) */
int __xpg_strerror_r(int error, char *text, size_t size);

int bionic_strerror_r(int error, char *text, size_t size)
{
	return __xpg_strerror_r(error, text, size);
}

/* bionic's do not change the path they get, and return a buffer of the thread */
char *bionic_basename(const char *path)
{
	static __thread char *buffer;
	if (!buffer && !(buffer = malloc(PATH_MAX)))
		return NULL;
	if (path && strlen(path) >= PATH_MAX) {
		errno = ENAMETOOLONG;
		return NULL;
	}
	return path ? __xpg_basename(strcpy(buffer, path)) : ".";
}

char *bionic_dirname(const char *path)
{
	static __thread char *buffer;
	if (!buffer && !(buffer = malloc(PATH_MAX)))
		return NULL;
	if (path && strlen(path) >= PATH_MAX) {
		errno = ENAMETOOLONG;
		return NULL;
	}
	return path ? dirname(strcpy(buffer, path)) : ".";
}

/* <string.h>'s basename() */
char *bionic___gnu_basename(const char *path)
{
	const char *slash = strrchr(path, '/');
	return (char *)(slash ? slash + 1 : path);
}

/* fpos_t is off_t in bionic, glibc's is longer */
int bionic_fgetpos(FILE *file, off_t *position)
{
	*position = ftello(bionic_file_to_glibc_file(file));
	return *position == -1 ? -1 : 0;
}

int bionic_fgetpos64(FILE *file, off_t *position)
{
	return bionic_fgetpos(file, position);
}

int bionic_fsetpos(FILE *file, const off_t *position)
{
	return fseeko(bionic_file_to_glibc_file(file), *position, SEEK_SET);
}

int bionic_fsetpos64(FILE *file, const off_t *position)
{
	return bionic_fsetpos(file, position);
}

/* ftw.h: the numbers of the kinds of files and of the flags */
static __thread int (*tree_callback)(const char *, const struct stat *, int, struct FTW *);

static int tree_kind(int real)
{
	switch (real) {
		case FTW_DP:
			return 3;
		case FTW_NS:
			return 4;
		case FTW_SL:
			return 5;
		default:
			return real; /* FTW_F, FTW_D, FTW_DNR, FTW_SLN */
	}
}

static int tree_visit(const char *path, const struct stat *status, int kind, struct FTW *place)
{
	return tree_callback(path, status, tree_kind(kind), place);
}

int bionic_nftw(const char *path, int (*callback)(const char *, const struct stat *, int, struct FTW *), int descriptors, int flags)
{
	int (*outer)(const char *, const struct stat *, int, struct FTW *) = tree_callback;
	tree_callback = callback;
	int result = nftw(path, tree_visit, descriptors, (flags & 1 ? FTW_PHYS : 0) | (flags & 2 ? FTW_MOUNT : 0) |
	                                                     (flags & 4 ? FTW_DEPTH : 0) | (flags & 8 ? FTW_CHDIR : 0));
	tree_callback = outer;
	return result;
}

int bionic_nftw64(const char *path, int (*callback)(const char *, const struct stat *, int, struct FTW *), int descriptors, int flags)
{
	return bionic_nftw(path, callback, descriptors, flags);
}

/* ---- functions that glibc does not have ---- */

size_t bionic___freadahead(FILE *file)
{
	file = bionic_file_to_glibc_file(file);
	return file->_IO_read_end - file->_IO_read_ptr;
}

void bionic___fseterr(FILE *file)
{
	bionic_file_to_glibc_file(file)->_flags |= 0x20; /* _IO_ERR_SEEN */
}

FILE *funopen(const void *, int (*)(void *, char *, int), int (*)(void *, const char *, int), off_t (*)(void *, off_t, int), int (*)(void *));

FILE *bionic_funopen64(const void *cookie, int (*read)(void *, char *, int), int (*write)(void *, const char *, int),
                       off_t (*seek)(void *, off_t, int), int (*close)(void *))
{
	return funopen(cookie, read, write, seek, close);
}

int bionic_isfinite(double value) { return __builtin_isfinite(value); }
int bionic_isfinitef(float value) { return __builtin_isfinite(value); }
int bionic_isfinitel(long double value) { return __builtin_isfinite(value); }
int bionic___isfinitel(long double value) { return __builtin_isfinite(value); }
int bionic_isnormal(double value) { return isnormal(value); }
int bionic_isnormalf(float value) { return isnormal(value); }
int bionic_isnormall(long double value) { return isnormal(value); }
int bionic___isnormal(double value) { return isnormal(value); }
int bionic___isnormalf(float value) { return isnormal(value); }
int bionic___isnormall(long double value) { return isnormal(value); }
double bionic_gamma_r(double value, int *sign) { return lgamma_r(value, sign); }
float bionic_gammaf_r(float value, int *sign) { return lgammaf_r(value, sign); }

int bionic_tcgetwinsize(int fd, struct winsize *size)
{
	return ioctl(fd, TIOCGWINSZ, size);
}

int bionic_tcsetwinsize(int fd, const struct winsize *size)
{
	return ioctl(fd, TIOCSWINSZ, size);
}

size_t bionic_mbsrtowcs_l(wchar_t *to, const char **from, size_t count, mbstate_t *state, locale_t locale)
{
	locale_t before = uselocale(locale);
	size_t result = mbsrtowcs(to, from, count, state);
	uselocale(before);
	return result;
}

size_t bionic_wcsrtombs_l(char *to, const wchar_t **from, size_t count, mbstate_t *state, locale_t locale)
{
	locale_t before = uselocale(locale);
	size_t result = wcsrtombs(to, from, count, state);
	uselocale(before);
	return result;
}

int __cxa_at_quick_exit(void (*function)(void *), void *library);

int bionic_at_quick_exit(void (*function)(void))
{
	return __cxa_at_quick_exit((void (*)(void *))function, NULL);
}

/* the functions for bionic's sigset64_t, which is the kernel's: the first word of glibc's sigset_t */

static sigset_t *signals_in(const uint64_t *signals, sigset_t *real)
{
	if (!signals)
		return NULL;
	sigemptyset(real);
	memcpy(real, signals, KERNEL_SIGNALS);
	return real;
}

static int signals_out(int result, const sigset_t *real, uint64_t *signals)
{
	if (signals && result != -1)
		memcpy(signals, real, KERNEL_SIGNALS);
	return result;
}

int bionic_sigemptyset64(uint64_t *signals)
{
	*signals = 0;
	return 0;
}

int bionic_sigfillset64(uint64_t *signals)
{
	*signals = ~(uint64_t)0;
	return 0;
}

static bool signal_bit(int signal, uint64_t *bit)
{
	if (signal < 1 || signal > 64) {
		errno = EINVAL;
		return false;
	}
	*bit = (uint64_t)1 << (signal - 1);
	return true;
}

int bionic_sigaddset64(uint64_t *signals, int signal)
{
	uint64_t bit;
	if (!signal_bit(signal, &bit))
		return -1;
	*signals |= bit;
	return 0;
}

int bionic_sigdelset64(uint64_t *signals, int signal)
{
	uint64_t bit;
	if (!signal_bit(signal, &bit))
		return -1;
	*signals &= ~bit;
	return 0;
}

int bionic_sigismember64(const uint64_t *signals, int signal)
{
	uint64_t bit;
	return signal_bit(signal, &bit) ? !!(*signals & bit) : -1;
}

int bionic_sigprocmask64(int how, const uint64_t *signals, uint64_t *before)
{
	sigset_t new, old;
	return signals_out(sigprocmask(how, signals_in(signals, &new), &old), &old, before);
}

int bionic_pthread_sigmask64(int how, const uint64_t *signals, uint64_t *before)
{
	sigset_t new, old;
	int result = pthread_sigmask(how, signals_in(signals, &new), &old);
	if (!result)
		signals_out(0, &old, before);
	return result;
}

int bionic_sigpending64(uint64_t *signals)
{
	sigset_t real;
	return signals_out(sigpending(&real), &real, signals);
}

int bionic_sigsuspend64(const uint64_t *signals)
{
	sigset_t real;
	return sigsuspend(signals_in(signals, &real));
}

int bionic_sigwait64(const uint64_t *signals, int *signal)
{
	sigset_t real;
	return sigwait(signals_in(signals, &real), signal);
}

int bionic_sigwaitinfo64(const uint64_t *signals, siginfo_t *info)
{
	sigset_t real;
	return sigwaitinfo(signals_in(signals, &real), info);
}

int bionic_sigtimedwait64(const uint64_t *signals, siginfo_t *info, const struct timespec *timeout)
{
	sigset_t real;
	return sigtimedwait(signals_in(signals, &real), info, timeout);
}

int bionic_signalfd64(int fd, const uint64_t *signals, int flags)
{
	sigset_t real;
	return signalfd(fd, signals_in(signals, &real), flags);
}

int bionic_ppoll64(struct pollfd *fds, nfds_t count, const struct timespec *timeout, const uint64_t *signals)
{
	sigset_t real;
	return ppoll(fds, count, timeout, signals_in(signals, &real));
}

int bionic_pselect64(int count, fd_set *read, fd_set *write, fd_set *error, const struct timespec *timeout, const uint64_t *signals)
{
	sigset_t real;
	return pselect(count, read, write, error, timeout, signals_in(signals, &real));
}

int bionic_epoll_pwait64(int fd, struct epoll_event *events, int count, int timeout, const uint64_t *signals)
{
	sigset_t real;
	return epoll_pwait(fd, events, count, timeout, signals_in(signals, &real));
}

int bionic_epoll_pwait2_64(int fd, struct epoll_event *events, int count, const struct timespec *timeout, const uint64_t *signals)
{
	sigset_t real;
	return epoll_pwait2(fd, events, count, timeout, signals_in(signals, &real));
}

int bionic___ppoll64_chk(struct pollfd *fds, nfds_t count, const struct timespec *timeout, const uint64_t *signals, size_t size)
{
	if (size / sizeof(*fds) < count)
		abort();
	return bionic_ppoll64(fds, count, timeout, signals);
}

/* the functions that bionic has and glibc has not, or only in newer versions; the structure is the kernel's */
int bionic_sched_setattr(pid_t pid, const void *attributes, unsigned int flags)
{
	return syscall(SYS_sched_setattr, pid, attributes, flags);
}

int bionic_sched_getattr(pid_t pid, void *attributes, unsigned int size, unsigned int flags)
{
	return syscall(SYS_sched_getattr, pid, attributes, size, flags);
}

int bionic_mseal(void *address, size_t size, unsigned long flags)
{
	return syscall(462, address, size, flags);
}

void *bionic_memset_explicit(void *destination, int value, size_t size)
{
	memset(destination, value, size);
	__asm__ volatile("" : : "r"(destination) : "memory");
	return destination;
}

#ifdef __LP64__
/* the same structure as sigaction()'s on 64-bit processors */
int bionic_sigaction(int signal, const void *action, void *before);

int bionic_sigaction64(int signal, const void *action, void *before)
{
	return bionic_sigaction(signal, action, before);
}
#endif

#ifdef __GLIBC__
/* bionic's struct mallinfo has the fields of glibc's as size_t, like glibc's mallinfo2 */
struct mallinfo2 bionic_mallinfo(void)
{
	return mallinfo2();
}

/* bionic: mtx_plain 1, mtx_recursive 2, mtx_timed 4; glibc: 0, 1, 2 */
int bionic_mtx_init(mtx_t *mutex, int type)
{
	return mtx_init(mutex, (type & 2 ? mtx_recursive : mtx_plain) | (type & 4 ? mtx_timed : mtx_plain));
}
#endif
