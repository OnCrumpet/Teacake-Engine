#ifndef _UTILS_H_
#define _UTILS_H_

#include <math.h>
#include <gtk/gtk.h>

#include <jni.h>

#include "defines.h"
#include "upcalls.h"

extern JavaVM *jvm;

JNIEnv *get_jni_env(void);

const char *attribute_set_get_string(JNIEnv *env, jobject attrs, char *attribute, char *schema);
int attribute_set_get_int(JNIEnv *env, jobject attrs, char *attribute, char *schema, int default_value);
void extract_from_apk(const char *path, const char *target);
char *get_app_data_dir();

void prepare_main_looper(JNIEnv *env);

/* we don't (currently?) install the headers for liblog */
typedef enum {
	LOG_ID_MAIN = 0,
	LOG_ID_RADIO = 1,
	LOG_ID_EVENTS = 2,
	LOG_ID_SYSTEM = 3,

	LOG_ID_MAX
} log_id_t;

typedef enum android_LogPriority {
	ANDROID_LOG_UNKNOWN = 0,
	ANDROID_LOG_DEFAULT, /* only for SetMinPriority() */
	ANDROID_LOG_VERBOSE,
	ANDROID_LOG_DEBUG,
	ANDROID_LOG_INFO,
	ANDROID_LOG_WARN,
	ANDROID_LOG_ERROR,
	ANDROID_LOG_FATAL,
	ANDROID_LOG_SILENT, /* only for SetMinPriority(); must be last */
} android_LogPriority;

/* TODO: do we really need the bufID, or can we use our function below which has a stderr fallback */
int __android_log_buf_write(int bufID, int prio, const char *tag, const char *text);

/* defined in util.c */
int android_log_printf(android_LogPriority prio, const char *tag, const char *fmt, ...);
gboolean atl_log_below_info_wanted(void);

void *get_nio_buffer(JNIEnv *env, jobject buffer, jarray *array_ref, jbyte **array);
void release_nio_buffer(JNIEnv *env, jarray array_ref, jbyte *array);
int get_nio_buffer_size(JNIEnv *env, jobject buffer);

void atl_remember_user_locale(void);
void atl_use_user_messages_locale(void);
const char *atl_gtk_text(const char *msgid);
char *atl_framework_string(JNIEnv *env, jobject context, const char *name);

void atl_ensure_widget_snapshotability(GtkWidget *widget);
void atl_safe_gtk_label_set_text(GtkLabel *label, const char *str);
void atl_safe_gtk_widget_set_visible(GtkWidget *widget, gboolean visible);
void atl_safe_gtk_widget_queue_allocate(GtkWidget *widget);
void atl_redraw_allocated(GtkWidget *widget);
void atl_safe_gtk_widget_queue_resize(GtkWidget *widget);
void atl_unref_on_main_thread(gpointer object);
GskPath *atl_path_ref(GskPath *path);
void atl_path_unref(GskPath *path);
void atl_paintable_invalidate(GdkPaintable *paintable, gboolean size);
PangoContext *atl_pango_context(void);
PangoFontDescription *atl_full_font_description(PangoContext *context, const PangoFontDescription *desc);
PangoFont *atl_load_font(PangoContext *context, const PangoFontDescription *desc);
GskTransform *atl_transform_matrix(GskTransform *next, const graphene_matrix_t *matrix, float center_x, float center_y);
/* A view scaled to less is not to be seen. cairo cannot draw a picture in it: its number format overflows, and it stops
 * drawing the whole window. */
#define ATL_MIN_VIEW_SCALE 0.001f
static inline float atl_view_scale(float factor)
{
	return isfinite(factor) && fabsf(factor) >= ATL_MIN_VIEW_SCALE ? factor : 0;
}
gboolean atl_draws_with_cairo(void);
cairo_t *atl_snapshot_append_cairo(GtkSnapshot *snapshot, const graphene_rect_t *bounds);
void atl_snapshot_append_texture(GtkSnapshot *snapshot, GdkTexture *texture, const graphene_rect_t *bounds);
void atl_snapshot_texture_scale(float scale_x, float scale_y);
gboolean atl_snapshot_wants_texture_scale(void);
void atl_snapshot_texture_nearest(void);
GdkTexture *atl_texture_part(GdkTexture *texture, int x, int y, int width, int height);
GdkTexture *atl_texture_for_renderer(GdkTexture *texture);
/* the factor of a scaling: with NaN or infinity cairo stops drawing the whole window */
static inline float atl_scale(float factor)
{
	return isfinite(factor) ? factor : 0;
}

/* What render and worker threads need of GTK's display (doc/threading.md): taken on the main thread once the window
 * exists (atl_display_info_init()), unchanged afterwards, so any thread may read it without a GTK call. */
struct wl_display;
struct wl_compositor;
struct atl_display_info {
	gboolean is_wayland;
	gboolean is_x11;
	struct wl_display *wl_display;
	struct wl_compositor *wl_compositor;
	void *x11_display;
	int scale_factor; /* of the window */
	double pango_resolution; /* of the window's PangoContext, for the PangoContexts of other threads */
	cairo_font_options_t *pango_font_options;
	gboolean pango_round_glyph_positions;
};
extern struct atl_display_info atl_display_info;

/* android_os_MessageQueue.c */
void messages_before_next_input(void);
void atl_display_info_init(GtkWidget *window);
PangoContext *atl_pango_context_hinted(void);
gboolean atl_pango_layout_placeholder(PangoLayout *layout, guint index, float place[4]);
GtkWidget *atl_window_content(GtkWindow *toplevel);
void atl_surface_to_screen(GtkNative *native, double *x, double *y);
gboolean atl_compute_point_in_window(GtkWidget *widget, const graphene_point_t *point_in, graphene_point_t *point_out);
/* the angle in degrees within [0, 360): GSK adds 360 to a negative one, and aborts when a tiny one (-0.000001) becomes
 * 360 by rounding */
static inline float atl_angle(float degrees)
{
	degrees = fmodf(degrees, 360);
	if (degrees < 0)
		degrees += 360;
	return degrees >= 0 && degrees < 360 ? degrees : 0; /* also for NaN */
}

void atl_snapshot_concat_matrix(GtkSnapshot *snapshot, const graphene_matrix_t *matrix);

typedef void (*AtlFadeDone)(GtkWidget *widget);
void atl_fade_widget(GtkWidget *widget, double to, int duration_ms, AtlFadeDone done);
void atl_fade_widget_cancel(GtkWidget *widget);
void atl_window_android_tab_focus(GtkWindow *window);
void atl_window_android_wheel_acceleration(GtkWindow *window);
void atl_window_android_mouse_back(GtkWindow *window, GCallback back, gpointer data);
void atl_window_set_key_window(GtkWindow *window, GtkWindow *key_window);
/* the window gets the moves and the release of a gesture only if it got its press (InputDispatcher touch targets) */
void atl_window_android_touch_targets(GtkWindow *window);
/* another window took the press that this one has seen: the rest of the gesture is not for this window */
void atl_window_press_taken(GtkWidget *widget, GdkEvent *event);

/* a file of ATL's installation, REL relative to the directory of libtranslation_layer_main.so (meson.build makes the
 * relative paths from the install directories), so that an installation moved as a whole finds its files; an absolute
 * REL is returned unchanged. Free with g_free(). */
char *atl_install_path(const char *rel);

#define INTENT_G_VARIANT_TYPE_STRING "(sssa{sv}s)" // (action, className, data, extras, sender_dbus_name)
GVariant *intent_serialize(JNIEnv *env, jobject intent);
jobject intent_deserialize(JNIEnv *env, GVariant *variant);

/* CSS declarations for this widget alone, without a selector; they take the place of those given before with the same
 * slot (a name for g_object_set_data()). NULL for none. */
void atl_widget_set_css(GtkWidget *widget, const char *slot, const char *css);

int atl_text_slack(void); // android_text_Layout.c

void atl_prepare_secret_store(void); // android_accounts_AccountManager.c

#endif
