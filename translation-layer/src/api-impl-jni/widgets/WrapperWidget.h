#ifndef WRAPPER_WIDGET_H
#define WRAPPER_WIDGET_H

#include <gtk/gtk.h>
#include <jni.h>

G_DECLARE_FINAL_TYPE(WrapperWidget, wrapper_widget, WRAPPER, WIDGET, GtkWidget)

struct _WrapperWidget {
	GtkWidget parent_instance;
	GtkWidget *child;
	GtkWidget *background;
	int text_slack; /* a pixel that the text may stick out on the right, see atl_text_slack() */
	JavaVM *jvm;
	jobject jobj;
	jobject canvas;
	int layout_width;
	int layout_height;
	int real_width;
	int real_height;
	gboolean laid_out; /* real_width/real_height come from View.layout(), 0 included */
	gboolean needs_allocation;
	gboolean intercepting_touch;
	gboolean touch_target; /* the view took the gesture itself, no child of it did */
	gboolean custom_dispatch_touch;
	/* the DecorView, where the Java dispatch of the pointer events starts (like ViewRootImpl's root view) */
	gboolean touch_root;
	gboolean hover_exit_pending;
	gboolean hover_enter_pending;
	gboolean has_focus;
	gboolean focus_after_descendants; /* ViewGroup.FOCUS_AFTER_DESCENDANTS */
	gboolean animating; /* a view animation (android.view.animation) is set on the view */
	guint animation_tick; /* redraws the view in every frame while the animation runs */
	int hover_x;
	int hover_y;
	bool have_custom_draw_method;
	/* a SurfaceView that draws something itself: a new frame of its surface does not draw the view again, see
	 * draw_surface_view() */
	gboolean is_surface_view;
	gboolean view_changed;
	int view_node_width, view_node_height;
	GskRenderNode *view_node;
	bool have_custom_computeScroll;
	bool computing_scroll;
	bool scroll_goes_on; // computeScroll() invalidated the view: it comes again with the next frame
	/* elevation shadow around the view's outline, drawn when shadow_z > 0 */
	graphene_rect_t shadow_rect;
	float shadow_radius;
	GskPath *shadow_path; /* the outline when it is no rounded rectangle, or NULL */
	float shadow_z;
	float shadow_alpha;
	/* the light source (hwui's LightingInfo, from the theme's Lighting attributes) */
	float light_y;
	float light_z;
	float light_radius;
	float ambient_shadow_alpha;
	float spot_shadow_alpha;
	/* clipping like AOSP: clipChildren of the view (as a parent, default on) clips each child to
	 * its bounds; setClipBounds() and setClipToOutline() clip the view itself */
	gboolean clip_children;
	/* clipToPadding (default on): a view group cuts its children off at its padding */
	gboolean clip_to_padding;
	GtkBorder group_padding;
	gboolean fades_edges;
	gboolean passes_pointer; // the running gesture is for the web view below, see pick_web_view_below()
	gboolean has_clip_bounds;
	graphene_rect_t clip_bounds;
	gboolean has_outline_clip;
	GskRoundedRect outline_clip; /* used when outline_clip_path is NULL */
	GskPath *outline_clip_path;
	/* an EdgeEffect stretched this view once: it draws into its own snapshot from then on (see snapshot) */
	gboolean may_stretch;
	/* the view draws render nodes: they are resolved after its draw (GskCanvas.deferred_children) */
	gboolean defers_render_nodes;
	/* View.setRenderEffect(): the standard deviation of a blur and an offset */
	float effect_sigma;
	graphene_point_t effect_offset;
	/* the view's matrix has no inverse (scale 0): laid out without it and not drawn (see native_layout()) */
	gboolean singular_matrix;
	/* the class overrides drawChild(): the children are drawn through it, on a canvas of its own */
	jobject children_canvas;
};

struct _WrapperWidgetClass {
	GtkWidgetClass parent_class;
};

extern GtkWidget *currently_unmapping;
/* the window that currently_unmapping was attached to */
extern GtkRoot *currently_unmapping_root;

GtkWidget *wrapper_widget_new(void);
void wrapper_widget_set_child(WrapperWidget *parent, GtkWidget *child);
/* what the class of a view overrides */
enum view_traits {
	VIEW_DRAWS = 1 << 0,
	VIEW_PERFORMS_CLICK = 1 << 1,
	VIEW_DISPATCHES_TOUCH = 1 << 2,
	VIEW_TAKES_TOUCH = 1 << 3,
	VIEW_COMPUTES_SCROLL = 1 << 4,
	VIEW_TAKES_KEYS = 1 << 5,
	VIEW_TAKES_GENERIC_MOTION = 1 << 6,
	VIEW_TAKES_HOVER = 1 << 7,
	VIEW_DRAWS_CHILDREN = 1 << 8,
};
int view_traits(JNIEnv *env, jobject view);
void wrapper_widget_set_jobject(WrapperWidget *wrapper, JNIEnv *env, jobject jobj);
/* the group whose drawChild() is drawing a child now */
extern GtkWidget *drawing_child_of;
void wrapper_widget_draw_through_java(WrapperWidget *wrapper, JNIEnv *env);
void wrapper_widget_queue_draw(WrapperWidget *wrapper);
void wrapper_widget_set_layout_params(WrapperWidget *wrapper, int width, int height);
void wrapper_widget_add_key_controller(WrapperWidget *wrapper, gboolean focus_only);
/* the Android key code and meta state of a GTK key event */
int atl_android_key_code(GtkEventControllerKey *controller, guint keyval, guint keycode);
int atl_android_meta_state(GdkModifierType state);
int atl_android_unicode_char(guint keyval);
void wrapper_widget_set_background(WrapperWidget *wrapper, GdkPaintable *paintable);
gboolean wrapper_widget_lets_pointer_through(WrapperWidget *wrapper);
void view_watch_web_view_touches(GType web_view_type); // android_view_View.c
void wrapper_widget_set_shadow(WrapperWidget *wrapper, graphene_rect_t *rect, float radius, GskPath *path, float z, float alpha);
void wrapper_widget_set_outline_clip(WrapperWidget *wrapper, gboolean enabled, graphene_rect_t *rect, float radius, GskPath *path);
void wrapper_widget_update_overflow(GtkWidget *wrapper);
void wrapper_widget_snapshot_shadow(GtkWidget *parent, GtkWidget *child, GdkSnapshot *snapshot);
void atl_snapshot_shadow(GdkSnapshot *snapshot, const graphene_rect_t *rect, float radius, GskPath *path, float z, const GdkRGBA *ambient_color,
                         const GdkRGBA *spot_color, float light_x, float light_y, float light_z, float light_radius, gboolean transparent);
GskRenderNode *atl_path_area_node(GskPath *path);
void atl_enter_was_sent(void);
void wrapper_widget_consume_touch_events(WrapperWidget *wrapper);
void wrapper_widget_register_invalidation_listener(WrapperWidget *wrapper);
void wrapper_widget_set_animating(WrapperWidget *wrapper, gboolean animating);
GskRenderNode *atl_stretch_node(GskRenderNode *node, float width, float height, float stretch_x, float stretch_y);

void _setOnTouchListener(JNIEnv *env, jobject this, GtkWidget *widget);

void view_draw_children(WrapperWidget *wrapper, GdkSnapshot *snapshot); /* android_view_View.c */
WrapperWidget *view_drawn_wrapper(jlong widget_ptr); /* android_view_View.c */

#endif
