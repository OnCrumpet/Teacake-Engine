#include <alsa/asoundlib.h>
#include <glib.h>

#include "../defines.h"
#include "audio.h"

#include "../generated_headers/android_media_AudioRecord.h"

JNIEXPORT jlong JNICALL Java_android_media_AudioRecord_native_1constructor(JNIEnv *env, jobject this, jint streamType, jint rate, jint channel_config, jint audioFormat, jint buffer_size)
{
	snd_pcm_t *pcm_handle;
	snd_pcm_hw_params_t *params;
	unsigned int channels;
	unsigned int channels_out;
	int ret;

	if (!microphone_allowed())
		return 0;

	/* Open the PCM device in playback mode */
	ret = snd_pcm_open(&pcm_handle, PCM_DEVICE, SND_PCM_STREAM_CAPTURE, 0);
	if (ret < 0) {
		printf("ERROR: Can't open \"%s\" PCM device. %s\n", PCM_DEVICE, snd_strerror(ret));
		return 0; // no capture device: the record stays uninitialized (AOSP: getState() is STATE_UNINITIALIZED)
	}

	snd_pcm_hw_params_alloca(&params);
	helper_hw_params_init(pcm_handle, params, rate, channel_config, SND_PCM_FORMAT_S16_LE, &channels);

	snd_pcm_uframes_t buffer_size_as_uframes_t = buffer_size / channels / 2; // 2 means PCM16
	snd_pcm_hw_params_set_buffer_size_near(pcm_handle, params, &buffer_size_as_uframes_t);

	/* Write parameters */
	ret = snd_pcm_hw_params(pcm_handle, params);
	if (ret < 0)
		printf("ERROR: Can't set harware parameters. %s\n", snd_strerror(ret));

	snd_pcm_uframes_t period_size;

	ret = snd_pcm_hw_params_get_period_size(params, &period_size, 0);
	if (ret < 0)
		printf("Error calling snd_pcm_hw_params_get_period_size: %s\n", snd_strerror(ret));

	snd_pcm_sw_params_t *sw_params;

	snd_pcm_sw_params_malloc(&sw_params);
	snd_pcm_sw_params_current(pcm_handle, sw_params);

	snd_pcm_sw_params_set_start_threshold(pcm_handle, sw_params, (buffer_size_as_uframes_t / period_size) * period_size);
	snd_pcm_sw_params_set_avail_min(pcm_handle, sw_params, period_size);

	snd_pcm_sw_params(pcm_handle, sw_params);

	snd_pcm_hw_params_get_channels(params, &channels_out);

	_SET_INT_FIELD(this, "channels", channels_out);
	return _INTPTR(pcm_handle);
}

JNIEXPORT jint JNICALL Java_android_media_AudioRecord_getMinBufferSize(JNIEnv *env, jclass this_class, jint sampleRateInHz, jint channelConfig, jint audioFormat)
{
	snd_pcm_t *pcm_handle;
	snd_pcm_hw_params_t *params;
	snd_pcm_uframes_t frames;
	int ret;
	unsigned int num_channels;

	ret = snd_pcm_open(&pcm_handle, PCM_DEVICE, SND_PCM_STREAM_CAPTURE, 0);
	if (ret < 0) {
		printf("Error calling snd_pcm_open: %s\n", snd_strerror(ret));
		return -1; // AOSP: AudioRecord.ERROR when the input properties cannot be queried
	}

	snd_pcm_hw_params_alloca(&params);
	helper_hw_params_init(pcm_handle, params, sampleRateInHz, channelConfig, SND_PCM_FORMAT_S16_LE, &num_channels); // FIXME: a switch?

	ret = snd_pcm_hw_params(pcm_handle, params);
	if (ret < 0)
		printf("Error calling snd_pcm_hw_params: %s\n", snd_strerror(ret));

	ret = snd_pcm_hw_params_get_period_size(params, &frames, 0);
	if (ret < 0)
		printf("Error calling snd_pcm_hw_params_get_period_size: %s\n", snd_strerror(ret));

	snd_pcm_close(pcm_handle);

	printf("\n\nJava_android_media_AudioRecord_getMinBufferSize is returning: %ld\n\n\n", frames * num_channels * 2);
	return frames * num_channels * 2; // 2 bytes = 16 bits (s16)
}

JNIEXPORT void JNICALL Java_android_media_AudioRecord_native_1record(JNIEnv *env, jobject this, jlong pcm_handle_ptr)
{
	if (!microphone_allowed())
		return;

	snd_pcm_t *pcm_handle = _PTR(pcm_handle_ptr);

	if (snd_pcm_state(pcm_handle) == SND_PCM_STATE_SETUP) // started again after stop()
		snd_pcm_prepare(pcm_handle);
	snd_pcm_start(pcm_handle);
}

JNIEXPORT void JNICALL Java_android_media_AudioRecord_native_1stop(JNIEnv *env, jobject this, jlong pcm_handle_ptr)
{
	if (!microphone_allowed())
		return;

	snd_pcm_t *pcm_handle = _PTR(pcm_handle_ptr);

	/* snd_pcm_drain() waits until somebody has read the rest, for ever if nobody does */
	snd_pcm_drop(pcm_handle);
}

/* waits until all frames are there, or until the record is stopped */
static snd_pcm_sframes_t read_blocking(snd_pcm_t *pcm_handle, short *buffer, int channels, snd_pcm_sframes_t frames)
{
	snd_pcm_sframes_t done = 0;
	while (done < frames && snd_pcm_state(pcm_handle) != SND_PCM_STATE_SETUP && snd_pcm_state(pcm_handle) != SND_PCM_STATE_PREPARED) {
		snd_pcm_sframes_t n = snd_pcm_avail_update(pcm_handle);
		if (n > 0)
			n = snd_pcm_readi(pcm_handle, buffer + done * channels, MIN(n, frames - done));
		if (n == -EBADFD) // stopped in the meantime
			break;
		if (n < 0) {
			/* nobody read for longer than the buffer lasts: go on from now */
			int ret = snd_pcm_recover(pcm_handle, n, 1);
			if (ret < 0)
				return done ? done : ret;
			snd_pcm_start(pcm_handle);
		} else if (n == 0) {
			if (snd_pcm_wait(pcm_handle, 50) > 0 && snd_pcm_avail_update(pcm_handle) == 0)
				g_usleep(2000);
		} else {
			done += n;
		}
	}
	return done;
}

/* not blocking (READ_NON_BLOCKING): what was recorded so far, which may be nothing */
JNIEXPORT jint JNICALL Java_android_media_AudioRecord_native_1read(JNIEnv *env, jobject this, jlong pcm_handle_ptr, jshortArray audio_data, jint offset_in_shorts, jint frames_to_read, jboolean blocking)
{
	if (!microphone_allowed())
		return 0;

	snd_pcm_t *pcm_handle = _PTR(pcm_handle_ptr);
	snd_pcm_sframes_t frames_read = 0;
	if (!blocking) {
		snd_pcm_sframes_t available = snd_pcm_avail(pcm_handle);
		if (available == -EPIPE) { // nobody read for longer than the buffer lasts: go on from now
			snd_pcm_recover(pcm_handle, available, 1);
			snd_pcm_start(pcm_handle);
		}
		frames_to_read = CLAMP(available, 0, frames_to_read);
	}
	if (frames_to_read <= 0)
		return 0;

	int channels = _GET_INT_FIELD(this, "channels");
	short *buffer = g_new(short, (size_t)frames_to_read * channels);
	frames_read = blocking ? read_blocking(pcm_handle, buffer, channels, frames_to_read) : snd_pcm_readi(pcm_handle, buffer, frames_to_read);
	if (frames_read < 0) {
		printf("ERROR. Can't read from PCM capture device. %s\n", snd_strerror(frames_read));
		frames_read = 0;
	}
	(*env)->SetShortArrayRegion(env, audio_data, offset_in_shorts, frames_read * channels, buffer);
	g_free(buffer);

	return frames_read;
}

JNIEXPORT void JNICALL Java_android_media_AudioRecord_native_1release(JNIEnv *env, jobject this, jlong pcm_handle_ptr)
{
	if (!microphone_allowed())
		return;

	snd_pcm_t *pcm_handle = _PTR(pcm_handle_ptr);
	snd_pcm_close(pcm_handle);
}
