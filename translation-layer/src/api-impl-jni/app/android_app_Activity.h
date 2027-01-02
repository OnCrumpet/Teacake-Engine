#include <gtk/gtk.h>
#include <jni.h>

/* the application ID of the app's windows on Wayland, and main.c's setting of one that GApplication does not have */
const char *atl_window_app_id(void);
void atl_set_window_app_id(const char *app_id);
/* on the main thread, around a question of the desktop's portals (camera, location): FALSE while no window is focused */
gboolean atl_take_portal_identity(void);
void atl_drop_portal_identity(void);
/* the menu entry of the app is new */
void atl_new_menu_entry(void);
void activity_start(JNIEnv *env, jobject activity_object);
void activity_window_ready(void);
void activity_close_all(void);
/* the window's close request: TRUE if the app keeps running without its window (a foreground service runs) */
gboolean activity_window_close_request(void);
/* shows the app's window again (also after it was closed while a foreground service kept the app running) */
void activity_window_present(void);
void activity_overlay_added(void);
void activity_overlay_removed(void);
/* ends the app, even while a foreground service runs */
void activity_app_quit(void);
void activity_window_start_closed(void);
void activity_partner_start(void);
gboolean activity_is_partner(void);
/* the window's child: the pages of the activities and the layers for their window animations */
GtkWidget *activity_pages_new(void);
/* AtlPages, the activities' windows (see doc/activity-windows.md), and its visible page on top (input and focus) */
GtkWidget *activity_pages_stack(void);
GtkWidget *activity_pages_top(void);
gboolean activity_pages_set_layout(JNIEnv *env, jobject window_jobj);
/* the window of a dialog of the activity: a page of AtlPages above the activity's (Dialog.show(), dismiss()) */
void activity_pages_add_dialog(JNIEnv *env, jobject activity, GtkWidget *page, jobject window_jobj);
void activity_pages_remove_dialog(JNIEnv *env, GtkWidget *page);
gboolean activity_pages_has(GtkWidget *page);
gboolean activity_pages_focus_later(GtkWidget *widget);
void current_activity_back_pressed(void);
/* the keys that reach the app's window go to the shown activity (Window.dispatchKeyEventFromNative()) */
void activity_window_add_key_controller(GtkWindow *window);
/* keys and joystick motion of the input devices ATL reads itself, to the focused window: 1 handled, 0 not,
 * -1 no window of the app has the focus */
int activity_dispatch_device_key(JNIEnv *env, jobject event);
int activity_dispatch_device_motion(JNIEnv *env, jobject event);
/* KEYCODE_HOME of those devices: the system's home action instead of a key for the app */
void activity_go_home(JNIEnv *env);
/* the Java Dialog of a dialog's GtkWindow (a local reference), NULL if it is none */
jobject dialog_get_jobj(GtkWindow *dialog);
/* for the navigation bar: the activities from the shown one (index 0) down to the first one */
int activity_count(void);
char *activity_title(int index);
char *activity_class_name(int index);
gboolean activity_same(int index, int other);
void activity_bring_to_front(int index);
/* Home inside the app: the task back to its root (Activity.navigateToStart()) */
void activity_go_to_start(void);
/* the global configuration changed: the shown activity is relaunched or told (see Activity.ensureActivityConfiguration()) */
void activity_ensure_configuration(void);
