#include <jni.h>

#include "../defines.h"
#include "../util.h"

#include "../generated_headers/android_view_MotionEvent.h"

/* libandroid (input.c) */
struct AInputEvent;
const struct AInputEvent *AMotionEvent_fromJava(JNIEnv *env, jobject motionEvent);
void AInputEvent_release(const struct AInputEvent *event);

JNIEXPORT jlong JNICALL Java_android_view_MotionEvent_nativeFromJava(JNIEnv *env, jclass class, jobject event)
{
	return _INTPTR(AMotionEvent_fromJava(env, event));
}

JNIEXPORT void JNICALL Java_android_view_MotionEvent_nativeRelease(JNIEnv *env, jclass class, jlong ptr)
{
	AInputEvent_release(_PTR(ptr));
}
