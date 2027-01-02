#include <stdint.h>

#include "../defines.h"
#include "../generated_headers/android_hardware_HardwareBuffer.h"
#include "../../libandroid/hardware_buffer.h"

/* android_hardware_HardwareBuffer.cpp on the AHardwareBuffers of libandroid */

int AHardwareBuffer_allocate(const AHardwareBuffer_Desc *desc, struct AHardwareBuffer **outBuffer);
int AHardwareBuffer_isSupported(const AHardwareBuffer_Desc *desc);
void AHardwareBuffer_acquire(struct AHardwareBuffer *buffer);
void AHardwareBuffer_release(struct AHardwareBuffer *buffer);
int AHardwareBuffer_getId(const struct AHardwareBuffer *buffer, uint64_t *outId);

static AHardwareBuffer_Desc description(jint width, jint height, jint format, jint layers, jlong usage)
{
	return (AHardwareBuffer_Desc){.width = width, .height = height, .format = format, .layers = layers, .usage = usage};
}

#define USAGE_CPU 0x33 // USAGE_CPU_READ_OFTEN | USAGE_CPU_WRITE_OFTEN
/* USAGE_GPU_SAMPLED_IMAGE | USAGE_GPU_COLOR_OUTPUT | USAGE_COMPOSER_OVERLAY | USAGE_FRONT_BUFFER: pictures that are drawn and shown */
#define USAGE_PICTURE (1ULL << 8 | 1ULL << 9 | 1ULL << 11 | 1ULL << 32)

static bool memory_will_do(const AHardwareBuffer_Desc *desc)
{
	AHardwareBuffer_Desc memory = *desc;
	memory.usage = USAGE_CPU;
	return (desc->format == 1 || desc->format == 2) && desc->layers == 1 && !(desc->usage & ~(USAGE_PICTURE | 0xff)) && AHardwareBuffer_isSupported(&memory);
}

JNIEXPORT jlong JNICALL Java_android_hardware_HardwareBuffer_nativeCreate(JNIEnv *env, jclass class, jint width, jint height, jint format, jint layers, jlong usage)
{
	AHardwareBuffer_Desc desc = description(width, height, format, layers, usage);
	struct AHardwareBuffer *buffer;
	if (!AHardwareBuffer_allocate(&desc, &buffer))
		return _INTPTR(buffer);
	/* without a render node no memory can be shared with the GPU, but ATL draws into buffers and shows them itself
	 * (HardwareBufferRenderer, SurfaceControl): a buffer in main memory will do */
	if (!memory_will_do(&desc))
		return 0;
	desc.usage = USAGE_CPU;
	if (AHardwareBuffer_allocate(&desc, &buffer))
		return 0;
	buffer->desc.usage = buffer->anwb.usage = usage;
	return _INTPTR(buffer);
}

JNIEXPORT jboolean JNICALL Java_android_hardware_HardwareBuffer_nativeIsSupported(JNIEnv *env, jclass class, jint width, jint height, jint format, jint layers, jlong usage)
{
	AHardwareBuffer_Desc desc = description(width, height, format, layers, usage);
	return AHardwareBuffer_isSupported(&desc) || memory_will_do(&desc);
}

/* width, height, format, layers, usage, id */
JNIEXPORT void JNICALL Java_android_hardware_HardwareBuffer_nativeDescribe(JNIEnv *env, jclass class, jlong buffer_ptr, jlongArray out)
{
	struct AHardwareBuffer *buffer = _PTR(buffer_ptr);
	uint64_t id = 0;
	AHardwareBuffer_getId(buffer, &id);
	jlong values[] = {buffer->desc.width, buffer->desc.height, buffer->desc.format, buffer->desc.layers, buffer->desc.usage, id};
	(*env)->SetLongArrayRegion(env, out, 0, 6, values);
}

JNIEXPORT void JNICALL Java_android_hardware_HardwareBuffer_nativeAcquire(JNIEnv *env, jclass class, jlong buffer)
{
	AHardwareBuffer_acquire(_PTR(buffer));
}

JNIEXPORT void JNICALL Java_android_hardware_HardwareBuffer_nativeRelease(JNIEnv *env, jclass class, jlong buffer)
{
	AHardwareBuffer_release(_PTR(buffer));
}
