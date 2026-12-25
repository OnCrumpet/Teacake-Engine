#include <stdint.h>
#include <string.h>

#include "../defines.h"
#include "../generated_headers/android_media_ImageReader.h"
#include "../../libandroid/hardware_buffer.h"

/* the AHardwareBuffers of ImageReader images of a hardware producer (ImageReader.queueHardwareBuffer()) */

int AHardwareBuffer_allocate(const AHardwareBuffer_Desc *desc, struct AHardwareBuffer **outBuffer);
int AHardwareBuffer_lockPlanes(struct AHardwareBuffer *buffer, uint64_t usage, int32_t fence, const ARect *rect, AHardwareBuffer_Planes *outPlanes);
int AHardwareBuffer_unlock(struct AHardwareBuffer *buffer, int32_t *fence);
void AHardwareBuffer_release(struct AHardwareBuffer *buffer);

/* the reader lets go of the buffer: the producer has it back (a decoder's surface), as AOSP's BufferQueue slot */
JNIEXPORT void JNICALL Java_android_media_ImageReader_nativeReleaseBuffer(JNIEnv *env, jclass class, jlong buffer)
{
	ahb_return_to_producer(_PTR(buffer));
	AHardwareBuffer_release(_PTR(buffer));
}

/* AImageReader_ImageListener.onImageAvailable(context, reader) */
JNIEXPORT void JNICALL Java_android_media_ImageReader_nativeImageAvailable(JNIEnv *env, jclass class, jlong callback, jlong context, jlong reader)
{
	((void (*)(void *, void *))_PTR(callback))(_PTR(context), _PTR(reader));
}

/* AImageReader_BufferRemovedListener.onBufferRemoved(context, reader, buffer) */
JNIEXPORT void JNICALL Java_android_media_ImageReader_nativeBufferRemoved(JNIEnv *env, jclass class, jlong callback, jlong context, jlong reader, jlong buffer)
{
	((void (*)(void *, void *, struct AHardwareBuffer *))_PTR(callback))(_PTR(context), _PTR(reader), _PTR(buffer));
}

/* AOSP Image_createSurfacePlanes(): the planes of the buffer locked for reading (AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN),
 * each as a direct ByteBuffer up to its last pixel; the number of planes, -1 if the buffer cannot be locked */
JNIEXPORT jint JNICALL Java_android_media_ImageReader_nativeLockPlanes(JNIEnv *env, jclass class, jlong buffer_ptr, jobjectArray buffers, jintArray row_strides, jintArray pixel_strides)
{
	struct AHardwareBuffer *buffer = _PTR(buffer_ptr);
	AHardwareBuffer_Planes planes;
	if (AHardwareBuffer_lockPlanes(buffer, 3, -1, NULL, &planes))
		return -1;
	uint32_t width = buffer->desc.width;
	uint32_t height = buffer->desc.height;
	for (uint32_t i = 0; i < planes.planeCount && i < 3; i++) {
		AHardwareBuffer_Plane *p = &planes.planes[i];
		uint32_t w = i ? width / 2 : width;
		uint32_t h = i ? height / 2 : height;
		jlong size = (jlong)p->rowStride * (h - 1) + (jlong)p->pixelStride * (w - 1) + (i ? 1 : p->pixelStride); /* AOSP: to the last sample */
		(*env)->SetObjectArrayElement(env, buffers, i, (*env)->NewDirectByteBuffer(env, p->data, size));
		(*env)->SetIntArrayRegion(env, row_strides, i, 1, (jint *)&p->rowStride);
		(*env)->SetIntArrayRegion(env, pixel_strides, i, 1, (jint *)&p->pixelStride);
	}
	return planes.planeCount;
}

JNIEXPORT void JNICALL Java_android_media_ImageReader_nativeUnlock(JNIEnv *env, jclass class, jlong buffer)
{
	AHardwareBuffer_unlock(_PTR(buffer), NULL);
}

/* a new AHardwareBuffer with the pixels of Surface.lockCanvas(), 0 if there is no memory. Without a render node GBM has
 * none for the GPU: then the buffer is one of the CPU, which eglCreateImage() copies into a texture (egl.c) */
JNIEXPORT jlong JNICALL Java_android_media_ImageReader_nativeCreateBuffer(JNIEnv *env, jclass class, jobject pixels, jint row_stride, jint width, jint height, jint format, jlong usage)
{
	const uint64_t cpu = 3 | 3 << 4; /* AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN, _WRITE_OFTEN */
	AHardwareBuffer_Desc desc = {.width = width, .height = height, .layers = 1, .format = format, .usage = usage | cpu};
	struct AHardwareBuffer *buffer;
	if (AHardwareBuffer_allocate(&desc, &buffer)) {
		desc.usage = cpu;
		if (AHardwareBuffer_allocate(&desc, &buffer))
			return 0;
		buffer->desc.usage = usage | cpu;
	}
	AHardwareBuffer_Planes planes;
	if (AHardwareBuffer_lockPlanes(buffer, 3 << 4, -1, NULL, &planes)) {
		AHardwareBuffer_release(buffer);
		return 0;
	}
	const char *from = (*env)->GetDirectBufferAddress(env, pixels);
	for (int y = 0; y < height; y++)
		memcpy((char *)planes.planes[0].data + (size_t)y * planes.planes[0].rowStride, from + (size_t)y * row_stride, (size_t)width * 4);
	AHardwareBuffer_unlock(buffer, NULL);
	return _INTPTR(buffer);
}
