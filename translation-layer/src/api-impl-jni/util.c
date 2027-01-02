// for dladdr
#define _GNU_SOURCE

#include <libintl.h>
#include <locale.h>
#include <math.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include <gtk/gtk.h>
#include <pango/pangocairo.h>
#include <pango/pangofc-fontmap.h>
#ifdef GDK_WINDOWING_WAYLAND
#include <gdk/wayland/gdkwayland.h>
#endif
#ifdef GDK_WINDOWING_X11
/* from gdk/x11/gdkx.h, which would bring Xlib's names into this file */
GType gdk_x11_display_get_type(void);
void *gdk_x11_display_get_xdisplay(GdkDisplay *display);
#endif

#include "src/api-impl-jni/defines.h"
#include "util.h"
#include "app/android_app_Activity.h"
#include "widgets/WrapperWidget.h"
#include "input/VelocityControl.h"

const char *attribute_set_get_string(JNIEnv *env, jobject attrs, char *attribute, char *schema)
{
	if (!attrs)
		return NULL;

	if (!schema)
		schema = "http://schemas.android.com/apk/res/android";

	jstring string = J__AttributeSet__getAttributeValue(env, attrs, _JSTRING(schema), _JSTRING(attribute));
	return string ? _CSTRING(string) : NULL;
}

int attribute_set_get_int(JNIEnv *env, jobject attrs, char *attribute, char *schema, int default_value)
{
	if (!attrs)
		return default_value;

	if (!schema)
		schema = "http://schemas.android.com/apk/res/android";

	return J__AttributeSet__getAttributeIntValue(env, attrs, _JSTRING(schema), _JSTRING(attribute), default_value);
}

JavaVM *jvm;

// TODO: use this everywhere, not just for gdb helper functions
JNIEnv *get_jni_env(void)
{
	JNIEnv *env;
	(*jvm)->GetEnv(jvm, (void **)&env, JNI_VERSION_1_6);
	return env;
}

JNIEnv *_gdb_get_jni_env(void)
{
	return get_jni_env();
}

void _gdb_get_java_stack_trace(void)
{
	JNIEnv *env = get_jni_env();
	(*env)->ExceptionDescribe(env);
}

void _gdb_force_java_stack_trace(void)
{
	JNIEnv *env = get_jni_env();
	(*env)->ThrowNew(env, _CACHED_CLASS(Exception), "forced stack trace");
	(*env)->ExceptionDescribe(env);
	(*env)->ExceptionClear(env);
}

extern char *apk_path;
void extract_from_apk(const char *path, const char *target)
{
	JNIEnv *env = get_jni_env();
	J__AssetManager__extractFromAPK(env, _JSTRING(apk_path), _JSTRING(path), _JSTRING(target));
}

/* logging with fallback to stderr */

typedef int __android_log_vprint_type(int prio, const char *tag, const char *fmt, va_list ap);

static int fallback_verbose_log(int prio, const char *tag, const char *fmt, va_list ap)
{
	int ret;

	static pthread_mutex_t mutex = PTHREAD_MUTEX_INITIALIZER;
	pthread_mutex_lock(&mutex);
	static char buf[1024];
	ret = vsnprintf(buf, sizeof(buf), fmt, ap);
	fprintf(stderr, "%w64u: %s\n", (uint64_t)pthread_self(), buf);
	pthread_mutex_unlock(&mutex);

	return ret;
}

/* liblog (fake_log_device) drops verbose and debug lines unless ANDROID_LOG_TAGS asks for them (the global
 * minimum is info), after a __android_log_is_loggable check per line (Log.println_native converts both strings
 * before that). Without ANDROID_LOG_TAGS (read once) they are dropped here; with it (apk-starter's debug sets
 * it) liblog filters as before. */
gboolean atl_log_below_info_wanted(void)
{
	static int wanted = -1;
	int w = __atomic_load_n(&wanted, __ATOMIC_RELAXED);
	if (w < 0) {
		w = getenv("ANDROID_LOG_TAGS") != NULL;
		__atomic_store_n(&wanted, w, __ATOMIC_RELAXED);
	}
	return w;
}

static int android_log_vprintf(int prio, const char *tag, const char *fmt, va_list ap)
{
	if (prio < ANDROID_LOG_INFO && !atl_log_below_info_wanted())
		return 0;

	static __android_log_vprint_type *_android_log_vprintf = NULL;
	if (!_android_log_vprintf) {
		_android_log_vprintf = dlsym(RTLD_DEFAULT, "__android_log_vprint");

		if (!_android_log_vprintf) {
			_android_log_vprintf = &fallback_verbose_log;
		}
	}

	return _android_log_vprintf(prio, tag, fmt, ap);
}

int android_log_printf(android_LogPriority prio, const char *tag, const char *fmt, ...)
{
	int ret;

	va_list ap;
	va_start(ap, fmt);

	ret = android_log_vprintf(prio, tag, fmt, ap);

	va_end(ap);

	return ret;
}

void *get_nio_buffer(JNIEnv *env, jobject buffer, jarray *array_ref, jbyte **array)
{
	jclass class;
	void *pointer;
	int elementSizeShift, position;

	if (!buffer) {
		*array_ref = NULL;
		return NULL;
	}
	class = _CLASS(buffer);
	pointer = _PTR((*env)->GetLongField(env, buffer, _FIELD_ID(class, "address", "J")));
	elementSizeShift = (*env)->GetIntField(env, buffer, _FIELD_ID(class, "_elementSizeShift", "I"));
	position = (*env)->GetIntField(env, buffer, _FIELD_ID(class, "position", "I"));
	if (pointer) { // buffer is direct
		*array_ref = NULL;
		pointer += position << elementSizeShift;
	} else { // buffer is indirect
		*array_ref = J__Buffer__array(env, buffer);
		jint offset = J__Buffer__arrayOffset(env, buffer);
		pointer = *array = (*env)->GetPrimitiveArrayCritical(env, *array_ref, NULL);
		pointer += (offset + position) << elementSizeShift;
	}
	return pointer;
}

void release_nio_buffer(JNIEnv *env, jarray array_ref, jbyte *array)
{
	if (array_ref)
		(*env)->ReleasePrimitiveArrayCritical(env, array_ref, array, 0);
}

int get_nio_buffer_size(JNIEnv *env, jobject buffer)
{
	jclass class = _CLASS(buffer);

	int limit = (*env)->GetIntField(env, buffer, _FIELD_ID(class, "limit", "I"));
	int position = (*env)->GetIntField(env, buffer, _FIELD_ID(class, "position", "I"));

	return limit - position;
}

/* Calling these functions while snapshotting will cause Gtk to not snapshot the affected widgets.
 * Below are "safe" wrappers which will postpone the calls if inside a snapshot.
 * Specifically, gtk_widget_add_tick_callback will make sure the calls are made in the next
 * Update phase. */

/* callbacks */
static gboolean queue_set_text(GtkWidget *label, GdkFrameClock *frame_clock, gpointer str)
{
	gtk_label_set_text(GTK_LABEL(label), str);
	/* we always call strdup so we always want to free */
	free(str);
	return G_SOURCE_REMOVE;
}

static gboolean queue_queue_allocate(GtkWidget *widget, GdkFrameClock *frame_clock, gpointer user_data)
{
	gtk_widget_queue_allocate(widget);
	return G_SOURCE_REMOVE;
}

static gboolean queue_queue_resize(GtkWidget *widget, GdkFrameClock *frame_clock, gpointer user_data)
{
	gtk_widget_queue_resize(widget);
	return G_SOURCE_REMOVE;
}

/* Some functions call gtk_widget_queue_allocate or similar internally.
 * To prevent that from breaking the snapshotting process, when called at the wrong time,
 * we have to follow those functions with this pile of hacks that will unset the problematic flags. */
extern int snapshot_in_progress;
void atl_ensure_widget_snapshotability(GtkWidget *widget)
{
	if (snapshot_in_progress) {
		GtkAllocation allocation;
		G_GNUC_BEGIN_IGNORE_DEPRECATIONS
		/* we probably don't need to use this deprecated function but it sure is convenient */
		gtk_widget_get_allocation(widget, &allocation);
		G_GNUC_END_IGNORE_DEPRECATIONS
		/* this clears resize request, which seems to be necessary in some cases */
		gtk_widget_get_request_mode(widget);
		gtk_widget_size_allocate(widget, &allocation, gtk_widget_get_baseline(widget));
		// maybe we should schedule a call to queue_queue_allocate, but that causes problems in composeUI apps.

		/* the problematic flags get set all the way up the hierarchy */
		GtkWidget *parent = gtk_widget_get_parent(widget);
		if (parent) {
			atl_ensure_widget_snapshotability(parent);
		}
	}
}

void atl_safe_gtk_label_set_text(GtkLabel *label, const char *str)
{
	if (!snapshot_in_progress) {
		gtk_label_set_text(label, str);
	} else {
		/* strdup since the string may not exist by the time the callback runs */
		gtk_widget_add_tick_callback(GTK_WIDGET(label), queue_set_text, (gpointer)strdup(str), NULL);
	}
}

void atl_safe_gtk_widget_set_visible(GtkWidget *widget, gboolean visible)
{
	gtk_widget_set_visible(widget, visible);
	GtkWidget *parent = gtk_widget_get_parent(widget);
	if (parent) {
		atl_ensure_widget_snapshotability(parent);
	}
}

void atl_safe_gtk_widget_queue_allocate(GtkWidget *widget)
{
	if (!snapshot_in_progress) {
		gtk_widget_queue_allocate(widget);
	} else {
		gtk_widget_add_tick_callback(widget, queue_queue_allocate, NULL, NULL);
	}
}

/* For size_allocate(). GTK leaves out a widget that waits for its place when the window is drawn, and takes its parents
 * as drawn while the widget stays marked: later redraws of the widget then stop at its mark and never reach the window,
 * which stands still. Where nothing was left out, widget and parent are marked already and this costs nothing. */
void atl_redraw_allocated(GtkWidget *widget)
{
	GtkWidget *parent = gtk_widget_get_parent(widget);
	gtk_widget_queue_draw(widget);
	if (parent)
		gtk_widget_queue_draw(parent);
}

void atl_safe_gtk_widget_queue_resize(GtkWidget *widget)
{
	if (!snapshot_in_progress) {
		gtk_widget_queue_resize(widget);
	} else {
		gtk_widget_add_tick_callback(widget, queue_queue_resize, NULL, NULL);
	}
}

static gboolean unref_idle(gpointer object)
{
	g_object_unref(object);
	return G_SOURCE_REMOVE;
}

/* For finalizers, which run on the FinalizerDaemon thread: GTK objects may only be disposed of on the
 * main thread, so the last reference is dropped from the main loop. */
void atl_unref_on_main_thread(gpointer object)
{
	g_idle_add(unref_idle, object);
}

extern GtkWidget *window;
extern GThread *main_thread_id;

/* GskPath counts its references without atomic operations, and GTK's nodes hold such references, which the main
 * thread takes and drops while it draws. So only the main thread changes the count of a path that it may know: other
 * threads get a copy of their own and leave dropping theirs to the main loop. Android's apps draw the same path on
 * several threads, mostly icons that share their shapes. */
static GMutex dropped_paths_lock;
static GPtrArray *dropped_paths;

static gboolean drop_paths_idle(gpointer data)
{
	g_mutex_lock(&dropped_paths_lock);
	GPtrArray *paths = g_steal_pointer(&dropped_paths);
	g_mutex_unlock(&dropped_paths_lock);
	g_ptr_array_unref(paths);
	return G_SOURCE_REMOVE;
}

/* a reference for a node or another Path, to be dropped with atl_path_unref(), or with gsk_path_unref() right away
 * on the same thread */
GskPath *atl_path_ref(GskPath *path)
{
	if (!main_thread_id || g_thread_self() == main_thread_id)
		return gsk_path_ref(path);
	GskPathBuilder *builder = gsk_path_builder_new();
	gsk_path_builder_add_path(builder, path);
	return gsk_path_builder_free_to_path(builder);
}

void atl_path_unref(GskPath *path)
{
	if (!main_thread_id || g_thread_self() == main_thread_id) {
		gsk_path_unref(path);
		return;
	}
	g_mutex_lock(&dropped_paths_lock);
	if (!dropped_paths) {
		dropped_paths = g_ptr_array_new_with_free_func((GDestroyNotify)gsk_path_unref);
		g_idle_add(drop_paths_idle, NULL);
	}
	g_ptr_array_add(dropped_paths, path);
	g_mutex_unlock(&dropped_paths_lock);
}

static GPrivate thread_pango_context = G_PRIVATE_INIT(g_object_unref);

struct atl_display_info atl_display_info;

static void on_scale_factor(GtkWidget *window, GParamSpec *pspec, gpointer data)
{
	atl_display_info.scale_factor = gtk_widget_get_scale_factor(window);
}

void atl_display_info_init(GtkWidget *window)
{
	on_scale_factor(window, NULL, NULL);
	g_signal_connect(window, "notify::scale-factor", G_CALLBACK(on_scale_factor), NULL);
	GdkDisplay *display = gtk_widget_get_display(window);
	PangoContext *context = gtk_widget_get_pango_context(window);
	atl_display_info.pango_resolution = pango_cairo_context_get_resolution(context);
	const cairo_font_options_t *options = pango_cairo_context_get_font_options(context);
	atl_display_info.pango_font_options = options ? cairo_font_options_copy(options) : NULL;
	atl_display_info.pango_round_glyph_positions = pango_context_get_round_glyph_positions(context);
	atl_pango_context(); // hands the font on to the other threads
#ifdef GDK_WINDOWING_WAYLAND
	if (GDK_IS_WAYLAND_DISPLAY(display)) {
		atl_display_info.is_wayland = TRUE;
		atl_display_info.wl_display = gdk_wayland_display_get_wl_display(display);
		atl_display_info.wl_compositor = gdk_wayland_display_get_wl_compositor(display);
	}
#endif
#ifdef GDK_WINDOWING_X11
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wdeprecated-declarations"
	if (G_TYPE_CHECK_INSTANCE_TYPE(display, gdk_x11_display_get_type())) {
		atl_display_info.is_x11 = TRUE;
		atl_display_info.x11_display = gdk_x11_display_get_xdisplay(display);
	}
#pragma GCC diagnostic pop
#endif
}

static gboolean invalidate_idle(gpointer paintable)
{
	gdk_paintable_invalidate_contents(paintable);
	gdk_paintable_invalidate_size(paintable);
	g_object_unref(paintable);
	return G_SOURCE_REMOVE;
}

/* gdk_paintable_invalidate_contents()/_size(): the widgets showing the paintable handle the signals, so a drawable
 * changed on another thread (Android allows that for one that is not drawn) signals from the main loop */
void atl_paintable_invalidate(GdkPaintable *paintable, gboolean size)
{
	if (!main_thread_id || g_thread_self() == main_thread_id) {
		gdk_paintable_invalidate_contents(paintable);
		if (size)
			gdk_paintable_invalidate_size(paintable);
	} else {
		g_idle_add(invalidate_idle, g_object_ref(paintable));
	}
}

/* whether GTK draws with cairo, as it does without a graphics card (APK Starter's launch.py) */
static gboolean draws_with_cairo(void)
{
	static int cairo = -1; /* the same answer for every thread */
	if (cairo < 0)
		cairo = !g_strcmp0(g_getenv("GSK_RENDERER"), "cairo");
	return cairo;
}

/* the texture with its pixels in one of cairo's formats, which are the fast ones for the conversion too */
static GdkTexture *texture_in_cairo_format(GdkTexture *texture)
{
	GdkMemoryFormat format = gdk_texture_get_format(texture);
	gboolean opaque = format == GDK_MEMORY_R8G8B8 || format == GDK_MEMORY_B8G8R8 || format == GDK_MEMORY_R8G8B8X8;
	if (format == GDK_MEMORY_B8G8R8A8_PREMULTIPLIED || format == GDK_MEMORY_B8G8R8X8)
		return g_object_ref(texture);
	GdkTextureDownloader *downloader = gdk_texture_downloader_new(texture);
	format = opaque ? GDK_MEMORY_B8G8R8X8 : GDK_MEMORY_B8G8R8A8_PREMULTIPLIED;
	gdk_texture_downloader_set_format(downloader, format);
	gsize stride;
	GBytes *bytes = gdk_texture_downloader_download_bytes(downloader, &stride);
	gdk_texture_downloader_free(downloader);
	GdkTexture *converted = gdk_memory_texture_new(gdk_texture_get_width(texture), gdk_texture_get_height(texture), format, bytes, stride);
	g_bytes_unref(bytes);
	return converted;
}

gboolean atl_draws_with_cairo(void)
{
	return draws_with_cairo();
}

/* a decoded image in the format that is drawn without another copy of it; takes the texture */
GdkTexture *atl_texture_for_renderer(GdkTexture *texture)
{
	if (!texture || !draws_with_cairo() || G_BYTE_ORDER != G_LITTLE_ENDIAN)
		return texture;
	switch (gdk_texture_get_format(texture)) {
		case GDK_MEMORY_R8G8B8A8:
		case GDK_MEMORY_R8G8B8A8_PREMULTIPLIED:
		case GDK_MEMORY_R8G8B8:
		case GDK_MEMORY_B8G8R8: {
			GdkTexture *converted = texture_in_cairo_format(texture);
			g_object_unref(texture);
			return converted;
		}
		default:
			return texture;
	}
}

static void weak_ref_free(gpointer ref)
{
	g_weak_ref_clear(ref);
	g_free(ref);
}

/* Smaller pictures stay textures: GSK compares those with the ones of the frame before. */
#define CAIRO_SURFACE_MIN_PIXELS (128 * 128)

/* the texture at half its size, taking it; in one of cairo's formats, whose channels are all averaged alike */
static GdkTexture *halve_texture(GdkTexture *texture)
{
	int width = gdk_texture_get_width(texture), height = gdk_texture_get_height(texture);
	int half_width = MAX(width / 2, 1), half_height = MAX(height / 2, 1);
	GdkMemoryFormat format = gdk_texture_get_format(texture);
	GdkTextureDownloader *downloader = gdk_texture_downloader_new(texture);
	gdk_texture_downloader_set_format(downloader, format);
	gsize stride;
	GBytes *bytes = gdk_texture_downloader_download_bytes(downloader, &stride);
	gdk_texture_downloader_free(downloader);
	const guchar *src = g_bytes_get_data(bytes, NULL);
	guint32 *dst = g_new(guint32, (gsize)half_width * half_height);
	const guint32 mask = 0x00ff00ff;
	for (int y = 0; y < half_height; y++) {
		const guint32 *a = (const guint32 *)(src + 2 * y * stride);
		const guint32 *b = (const guint32 *)(src + MIN(2 * y + 1, height - 1) * stride);
		for (int x = 0; x < half_width; x++) {
			int l = 2 * x, r = MIN(l + 1, width - 1);
			guint32 low = (a[l] & mask) + (a[r] & mask) + (b[l] & mask) + (b[r] & mask) + 0x00020002;
			guint32 high = (a[l] >> 8 & mask) + (a[r] >> 8 & mask) + (b[l] >> 8 & mask) + (b[r] >> 8 & mask) + 0x00020002;
			dst[(gsize)y * half_width + x] = (low >> 2 & mask) | (high >> 2 & mask) << 8;
		}
	}
	g_bytes_unref(bytes);
	g_object_unref(texture);
	bytes = g_bytes_new_take(dst, (gsize)half_width * half_height * 4);
	texture = gdk_memory_texture_new(half_width, half_height, format, bytes, half_width * 4);
	g_bytes_unref(bytes);
	return texture;
}

/* the scale from the coordinates of the next atl_snapshot_append_texture() in this thread to pixels; 0: unknown */
static __thread float next_texture_scale[2];

void atl_snapshot_texture_scale(float scale_x, float scale_y)
{
	next_texture_scale[0] = scale_x * MAX(atl_display_info.scale_factor, 1);
	next_texture_scale[1] = scale_y * MAX(atl_display_info.scale_factor, 1);
}

/* the next atl_snapshot_append_texture() in this thread enlarges pixels to squares (a Paint without FILTER_BITMAP_FLAG) */
static __thread gboolean next_texture_nearest;

void atl_snapshot_texture_nearest(void)
{
	next_texture_nearest = TRUE;
}

gboolean atl_snapshot_wants_texture_scale(void)
{
	return draws_with_cairo();
}

/* gtk_snapshot_append_cairo(), which GTK 4.24 draws at the wrong place after a translation followed by a scale: it
 * multiplies the translation by the scale. A node of our own gets both as a transform node around it. */
cairo_t *atl_snapshot_append_cairo(GtkSnapshot *snapshot, const graphene_rect_t *bounds)
{
	GskRenderNode *node = gsk_cairo_node_new(bounds);
	cairo_t *cr = gsk_cairo_node_get_draw_context(node);
	gtk_snapshot_append_node(snapshot, node);
	gsk_render_node_unref(node);
	return cr;
}

/* the pixels of a texture in one of cairo's formats as a surface */
static cairo_surface_t *texture_surface(GdkTexture *texture)
{
	/* the downloader hands out the texture's own bytes when no conversion is needed */
	GdkMemoryFormat format = gdk_texture_get_format(texture);
	GdkTextureDownloader *downloader = gdk_texture_downloader_new(texture);
	gdk_texture_downloader_set_format(downloader, format);
	gsize stride;
	GBytes *bytes = gdk_texture_downloader_download_bytes(downloader, &stride);
	gdk_texture_downloader_free(downloader);
	cairo_surface_t *surface = cairo_image_surface_create_for_data((guchar *)g_bytes_get_data(bytes, NULL),
	                                                               format == GDK_MEMORY_B8G8R8X8 ? CAIRO_FORMAT_RGB24 : CAIRO_FORMAT_ARGB32,
	                                                               gdk_texture_get_width(texture), gdk_texture_get_height(texture), stride);
	static const cairo_user_data_key_t bytes_key;
	cairo_surface_set_user_data(surface, &bytes_key, bytes, (cairo_destroy_func_t)g_bytes_unref);
	return surface;
}

/* gtk_snapshot_append_texture(), which draws nothing for a rectangle without a size (cairo stops drawing the whole
 * window for such a one). GSK's cairo renderer copies and converts all pixels of a texture each time it draws a part
 * of it; a picture of some size is drawn from its pixels instead. */
void atl_snapshot_append_texture(GtkSnapshot *snapshot, GdkTexture *texture, const graphene_rect_t *bounds)
{
	float w = bounds->size.width, h = bounds->size.height;
	float scale_x = next_texture_scale[0], scale_y = next_texture_scale[1];
	next_texture_scale[0] = next_texture_scale[1] = 0;
	gboolean nearest = next_texture_nearest;
	next_texture_nearest = FALSE;
	int width = gdk_texture_get_width(texture), height = gdk_texture_get_height(texture);
	if (!(w > 0 && h > 0 && isfinite(w) && isfinite(h) && isfinite(bounds->origin.x) && isfinite(bounds->origin.y)))
		return;
	if (scale_x > 0 && scale_y > 0 && MIN(w * scale_x, h * scale_y) < 0.01f) // nor for such a small one: cairo's number format overflows
		return;
	if (!draws_with_cairo() || !GDK_IS_MEMORY_TEXTURE(texture) || ((gint64)width * height < CAIRO_SURFACE_MIN_PIXELS && !nearest)
	    || width > G_MAXSHORT || height > G_MAXSHORT || G_BYTE_ORDER != G_LITTLE_ENDIAN) {
		if (nearest)
			gtk_snapshot_append_scaled_texture(snapshot, texture, GSK_SCALING_FILTER_NEAREST, bounds);
		else
			gtk_snapshot_append_texture(snapshot, texture, bounds);
		return;
	}

	/* A picture shown at less than half its size is drawn from a copy that is halved as often as that takes, like the
	 * mipmaps of a graphics card. cairo would go through all of its pixels each time. */
	int level = 0;
	if (scale_x > 0 && scale_y > 0)
		for (float ratio = MIN(width / (w * scale_x), height / (h * scale_y)); ratio >= 2 && level < 12; ratio /= 2)
			level++;

	/* converted once for as long as something shows it: the texture has a weak reference, the drawn node one of its own */
	static GMutex mutex;
	const GQuark quark = g_quark_from_static_string("atl-cairo-texture"), level_quark = g_quark_from_static_string("atl-cairo-level");
	g_mutex_lock(&mutex);
	GWeakRef *weak = g_object_get_qdata(G_OBJECT(texture), quark);
	GdkTexture *pixels = weak ? g_weak_ref_get(weak) : NULL;
	if (pixels && GPOINTER_TO_INT(g_object_get_qdata(G_OBJECT(pixels), level_quark)) > level) // too small for this place
		g_clear_object(&pixels);
	if (!pixels) {
		pixels = texture_in_cairo_format(texture);
		for (int i = 0; i < level; i++)
			pixels = halve_texture(pixels);
		if (level)
			g_object_set_qdata(G_OBJECT(pixels), level_quark, GINT_TO_POINTER(level));
		if (pixels != texture) {
			if (weak) {
				g_weak_ref_set(weak, pixels);
			} else {
				weak = g_new0(GWeakRef, 1);
				g_weak_ref_init(weak, pixels);
				g_object_set_qdata_full(G_OBJECT(texture), quark, weak, weak_ref_free);
			}
		}
	}
	g_mutex_unlock(&mutex);

	cairo_t *cr = atl_snapshot_append_cairo(snapshot, bounds);
	static const cairo_user_data_key_t pixels_key;
	cairo_surface_set_user_data(cairo_get_target(cr), &pixels_key, g_object_ref(pixels), g_object_unref);
	/* The node records a snapshot of the surface, and cairo copies all pixels for its snapshots once the surface goes
	 * away. So the texture keeps one surface for all places that show it, in every frame. */
	static GMutex surface_mutex;
	const GQuark surface_quark = g_quark_from_static_string("atl-cairo-surface");
	g_mutex_lock(&surface_mutex);
	cairo_surface_t *surface = g_object_get_qdata(G_OBJECT(pixels), surface_quark);
	if (!surface) {
		surface = texture_surface(pixels);
		g_object_set_qdata_full(G_OBJECT(pixels), surface_quark, surface, (GDestroyNotify)cairo_surface_destroy);
	}
	cairo_pattern_t *pattern = cairo_pattern_create_for_surface(surface);
	cairo_pattern_set_extend(pattern, CAIRO_EXTEND_PAD);
	if (nearest) {
		cairo_pattern_set_filter(pattern, CAIRO_FILTER_NEAREST);
		cairo_set_antialias(cr, CAIRO_ANTIALIAS_NONE); // else lines show between tiles that do not end at whole pixels
	} else if (scale_x > 0) { // the default looks at more pixels to make a picture smaller, which the copy has done
		cairo_pattern_set_filter(pattern, CAIRO_FILTER_BILINEAR);
	}
	cairo_matrix_t matrix;
	cairo_matrix_init_scale(&matrix, gdk_texture_get_width(pixels) / w, gdk_texture_get_height(pixels) / h);
	cairo_matrix_translate(&matrix, -bounds->origin.x, -bounds->origin.y);
	cairo_pattern_set_matrix(pattern, &matrix);
	cairo_set_source(cr, pattern);
	cairo_pattern_destroy(pattern);
	cairo_rectangle(cr, bounds->origin.x, bounds->origin.y, w, h);
	cairo_fill(cr);
	cairo_destroy(cr);
	g_mutex_unlock(&surface_mutex);
	g_object_unref(pixels);
}

struct texture_part {
	int x, y, width, height;
};

static guint texture_part_hash(gconstpointer key)
{
	const struct texture_part *part = key;
	return ((part->x * 31u + part->y) * 31u + part->width) * 31u + part->height;
}

static gboolean texture_part_equal(gconstpointer a, gconstpointer b)
{
	return !memcmp(a, b, sizeof(struct texture_part));
}

#define MAX_TEXTURE_PARTS 4096

/* A small part of a texture as a texture of its own on the same pixels, for maps of tiles from one picture: GSK's
 * cairo renderer goes through all pixels of a texture for each place that shows a part of it. The same part is the
 * same texture in the next frame, so GSK sees what has not changed. NULL: draw the whole texture under a clip. A new
 * reference. */
GdkTexture *atl_texture_part(GdkTexture *texture, int x, int y, int width, int height)
{
	if (!draws_with_cairo() || !GDK_IS_MEMORY_TEXTURE(texture) || width <= 0 || height <= 0
	    || (gint64)width * height >= CAIRO_SURFACE_MIN_PIXELS || x < 0 || y < 0
	    || x > gdk_texture_get_width(texture) - width || y > gdk_texture_get_height(texture) - height)
		return NULL;
	GdkMemoryFormat format = gdk_texture_get_format(texture);
	switch (format) {
		case GDK_MEMORY_B8G8R8A8_PREMULTIPLIED:
		case GDK_MEMORY_R8G8B8A8_PREMULTIPLIED:
		case GDK_MEMORY_B8G8R8A8:
		case GDK_MEMORY_R8G8B8A8:
		case GDK_MEMORY_B8G8R8X8:
		case GDK_MEMORY_R8G8B8X8:
			break;
		default:
			return NULL;
	}

	static GMutex mutex;
	const GQuark quark = g_quark_from_static_string("atl-texture-parts");
	const struct texture_part key = {x, y, width, height};
	g_mutex_lock(&mutex);
	GHashTable *parts = g_object_get_qdata(G_OBJECT(texture), quark);
	if (!parts) {
		parts = g_hash_table_new_full(texture_part_hash, texture_part_equal, g_free, g_object_unref);
		g_object_set_qdata_full(G_OBJECT(texture), quark, parts, (GDestroyNotify)g_hash_table_unref);
	}
	GdkTexture *part = g_hash_table_lookup(parts, &key);
	if (part) {
		g_object_ref(part);
	} else {
		/* the downloader hands out the texture's own bytes when no conversion is needed */
		GdkTextureDownloader *downloader = gdk_texture_downloader_new(texture);
		gdk_texture_downloader_set_format(downloader, format);
		gsize stride;
		GBytes *bytes = gdk_texture_downloader_download_bytes(downloader, &stride);
		gdk_texture_downloader_free(downloader);
		GBytes *part_bytes = g_bytes_new_from_bytes(bytes, y * stride + x * 4, (height - 1) * stride + width * 4);
		g_bytes_unref(bytes);
		part = gdk_memory_texture_new(width, height, format, part_bytes, stride);
		g_bytes_unref(part_bytes);
		if (g_hash_table_size(parts) >= MAX_TEXTURE_PARTS)
			g_hash_table_remove_all(parts);
		g_hash_table_insert(parts, g_memdup2(&key, sizeof(key)), g_object_ref(part));
	}
	g_mutex_unlock(&mutex);
	return part;
}

/* The PangoContext for text in the current thread. Pango font maps are not thread-safe: only the main thread uses
 * the window's context; other threads (apps drawing text into a Bitmap from worker threads) get a context of their
 * own on the thread's own default font map, with the resolution and font options of the window's context, as taken
 * on the main thread (atl_display_info) */
extern int atl_app_fonts_added; // android_graphics_Typeface.c

/* The font of the window's context, for paints without a typeface: a new context has Pango's own default, "serif" (the
 * labels of NoiseCapture's spectrogram). The older ones stay, since threads may still use them */
static PangoFontDescription *window_font;

PangoContext *atl_pango_context(void)
{
	if (!main_thread_id || g_thread_self() == main_thread_id) {
		PangoContext *window_context = gtk_widget_get_pango_context(window);
		static guint font_serial;
		guint serial = pango_context_get_serial(window_context); // changes with the font
		if (serial != font_serial) {
			font_serial = serial;
			PangoFontDescription *font = pango_context_get_font_description(window_context);
			if (font && (!window_font || !pango_font_description_equal(font, window_font)))
				g_atomic_pointer_set(&window_font, pango_font_description_copy(font));
		}
		return window_context;
	}
	PangoContext *context = g_private_get(&thread_pango_context);
	if (!context) {
		context = pango_font_map_create_context(pango_cairo_font_map_get_default());
		if (atl_display_info.pango_resolution)
			pango_cairo_context_set_resolution(context, atl_display_info.pango_resolution);
		pango_cairo_context_set_font_options(context, atl_display_info.pango_font_options);
		/* a new context rounds the width of each glyph to whole pixels; a text measured like that does not fit
		 * the label that shows it (React Native measures on its own threads) */
		pango_context_set_round_glyph_positions(context, atl_display_info.pango_round_glyph_positions);
		g_private_set(&thread_pango_context, context);
	}
	static GPrivate thread_font;
	PangoFontDescription *font = g_atomic_pointer_get(&window_font);
	if (font != g_private_get(&thread_font)) {
		pango_context_set_font_description(context, font);
		g_private_set(&thread_font, font);
	}
	static GPrivate thread_app_fonts;
	int added = g_atomic_int_get(&atl_app_fonts_added);
	if (GPOINTER_TO_INT(g_private_get(&thread_app_fonts)) != added) { // the thread's font map does not know the new ones
		PangoFontMap *font_map = pango_context_get_font_map(context);
		if (PANGO_IS_FC_FONT_MAP(font_map))
			pango_fc_font_map_config_changed(PANGO_FC_FONT_MAP(font_map));
		g_private_set(&thread_app_fonts, GINT_TO_POINTER(added));
	}
	return context;
}

static GPrivate thread_hinted_pango_context = G_PRIVATE_INIT(g_object_unref);

/* The description on top of the context's, as a PangoLayout takes it. pango_context_load_font() and
 * pango_context_get_metrics() don't do that: for a description without a family, which is Android's default font, they
 * answered for the desktop's (DejaVu Sans) and not for Roboto. */
PangoFontDescription *atl_full_font_description(PangoContext *context, const PangoFontDescription *desc)
{
	PangoFontDescription *full = pango_font_description_copy(pango_context_get_font_description(context));
	pango_font_description_merge(full, desc, TRUE);
	return full;
}

PangoFont *atl_load_font(PangoContext *context, const PangoFontDescription *desc)
{
	PangoFontDescription *full = atl_full_font_description(context, desc);
	PangoFont *font = pango_context_load_font(context, full);
	pango_font_description_free(full);
	return font;
}

/* Like atl_pango_context(), with the same font map, resolution and font options, but slight hinting: for the text of
 * a Paint with HINTING_ON in a font that hints itself (android_paint_pango_context()). With full or medium hinting
 * GTK 4.24 puts each glyph at whole pixels and cuts the right edge of some (the n of "Home screen" in Josefin Sans,
 * Grace Launcher); slight hinting moves outlines up and down only, as FreeType's interpreter for a font's own hints
 * does on Android. */
PangoContext *atl_pango_context_hinted(void)
{
	PangoContext *context = g_private_get(&thread_hinted_pango_context);
	PangoContext *base = atl_pango_context(); // also tells the font map of new fonts
	if (!context) {
		const cairo_font_options_t *base_options = pango_cairo_context_get_font_options(base);
		cairo_font_options_t *options = base_options ? cairo_font_options_copy(base_options) : cairo_font_options_create();
		cairo_font_options_set_hint_style(options, CAIRO_HINT_STYLE_SLIGHT);
		context = pango_font_map_create_context(pango_context_get_font_map(base));
		pango_context_set_font_description(context, pango_context_get_font_description(base));
		pango_context_set_language(context, pango_context_get_language(base));
		pango_cairo_context_set_resolution(context, pango_cairo_context_get_resolution(base));
		pango_cairo_context_set_font_options(context, options);
		pango_context_set_round_glyph_positions(context, pango_context_get_round_glyph_positions(base));
		cairo_font_options_destroy(options);
		g_private_set(&thread_hinted_pango_context, context);
	}
	return context;
}

/* the placeholder of a ReplacementSpan at byte index in the layout: x of its left edge, top, baseline and bottom of
 * its line, in Pango units of the layout (the arguments of AOSP ReplacementSpan.draw()); FALSE when an ellipsis
 * has taken its place (AOSP TextLine draws no replacement inside the ellipsis) */
gboolean atl_pango_layout_placeholder(PangoLayout *layout, guint index, float place[4])
{
	PangoLayoutIter *iter = pango_layout_get_iter(layout);
	gboolean shown = FALSE;
	do {
		PangoLayoutRun *run = pango_layout_iter_get_run_readonly(iter);
		if (!run || index < (guint)run->item->offset || index >= (guint)(run->item->offset + run->item->length))
			continue;
		shown = !(run->item->analysis.flags & PANGO_ANALYSIS_FLAG_IS_ELLIPSIS);
		break;
	} while (pango_layout_iter_next_run(iter));
	int top, bottom;
	pango_layout_iter_get_line_yrange(iter, &top, &bottom);
	int baseline = pango_layout_iter_get_baseline(iter);
	pango_layout_iter_free(iter);
	if (!shown)
		return FALSE;
	PangoRectangle pos;
	pango_layout_index_to_pos(layout, index, &pos);
	place[0] = (float)MIN(pos.x, pos.x + pos.width) / PANGO_SCALE;
	place[1] = (float)top / PANGO_SCALE;
	place[2] = (float)baseline / PANGO_SCALE;
	place[3] = (float)bottom / PANGO_SCALE;
	return TRUE;
}

/* Fades the opacity of a widget from its current opacity to `to`, with the default interpolator of
 * Android's animators (AccelerateDecelerate), then calls done (unless cancelled or replaced). Used for
 * what Android animates as a whole window: popups, and the dim behind dialogs. */
struct fade {
	double from;
	double to;
	gint64 start;
	gint64 duration;
	AtlFadeDone done;
	guint tick_id;
};

static gboolean fade_tick(GtkWidget *widget, GdkFrameClock *clock, gpointer user_data)
{
	struct fade *fade = user_data;
	gint64 now = gdk_frame_clock_get_frame_time(clock);
	if (!fade->start)
		fade->start = now;
	double t = fade->duration > 0 ? (double)(now - fade->start) / fade->duration : 1;
	if (t > 1)
		t = 1;
	double v = cos((t + 1) * G_PI) / 2 + 0.5;
	gtk_widget_set_opacity(widget, fade->from + (fade->to - fade->from) * v);
	if (t < 1)
		return G_SOURCE_CONTINUE;
	AtlFadeDone done = fade->done;
	fade->tick_id = 0;
	g_object_set_data(G_OBJECT(widget), "atl-fade", NULL);
	if (done)
		done(widget);
	return G_SOURCE_REMOVE;
}

static void fade_free(gpointer data)
{
	g_free(data);
}

void atl_fade_widget_cancel(GtkWidget *widget)
{
	struct fade *fade = g_object_get_data(G_OBJECT(widget), "atl-fade");
	if (!fade)
		return;
	if (fade->tick_id)
		gtk_widget_remove_tick_callback(widget, fade->tick_id);
	g_object_set_data(G_OBJECT(widget), "atl-fade", NULL);
}

void atl_fade_widget(GtkWidget *widget, double to, int duration_ms, AtlFadeDone done)
{
	atl_fade_widget_cancel(widget);
	if (duration_ms <= 0) {
		gtk_widget_set_opacity(widget, to);
		if (done)
			done(widget);
		return;
	}
	struct fade *fade = g_new0(struct fade, 1);
	fade->from = gtk_widget_get_opacity(widget);
	fade->to = to;
	fade->duration = (gint64)duration_ms * 1000;
	fade->done = done;
	g_object_set_data_full(G_OBJECT(widget), "atl-fade", fade, fade_free);
	fade->tick_id = gtk_widget_add_tick_callback(widget, fade_tick, fade, NULL);
}

/* GtkWindow's move-focus (Tab, Shift+Tab, when the focused widget did not use the key): the focus
 * moves as Android's ViewRootImpl moves it, by the focus search of the window's views
 * (Window.moveFocusOnTab(), FocusFinder), not in the order of the GTK widgets; the title bar is not
 * part of the Android window. The root of the views is the window's content, or the activity's page
 * that is shown in the main window. */
static void on_move_focus(GtkWidget *widget, GtkDirectionType direction, gpointer user_data)
{
	GtkWindow *window = GTK_WINDOW(widget);
	if (direction != GTK_DIR_TAB_FORWARD && direction != GTK_DIR_TAB_BACKWARD)
		return;
	g_signal_stop_emission_by_name(widget, "move-focus");
	/* a key leaves touch mode before it is handled (ViewRootImpl.ensureTouchMode(false)): the focus search
	 * of the views then finds the views that are not focusable in touch mode, too */
	gtk_window_set_focus_visible(window, TRUE);
	GtkWidget *root = gtk_window_get_child(window);
	GtkWidget *stack = activity_pages_stack();
	if (stack && gtk_widget_get_root(stack) == GTK_ROOT(window))
		root = activity_pages_top();
	if (root && WRAPPER_IS_WIDGET(root) && WRAPPER_WIDGET(root)->jobj) {
		JNIEnv *env = get_jni_env();
		J__Window__moveFocusOnTab(env, WRAPPER_WIDGET(root)->jobj, direction == GTK_DIR_TAB_FORWARD);
		if ((*env)->ExceptionCheck(env)) {
			(*env)->ExceptionDescribe(env);
			(*env)->ExceptionClear(env);
		}
	}
	gtk_window_set_focus_visible(window, TRUE);
}

/* a press of the pointer (which ATL hands to the app as touch) enters touch mode, which hides the
 * focus (Android: ViewRootImpl.ensureTouchMode()); Tab leaves it again (on_move_focus) */
static gboolean on_pointer_event(GtkEventControllerLegacy *controller, GdkEvent *event, GtkWindow *window)
{
	GdkEventType type = gdk_event_get_event_type(event);
	if (type == GDK_BUTTON_PRESS || type == GDK_TOUCH_BEGIN)
		gtk_window_set_focus_visible(window, FALSE);
	return FALSE;
}

void atl_window_android_tab_focus(GtkWindow *window)
{
	g_signal_connect(window, "move-focus", G_CALLBACK(on_move_focus), NULL);
	GtkEventController *controller = gtk_event_controller_legacy_new();
	gtk_event_controller_set_propagation_phase(controller, GTK_PHASE_CAPTURE);
	g_signal_connect(controller, "event", G_CALLBACK(on_pointer_event), window);
	gtk_widget_add_controller(GTK_WIDGET(window), controller);
}

/* Mouse wheel acceleration as in AOSP's InputReader: CursorInputMapper runs the wheel deltas through
 * a VelocityControl per axis (input/VelocityControl.c, a port of libs/input/VelocityControl.cpp), with
 * InputReaderConfiguration's wheelVelocityControlParameters (scale 1, low threshold 15, high threshold 50,
 * acceleration 4): a wheel spun faster than 15 notches/s scrolls up to 4 times as far per notch (full at
 * 50/s). GTK delivers the notches unaccelerated, and a GdkEvent cannot be built with other deltas, so the
 * event is delivered once more for every whole notch the acceleration adds (the remainder is carried to
 * the next event). This happens before any widget sees the event, so views (ACTION_SCROLL) and WebViews
 * (WebKit scrolls on its own) are accelerated alike. */
static struct {
	struct velocity_control x, y; // mWheelXVelocityControl, mWheelYVelocityControl
	gboolean initialized;
	nsecs_t last_event_time;
	float pending; // accelerated notches not yet delivered (fraction of an event)
	gboolean redelivering;
} wheel;

static gboolean on_wheel_event(GtkEventControllerLegacy *controller, GdkEvent *event, gpointer user_data)
{
	if (wheel.redelivering || gdk_event_get_event_type(event) != GDK_SCROLL || gdk_scroll_event_get_unit(event) != GDK_SCROLL_UNIT_WHEEL)
		return FALSE;
	double dx, dy;
	gdk_scroll_event_get_deltas(event, &dx, &dy);
	if (!dx && !dy) {
		GdkScrollDirection direction = gdk_scroll_event_get_direction(event);
		dy = direction == GDK_SCROLL_DOWN ? 1 : direction == GDK_SCROLL_UP ? -1 : 0;
	}
	if (!dx && !dy)
		return FALSE;

	if (!wheel.initialized) {
		struct velocity_control_parameters parameters = {1.0f, 15.0f, 50.0f, 4.0f};
		velocity_control_init(&wheel.x);
		velocity_control_init(&wheel.y);
		velocity_control_set_parameters(&wheel.x, &parameters);
		velocity_control_set_parameters(&wheel.y, &parameters);
		wheel.initialized = TRUE;
	}

	nsecs_t when = (nsecs_t)gdk_event_get_time(event) * 1000000;
	/* InputReader accelerates each wheel event once, when it comes from the device. A WebView gets the
	 * events WebCore did not handle (at the end of the page) back from WebKitGTK with gdk_display_put_event(),
	 * so they pass this window again: they are not new input, and accelerating them again would deliver
	 * them again, back to WebKit, which hands them back once more (a loop that floods WebKit's wheel event
	 * queue, and the wheel turned the other way then waits behind it or is coalesced with it). */
	if (wheel.last_event_time && when <= wheel.last_event_time)
		return FALSE;
	if (wheel.last_event_time && when - wheel.last_event_time >= 500 * 1000000) // VelocityControl::STOP_TIME: the controls reset themselves
		wheel.pending = 0;
	wheel.last_event_time = when;

	float hscroll = dx, vscroll = dy;
	velocity_control_move(&wheel.y, when, NULL, &vscroll);
	velocity_control_move(&wheel.x, when, &hscroll, NULL);
	float scale = dy ? vscroll / dy : hscroll / dx;

	// the event itself is one delivery; deliver it again for each further whole multiple
	wheel.pending += scale - 1;
	GdkSurface *surface = gdk_event_get_surface(event);
	wheel.redelivering = TRUE;
	for (; wheel.pending >= 1; wheel.pending -= 1) {
		gboolean handled;
		g_signal_emit_by_name(surface, "event", event, &handled);
	}
	wheel.redelivering = FALSE;
	return FALSE;
}

void atl_window_android_wheel_acceleration(GtkWindow *window)
{
	GtkEventController *controller = gtk_event_controller_legacy_new();
	gtk_event_controller_set_propagation_phase(controller, GTK_PHASE_CAPTURE);
	g_signal_connect(controller, "event", G_CALLBACK(on_wheel_event), NULL);
	gtk_widget_add_controller(GTK_WIDGET(window), controller);
}

/* The back and forward buttons of a mouse (BTN_SIDE/BTN_EXTRA, GDK buttons 8 and 9) are keys on
 * Android, not presses: InputReader turns them into KEYCODE_BACK and KEYCODE_FORWARD
 * (synthesizeButtonKeys). So no view or WebView gets the press, the release of back goes back like
 * the back key, and forward has no default action. */
static gboolean on_mouse_back_event(GtkEventControllerLegacy *controller, GdkEvent *event, GCallback back)
{
	GdkEventType type = gdk_event_get_event_type(event);
	if (type != GDK_BUTTON_PRESS && type != GDK_BUTTON_RELEASE)
		return FALSE;
	guint button = gdk_button_event_get_button(event);
	if (button != 8 && button != 9)
		return FALSE;
	if (type == GDK_BUTTON_RELEASE && button == 8) {
		/* a key goes to the window with the input focus, not to the one under the pointer: while a dialog
		 * is shown that is the dialog (atl_window_set_key_window()), even if the pointer is outside of it */
		GtkWidget *window = gtk_event_controller_get_widget(GTK_EVENT_CONTROLLER(controller));
		GtkWidget *key_window = g_object_get_data(G_OBJECT(window), "key-window");
		GObject *target = key_window ? g_object_get_data(G_OBJECT(key_window), "mouse-back") : G_OBJECT(controller);
		if (target)
			((void (*)(gpointer))g_object_get_data(target, "back-fn"))(g_object_get_data(target, "back-data"));
	}
	return TRUE;
}

void atl_window_android_mouse_back(GtkWindow *window, GCallback back, gpointer data)
{
	GtkEventController *controller = gtk_event_controller_legacy_new();
	gtk_event_controller_set_propagation_phase(controller, GTK_PHASE_CAPTURE);
	g_object_set_data(G_OBJECT(controller), "back-data", data);
	g_object_set_data(G_OBJECT(controller), "back-fn", back);
	g_object_set_data(G_OBJECT(window), "mouse-back", controller);
	g_signal_connect(controller, "event", G_CALLBACK(on_mouse_back_event), back);
	gtk_widget_add_controller(GTK_WIDGET(window), controller);
}

/* The window that takes the keys of an app window, while it has the input focus above it (a dialog),
 * or NULL again (see atl_window_android_mouse_back()). */
void atl_window_set_key_window(GtkWindow *window, GtkWindow *key_window)
{
	g_object_set_data(G_OBJECT(window), "key-window", key_window);
}

GVariant *intent_serialize(JNIEnv *env, jobject intent)
{
	if (!intent)
		return NULL;
	jstring action_jstr = _GET_OBJ_FIELD(intent, "action", "Ljava/lang/String;");
	jobject component = _GET_OBJ_FIELD(intent, "component", "Landroid/content/ComponentName;");
	jstring className_jstr = component ? _GET_OBJ_FIELD(component, "mClass", "Ljava/lang/String;") : NULL;
	jstring data_jstr = J__Intent__getDataString(env, intent);

	GVariantBuilder extras_builder;
	g_variant_builder_init(&extras_builder, G_VARIANT_TYPE_VARDICT);
	jobject extras = _GET_OBJ_FIELD(intent, "extras", "Landroid/os/Bundle;");
	jobject extras_key_set = J__BaseBundle__keySet(env, extras);
	jobjectArray extras_keys = J__Set__toArray(env, extras_key_set);
	jsize extras_keys_length = (*env)->GetArrayLength(env, extras_keys);
	jclass parcelable_class = _CACHED_CLASS(Parcelable);
	for (jint i = 0; i < extras_keys_length; i++) {
		jstring key_jstr = (*env)->GetObjectArrayElement(env, extras_keys, i);
		jobject value_jobj = J__BaseBundle__get(env, extras, key_jstr);
		if (!key_jstr || !value_jobj)
			continue;
		const char *key = (*env)->GetStringUTFChars(env, key_jstr, NULL);
		if ((*env)->IsInstanceOf(env, value_jobj, _CLASS(key_jstr))) {
			const char *value = (*env)->GetStringUTFChars(env, value_jobj, NULL);
			g_variant_builder_add(&extras_builder, "{sv}", key, g_variant_new_string(value));
			(*env)->ReleaseStringUTFChars(env, value_jobj, value);
		} else if ((*env)->IsInstanceOf(env, value_jobj, parcelable_class)) {
			GVariantBuilder parcel_builder;
			g_variant_builder_init(&parcel_builder, G_VARIANT_TYPE_TUPLE);
			jobject parcel = J_new__GVariantBuilderParcel(env, _INTPTR(&parcel_builder));
			J__Parcel__writeParcelable(env, parcel, value_jobj, 0);
			GVariant *parcel_variant = g_variant_builder_end(&parcel_builder);
			g_variant_builder_add(&extras_builder, "{sv}", key, parcel_variant);
			(*env)->DeleteLocalRef(env, parcel);
		} else {
			printf("intent_serialize: skipping non-string, non-parcelable extra: %s\n", key);
		}
		(*env)->ReleaseStringUTFChars(env, key_jstr, key);
		(*env)->DeleteLocalRef(env, key_jstr);
		(*env)->DeleteLocalRef(env, value_jobj);
	}

	const char *action = action_jstr ? (*env)->GetStringUTFChars(env, action_jstr, NULL) : NULL;
	const char *className = className_jstr ? (*env)->GetStringUTFChars(env, className_jstr, NULL) : NULL;
	const char *data = data_jstr ? (*env)->GetStringUTFChars(env, data_jstr, NULL) : NULL;
	const char *dbus_name = g_application_get_application_id(g_application_get_default());
	GVariant *variant = g_variant_new(INTENT_G_VARIANT_TYPE_STRING, action ?: "", className ?: "", data ?: "", &extras_builder, dbus_name);
	if (action_jstr)
		(*env)->ReleaseStringUTFChars(env, action_jstr, action);
	if (className_jstr)
		(*env)->ReleaseStringUTFChars(env, className_jstr, className);
	if (data_jstr)
		(*env)->ReleaseStringUTFChars(env, data_jstr, data);
	return variant;
}

jobject intent_deserialize(JNIEnv *env, GVariant *variant)
{
	const char *action;
	const char *className;
	const char *data;
	GVariantIter *extras;
	g_variant_get(variant, INTENT_G_VARIANT_TYPE_STRING, &action, &className, &data, &extras, NULL);
	if (action && action[0] == '\0')
		action = NULL;
	if (className && className[0] == '\0')
		className = NULL;
	if (data && data[0] == '\0')
		data = NULL;

	jobject intent = J_new__Intent(env);
	_SET_OBJ_FIELD(intent, "action", "Ljava/lang/String;", _JSTRING(action));
	if (className)
		J__Intent__setClassName(env, intent, _GET_STATIC_OBJ_FIELD(_CACHED_CLASS(Context), "this_application", "Landroid/app/Application;"), _JSTRING(className));
	if (data)
		_SET_OBJ_FIELD(intent, "data", "Landroid/net/Uri;", J__Uri__parse(env, _JSTRING(data)));
	const char *key;
	GVariant *value;
	while (g_variant_iter_loop(extras, "{sv}", &key, &value)) {
		if (g_variant_is_of_type(value, G_VARIANT_TYPE_STRING)) {
			J__Intent__putExtraCharSequence(env, intent, _JSTRING(key), _JSTRING(g_variant_get_string(value, NULL)));
		} else if (g_variant_is_of_type(value, G_VARIANT_TYPE_INT32)) {
			J__Intent__putExtraInt(env, intent, _JSTRING(key), g_variant_get_int32(value));
		} else if (g_variant_is_of_type(value, G_VARIANT_TYPE_INT64)) {
			J__Intent__putExtraLong(env, intent, _JSTRING(key), g_variant_get_int64(value));
		} else if (g_variant_is_of_type(value, G_VARIANT_TYPE_BYTESTRING)) {
			gsize size;
			const int8_t *message = g_variant_get_fixed_array(value, &size, 1);
			jbyteArray bytesMessage = (*env)->NewByteArray(env, size);
			(*env)->SetByteArrayRegion(env, bytesMessage, 0, size, message);
			J__Intent__putExtraByteArray(env, intent, _JSTRING(key), bytesMessage);
		} else if (g_variant_is_of_type(value, G_VARIANT_TYPE_TUPLE)) {
			GVariantIter parcel_iter;
			g_variant_iter_init(&parcel_iter, value);
			jobject class_loader = J__Context__getClassLoader(env, _GET_STATIC_OBJ_FIELD(_CACHED_CLASS(Context), "this_application", "Landroid/app/Application;"));
			jobject parcel = J_new__GVariantIterParcel(env, _INTPTR(&parcel_iter));
			jobject parcelable = J__Parcel__readParcelable(env, parcel, class_loader);
			if ((*env)->ExceptionCheck(env)) {
				(*env)->ExceptionDescribe(env);
				(*env)->ExceptionClear(env);
			}
			J__Intent__putExtraParcelable(env, intent, _JSTRING(key), parcelable);
			(*env)->DeleteLocalRef(env, parcelable);
			(*env)->DeleteLocalRef(env, parcel);
		}
	}
	g_variant_iter_free(extras);
	return intent;
}

/* the part of the window that belongs to the app: without the title bar and the frame. It is the app's screen,
 * whose size native_updateDisplaySize() in android_content_Context.c takes. The navigation bar is in a box below it. */
GtkWidget *atl_window_content(GtkWindow *toplevel)
{
	GtkWidget *content = gtk_window_get_child(toplevel);
	if (GTK_IS_BOX(content))
		content = gtk_widget_get_first_child(content);
	return content;
}

/* From a position on the surface of native, such as gdk_event_get_position() gives, to one on the app's screen, as
 * getRawX() and getLocationOnScreen() give it. Apps take the screen's origin for that of their window: they place
 * views in the decor view there and compare positions with the size of the display. */
void atl_surface_to_screen(GtkNative *native, double *x, double *y)
{
	while (GTK_IS_POPOVER(native)) {
		GdkSurface *surface = gtk_native_get_surface(native);
		GtkWidget *parent = gtk_widget_get_parent(GTK_WIDGET(native));
		if (surface && GDK_IS_POPUP(surface)) {
			*x += gdk_popup_get_position_x(GDK_POPUP(surface));
			*y += gdk_popup_get_position_y(GDK_POPUP(surface));
		}
		native = parent ? gtk_widget_get_native(parent) : NULL;
	}
	GtkWidget *content = GTK_IS_WINDOW(native) ? atl_window_content(GTK_WINDOW(native)) : NULL;
	graphene_point_t origin;
	double off_x, off_y;
	if (!content || !gtk_widget_compute_point(content, GTK_WIDGET(native), &GRAPHENE_POINT_INIT(0, 0), &origin))
		return;
	gtk_native_get_surface_transform(native, &off_x, &off_y);
	*x -= origin.x + off_x;
	*y -= origin.y + off_y;
}

/* a point of the widget in the surface of its window; a widget in a popup (a popover has a surface
 * of its own) is placed by the popup's position on its parent's surface, like a view in a popup
 * window on Android, whose location on screen includes the position of the popup */
gboolean atl_compute_point_in_window(GtkWidget *widget, const graphene_point_t *point_in, graphene_point_t *point_out)
{
	GtkNative *native = gtk_widget_get_native(widget);
	double off_x, off_y;
	if (!native || !gtk_widget_compute_point(widget, GTK_WIDGET(native), point_in, point_out))
		return FALSE;
	gtk_native_get_surface_transform(native, &off_x, &off_y);
	point_out->x += off_x;
	point_out->y += off_y;
	while (GTK_IS_POPOVER(native)) {
		GdkSurface *surface = gtk_native_get_surface(native);
		GtkWidget *parent = gtk_widget_get_parent(GTK_WIDGET(native));
		native = parent ? gtk_widget_get_native(parent) : NULL;
		if (!native || !surface || !GDK_IS_POPUP(surface))
			return FALSE;
		point_out->x += gdk_popup_get_position_x(GDK_POPUP(surface));
		point_out->y += gdk_popup_get_position_y(GDK_POPUP(surface));
	}
	return TRUE;
}

/* The matrix of a view as a transform, taking next. GSK does not look into the matrix of gsk_transform_matrix(): it
 * draws what is below through an offscreen, and with cairo as a pink rectangle. Perspective, for which cairo has no
 * drawing, is flattened there, so that it is right around the center of the view. */
GskTransform *atl_transform_matrix(GskTransform *next, const graphene_matrix_t *matrix, float center_x, float center_y)
{
	gboolean perspective = fabsf(graphene_matrix_get_value(matrix, 0, 3)) >= 1e-6f || fabsf(graphene_matrix_get_value(matrix, 1, 3)) >= 1e-6f
	                    || fabsf(graphene_matrix_get_value(matrix, 3, 3) - 1) >= 1e-6f;
	if (perspective && !draws_with_cairo())
		return gsk_transform_matrix(next, matrix);
	float px = graphene_matrix_get_value(matrix, 0, 3), py = graphene_matrix_get_value(matrix, 1, 3);
	float w = px * center_x + py * center_y + graphene_matrix_get_value(matrix, 3, 3);
	float xx = graphene_matrix_get_value(matrix, 0, 0), yx = graphene_matrix_get_value(matrix, 0, 1);
	float xy = graphene_matrix_get_value(matrix, 1, 0), yy = graphene_matrix_get_value(matrix, 1, 1);
	/* where the center comes to be, and the derivative there */
	float x = (xx * center_x + xy * center_y + graphene_matrix_get_value(matrix, 3, 0)) / w;
	float y = (yx * center_x + yy * center_y + graphene_matrix_get_value(matrix, 3, 1)) / w;
	xx = (xx - x * px) / w, xy = (xy - x * py) / w;
	yx = (yx - y * px) / w, yy = (yy - y * py) / w;
	float dx = x - xx * center_x - xy * center_y, dy = y - yx * center_x - yy * center_y;
	/* seen from the side or shrunk to nothing, or not a number */
	if (!(fabsf(xx * yy - xy * yx) >= ATL_MIN_VIEW_SCALE * ATL_MIN_VIEW_SCALE) || !isfinite(xx + yx + xy + yy + dx + dy))
		return gsk_transform_scale(next, 0, 0);
	return gsk_transform_matrix_2d(next, xx, yx, xy, yy, dx, dy);
}

/*
 * Concatenate an android.graphics.Matrix to the snapshot like Skia's SkCanvas::concat(const SkMatrix&):
 * an identity matrix changes nothing, and translate/scale matrices (SkMatrix::getType() without
 * kAffine/kPerspective) stay translate/scale transforms. GSK can't classify a raw matrix, so every
 * gtk_snapshot_transform_matrix() is an "unknown" transform for it and goes through its generic
 * offscreen path, which breaks below views that are scaled almost to zero (e.g. the SwipeRefreshLayout
 * spinner at the end of its scale-down animation, ImageView's identity draw matrix inside it): the
 * stroke mask comes out NaN-sized and the renderer crashes.
 */
void atl_snapshot_concat_matrix(GtkSnapshot *snapshot, const graphene_matrix_t *matrix)
{
	if (graphene_matrix_is_identity(matrix))
		return;
	if (graphene_matrix_is_2d(matrix) && graphene_matrix_get_value(matrix, 0, 1) == 0.f && graphene_matrix_get_value(matrix, 1, 0) == 0.f) {
		gtk_snapshot_translate(snapshot, &GRAPHENE_POINT_INIT(graphene_matrix_get_value(matrix, 3, 0), graphene_matrix_get_value(matrix, 3, 1)));
		gtk_snapshot_scale(snapshot, graphene_matrix_get_value(matrix, 0, 0), graphene_matrix_get_value(matrix, 1, 1));
		return;
	}
	/* a GskTransform made from a raw matrix has an unknown category, and GSK draws such a
	 * transform node as a pink fallback; so build other 2D affine matrices (rotations) from
	 * translate * rotate * skew * scale, which keeps the 2D category */
	/* graphene_matrix_is_2d() wants exact zeros, which rotations do not leave; an android Matrix
	 * is 2D unless it has perspective */
	if (fabsf(graphene_matrix_get_value(matrix, 0, 3)) < 1e-6f && fabsf(graphene_matrix_get_value(matrix, 1, 3)) < 1e-6f &&
	    fabsf(graphene_matrix_get_value(matrix, 3, 3) - 1.f) < 1e-6f) {
		double xx = graphene_matrix_get_value(matrix, 0, 0), yx = graphene_matrix_get_value(matrix, 0, 1);
		double xy = graphene_matrix_get_value(matrix, 1, 0), yy = graphene_matrix_get_value(matrix, 1, 1);
		double x0 = graphene_matrix_get_value(matrix, 3, 0), y0 = graphene_matrix_get_value(matrix, 3, 1);
		double sx = hypot(xx, yx);
		double sy = sx ? (xx * yy - yx * xy) / sx : 0;
		if (sx && sy) {
			double shear = (xx * xy + yx * yy) / sx;
			GskTransform *transform = gsk_transform_translate(NULL, &GRAPHENE_POINT_INIT(x0, y0));
			transform = gsk_transform_rotate(transform, atl_angle(atan2(yx, xx) * 180 / G_PI));
			transform = gsk_transform_skew(transform, atan(shear / sy) * 180 / G_PI, 0);
			transform = gsk_transform_scale(transform, sx, sy);
			gtk_snapshot_transform(snapshot, transform);
			gsk_transform_unref(transform);
			return;
		}
	}
	GskTransform *transform = atl_transform_matrix(NULL, matrix, 0, 0);
	gtk_snapshot_transform(snapshot, transform);
	gsk_transform_unref(transform);
}

/* Touch targets per window, as AOSP's InputDispatcher keeps them: a pointer's gesture belongs to the
 * window that got its ACTION_DOWN, and a window gets the moves and the up of a gesture only if it got
 * the down (InputDispatcher::findTouchedWindowTargetsLocked(); the same holds for the next ViewGroup in
 * ViewGroup.dispatchTouchEvent(), which drops them without a touch target). GTK passes the rest of a
 * press on to the window below once the popup that took the press (a closing grabbing popover, a
 * touch-modal window, a dialog) is gone, so the window drops the moves and the release it got no
 * press for. The pointer moving without a button is a hover and always passes. */
#define BUTTONS_MASK (GDK_BUTTON1_MASK | GDK_BUTTON2_MASK | GDK_BUTTON3_MASK | GDK_BUTTON4_MASK | GDK_BUTTON5_MASK)

static gpointer press_key(GtkWidget *window, GdkEvent *event)
{
	GdkEventSequence *sequence = gdk_event_get_event_sequence(event);
	return sequence ? (gpointer)sequence : (gpointer)window; /* the mouse has no sequence */
}

static gboolean on_gesture_event(GtkEventControllerLegacy *controller, GdkEvent *event, GHashTable *pressed)
{
	GtkWidget *window = gtk_event_controller_get_widget(GTK_EVENT_CONTROLLER(controller));
	GdkEventType type = gdk_event_get_event_type(event);
	gpointer key = press_key(window, event);
	GdkModifierType buttons = gdk_event_get_modifier_state(event) & BUTTONS_MASK;
	switch (type) {
	case GDK_BUTTON_PRESS:
	case GDK_TOUCH_BEGIN:
		g_hash_table_add(pressed, key);
		return FALSE;
	case GDK_MOTION_NOTIFY:
		if (!buttons) { /* a hover; a gesture whose release this window never got is over, too */
			g_hash_table_remove(pressed, key);
			return FALSE;
		}
		return !g_hash_table_contains(pressed, key);
	case GDK_TOUCH_UPDATE:
		return !g_hash_table_contains(pressed, key);
	case GDK_BUTTON_RELEASE: {
		gboolean got_press = g_hash_table_contains(pressed, key);
		if (!(buttons & ~(GDK_BUTTON1_MASK << (gdk_button_event_get_button(event) - 1))))
			g_hash_table_remove(pressed, key);
		return !got_press;
	}
	case GDK_TOUCH_END:
	case GDK_TOUCH_CANCEL:
		return !g_hash_table_remove(pressed, key);
	default:
		return FALSE;
	}
}

/* AOSP's InputDispatcher finds the window and view under the pointer anew for every ACTION_DOWN. GTK
 * delivers a press to the widget it picked at the last motion of the pointer, so after the views moved
 * under a pointer that stands still (a pager turned the page, a new screen came up) the press would go
 * to the view that was there before: the first click after it was lost. So after each frame, if the
 * pointer is over another widget than the one GTK picked, GTK picks again: it does that when the old
 * widget's sensitivity changes (gtk_window_update_pointer_focus_on_state_change()). */
struct pointer_pick {
	GtkWidget *window;
	GWeakRef target; /* the widget GTK picked at the last pointer event */
	double x, y;
	gboolean inside;
	guint settle; /* timeout that picks again once the views stopped moving */
};

static void pointer_pick_free(struct pointer_pick *p)
{
	g_clear_handle_id(&p->settle, g_source_remove);
	g_weak_ref_clear(&p->target);
	g_free(p);
}

static void pointer_pick_update(GdkEvent *event, struct pointer_pick *p)
{
	switch (gdk_event_get_event_type(event)) {
	case GDK_LEAVE_NOTIFY:
		p->inside = FALSE;
		g_weak_ref_set(&p->target, NULL);
		return;
	case GDK_ENTER_NOTIFY:
	case GDK_MOTION_NOTIFY:
	case GDK_BUTTON_RELEASE:
		if (gdk_device_get_source(gdk_event_get_device(event)) == GDK_SOURCE_TOUCHSCREEN)
			return;
		if (gdk_event_get_surface(event) != gtk_native_get_surface(GTK_NATIVE(p->window))) {
			/* over a popup: picking in the window below it would lead the next click there */
			p->inside = FALSE;
			g_weak_ref_set(&p->target, NULL);
			return;
		}
		double x, y;
		if (!gdk_event_get_position(event, &x, &y))
			return;
		graphene_point_t point;
		if (!gtk_widget_compute_point(GTK_WIDGET(gtk_widget_get_native(p->window)), p->window, &GRAPHENE_POINT_INIT(x, y), &point))
			return;
		p->x = point.x;
		p->y = point.y;
		p->inside = TRUE;
		/* as GTK picks for a motion; after a release it picks anew, too (gtkmain.c) */
		g_weak_ref_set(&p->target, gtk_widget_pick(p->window, p->x, p->y, GTK_PICK_DEFAULT));
		return;
	default:
		return;
	}
}

static gboolean pointer_pick_update_cb(GtkEventControllerLegacy *controller, GdkEvent *event, struct pointer_pick *p)
{
	pointer_pick_update(event, p);
	return FALSE;
}

/* once the views under the pointer stopped moving: an animation passes widgets on its way (the gap
 * between two pages) which may contain the one that ends up under the pointer */
static gboolean pointer_pick_settled(struct pointer_pick *p)
{
	p->settle = 0;
	GtkWidget *target = g_weak_ref_get(&p->target);
	if (!target)
		return G_SOURCE_REMOVE;
	GtkWidget *now = gtk_widget_pick(p->window, p->x, p->y, GTK_PICK_DEFAULT);
	GdkSeat *seat = gdk_display_get_default_seat(gtk_widget_get_display(p->window));
	gboolean button_down = seat && (gdk_device_get_modifier_state(gdk_seat_get_pointer(seat)) & BUTTONS_MASK);
	/* not while a button is held (the gesture stays with its widget), and not when the new widget is
	 * inside the old one: GTK picks while the old one is insensitive and would stop above it */
	if (p->inside && now && now != target && !button_down && !gtk_widget_is_ancestor(now, target) && gtk_widget_get_sensitive(target)) {
		gtk_widget_set_sensitive(target, FALSE);
		GtkWidget *picked = gtk_widget_pick(p->window, p->x, p->y, GTK_PICK_DEFAULT); /* what GTK picked */
		gtk_widget_set_sensitive(target, TRUE);
		g_weak_ref_set(&p->target, picked);
	}
	g_object_unref(target);
	return G_SOURCE_REMOVE;
}

static void pointer_pick_after_paint(GdkFrameClock *clock, struct pointer_pick *p)
{
	if (!p->inside)
		return;
	GtkWidget *target = g_weak_ref_get(&p->target);
	if (!target)
		return;
	if (gtk_widget_pick(p->window, p->x, p->y, GTK_PICK_DEFAULT) != target) {
		g_clear_handle_id(&p->settle, g_source_remove);
		p->settle = g_timeout_add(100, G_SOURCE_FUNC(pointer_pick_settled), p);
	}
	g_object_unref(target);
}

static void pointer_pick_realize(GtkWidget *window, struct pointer_pick *p)
{
	g_signal_connect(gtk_widget_get_frame_clock(window), "after-paint", G_CALLBACK(pointer_pick_after_paint), p);
}

static void pointer_pick_unrealize(GtkWidget *window, struct pointer_pick *p)
{
	g_signal_handlers_disconnect_by_func(gtk_widget_get_frame_clock(window), pointer_pick_after_paint, p);
}

void atl_window_android_touch_targets(GtkWindow *window)
{
	GHashTable *pressed = g_hash_table_new(g_direct_hash, g_direct_equal);
	g_object_set_data_full(G_OBJECT(window), "touch-targets", pressed, (GDestroyNotify)g_hash_table_unref);
	GtkEventController *controller = gtk_event_controller_legacy_new();
	gtk_event_controller_set_propagation_phase(controller, GTK_PHASE_CAPTURE);
	g_signal_connect(controller, "event", G_CALLBACK(on_gesture_event), pressed);
	gtk_widget_add_controller(GTK_WIDGET(window), controller);

	struct pointer_pick *p = g_new0(struct pointer_pick, 1);
	p->window = GTK_WIDGET(window);
	g_weak_ref_init(&p->target, NULL);
	g_object_set_data_full(G_OBJECT(window), "pointer-pick", p, (GDestroyNotify)pointer_pick_free);
	controller = gtk_event_controller_legacy_new();
	gtk_event_controller_set_propagation_phase(controller, GTK_PHASE_CAPTURE);
	g_signal_connect(controller, "event", G_CALLBACK(pointer_pick_update_cb), p);
	gtk_widget_add_controller(GTK_WIDGET(window), controller);
	g_signal_connect(window, "realize", G_CALLBACK(pointer_pick_realize), p);
	g_signal_connect(window, "unrealize", G_CALLBACK(pointer_pick_unrealize), p);
	if (gtk_widget_get_realized(GTK_WIDGET(window)))
		pointer_pick_realize(GTK_WIDGET(window), p);
}

void atl_window_press_taken(GtkWidget *widget, GdkEvent *event)
{
	GtkRoot *root = gtk_widget_get_root(widget);
	GHashTable *pressed = root ? g_object_get_data(G_OBJECT(root), "touch-targets") : NULL;
	if (pressed)
		g_hash_table_remove(pressed, press_key(GTK_WIDGET(root), event));
}

/* ATL sets LC_ALL=C.UTF-8 for the apps (main.c), so GTK's own texts are English. GTK's dialogs stand in for
 * system UI (DocumentsUI, the chooser), which on Android speaks the user's language, not the app's C locale:
 * keep the user's message locale from before the override for them, C.UTF-8 for every other category. */
static locale_t user_messages_locale;

void atl_remember_user_locale(void)
{
	static const char *const variables[] = {"LC_ALL", "LC_MESSAGES", "LANG"};
	for (int i = 0; i < 3; i++) {
		const char *name = getenv(variables[i]);
		if (name && *name) {
			locale_t base = newlocale(LC_ALL_MASK, "C.UTF-8", (locale_t)0);
			if (base && !(user_messages_locale = newlocale(LC_MESSAGES_MASK, name, base)))
				freelocale(base);
			return;
		}
	}
}

/* the same for GTK's widgets in the app's windows, such as the context menu of text fields (Android's
 * floating toolbar): the GTK thread takes its messages from the user's locale. Numbers, time and character
 * types stay C.UTF-8 for the app's native code; so do the C library's own messages (strerror(), which
 * bionic has only in English): its text domain gets no catalog. */
void atl_use_user_messages_locale(void)
{
	if (!user_messages_locale)
		return;
	bindtextdomain("libc", "/dev/null");
	uselocale(user_messages_locale);
}

/* GTK's translation of one of its own texts (msgid as in GTK's sources) in the user's language */
const char *atl_gtk_text(const char *msgid)
{
	if (!user_messages_locale)
		return msgid;
	locale_t previous = uselocale(user_messages_locale);
	const char *text = dgettext("gtk40", msgid);
	uselocale(previous);
	return text;
}

/* a string of framework-res (com.android.internal.R.string.<name>) in the context's language, to be freed */
char *atl_framework_string(JNIEnv *env, jobject context, const char *name)
{
	jclass r_string = (*env)->FindClass(env, "com/android/internal/R$string");
	jint id = (*env)->GetStaticIntField(env, r_string, _STATIC_FIELD_ID(r_string, name, "I"));
	jstring text = (*env)->CallObjectMethod(env, context, _METHOD(_CLASS(context), "getString", "(I)Ljava/lang/String;"), id);
	const char *utf = _CSTRING(text);
	char *result = g_strdup(utf);
	(*env)->ReleaseStringUTFChars(env, text, utf);
	(*env)->DeleteLocalRef(env, text);
	(*env)->DeleteLocalRef(env, r_string);
	return result;
}

char *atl_install_path(const char *rel)
{
	Dl_info info;
	if (g_path_is_absolute(rel) || !dladdr(atl_install_path, &info) || !info.dli_fname)
		return g_strdup(rel);
	char *dir = g_path_get_dirname(info.dli_fname);
	char *path = g_build_filename(dir, rel, NULL);
	g_free(dir);
	return path;
}

/* CSS of one widget. GTK's way, a style provider in the widget's own style context, costs the widget a cascade of
 * styles that listens to the display's one: with thousands of views (those of a list that Java has not freed yet
 * count) letting go of one walked through all of them, a fifth of the work of scrolling a photo grid. Most apps use a
 * few colors and paddings over and over, so what several widgets have in common becomes a class in one stylesheet
 * for all; what one widget goes through alone (the steps of an animation) stays its own. A new class makes GTK look
 * at the style of every widget once, so their number is limited. */
#define MAX_SHARED_CSS      256
#define SHARE_CSS_WITH      3 /* widgets */

struct css_rule {
	const void *last_widget; /* only compared */
	int widgets;
	char *class_name;
};

struct widget_css {
	char *css;
	const char *class_name; /* of the css_rule, which stays */
	GtkCssProvider *provider;
};

static void widget_css_free(gpointer data)
{
	struct widget_css *own = data;
	g_clear_object(&own->provider);
	g_free(own->css);
	g_free(own);
}

static void share_css(struct css_rule *rule, const char *css)
{
	static GtkCssProvider *provider = NULL;
	static GString *stylesheet = NULL;
	static int classes = 0;
	if (classes == MAX_SHARED_CSS)
		return;
	if (!provider) {
		provider = gtk_css_provider_new();
		stylesheet = g_string_new(NULL);
		/* above the other stylesheets of ATL, however specific their selectors are */
		gtk_style_context_add_provider_for_display(gdk_display_get_default(), GTK_STYLE_PROVIDER(provider), GTK_STYLE_PROVIDER_PRIORITY_APPLICATION + 1);
	}
	rule->class_name = g_strdup_printf("atl-css-%d", classes++);
	g_string_append_printf(stylesheet, ".%s { %s }\n", rule->class_name, css);
	gtk_css_provider_load_from_string(provider, stylesheet->str);
}

#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wdeprecated-declarations"
void atl_widget_set_css(GtkWidget *widget, const char *slot, const char *css)
{
	static GHashTable *rules = NULL; /* css -> struct css_rule */
	struct widget_css *own = g_object_get_data(G_OBJECT(widget), slot);
	if (own && css && !strcmp(own->css, css))
		return;
	const char *old_class = own ? own->class_name : NULL;
	if (own && own->provider)
		gtk_style_context_remove_provider(gtk_widget_get_style_context(widget), GTK_STYLE_PROVIDER(own->provider));
	if (!css) {
		if (old_class)
			gtk_widget_remove_css_class(widget, old_class);
		g_object_set_data(G_OBJECT(widget), slot, NULL);
		return;
	}
	if (!rules)
		rules = g_hash_table_new(g_str_hash, g_str_equal);
	struct css_rule *rule = g_hash_table_lookup(rules, css);
	/* the steps of long color animations are not remembered forever */
	if (!rule && g_hash_table_size(rules) < 4096) {
		rule = g_new0(struct css_rule, 1);
		g_hash_table_insert(rules, g_strdup(css), rule);
	}
	if (rule && !rule->class_name && rule->last_widget != widget) {
		rule->last_widget = widget;
		if (++rule->widgets >= SHARE_CSS_WITH)
			share_css(rule, css);
	}

	own = g_new0(struct widget_css, 1);
	own->css = g_strdup(css);
	if (rule && rule->class_name) {
		own->class_name = rule->class_name;
		gtk_widget_add_css_class(widget, own->class_name);
	} else {
		own->provider = gtk_css_provider_new();
		char *all = g_strdup_printf("* { %s }", css);
		gtk_css_provider_load_from_string(own->provider, all);
		g_free(all);
		gtk_style_context_add_provider(gtk_widget_get_style_context(widget), GTK_STYLE_PROVIDER(own->provider), GTK_STYLE_PROVIDER_PRIORITY_APPLICATION + 1);
	}
	if (old_class && old_class != own->class_name)
		gtk_widget_remove_css_class(widget, old_class);
	g_object_set_data_full(G_OBJECT(widget), slot, own, widget_css_free);
}
#pragma GCC diagnostic pop

/* the slow part of _OBJ_FIELD_ID() */
jfieldID atl_find_field(JNIEnv *env, jobject object, const char *field, const char *type, struct atl_field_cache *cache)
{
	static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
	jclass class = (*env)->GetObjectClass(env, object);
	jfieldID id = (*env)->GetFieldID(env, class, field, type);
	if (id && !__atomic_load_n(&cache->id, __ATOMIC_ACQUIRE)) {
		jobject reflected = (*env)->ToReflectedField(env, class, id, JNI_FALSE);
		jclass field_class = (*env)->GetObjectClass(env, reflected);
		jclass declaring_class = (*env)->CallObjectMethod(env, reflected, (*env)->GetMethodID(env, field_class, "getDeclaringClass", "()Ljava/lang/Class;"));
		pthread_mutex_lock(&lock);
		if (!cache->id) {
			cache->declaring_class = (*env)->NewGlobalRef(env, declaring_class);
			__atomic_store_n(&cache->id, id, __ATOMIC_RELEASE);
		}
		pthread_mutex_unlock(&lock);
		(*env)->DeleteLocalRef(env, declaring_class);
		(*env)->DeleteLocalRef(env, field_class);
		(*env)->DeleteLocalRef(env, reflected);
	}
	(*env)->DeleteLocalRef(env, class);
	return id;
}
