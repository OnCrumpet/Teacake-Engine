/* The frames of an animated WebP (android.atl.AnimatedImage) */
#include <glib.h>
#include <string.h>
#include <webp/demux.h>

#include "../defines.h"
#include "../util.h"
#include "../generated_headers/android_atl_AnimatedImage.h"

struct animated_webp {
	WebPAnimDecoder *decoder;
	WebPAnimInfo info;
	uint8_t data[];
};

JNIEXPORT jlong JNICALL Java_android_atl_AnimatedImage_native_1webp_1open(JNIEnv *env, jclass this_class, jbyteArray data, jintArray info)
{
	jsize length = (*env)->GetArrayLength(env, data);
	struct animated_webp *webp = g_malloc(sizeof(struct animated_webp) + length);
	(*env)->GetByteArrayRegion(env, data, 0, length, (jbyte *)webp->data);
	WebPAnimDecoderOptions options;
	WebPAnimDecoderOptionsInit(&options);
	options.color_mode = MODE_BGRA; /* an int 0xAARRGGBB in memory */
	WebPData webp_data = { .bytes = webp->data, .size = length };
	webp->decoder = WebPAnimDecoderNew(&webp_data, &options);
	if (!webp->decoder || !WebPAnimDecoderGetInfo(webp->decoder, &webp->info)) {
		if (webp->decoder)
			WebPAnimDecoderDelete(webp->decoder);
		g_free(webp);
		return 0;
	}
	jint values[4] = { webp->info.canvas_width, webp->info.canvas_height, webp->info.frame_count, webp->info.loop_count };
	(*env)->SetIntArrayRegion(env, info, 0, 4, values);
	return _INTPTR(webp);
}

/* the time at which the frame ends, -1 if there is none */
JNIEXPORT jint JNICALL Java_android_atl_AnimatedImage_native_1webp_1next(JNIEnv *env, jclass this_class, jlong handle, jintArray pixels)
{
	struct animated_webp *webp = _PTR(handle);
	uint8_t *frame;
	int end;
	if (!WebPAnimDecoderHasMoreFrames(webp->decoder) || !WebPAnimDecoderGetNext(webp->decoder, &frame, &end))
		return -1;
	(*env)->SetIntArrayRegion(env, pixels, 0, webp->info.canvas_width * webp->info.canvas_height, (jint *)frame);
	return end;
}

JNIEXPORT void JNICALL Java_android_atl_AnimatedImage_native_1webp_1reset(JNIEnv *env, jclass this_class, jlong handle)
{
	struct animated_webp *webp = _PTR(handle);
	WebPAnimDecoderReset(webp->decoder);
}

JNIEXPORT void JNICALL Java_android_atl_AnimatedImage_native_1webp_1free(JNIEnv *env, jclass this_class, jlong handle)
{
	struct animated_webp *webp = _PTR(handle);
	WebPAnimDecoderDelete(webp->decoder);
	g_free(webp);
}
