#include <gtk/gtk.h>

#include "../defines.h"

#include "../generated_headers/android_widget_Button.h"
#include "../generated_headers/android_widget_TextView.h"

/* a TextView that screen readers announce as a button */
JNIEXPORT jlong JNICALL Java_android_widget_Button_native_1constructor(JNIEnv *env, jobject this, jobject context, jobject attrs)
{
	jlong widget = Java_android_widget_TextView_native_1constructor(env, this, context, attrs);
	g_object_set(GTK_WIDGET(_PTR(widget)), "accessible-role", GTK_ACCESSIBLE_ROLE_BUTTON, NULL);
	return widget;
}
