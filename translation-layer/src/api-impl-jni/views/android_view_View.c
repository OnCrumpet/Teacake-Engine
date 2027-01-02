#include <assert.h>
#include <stdio.h>

#include <gtk/gtk.h>

#include "../defines.h"
#include "../util.h"

#include "../../libandroid/choreographer.h"
#include "../app/android_app_Activity.h"
#include "../views/AndroidLayout.h"
#include "../views/android_view_Display.h"
#include "../widgets/AtlEdit.h"
#include "../widgets/WrapperWidget.h"

#include "../generated_headers/android_view_MotionEvent.h"
#include "../generated_headers/android_view_View.h"

#define JAVA_ENUM_CLASS android_view_MotionEvent
enum {
	JAVA_ENUM(ACTION_DOWN),
	JAVA_ENUM(ACTION_UP),
	JAVA_ENUM(ACTION_MOVE),
	JAVA_ENUM(ACTION_CANCEL),

	JAVA_ENUM(ACTION_POINTER_DOWN),
	JAVA_ENUM(ACTION_POINTER_UP),

	JAVA_ENUM(ACTION_HOVER_MOVE),
	JAVA_ENUM(ACTION_SCROLL),
	JAVA_ENUM(ACTION_HOVER_ENTER),
	JAVA_ENUM(ACTION_HOVER_EXIT),
	JAVA_ENUM(ACTION_BUTTON_PRESS),
	JAVA_ENUM(ACTION_BUTTON_RELEASE),

	JAVA_ENUM(BUTTON_PRIMARY),
	JAVA_ENUM(BUTTON_SECONDARY),
	JAVA_ENUM(BUTTON_TERTIARY),
};
#undef JAVA_ENUM_CLASS

#define SOURCE_TOUCHSCREEN   0x1002
#define SOURCE_CLASS_POINTER 0x2
#define SOURCE_MOUSE         0x2002

#define MAX_POINTERS         50

struct pointer {
	int id; /* 0: free; else Android's pointer id + 1 */
	GdkEventSequence *sequence; /* the finger, NULL for the mouse */
	int index;
	float coord_x;
	float coord_y;
	float raw_x;
	float raw_y;
};

GPtrArray *pointer_indices = NULL;

gpointer canceled_event = NULL;
WrapperWidget *cancel_triggerer = NULL;
int canceled_action = 0;

static struct pointer pointers[MAX_POINTERS] = {};

static GdkEvent *synthetic_propagation_failed = NULL;
/* the widget of the view whose Java dispatch handed the event over to GTK (native_gtkEventPropagation());
 * the views below it have not seen the event in Java yet. Only compared, never dereferenced. */
static GtkWidget *propagation_handed_over = NULL;
/* the GDK event whose Java dispatch by a root view is running (NULL for a synthetic one) */
static GdkEvent *java_dispatch_event = NULL;

/** JavaWidget:
 * Minimal gtk widget class which does nothing.
 * Drawing will be overwritten by WrapperWidget.
 * If it holds children, they will be laid out by AndroidLayout
 */
struct _JavaWidget {
	GtkWidget parent_instance;
};
G_DECLARE_FINAL_TYPE(JavaWidget, java_widget, JAVA, WIDGET, GtkWidget)
G_DEFINE_TYPE(JavaWidget, java_widget, GTK_TYPE_WIDGET)
static void java_widget_dispose(GObject *java_widget)
{
	GtkWidget *widget = GTK_WIDGET(java_widget);
	GtkWidget *child = gtk_widget_get_first_child(widget);
	while (child) {
		GtkWidget *_child = gtk_widget_get_next_sibling(child);
		gtk_widget_unparent(child);
		child = _child;
	}
	/* GtkWidget's dispose releases the layout manager (with the view's weak reference) and the controllers */
	G_OBJECT_CLASS(java_widget_parent_class)->dispose(java_widget);
}
GtkWidget *drawing_child_of = NULL;

static void print_exception(JNIEnv *env)
{
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
}

/* AOSP ViewGroup.dispatchDraw(): each child is drawn by drawChild(), which layouts override to draw something below or
 * above a child: the shade beside an open drawer, the color of a collapsed toolbar. The snapshot is that of the canvas */
static void draw_children_in_java(GtkWidget *widget, WrapperWidget *wrapper, GdkSnapshot *snapshot, jobject canvas)
{
	JNIEnv *env = get_jni_env();
	GtkWidget *outer = drawing_child_of;
	jlong time = g_get_monotonic_time() / 1000;
	drawing_child_of = widget;
	gboolean drawn = J__ViewGroup__drawChildrenInOrder(env, wrapper->jobj, canvas, time);
	print_exception(env);
	for (GtkWidget *child = drawn ? NULL : gtk_widget_get_first_child(widget); child; child = gtk_widget_get_next_sibling(child)) {
		if (!gtk_widget_get_mapped(child))
			continue;
		jobject view = WRAPPER_IS_WIDGET(child) && WRAPPER_WIDGET(child)->jobj ? (*env)->NewLocalRef(env, WRAPPER_WIDGET(child)->jobj) : NULL;
		if (!view) {
			gtk_widget_snapshot_child(widget, child, snapshot);
			continue;
		}
		drawing_child_of = widget;
		J__ViewGroup__drawChild(env, wrapper->jobj, canvas, view, time);
		print_exception(env);
		(*env)->DeleteLocalRef(env, view);
	}
	drawing_child_of = outer;
}

/* the group whose widget draws nothing now, as view_draw_children() draws its children */
static GtkWidget *drawn_directly;

/* like GtkWidget's default, with the elevation shadow of each child below it */
static void snapshot_children(GtkWidget *widget, GdkSnapshot *snapshot, jobject canvas)
{
	/* AOSP ViewGroup.dispatchDraw(): the children end at the group's padding if clipToPadding is on */
	GtkWidget *parent = gtk_widget_get_parent(widget);
	WrapperWidget *wrapper = WRAPPER_IS_WIDGET(parent) ? WRAPPER_WIDGET(parent) : NULL;
	const GtkBorder *padding = wrapper ? &wrapper->group_padding : NULL;
	graphene_point_t origin;
	gboolean clip = wrapper && wrapper->clip_to_padding && (padding->left || padding->top || padding->right || padding->bottom) &&
	                gtk_widget_get_first_child(widget) && gtk_widget_compute_point(parent, widget, &GRAPHENE_POINT_INIT(padding->left, padding->top), &origin);
	if (clip)
		/* the root view of a window is laid out by GTK, not by View.layout(): it has the size of its widget */
		gtk_snapshot_push_clip(snapshot, &GRAPHENE_RECT_INIT(origin.x, origin.y,
		                                                    MAX((wrapper->laid_out ? wrapper->real_width : gtk_widget_get_width(parent)) - padding->left - padding->right, 0),
		                                                    MAX((wrapper->laid_out ? wrapper->real_height : gtk_widget_get_height(parent)) - padding->top - padding->bottom, 0)));
	if (wrapper && wrapper->children_canvas && wrapper->jobj) {
		JNIEnv *env = get_jni_env();
		if (canvas) {
			draw_children_in_java(widget, wrapper, snapshot, canvas);
		} else {
			canvas = wrapper->children_canvas;
			_SET_LONG_FIELD(canvas, "snapshot", _INTPTR(snapshot));
			_SET_INT_FIELD(canvas, "width", wrapper->real_width);
			_SET_INT_FIELD(canvas, "height", wrapper->real_height);
			draw_children_in_java(widget, wrapper, snapshot, canvas);
			J__GskCanvas__finishRecording(env, canvas, wrapper->jobj);
			print_exception(env);
			_SET_LONG_FIELD(canvas, "snapshot", 0);
		}
	} else {
		for (GtkWidget *child = gtk_widget_get_first_child(widget); child; child = gtk_widget_get_next_sibling(child)) {
			wrapper_widget_snapshot_shadow(widget, child, snapshot);
			gtk_widget_snapshot_child(widget, child, snapshot);
		}
	}
	if (clip)
		gtk_snapshot_pop(snapshot);
}
static void java_widget_snapshot(GtkWidget *widget, GdkSnapshot *snapshot)
{
	if (widget != drawn_directly)
		snapshot_children(widget, snapshot, NULL);
}

/* View.dispatchDraw() of a group with a drawChild() of its own. As on AOSP drawChild() gets the canvas that the group
 * draws into, which it may use until dispatchDraw() is over: React Native's page stack only notes its children there
 * and draws them afterwards (Breathly, ArrowLoop) */
void view_draw_children(WrapperWidget *wrapper, GdkSnapshot *snapshot)
{
	JNIEnv *env = get_jni_env();
	GtkWidget *parent = &wrapper->parent_instance;
	GtkWidget *widget = wrapper->child;
	if (!wrapper->children_canvas || !wrapper->jobj || !JAVA_IS_WIDGET(widget)) {
		gtk_widget_snapshot_child(parent, widget, snapshot);
		return;
	}
	if (!gtk_widget_get_mapped(widget))
		return;
	/* GTK has to know that the widget was drawn, or else it passes on no wish of a child to be drawn again */
	GtkWidget *outer = drawn_directly;
	drawn_directly = widget;
	gtk_widget_snapshot_child(parent, widget, snapshot);
	drawn_directly = outer;

	graphene_point_t offset;
	gboolean moved = gtk_widget_compute_point(widget, parent, &GRAPHENE_POINT_INIT(0, 0), &offset) && (offset.x != 0 || offset.y != 0);
	if (moved) {
		gtk_snapshot_save(snapshot);
		gtk_snapshot_translate(snapshot, &offset);
	}
	gboolean own = wrapper->canvas && _GET_LONG_FIELD(wrapper->canvas, "snapshot") == _INTPTR(snapshot);
	snapshot_children(widget, snapshot, own ? wrapper->canvas : NULL);
	if (moved)
		gtk_snapshot_restore(snapshot);
}
/* the widget that draws the view is no target either when the view lets the pointer through (wrapper_widget_contains()) */
static gboolean java_widget_contains(GtkWidget *widget, double x, double y)
{
	GtkWidget *wrapper = gtk_widget_get_parent(widget);
	return !(WRAPPER_IS_WIDGET(wrapper) && wrapper_widget_lets_pointer_through(WRAPPER_WIDGET(wrapper))) &&
	       GTK_WIDGET_CLASS(java_widget_parent_class)->contains(widget, x, y);
}
static void java_widget_init(JavaWidget *java_widget) {}
static void java_widget_class_init(JavaWidgetClass *class)
{
	G_OBJECT_CLASS(class)->dispose = java_widget_dispose;
	GTK_WIDGET_CLASS(class)->snapshot = java_widget_snapshot;
	GTK_WIDGET_CLASS(class)->contains = java_widget_contains;
}

JNIEXPORT void JNICALL Java_android_view_View_native_1drawThroughJava(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *wrapper = gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr)));
	if (WRAPPER_IS_WIDGET(wrapper))
		wrapper_widget_draw_through_java(WRAPPER_WIDGET(wrapper), env);
}

/* whether GTK lays the widget out through layoutInternal() (a JavaWidget), or by itself (a native widget) */
JNIEXPORT jboolean JNICALL Java_android_view_View_native_1hasAndroidLayout(JNIEnv *env, jclass class, jlong widget_ptr)
{
	return ATL_IS_ANDROID_LAYOUT(gtk_widget_get_layout_manager(GTK_WIDGET(_PTR(widget_ptr))));
}

bool view_dispatch_motionevent(JNIEnv *env, WrapperWidget *wrapper, GtkPropagationPhase phase, jobject motion_event, gpointer event, int action)
{
	int ret;

	jobject this = wrapper->jobj;
	bool is_synthetic = event == motion_event;

	if (cancel_triggerer == wrapper) { // cancel done
		canceled_event = NULL;
		cancel_triggerer = NULL;
		if (is_synthetic)
			_SET_INT_FIELD(motion_event, "action", canceled_action);
	}

	if (action == ACTION_DOWN)
		messages_before_next_input();

	if (wrapper->custom_dispatch_touch) {
		/* a new event, or one the Java dispatch of an ancestor handed over to GTK above this view: like
		 * AOSP's ViewGroup dispatch would, let the view handle it */
		if (synthetic_propagation_failed != event || (propagation_handed_over && gtk_widget_is_ancestor(GTK_WIDGET(wrapper), propagation_handed_over))) {
			synthetic_propagation_failed = NULL;
			GdkEvent *outer_event = java_dispatch_event;
			java_dispatch_event = is_synthetic ? NULL : event;
			ret = J__View__dispatchTouchEvent(env, this, motion_event);
			java_dispatch_event = outer_event;
			if ((*env)->ExceptionCheck(env)) {
				(*env)->ExceptionDescribe(env);
				(*env)->ExceptionClear(env);
			}
		}
		if (synthetic_propagation_failed) {
			// The app tried to synthetically propagate the event to a GTK widget, but that is not possible in GTK4,
			// so just treat it as unhandled and let GTK propagate it the normal way.
			synthetic_propagation_failed = event;
			ret = false;
		}
	} else if (phase == GTK_PHASE_CAPTURE && _GET_BOOL_FIELD(this, "disallowIntercept")) {
		if (action == ACTION_UP || action == ACTION_CANCEL)
			_SET_BOOL_FIELD(this, "disallowIntercept", false);
		ret = false;
	} else if (phase == GTK_PHASE_CAPTURE && wrapper->touch_target && action != ACTION_DOWN) {
		/* AOSP ViewGroup.dispatchTouchEvent(): without a child as touch target there is nothing to intercept;
		 * onTouchEvent() alone gets the rest of the gesture */
		ret = false;
	} else if (phase == GTK_PHASE_CAPTURE && !wrapper->intercepting_touch) {
		GdkEvent *outer = synthetic_propagation_failed;
		synthetic_propagation_failed = NULL;
		wrapper->intercepting_touch = J__View__onInterceptTouchEvent(env, this, motion_event) && !synthetic_propagation_failed;
		synthetic_propagation_failed = outer;
		if (wrapper->intercepting_touch) {
			// store the event that was canceled and let it propagate to the child widgets
			canceled_event = event;
			cancel_triggerer = wrapper;
			if (is_synthetic) {
				canceled_action = _GET_INT_FIELD(motion_event, "action");
				_SET_INT_FIELD(motion_event, "action", ACTION_CANCEL);
			}
		}
		ret = false;
	} else {
		/* a native GTK widget (ScrollView, Button, ...) answers native_gtkEventPropagation(): on this GTK
		 * path that means it doesn't handle the event, GTK propagates it on */
		GdkEvent *outer = synthetic_propagation_failed;
		synthetic_propagation_failed = NULL;
		ret = J__View__onTouchEventInternal(env, this, motion_event, (jboolean)is_synthetic) && !synthetic_propagation_failed;
		if (action == ACTION_DOWN)
			wrapper->touch_target = ret;
		synthetic_propagation_failed = outer;
	}

	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}

	if (action == ACTION_UP || action == ACTION_CANCEL)
		wrapper->intercepting_touch = false;
	if (action == ACTION_DOWN && phase == GTK_PHASE_CAPTURE)
		wrapper->touch_target = false;

	if (action == ACTION_CANCEL)
		ret = false;

	return ret;
}

/* the modifier keys of a GDK event as MotionEvent.getMetaState() (KeyEvent.META_*_ON; GDK does not tell left from right) */
static int32_t meta_state(GdkEvent *event)
{
	GdkModifierType state = gdk_event_get_modifier_state(event);
	return (state & GDK_SHIFT_MASK ? 0x1 /* META_SHIFT_ON */ : 0) | (state & GDK_ALT_MASK ? 0x2 /* META_ALT_ON */ : 0) | (state & GDK_CONTROL_MASK ? 0x1000 /* META_CTRL_ON */ : 0) | (state & GDK_SUPER_MASK ? 0x10000 /* META_META_ON */ : 0) | (state & GDK_LOCK_MASK ? 0x100000 /* META_CAPS_LOCK_ON */ : 0);
}

/* ATL_MOUSE_AS_TOUCH (APK Starter: «Mouse as touch», per app): the primary mouse button is a finger on a
 * touchscreen (SOURCE_TOUCHSCREEN, TOOL_TYPE_FINGER, pointer id 0, no button state), for apps that only take
 * touches: Unity games ignore drags of SOURCE_MOUSE on Android 16 too (Waydroid: persist.waydroid.fake_touch).
 * A finger that does not touch is no pointer on Android (TouchInputMapper, TouchButtonAccumulator::isHovering()
 * is for tools with BTN_TOUCH), so there are no ACTION_HOVER_* events either. The other buttons and the wheel
 * stay those of the mouse. */
static bool mouse_as_touch(void)
{
	static int on = -1;
	if (on < 0)
		on = getenv("ATL_MOUSE_AS_TOUCH") != NULL;
	return on;
}

/* GDK hands out one motion event per frame, with the mouse's positions since the last one as its history. Drawing
 * apps connect these too, or quick curves get corners. */
static void set_history(JNIEnv *env, jobject motion_event, GdkEvent *event)
{
	guint count = 0;
	double x, y;
	if (!event || gdk_event_get_event_type(event) != GDK_MOTION_NOTIFY || !gdk_event_get_position(event, &x, &y))
		return;
	GdkTimeCoord *history = gdk_event_get_history(event, &count);
	if (count) {
		jintArray times = (*env)->NewIntArray(env, count);
		jfloatArray ways = (*env)->NewFloatArray(env, 2 * count);
		for (guint i = 0; i < count; i++) {
			jfloat way[2] = {history[i].axes[GDK_AXIS_X] - x, history[i].axes[GDK_AXIS_Y] - y};
			(*env)->SetIntArrayRegion(env, times, i, 1, (jint *)&history[i].time);
			(*env)->SetFloatArrayRegion(env, ways, 2 * i, 2, way);
		}
		J__MotionEvent__setHistory(env, motion_event, times, ways);
		(*env)->DeleteLocalRef(env, times);
		(*env)->DeleteLocalRef(env, ways);
	}
	g_free(history);
}

static bool call_ontouch_callback(WrapperWidget *wrapper, int action, struct pointer pointers[MAX_POINTERS], GPtrArray *pointer_indices, GtkPropagationPhase phase, guint32 timestamp, GdkEvent *event, int32_t source, int32_t button_state)
{
	bool ret;
	JNIEnv *env = get_jni_env();

	int num_pointers = pointer_indices->len;
	jintArray ids = (*env)->NewIntArray(env, num_pointers);
	jfloatArray coords = (*env)->NewFloatArray(env, num_pointers * 4);
	for (int i = 0; i < num_pointers; i++) {
		struct pointer *pointer = (struct pointer *)g_ptr_array_index(pointer_indices, i);
		jint id = pointer->id - 1;
		(*env)->SetIntArrayRegion(env, ids, i, 1, &id);
		/* put in all four float values starting at coord_x */
		(*env)->SetFloatArrayRegion(env, coords, 4 * i, 4, &pointer->coord_x);
	}

	jobject motion_event = J_new__MotionEvent(env, source, action, timestamp, ids, coords);
	_SET_INT_FIELD(motion_event, "buttonState", button_state);
	_SET_INT_FIELD(motion_event, "metaState", meta_state(event));
	if (action == ACTION_MOVE && num_pointers == 1)
		set_history(env, motion_event, event);

	atl_main_thread_in_app(true);
	ret = view_dispatch_motionevent(env, wrapper, phase, motion_event, event, action);
	atl_main_thread_in_app(false);

	(*env)->DeleteLocalRef(env, motion_event);

	return ret;
}

/* the time of a hover event, in SystemClock.uptimeMillis() like the touch events: the input event's, or now for the
 * crossings and motions GTK sends without one (CLOCK_MONOTONIC is the clock of both GDK's and uptimeMillis()) */
static guint32 hover_event_time(GtkEventController *controller)
{
	guint32 time = controller ? gtk_event_controller_get_current_event_time(controller) : 0;
	return time ? time : g_get_monotonic_time() / 1000;
}

static void call_hover_callback(jobject this, int action, float x, float y, float raw_x, float raw_y, guint32 timestamp)
{
	if (mouse_as_touch()) // a finger does not hover
		return;
	JNIEnv *env = get_jni_env();
	/* the pointer id of the mouse's presses (see on_pointer_event()): hover and press are one pointer, as on
	 * Android, so that the hovering pointer turns into the pressed one instead of staying behind */
	jintArray ids = (*env)->NewIntArray(env, 1);
	(*env)->SetIntArrayRegion(env, ids, 0, 1, &(jint){0});
	jfloatArray coords = (*env)->NewFloatArray(env, 4);
	(*env)->SetFloatArrayRegion(env, coords, 0, 4, (jfloat[]){x, y, raw_x, raw_y});
	jobject motion_event = J_new__MotionEvent(env, SOURCE_MOUSE, action, (jlong)timestamp, ids, coords);
	atl_main_thread_in_app(true);
	J__View__dispatchHoverEventFromNative(env, this, motion_event);
	atl_main_thread_in_app(false);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
}

static void transform_coords_to_widget_relative(GtkWidget *widget, double *x, double *y)
{
	int ret;

	graphene_point_t p;
	double off_x;
	double off_y;

	GtkWidget *window = GTK_WIDGET(gtk_widget_get_native(widget));
	gtk_native_get_surface_transform(GTK_NATIVE(window), &off_x, &off_y);
	ret = gtk_widget_compute_point(window, widget, &GRAPHENE_POINT_INIT(*x - off_x, *y - off_y), &p);
	assert(ret);

	*x = p.x;
	*y = p.y;
}

void remove_pointer_fast(GPtrArray *pointer_indices, struct pointer *pointer)
{
	g_ptr_array_remove_index_fast(pointer_indices, pointer->index);
	if (pointer->index != pointer_indices->len) {
		/* update the index field of the pointer that was moved in to fill the empty space */
		struct pointer *replacement_pointer = (struct pointer *)g_ptr_array_index(pointer_indices, pointer->index);
		replacement_pointer->index = pointer->index;
	}
	/* mark as empty, other fields don't matter */
	pointer->id = 0;
}

/* the press that pick_web_view_below() had the root view dispatch before GTK got it, and the answer */
static GdkEvent *dispatched_early = NULL;
static gboolean dispatched_early_ret;

/* the release event that completed a click whose gesture could not be claimed */
static GdkEvent *action_up_already_handled = NULL;

/* the MotionEvent.BUTTON_* bit of a GDK button number */
int32_t mouse_button(guint button)
{
	switch (button) {
		case GDK_BUTTON_PRIMARY:
			return BUTTON_PRIMARY;
		case GDK_BUTTON_SECONDARY:
			return BUTTON_SECONDARY;
		case GDK_BUTTON_MIDDLE:
			return BUTTON_TERTIARY;
		default:
			return 0;
	}
}

/* the buttons held before the event, as MotionEvent.getButtonState() reports them */
static int32_t mouse_button_state(GdkEvent *event)
{
	GdkModifierType state = gdk_event_get_modifier_state(event);
	return (state & GDK_BUTTON1_MASK ? BUTTON_PRIMARY : 0) | (state & GDK_BUTTON3_MASK ? BUTTON_SECONDARY : 0) |
	       (state & GDK_BUTTON2_MASK ? BUTTON_TERTIARY : 0);
}

/* Android sends ACTION_BUTTON_PRESS after ACTION_DOWN and ACTION_BUTTON_RELEASE before ACTION_UP, and only
 * these when another button is pressed or released while one is held. They are not touch events:
 * like ViewRootImpl (View.dispatchPointerEvent()) the root view gets them through
 * dispatchGenericMotionEvent(), which passes them on to the child under the pointer. The root
 * is the DecorView that dispatches the touches in Java too. */
static gboolean call_button_callback(WrapperWidget *wrapper, int action, int32_t action_button, int32_t button_state, struct pointer *pointer, guint32 timestamp)
{
	if (!wrapper->touch_root)
		return false;
	JNIEnv *env = get_jni_env();
	jobject motion_event = J_new__MotionEvent__single(env, SOURCE_MOUSE, action, (jlong)timestamp, pointer->coord_x, pointer->coord_y, pointer->raw_x, pointer->raw_y);
	_SET_INT_FIELD(motion_event, "buttonState", button_state);
	_SET_INT_FIELD(motion_event, "actionButton", action_button);
	gboolean ret = J__View__dispatchGenericMotionEvent(env, wrapper->jobj, motion_event);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	(*env)->DeleteLocalRef(env, motion_event);
	return ret;
}

/* The slot of the finger or mouse of the event: the one it has, or the first free one, so that a first finger has
 * Android's pointer id 0, which simple games take for granted (Minos). X11 numbers the touches on and on. */
static int pointer_slot(GdkEvent *event)
{
	GdkEventSequence *sequence = gdk_event_get_event_sequence(event);
	switch (gdk_event_get_event_type(event)) {
		case GDK_TOUCH_BEGIN:
		case GDK_TOUCH_UPDATE:
		case GDK_TOUCH_END:
		case GDK_TOUCH_CANCEL:
			break;
		default:
			if (sequence) // a pointer of another kind: drag and drop events
				return 0;
	}
	int free_slot = 0;
	for (int i = 1; i < MAX_POINTERS; i++) {
		if (pointers[i].id && pointers[i].sequence == sequence)
			return i;
		if (!pointers[i].id && !free_slot)
			free_slot = i;
	}
	return free_slot;
}

// TODO: find a way to reconcile this with libandroid/input.c?
static gboolean on_pointer_event(GtkEventControllerLegacy *event_controller, GdkEvent *event, gpointer user_data)
{
	double x;
	double y;

	if (event == action_up_already_handled)
		return true;
	if (event == dispatched_early && WRAPPER_WIDGET(gtk_event_controller_get_widget(GTK_EVENT_CONTROLLER(event_controller)))->touch_root)
		return gtk_event_controller_get_propagation_phase(GTK_EVENT_CONTROLLER(event_controller)) == GTK_PHASE_CAPTURE ? dispatched_early_ret : false;

	int id = pointer_slot(event);
	if (!id)
		return false;

	int pointer_index;

	if (pointers[id].id) {
		pointer_index = pointers[id].index;
	} else {
		/* index of a hypothetical next appended element */
		pointer_index = pointer_indices->len;
	}

	int action;
	GdkEventType event_type = gdk_event_get_event_type(event);
	GtkWidget *widget = gtk_event_controller_get_widget(GTK_EVENT_CONTROLLER(event_controller));
	WrapperWidget *wrapper = WRAPPER_WIDGET(widget);
	GtkPropagationPhase phase = gtk_event_controller_get_propagation_phase(GTK_EVENT_CONTROLLER(event_controller));
	/* The window's root view gave the event to the window (Window.Callback, AOSP DecorView) and all its
	 * views in the capture phase. On AOSP the window gets each event once: an event no view took must
	 * not come back in the bubble phase (Activity.onTouchEvent() would hear a tap twice, a double tap). */
	if (wrapper->touch_root && phase == GTK_PHASE_BUBBLE)
		return false;
	guint32 timestamp = gdk_event_get_time(event);
	/* A mouse is a mouse on Android too (SOURCE_MOUSE, TOOL_TYPE_MOUSE, getButtonState()): apps and web
	 * content treat it differently from a finger, e.g. a drag selects text instead of turning the page.
	 * Touchscreens send GDK_TOUCH_* events; pens stay touch events as before. */
	GdkInputSource input_source = gdk_device_get_source(gdk_event_get_device(event));
	bool is_mouse = event_type != GDK_TOUCH_BEGIN && event_type != GDK_TOUCH_UPDATE && event_type != GDK_TOUCH_END &&
	                input_source != GDK_SOURCE_PEN && input_source != GDK_SOURCE_TOUCHSCREEN;
	if (is_mouse && mouse_as_touch() &&
	    (event_type == GDK_MOTION_NOTIFY ? gdk_event_get_modifier_state(event) & GDK_BUTTON1_MASK : gdk_button_event_get_button(event) == GDK_BUTTON_PRIMARY))
		is_mouse = false;
	int32_t button_state = is_mouse ? mouse_button_state(event) : 0;
	int32_t action_button = 0;
	switch (event_type) {
		case GDK_BUTTON_PRESS:
			if (is_mouse) {
				action_button = mouse_button(gdk_button_event_get_button(event));
				if (!action_button)
					return false;
				if (button_state) // another button is held
					return phase == GTK_PHASE_CAPTURE && call_button_callback(wrapper, ACTION_BUTTON_PRESS, action_button, button_state | action_button, &pointers[id], timestamp);
				button_state |= action_button;
			}
		case GDK_TOUCH_BEGIN:
			action = pointer_index > 0 ? (ACTION_POINTER_DOWN | (pointer_index << 8)) : ACTION_DOWN;
			break;
		case GDK_BUTTON_RELEASE:
			if (is_mouse) {
				action_button = mouse_button(gdk_button_event_get_button(event));
				button_state &= ~action_button;
				if (!action_button)
					return false;
				if (button_state) // another button is still held
					return phase == GTK_PHASE_CAPTURE && call_button_callback(wrapper, ACTION_BUTTON_RELEASE, action_button, button_state, &pointers[id], timestamp);
			}
		case GDK_TOUCH_END:
			action = pointer_index > 0 ? (ACTION_POINTER_UP | (pointer_index << 8)) : ACTION_UP;
			break;
		case GDK_MOTION_NOTIFY:
			if (!(gdk_event_get_modifier_state(event) & (is_mouse ? GDK_BUTTON1_MASK | GDK_BUTTON2_MASK | GDK_BUTTON3_MASK : GDK_BUTTON1_MASK)))
				return false;
			/* GTK synthesizes a motion event (time GDK_CURRENT_TIME) when the layout under the pointer changes,
			 * e.g. while a list scrolls along with the drag. Android only delivers what the input device
			 * reports; as an ACTION_MOVE at time 0 it made a VelocityTracker take the pointer for stopped. */
			if (timestamp == GDK_CURRENT_TIME)
				return false;
		case GDK_TOUCH_UPDATE:
			action = ACTION_MOVE;
			break;
		case GDK_TOUCH_CANCEL: // the desktop took the gesture for its own
			if (!pointers[id].id)
				return false;
			action = ACTION_CANCEL;
			break;
		default: // not a touch or mouse event, nothing to do here
			return false;
	}

	double raw_x;
	double raw_y;
	gdk_event_get_position(event, &raw_x, &raw_y);
	x = raw_x, y = raw_y;
	transform_coords_to_widget_relative(widget, &x, &y);
	atl_surface_to_screen(gtk_widget_get_native(widget), &raw_x, &raw_y);

	if (!pointers[id].id) {
		/* if this is a new sequence, add a slot for it */
		g_ptr_array_add(pointer_indices, &pointers[id]);
		/* we appended a single element, so it must be at pointer_index */
		pointers[id].index = pointer_index;
		pointers[id].id = id;
		pointers[id].sequence = gdk_event_get_event_sequence(event);
	}

	pointers[id].coord_x = x;
	pointers[id].coord_y = y;
	pointers[id].raw_x = raw_x;
	pointers[id].raw_y = raw_y;

	if (event == canceled_event && cancel_triggerer != wrapper) {
		action = ACTION_CANCEL;
	}

	gboolean ret;
	if (is_mouse && action == ACTION_UP && phase == GTK_PHASE_CAPTURE)
		call_button_callback(wrapper, ACTION_BUTTON_RELEASE, action_button, button_state, &pointers[id], timestamp);
	ret = call_ontouch_callback(wrapper, action, pointers, pointer_indices, phase, timestamp, event, is_mouse ? SOURCE_MOUSE : SOURCE_TOUCHSCREEN, button_state);
	if (is_mouse && action == ACTION_DOWN && phase == GTK_PHASE_CAPTURE)
		call_button_callback(wrapper, ACTION_BUTTON_PRESS, action_button, button_state, &pointers[id], timestamp);
	if (event_type == GDK_BUTTON_RELEASE || event_type == GDK_TOUCH_END) {
		remove_pointer_fast(pointer_indices, &pointers[id]);
	} else if (event_type == GDK_TOUCH_CANCEL) { // ends the whole gesture
		while (pointer_indices->len)
			remove_pointer_fast(pointer_indices, g_ptr_array_index(pointer_indices, pointer_indices->len - 1));
	}
	if (pointer_indices->len == 0 && wrapper->hover_exit_pending) {
		wrapper->hover_exit_pending = FALSE;
		call_hover_callback(wrapper->jobj, ACTION_HOVER_EXIT, x, y, raw_x, raw_y, timestamp);
	}
	return ret;
}

static gboolean on_scroll_event(WrapperWidget *wrapper, GdkEvent *event);

static gboolean on_event(GtkEventControllerLegacy *event_controller, GdkEvent *event, gpointer user_data)
{
	GdkEventType event_type = gdk_event_get_event_type(event);
	switch (event_type) {
		case GDK_SCROLL: {
			WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_event_controller_get_widget(GTK_EVENT_CONTROLLER(event_controller)));
			if (!wrapper->touch_root || gtk_event_controller_get_propagation_phase(GTK_EVENT_CONTROLLER(event_controller)) != GTK_PHASE_CAPTURE)
				return false;
			return on_scroll_event(wrapper, event);
		}
		case GDK_BUTTON_PRESS:
		case GDK_TOUCH_BEGIN:
		case GDK_BUTTON_RELEASE:
		case GDK_TOUCH_END:
		case GDK_MOTION_NOTIFY:
		case GDK_TOUCH_UPDATE:
			return on_pointer_event(event_controller, event, user_data);
		default: // not a touch or mouse event, nothing to do here
			return false;
	}
}

static void on_click(GtkGestureClick *gesture, int n_press, double x, double y, gpointer user_data)
{
	JNIEnv *env = get_jni_env();
	GtkWidget *widget = gtk_event_controller_get_widget(GTK_EVENT_CONTROLLER(gesture));
	WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_widget_get_parent(widget));

	if (!J__View__isClickable(env, wrapper->jobj))
		return;
	J__InputTrace__userTouch(env, wrapper->jobj, 0);
	jboolean handled = J__View__performClick(env, wrapper->jobj);

	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}

	if (handled) {
		gtk_gesture_set_state(GTK_GESTURE(gesture), GTK_EVENT_SEQUENCE_CLAIMED);
		// claiming fails if there is no last event, set a flag in that case
		GdkEvent *event = gtk_gesture_get_last_event(GTK_GESTURE(gesture), gtk_gesture_get_last_updated_sequence(GTK_GESTURE(gesture)));
		if (!event) {
			/* only the click's own release must not reach the other touch listeners; a flag that
			 * is only reset by the next release would swallow the release of the next click
			 * whenever this release does not reach another touch listener (e.g. because the
			 * click removed the view) */
			g_clear_pointer(&action_up_already_handled, gdk_event_unref);
			event = gtk_event_controller_get_current_event(GTK_EVENT_CONTROLLER(gesture));
			if (event)
				action_up_already_handled = gdk_event_ref(event);
		}
	}
}

#define MAGIC_SCROLL_FACTOR 32

/* Gtk4 for whatever reason doesn't report cursor position for GtkEventControllerScroll, thankfully
 * it's not too annoying to get it ourselves */
gboolean hacky_get_cursor_position(GtkWidget *widget, double *x, double *y)
{
	GdkSeat *seat;
	GdkSurface *surface;
	GdkDevice *device_pointer;

	seat = gdk_display_get_default_seat(gtk_widget_get_display(widget));

	device_pointer = gdk_seat_get_pointer(seat);
	surface = gtk_native_get_surface(gtk_widget_get_native(widget));

	return gdk_surface_get_device_position(surface,
	                                       device_pointer,
	                                       x, y, NULL);
}

/* the GTK widget that consumed the ACTION_SCROLL in Java and scrolls by itself (see native_gtkScrollTarget()) */
static GtkWidget *gtk_scroll_target = NULL;
/* the wheel event that the root view dispatched in Java and that no view consumed */
static GdkEvent *java_scroll_unhandled = NULL;
/* the root view delivers a wheel event once more (see deliver_scroll_to()) */
static gboolean scroll_redelivering = FALSE;

static gboolean scroll_cb(GtkEventControllerScroll *controller, gdouble dx, gdouble dy, WrapperWidget *wrapper)
{
	double x;
	double y;
	double raw_x;
	double raw_y;

	JNIEnv *env = get_jni_env();
	GdkScrollUnit scroll_unit = gtk_event_controller_scroll_get_unit(controller);
	GdkEvent *event = gtk_event_controller_get_current_event(GTK_EVENT_CONTROLLER(controller));
	GtkWidget *widget = gtk_event_controller_get_widget(GTK_EVENT_CONTROLLER(controller));
	if (event && event == java_scroll_unhandled) // the root view already offered it to this view in Java
		return FALSE;
	jobject this = (*env)->NewLocalRef(env, wrapper->jobj);
	if (!this)
		return FALSE;
	hacky_get_cursor_position(widget, &raw_x, &raw_y);
	x = raw_x, y = raw_y;
	transform_coords_to_widget_relative(widget, &x, &y);
	atl_surface_to_screen(gtk_widget_get_native(widget), &raw_x, &raw_y);

	if (scroll_unit == GDK_SCROLL_UNIT_SURFACE) {
		dx /= MAGIC_SCROLL_FACTOR;
		dy /= MAGIC_SCROLL_FACTOR;
	}
	jobject motion_event = J_new__MotionEvent__scroll(env, SOURCE_MOUSE, ACTION_SCROLL,
	                                                  gdk_event_get_time(event), x, y, raw_x, raw_y, dx, -dy);

	/* a GTK widget that scrolls by itself (ScrollView, WebView) handles the event on GTK's path */
	GdkEvent *outer = synthetic_propagation_failed;
	synthetic_propagation_failed = NULL;
	atl_main_thread_in_app(true);
	gboolean ret = J__View__dispatchGenericMotionEvent(env, this, motion_event) && !synthetic_propagation_failed;
	atl_main_thread_in_app(false);
	synthetic_propagation_failed = outer;
	gtk_scroll_target = NULL;
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}

	// HACK: replay last hover event to work around scrolling issues in composeUI apps
	if (wrapper->hover_x && wrapper->hover_y)
		call_hover_callback(this, ACTION_HOVER_MOVE, wrapper->hover_x, wrapper->hover_y, wrapper->hover_x, wrapper->hover_y, gdk_event_get_time(event));

	(*env)->DeleteLocalRef(env, motion_event);
	(*env)->DeleteLocalRef(env, this);
	return ret;
}

/* The view that consumes ACTION_SCROLL can be a GTK widget that scrolls by itself (WebKit) and that lies
 * below the widget GTK delivers the event to (a button drawn over the page): GTK only passes the event on
 * to the ancestors of that widget. The widget's scroll controller is lent to the root view for one more
 * delivery of the event, which the root view then gets first. */
static gboolean deliver_scroll_to(WrapperWidget *root, GtkWidget *target, GdkEvent *event)
{
	double x, y, off_x, off_y;
	GtkNative *native = gtk_widget_get_native(target);
	if (!native)
		return false;
	hacky_get_cursor_position(target, &x, &y); // scroll events carry no position
	gtk_native_get_surface_transform(native, &off_x, &off_y);
	GtkWidget *picked = gtk_widget_pick(GTK_WIDGET(native), x - off_x, y - off_y, GTK_PICK_DEFAULT);
	if (picked && (picked == target || gtk_widget_is_ancestor(picked, target)))
		return false; // the widget is under the pointer, GTK delivers the event to it

	GtkEventController *controller = NULL;
	GListModel *controllers = gtk_widget_observe_controllers(target);
	for (guint i = 0; !controller && i < g_list_model_get_n_items(controllers); i++) {
		GtkEventController *item = g_list_model_get_item(controllers, i);
		if (GTK_IS_EVENT_CONTROLLER_SCROLL(item))
			controller = item;
		else
			g_object_unref(item);
	}
	g_object_unref(controllers);
	if (!controller)
		return false;

	GtkPropagationPhase phase = gtk_event_controller_get_propagation_phase(controller);
	gtk_widget_remove_controller(target, controller);
	gtk_event_controller_set_propagation_phase(controller, GTK_PHASE_CAPTURE);
	gtk_widget_add_controller(GTK_WIDGET(root), g_object_ref(controller));
	gboolean handled;
	scroll_redelivering = TRUE;
	g_signal_emit_by_name(gdk_event_get_surface(event), "event", event, &handled);
	scroll_redelivering = FALSE;
	gtk_widget_remove_controller(GTK_WIDGET(root), controller);
	gtk_event_controller_set_propagation_phase(controller, phase);
	gtk_widget_add_controller(target, controller);
	return true;
}

/* Like ViewRootImpl, the root view (the DecorView, which dispatches the touches in Java too) gets the wheel
 * event as ACTION_SCROLL through dispatchGenericMotionEvent(); ViewGroup.dispatchGenericPointerEvent() offers it
 * to the children under the pointer, front to back, until one consumes it. GTK would give it only to the
 * widget under the pointer and its ancestors, so a view that does not scroll (a button over a WebView) kept it
 * from the view below. An event no view consumes goes on along GTK's path, where native GTK widgets get it. */
static gboolean on_scroll_event(WrapperWidget *wrapper, GdkEvent *event)
{
	if (scroll_redelivering)
		return false;
	g_clear_pointer(&java_scroll_unhandled, gdk_event_unref);

	double dx, dy;
	gdk_scroll_event_get_deltas(event, &dx, &dy);
	switch (gdk_scroll_event_get_direction(event)) { // as GtkEventControllerScroll reports the discrete events
		case GDK_SCROLL_UP: dy = -1; break;
		case GDK_SCROLL_DOWN: dy = 1; break;
		case GDK_SCROLL_LEFT: dx = -1; break;
		case GDK_SCROLL_RIGHT: dx = 1; break;
		default: break;
	}
	if (!dx && !dy) // the end of a touchpad scroll
		return false;
	if (gdk_scroll_event_get_unit(event) == GDK_SCROLL_UNIT_SURFACE) {
		dx /= MAGIC_SCROLL_FACTOR;
		dy /= MAGIC_SCROLL_FACTOR;
	}
	double surface_x, surface_y;
	hacky_get_cursor_position(GTK_WIDGET(wrapper), &surface_x, &surface_y); // scroll events carry no position
	double x = surface_x, y = surface_y;
	transform_coords_to_widget_relative(GTK_WIDGET(wrapper), &x, &y);
	double raw_x = surface_x, raw_y = surface_y;
	atl_surface_to_screen(gtk_widget_get_native(GTK_WIDGET(wrapper)), &raw_x, &raw_y);

	JNIEnv *env = get_jni_env();
	J__InputTrace__scroll(env, wrapper->jobj, (jint)(dx * 100), (jint)(dy * 100));
	jobject motion_event = J_new__MotionEvent__scroll(env, SOURCE_MOUSE, ACTION_SCROLL, gdk_event_get_time(event), x, y, raw_x, raw_y, dx, -dy);
	GdkEvent *outer = synthetic_propagation_failed;
	synthetic_propagation_failed = NULL;
	gtk_scroll_target = NULL;
	atl_main_thread_in_app(true);
	gboolean handled = J__View__dispatchGenericMotionEvent(env, wrapper->jobj, motion_event);
	atl_main_thread_in_app(false);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	(*env)->DeleteLocalRef(env, motion_event);
	gboolean gtk_path = synthetic_propagation_failed != NULL;
	synthetic_propagation_failed = outer;
	GtkWidget *target = gtk_scroll_target;
	gtk_scroll_target = NULL;

	if (!handled) {
		java_scroll_unhandled = gdk_event_ref(event);
		return false;
	}
	if (target)
		return deliver_scroll_to(wrapper, target, event);
	if (gtk_path)
		return false;

	// HACK (see scroll_cb()): replay the last hover event to the views that scroll themselves
	GtkNative *native = gtk_widget_get_native(GTK_WIDGET(wrapper));
	double off_x, off_y;
	gtk_native_get_surface_transform(native, &off_x, &off_y);
	for (GtkWidget *w = gtk_widget_pick(GTK_WIDGET(native), surface_x - off_x, surface_y - off_y, GTK_PICK_DEFAULT); w && w != GTK_WIDGET(native); w = gtk_widget_get_parent(w)) {
		if (WRAPPER_IS_WIDGET(w) && g_object_get_data(G_OBJECT(w), "scroll_controller") && WRAPPER_WIDGET(w)->hover_x && WRAPPER_WIDGET(w)->hover_y)
			call_hover_callback(WRAPPER_WIDGET(w)->jobj, ACTION_HOVER_MOVE, WRAPPER_WIDGET(w)->hover_x, WRAPPER_WIDGET(w)->hover_y, WRAPPER_WIDGET(w)->hover_x, WRAPPER_WIDGET(w)->hover_y, gdk_event_get_time(event));
		if (w == GTK_WIDGET(wrapper))
			break;
	}
	return true;
}

/* the pointer position on the app's screen; GTK also emits crossing signals without an event (when a widget appears
 * under the pointer, for instance) */
static void get_raw_position(GtkEventControllerMotion *controller, WrapperWidget *wrapper, double x, double y, double *raw_x, double *raw_y)
{
	GtkNative *native = gtk_widget_get_native(GTK_WIDGET(wrapper));
	GdkEvent *event = controller ? gtk_event_controller_get_current_event(GTK_EVENT_CONTROLLER(controller)) : NULL;
	if (event) {
		gdk_event_get_position(event, raw_x, raw_y);
	} else {
		graphene_point_t p = GRAPHENE_POINT_INIT(x, y);
		double off_x = 0, off_y = 0;
		if (native) {
			gtk_widget_compute_point(GTK_WIDGET(wrapper), GTK_WIDGET(native), &GRAPHENE_POINT_INIT(x, y), &p);
			gtk_native_get_surface_transform(native, &off_x, &off_y);
		}
		*raw_x = p.x + off_x;
		*raw_y = p.y + off_y;
	}
	atl_surface_to_screen(native, raw_x, raw_y);
}

/* A mouse that gets pressed does not hover any more on Android, and hovers again right after the release without
 * having moved: the views under it get ACTION_HOVER_EXIT, ACTION_DOWN ... ACTION_UP, ACTION_HOVER_ENTER. Compose
 * counts on it. Without the exit and the enter it kept an embedded view that was clicked as the target of the next
 * press, which could be anywhere else, and that press was lost (Celestia's buttons beside its web page). */
static GPtrArray *hovered_views = NULL; /* the views that got ACTION_HOVER_ENTER, the deepest first */
static GPtrArray *pressed_views = NULL; /* those of them that left the hover for a press */
static guint32 hover_release_time;
static double hover_release_x;
static double hover_release_y;

static void hover_gone(gpointer data, GObject *wrapper)
{
	g_ptr_array_remove(hovered_views, wrapper);
}

static void hover_add(WrapperWidget *wrapper)
{
	if (!hovered_views)
		hovered_views = g_ptr_array_new();
	if (g_ptr_array_find(hovered_views, wrapper, NULL))
		return;
	g_ptr_array_add(hovered_views, wrapper);
	g_object_weak_ref(G_OBJECT(wrapper), hover_gone, NULL);
}

static void hover_remove(WrapperWidget *wrapper)
{
	if (hovered_views && g_ptr_array_remove(hovered_views, wrapper))
		g_object_weak_unref(G_OBJECT(wrapper), hover_gone, NULL);
}

static void hover_suspend(GdkEvent *event)
{
	if (!hovered_views || !hovered_views->len)
		return;
	g_clear_pointer(&pressed_views, g_ptr_array_unref);
	pressed_views = g_ptr_array_new_with_free_func(g_object_unref);
	for (guint i = 0; i < hovered_views->len; i++)
		g_ptr_array_add(pressed_views, g_object_ref(hovered_views->pdata[i]));
	for (guint i = 0; i < pressed_views->len; i++) {
		WrapperWidget *wrapper = pressed_views->pdata[i];
		hover_remove(wrapper);
		wrapper->hover_enter_pending = TRUE;
		if (!wrapper->jobj)
			continue;
		double raw_x;
		double raw_y;
		get_raw_position(NULL, wrapper, wrapper->hover_x, wrapper->hover_y, &raw_x, &raw_y);
		call_hover_callback(wrapper->jobj, ACTION_HOVER_EXIT, wrapper->hover_x, wrapper->hover_y, raw_x, raw_y, gdk_event_get_time(event));
	}
}

static gboolean hover_resume(gpointer data)
{
	GPtrArray *views = g_steal_pointer(&pressed_views);
	for (guint i = 0; views && i < views->len; i++) {
		WrapperWidget *wrapper = views->pdata[i];
		// the pointer may have left the view meanwhile (hover_leave_cb()), or a motion was faster
		if (!wrapper->hover_enter_pending || !wrapper->jobj || (pointer_indices && pointer_indices->len) || !gtk_widget_get_mapped(GTK_WIDGET(wrapper)))
			continue;
		double x = hover_release_x;
		double y = hover_release_y;
		double raw_x;
		double raw_y;
		transform_coords_to_widget_relative(GTK_WIDGET(wrapper), &x, &y);
		get_raw_position(NULL, wrapper, x, y, &raw_x, &raw_y);
		wrapper->hover_x = x;
		wrapper->hover_y = y;
		wrapper->hover_enter_pending = FALSE;
		hover_add(wrapper);
		call_hover_callback(wrapper->jobj, ACTION_HOVER_ENTER, x, y, raw_x, raw_y, hover_release_time);
	}
	if (views)
		g_ptr_array_unref(views);
	return G_SOURCE_REMOVE;
}

/* The pointer moving into a window is a motion for Android's InputDispatcher, which hands it to the window as
 * ACTION_HOVER_ENTER (getHoveringWindowsLocked(), DispatchMode::HOVER_ENTER). GDK reports that move as an enter
 * of the surface without a motion (Wayland's wl_pointer.enter), and GTK turns it into crossings only. The views
 * GTK's crossing enters while it handles that event get their ACTION_HOVER_ENTER right after it, the deepest
 * first, as the motion would have reached them; the window gets no ACTION_HOVER_MOVE for it, like on Android. */
static GPtrArray *surface_enter_views; /* the views entered while GTK handles a GDK_ENTER_NOTIFY, outermost first */
static guint32 surface_enter_time;

static gboolean deliver_surface_enter(gpointer data)
{
	GPtrArray *views = surface_enter_views;
	surface_enter_views = NULL;
	for (guint i = views->len; i-- > 0;) {
		WrapperWidget *wrapper = views->pdata[i];
		if (wrapper->hover_enter_pending && wrapper->jobj && !(pointer_indices && pointer_indices->len)) {
			double raw_x;
			double raw_y;
			get_raw_position(NULL, wrapper, wrapper->hover_x, wrapper->hover_y, &raw_x, &raw_y);
			wrapper->hover_enter_pending = FALSE;
			hover_add(wrapper);
			call_hover_callback(wrapper->jobj, ACTION_HOVER_ENTER, wrapper->hover_x, wrapper->hover_y, raw_x, raw_y, surface_enter_time);
		}
	}
	g_ptr_array_unref(views);
	return G_SOURCE_REMOVE;
}

/* emission hook of GdkSurface::event, which runs before GTK handles the event */
static gboolean surface_event_hook(GSignalInvocationHint *hint, guint n_params, const GValue *params, gpointer data)
{
	GdkEvent *event = g_value_get_pointer(&params[1]);
	if (gdk_event_get_event_type(event) == GDK_ENTER_NOTIFY && !surface_enter_views) {
		surface_enter_views = g_ptr_array_new_with_free_func(g_object_unref);
		surface_enter_time = gdk_event_get_time(event) ?: hover_event_time(NULL);
		g_idle_add_full(G_PRIORITY_HIGH, deliver_surface_enter, NULL, NULL);
	} else if (gdk_event_get_event_type(event) == GDK_BUTTON_PRESS && !(pointer_indices && pointer_indices->len)) {
		hover_suspend(event);
	} else if (gdk_event_get_event_type(event) == GDK_BUTTON_RELEASE && pressed_views) {
		hover_release_time = gdk_event_get_time(event);
		gdk_event_get_position(event, &hover_release_x, &hover_release_y);
		g_idle_add_full(G_PRIORITY_HIGH, hover_resume, NULL, NULL);
	}
	return TRUE;
}

static void hover_enter_cb(GtkEventControllerMotion *controller, double x, double y, WrapperWidget *wrapper)
{
	double raw_x;
	double raw_y;
	get_raw_position(controller, wrapper, x, y, &raw_x, &raw_y);
	wrapper->hover_exit_pending = FALSE;
	wrapper->hover_x = x;
	wrapper->hover_y = y;
	/* like Android's InputDispatcher, enter on a motion: on the first one, or on the pointer's move into the window
	 * (see deliver_surface_enter()). GTK also sends crossings without one, e.g. when a popup closes on a press
	 * outside of it, and with that hover Compose lost the next mouse press. */
	wrapper->hover_enter_pending = TRUE;
	if (surface_enter_views)
		g_ptr_array_add(surface_enter_views, g_object_ref(wrapper));
}

static void hover_leave_cb(GtkEventControllerMotion *controller, WrapperWidget *wrapper)
{
	if (wrapper->hover_enter_pending) { // it never entered
		wrapper->hover_enter_pending = FALSE;
		return;
	}
	hover_remove(wrapper);
	if (pointer_indices->len) // composeUI apps don't like ACTION_HOVER_EXIT events while a pointer is down
		wrapper->hover_exit_pending = TRUE;
	else
		call_hover_callback(wrapper->jobj, ACTION_HOVER_EXIT, 0, 0, 0, 0, hover_event_time(GTK_EVENT_CONTROLLER(controller)));
}

static void hover_motion_cb(GtkEventControllerMotion *controller, double x, double y, WrapperWidget *wrapper)
{
	double raw_x;
	double raw_y;
	if (pointer_indices && pointer_indices->len) // like Android: the pointer is down, it doesn't hover
		return;
	/* like Android's InputReader, no movement, no event: GTK repeats the motion (without an event time) when the
	 * widgets under the pointer change */
	if (!wrapper->hover_enter_pending && x == wrapper->hover_x && y == wrapper->hover_y)
		return;
	get_raw_position(controller, wrapper, x, y, &raw_x, &raw_y);
	wrapper->hover_x = x;
	wrapper->hover_y = y;
	if (wrapper->hover_enter_pending) {
		wrapper->hover_enter_pending = FALSE;
		hover_add(wrapper);
		call_hover_callback(wrapper->jobj, ACTION_HOVER_ENTER, x, y, raw_x, raw_y, hover_event_time(GTK_EVENT_CONTROLLER(controller)));
	}
	call_hover_callback(wrapper->jobj, ACTION_HOVER_MOVE, x, y, raw_x, raw_y, hover_event_time(GTK_EVENT_CONTROLLER(controller)));
}

/* the views that lie over a web view and left the running gesture to it */
static GPtrArray *passed_views = NULL;

static void set_passed_views(GPtrArray *views)
{
	for (guint i = 0; passed_views && i < passed_views->len; i++)
		WRAPPER_WIDGET(g_ptr_array_index(passed_views, i))->passes_pointer = FALSE;
	g_clear_pointer(&passed_views, g_ptr_array_unref);
	passed_views = views;
	for (guint i = 0; passed_views && i < passed_views->len; i++)
		WRAPPER_WIDGET(g_ptr_array_index(passed_views, i))->passes_pointer = TRUE;
}

/* GTK sends a press to the widget it picks under the pointer. Where a view that handles its touches itself (a
 * ComposeView) covers a web view, that is the wrong one if the view answers in its dispatch that nothing of its own
 * lies there: AOSP then offers the touch to the web view below, but only GTK can hand WebKit an event. So the root
 * view dispatches such a press before GTK picks, and when the web view is the one that takes it, the views above it
 * are no targets until the gesture is over. Obsidian lays its page out this way. */
static void pick_web_view_below(GdkSurface *surface, GdkEvent *event, GType web_view_type, GdkEvent *last_motion)
{
	GtkNative *native = gtk_native_get_for_surface(surface);
	double x, y, off_x, off_y;
	if (!native || !gdk_event_get_position(event, &x, &y))
		return;
	gtk_native_get_surface_transform(native, &off_x, &off_y);

	GtkWidget *web_view = NULL;
	WrapperWidget *root = NULL;
	GPtrArray *above = g_ptr_array_new_with_free_func(g_object_unref);
	for (int i = 0; i < 16; i++) {
		GtkWidget *picked = gtk_widget_pick(GTK_WIDGET(native), x - off_x, y - off_y, GTK_PICK_DEFAULT);
		web_view = picked ? gtk_widget_get_ancestor(picked, web_view_type) : NULL;
		GtkWidget *wrapper = picked && !web_view ? gtk_widget_get_ancestor(picked, wrapper_widget_get_type()) : NULL;
		if (!wrapper || WRAPPER_WIDGET(wrapper)->touch_root || WRAPPER_WIDGET(wrapper)->passes_pointer)
			break;
		WRAPPER_WIDGET(wrapper)->passes_pointer = TRUE;
		g_ptr_array_add(above, g_object_ref(wrapper));
	}
	for (guint i = 0; i < above->len; i++)
		WRAPPER_WIDGET(g_ptr_array_index(above, i))->passes_pointer = FALSE;
	for (GtkWidget *w = above->len ? web_view : NULL; w && !root; w = gtk_widget_get_parent(w)) {
		if (WRAPPER_IS_WIDGET(w) && WRAPPER_WIDGET(w)->touch_root)
			root = WRAPPER_WIDGET(w);
	}
	GtkEventController *controller = root ? g_object_get_data(G_OBJECT(root), "on_intercept_touch_listener") : NULL;
	if (!controller) {
		g_ptr_array_unref(above);
		return;
	}

	g_object_ref(web_view);
	gboolean ret = on_event(GTK_EVENT_CONTROLLER_LEGACY(controller), event, NULL);
	dispatched_early = event;
	dispatched_early_ret = ret;
	if (!ret && synthetic_propagation_failed == event && (propagation_handed_over == web_view || gtk_widget_is_ancestor(web_view, propagation_handed_over)) &&
	    gtk_widget_get_mapped(web_view)) {
		set_passed_views(above);
		/* a button press goes where the pointer was seen last */
		if (last_motion && gdk_event_get_surface(last_motion) == surface && gdk_event_get_event_type(event) == GDK_BUTTON_PRESS) {
			gboolean handled;
			g_signal_emit_by_name(surface, "event", last_motion, &handled);
		}
	} else {
		g_ptr_array_unref(above);
	}
	g_object_unref(web_view);
}

/* sees each event before GTK does */
static gboolean on_surface_event(GSignalInvocationHint *hint, guint n_values, const GValue *values, gpointer web_view_type)
{
	static GdkEvent *last_motion = NULL;
	static gboolean running = FALSE;
	GdkEvent *event = g_value_peek_pointer(&values[1]);
	if (running || !event)
		return TRUE;
	running = TRUE;
	GdkEventType type = gdk_event_get_event_type(event);
	dispatched_early = NULL;
	if (type == GDK_MOTION_NOTIFY || type == GDK_ENTER_NOTIFY) {
		if (passed_views && !(gdk_event_get_modifier_state(event) & (GDK_BUTTON1_MASK | GDK_BUTTON2_MASK | GDK_BUTTON3_MASK)))
			set_passed_views(NULL);
		if (last_motion)
			gdk_event_unref(last_motion);
		last_motion = gdk_event_ref(event);
	} else if ((type == GDK_BUTTON_PRESS || type == GDK_TOUCH_BEGIN) && pointer_indices && !pointer_indices->len) {
		set_passed_views(NULL);
		pick_web_view_below(g_value_get_object(&values[0]), event, (GType)web_view_type, last_motion);
	}
	running = FALSE;
	return TRUE;
}

/* called for the first web view of the app */
void view_watch_web_view_touches(GType web_view_type)
{
	static gulong hook = 0;
	if (hook)
		return;
	g_type_ensure(GDK_TYPE_SURFACE);
	hook = g_signal_add_emission_hook(g_signal_lookup("event", GDK_TYPE_SURFACE), 0, on_surface_event, (gpointer)web_view_type, NULL);
}

void _setOnTouchListener(JNIEnv *env, jobject this, GtkWidget *widget)
{
	GtkEventController *old_controller = g_object_get_data(G_OBJECT(widget), "on_touch_listener");
	if (old_controller)
		return;

	if (!pointer_indices)
		pointer_indices = g_ptr_array_new_full(20, NULL);

	GtkEventController *controller = GTK_EVENT_CONTROLLER(gtk_event_controller_legacy_new());
	gtk_event_controller_set_propagation_phase(controller, GTK_PHASE_BUBBLE);

	g_signal_connect(controller, "event", G_CALLBACK(on_event), NULL);
	gtk_widget_add_controller(widget, controller);
	g_object_set_data(G_OBJECT(widget), "on_touch_listener", controller);

	WrapperWidget *wrapper = WRAPPER_WIDGET(widget);
	jmethodID onintercepttouchevent_method = _METHOD(_CLASS(this), "onInterceptTouchEvent", "(Landroid/view/MotionEvent;)Z");
	if (onintercepttouchevent_method != _CACHED_METHOD(View__onInterceptTouchEvent) || wrapper->custom_dispatch_touch) {
		GtkEventController *old_controller = g_object_get_data(G_OBJECT(widget), "on_intercept_touch_listener");
		if (old_controller)
			gtk_widget_remove_controller(widget, old_controller);

		GtkEventController *controller = GTK_EVENT_CONTROLLER(gtk_event_controller_legacy_new());
		gtk_event_controller_set_propagation_phase(controller, GTK_PHASE_CAPTURE);

		g_signal_connect(controller, "event", G_CALLBACK(on_event), NULL);
		gtk_widget_add_controller(widget, controller);
		g_object_set_data(G_OBJECT(widget), "on_intercept_touch_listener", controller);
	}

	if (!wrapper->needs_allocation && (wrapper->real_width || wrapper->real_height))
		gtk_widget_size_allocate(GTK_WIDGET(wrapper), &(GtkAllocation){.x = 0, .y = 0, .width = wrapper->real_width, .height = wrapper->real_height}, 0);

	wrapper->needs_allocation = true;
	wrapper_widget_update_overflow(GTK_WIDGET(wrapper));
}

JNIEXPORT void JNICALL Java_android_view_View_nativeSetOnTouchListener(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *widget = gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr)));

	_setOnTouchListener(env, this, widget);
}

JNIEXPORT void JNICALL Java_android_view_View_nativeSetOnClickListener(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));

	GtkEventController *old_controller = g_object_get_data(G_OBJECT(widget), "on_click_listener");
	if (old_controller)
		return;

	GtkEventController *controller = GTK_EVENT_CONTROLLER(gtk_gesture_click_new());

	g_signal_connect(controller, "released", G_CALLBACK(on_click), NULL); // the release completes the click, I guess?
	gtk_widget_add_controller(widget, controller);
	g_object_set_data(G_OBJECT(widget), "on_click_listener", controller);
	widget_set_needs_allocation(widget);
}

#define GRAVITY_TOP               (1 << 5) //0x30
#define GRAVITY_BOTTOM            (1 << 6) //0x50
#define GRAVITY_LEFT              (1 << 1) //0x3
#define GRAVITY_RIGHT             (1 << 2) //0x5

#define GRAVITY_CENTER_VERTICAL   0x10
#define GRAVITY_CENTER_HORIZONTAL 0x01

#define GRAVITY_CENTER            (GRAVITY_CENTER_VERTICAL | GRAVITY_CENTER_HORIZONTAL)

#define MATCH_PARENT              (-1)

JNIEXPORT void JNICALL Java_android_view_View_native_1setLayoutParams(JNIEnv *env, jobject this, jlong widget_ptr, jint width, jint height, jint gravity, jfloat weight,
                                                                      jint leftMargin, jint topMargin, jint rightMargin, jint bottomMargin)
{
	GtkWidget *widget = gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr)));
	GtkWidget *parent = gtk_widget_get_parent(widget);
	/* GTK places the child, not a Java layout (the child of a ScrollView): as AOSP's FrameLayout does, it
	 * goes where its gravity puts it at its measured size, a match_parent one that measured itself smaller
	 * (maxWidth) as well */
	gboolean gtk_places = parent && !ATL_IS_ANDROID_LAYOUT(gtk_widget_get_layout_manager(parent));

	GtkAlign halign = GTK_ALIGN_FILL;
	GtkAlign valign = GTK_ALIGN_FILL;
	gboolean hexpand = FALSE;
	gboolean vexpand = FALSE;

	if (gravity != -1) {
		if (gravity & GRAVITY_BOTTOM)
			valign = GTK_ALIGN_END;
		else if (gravity & GRAVITY_TOP)
			valign = GTK_ALIGN_START;
		else if (gtk_places && (gravity & GRAVITY_CENTER_VERTICAL))
			valign = GTK_ALIGN_CENTER;
		else
			valign = GTK_ALIGN_FILL;

		if (gravity & GRAVITY_RIGHT)
			halign = GTK_ALIGN_END;
		else if (gravity & GRAVITY_LEFT)
			halign = GTK_ALIGN_START;
		else if (gtk_places && (gravity & GRAVITY_CENTER_HORIZONTAL))
			halign = GTK_ALIGN_CENTER;
		else
			halign = GTK_ALIGN_FILL;

		if (gravity == GRAVITY_CENTER) {
			valign = GTK_ALIGN_CENTER; // GTK_ALIGN_CENTER doesn't seem to be the right one?
			halign = GTK_ALIGN_CENTER; // ditto (GTK_ALIGN_CENTER)
			hexpand = TRUE;            // haxx or not?
			vexpand = TRUE;            // seems to be the deciding factor for whether to expand, guess I should try on android
		}
	}

	if (weight > 0.f) {
		hexpand = TRUE;
		vexpand = TRUE;
	}

	if (width == MATCH_PARENT) {
		hexpand = true;
		if (!gtk_places || gravity == -1 || !(gravity & (GRAVITY_LEFT | GRAVITY_RIGHT | GRAVITY_CENTER_HORIZONTAL)))
			halign = GTK_ALIGN_FILL;
	}
	if (height == MATCH_PARENT) {
		vexpand = true;
		if (!gtk_places || gravity == -1 || !(gravity & (GRAVITY_TOP | GRAVITY_BOTTOM | GRAVITY_CENTER_VERTICAL)))
			valign = GTK_ALIGN_FILL;
	}

	/* a Java layout already placed the child in the rectangle its gravity gives; a GTK alignment other
	 * than FILL would shrink a native widget (a GtkButton) to its GTK natural size within it and cut
	 * off what Java draws there (WhatsApp's centered "agree" button) */
	if (!gtk_places) {
		halign = GTK_ALIGN_FILL;
		valign = GTK_ALIGN_FILL;
	}

	gtk_widget_set_hexpand(widget, hexpand);
	gtk_widget_set_vexpand(widget, vexpand);
	gtk_widget_set_halign(widget, halign);
	gtk_widget_set_valign(widget, valign);

	// if parent is Java widget, it will handle the margins by itself
	if (gtk_places) {
		gtk_widget_set_margin_start(widget, leftMargin);
		gtk_widget_set_margin_top(widget, topMargin);
		gtk_widget_set_margin_end(widget, rightMargin);
		gtk_widget_set_margin_bottom(widget, bottomMargin);
	}

	GtkLayoutManager *layout_manager = gtk_widget_get_layout_manager(WRAPPER_WIDGET(widget)->child);
	if (ATL_IS_ANDROID_LAYOUT(layout_manager))
		android_layout_set_params(ATL_ANDROID_LAYOUT(layout_manager), width, height);

	wrapper_widget_set_layout_params(WRAPPER_WIDGET(widget), width, height);

	atl_ensure_widget_snapshotability(widget);
}

#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wdeprecated-declarations"
JNIEXPORT void JNICALL Java_android_view_View_native_1setPadding(JNIEnv *env, jobject this, jlong widget_ptr, jint left, jint top, jint right, jint bottom)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	if (ATL_IS_ANDROID_LAYOUT(gtk_widget_get_layout_manager(widget))) {
		GtkWidget *wrapper = gtk_widget_get_parent(widget);
		if (WRAPPER_IS_WIDGET(wrapper)) {
			WRAPPER_WIDGET(wrapper)->group_padding = (GtkBorder){.left = left, .right = right, .top = top, .bottom = bottom};
			gtk_widget_queue_draw(widget);
		}
		return;
	}

	char *css = g_strdup_printf("padding-left: %dpx; padding-top: %dpx; padding-right: %dpx; padding-bottom: %dpx;", left, top, right, bottom);
	atl_widget_set_css(widget, "atl-css-padding", css);
	g_free(css);
}

JNIEXPORT void JNICALL Java_android_view_View_native_1setVisibility(JNIEnv *env, jobject this, jlong widget_ptr, jint visibility, jfloat alpha, jboolean sensitive)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	GtkWidget *wrapper = gtk_widget_get_parent(widget);

	atl_safe_gtk_widget_set_visible(wrapper, visibility != android_view_View_GONE);
	gtk_widget_set_opacity(wrapper, (visibility != android_view_View_INVISIBLE) * alpha);
	if (!JAVA_IS_WIDGET(widget))
		gtk_widget_set_sensitive(wrapper, sensitive && visibility != android_view_View_INVISIBLE && alpha != 0.0f);
}

/* the motion controller that turns GTK's crossings and motion into ACTION_HOVER_* events for View.dispatchHoverEvent() */
static void add_hover_controller(WrapperWidget *wrapper)
{
	if (g_object_get_data(G_OBJECT(wrapper), "hover_controller"))
		return;
	static gboolean surface_hook_added;
	if (!surface_hook_added) {
		g_type_class_ref(GDK_TYPE_SURFACE); // the signal exists once the class does
		g_signal_add_emission_hook(g_signal_lookup("event", GDK_TYPE_SURFACE), 0, surface_event_hook, NULL, NULL);
		surface_hook_added = TRUE;
	}
	GtkEventController *controller = gtk_event_controller_motion_new();

	g_signal_connect(controller, "enter", G_CALLBACK(hover_enter_cb), wrapper);
	g_signal_connect(controller, "leave", G_CALLBACK(hover_leave_cb), wrapper);
	g_signal_connect(controller, "motion", G_CALLBACK(hover_motion_cb), wrapper);
	gtk_widget_add_controller(GTK_WIDGET(wrapper), controller);
	g_object_set_data(G_OBJECT(wrapper), "hover_controller", controller);
}

JNIEXPORT void JNICALL Java_android_view_View_nativeSetOnHoverListener(JNIEnv *env, jobject this, jlong widget_ptr)
{
	add_hover_controller(WRAPPER_WIDGET(gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr)))));
}

JNIEXPORT jlong JNICALL Java_android_view_View_native_1constructor(JNIEnv *env, jobject this, jobject context, jobject attrs)
{
	WrapperWidget *wrapper = g_object_ref_sink(WRAPPER_WIDGET(wrapper_widget_new()));
	GtkWidget *widget = g_object_new(java_widget_get_type(), NULL);
	gtk_widget_set_layout_manager(widget, android_layout_new());
	wrapper_widget_set_child(WRAPPER_WIDGET(wrapper), widget);
	wrapper_widget_set_jobject(WRAPPER_WIDGET(wrapper), env, this);

	jclass class = _CLASS(this);
	jstring name_jstr = J__Class__getName(env, class);
	const char *name = (*env)->GetStringUTFChars(env, name_jstr, NULL);
	gtk_widget_set_name(widget, name);
	(*env)->ReleaseStringUTFChars(env, name_jstr, name);

	int traits = view_traits(env, this);
	if (traits & VIEW_TAKES_GENERIC_MOTION) {
		GtkEventController *controller = gtk_event_controller_scroll_new(GTK_EVENT_CONTROLLER_SCROLL_VERTICAL);

		g_signal_connect(controller, "scroll", G_CALLBACK(scroll_cb), wrapper);
		gtk_widget_add_controller(GTK_WIDGET(wrapper), controller);
		g_object_set_data(G_OBJECT(wrapper), "scroll_controller", controller);
	}
	if (traits & VIEW_TAKES_HOVER)
		add_hover_controller(wrapper);

	return _INTPTR(widget);
}

JNIEXPORT void JNICALL Java_android_view_View_nativeInvalidate(JNIEnv *env, jclass class, jlong widget_ptr)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));

	wrapper_widget_queue_draw(WRAPPER_WIDGET(gtk_widget_get_parent(widget)));
	display_page_changed(widget);
}

JNIEXPORT void JNICALL Java_android_view_View_native_1setAnimating(JNIEnv *env, jobject this, jlong widget_ptr, jboolean animating)
{
	wrapper_widget_set_animating(WRAPPER_WIDGET(gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr)))), animating);
}

/* called from View.finalize(), on the FinalizerDaemon thread */
static gboolean release_wrapper(gpointer data)
{
	WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_widget_get_parent(GTK_WIDGET(data)));
	JNIEnv *env = get_jni_env();
	if (wrapper->jobj)
		_WEAK_UNREF(wrapper->jobj);
	wrapper->jobj = NULL;
	g_object_unref(wrapper);
	return G_SOURCE_REMOVE;
}

/* called from the finalizer: the view is gone, so drop its weak reference on the main thread along
 * with the unref, instead of only once GTK lets go of the widget (a parent may keep it for long); the widget
 * tree is read on the main thread only, the wrapper keeps the widget until then */
JNIEXPORT void JNICALL Java_android_view_View_native_1destructor(JNIEnv *env, jobject this, jlong widget_ptr)
{
	g_idle_add(release_wrapper, _PTR(widget_ptr));
}

#define MEASURE_SPEC_UNSPECIFIED ((int)(0u << 30))
#define MEASURE_SPEC_EXACTLY     ((int)(1u << 30))
#define MEASURE_SPEC_AT_MOST     ((int)(2u << 30)) /* unsigned: no shift into the sign bit */
#define MEASURE_SPEC_MASK        ((int)(0x3u << 30))

JNIEXPORT void JNICALL Java_android_view_View_native_1measure(JNIEnv *env, jobject this, jlong widget_ptr, jint width_spec, jint height_spec)
{
	int width = -1;
	int height = -1;
	GtkWidget *widget = gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr)));
	int width_spec_size = width_spec & ~MEASURE_SPEC_MASK;
	int height_spec_size = height_spec & ~MEASURE_SPEC_MASK;
	int width_spec_mode = width_spec & MEASURE_SPEC_MASK;
	int height_spec_mode = height_spec & MEASURE_SPEC_MASK;
	GtkSizeRequestMode request_mode;

	if (width_spec_mode == MEASURE_SPEC_EXACTLY) {
		width = width_spec_size;
		request_mode = GTK_SIZE_REQUEST_HEIGHT_FOR_WIDTH;
	}
	if (height_spec_mode == MEASURE_SPEC_EXACTLY) {
		height = height_spec_size;
		request_mode = GTK_SIZE_REQUEST_WIDTH_FOR_HEIGHT;
	}
	if (width == -1 && height == -1)
		request_mode = gtk_widget_get_request_mode(widget);
	if (width == -1 && request_mode == GTK_SIZE_REQUEST_HEIGHT_FOR_WIDTH) {
		gtk_widget_measure(widget, GTK_ORIENTATION_HORIZONTAL, height, NULL, &width, NULL, NULL);
		if (width_spec_mode == MEASURE_SPEC_AT_MOST && width > width_spec_size)
			width = width_spec_size;
	}
	if (height == -1) {
		gtk_widget_measure(widget, GTK_ORIENTATION_VERTICAL, width, NULL, &height, NULL, NULL);
		if (height_spec_mode == MEASURE_SPEC_AT_MOST && height > height_spec_size)
			height = height_spec_size;
	}
	if (width == -1) {
		gtk_widget_measure(widget, GTK_ORIENTATION_HORIZONTAL, height, NULL, &width, NULL, NULL);
		if (width_spec_mode == MEASURE_SPEC_AT_MOST && width > width_spec_size)
			width = width_spec_size;
	}

	J__View__setMeasuredDimension(env, this, width, height);
}

JNIEXPORT void JNICALL Java_android_view_View_native_1layout(JNIEnv *env, jobject this, jlong widget_ptr, jint l, jint t, jint r, jint b)
{
	GtkWidget *widget = gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr)));

	GtkAllocation allocation = {
		.x = l,
		.y = t,
	};
	int width = r - l;
	int height = b - t;
	WrapperWidget *wrapper = WRAPPER_WIDGET(widget);
	wrapper->laid_out = TRUE;
	if (wrapper->real_width != width || wrapper->real_height != height) {
		wrapper->real_width = width;
		wrapper->real_height = height;
		if (!wrapper->needs_allocation)
			gtk_widget_queue_allocate(widget);
	}
	if (wrapper->needs_allocation) {
		allocation.width = width;
		allocation.height = height;
	}

	if (wrapper->jobj) {
		allocation.x += _GET_FLOAT_FIELD(wrapper->jobj, "translationX");
		allocation.y += _GET_FLOAT_FIELD(wrapper->jobj, "translationY");
	}

	/* scale and rotation about the pivot like AOSP's RenderNode (View.getMatrix()); GTK draws and
	 * picks the widget through this transform */
	GskTransform *transform = gsk_transform_translate(NULL, &GRAPHENE_POINT_INIT(allocation.x, allocation.y));
	/* a matrix without inverse (scale 0) draws nothing, but AOSP hit-tests the view as if it had no matrix
	 * (View.getInverseMatrix() falls back to the identity); GTK would invert it to NaN and pick the view anywhere */
	gboolean was_singular = wrapper->singular_matrix;
	wrapper->singular_matrix = wrapper->jobj && _GET_BOOL_FIELD(wrapper->jobj, "hasTransform") && (atl_view_scale(_GET_FLOAT_FIELD(wrapper->jobj, "scaleX")) == 0 || atl_view_scale(_GET_FLOAT_FIELD(wrapper->jobj, "scaleY")) == 0);
	/* GTK keeps what a widget drew when only its transform changes; for a view that was scaled to nothing that is nothing */
	if (wrapper->singular_matrix != was_singular)
		gtk_widget_queue_draw(widget);
	if (wrapper->singular_matrix) {
		gsk_transform_unref(transform);
		transform = gsk_transform_translate(NULL, &GRAPHENE_POINT_INIT(l, t));
	} else if (wrapper->jobj && (_GET_FLOAT_FIELD(wrapper->jobj, "rotationX") != 0 || _GET_FLOAT_FIELD(wrapper->jobj, "rotationY") != 0)) {
		/* a rotation about X or Y: the matrix of View.getMatrix(), projected by RenderNode's camera, which
		 * holds the translation already */
		jobject matrix = J__View__getMatrix(env, wrapper->jobj);
		gsk_transform_unref(transform);
		transform = gsk_transform_translate(NULL, &GRAPHENE_POINT_INIT(l, t));
		transform = atl_transform_matrix(transform, _PTR(_GET_LONG_FIELD(matrix, "native_instance")), width / 2.f, height / 2.f);
		(*env)->DeleteLocalRef(env, matrix);
	} else if (wrapper->jobj && _GET_BOOL_FIELD(wrapper->jobj, "hasTransform")) {
		graphene_point_t pivot = GRAPHENE_POINT_INIT(width / 2.f, height / 2.f);
		if (_GET_BOOL_FIELD(wrapper->jobj, "pivotExplicit"))
			pivot = GRAPHENE_POINT_INIT(_GET_FLOAT_FIELD(wrapper->jobj, "pivotX"), _GET_FLOAT_FIELD(wrapper->jobj, "pivotY"));
		transform = gsk_transform_translate(transform, &pivot);
		transform = gsk_transform_rotate(transform, atl_angle(_GET_FLOAT_FIELD(wrapper->jobj, "rotation")));
		transform = gsk_transform_scale(transform, atl_view_scale(_GET_FLOAT_FIELD(wrapper->jobj, "scaleX")), atl_view_scale(_GET_FLOAT_FIELD(wrapper->jobj, "scaleY")));
		transform = gsk_transform_translate(transform, &GRAPHENE_POINT_INIT(-pivot.x, -pivot.y));
	}
	/* View.setAnimationMatrix(): AOSP's RenderNodeDrawable::setViewProperties() concats it after left/top and
	 * before the view's own transform; the transform above starts with translate(l, t) */
	jobject animation_matrix = wrapper->jobj ? _GET_OBJ_FIELD(wrapper->jobj, "animationMatrix", "Landroid/graphics/Matrix;") : NULL;
	if (animation_matrix) {
		GskTransform *outer = gsk_transform_translate(NULL, &GRAPHENE_POINT_INIT(l, t));
		outer = atl_transform_matrix(outer, _PTR(_GET_LONG_FIELD(animation_matrix, "native_instance")), width / 2.f, height / 2.f);
		outer = gsk_transform_translate(outer, &GRAPHENE_POINT_INIT(-l, -t));
		outer = gsk_transform_transform(outer, transform);
		gsk_transform_unref(transform);
		transform = outer;
		(*env)->DeleteLocalRef(env, animation_matrix);
	}
	gtk_widget_allocate(widget, allocation.width, allocation.height, -1, transform);
}

JNIEXPORT void JNICALL Java_android_view_View_native_1requestLayout(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));

	atl_safe_gtk_widget_queue_resize(widget);
	display_page_changed(widget);
}

/* we kinda need per-widget css */
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wdeprecated-declarations"
JNIEXPORT void JNICALL Java_android_view_View_native_1setBackgroundColor(JNIEnv *env, jobject this, jlong widget_ptr, jint color)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_widget_get_parent(widget));
	if (wrapper->have_custom_draw_method || wrapper->have_custom_computeScroll) {
		/* View.draw() draws the background before onDraw(); as CSS background of the inner widget, the color
		 * would come with dispatchDraw() and cover what onDraw() drew (MJ PDF: PDFView, a RelativeLayout), and
		 * scroll with the content (ScrollView) */
		jobject background = _GET_OBJ_FIELD(this, "background", "Landroid/graphics/drawable/Drawable;");
		Java_android_view_View_native_1setBackgroundDrawable(env, this, widget_ptr, background ? _GET_LONG_FIELD(background, "paintable") : 0);
		return;
	}
	wrapper_widget_set_background(wrapper, NULL);

	char *css = g_strdup_printf("background-image: none; background-color: #%06x%02x;", color & 0xFFFFFF, (color >> 24) & 0xFF);
	atl_widget_set_css(widget, "atl-css-background", css);
	g_free(css);
	if (((color >> 24) & 0xFF) != 0)
		widget_set_needs_allocation(widget);
}

JNIEXPORT void JNICALL Java_android_view_View_native_1setShadow(JNIEnv *env, jobject this, jlong widget_ptr, jint left, jint top, jint right, jint bottom, jfloat radius, jfloat z, jfloat alpha,
                                                               jfloat ambient_alpha, jfloat spot_alpha, jfloat light_y, jfloat light_z, jfloat light_radius, jlong path_ptr)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_widget_get_parent(widget));
	wrapper->light_y = light_y;
	wrapper->light_z = light_z;
	wrapper->light_radius = light_radius;
	wrapper->ambient_shadow_alpha = ambient_alpha;
	wrapper->spot_shadow_alpha = spot_alpha;
	wrapper_widget_set_shadow(wrapper, &GRAPHENE_RECT_INIT(left, top, right - left, bottom - top), radius, _PTR(path_ptr), z, alpha);
}

JNIEXPORT void JNICALL Java_android_view_View_native_1setRenderEffect(JNIEnv *env, jobject this, jlong widget_ptr, jfloat sigma, jfloat offset_x, jfloat offset_y)
{
	WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr))));
	wrapper->effect_sigma = sigma;
	wrapper->effect_offset = GRAPHENE_POINT_INIT(offset_x, offset_y);
	gtk_widget_queue_draw(GTK_WIDGET(wrapper));
}

JNIEXPORT void JNICALL Java_android_view_View_native_1setFadingEdges(JNIEnv *env, jobject this, jlong widget_ptr, jboolean enabled)
{
	WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr))));
	wrapper->fades_edges = enabled;
	gtk_widget_queue_draw(GTK_WIDGET(wrapper));
}

JNIEXPORT void JNICALL Java_android_view_View_native_1setClipBounds(JNIEnv *env, jobject this, jlong widget_ptr, jboolean enabled, jint left, jint top, jint right, jint bottom)
{
	WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr))));
	wrapper->has_clip_bounds = enabled;
	wrapper->clip_bounds = GRAPHENE_RECT_INIT(left, top, right - left, bottom - top);
	gtk_widget_queue_draw(GTK_WIDGET(wrapper));
}

JNIEXPORT void JNICALL Java_android_view_View_native_1setOutlineClip(JNIEnv *env, jobject this, jlong widget_ptr, jboolean enabled, jint left, jint top, jint right, jint bottom, jfloat radius, jlong path_ptr)
{
	WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr))));
	wrapper_widget_set_outline_clip(wrapper, enabled, &GRAPHENE_RECT_INIT(left, top, right - left, bottom - top), radius, _PTR(path_ptr));
}

JNIEXPORT void JNICALL Java_android_view_View_native_1setBackgroundDrawable(JNIEnv *env, jobject this, jlong widget_ptr, jlong paintable_ptr)
{
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}

	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	GdkPaintable *paintable = GDK_PAINTABLE(_PTR(paintable_ptr));
	wrapper_widget_set_background(WRAPPER_WIDGET(gtk_widget_get_parent(widget)), paintable);
	atl_widget_set_css(widget, "atl-css-background", "background-image: none; background-color: #00000000;");
	if (paintable)
		widget_set_needs_allocation(widget);
}
#pragma GCC diagnostic pop

JNIEXPORT jboolean JNICALL Java_android_view_View_native_1getGlobalVisibleRect(JNIEnv *env, jobject this, jlong widget_ptr, jobject rect)
{
	GtkWidget *widget = gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr)));
	/* the size of the view as laid out (AOSP: mRight - mLeft, mBottom - mTop); the GTK size of a native
	 * widget is its content box without the CSS padding the view's padding becomes */
	graphene_point_t start, end;
	if (!atl_compute_point_in_window(widget, &GRAPHENE_POINT_INIT(0, 0), &start) ||
	    !atl_compute_point_in_window(widget, &GRAPHENE_POINT_INIT(_GET_INT_FIELD(this, "right") - _GET_INT_FIELD(this, "left"),
	                                                              _GET_INT_FIELD(this, "bottom") - _GET_INT_FIELD(this, "top")), &end))
		return false;
	double x = 0, y = 0;
	atl_surface_to_screen(GTK_NATIVE(gtk_widget_get_root(widget)), &x, &y);
	_SET_INT_FIELD(rect, "left", start.x + x);
	_SET_INT_FIELD(rect, "top", start.y + y);
	_SET_INT_FIELD(rect, "right", end.x + x);
	_SET_INT_FIELD(rect, "bottom", end.y + y);
	return true;
}

static void on_long_click(GtkGestureLongPress *gesture, double x, double y, gpointer user_data)
{
	JNIEnv *env = get_jni_env();
	GtkWidget *widget = gtk_event_controller_get_widget(GTK_EVENT_CONTROLLER(gesture));
	/* the gesture of an EditText is on the text widget inside of it */
	WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_widget_get_ancestor(widget, wrapper_widget_get_type()));
	graphene_point_t point;
	if (gtk_widget_compute_point(widget, wrapper->child, &GRAPHENE_POINT_INIT(x, y), &point)) {
		x = point.x;
		y = point.y;
	}

	J__InputTrace__userTouch(env, wrapper->jobj, 1);
	bool ret = J__View__performLongClick(env, wrapper->jobj, x, y);

	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}

	if (ret)
		gtk_gesture_set_state(GTK_GESTURE(gesture), GTK_EVENT_SEQUENCE_CLAIMED);
	/* AOSP: the rest of a touch whose long press selected (Editor) belongs to the selection. A GtkText would go on
	 * with its drag from the press and move the selection's end to the pointer: its drag gesture stops here */
	if (ret && (GTK_IS_TEXT(widget) || GTK_IS_TEXT_VIEW(widget))) {
		GListModel *controllers = gtk_widget_observe_controllers(widget);
		for (guint i = 0; i < g_list_model_get_n_items(controllers); i++) {
			GtkEventController *other = g_list_model_get_item(controllers, i);
			if (GTK_IS_GESTURE_DRAG(other))
				gtk_event_controller_reset(other);
			g_object_unref(other);
		}
		g_object_unref(controllers);
	}
}

static void on_long_click_update(GtkGesture *gesture, GdkEventSequence *sequence, gpointer user_data)
{
	GdkEvent *event = gtk_gesture_get_last_event(gesture, sequence);
	if (event == canceled_event) {
		gtk_event_controller_reset(GTK_EVENT_CONTROLLER(gesture));
	}
}

JNIEXPORT void JNICALL Java_android_view_View_nativeSetOnLongClickListener(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *widget = atl_edit_inner(GTK_WIDGET(_PTR(widget_ptr)));
	GtkEventController *old_controller = g_object_get_data(G_OBJECT(widget), "on_long_click_listener");
	if (old_controller)
		return;

	GtkEventController *controller = GTK_EVENT_CONTROLLER(gtk_gesture_long_press_new());

	g_signal_connect(controller, "pressed", G_CALLBACK(on_long_click), NULL);
	g_signal_connect(controller, "update", G_CALLBACK(on_long_click_update), NULL);
	gtk_widget_add_controller(widget, controller);
	/* an EditText's GtkText claims the press with its click gesture (cursor, selection), which denies the
	 * sequence to the other gestures of the widget: grouped with it, the long press sees the press as well */
	if (GTK_IS_TEXT(widget) || GTK_IS_TEXT_VIEW(widget)) {
		GListModel *controllers = gtk_widget_observe_controllers(widget);
		for (guint i = 0; i < g_list_model_get_n_items(controllers); i++) {
			GtkEventController *other = g_list_model_get_item(controllers, i);
			if (GTK_IS_GESTURE_CLICK(other))
				gtk_gesture_group(GTK_GESTURE(other), GTK_GESTURE(controller));
			g_object_unref(other);
		}
		g_object_unref(controllers);
	}
	g_object_set_data(G_OBJECT(widget), "on_long_click_listener", controller);
}

JNIEXPORT jboolean JNICALL Java_android_view_View_native_1getMatrix(JNIEnv *env, jobject this, jlong widget_ptr, jlong matrix_ptr)
{
	GtkWidget *widget = gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr)));
	return gtk_widget_compute_transform(gtk_widget_get_parent(widget), widget, _PTR(matrix_ptr));
}

JNIEXPORT void JNICALL Java_android_view_View_native_1queueAllocate(JNIEnv *env, jobject this, jlong widget_ptr)
{
	atl_safe_gtk_widget_queue_allocate(GTK_WIDGET(_PTR(widget_ptr)));
}

/* The wrapper of a view that is being drawn, or NULL: an app's render thread may still draw a view into its own canvas
 * while the activity goes away and the widgets with it. */
WrapperWidget *view_drawn_wrapper(jlong widget_ptr)
{
	GtkWidget *widget = _PTR(widget_ptr);
	GtkWidget *wrapper = widget ? gtk_widget_get_parent(widget) : NULL;
	return wrapper ? WRAPPER_WIDGET(wrapper) : NULL;
}

JNIEXPORT void JNICALL Java_android_view_View_native_1drawBackground(JNIEnv *env, jobject this, jlong widget_ptr, jlong snapshot_ptr)
{
	WrapperWidget *wrapper = view_drawn_wrapper(widget_ptr);
	GdkSnapshot *snapshot = GDK_SNAPSHOT(_PTR(snapshot_ptr));
	if (wrapper && wrapper->background)
		gtk_widget_snapshot_child(&wrapper->parent_instance, wrapper->background, snapshot);
}

JNIEXPORT void JNICALL Java_android_view_View_native_1drawContent(JNIEnv *env, jobject this, jlong widget_ptr, jlong snapshot_ptr)
{
	WrapperWidget *wrapper = view_drawn_wrapper(widget_ptr);
	GdkSnapshot *snapshot = GDK_SNAPSHOT(_PTR(snapshot_ptr));
	if (wrapper)
		gtk_widget_snapshot_child(&wrapper->parent_instance, wrapper->child, snapshot);
}

JNIEXPORT void JNICALL Java_android_view_View_nativeSetFullscreen(JNIEnv *env, jobject this, jlong widget_ptr, jboolean fullscreen)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	GtkWindow *window = GTK_WINDOW(gtk_widget_get_native(widget));
	if (!window) // not attached to a window
		return;
	if (fullscreen) {
		if (gtk_window_is_maximized(window)) {
			gtk_window_fullscreen(window);
			g_object_set_data(G_OBJECT(window), "atl-fullscreen-by-flags", GINT_TO_POINTER(1));
			// Android apps expect the fullscreen to happen immediately, so we need to mock the fullscreened window size
			if (ATL_IS_ANDROID_LAYOUT(gtk_widget_get_layout_manager(widget))) {
				AndroidLayout *layout = ATL_ANDROID_LAYOUT(gtk_widget_get_layout_manager(widget));
				GdkSurface *surface = gtk_native_get_surface(GTK_NATIVE(window));
				GdkDisplay *display = gdk_surface_get_display(surface);
				GdkMonitor *monitor = gdk_display_get_monitor_at_surface(display, surface);
				GdkRectangle geometry;
				gdk_monitor_get_geometry(monitor, &geometry);
				// check if fullscreen is slightly larger than the window, if so, we can safely mock the new size
				if (layout->real_width <= geometry.width && layout->real_width > geometry.width - 200 && layout->real_height <= geometry.height && layout->real_height > geometry.height - 200) {
					layout->real_width = geometry.width;
					layout->real_height = geometry.height;
					_SET_INT_FIELD(this, "right", geometry.width);
					_SET_INT_FIELD(this, "bottom", geometry.height);
				}
			}
		} else {
			printf("blocking fullscreen request, because window is not maximized\n");
		}
	} else if (g_object_get_data(G_OBJECT(window), "atl-fullscreen-by-flags") && !getenv("ATL_FORCE_FULLSCREEN")) {
		/* like ViewRootImpl.controlInsetsForCompatibility(): the bars come back only when the flags hid them
		 * (mTypesHiddenByFlags), so a window that the flags did not make fullscreen is left alone */
		g_object_set_data(G_OBJECT(window), "atl-fullscreen-by-flags", NULL);
		gtk_window_unfullscreen(window);
	}
}

JNIEXPORT void JNICALL Java_android_view_View_native_1setAccessibleName(JNIEnv *env, jobject this, jlong widget_ptr, jstring name_jstr, jboolean button, jboolean picture)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	/* the role can only be chosen before GTK makes the object that the screen reader sees; GTK's own widgets have theirs */
	if ((button || picture) && !gtk_widget_get_realized(widget) && gtk_accessible_get_accessible_role(GTK_ACCESSIBLE(widget)) == GTK_ACCESSIBLE_ROLE_GENERIC)
		g_object_set(widget, "accessible-role", button ? GTK_ACCESSIBLE_ROLE_BUTTON : GTK_ACCESSIBLE_ROLE_IMG, NULL);
	const char *name = (*env)->GetStringUTFChars(env, name_jstr, NULL);
	gtk_accessible_update_property(GTK_ACCESSIBLE(widget), GTK_ACCESSIBLE_PROPERTY_LABEL, name, -1);
	(*env)->ReleaseStringUTFChars(env, name_jstr, name);
}

JNIEXPORT void JNICALL Java_android_view_View_native_1setTooltipText(JNIEnv *env, jobject this, jlong widget_ptr, jstring tooltip_jstr)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	const char *tooltip = tooltip_jstr ? (*env)->GetStringUTFChars(env, tooltip_jstr, NULL) : NULL;
	gtk_widget_set_tooltip_text(widget, tooltip);
	if (tooltip_jstr)
		(*env)->ReleaseStringUTFChars(env, tooltip_jstr, tooltip);
}

JNIEXPORT void JNICALL Java_android_view_View_native_1addClass(JNIEnv *env, jobject this, jlong widget_ptr, jstring class_name_jstr)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));

	const char *class_name = (*env)->GetStringUTFChars(env, class_name_jstr, NULL);
	gtk_widget_add_css_class(widget, class_name);

	(*env)->ReleaseStringUTFChars(env, class_name_jstr, class_name);
}

JNIEXPORT void JNICALL Java_android_view_View_native_1removeClass(JNIEnv *env, jobject this, jlong widget_ptr, jstring class_name_jstr)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));

	const char *class_name = (*env)->GetStringUTFChars(env, class_name_jstr, NULL);
	gtk_widget_remove_css_class(widget, class_name);

	(*env)->ReleaseStringUTFChars(env, class_name_jstr, class_name);
}

JNIEXPORT void JNICALL Java_android_view_View_native_1addClasses(JNIEnv *env, jobject this, jlong widget_ptr, jobjectArray class_names_jarray)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));

	int length = (*env)->GetArrayLength(env, class_names_jarray);

	for (int i = 0; i < length; i++) {
		jstring class_name_jstr = (jstring)((*env)->GetObjectArrayElement(env, class_names_jarray, i));

		const char *class_name = (*env)->GetStringUTFChars(env, class_name_jstr, NULL);
		gtk_widget_add_css_class(widget, class_name);

		(*env)->ReleaseStringUTFChars(env, class_name_jstr, class_name);
	}
}

JNIEXPORT void JNICALL Java_android_view_View_native_1removeClasses(JNIEnv *env, jobject this, jlong widget_ptr, jobjectArray class_names_jarray)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));

	int length = (*env)->GetArrayLength(env, class_names_jarray);

	for (int i = 0; i < length; i++) {
		jstring class_name_jstr = (jstring)((*env)->GetObjectArrayElement(env, class_names_jarray, i));

		const char *class_name = (*env)->GetStringUTFChars(env, class_name_jstr, NULL);
		gtk_widget_remove_css_class(widget, class_name);

		(*env)->ReleaseStringUTFChars(env, class_name_jstr, class_name);
	}
}

/* Widgets that take the focus themselves (buttons, entries) are left alone, and so is a wrapper
 * that is focusable because the view handles keys itself. */
/* A view the app makes not focusable (android:focusable="false", like the switch in a preference
 * row, whose row takes the focus) is skipped by Tab also when GTK's widget takes the focus itself. */
JNIEXPORT void JNICALL Java_android_view_View_native_1setNativeFocusable(JNIEnv *env, jobject this, jlong widget_ptr, jboolean focusable)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	static jclass view_group_class = NULL;
	if (!view_group_class)
		view_group_class = (*env)->NewGlobalRef(env, (*env)->FindClass(env, "android/view/ViewGroup"));

	/* AOSP: a ViewGroup that is not focusable leaves its descendants focusable (only FOCUS_BLOCK_DESCENDANTS
	 * blocks them, see ViewGroup native_setBlockDescendantsFocus()); only the group's own widget (the
	 * GtkScrolledWindow of a ScrollView) leaves the focus chain. A group around Chromium's url bar is one. */
	if ((*env)->IsInstanceOf(env, this, view_group_class)) {
		gboolean ours_self = GPOINTER_TO_INT(g_object_get_data(G_OBJECT(widget), "atl-not-focusable-self"));
		if (!focusable && !ours_self && gtk_widget_get_focusable(widget)) {
			gtk_widget_set_focusable(widget, FALSE);
			g_object_set_data(G_OBJECT(widget), "atl-not-focusable-self", GINT_TO_POINTER(1));
		} else if (focusable && ours_self) {
			gtk_widget_set_focusable(widget, TRUE);
			g_object_set_data(G_OBJECT(widget), "atl-not-focusable-self", NULL);
		}
		/* the wrapper of a group that handles keys itself takes the focus as well (see
		 * wrapper_widget_set_jobject()): Tab stopped at the text of a message box, whose ScrollView is
		 * not focusable, and Enter did not press its button */
		GtkWidget *wrapper = gtk_widget_get_parent(widget);
		if (WRAPPER_IS_WIDGET(wrapper) && !g_object_get_data(G_OBJECT(wrapper), "keyboard-focusable")) {
			gboolean ours_wrapper = GPOINTER_TO_INT(g_object_get_data(G_OBJECT(wrapper), "atl-not-focusable-self"));
			if (!focusable && !ours_wrapper && gtk_widget_get_focusable(wrapper)) {
				gtk_widget_set_focusable(wrapper, FALSE);
				g_object_set_data(G_OBJECT(wrapper), "atl-not-focusable-self", GINT_TO_POINTER(1));
			} else if (focusable && ours_wrapper) {
				gtk_widget_set_focusable(wrapper, TRUE);
				g_object_set_data(G_OBJECT(wrapper), "atl-not-focusable-self", NULL);
			}
		}
		return;
	}

	gboolean ours = GPOINTER_TO_INT(g_object_get_data(G_OBJECT(widget), "atl-not-focusable"));
	/* can-focus covers the widget and its descendants (GtkSwitch inside the box of a Switch) */
	if (!focusable && !ours && gtk_widget_get_can_focus(widget)) {
		gtk_widget_set_can_focus(widget, FALSE);
		g_object_set_data(G_OBJECT(widget), "atl-not-focusable", GINT_TO_POINTER(1));
	} else if (focusable && ours) {
		gtk_widget_set_can_focus(widget, !g_object_get_data(G_OBJECT(widget), "atl-block-descendants"));
		g_object_set_data(G_OBJECT(widget), "atl-not-focusable", NULL);
	}
}

JNIEXPORT void JNICALL Java_android_view_View_native_1setKeyboardFocusable(JNIEnv *env, jobject this, jlong widget_ptr, jboolean focusable)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	GtkWidget *wrapper = gtk_widget_get_parent(widget);
	gboolean ours = GPOINTER_TO_INT(g_object_get_data(G_OBJECT(wrapper), "keyboard-focusable"));

	if (!WRAPPER_IS_WIDGET(wrapper) || gtk_widget_get_focusable(widget) || (gtk_widget_get_focusable(wrapper) && !ours))
		return;
	/* the keys go to View.dispatchKeyEvent(): Enter and Space press and click a clickable view (View.onKeyDown/onKeyUp) */
	if (focusable)
		wrapper_widget_add_key_controller(WRAPPER_WIDGET(wrapper), TRUE);
	gtk_widget_set_focusable(wrapper, focusable);
	gtk_widget_set_focus_on_click(wrapper, FALSE);
	g_object_set_data(G_OBJECT(wrapper), "keyboard-focusable", GINT_TO_POINTER(focusable));
}

JNIEXPORT void JNICALL Java_android_view_View_nativeSetOnKeyListener(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *wrapper = gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr)));
	if (WRAPPER_IS_WIDGET(wrapper))
		wrapper_widget_add_key_controller(WRAPPER_WIDGET(wrapper), FALSE);
}

/* AOSP keeps the focus of a view that is not in a window yet (View.handleFocusGainInternal() without a parent;
 * ViewGroup.addViewInner() passes it on to the new parents): libGDX's AndroidInput requests the focus for its
 * view before setContentView(), and the view gets the keys and joystick events from then on. GTK can only focus
 * a widget that is in a window, so the last such request waits until its widget is mapped. */
static GtkWidget *pending_focus = NULL;

static void on_pending_focus_map(GtkWidget *widget, gpointer user_data)
{
	g_signal_handlers_disconnect_by_func(widget, on_pending_focus_map, user_data);
	if (pending_focus != widget)
		return;
	g_clear_weak_pointer(&pending_focus);
	gtk_widget_grab_focus(widget);
}

JNIEXPORT jboolean JNICALL Java_android_view_View_nativeRequestFocus(JNIEnv *env, jobject this, jlong widget_ptr, jint direction)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	GtkWidget *wrapper = gtk_widget_get_parent(widget);
	GtkWidget *target = gtk_widget_get_focusable(widget) ? widget : wrapper;
	if (pending_focus) {
		g_signal_handlers_disconnect_by_func(pending_focus, on_pending_focus_map, NULL);
		g_clear_weak_pointer(&pending_focus);
	}
	if (!gtk_widget_get_root(target)) {
		g_set_weak_pointer(&pending_focus, target);
		g_signal_connect(target, "map", G_CALLBACK(on_pending_focus_map), NULL);
		return TRUE;
	}
	if (activity_pages_focus_later(target))
		return TRUE;
	return gtk_widget_grab_focus(target);
}

JNIEXPORT jboolean JNICALL Java_android_view_View_nativeIsFocused(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	GtkWidget *wrapper = gtk_widget_get_parent(widget);
	return gtk_widget_has_focus(atl_edit_inner(widget)) || gtk_widget_has_focus(wrapper);
}

/* View.clearFocus(): the window has no focus widget then (the focus-out reaches the view as for any other loss) */
JNIEXPORT void JNICALL Java_android_view_View_nativeClearFocus(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	GtkRoot *root = gtk_widget_get_root(widget);
	if (pending_focus && (pending_focus == widget || pending_focus == gtk_widget_get_parent(widget))) {
		g_signal_handlers_disconnect_by_func(pending_focus, on_pending_focus_map, NULL);
		g_clear_weak_pointer(&pending_focus);
	}
	if (root)
		gtk_root_set_focus(root, NULL);
}

/* the GTK focus is in the view's widget tree: the view itself, an internal GTK child or (for a
 * ViewGroup) a descendant view */
JNIEXPORT jboolean JNICALL Java_android_view_View_nativeHasFocus(JNIEnv *env, jclass class, jlong widget_ptr)
{
	GtkWidget *wrapper = gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr)));
	return wrapper && (gtk_widget_get_state_flags(wrapper) & (GTK_STATE_FLAG_FOCUSED | GTK_STATE_FLAG_FOCUS_WITHIN));
}

JNIEXPORT void JNICALL Java_android_view_View_native_1keep_1screen_1on(JNIEnv *env, jobject this, jlong widget_ptr, jboolean enable)
{
	GtkApplication *application = GTK_APPLICATION(g_application_get_default());
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	guint cookie = GPOINTER_TO_INT(g_object_get_data(G_OBJECT(widget), "keep-screen-on-cookie"));
	if (cookie && !enable) {
		gtk_application_uninhibit(application, cookie);
		g_object_set_data(G_OBJECT(widget), "keep-screen-on-cookie", NULL);
	} else if (!cookie && enable) {
		GtkWindow *window = GTK_WINDOW(gtk_widget_get_native(widget));
		GtkApplicationInhibitFlags flags = GTK_APPLICATION_INHIBIT_SUSPEND | GTK_APPLICATION_INHIBIT_IDLE;
		cookie = gtk_application_inhibit(application, window, flags, "keep-screen-on");
		g_object_set_data(G_OBJECT(widget), "keep-screen-on-cookie", GINT_TO_POINTER(cookie));
	}
}

JNIEXPORT jboolean JNICALL Java_android_view_View_nativeIsAttachedToWindow(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	return currently_unmapping == widget || gtk_widget_get_root(widget);
}

JNIEXPORT jobject JNICALL Java_android_view_View_native_1get_1window(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *widget = GTK_WIDGET(_PTR(widget_ptr));
	GtkRoot *root = gtk_widget_get_root(widget);
	if (!root && widget == currently_unmapping) // in onDetachedFromWindow()
		root = currently_unmapping_root;
	return root ? g_object_get_data(G_OBJECT(root), "jobject") : NULL;
}

extern GtkWindow *window;

/* View.isInTouchMode(): a press of the pointer enters touch mode, which hides the focus; Tab leaves it
 * (util.c, on_pointer_event() and on_move_focus(); AOSP ViewRootImpl.ensureTouchMode()) */
JNIEXPORT jboolean JNICALL Java_android_view_View_nativeIsInTouchMode(JNIEnv *env, jclass class, jlong widget_ptr)
{
	GtkRoot *root = gtk_widget_get_root(GTK_WIDGET(_PTR(widget_ptr)));
	return !GTK_IS_WINDOW(root) || !gtk_window_get_focus_visible(GTK_WINDOW(root));
}

JNIEXPORT void JNICALL Java_android_view_View_native_1getWindowVisibleDisplayFrame(JNIEnv *env, jobject this, jobject rect)
{
	int width;
	int height;
	GtkWidget *content = atl_window_content(window);
	width = content ? gtk_widget_get_width(content) : 0;
	height = content ? gtk_widget_get_height(content) : 0;
	if (width <= 0 || height <= 0) // not laid out yet
		gtk_window_get_default_size(window, &width, &height);
	_SET_INT_FIELD(rect, "left", 0);
	_SET_INT_FIELD(rect, "top", 0);
	_SET_INT_FIELD(rect, "right", width);
	_SET_INT_FIELD(rect, "bottom", height);
}

JNIEXPORT jboolean JNICALL Java_android_view_View_native_1gtkEventPropagation(JNIEnv *env, jobject this)
{
	propagation_handed_over = GTK_WIDGET(_PTR(_GET_LONG_FIELD(this, "widget")));
	synthetic_propagation_failed = GINT_TO_POINTER(1);
	return true;
}

/* whether GTK delivers the event the Java dispatch is handling to this view's widget: GTK gives it only to the
 * widget it picked under the pointer and to that widget's ancestors, so a native widget lying below another view
 * (a full-size overlay that the Java dispatch passed because it did not consume the touch) does not get it. Neither does
 * the GtkText of an EditText get a touch on the padding around it */
JNIEXPORT jboolean JNICALL Java_android_view_View_native_1gtkEventReaches(JNIEnv *env, jobject this)
{
	GtkWidget *widget = atl_edit_inner(GTK_WIDGET(_PTR(_GET_LONG_FIELD(this, "widget"))));
	GtkNative *native = gtk_widget_get_native(widget);
	double x, y, off_x, off_y;
	if (!java_dispatch_event || !native || !gdk_event_get_position(java_dispatch_event, &x, &y))
		return true;
	gtk_native_get_surface_transform(native, &off_x, &off_y);
	GtkWidget *picked = gtk_widget_pick(GTK_WIDGET(native), x - off_x, y - off_y, GTK_PICK_DEFAULT);
	return picked && (picked == widget || gtk_widget_is_ancestor(picked, widget));
}

JNIEXPORT jboolean JNICALL Java_android_view_View_native_1gtkScrollTarget(JNIEnv *env, jobject this, jlong widget_ptr)
{
	gtk_scroll_target = GTK_WIDGET(_PTR(widget_ptr));
	propagation_handed_over = gtk_scroll_target;
	synthetic_propagation_failed = GINT_TO_POINTER(1);
	return true;
}

JNIEXPORT void JNICALL Java_android_view_View_native_1registerTouchEventPropagation(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *wrapper = gtk_widget_get_parent(GTK_WIDGET(_PTR(widget_ptr)));
	WRAPPER_WIDGET(wrapper)->custom_dispatch_touch = TRUE;
	WRAPPER_WIDGET(wrapper)->touch_root = TRUE;
	_setOnTouchListener(env, this, wrapper);
}
