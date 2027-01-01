/*
 * Pointer capture (AOSP View.requestPointerCapture(), InputManagerService and CursorInputMapper): the pointer of the
 * window is hidden and stays where it is, and the window gets its movements as ACTION_MOVE of SOURCE_MOUSE_RELATIVE.
 * Games turn the view with it.
 * On Wayland the compositor locks the pointer (pointer-constraints) and tells the movements (relative-pointer). X11
 * has no lock: the pointer is moved back to the middle of the window, as SDL and others do (XWayland turns this into
 * a lock).
 */

#include <gtk/gtk.h>
#include <gdk/wayland/gdkwayland.h>
#include <gdk/x11/gdkx.h>
#include <math.h>
#include <stdbool.h>

#include "../defines.h"
#include "../util.h"

#include "../generated_headers/android_view_Window.h"
#include "pointer-constraints-unstable-v1-client-protocol.h"
#include "relative-pointer-unstable-v1-client-protocol.h"

/* android/input.h */
enum {
	ACTION_DOWN = 0,
	ACTION_UP = 1,
	ACTION_MOVE = 2,
	ACTION_SCROLL = 8,
	ACTION_BUTTON_PRESS = 11,
	ACTION_BUTTON_RELEASE = 12,
};

/* android_view_View.c */
int32_t mouse_button(guint button);

static struct {
	jobject window; /* android.view.Window, global reference; NULL: nothing is captured */
	GtkWidget *toplevel;
	GtkEventController *controller;
	int32_t buttons;
	/* X11 */
	double last_x, last_y;
	/* Wayland */
	struct zwp_locked_pointer_v1 *locked_pointer;
	struct zwp_relative_pointer_v1 *relative_pointer;
} capture;

static struct zwp_pointer_constraints_v1 *pointer_constraints;
static struct zwp_relative_pointer_manager_v1 *relative_pointer_manager;

static void send_event(int action, int action_button, guint32 time, double x, double y, double scroll_x, double scroll_y)
{
	JNIEnv *env = get_jni_env();
	jobject window = (*env)->NewLocalRef(env, capture.window); // the app may give up the capture meanwhile
	J__Window__dispatchCapturedPointer(env, window, action, time, x, y, scroll_x, scroll_y, capture.buttons, action_button);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	(*env)->DeleteLocalRef(env, window);
}

/* CursorInputMapper::sync(): ACTION_DOWN with the first button, ACTION_UP with the last one, and around them
 * ACTION_BUTTON_PRESS and ACTION_BUTTON_RELEASE for each */
static void button_event(GdkEvent *event, bool pressed)
{
	int32_t button = mouse_button(gdk_button_event_get_button(event));
	if (!button)
		return;
	guint32 time = gdk_event_get_time(event);
	int32_t before = capture.buttons;
	if (pressed) {
		capture.buttons |= button;
		send_event(before ? ACTION_MOVE : ACTION_DOWN, 0, time, 0, 0, 0, 0);
		if (capture.window)
			send_event(ACTION_BUTTON_PRESS, button, time, 0, 0, 0, 0);
	} else {
		capture.buttons &= ~button;
		send_event(ACTION_BUTTON_RELEASE, button, time, 0, 0, 0, 0);
		if (capture.window)
			send_event(capture.buttons ? ACTION_MOVE : ACTION_UP, 0, time, 0, 0, 0, 0);
	}
}

G_GNUC_BEGIN_IGNORE_DEPRECATIONS

/* the middle of the window in whole device pixels, where XWarpPointer() can put the pointer */
static void window_middle(GdkSurface *surface, int *x, int *y)
{
	int scale = gdk_surface_get_scale_factor(surface);
	*x = gdk_surface_get_width(surface) * scale / 2;
	*y = gdk_surface_get_height(surface) * scale / 2;
}

static void x11_motion(GdkSurface *surface, double x, double y, guint32 time)
{
	int middle_x, middle_y;
	int scale = gdk_surface_get_scale_factor(surface);
	window_middle(surface, &middle_x, &middle_y);
	double dx = x - capture.last_x, dy = y - capture.last_y;
	capture.last_x = x;
	capture.last_y = y;
	if (x * scale == middle_x && y * scale == middle_y) // the pointer was put here
		return;
	/* only when it is far from the middle: each time would cost a request per event */
	if (fabs(x * scale - middle_x) > middle_x / 2.0 || fabs(y * scale - middle_y) > middle_y / 2.0) {
		Display *display = gdk_x11_display_get_xdisplay(gdk_surface_get_display(surface));
		XWarpPointer(display, None, gdk_x11_surface_get_xid(surface), 0, 0, 0, 0, middle_x, middle_y);
		XFlush(display);
	}
	if (dx || dy)
		send_event(ACTION_MOVE, 0, time, dx * scale, dy * scale, 0, 0);
}

static gboolean on_event(GtkEventControllerLegacy *controller, GdkEvent *event, gpointer user_data)
{
	double x, y;
	if (!capture.window)
		return FALSE;
	switch (gdk_event_get_event_type(event)) {
		case GDK_MOTION_NOTIFY:
			if (GDK_IS_X11_DISPLAY(gdk_event_get_display(event)) && gdk_event_get_time(event) != GDK_CURRENT_TIME && gdk_event_get_position(event, &x, &y))
				x11_motion(gdk_event_get_surface(event), x, y, gdk_event_get_time(event));
			return TRUE;
		case GDK_BUTTON_PRESS:
			button_event(event, true);
			return TRUE;
		case GDK_BUTTON_RELEASE:
			button_event(event, false);
			return TRUE;
		case GDK_SCROLL:
			if (gdk_scroll_event_get_direction(event) == GDK_SCROLL_SMOOTH) {
				gdk_scroll_event_get_deltas(event, &x, &y);
			} else {
				GdkScrollDirection direction = gdk_scroll_event_get_direction(event);
				x = direction == GDK_SCROLL_RIGHT ? 1 : direction == GDK_SCROLL_LEFT ? -1 : 0;
				y = direction == GDK_SCROLL_DOWN ? 1 : direction == GDK_SCROLL_UP ? -1 : 0;
			}
			if (x || y)
				send_event(ACTION_SCROLL, 0, gdk_event_get_time(event), 0, 0, x, -y);
			return TRUE;
		default:
			return FALSE;
	}
}

static void on_relative_motion(void *data, struct zwp_relative_pointer_v1 *relative_pointer, uint32_t utime_hi, uint32_t utime_lo,
                               wl_fixed_t dx, wl_fixed_t dy, wl_fixed_t dx_unaccel, wl_fixed_t dy_unaccel)
{
	/* a captured pointer has no acceleration on Android (CursorInputMapper::configureOnChangePointerSpeed()) */
	if (capture.window && capture.locked_pointer)
		send_event(ACTION_MOVE, 0, (((uint64_t)utime_hi << 32) | utime_lo) / 1000, wl_fixed_to_double(dx_unaccel), wl_fixed_to_double(dy_unaccel), 0, 0);
}

static const struct zwp_relative_pointer_v1_listener relative_pointer_listener = {
	.relative_motion = on_relative_motion,
};

static void on_locked(void *data, struct zwp_locked_pointer_v1 *locked_pointer) {}

static const struct zwp_locked_pointer_v1_listener locked_pointer_listener = {
	.locked = on_locked,
	.unlocked = on_locked, // persistent: the compositor locks it again with the focus
};

static void on_global(void *data, struct wl_registry *registry, uint32_t name, const char *interface, uint32_t version)
{
	if (!strcmp(interface, zwp_pointer_constraints_v1_interface.name))
		pointer_constraints = wl_registry_bind(registry, name, &zwp_pointer_constraints_v1_interface, 1);
	else if (!strcmp(interface, zwp_relative_pointer_manager_v1_interface.name))
		relative_pointer_manager = wl_registry_bind(registry, name, &zwp_relative_pointer_manager_v1_interface, 1);
}

static void on_global_remove(void *data, struct wl_registry *registry, uint32_t name) {}

static const struct wl_registry_listener registry_listener = {
	.global = on_global,
	.global_remove = on_global_remove,
};

/* the globals are asked for on a queue of their own, so that no event of GTK is handled here */
static bool have_wayland_protocols(struct wl_display *display)
{
	static bool asked;
	if (!asked) {
		asked = true;
		struct wl_event_queue *queue = wl_display_create_queue(display);
		struct wl_display *wrapper = wl_proxy_create_wrapper(display);
		wl_proxy_set_queue((struct wl_proxy *)wrapper, queue);
		struct wl_registry *registry = wl_display_get_registry(wrapper);
		wl_proxy_wrapper_destroy(wrapper);
		wl_registry_add_listener(registry, &registry_listener, NULL);
		wl_display_roundtrip_queue(display, queue);
		if (pointer_constraints)
			wl_proxy_set_queue((struct wl_proxy *)pointer_constraints, NULL);
		if (relative_pointer_manager)
			wl_proxy_set_queue((struct wl_proxy *)relative_pointer_manager, NULL);
		wl_registry_destroy(registry);
		wl_event_queue_destroy(queue);
	}
	return pointer_constraints && relative_pointer_manager;
}

static void set_cursor(GtkWidget *toplevel, GdkCursor *cursor)
{
	GdkSurface *surface = gtk_native_get_surface(GTK_NATIVE(toplevel));
	GdkDevice *pointer = gdk_seat_get_pointer(gdk_display_get_default_seat(gtk_widget_get_display(toplevel)));
	gtk_widget_set_cursor(toplevel, cursor);
	if (surface && pointer)
		gdk_surface_set_device_cursor(surface, pointer, cursor);
}

static void on_toplevel_unrealize(GtkWidget *toplevel, gpointer user_data)
{
	JNIEnv *env = get_jni_env();
	Java_android_view_Window_native_1release_1pointer(env, NULL);
}

JNIEXPORT jboolean JNICALL Java_android_view_Window_native_1capture_1pointer(JNIEnv *env, jobject this, jlong decor_widget)
{
	GtkRoot *root = gtk_widget_get_root(GTK_WIDGET(_PTR(decor_widget)));
	GdkSurface *surface = root ? gtk_native_get_surface(GTK_NATIVE(root)) : NULL;
	GdkSeat *seat = root ? gdk_display_get_default_seat(gtk_root_get_display(root)) : NULL;
	GdkDevice *pointer = seat ? gdk_seat_get_pointer(seat) : NULL;
	if (!surface || !pointer)
		return JNI_FALSE;
	if (capture.window)
		Java_android_view_Window_native_1release_1pointer(env, NULL);

	if (GDK_IS_WAYLAND_DISPLAY(gtk_root_get_display(root))) {
		struct wl_pointer *wl_pointer = gdk_wayland_device_get_wl_pointer(pointer);
		if (!wl_pointer || !have_wayland_protocols(gdk_wayland_display_get_wl_display(gtk_root_get_display(root))))
			return JNI_FALSE;
		capture.locked_pointer = zwp_pointer_constraints_v1_lock_pointer(pointer_constraints, gdk_wayland_surface_get_wl_surface(surface),
		                                                                 wl_pointer, NULL, ZWP_POINTER_CONSTRAINTS_V1_LIFETIME_PERSISTENT);
		zwp_locked_pointer_v1_add_listener(capture.locked_pointer, &locked_pointer_listener, NULL);
		capture.relative_pointer = zwp_relative_pointer_manager_v1_get_relative_pointer(relative_pointer_manager, wl_pointer);
		zwp_relative_pointer_v1_add_listener(capture.relative_pointer, &relative_pointer_listener, NULL);
	} else if (GDK_IS_X11_DISPLAY(gtk_root_get_display(root))) {
		int x, y;
		int scale = gdk_surface_get_scale_factor(surface);
		Display *display = gdk_x11_display_get_xdisplay(gtk_root_get_display(root));
		window_middle(surface, &x, &y);
		XWarpPointer(display, None, gdk_x11_surface_get_xid(surface), 0, 0, 0, 0, x, y);
		XFlush(display);
		capture.last_x = (double)x / scale;
		capture.last_y = (double)y / scale;
	} else {
		return JNI_FALSE;
	}

	capture.window = _REF(this);
	capture.toplevel = GTK_WIDGET(root);
	capture.buttons = 0;
	capture.controller = gtk_event_controller_legacy_new();
	gtk_event_controller_set_propagation_phase(capture.controller, GTK_PHASE_CAPTURE);
	g_signal_connect(capture.controller, "event", G_CALLBACK(on_event), NULL);
	gtk_widget_add_controller(capture.toplevel, capture.controller);
	g_signal_connect(capture.toplevel, "unrealize", G_CALLBACK(on_toplevel_unrealize), NULL);
	GdkCursor *none = gdk_cursor_new_from_name("none", NULL);
	set_cursor(capture.toplevel, none);
	g_object_unref(none);
	return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_android_view_Window_native_1release_1pointer(JNIEnv *env, jclass class)
{
	if (!capture.window)
		return;
	g_clear_pointer(&capture.relative_pointer, zwp_relative_pointer_v1_destroy);
	g_clear_pointer(&capture.locked_pointer, zwp_locked_pointer_v1_destroy);
	g_signal_handlers_disconnect_by_func(capture.toplevel, on_toplevel_unrealize, NULL);
	set_cursor(capture.toplevel, NULL);
	gtk_widget_remove_controller(capture.toplevel, capture.controller);
	capture.controller = NULL;
	capture.toplevel = NULL;
	_UNREF(capture.window);
	capture.window = NULL;
}

G_GNUC_END_IGNORE_DEPRECATIONS
