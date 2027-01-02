#ifndef CHOREOGRAPHER_H
#define CHOREOGRAPHER_H

#include <stdbool.h>
#include <stdint.h>

/* The vsync of the app: the rhythm of its window's frame clock (choreographer.c). Times are CLOCK_MONOTONIC in ns. */

/* where in the interval between two frames of the window the app's frames begin. The Java one shares the main thread
 * with GTK, which paints first; native threads draw meanwhile and wait until GTK has handed on the input, which on a
 * slow computer comes after the painting. */
#define ATL_VSYNC_PHASE_JAVA   0.25
#define ATL_VSYNC_PHASE_NATIVE 0.5

/* the window's frame clock begins a frame */
void atl_vsync_tick(int64_t frame_time);
int64_t atl_vsync_period(void);
void atl_vsync_set_period(int64_t period);
/* when the next frame of the app begins, not before due; last is the time of its last frame, 0 if there was none */
int64_t atl_vsync_next(int64_t last, int64_t due, double phase);

/* around the main thread's calls of the app that may wait for a lock which the app's render thread holds in
 * eglSwapBuffers() (egl.c) */
void atl_main_thread_in_app(bool in_app);
/* since when it is (g_get_monotonic_time()), or 0; on any thread */
int64_t atl_main_thread_in_app_since(void);

/* on the main thread: what the app has drawn goes to its widgets now (egl.c) */
void atl_show_frames(void);

#endif
