#pragma once
/* Android's log macros for Minikin */
#include <glib.h>

#include <cstdlib>
#define ALOGD(...) ((void)0)
#define ALOGW(...) g_printerr("minikin: " __VA_ARGS__), g_printerr("\n")
#define ALOGE(...) g_printerr("minikin: " __VA_ARGS__), g_printerr("\n")
#define LOG_ALWAYS_FATAL_IF(cond, ...) ((cond) ? abort() : (void)0)
#define ATRACE_CALL() ((void)0)
