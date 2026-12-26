#include <errno.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <stdarg.h>
#include <stdio.h>
#include <wchar.h>

#include "libc-stdio.h"

// Bionic standard stream support pre-M Android
// Post-M it's saner and they point to stdin/stdout/stderr symbols instead
const struct bionic___sFILE bionic___sF[3] = {
    {{'s', 't', 'd', 'i', 'n'}},
    {{'s', 't', 'd', 'o', 'u', 't'}},
    {{'s', 't', 'd', 'e', 'r', 'r'}}};

// these only exist in bionic AFAICT

int __srget(FILE *fp)
{
	return fgetc(bionic_file_to_glibc_file(fp));
}

int __swbuf(int c, FILE *fp)
{
	return fputc(c, bionic_file_to_glibc_file(fp));
}

// libstdc++ uses these directly for standard streams, thus we need to wrap em
// and IO_file wraps aren't enough.

int bionic_fflush(FILE *f)
{
	return fflush(bionic_file_to_glibc_file(f));
}

size_t
bionic_fwrite(const void *ptr, size_t size, size_t nmemb, FILE *stream)
{
	return fwrite(ptr, size, nmemb, bionic_file_to_glibc_file(stream));
}

int bionic_putc(int ch, FILE *f)
{
	return putc(ch, bionic_file_to_glibc_file(f));
}

#ifdef __GLIBC__

// Pre-M code (e.g. libvlc) passes &__sF[n] to the stdio functions. glibc reads the FILE structure itself before
// any vtable call (fputc() checks the write buffer and calls __overflow(), which aborts with "invalid stdio
// handle"), so every function that may get a standard stream maps it, as on musl (libc-musl.c).

int bionic_fputc(int c, FILE *f) { return fputc(c, bionic_file_to_glibc_file(f)); }
int bionic_fputc_unlocked(int c, FILE *f) { return fputc_unlocked(c, bionic_file_to_glibc_file(f)); }
int bionic_putc_unlocked(int c, FILE *f) { return putc_unlocked(c, bionic_file_to_glibc_file(f)); }
int bionic_fputs(const char *s, FILE *f) { return fputs(s, bionic_file_to_glibc_file(f)); }
wint_t bionic_fputwc(wchar_t c, FILE *f) { return fputwc(c, bionic_file_to_glibc_file(f)); }
int bionic_vfprintf(FILE *f, const char *fmt, va_list ap) { return vfprintf(bionic_file_to_glibc_file(f), fmt, ap); }
int bionic_fprintf(FILE *f, const char *fmt, ...)
{
	va_list ap;
	va_start(ap, fmt);
	int ret = vfprintf(bionic_file_to_glibc_file(f), fmt, ap);
	va_end(ap);
	return ret;
}
int bionic_fgetc(FILE *f) { return fgetc(bionic_file_to_glibc_file(f)); }
int bionic_getc(FILE *f) { return getc(bionic_file_to_glibc_file(f)); }
int bionic_getc_unlocked(FILE *f) { return getc_unlocked(bionic_file_to_glibc_file(f)); }
int bionic_ungetc(int c, FILE *f) { return ungetc(c, bionic_file_to_glibc_file(f)); }
int bionic_fileno(FILE *f) { return fileno(bionic_file_to_glibc_file(f)); }
int bionic_ferror(FILE *f) { return ferror(bionic_file_to_glibc_file(f)); }
int bionic_feof(FILE *f) { return feof(bionic_file_to_glibc_file(f)); }
void bionic_clearerr(FILE *f) { clearerr(bionic_file_to_glibc_file(f)); }
void bionic_flockfile(FILE *f) { flockfile(bionic_file_to_glibc_file(f)); }
void bionic_funlockfile(FILE *f) { funlockfile(bionic_file_to_glibc_file(f)); }
int bionic_setvbuf(FILE *f, char *buf, int mode, size_t size) { return setvbuf(bionic_file_to_glibc_file(f), buf, mode, size); }
void bionic_setbuf(FILE *f, char *buf) { setbuf(bionic_file_to_glibc_file(f), buf); }
int bionic_fclose(FILE *f) { return fclose(bionic_file_to_glibc_file(f)); }
/* BOINC's client sends its stderr to a file this way */
FILE *bionic_freopen(const char *path, const char *mode, FILE *f) { return freopen(path, mode, bionic_file_to_glibc_file(f)) ? f : NULL; }
FILE *bionic_freopen64(const char *path, const char *mode, FILE *f) { return freopen(path, mode, bionic_file_to_glibc_file(f)) ? f : NULL; }
size_t bionic_fread(void *ptr, size_t size, size_t nmemb, FILE *f) { return fread(ptr, size, nmemb, bionic_file_to_glibc_file(f)); }
char *bionic_fgets(char *s, int n, FILE *f) { return fgets(s, n, bionic_file_to_glibc_file(f)); }
wint_t bionic_fgetwc(FILE *f) { return fgetwc(bionic_file_to_glibc_file(f)); }
wint_t bionic_getwc(FILE *f) { return fgetwc(bionic_file_to_glibc_file(f)); }
wint_t bionic_putwc(wchar_t c, FILE *f) { return fputwc(c, bionic_file_to_glibc_file(f)); }
int bionic_fputws(const wchar_t *s, FILE *f) { return fputws(s, bionic_file_to_glibc_file(f)); }
int bionic_fwide(FILE *f, int mode) { return fwide(bionic_file_to_glibc_file(f), mode); }
int bionic_vfwprintf(FILE *f, const wchar_t *fmt, va_list ap) { return vfwprintf(bionic_file_to_glibc_file(f), fmt, ap); }
int bionic_fwprintf(FILE *f, const wchar_t *fmt, ...)
{
	va_list ap;
	va_start(ap, fmt);
	int ret = vfwprintf(bionic_file_to_glibc_file(f), fmt, ap);
	va_end(ap);
	return ret;
}
int bionic_vfscanf(FILE *f, const char *fmt, va_list ap) { return vfscanf(bionic_file_to_glibc_file(f), fmt, ap); }
int bionic_fscanf(FILE *f, const char *fmt, ...)
{
	va_list ap;
	va_start(ap, fmt);
	int ret = vfscanf(bionic_file_to_glibc_file(f), fmt, ap);
	va_end(ap);
	return ret;
}
int bionic_fseek(FILE *f, long offset, int whence) { return fseek(bionic_file_to_glibc_file(f), offset, whence); }
int bionic_fseeko(FILE *f, off_t offset, int whence) { return fseeko(bionic_file_to_glibc_file(f), offset, whence); }
long bionic_ftell(FILE *f) { return ftell(bionic_file_to_glibc_file(f)); }
off_t bionic_ftello(FILE *f) { return ftello(bionic_file_to_glibc_file(f)); }
void bionic_rewind(FILE *f) { rewind(bionic_file_to_glibc_file(f)); }
ssize_t bionic_getline(char **line, size_t *size, FILE *f) { return getline(line, size, bionic_file_to_glibc_file(f)); }
ssize_t bionic_getdelim(char **line, size_t *size, int delimiter, FILE *f) { return getdelim(line, size, delimiter, bionic_file_to_glibc_file(f)); }
void bionic_setlinebuf(FILE *f) { setlinebuf(bionic_file_to_glibc_file(f)); }
void bionic_setbuffer(FILE *f, char *buf, int size) { setbuffer(bionic_file_to_glibc_file(f), buf, size); }
int bionic_ftrylockfile(FILE *f) { return ftrylockfile(bionic_file_to_glibc_file(f)); }

// Wrapping internal glibc VTABLE functions to handle bionic's pre-M crap
// We define __real_IO_file_xsputn in libc.c so linker will link our library,
// it's not used however for anything.

// no such luck with bionic, we need to wrap every single function that gets passed a FILE *

extern size_t __real_IO_file_xsputn(FILE *f, const void *buf, size_t n);

size_t __wrap_IO_file_xsputn(FILE *f, const void *buf, size_t n)
{
	return __real_IO_file_xsputn(bionic_file_to_glibc_file(f), buf, n);
}

#endif

/* bionic's vswprintf() (OpenBSD's) formats through fputwc(), which converts each wide character with wcrtomb():
 * a character that is no Unicode scalar value (above 0x10ffff, or a surrogate) is an encoding error (EILSEQ), and
 * then nothing is written to s. glibc copies such characters as they are. Apps built with -fshort-wchar (Microsoft
 * Office: 2-byte L"%d") hand swprintf() a format whose characters are pairs of UTF-16 units; on Android the call
 * fails without writing, with glibc it writes n 4-byte characters into a buffer of n 2-byte ones. */
static int bionic_wide_valid(const wchar_t *s, size_t len)
{
	for (size_t i = 0; i < len; i++)
		if ((uint32_t)s[i] > 0x10ffff || ((uint32_t)s[i] >= 0xd800 && (uint32_t)s[i] <= 0xdfff))
			return 0;
	return 1;
}

int bionic_vswprintf(wchar_t *restrict s, size_t n, const wchar_t *restrict fmt, va_list ap)
{
	if (n == 0) {
		errno = EINVAL;
		return -1;
	}
	if (n > SIZE_MAX / sizeof(wchar_t)) {
		errno = EOVERFLOW;
		return -1;
	}
	wchar_t *tmp = malloc(n * sizeof(wchar_t));
	if (!tmp)
		return -1;
	int ret = vswprintf(tmp, n, fmt, ap);
	int saved_errno = errno;
	size_t len = ret >= 0 ? (size_t)ret : wcsnlen(tmp, n - 1);
	if (!bionic_wide_valid(tmp, len)) {
		free(tmp);
		errno = EILSEQ;
		return -1;
	}
	memcpy(s, tmp, len * sizeof(wchar_t));
	s[len] = L'\0';
	free(tmp);
	if (ret < 0)
		errno = saved_errno == EILSEQ ? EILSEQ : EOVERFLOW;
	return ret;
}

int bionic_swprintf(wchar_t *restrict s, size_t n, const wchar_t *restrict fmt, ...)
{
	va_list ap;
	va_start(ap, fmt);
	int ret = bionic_vswprintf(s, n, fmt, ap);
	va_end(ap);
	return ret;
}
