#include <gtk/gtk.h>

#include "../defines.h"
#include "../util.h"

#include "WrapperWidget.h"

#include "../generated_headers/android_widget_Button.h"

JNIEXPORT jlong JNICALL Java_android_widget_DatePickerCalendarDelegate_native_1constructor(JNIEnv *env, jobject this, jobject context, jobject attrs)
{
	GtkWidget *wrapper = g_object_ref_sink(wrapper_widget_new());
	GtkWidget *calendar = gtk_calendar_new();

	wrapper_widget_set_child(WRAPPER_WIDGET(wrapper), calendar);
	wrapper_widget_set_jobject(WRAPPER_WIDGET(wrapper), env, this);

	return _INTPTR(calendar);
}

static void day_selected_cb(GtkWidget *calendar, gpointer user_data)
{
	JNIEnv *env = get_jni_env();
	WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_widget_get_parent(calendar));

	J__DatePickerCalendarDelegate__onDateChange(env, wrapper->jobj);

	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
}

JNIEXPORT void JNICALL Java_android_widget_DatePickerCalendarDelegate_nativeSetOnDateChangedListener(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkWidget *calendar = GTK_WIDGET(_PTR(widget_ptr));
	g_signal_handlers_disconnect_matched(calendar, G_SIGNAL_MATCH_FUNC, 0, 0, NULL, day_selected_cb, NULL);

	g_signal_connect(calendar, "day-selected", G_CALLBACK(day_selected_cb), NULL);
}

JNIEXPORT jint JNICALL Java_android_widget_DatePickerCalendarDelegate_nativeGetYear(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkCalendar *calendar = _PTR(widget_ptr);
	return gtk_calendar_get_year(calendar);
}

JNIEXPORT jint JNICALL Java_android_widget_DatePickerCalendarDelegate_nativeGetMonth(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkCalendar *calendar = _PTR(widget_ptr);
	return gtk_calendar_get_month(calendar);
}

JNIEXPORT jint JNICALL Java_android_widget_DatePickerCalendarDelegate_nativeGetDay(JNIEnv *env, jobject this, jlong widget_ptr)
{
	GtkCalendar *calendar = _PTR(widget_ptr);
	return gtk_calendar_get_day(calendar);
}

JNIEXPORT void JNICALL Java_android_widget_DatePickerCalendarDelegate_nativeUpdateDate(JNIEnv *env, jobject this, jlong widget_ptr, jint year, jint month, jint day)
{
	GtkCalendar *calendar = _PTR(widget_ptr);
	gtk_calendar_set_year(calendar, year);
	gtk_calendar_set_month(calendar, month);
	gtk_calendar_set_day(calendar, day);
}

JNIEXPORT void JNICALL Java_android_widget_DatePickerCalendarDelegate_nativeSetDark(JNIEnv *env, jobject this, jlong widget_ptr, jboolean dark)
{
	static GtkCssProvider *css = NULL;
	GtkWidget *calendar = GTK_WIDGET(_PTR(widget_ptr));
	if (!css) {
		css = gtk_css_provider_new();
		gtk_css_provider_load_from_string(css, "calendar.atl-dark, calendar.atl-light { background: none; border: none; }"
		                                       "calendar.atl-dark, calendar.atl-dark > header, calendar.atl-dark > header button { color: white; border-color: alpha(white, 0.2); }"
		                                       "calendar.atl-light, calendar.atl-light > header, calendar.atl-light > header button { color: black; border-color: alpha(black, 0.2); }");
		gtk_style_context_add_provider_for_display(gtk_widget_get_display(calendar), GTK_STYLE_PROVIDER(css), GTK_STYLE_PROVIDER_PRIORITY_APPLICATION);
	}
	gtk_widget_add_css_class(calendar, dark ? "atl-dark" : "atl-light");
}
