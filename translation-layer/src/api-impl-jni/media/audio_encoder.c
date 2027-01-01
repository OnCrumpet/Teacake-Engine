/* Audio encoders for MediaCodec: FFmpeg's encoders, given PCM of any length (as AOSP's C2SoftAacEnc and the like take
 * it), which a FIFO cuts into the encoder's frames. */
#include <glib.h>
#include <jni.h>
#include <libavcodec/avcodec.h>
#include <libavutil/audio_fifo.h>
#include <libavutil/channel_layout.h>
#include <libavutil/opt.h>
#include <stdio.h>
#include <string.h>

#include "../defines.h"
#include "../generated_headers/android_media_MediaCodec.h"
#include "../util.h"

#define PACKETS_WAITING 32 /* then the encoder takes no more input until the app has taken some */

static const struct {
	const char *name; /* AOSP's (media_codecs.xml) */
	const char *mime;
	const char *encoders[2]; /* FFmpeg's */
} ENCODERS[] = {
	{"c2.android.aac.encoder", "audio/mp4a-latm", {"aac"}},
	{"c2.android.opus.encoder", "audio/opus", {"libopus", "opus"}},
	{"c2.android.flac.encoder", "audio/flac", {"flac"}},
	{"c2.android.amrnb.encoder", "audio/3gpp", {"libopencore_amrnb"}},
	{"c2.android.amrwb.encoder", "audio/amr-wb", {"libvo_amrwbenc"}},
};

struct audio_encoder {
	AVCodecContext *ctx;
	AVAudioFifo *fifo;
	AVFrame *frame;
	GQueue packets;
	bool is_float; /* the app's PCM: float, else 16 bit; interleaved */
	int64_t next_pts; /* of the first sample in the FIFO, in samples */
	int64_t last_pts_us;
	bool ended;
};

static const AVCodec *find(const char *name)
{
	for (size_t i = 0; i < G_N_ELEMENTS(ENCODERS); i++) {
		if (strcmp(ENCODERS[i].name, name))
			continue;
		for (size_t j = 0; j < G_N_ELEMENTS(ENCODERS[i].encoders) && ENCODERS[i].encoders[j]; j++) {
			const AVCodec *codec = avcodec_find_encoder_by_name(ENCODERS[i].encoders[j]);
			if (codec)
				return codec;
		}
	}
	return NULL;
}

/* name and type of each */
JNIEXPORT jobjectArray JNICALL Java_android_media_MediaCodec_native_1audioEncoders(JNIEnv *env, jclass clazz)
{
	const char *list[G_N_ELEMENTS(ENCODERS) * 2];
	int n = 0;
	for (size_t i = 0; i < G_N_ELEMENTS(ENCODERS); i++) {
		if (!find(ENCODERS[i].name))
			continue;
		list[n++] = ENCODERS[i].name;
		list[n++] = ENCODERS[i].mime;
	}
	jobjectArray array = (*env)->NewObjectArray(env, n, (*env)->FindClass(env, "java/lang/String"), NULL);
	for (int i = 0; i < n; i++)
		(*env)->SetObjectArrayElement(env, array, i, _JSTRING(list[i]));
	return array;
}

JNIEXPORT void JNICALL Java_android_media_MediaCodec_native_1audioEncoderFree(JNIEnv *env, jclass clazz, jlong ptr)
{
	struct audio_encoder *enc = _PTR(ptr);
	AVPacket *pkt;
	while ((pkt = g_queue_pop_head(&enc->packets)))
		av_packet_free(&pkt);
	if (enc->fifo)
		av_audio_fifo_free(enc->fifo);
	av_frame_free(&enc->frame);
	avcodec_free_context(&enc->ctx);
	g_free(enc);
}

/* 0 when the encoder does not take the rate or the channels */
JNIEXPORT jlong JNICALL Java_android_media_MediaCodec_native_1audioEncoderOpen(JNIEnv *env, jclass clazz, jstring name_jstr, jint sample_rate, jint channels, jint bit_rate, jboolean is_float)
{
	const char *name = (*env)->GetStringUTFChars(env, name_jstr, NULL);
	const AVCodec *codec = find(name);
	(*env)->ReleaseStringUTFChars(env, name_jstr, name);
	if (!codec)
		return 0;
	struct audio_encoder *enc = g_new0(struct audio_encoder, 1);
	g_queue_init(&enc->packets);
	enc->is_float = is_float;
	enc->ctx = avcodec_alloc_context3(codec);
	const enum AVSampleFormat *formats = NULL;
	int n = 0;
	enc->ctx->sample_fmt = AV_SAMPLE_FMT_S16;
	avcodec_get_supported_config(enc->ctx, codec, AV_CODEC_CONFIG_SAMPLE_FORMAT, 0, (const void **)&formats, &n);
	if (formats) {
		enc->ctx->sample_fmt = formats[0];
		for (int i = 0; i < n; i++)
			if (formats[i] == (is_float ? AV_SAMPLE_FMT_FLT : AV_SAMPLE_FMT_S16))
				enc->ctx->sample_fmt = formats[i];
	}
	enc->ctx->sample_rate = sample_rate;
	av_channel_layout_default(&enc->ctx->ch_layout, channels);
	enc->ctx->bit_rate = bit_rate;
	enc->ctx->time_base = (AVRational){1, sample_rate};
	enc->ctx->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
	enc->ctx->strict_std_compliance = FF_COMPLIANCE_EXPERIMENTAL; /* FFmpeg's own Opus encoder */
	enum AVSampleFormat packed = av_get_packed_sample_fmt(enc->ctx->sample_fmt);
	if ((packed != AV_SAMPLE_FMT_S16 && packed != AV_SAMPLE_FMT_FLT) || avcodec_open2(enc->ctx, codec, NULL) < 0)
		goto fail;
	int frame_size = enc->ctx->frame_size ?: 1024;
	enc->frame = av_frame_alloc();
	enc->frame->format = enc->ctx->sample_fmt;
	enc->frame->sample_rate = sample_rate;
	av_channel_layout_copy(&enc->frame->ch_layout, &enc->ctx->ch_layout);
	enc->frame->nb_samples = frame_size;
	enc->fifo = av_audio_fifo_alloc(enc->ctx->sample_fmt, channels, frame_size * 4);
	if (!enc->fifo || av_frame_get_buffer(enc->frame, 0) < 0)
		goto fail;
	return _INTPTR(enc);
fail:
	fprintf(stderr, "MediaCodec: %s can't encode %d Hz with %d channels at %d bit/s\n", codec->name, sample_rate, channels, bit_rate);
	Java_android_media_MediaCodec_native_1audioEncoderFree(env, clazz, _INTPTR(enc));
	return 0;
}

/* the codec-specific data: AudioSpecificConfig, OpusHead or FLAC's STREAMINFO */
JNIEXPORT jbyteArray JNICALL Java_android_media_MediaCodec_native_1audioEncoderExtradata(JNIEnv *env, jclass clazz, jlong ptr)
{
	AVCodecContext *ctx = ((struct audio_encoder *)_PTR(ptr))->ctx;
	if (!ctx->extradata_size)
		return NULL;
	jbyteArray array = (*env)->NewByteArray(env, ctx->extradata_size);
	(*env)->SetByteArrayRegion(env, array, 0, ctx->extradata_size, (jbyte *)ctx->extradata);
	return array;
}

static void take_packets(struct audio_encoder *enc)
{
	for (;;) {
		AVPacket *pkt = av_packet_alloc();
		if (avcodec_receive_packet(enc->ctx, pkt) < 0) {
			av_packet_free(&pkt);
			return;
		}
		g_queue_push_tail(&enc->packets, pkt);
	}
}

/* the FIFO's whole frames into the encoder; at the end also the rest, with silence where the encoder needs it */
static void encode(struct audio_encoder *enc, bool end)
{
	int frame_size = enc->ctx->frame_size ?: 1024;
	int have;
	while ((have = av_audio_fifo_size(enc->fifo)) >= frame_size || (end && have > 0)) {
		int n = MIN(have, frame_size);
		if (av_frame_make_writable(enc->frame) < 0)
			return;
		av_audio_fifo_read(enc->fifo, (void **)enc->frame->data, n);
		if (n < frame_size && !(enc->ctx->codec->capabilities & (AV_CODEC_CAP_SMALL_LAST_FRAME | AV_CODEC_CAP_VARIABLE_FRAME_SIZE))) {
			av_samples_set_silence(enc->frame->data, n, frame_size - n, enc->ctx->ch_layout.nb_channels, enc->ctx->sample_fmt);
			enc->frame->nb_samples = frame_size;
		} else {
			enc->frame->nb_samples = n;
		}
		enc->frame->pts = enc->next_pts;
		enc->next_pts += n;
		if (avcodec_send_frame(enc->ctx, enc->frame) == 0)
			take_packets(enc);
		enc->frame->nb_samples = frame_size;
	}
	if (end) {
		avcodec_send_frame(enc->ctx, NULL);
		take_packets(enc);
		enc->ended = true;
	}
}

/* interleaved PCM; NULL ends the stream */
JNIEXPORT jint JNICALL Java_android_media_MediaCodec_native_1audioEncoderSend(JNIEnv *env, jclass clazz, jlong ptr, jobject buffer, jint offset, jint size, jlong pts_us)
{
	struct audio_encoder *enc = _PTR(ptr);
	if (g_queue_get_length(&enc->packets) >= PACKETS_WAITING)
		return AVERROR(EAGAIN);
	if (enc->ended)
		return AVERROR_EOF;
	if (!buffer) {
		encode(enc, true);
		return 0;
	}
	int channels = enc->ctx->ch_layout.nb_channels;
	int n = size / (channels * (enc->is_float ? sizeof(float) : sizeof(int16_t)));
	if (!n)
		return 0;
	const uint8_t *in = (uint8_t *)(*env)->GetDirectBufferAddress(env, buffer) + offset;
	if (av_audio_fifo_size(enc->fifo) == 0) /* else the samples follow those that wait */
		enc->next_pts = av_rescale_q(pts_us, AV_TIME_BASE_Q, enc->ctx->time_base);
	bool planar = av_sample_fmt_is_planar(enc->ctx->sample_fmt);
	bool to_float = av_get_packed_sample_fmt(enc->ctx->sample_fmt) == AV_SAMPLE_FMT_FLT;
	uint8_t **data = NULL;
	if (av_samples_alloc_array_and_samples(&data, NULL, channels, n, enc->ctx->sample_fmt, 0) < 0)
		return AVERROR(ENOMEM);
	for (int c = 0; c < channels; c++) {
		uint8_t *plane = data[planar ? c : 0];
		int step = planar ? 1 : channels, first = planar ? 0 : c;
		for (int i = 0; i < n; i++) {
			int from = i * channels + c, to = first + i * step;
			if (enc->is_float) {
				float s;
				memcpy(&s, in + from * sizeof(s), sizeof(s));
				if (to_float)
					((float *)plane)[to] = s;
				else
					((int16_t *)plane)[to] = CLAMP(s * 32768.0f, -32768.0f, 32767.0f);
			} else {
				int16_t s;
				memcpy(&s, in + from * sizeof(s), sizeof(s));
				if (to_float)
					((float *)plane)[to] = s / 32768.0f;
				else
					((int16_t *)plane)[to] = s;
			}
		}
	}
	av_audio_fifo_write(enc->fifo, (void **)data, n);
	av_freep(&data[0]);
	av_freep(&data);
	encode(enc, false);
	return 0;
}

/* like native_encoderReceive() */
JNIEXPORT jint JNICALL Java_android_media_MediaCodec_native_1audioEncoderReceive(JNIEnv *env, jclass clazz, jlong ptr, jobject buffer, jobject info)
{
	struct audio_encoder *enc = _PTR(ptr);
	AVPacket *pkt = g_queue_pop_head(&enc->packets);
	int size = 0, flags = 0;
	if (pkt) {
		size = MIN(pkt->size, (*env)->GetDirectBufferCapacity(env, buffer));
		memcpy((*env)->GetDirectBufferAddress(env, buffer), pkt->data, size);
		/* FFmpeg counts the encoder's delay as negative time, AOSP's encoders start with the time of the first input */
		enc->last_pts_us = av_rescale_q(pkt->pts + enc->ctx->initial_padding, enc->ctx->time_base, AV_TIME_BASE_Q);
		flags = 1; /* BUFFER_FLAG_KEY_FRAME */
		av_packet_free(&pkt);
	} else if (enc->ended) {
		flags = 4; /* BUFFER_FLAG_END_OF_STREAM */
	} else {
		return AVERROR(EAGAIN);
	}
	(*env)->CallVoidMethod(env, info, (*env)->GetMethodID(env, (*env)->GetObjectClass(env, info), "set", "(IIJI)V"), 0, size, (jlong)enc->last_pts_us, flags);
	return 0;
}
