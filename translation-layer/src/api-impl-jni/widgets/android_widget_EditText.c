#include <gtk/gtk.h>

#include "../defines.h"
#include "../util.h"

#include "AtlEdit.h"
#include "WrapperWidget.h"

#include "../generated_headers/android_widget_EditText.h"

/* A click that gives the text the focus: what is selected then (setSelectAllOnFocus(), or the app itself, as Chromium's
 * address bar does) stays selected, as AOSP does with Editor.mTouchFocusSelected. GTK puts the cursor where the click
 * was after it has moved the focus, so the selection is set again after the click. */
struct focus_click {
	gboolean active;
	int start, end;
};

static struct focus_click *focus_click_of(gpointer edit)
{
	return g_object_get_data(G_OBJECT(edit), "atl-focus-click");
}

static gboolean select_after_click(gpointer edit)
{
	struct focus_click *click = focus_click_of(edit);
	int start, end;
	atl_edit_get_selection(ATL_EDIT(edit), &start, &end);
	if (click->active && click->start != click->end && start == end)
		atl_edit_select(ATL_EDIT(edit), click->start, click->end);
	click->active = FALSE;
	return G_SOURCE_REMOVE;
}

static void click_pressed_cb(GtkGestureClick *gesture, int n_press, double x, double y, gpointer edit)
{
	struct focus_click *click = focus_click_of(edit);
	click->active = n_press == 1 && !gtk_widget_has_focus(atl_edit_inner(edit));
	click->start = click->end = 0;
}

static void click_released_cb(GtkGestureClick *gesture, int n_press, double x, double y, gpointer edit)
{
	if (focus_click_of(edit)->active)
		g_idle_add_full(G_PRIORITY_DEFAULT_IDLE, select_after_click, g_object_ref(edit), g_object_unref);
}

/* Like on AOSP, the EditText keeps its TextWatchers and its OnEditorActionListener; the AtlEdit only knows the
 * EditText, through the weak reference of its WrapperWidget. A global reference from the widget to a listener would
 * keep the listener's view tree alive for good: the widget is released only when the EditText is finalized, which
 * that reference prevents. */
static jobject get_edit_text(JNIEnv *env, AtlEdit *edit)
{
	return (*env)->NewLocalRef(env, WRAPPER_WIDGET(gtk_widget_get_parent(GTK_WIDGET(edit)))->jobj);
}

static void print_exception(JNIEnv *env)
{
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
}

/* InputTrace: the text the user types, whether or not the app has a TextWatcher */
static void on_changed(AtlEdit *edit, const char *text)
{
	JNIEnv *env = get_jni_env();
	jobject this = get_edit_text(env, edit);
	if (!this)
		return;
	jstring text_jstr = _JSTRING(text);
	J__EditText__sendTextChanged(env, this, text_jstr);
	print_exception(env);
	(*env)->DeleteLocalRef(env, text_jstr);
	(*env)->DeleteLocalRef(env, this);
}

/* TextView.onSelectionChanged(): the cursor or the selection moved */
static void on_selection_changed(AtlEdit *edit)
{
	JNIEnv *env = get_jni_env();
	jobject this = get_edit_text(env, edit);
	if (!this)
		return;
	J__EditText__sendSelectionChanged(env, this);
	print_exception(env);
	(*env)->DeleteLocalRef(env, this);
}

/* InputFilters: the EditText filters what is about to be inserted */
static char *on_filter(AtlEdit *edit, const char *text, int length, int position)
{
	JNIEnv *env = get_jni_env();
	jobject this = get_edit_text(env, edit);
	if (!this)
		return NULL;
	char *result = NULL;
	char *source = length < 0 ? g_strdup(text) : g_strndup(text, length);
	jstring source_jstr = _JSTRING(source);
	g_free(source);
	jstring filtered = J__EditText__filterInsertion(env, this, source_jstr, position);
	print_exception(env);
	if (filtered) {
		const char *str = (*env)->GetStringUTFChars(env, filtered, NULL);
		result = g_strdup(str);
		(*env)->ReleaseStringUTFChars(env, filtered, str);
		(*env)->DeleteLocalRef(env, filtered);
	}
	(*env)->DeleteLocalRef(env, source_jstr);
	(*env)->DeleteLocalRef(env, this);
	return result;
}

/* GTK's text widgets take Enter (unless the input method took it). On AOSP a hardware Enter goes down and up through
 * View.dispatchKeyEvent() of the focused EditText: the OnKeyListener, then TextView.onKeyDown() and onKeyUp(), which
 * run the editor action or type the line break (EditText.sendEnterKey()) */
static void on_enter(AtlEdit *edit)
{
	JNIEnv *env = get_jni_env();
	jobject this = get_edit_text(env, edit);
	if (!this)
		return;
	GdkDevice *keyboard = gdk_seat_get_keyboard(gdk_display_get_default_seat(gtk_widget_get_display(GTK_WIDGET(edit))));
	/* the release of Enter still comes to a wrapper's key controller: it has been sent already */
	atl_enter_was_sent();
	J__EditText__sendEnterKey(env, this, keyboard ? atl_android_meta_state(gdk_device_get_modifier_state(keyboard)) : 0);
	print_exception(env);
	(*env)->DeleteLocalRef(env, this);
}

static const struct atl_edit_callbacks callbacks = {
	.changed = on_changed,
	.selection_changed = on_selection_changed,
	.filter = on_filter,
	.enter = on_enter,
};

JNIEXPORT jlong JNICALL Java_android_widget_EditText_native_1constructor(JNIEnv *env, jobject this, jobject context, jobject attrs)
{
	GtkWidget *wrapper = g_object_ref_sink(wrapper_widget_new());
	GtkWidget *edit = atl_edit_new(&callbacks);
	wrapper_widget_set_child(WRAPPER_WIDGET(wrapper), edit);
	wrapper_widget_set_jobject(WRAPPER_WIDGET(wrapper), env, this);
	g_object_set_data_full(G_OBJECT(edit), "atl-focus-click", g_new0(struct focus_click, 1), g_free);
	GtkGesture *click = gtk_gesture_click_new();
	gtk_event_controller_set_propagation_phase(GTK_EVENT_CONTROLLER(click), GTK_PHASE_CAPTURE);
	g_signal_connect(click, "pressed", G_CALLBACK(click_pressed_cb), edit);
	g_signal_connect(click, "released", G_CALLBACK(click_released_cb), edit);
	gtk_widget_add_controller(edit, GTK_EVENT_CONTROLLER(click));
	wrapper_widget_register_invalidation_listener(WRAPPER_WIDGET(wrapper));
	return _INTPTR(edit);
}

JNIEXPORT void JNICALL Java_android_widget_EditText_native_1setMultiline(JNIEnv *env, jobject this, jlong widget_ptr, jboolean multiline)
{
	atl_edit_set_multiline(ATL_EDIT(_PTR(widget_ptr)), multiline);
}

JNIEXPORT jstring JNICALL Java_android_widget_EditText_native_1getText(JNIEnv *env, jobject this, jlong widget_ptr)
{
	char *text = atl_edit_get_text(ATL_EDIT(_PTR(widget_ptr)));
	jstring text_jstr = _JSTRING(text);
	g_free(text);
	return text_jstr;
}

/* the selection as {start, end} in characters (not UTF-16 units); both are the cursor if nothing is selected */
JNIEXPORT jintArray JNICALL Java_android_widget_EditText_native_1getSelectionBounds(JNIEnv *env, jobject this, jlong widget_ptr)
{
	int start, end;
	atl_edit_get_selection(ATL_EDIT(_PTR(widget_ptr)), &start, &end);
	jint bounds[2] = {start, end};
	jintArray result = (*env)->NewIntArray(env, 2);
	(*env)->SetIntArrayRegion(env, result, 0, 2, bounds);
	return result;
}

JNIEXPORT void JNICALL Java_android_widget_EditText_native_1setSelectionBounds(JNIEnv *env, jobject this, jlong widget_ptr, jint start, jint end)
{
	AtlEdit *edit = ATL_EDIT(_PTR(widget_ptr));
	struct focus_click *click = focus_click_of(edit);
	if (click->active) {
		click->start = start;
		click->end = end;
	}
	atl_edit_select(edit, start, end);
}

JNIEXPORT jint JNICALL Java_android_widget_EditText_native_1getOffsetAt(JNIEnv *env, jobject this, jlong widget_ptr, jfloat x, jfloat y)
{
	GtkWidget *edit = GTK_WIDGET(_PTR(widget_ptr));
	graphene_point_t point;
	if (!gtk_widget_compute_point(gtk_widget_get_parent(edit), edit, &GRAPHENE_POINT_INIT(x, y), &point))
		return 0;
	return atl_edit_get_offset_at(ATL_EDIT(edit), point.x, point.y);
}

JNIEXPORT void JNICALL Java_android_widget_EditText_native_1setFiltered(JNIEnv *env, jobject this, jlong widget_ptr, jboolean filtered)
{
	atl_edit_set_filtered(ATL_EDIT(_PTR(widget_ptr)), filtered);
}

JNIEXPORT void JNICALL Java_android_widget_EditText_native_1setEditable(JNIEnv *env, jobject this, jlong widget_ptr, jboolean editable)
{
	atl_edit_set_editable(ATL_EDIT(_PTR(widget_ptr)), editable);
}

JNIEXPORT void JNICALL Java_android_widget_EditText_native_1setPassword(JNIEnv *env, jobject this, jlong widget_ptr, jboolean password)
{
	atl_edit_set_password(ATL_EDIT(_PTR(widget_ptr)), password);
}

JNIEXPORT void JNICALL Java_android_widget_EditText_native_1setText(JNIEnv *env, jobject this, jlong widget_ptr, jstring text_jstr)
{
	const char *text = (*env)->GetStringUTFChars(env, text_jstr, NULL);
	atl_edit_set_text(ATL_EDIT(_PTR(widget_ptr)), text);
	(*env)->ReleaseStringUTFChars(env, text_jstr, text);
}

/* replace the characters [start, end) by text as an edit of the user would, the cursor after it */
JNIEXPORT void JNICALL Java_android_widget_EditText_native_1replaceText(JNIEnv *env, jobject this, jlong widget_ptr, jint start, jint end, jstring text_jstr)
{
	const char *text = (*env)->GetStringUTFChars(env, text_jstr, NULL);
	atl_edit_replace_text(ATL_EDIT(_PTR(widget_ptr)), start, end, text);
	(*env)->ReleaseStringUTFChars(env, text_jstr, text);
}

JNIEXPORT void JNICALL Java_android_widget_EditText_native_1setHint(JNIEnv *env, jobject this, jlong widget_ptr, jstring text_jstr)
{
	const char *text = (*env)->GetStringUTFChars(env, text_jstr, NULL);
	atl_edit_set_hint(ATL_EDIT(_PTR(widget_ptr)), text);
	(*env)->ReleaseStringUTFChars(env, text_jstr, text);
}

JNIEXPORT jstring JNICALL Java_android_widget_EditText_native_1getHint(JNIEnv *env, jobject this, jlong widget_ptr)
{
	const char *text = atl_edit_get_hint(ATL_EDIT(_PTR(widget_ptr)));
	return _JSTRING(text);
}

JNIEXPORT void JNICALL Java_android_widget_EditText_native_1setTextSize(JNIEnv *env, jobject this, jlong widget_ptr, jfloat size)
{
	atl_edit_set_text_size(ATL_EDIT(_PTR(widget_ptr)), size);
}

JNIEXPORT void JNICALL Java_android_widget_EditText_native_1setHintColor(JNIEnv *env, jobject this, jlong widget_ptr, jint color)
{
	atl_edit_set_hint_color(ATL_EDIT(_PTR(widget_ptr)), color);
}

JNIEXPORT void JNICALL Java_android_widget_EditText_native_1setEditAlignment(JNIEnv *env, jobject this, jlong widget_ptr, jfloat xalign, jfloat yalign)
{
	atl_edit_set_alignment(ATL_EDIT(_PTR(widget_ptr)), xalign, yalign);
}

JNIEXPORT void JNICALL Java_android_widget_EditText_native_1setLineLimits(JNIEnv *env, jobject this, jlong widget_ptr, jint min_lines, jint max_lines)
{
	atl_edit_set_lines(ATL_EDIT(_PTR(widget_ptr)), min_lines, max_lines);
}

JNIEXPORT jint JNICALL Java_android_widget_EditText_native_1getContentHeight(JNIEnv *env, jobject this, jlong widget_ptr, jint width)
{
	return atl_edit_get_content_height(ATL_EDIT(_PTR(widget_ptr)), width);
}

/* the cursor's {left, top, right, bottom} in the text's area, or null */
JNIEXPORT jintArray JNICALL Java_android_widget_EditText_native_1getCursor(JNIEnv *env, jobject this, jlong widget_ptr)
{
	graphene_rect_t rect;
	if (!atl_edit_get_cursor(ATL_EDIT(_PTR(widget_ptr)), &rect))
		return NULL;
	jint bounds[4] = {rect.origin.x, rect.origin.y, rect.origin.x + rect.size.width, rect.origin.y + rect.size.height};
	jintArray result = (*env)->NewIntArray(env, 4);
	(*env)->SetIntArrayRegion(env, result, 0, 4, bounds);
	return result;
}

/* the character spans as {style, start, end, value} each (enum atl_edit_style), in characters */
JNIEXPORT void JNICALL Java_android_widget_EditText_native_1setSpans(JNIEnv *env, jobject this, jlong widget_ptr, jintArray spans_jarr)
{
	jint *spans = (*env)->GetIntArrayElements(env, spans_jarr, NULL);
	atl_edit_set_spans(ATL_EDIT(_PTR(widget_ptr)), (const struct atl_edit_span *)spans, (*env)->GetArrayLength(env, spans_jarr) / 4);
	(*env)->ReleaseIntArrayElements(env, spans_jarr, spans, JNI_ABORT);
}
