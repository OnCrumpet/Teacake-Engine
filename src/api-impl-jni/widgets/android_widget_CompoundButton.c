#include <gtk/gtk.h>

#include "../generated_headers/android_widget_CompoundButton.h"
#include "../generated_headers/android_widget_TextView.h"

JNIEXPORT jlong JNICALL Java_android_widget_CompoundButton_native_1constructor(JNIEnv *env, jobject this, jobject context, jobject attrs)
{
	return Java_android_widget_TextView_native_1constructor(env, this, context, attrs);
}
