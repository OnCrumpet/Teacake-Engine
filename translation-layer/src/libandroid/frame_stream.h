#ifndef FRAME_STREAM_H
#define FRAME_STREAM_H

#include <glib.h>
#include <gtk/gtk.h>
#include <stdint.h>
#include <sys/types.h>

#include "../api-impl-jni/widgets/android_view_SurfaceView.h"

/* The way of a Vulkan swapchain's frames to the SurfaceView widget that shows them: what the BufferQueue between the
 * app and SurfaceFlinger is on Android. The functions may be called in any thread. */

/* one more than GTK, the compositor, the graphics card and the app can hold together */
#define FRAME_STREAM_MAX_IMAGES 5

/* the memory of an image that the graphics card shares with GTK */
struct frame_planes {
	int fd; /* a dmabuf */
	int width, height;
	uint64_t modifier;
	uint32_t n_planes;
	uint32_t offset[4], stride[4];
};

struct frame_stream;

/* every_frame: each frame is shown (VK_PRESENT_MODE_FIFO_KHR), else a newer one replaces one that waits (MAILBOX) */
struct frame_stream *frame_stream_new(SurfaceViewWidget *widget, guint num_images, gboolean every_frame);
/* takes the file descriptor */
void frame_stream_set_planes(struct frame_stream *stream, guint index, const struct frame_planes *planes);
/* an image for the app to draw into, once there is one and the frames before are on their way: its index; -1 after
 * timeout_ns without one; -2 if GTK can't show the images */
int frame_stream_acquire(struct frame_stream *stream, uint64_t timeout_ns);
/* from atl_main_thread_in_app(): a thread in frame_stream_acquire() may not get to wait for the main thread */
void frame_stream_main_thread_in_app(void);
/* the app has drawn; the image is shown once the graphics card is done with it, which is when ready_fd (a sync file,
 * taken; -1 for at once) can be read */
void frame_stream_present(struct frame_stream *stream, guint index, int ready_fd);
/* the same with a copy of the image, which is free again at once; takes the texture */
void frame_stream_present_copy(struct frame_stream *stream, guint index, GdkTexture *texture);
/* the image is not shown */
void frame_stream_cancel(struct frame_stream *stream, guint index);
/* the last frame stays until another one comes; the images may be destroyed now */
void frame_stream_close(struct frame_stream *stream);

/* the modifiers (of uint64_t) of the 32-bit RGB dmabufs that GTK shows, NULL if it shows none */
const GArray *frame_stream_modifiers(void);
/* the graphics card that GTK draws with (the render node in /dev/dri), 0 if it is not known */
dev_t frame_stream_render_node(void);
/* learns both; on the main thread, before the app gets a surface */
void frame_stream_prepare(GdkDisplay *display);

#endif
