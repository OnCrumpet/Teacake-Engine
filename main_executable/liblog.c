/*
 * Android's liblog for the programs that bionic_exec runs. ART's own one would bring the desktop's C++ library with
 * it, which must not get in the way of the program's. There is no log daemon here, and a program's own output must
 * stay as it is: the messages are dropped, or go to stderr with BIONIC_EXEC_LOG=1.
 */
#include <stdarg.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static bool enabled(void)
{
	const char *value = getenv("BIONIC_EXEC_LOG");
	return value && !strcmp(value, "1");
}

int __android_log_write(int priority, const char *tag, const char *text)
{
	if (enabled())
		fprintf(stderr, "%c/%s: %s\n", priority >= 0 && priority < 9 ? "??VDIWEFS"[priority] : '?', tag ? tag : "", text);
	return 1;
}

int __android_log_buf_write(int buffer, int priority, const char *tag, const char *text)
{
	return __android_log_write(priority, tag, text);
}

int __android_log_vprint(int priority, const char *tag, const char *format, va_list arguments)
{
	char text[1024];
	vsnprintf(text, sizeof(text), format, arguments);
	return __android_log_write(priority, tag, text);
}

int __android_log_print(int priority, const char *tag, const char *format, ...)
{
	va_list arguments;
	va_start(arguments, format);
	int result = __android_log_vprint(priority, tag, format, arguments);
	va_end(arguments);
	return result;
}

int __android_log_buf_print(int buffer, int priority, const char *tag, const char *format, ...)
{
	va_list arguments;
	va_start(arguments, format);
	int result = __android_log_vprint(priority, tag, format, arguments);
	va_end(arguments);
	return result;
}

int __android_log_is_loggable(int priority, const char *tag, int default_priority)
{
	return priority >= default_priority;
}

int __android_log_is_loggable_len(int priority, const char *tag, size_t length, int default_priority)
{
	return priority >= default_priority;
}

void __attribute__((noreturn)) __android_log_assert(const char *condition, const char *tag, const char *format, ...)
{
	char text[1024];
	if (format) {
		va_list arguments;
		va_start(arguments, format);
		vsnprintf(text, sizeof(text), format, arguments);
		va_end(arguments);
	} else {
		snprintf(text, sizeof(text), "Assertion failed: %s", condition ? condition : "unspecified");
	}
	fprintf(stderr, "%s: %s\n", tag ? tag : "", text);
	abort();
}

/* messages for the platform's own security log */
int __android_log_error_write(int tag, const char *subtag, int uid, const char *data, unsigned length)
{
	return 0;
}
