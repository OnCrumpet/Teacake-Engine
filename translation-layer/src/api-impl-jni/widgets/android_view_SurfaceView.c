#include <gtk/gtk.h>

#include "../defines.h"
#include "../util.h"

#include "../../libandroid/choreographer.h"
#include "../../libandroid/frame_stream.h"
#include "WrapperWidget.h"
#include "marshal.h"

#include "../generated_headers/android_view_SurfaceView.h"
#include "android_view_SurfaceView.h"

G_DEFINE_TYPE(SurfaceViewWidget, surface_view_widget, GTK_TYPE_WIDGET)

static void surface_view_widget_init(SurfaceViewWidget *surface_view_widget)
{
}

extern GThread *main_thread_id;

static GMutex posted_lock;

// resize signal copied from GtkDrawingArea
enum {
	RESIZE,
	LAST_SIGNAL
};

static guint signals[LAST_SIGNAL] = {
	0,
};

/* the size of the surface in a widget of this size (0 while it has none) */
static void set_surface_size(SurfaceViewWidget *surface_view_widget, int width, int height)
{
	if (width > 0 && height > 0 && surface_view_widget->fixed_width > 0 && surface_view_widget->fixed_height > 0) {
		width = surface_view_widget->fixed_width;
		height = surface_view_widget->fixed_height;
	}
	g_atomic_int_set(&surface_view_widget->width, width);
	g_atomic_int_set(&surface_view_widget->height, height);
	g_signal_emit(surface_view_widget, signals[RESIZE], 0, width, height);
}

static void surface_view_widget_size_allocate(GtkWidget *widget, int width, int height, int baseline)
{
	set_surface_size(SURFACE_VIEW_WIDGET(widget), width, height);
	for (GtkWidget *child = gtk_widget_get_first_child(widget); child; child = gtk_widget_get_next_sibling(child)) {
		gtk_widget_size_allocate(child, &(GtkAllocation){.x = 0, .y = 0, .width = width, .height = height}, baseline);
	}
}

/* a layer of an ASurfaceControl tree (AOSP: the layer SurfaceFlinger composes): the part src of the buffer, flipped and
 * rotated by the transform, fills dst, cut to clip, with alpha; the frame's window coordinates scaled to the widget */
static void snapshot_layer(GdkSnapshot *snapshot, const struct surface_view_layer *layer, float scale_x, float scale_y)
{
	const struct atl_surface_layer *g = &layer->geometry;
	if (g->src[2] <= 0 || g->src[3] <= 0 || g->dst[2] <= 0 || g->dst[3] <= 0)
		return;
	gtk_snapshot_push_clip(snapshot, &GRAPHENE_RECT_INIT(g->clip[0] * scale_x, g->clip[1] * scale_y, g->clip[2] * scale_x, g->clip[3] * scale_y));
	if (g->alpha < 1)
		gtk_snapshot_push_opacity(snapshot, g->alpha);
	gtk_snapshot_save(snapshot);
	/* dst as the unit square */
	gtk_snapshot_translate(snapshot, &GRAPHENE_POINT_INIT(g->dst[0] * scale_x, g->dst[1] * scale_y));
	gtk_snapshot_scale(snapshot, g->dst[2] * scale_x, g->dst[3] * scale_y);
	/* the buffer's transform in it: points go through the flips first, then the rotation (ANativeWindowTransform) */
	if (g->transform & ATL_SURFACE_TRANSFORM_ROT_90) {
		gtk_snapshot_translate(snapshot, &GRAPHENE_POINT_INIT(1, 0));
		gtk_snapshot_rotate(snapshot, 90);
	}
	if (g->transform & ATL_SURFACE_TRANSFORM_FLIP_H) {
		gtk_snapshot_translate(snapshot, &GRAPHENE_POINT_INIT(1, 0));
		gtk_snapshot_scale(snapshot, -1, 1);
	}
	if (g->transform & ATL_SURFACE_TRANSFORM_FLIP_V) {
		gtk_snapshot_translate(snapshot, &GRAPHENE_POINT_INIT(0, 1));
		gtk_snapshot_scale(snapshot, 1, -1);
	}
	/* the unit square as src of the buffer */
	gtk_snapshot_scale(snapshot, 1 / g->src[2], 1 / g->src[3]);
	gtk_snapshot_translate(snapshot, &GRAPHENE_POINT_INIT(-g->src[0], -g->src[1]));
	gtk_snapshot_push_clip(snapshot, &GRAPHENE_RECT_INIT(g->src[0], g->src[1], g->src[2], g->src[3]));
	gtk_snapshot_append_texture(snapshot, layer->texture, &GRAPHENE_RECT_INIT(0, 0, gdk_texture_get_width(layer->texture), gdk_texture_get_height(layer->texture)));
	gtk_snapshot_pop(snapshot);
	gtk_snapshot_restore(snapshot);
	if (g->alpha < 1)
		gtk_snapshot_pop(snapshot);
	gtk_snapshot_pop(snapshot);
}

/* whether pixels of the texture may be see-through (not those of videos) */
static gboolean texture_has_alpha(GdkTexture *texture)
{
	switch (gdk_texture_get_format(texture)) {
		case GDK_MEMORY_B8G8R8A8_PREMULTIPLIED:
		case GDK_MEMORY_B8G8R8A8:
		case GDK_MEMORY_R8G8B8A8_PREMULTIPLIED:
		case GDK_MEMORY_R8G8B8A8:
		case GDK_MEMORY_R16G16B16A16_FLOAT_PREMULTIPLIED:
		case GDK_MEMORY_R16G16B16A16_FLOAT:
			return TRUE;
		default:
			return FALSE;
	}
}

static void surface_view_widget_snapshot(GtkWidget *widget, GdkSnapshot *snapshot)
{
	SurfaceViewWidget *surface_view_widget = SURFACE_VIEW_WIDGET(widget);
	/* AOSP SurfaceView: there is black behind a surface, whatever alpha the app leaves in its pixels (games clear
	 * with an alpha of 0). The pixels are premultiplied, so an opaque layer looks the same. */
	if (!surface_view_widget->translucent && (surface_view_widget->layers || surface_view_widget->node || (surface_view_widget->texture && texture_has_alpha(surface_view_widget->texture))))
		gtk_snapshot_append_color(snapshot, &(GdkRGBA){0, 0, 0, 1}, &GRAPHENE_RECT_INIT(0, 0, gtk_widget_get_width(widget), gtk_widget_get_height(widget)));
	if (surface_view_widget->layers && surface_view_widget->frame_width > 0 && surface_view_widget->frame_height > 0) {
		float scale_x = (float)gtk_widget_get_width(widget) / surface_view_widget->frame_width;
		float scale_y = (float)gtk_widget_get_height(widget) / surface_view_widget->frame_height;
		gtk_snapshot_push_clip(snapshot, &GRAPHENE_RECT_INIT(0, 0, gtk_widget_get_width(widget), gtk_widget_get_height(widget)));
		for (guint i = 0; i < surface_view_widget->layers->len; i++)
			snapshot_layer(snapshot, &g_array_index(surface_view_widget->layers, struct surface_view_layer, i), scale_x, scale_y);
		gtk_snapshot_pop(snapshot);
	}
#if (GTK_MAJOR_VERSION >= 4 && GTK_MINOR_VERSION >= 22)
	/* with direct EGL, only punch a hole when nothing (e.g. MediaCodec) gave us a texture to draw */
	if (getenv("ATL_DIRECT_EGL") && !surface_view_widget->texture && !surface_view_widget->layers && !surface_view_widget->node) {
		graphene_rect_t bounds = GRAPHENE_RECT_INIT(0, 0, gtk_widget_get_width(widget), gtk_widget_get_height(widget));
		/* the exact color doesn't really matter with GSK_PORTER_DUFF_CLEAR */
		GskRenderNode *hole = gsk_color_node_new(&(GdkRGBA){0, 0, 0, 0}, &bounds);
		GskRenderNode *mask = gsk_color_node_new(&(GdkRGBA){1, 1, 1, 1}, &bounds);
		GskRenderNode *holepunch = gsk_composite_node_new(hole, mask, GSK_PORTER_DUFF_CLEAR);
		gtk_snapshot_append_node(snapshot, holepunch);
		return;
	}
#endif
	if (surface_view_widget->node) {
		/* the surface's own pixels, whatever is behind them: what the app clears must not clear the window */
		gtk_snapshot_push_clip(snapshot, &GRAPHENE_RECT_INIT(0, 0, gtk_widget_get_width(widget), gtk_widget_get_height(widget)));
#if (GTK_MAJOR_VERSION >= 4 && GTK_MINOR_VERSION >= 22)
		gtk_snapshot_push_isolation(snapshot, GSK_ISOLATION_ALL);
#endif
		gtk_snapshot_save(snapshot);
		if (surface_view_widget->width > 0 && surface_view_widget->height > 0)
			gtk_snapshot_scale(snapshot, (float)gtk_widget_get_width(widget) / surface_view_widget->width, (float)gtk_widget_get_height(widget) / surface_view_widget->height);
		gtk_snapshot_append_node(snapshot, surface_view_widget->node);
		gtk_snapshot_restore(snapshot);
#if (GTK_MAJOR_VERSION >= 4 && GTK_MINOR_VERSION >= 22)
		gtk_snapshot_pop(snapshot);
#endif
		gtk_snapshot_pop(snapshot);
	}
	if (surface_view_widget->texture) {
		graphene_rect_t bounds = GRAPHENE_RECT_INIT(0, 0, gtk_widget_get_width(widget), gtk_widget_get_height(widget));
		if (surface_view_widget->needs_flip) {
			gtk_snapshot_save(snapshot);
			gtk_snapshot_translate(snapshot, &GRAPHENE_POINT_INIT(0, gtk_widget_get_height(widget)));
			gtk_snapshot_scale(snapshot, 1, -1);
		}
		if (surface_view_widget->crop) {
			/* the texture's aspect ratio kept, centered, cut at the widget's bounds */
			int width = gdk_texture_get_width(surface_view_widget->texture);
			int height = gdk_texture_get_height(surface_view_widget->texture);
			float scale = MAX(bounds.size.width / width, bounds.size.height / height);
			gtk_snapshot_push_clip(snapshot, &bounds);
			gtk_snapshot_append_texture(snapshot, surface_view_widget->texture, &GRAPHENE_RECT_INIT((bounds.size.width - width * scale) / 2, (bounds.size.height - height * scale) / 2, width * scale, height * scale));
			gtk_snapshot_pop(snapshot);
		} else {
			gtk_snapshot_append_texture(snapshot, surface_view_widget->texture, &bounds);
		}
		if (surface_view_widget->needs_flip)
			gtk_snapshot_restore(snapshot);
	}
	if (surface_view_widget->frame_callback) {
		surface_view_widget->frame_callback(surface_view_widget);
		surface_view_widget->frame_callback = NULL;
	}
}

static void surface_view_widget_dispose(GObject *object)
{
	SurfaceViewWidget *surface_view_widget = SURFACE_VIEW_WIDGET(object);
	if (surface_view_widget->texture) {
		g_object_unref(surface_view_widget->texture);
		surface_view_widget->texture = NULL;
	}
	g_clear_pointer(&surface_view_widget->layers, g_array_unref);
	g_clear_pointer(&surface_view_widget->posted, gsk_render_node_unref);
	g_clear_pointer(&surface_view_widget->last, gsk_render_node_unref);
	g_clear_pointer(&surface_view_widget->node, gsk_render_node_unref);
	G_OBJECT_CLASS(surface_view_widget_parent_class)->dispose(object);
}

static void surface_view_widget_class_init(SurfaceViewWidgetClass *class)
{
	GtkWidgetClass *widget_class = GTK_WIDGET_CLASS(class);

	// resize signal copied from GtkDrawingArea
	widget_class->size_allocate = surface_view_widget_size_allocate;
	widget_class->snapshot = surface_view_widget_snapshot;
	G_OBJECT_CLASS(class)->dispose = surface_view_widget_dispose;

	signals[RESIZE] =
	    g_signal_new("resize",
	                 G_TYPE_FROM_CLASS(class),
	                 G_SIGNAL_RUN_LAST,
	                 G_STRUCT_OFFSET(GtkDrawingAreaClass, resize),
	                 NULL, NULL,
	                 g_cclosure_user_marshal_VOID__INT_INT,
	                 G_TYPE_NONE, 2, G_TYPE_INT, G_TYPE_INT);
	g_signal_set_va_marshaller(signals[RESIZE],
	                           G_TYPE_FROM_CLASS(class),
	                           g_cclosure_user_marshal_VOID__INT_INTv);
}

SurfaceViewWidget *surface_view_widget_of(GtkWidget *view_widget)
{
	return g_object_get_data(G_OBJECT(view_widget), "atl-surface-view-widget");
}

GtkWidget *surface_view_widget_new(void)
{
	return g_object_new(surface_view_widget_get_type(), NULL);
}

void surface_view_widget_set_layers(SurfaceViewWidget *surface_view_widget, GArray *layers, int frame_width, int frame_height)
{
	g_clear_pointer(&surface_view_widget->layers, g_array_unref);
	surface_view_widget->layers = layers;
	surface_view_widget->frame_width = frame_width;
	surface_view_widget->frame_height = frame_height;
	gtk_widget_queue_draw(GTK_WIDGET(surface_view_widget));
}

static void content_changed(SurfaceViewWidget *surface_view_widget)
{
	gtk_widget_queue_draw(GTK_WIDGET(surface_view_widget));
	/* A parent drawn from Java (Compose's AndroidViewHolder) keeps what it recorded of this widget until
	 * the view tree tells it otherwise; on Android the surface is composited on its own instead */
	GtkWidget *wrapper = gtk_widget_get_parent(gtk_widget_get_parent(GTK_WIDGET(surface_view_widget))); // dummy -> graphics offload -> wrapper
	if (WRAPPER_IS_WIDGET(wrapper)) {
		JNIEnv *env = get_jni_env();
		jobject view = (*env)->NewLocalRef(env, WRAPPER_WIDGET(wrapper)->jobj);
		if (view) {
			J__View__propagateInvalidation(env, view);
			(*env)->DeleteLocalRef(env, view);
		}
	}
}

void surface_view_widget_set_texture(SurfaceViewWidget *surface_view_widget, GdkTexture *texture, gboolean needs_flip)
{
	if (surface_view_widget->texture)
		g_object_unref(surface_view_widget->texture);
	g_clear_pointer(&surface_view_widget->node, gsk_render_node_unref);
	surface_view_widget->texture = texture;
	surface_view_widget->needs_flip = needs_flip;
	content_changed(surface_view_widget);
}

/* a frame drawn with lockCanvas(): drawn with the window's own frame, so once and only when there is one. A texture
 * of it would need a renderer of its own and a wait for the graphics card each time. */
static void surface_view_widget_set_node(SurfaceViewWidget *surface_view_widget, GskRenderNode *node)
{
	g_clear_object(&surface_view_widget->texture);
	g_clear_pointer(&surface_view_widget->node, gsk_render_node_unref);
	surface_view_widget->node = node;
	content_changed(surface_view_widget);
}

// ---

/* The callbacks reach the SurfaceView through the weak reference of its wrapper: a global reference
 * here would keep the view, and with it its activity, alive forever (the widget only goes away
 * when the view is garbage collected). The idle sources hold a reference on the widget. */
struct jni_callback_data {
	gboolean created;
	gint width;
	gint height;
};

static jobject surface_view_get_view(JNIEnv *env, GtkWidget *dummy)
{
	GtkWidget *wrapper = gtk_widget_get_parent(gtk_widget_get_parent(dummy)); // dummy -> graphics offload -> wrapper
	return WRAPPER_IS_WIDGET(wrapper) ? (*env)->NewLocalRef(env, WRAPPER_WIDGET(wrapper)->jobj) : NULL;
}

/* AOSP SurfaceView.updateSurface(): there is no surface before the view has a frame; it is created
 * once the view is laid out, and surfaceCreated() is followed right away by surfaceChanged() with
 * the size; surfaceChanged() comes again only when the size changes. Creating the surface before
 * the widget has a size would make ANativeWindow_fromSurface() run the main loop until it has one,
 * i.e. run the app's other callbacks from within surfaceCreated(). */
static gboolean update_surface(GtkWidget *dummy)
{
	struct jni_callback_data *d = g_object_get_data(G_OBJECT(dummy), "atl-callback-data");
	int width = SURFACE_VIEW_WIDGET(dummy)->width;
	int height = SURFACE_VIEW_WIDGET(dummy)->height;
	if (!gtk_widget_get_realized(dummy) || width == 0)
		return G_SOURCE_REMOVE;

	JNIEnv *env = get_jni_env();
	jobject view = surface_view_get_view(env, dummy);
	if (view) {
		atl_main_thread_in_app(true);
		if (!d->created) {
			d->created = TRUE;
			frame_stream_prepare(gtk_widget_get_display(dummy));
			J__SurfaceView__surfaceCreated(env, view);
		}
		if (d->width != width || d->height != height) {
			d->width = width;
			d->height = height;
			J__SurfaceView__surfaceChanged(env, view, 1 /*RGBA_8888*/, width, height);
		}
		atl_main_thread_in_app(false);
		(*env)->DeleteLocalRef(env, view);
	}

	return G_SOURCE_REMOVE;
}

static void on_resize(GtkWidget *self, gint width, gint height, struct jni_callback_data *d)
{
	g_idle_add_full(G_PRIORITY_HIGH_IDLE + 20, G_SOURCE_FUNC(update_surface), g_object_ref(self), g_object_unref);
}

static void on_realize(GtkWidget *self, struct jni_callback_data *d)
{
	g_atomic_int_set(&SURFACE_VIEW_WIDGET(self)->realized, TRUE);
	g_idle_add_full(G_PRIORITY_HIGH_IDLE + 20, G_SOURCE_FUNC(update_surface), g_object_ref(self), g_object_unref);
}

/* a new realize creates the surface again, as before */
static void on_unrealize(GtkWidget *self, struct jni_callback_data *d)
{
	g_atomic_int_set(&SURFACE_VIEW_WIDGET(self)->realized, FALSE);
	g_atomic_int_set(&SURFACE_VIEW_WIDGET(self)->width, 0);
	g_atomic_int_set(&SURFACE_VIEW_WIDGET(self)->height, 0);
	d->created = FALSE;
	d->width = d->height = 0;
}

JNIEXPORT jlong JNICALL Java_android_view_SurfaceView_native_1constructor(JNIEnv *env, jobject this, jobject context, jobject attrs)
{
	GtkWidget *wrapper = g_object_ref_sink(wrapper_widget_new());
	GtkWidget *dummy = surface_view_widget_new();
	gtk_widget_set_name(dummy, "dummy widget for SurfaceView");
	GtkWidget *graphics_offload = gtk_graphics_offload_new(dummy);
	g_object_set_data(G_OBJECT(graphics_offload), "atl-surface-view-widget", dummy);
	wrapper_widget_set_child(WRAPPER_WIDGET(wrapper), graphics_offload);
	wrapper_widget_set_jobject(WRAPPER_WIDGET(wrapper), env, this);
	WRAPPER_WIDGET(wrapper)->is_surface_view = TRUE;
	gtk_widget_set_hexpand(wrapper, true);
	gtk_widget_set_vexpand(wrapper, true);

	struct jni_callback_data *callback_data = g_new0(struct jni_callback_data, 1);
	g_object_set_data_full(G_OBJECT(dummy), "atl-callback-data", callback_data, g_free);

	g_signal_connect(dummy, "resize", G_CALLBACK(on_resize), callback_data);
	g_signal_connect(dummy, "realize", G_CALLBACK(on_realize), callback_data);
	g_signal_connect(dummy, "unrealize", G_CALLBACK(on_unrealize), callback_data);

	return _INTPTR(graphics_offload);
}

/* SurfaceHolder.setFixedSize(), setSizeFromLayout() with 0 */
JNIEXPORT void JNICALL Java_android_view_SurfaceView_native_1setFixedSize(JNIEnv *env, jclass class, jlong surface_view, jint width, jint height)
{
	SurfaceViewWidget *surface_view_widget = surface_view_widget_of(_PTR(surface_view));
	surface_view_widget->fixed_width = width;
	surface_view_widget->fixed_height = height;
	set_surface_size(surface_view_widget, gtk_widget_get_width(GTK_WIDGET(surface_view_widget)), gtk_widget_get_height(GTK_WIDGET(surface_view_widget)));
}

/* SurfaceView.surfaceCreated(): native windows of the earlier surface are not those of this one */
JNIEXPORT void JNICALL Java_android_view_SurfaceView_native_1newSurface(JNIEnv *env, jclass this_class, jlong surface_view)
{
	static int surfaces;
	SurfaceViewWidget *surface_view_widget = surface_view_widget_of(_PTR(surface_view));
	g_atomic_int_set(&surface_view_widget->surface_number, g_atomic_int_add(&surfaces, 1) + 1);
	g_mutex_lock(&posted_lock);
	g_clear_pointer(&surface_view_widget->last, gsk_render_node_unref);
	g_mutex_unlock(&posted_lock);
}

/* SurfaceView.updateTranslucent() */
JNIEXPORT void JNICALL Java_android_view_SurfaceView_native_1setTranslucent(JNIEnv *env, jclass class, jlong surface_view, jboolean translucent)
{
	SurfaceViewWidget *surface_view_widget = surface_view_widget_of(_PTR(surface_view));
	surface_view_widget->translucent = translucent;
	gtk_widget_queue_draw(GTK_WIDGET(surface_view_widget));
}

JNIEXPORT jlong JNICALL Java_android_view_SurfaceView_native_1createSnapshot(JNIEnv *env, jclass class)
{
	return _INTPTR(gtk_snapshot_new());
}

/* Frames of lockCanvas(dirty) lie on each other in the node. After some of them they become one picture, so that
 * the node does not grow for ever. Main thread, takes over node and gives back the one to show. */
#define MAX_PARTS 32
static GskRenderNode *flatten(SurfaceViewWidget *surface_view_widget, GskRenderNode *node)
{
	g_mutex_lock(&posted_lock);
	gboolean too_deep = node == surface_view_widget->last && surface_view_widget->last_parts >= MAX_PARTS;
	int width = surface_view_widget->last_width, height = surface_view_widget->last_height;
	g_mutex_unlock(&posted_lock);
	GtkNative *native = too_deep ? gtk_widget_get_native(GTK_WIDGET(surface_view_widget)) : NULL;
	GskRenderer *renderer = native ? gtk_native_get_renderer(native) : NULL;
	if (!renderer)
		return node;

	float scale = gdk_surface_get_scale(gtk_native_get_surface(native));
	GskTransform *transform = gsk_transform_scale(NULL, scale, scale);
	GskRenderNode *scaled = gsk_transform_node_new(node, transform);
	GdkTexture *texture = gsk_renderer_render_texture(renderer, scaled, &GRAPHENE_RECT_INIT(0, 0, ceilf(width * scale), ceilf(height * scale)));
	GskRenderNode *flat = gsk_texture_node_new(texture, &GRAPHENE_RECT_INIT(0, 0, ceilf(width * scale) / scale, ceilf(height * scale) / scale));
	g_object_unref(texture);
	gsk_render_node_unref(scaled);
	gsk_transform_unref(transform);

	g_mutex_lock(&posted_lock);
	if (surface_view_widget->last == node) { // otherwise a newer one is on its way, which has its turn then
		gsk_render_node_unref(node);
		surface_view_widget->last = gsk_render_node_ref(flat);
		surface_view_widget->last_parts = 1;
	}
	g_mutex_unlock(&posted_lock);
	gsk_render_node_unref(node);
	return flat;
}

static gboolean post_node_idle(gpointer data)
{
	GtkWidget *view = data;
	SurfaceViewWidget *surface_view_widget = surface_view_widget_of(view);
	g_mutex_lock(&posted_lock);
	GskRenderNode *node = g_steal_pointer(&surface_view_widget->posted);
	g_mutex_unlock(&posted_lock);
	if (node)
		surface_view_widget_set_node(surface_view_widget, flatten(surface_view_widget, node));
	return G_SOURCE_REMOVE;
}

/* whether there is a frame of this size that lockCanvas(dirty) can leave as it is around the dirty region */
JNIEXPORT jboolean JNICALL Java_android_view_SurfaceView_native_1hasFrame(JNIEnv *env, jclass class, jlong surface_view, jint width, jint height)
{
	SurfaceViewWidget *surface_view_widget = surface_view_widget_of(_PTR(surface_view));
	g_mutex_lock(&posted_lock);
	gboolean has_frame = surface_view_widget->last && surface_view_widget->last_width == width && surface_view_widget->last_height == height;
	g_mutex_unlock(&posted_lock);
	return has_frame;
}

/* AOSP: lockCanvas()/unlockCanvasAndPost() may be called from any thread (a render thread of the app, Facebook's
 * AsyncView). The GtkSnapshot is a builder, used by the thread that drew into it; the render node it makes is
 * immutable. Showing it uses the widget, so that runs on the main thread (doc/threading.md).
 * partial: the frame covers a part of the surface only (lockCanvas(dirty)), what the last one shows around it stays
 * (AOSP: Surface::lock() copies that from the front buffer). */
JNIEXPORT void JNICALL Java_android_view_SurfaceView_native_1postSnapshot(JNIEnv *env, jclass class, jlong surface_view, jlong snapshot_ptr, jboolean partial, jint width, jint height)
{
	GtkWidget *view = GTK_WIDGET(_PTR(surface_view));
	SurfaceViewWidget *surface_view_widget = surface_view_widget_of(view);
	GskRenderNode *node = gtk_snapshot_free_to_node(GTK_SNAPSHOT(_PTR(snapshot_ptr)));
	if (!node) // the app drew nothing
		return;
	g_mutex_lock(&posted_lock);
	if (partial && surface_view_widget->last) {
		GskRenderNode *parts[] = {surface_view_widget->last, node};
		GskRenderNode *whole = gsk_container_node_new(parts, 2);
		gsk_render_node_unref(node);
		node = whole;
		surface_view_widget->last_parts++;
	} else {
		surface_view_widget->last_parts = 1;
	}
	g_clear_pointer(&surface_view_widget->last, gsk_render_node_unref);
	surface_view_widget->last = gsk_render_node_ref(node);
	surface_view_widget->last_width = width;
	surface_view_widget->last_height = height;
	g_mutex_unlock(&posted_lock);
	if (!main_thread_id || g_thread_self() == main_thread_id) {
		surface_view_widget_set_node(surface_view_widget, flatten(surface_view_widget, node));
		return;
	}
	/* a frame that the main thread has not got to yet makes way for the newer one */
	g_mutex_lock(&posted_lock);
	GskRenderNode *old = surface_view_widget->posted;
	surface_view_widget->posted = node;
	g_mutex_unlock(&posted_lock);
	if (old)
		gsk_render_node_unref(old);
	else
		g_idle_add_full(G_PRIORITY_DEFAULT_IDLE, post_node_idle, g_object_ref(view), g_object_unref);
}
