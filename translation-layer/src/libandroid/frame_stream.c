/*
 * The frames of a Vulkan swapchain on their way to a SurfaceView widget of this process (frame_stream.h).
 *
 * AOSP: vkQueuePresentKHR() queues the buffer with the fence of its drawing into the window's BufferQueue, and
 * SurfaceFlinger shows it at the first vsync after the fence; the buffer comes back when the next one is shown. Here
 * the main thread takes SurfaceFlinger's part: the image is a dmabuf, which GTK shows as it is, in the best case
 * without drawing at all (GtkGraphicsOffload hands it to the compositor). Neither the app nor the main thread waits
 * for the graphics card. What limits a game's speed is frame_stream_acquire(), as dequeueBuffer() does on Android.
 */

#include <poll.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <gdk/gdk.h>
#include <gdk/wayland/gdkwayland.h>
#include <gdk/x11/gdkx.h>
#include <glib-unix.h>

#include "choreographer.h"
#include "frame_stream.h"

/* DRM_FORMAT_XBGR8888/ABGR8888, VK_FORMAT_R8G8B8A8_* in memory */
#define FOURCC_OPAQUE 0x34324258
#define FOURCC_ALPHA  0x34324241

/* before the app's other work on the main thread, as the frames of eglSwapBuffers() (egl.c) */
#define PRIORITY (G_PRIORITY_HIGH_IDLE + 20)

/* A window that isn't drawn (minimized) gives no image back. Then a waiting frame is dropped after this time, which
 * slows the app down without stopping it. */
#define NOT_SHOWN_US 100000
/* The same while the main thread is in the app's code for input or for its surface: it may be waiting there for the
 * thread that draws (wait_for_frame() in egl.c). An app built on android_native_app_glue.h does in each
 * onNativeWindowDestroyed(). */
#define MAIN_THREAD_STUCK_US 500
#define DROP_AGAIN_US 2000

enum image_state {
	IMAGE_FREE,
	IMAGE_ACQUIRED, /* the app draws into it */
	IMAGE_QUEUED,
	IMAGE_SHOWN, /* GTK or the compositor reads it */
};

struct frame {
	gint refcount;
	struct frame_stream *stream;
	guint index;
	GdkTexture *copy; /* of the image's pixels, instead of the image */
	gboolean ready; /* the graphics card is done with it, and the main thread knows */
	int ready_fd; /* -1 once the main thread has seen it */
};

/* of all streams */
static GMutex lock;
static GCond changed;

struct frame_stream {
	gint refcount;
	SurfaceViewWidget *widget;
	gboolean every_frame;
	gboolean closed;
	gboolean failed;
	gboolean waits_for_widget; /* the frame that the widget has is not drawn yet. Main thread only */
	guint num_images;
	struct {
		enum image_state state;
		struct frame_planes planes;
	} images[FRAME_STREAM_MAX_IMAGES];
	GQueue queue; /* of struct frame, the oldest first */
};

static GArray *shown_modifiers;
static dev_t render_node;

dev_t frame_stream_render_node(void)
{
	return render_node;
}

#ifndef EGL_DRM_RENDER_NODE_FILE_EXT
#define EGL_DRM_RENDER_NODE_FILE_EXT 0x3377
#endif

#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wdeprecated-declarations" // X11
/* the desktop's card, which GTK takes too, with each of its renderers */
static dev_t find_render_node(GdkDisplay *display)
{
	EGLDisplay egl = EGL_NO_DISPLAY;
	if (GDK_IS_WAYLAND_DISPLAY(display))
		egl = gdk_wayland_display_get_egl_display(display);
	else if (GDK_IS_X11_DISPLAY(display))
		egl = gdk_x11_display_get_egl_display(display);
	PFNEGLQUERYDISPLAYATTRIBEXTPROC query_display = (PFNEGLQUERYDISPLAYATTRIBEXTPROC)eglGetProcAddress("eglQueryDisplayAttribEXT");
	PFNEGLQUERYDEVICESTRINGEXTPROC query_device = (PFNEGLQUERYDEVICESTRINGEXTPROC)eglGetProcAddress("eglQueryDeviceStringEXT");
	EGLAttrib device;
	if (!egl || !query_display || !query_device || !query_display(egl, EGL_DEVICE_EXT, &device))
		return 0;
	const char *extensions = query_device((EGLDeviceEXT)device, EGL_EXTENSIONS);
	if (!extensions || !strstr(extensions, "EGL_EXT_device_drm_render_node"))
		return 0;
	const char *path = query_device((EGLDeviceEXT)device, EGL_DRM_RENDER_NODE_FILE_EXT);
	struct stat node;
	return path && !stat(path, &node) ? node.st_rdev : 0;
}
#pragma GCC diagnostic pop

const GArray *frame_stream_modifiers(void)
{
	return g_atomic_pointer_get(&shown_modifiers);
}

void frame_stream_prepare(GdkDisplay *display)
{
	if (shown_modifiers)
		return;
	GArray *modifiers = g_array_new(FALSE, FALSE, sizeof(uint64_t));
	GdkDmabufFormats *formats = gdk_display_get_dmabuf_formats(display);
	for (gsize i = 0; i < gdk_dmabuf_formats_get_n_formats(formats); i++) {
		guint32 fourcc;
		guint64 modifier;
		gdk_dmabuf_formats_get_format(formats, i, &fourcc, &modifier);
		if (fourcc == FOURCC_OPAQUE && gdk_dmabuf_formats_contains(formats, FOURCC_ALPHA, modifier))
			g_array_append_val(modifiers, modifier);
	}
	render_node = find_render_node(display);
	g_atomic_pointer_set(&shown_modifiers, modifiers);
}

static struct frame_stream *stream_ref(struct frame_stream *stream)
{
	g_atomic_int_inc(&stream->refcount);
	return stream;
}

static gboolean unref_widget(gpointer widget)
{
	g_object_unref(widget);
	return G_SOURCE_REMOVE;
}

static void stream_unref(struct frame_stream *stream)
{
	if (!g_atomic_int_dec_and_test(&stream->refcount))
		return;
	for (guint i = 0; i < stream->num_images; i++)
		if (stream->images[i].planes.fd >= 0)
			close(stream->images[i].planes.fd);
	g_idle_add(unref_widget, stream->widget); // GTK's objects end on the main thread
	g_free(stream);
}

static void frame_unref(struct frame *frame)
{
	if (!g_atomic_int_dec_and_test(&frame->refcount))
		return;
	g_clear_object(&frame->copy);
	stream_unref(frame->stream);
	g_free(frame);
}

/* `lock` is held: a frame that is never shown, already out of the queue */
static void drop_frame(struct frame *frame)
{
	struct frame_stream *stream = frame->stream;
	if (!frame->copy) {
		stream->images[frame->index].state = IMAGE_FREE;
		g_cond_broadcast(&changed);
	}
	frame_unref(frame);
}

struct frame_stream *frame_stream_new(SurfaceViewWidget *widget, guint num_images, gboolean every_frame)
{
	struct frame_stream *stream = g_new0(struct frame_stream, 1);
	stream->refcount = 1;
	g_queue_init(&stream->queue);
	stream->widget = g_object_ref(widget);
	stream->num_images = num_images;
	stream->every_frame = every_frame;
	for (guint i = 0; i < num_images; i++)
		stream->images[i].planes.fd = -1;
	return stream;
}

void frame_stream_set_planes(struct frame_stream *stream, guint index, const struct frame_planes *planes)
{
	stream->images[index].planes = *planes;
}

static gboolean is_drawn(const struct frame *frame)
{
	return frame->ready || frame->ready_fd < 0 || poll(&(struct pollfd){.fd = frame->ready_fd, .events = POLLIN}, 1, 0) > 0;
}

void frame_stream_main_thread_in_app(void)
{
	g_mutex_lock(&lock);
	g_cond_broadcast(&changed);
	g_mutex_unlock(&lock);
}

int frame_stream_acquire(struct frame_stream *stream, uint64_t timeout_ns)
{
	const gint64 start = g_get_monotonic_time();
	const gint64 end = timeout_ns / 1000 < G_MAXINT64 / 2 ? start + (gint64)(timeout_ns / 1000) : G_MAXINT64;
	gint64 drop = start + NOT_SHOWN_US, drop_stuck = 0;
	int index = -1;
	g_mutex_lock(&lock);
	for (;;) {
		if (stream->failed) {
			index = -2;
			break;
		}
		/* the frame that the graphics card draws and the one that waits for its turn. More would only be older
		 * when they are seen */
		gboolean full = stream->every_frame && stream->queue.length >= 2;
		for (guint i = 0; i < stream->num_images && index < 0 && !full; i++)
			if (stream->images[i].state == IMAGE_FREE)
				index = i;
		gint64 now = g_get_monotonic_time();
		if (index >= 0 || now >= end)
			break;
		gint64 in_app_since = atl_main_thread_in_app_since();
		gint64 until = in_app_since ? MIN(drop, MAX(in_app_since + MAIN_THREAD_STUCK_US, drop_stuck)) : drop;
		if (now < until) {
			g_cond_wait_until(&changed, &lock, MIN(until, end));
			continue;
		}
		struct frame *oldest = g_queue_peek_head(&stream->queue);
		if (oldest && is_drawn(oldest))
			drop_frame(g_queue_pop_head(&stream->queue));
		drop_stuck = now + DROP_AGAIN_US;
		drop = now + NOT_SHOWN_US;
	}
	if (index >= 0)
		stream->images[index].state = IMAGE_ACQUIRED;
	g_mutex_unlock(&lock);
	return index;
}

static void show_next(struct frame_stream *stream);

static gboolean show_next_idle(gpointer data)
{
	show_next(data);
	return G_SOURCE_REMOVE;
}

/* the widget is drawn with the last frame, so the next one may come. Not right now, in the middle of the drawing */
static void frame_drawn(SurfaceViewWidget *widget)
{
	struct frame_stream *stream = widget->frame_callback_data;
	widget->frame_callback_data = NULL;
	stream->waits_for_widget = FALSE;
	g_idle_add_full(PRIORITY, show_next_idle, stream, (GDestroyNotify)stream_unref);
}

struct shown_image {
	struct frame_stream *stream;
	guint index;
};

static void image_released(gpointer data)
{
	struct shown_image *shown = data;
	struct frame_stream *stream = shown->stream;
	g_mutex_lock(&lock);
	stream->images[shown->index].state = IMAGE_FREE;
	g_cond_broadcast(&changed);
	g_mutex_unlock(&lock);
	stream_unref(stream);
	g_free(shown);
}

static GdkTexture *image_texture(struct frame_stream *stream, guint index)
{
	const struct frame_planes *planes = &stream->images[index].planes;
	GdkDmabufTextureBuilder *builder = gdk_dmabuf_texture_builder_new();
	gdk_dmabuf_texture_builder_set_display(builder, gtk_widget_get_display(GTK_WIDGET(stream->widget)));
	gdk_dmabuf_texture_builder_set_width(builder, planes->width);
	gdk_dmabuf_texture_builder_set_height(builder, planes->height);
	/* there is black behind a surface that is not translucent: the same as no alpha, as its pixels are premultiplied */
	gdk_dmabuf_texture_builder_set_fourcc(builder, stream->widget->translucent ? FOURCC_ALPHA : FOURCC_OPAQUE);
	gdk_dmabuf_texture_builder_set_modifier(builder, planes->modifier);
	gdk_dmabuf_texture_builder_set_premultiplied(builder, TRUE);
	gdk_dmabuf_texture_builder_set_n_planes(builder, planes->n_planes);
	for (uint32_t i = 0; i < planes->n_planes; i++) {
		gdk_dmabuf_texture_builder_set_fd(builder, i, planes->fd);
		gdk_dmabuf_texture_builder_set_offset(builder, i, planes->offset[i]);
		gdk_dmabuf_texture_builder_set_stride(builder, i, planes->stride[i]);
	}
	struct shown_image *shown = g_new(struct shown_image, 1);
	shown->stream = stream_ref(stream);
	shown->index = index;
	GError *error = NULL;
	GdkTexture *texture = gdk_dmabuf_texture_builder_build(builder, image_released, shown, &error);
	g_object_unref(builder);
	if (!texture) {
		fprintf(stderr, "vkQueuePresentKHR: GTK does not show the image: %s\n", error->message);
		g_error_free(error);
		image_released(shown);
	}
	return texture;
}

/* on the main thread: the oldest frame goes to the widget, if the one before was drawn */
static void show_next(struct frame_stream *stream)
{
	if (stream->waits_for_widget)
		return;
	g_mutex_lock(&lock);
	struct frame *frame = g_queue_peek_head(&stream->queue);
	if (stream->closed || !frame || !frame->ready) {
		g_mutex_unlock(&lock);
		return;
	}
	g_queue_pop_head(&stream->queue);
	if (!frame->copy)
		stream->images[frame->index].state = IMAGE_SHOWN;
	g_cond_broadcast(&changed); // the queue is shorter
	g_mutex_unlock(&lock);

	GdkTexture *texture = frame->copy ? g_steal_pointer(&frame->copy) : image_texture(stream, frame->index);
	frame_unref(frame);
	if (!texture) {
		g_mutex_lock(&lock);
		stream->failed = TRUE;
		g_cond_broadcast(&changed);
		g_mutex_unlock(&lock);
		return;
	}
	SurfaceViewWidget *widget = stream->widget;
	if (widget->frame_callback == frame_drawn) // of the swapchain before this one
		stream_unref(widget->frame_callback_data);
	stream->waits_for_widget = TRUE;
	widget->frame_callback_data = stream_ref(stream);
	widget->frame_callback = frame_drawn;
	surface_view_widget_set_texture(widget, texture, FALSE);
}

static gboolean frame_ready(gpointer data)
{
	struct frame *frame = data;
	struct frame_stream *stream = frame->stream;
	g_mutex_lock(&lock);
	frame->ready = TRUE;
	if (!stream->every_frame && g_queue_find(&stream->queue, frame))
		while (g_queue_peek_head(&stream->queue) != frame)
			drop_frame(g_queue_pop_head(&stream->queue));
	g_mutex_unlock(&lock);
	show_next(stream);
	return G_SOURCE_REMOVE;
}

static gboolean frame_ready_fd(gint fd, GIOCondition condition, gpointer data)
{
	struct frame *frame = data;
	g_mutex_lock(&lock);
	frame->ready_fd = -1;
	g_mutex_unlock(&lock);
	close(fd);
	return frame_ready(frame);
}

static void queue_frame(struct frame_stream *stream, guint index, GdkTexture *copy, int ready_fd)
{
	struct frame *frame = g_new0(struct frame, 1);
	frame->refcount = 2; // the queue's and the source's
	frame->stream = stream_ref(stream);
	frame->index = index;
	frame->copy = copy;
	frame->ready_fd = ready_fd;
	g_mutex_lock(&lock);
	stream->images[index].state = copy ? IMAGE_FREE : IMAGE_QUEUED;
	g_queue_push_tail(&stream->queue, frame);
	if (copy)
		g_cond_broadcast(&changed);
	g_mutex_unlock(&lock);
	if (ready_fd >= 0)
		g_unix_fd_add_full(PRIORITY, ready_fd, G_IO_IN | G_IO_ERR | G_IO_HUP, frame_ready_fd, frame, (GDestroyNotify)frame_unref);
	else
		g_idle_add_full(PRIORITY, frame_ready, frame, (GDestroyNotify)frame_unref);
}

void frame_stream_present(struct frame_stream *stream, guint index, int ready_fd)
{
	queue_frame(stream, index, NULL, ready_fd);
}

void frame_stream_present_copy(struct frame_stream *stream, guint index, GdkTexture *texture)
{
	queue_frame(stream, index, texture, -1);
}

void frame_stream_cancel(struct frame_stream *stream, guint index)
{
	g_mutex_lock(&lock);
	stream->images[index].state = IMAGE_FREE;
	g_cond_broadcast(&changed);
	g_mutex_unlock(&lock);
}

void frame_stream_close(struct frame_stream *stream)
{
	struct frame *frame;
	g_mutex_lock(&lock);
	stream->closed = TRUE;
	while ((frame = g_queue_pop_head(&stream->queue)))
		drop_frame(frame);
	g_mutex_unlock(&lock);
	stream_unref(stream);
}
