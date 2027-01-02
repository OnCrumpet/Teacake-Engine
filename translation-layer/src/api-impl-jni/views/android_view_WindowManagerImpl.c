#include <gtk/gtk.h>

#include "../defines.h"
#include "../util.h"
#include "../generated_headers/android_view_WindowManagerImpl.h"
#include "../widgets/android_widget_PopupWindow.h"
#include "../app/android_app_Activity.h"
#include "../widgets/WrapperWidget.h"
#include "AndroidLayout.h"
#include "gdk/gdk.h"
#include "glib-object.h"

#define FIRST_SYSTEM_WINDOW 2000

extern GtkWindow *window;

static jclass window_manager_class;

/* touch-modal windows that are added */
static int touch_modal_windows = 0;

/* GTK closed a touch-modal window (press outside of it, Escape): tell the view, as AOSP would by
 * giving it the press, so that the app removes the window */
static void on_closed(GtkPopover *popover, jobject view)
{
	JNIEnv *env = get_jni_env();
	(*env)->CallStaticVoidMethod(env, window_manager_class, _STATIC_METHOD(window_manager_class, "dispatchOutsideTouch", "(Landroid/view/View;)V"), view);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
}

static void release_view(gpointer view, GClosure *closure)
{
	JNIEnv *env = get_jni_env();
	_UNREF(view);
}

/* A touch-modal window takes the presses outside of it, so the app's window must not see them
 * (on AOSP, tapping another button while a menu is open only closes the menu). The press that made
 * GTK close the popover never reaches the window, and the window drops the rest of it (see
 * atl_window_android_touch_targets()). */
static gboolean on_window_event(GtkEventControllerLegacy *controller, GdkEvent *event, gpointer user_data)
{
	GdkEventType type = gdk_event_get_event_type(event);
	if ((type != GDK_BUTTON_PRESS && type != GDK_TOUCH_BEGIN) || touch_modal_windows == 0 || gdk_event_get_surface(event) != gtk_native_get_surface(GTK_NATIVE(window)))
		return FALSE;
	atl_window_press_taken(GTK_WIDGET(window), event);
	return TRUE;
}

/* watch the presses in a window of the app, in the capture phase, before its views see them */
static void watch_window(GtkWidget *window_widget)
{
	if (g_object_get_data(G_OBJECT(window_widget), "watches-presses"))
		return;
	GtkEventController *controller = GTK_EVENT_CONTROLLER(gtk_event_controller_legacy_new());
	g_signal_connect(controller, "event", G_CALLBACK(on_window_event), NULL);
	gtk_event_controller_set_propagation_phase(controller, GTK_PHASE_CAPTURE);
	gtk_widget_add_controller(window_widget, controller);
	g_object_set_data(G_OBJECT(window_widget), "watches-presses", GINT_TO_POINTER(1));
}

#define KEYCODE_BACK  4
#define ACTION_DOWN   0
#define ACTION_UP     1
#define FLAG_FALLBACK 0x400

/* KEYCODE_BACK with FLAG_FALLBACK to the window's view (its root view, as ViewRootImpl hands it on) */
static gboolean dispatch_back(GtkEventController *controller, int action)
{
	WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_event_controller_get_widget(controller));
	JNIEnv *env = get_jni_env();
	jlong now = g_get_monotonic_time() / 1000;
	jobject event = J_new__KeyEvent(env, now, now, action, KEYCODE_BACK, 0, 0);
	_SET_INT_FIELD(event, "mFlags", FLAG_FALLBACK);
	gboolean ret = J__View__dispatchKeyEvent(env, wrapper->jobj, event);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
		ret = FALSE;
	}
	(*env)->DeleteLocalRef(env, event);
	return ret;
}

/* A window added with WindowManager.addView() gets Escape as KEYCODE_ESCAPE through its views first.
 * Like InputDispatcher with AOSP's Generic.kcm, an Escape that none of them consumed comes again as its
 * fallback key BACK, which Compose's popups close on (PopupLayout.dispatchKeyEvent()). Escape stops
 * here either way, before GtkPopover's key handler, which would pop the window down without the app. */
static gboolean back_down;

static gboolean on_window_key_pressed(GtkEventControllerKey *controller, guint keyval, guint keycode, GdkModifierType state, gpointer user_data)
{
	if (keyval != GDK_KEY_Escape)
		return FALSE;
	if (!(state & (GDK_CONTROL_MASK | GDK_ALT_MASK | GDK_META_MASK | GDK_SUPER_MASK))) {
		dispatch_back(GTK_EVENT_CONTROLLER(controller), ACTION_DOWN);
		back_down = TRUE;
	}
	return TRUE;
}

static void on_window_key_released(GtkEventControllerKey *controller, guint keyval, guint keycode, GdkModifierType state, gpointer user_data)
{
	if (keyval == GDK_KEY_Escape && back_down) {
		back_down = FALSE;
		dispatch_back(GTK_EVENT_CONTROLLER(controller), ACTION_UP);
	}
}

/* the window shows only its view, which draws its own background and shadow (Compose's menus),
 * without the frame and padding of the GTK theme's popover */
static void add_window_style(GtkPopover *popover)
{
	static gboolean provider_added = FALSE;
	if (!provider_added) {
		GtkCssProvider *css_provider = gtk_css_provider_new();
		gtk_css_provider_load_from_string(css_provider, "popover.atl-window > contents { background: none; border: none; box-shadow: none; padding: 0; border-radius: 0; }"
		                                                "popover.atl-window.atl-shadow > contents { box-shadow: 0 4px 8px 8px transparent; }");
		gtk_style_context_add_provider_for_display(gtk_widget_get_display(GTK_WIDGET(popover)), GTK_STYLE_PROVIDER(css_provider), GTK_STYLE_PROVIDER_PRIORITY_APPLICATION);
		g_object_unref(css_provider);
		provider_added = TRUE;
	}
	gtk_widget_add_css_class(GTK_WIDGET(popover), "atl-window");
	/* What a view draws of its shadow lies outside of the window. On Android a window has room around it for that (its
	 * surface insets, by the elevation); here the style's own shadow makes it, which shows nothing itself. Without a
	 * compositor the room would be black. */
G_GNUC_BEGIN_IGNORE_DEPRECATIONS
	if (gdk_display_is_composited(gtk_widget_get_display(GTK_WIDGET(popover)))) {
G_GNUC_END_IGNORE_DEPRECATIONS
		gtk_widget_add_css_class(GTK_WIDGET(popover), "atl-shadow");
		GtkWidget *child = gtk_popover_get_child(popover);
		gtk_widget_set_overflow(gtk_widget_get_parent(child), GTK_OVERFLOW_VISIBLE);
		if (WRAPPER_IS_WIDGET(child))
			wrapper_widget_update_overflow(child);
	}
}

/* the most a WRAP_CONTENT window may take, from WindowManagerImpl's internalSetDefaultMeasureSpec() */
static void set_window_size(JNIEnv *env, GtkWidget *widget)
{
	GtkLayoutManager *layout = gtk_widget_get_layout_manager(widget);
	GtkWidget *wrapper = gtk_widget_get_parent(widget);
	if (!ATL_IS_ANDROID_LAYOUT(layout) || !WRAPPER_IS_WIDGET(wrapper))
		return;
	jobject view = (*env)->NewLocalRef(env, WRAPPER_WIDGET(wrapper)->jobj);
	if (!view)
		return;
	ATL_ANDROID_LAYOUT(layout)->window_width = _GET_INT_FIELD(view, "oldWidthMeasureSpec") & ~MEASURE_SPEC_MASK;
	ATL_ANDROID_LAYOUT(layout)->window_height = _GET_INT_FIELD(view, "oldHeightMeasureSpec") & ~MEASURE_SPEC_MASK;
	(*env)->DeleteLocalRef(env, view);
}

/* FLAG_NOT_TOUCHABLE: the pointer reaches what is below the window. GtkPopover sets its input region with
 * each layout, so this comes after it. */
static void on_surface_layout(GdkSurface *surface, int width, int height, GtkWidget *popover)
{
	if (gtk_widget_get_can_target(popover))
		return;
	cairo_region_t *nothing = cairo_region_create();
	gdk_surface_set_input_region(surface, nothing);
	cairo_region_destroy(nothing);
}

static void on_window_realize(GtkWidget *popover, gpointer user_data)
{
	g_signal_connect_object(gtk_native_get_surface(GTK_NATIVE(popover)), "layout", G_CALLBACK(on_surface_layout), popover, G_CONNECT_AFTER);
}

static gboolean is_layer(GtkWidget *container)
{
	return g_object_get_data(G_OBJECT(container), "atl-layer") != NULL;
}

/* A window that covers the app's and lets every touch through (WindowManagerImpl.isLayer()): in the overlay around the
 * pages, above them. The keys and the focus stay with the page. */
static void add_layer(GtkWidget *widget)
{
	GtkWidget *layer = g_object_ref_sink(gtk_overlay_new());
	gtk_overlay_set_child(GTK_OVERLAY(layer), gtk_widget_get_parent(widget));
	gtk_widget_set_can_focus(layer, FALSE);
	g_object_set_data(G_OBJECT(layer), "atl-layer", GINT_TO_POINTER(1));
	gtk_overlay_add_overlay(GTK_OVERLAY(gtk_widget_get_parent(activity_pages_stack())), layer);
}

/* a window of the app is on the screen, for Toast */
JNIEXPORT jboolean JNICALL Java_android_view_WindowManagerImpl_native_1isAppVisible(JNIEnv *env, jclass clazz)
{
	GtkWidget *pages = activity_pages_stack();
	return window && pages && gtk_widget_get_mapped(pages) && !gtk_window_is_suspended(window);
}

/* the popover or the layer of the added window */
static GtkWidget *container_of(jlong widget_ptr)
{
	GtkWidget *parent = gtk_widget_get_parent(gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr))));
	return is_layer(parent) ? parent : gtk_widget_get_parent(parent);
}

/* An added window is a popover in the widget of the app's window, like the popups of
 * PopupWindow: not in the current activity's page, which removes it while its views are detached
 * from the window (Compose removes its popups then), and with its top left corner at (x, y) as the
 * gravity measures them. A touch-modal window closes on a press outside of it (GTK's autohide),
 * which the view learns as an outside touch. */
JNIEXPORT void JNICALL Java_android_view_WindowManagerImpl_native_1addView(JNIEnv *env, jclass clazz, jlong widget_ptr, jobject view, jint type, jboolean layer, jboolean touch_modal, jint gravity, jint x, jint y, jint width, jint height)
{
	GtkWidget *widget = _PTR(widget_ptr);
	/* a layer alone is nothing to open a window for: a night light app that an alarm starts would cover the screen */
	bool overlay = type >= FIRST_SYSTEM_WINDOW && !layer;
	if (overlay)
		activity_overlay_added();
	if (!window_manager_class)
		window_manager_class = _REF(clazz);
	set_window_size(env, widget);
	if (layer) {
		add_layer(widget);
		return;
	}
	GtkPopover *popover = GTK_POPOVER(g_object_ref(gtk_popover_new()));
	gtk_popover_set_child(popover, gtk_widget_get_parent(widget));
	add_window_style(popover);
	g_signal_connect(popover, "realize", G_CALLBACK(on_window_realize), NULL);
	if (overlay)
		g_object_set_data(G_OBJECT(popover), "overlay", GINT_TO_POINTER(1));
	gtk_popover_set_autohide(popover, touch_modal);
	atl_popover_count_grab(popover);
	if (touch_modal) {
		watch_window(GTK_WIDGET(window));
		touch_modal_windows++;
		g_object_set_data(G_OBJECT(popover), "touch-modal", GINT_TO_POINTER(1));
		g_signal_connect_data(popover, "closed", G_CALLBACK(on_closed), _REF(view), release_view, 0);
	}
	GtkEventController *key_controller = GTK_EVENT_CONTROLLER(gtk_event_controller_key_new());
	g_signal_connect(key_controller, "key-pressed", G_CALLBACK(on_window_key_pressed), NULL);
	g_signal_connect(key_controller, "key-released", G_CALLBACK(on_window_key_released), NULL);
	gtk_widget_add_controller(gtk_widget_get_parent(widget), key_controller);
	gtk_widget_insert_before(GTK_WIDGET(popover), activity_pages_stack(), NULL);
	atl_popover_place_at_location(popover, gravity, x, y);
	gtk_popover_present(popover);
	gtk_popover_popup(popover);
}

JNIEXPORT void JNICALL Java_android_view_WindowManagerImpl_native_1setLook(JNIEnv *env, jclass clazz, jlong widget_ptr, jfloat alpha, jboolean touchable)
{
	GtkWidget *popover = container_of(widget_ptr);
	gtk_widget_set_opacity(popover, alpha);
	if (gtk_widget_get_can_target(popover) != touchable) {
		gtk_widget_set_can_target(popover, touchable);
		gtk_widget_queue_allocate(popover);
	}
}

JNIEXPORT void JNICALL Java_android_view_WindowManagerImpl_native_1updateViewLayout(JNIEnv *env, jclass clazz, jlong widget_ptr, jint gravity, jint x, jint y, jint width, jint height)
{
	GtkWidget *container = container_of(widget_ptr);
	set_window_size(env, _PTR(widget_ptr));
	if (is_layer(container)) {
		gtk_widget_queue_resize(container);
		return;
	}
	GtkPopover *popover = GTK_POPOVER(container);
	atl_popover_place_at_location(popover, gravity, x, y);
	gtk_popover_present(popover);
}

JNIEXPORT void JNICALL Java_android_view_WindowManagerImpl_native_1removeView(JNIEnv *env, jclass clazz, jlong widget_ptr)
{
	GtkWidget *container = container_of(widget_ptr);
	if (is_layer(container)) {
		gtk_overlay_remove_overlay(GTK_OVERLAY(gtk_widget_get_parent(container)), container);
		gtk_overlay_set_child(GTK_OVERLAY(container), NULL);
		if (g_object_get_data(G_OBJECT(container), "overlay"))
			activity_overlay_removed();
		g_object_unref(container);
		return;
	}
	GtkPopover *popover = GTK_POPOVER(container);
	if (g_object_get_data(G_OBJECT(popover), "touch-modal"))
		touch_modal_windows--;
	g_signal_handlers_disconnect_matched(popover, G_SIGNAL_MATCH_FUNC, 0, 0, NULL, on_closed, NULL);
	gtk_popover_popdown(popover);
	gtk_widget_unparent(GTK_WIDGET(popover));
	gtk_popover_set_child(popover, NULL);
	if (g_object_get_data(G_OBJECT(popover), "overlay"))
		activity_overlay_removed();
	g_object_unref(popover);
}
