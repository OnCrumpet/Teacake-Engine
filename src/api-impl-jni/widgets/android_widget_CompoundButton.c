#include <gtk/gtk.h>

#include "../generated_headers/android_view_View.h"
#include "../generated_headers/android_widget_CompoundButton.h"
#include "../generated_headers/android_widget_TextView.h"

/* a CompoundButton is a Button in Java, but has the label of a TextView here */

JNIEXPORT jlong JNICALL Java_android_widget_CompoundButton_native_1constructor(JNIEnv *env, jobject this, jobject context, jobject attrs)
{
	return Java_android_widget_TextView_native_1constructor(env, this, context, attrs);
}

JNIEXPORT void JNICALL Java_android_widget_CompoundButton_nativeSetOnClickListener(JNIEnv *env, jobject this, jlong widget_ptr)
{
	Java_android_view_View_nativeSetOnClickListener(env, this, widget_ptr);
}
