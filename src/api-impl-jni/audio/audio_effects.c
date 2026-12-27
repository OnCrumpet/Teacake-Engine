#include <math.h>
#include <string.h>

#include "../defines.h"
#include "../util.h"
#include "audio_effects.h"

#include "../generated_headers/android_media_audiofx_AudioEffect.h"
#include "../generated_headers/android_media_audiofx_Visualizer.h"

/* AOSP's effects are in libbundlewrapper (LVM), libldnhncr and libvisualizer. This does the same work with textbook
 * filters: the equalizer has AOSP's bands and Q factor, bass boost is a low shelf, the virtualizer widens the stereo
 * image and loudness is a gain. A limiter follows them, so that a raised level does not clip. */

#define BANDS 5
#define MAX_CHANNELS 2

static const float band_frequency[BANDS] = {60, 230, 910, 3600, 14000}; // EQNB_5BandPresetsFrequencies
#define BAND_Q 0.96f                                                    // EQNB_5BandPresetsQFactors

struct params {
	float band_db[BANDS];
	float bass_db;
	float width; // 0 to 1
	float loudness_db;
};

#define PARAM_COUNT (sizeof(struct params) / sizeof(float))

#define RING_FRAMES (1 << 17) // more than two seconds, for the device's delay

struct session {
	struct params params;
	gboolean has_params;
	int visualizers;
	/* what was played last, for the visualizers: one channel */
	int16_t *ring;
	uint64_t written;
	int rate;
	int delay;             // of the last frame written
	gint64 write_time;     // when that was
	const void *source;    // the player the samples are of; others of the session wait until it has stopped
};

struct biquad {
	float b0, b1, b2, a1, a2;
	float z1[MAX_CHANNELS], z2[MAX_CHANNELS];
	gboolean used;
};

struct chain { // the effects of one session
	struct params params;
	int rate;
	struct biquad bands[BANDS];
	struct biquad bass;
	float gain;
	float limiter; // its envelope
};

struct audio_effects_state {
	struct chain chains[2]; // the player's session and the output mix (session 0)
	float *buffer;          // for 16 bit samples
	int buffer_size;
};

static GMutex lock;
static GHashTable *sessions; // of struct session by their id
static int active_sessions;

static void session_free(gpointer data)
{
	struct session *session = data;
	g_free(session->ring);
	g_free(session);
}

/* with the lock held */
static struct session *get_session(int id, gboolean create)
{
	if (!sessions)
		sessions = g_hash_table_new_full(NULL, NULL, NULL, session_free);
	struct session *session = g_hash_table_lookup(sessions, GINT_TO_POINTER(id));
	if (!session && create) {
		session = g_new0(struct session, 1);
		g_hash_table_insert(sessions, GINT_TO_POINTER(id), session);
		g_atomic_int_inc(&active_sessions);
	}
	return session;
}

static void drop_unused(int id, struct session *session)
{
	if (session && !session->has_params && session->visualizers == 0) {
		g_hash_table_remove(sessions, GINT_TO_POINTER(id));
		g_atomic_int_add(&active_sessions, -1);
	}
}

gboolean audio_effects_active(int id)
{
	if (g_atomic_int_get(&active_sessions) == 0)
		return FALSE;
	g_mutex_lock(&lock);
	gboolean active = get_session(id, FALSE) || get_session(0, FALSE);
	g_mutex_unlock(&lock);
	return active;
}

/* params: the bands' levels, the bass level and the loudness in dB and the width (struct params); null: no effect of
 * the session is switched on */
JNIEXPORT void JNICALL Java_android_media_audiofx_AudioEffect_native_1setSession(JNIEnv *env, jclass class, jint id, jfloatArray params)
{
	g_mutex_lock(&lock);
	struct session *session = get_session(id, params != NULL);
	if (session) {
		session->has_params = params != NULL;
		if (params)
			(*env)->GetFloatArrayRegion(env, params, 0, PARAM_COUNT, (jfloat *)&session->params);
		else
			memset(&session->params, 0, sizeof(session->params));
		drop_unused(id, session);
	}
	g_mutex_unlock(&lock);
}

/* --- the filters (Robert Bristow-Johnson's Audio EQ Cookbook) --- */

static void biquad_set(struct biquad *f, float b0, float b1, float b2, float a0, float a1, float a2)
{
	f->b0 = b0 / a0;
	f->b1 = b1 / a0;
	f->b2 = b2 / a0;
	f->a1 = a1 / a0;
	f->a2 = a2 / a0;
	if (!f->used) {
		memset(f->z1, 0, sizeof(f->z1));
		memset(f->z2, 0, sizeof(f->z2));
	}
	f->used = TRUE;
}

static void biquad_peak(struct biquad *f, float frequency, float q, float db, int rate)
{
	if (db == 0.f || frequency > rate * 0.45f) {
		f->used = FALSE;
		return;
	}
	float a = powf(10.f, db / 40.f), w = 2.f * (float)M_PI * frequency / rate;
	float alpha = sinf(w) / (2.f * q), c = -2.f * cosf(w);
	biquad_set(f, 1.f + alpha * a, c, 1.f - alpha * a, 1.f + alpha / a, c, 1.f - alpha / a);
}

static void biquad_low_shelf(struct biquad *f, float frequency, float db, int rate)
{
	if (db == 0.f) {
		f->used = FALSE;
		return;
	}
	float a = powf(10.f, db / 40.f), w = 2.f * (float)M_PI * frequency / rate, c = cosf(w);
	float beta = 2.f * sqrtf(a) * sinf(w) / (float)M_SQRT2;
	biquad_set(f, a * ((a + 1.f) - (a - 1.f) * c + beta), 2.f * a * ((a - 1.f) - (a + 1.f) * c), a * ((a + 1.f) - (a - 1.f) * c - beta),
	           (a + 1.f) + (a - 1.f) * c + beta, -2.f * ((a - 1.f) + (a + 1.f) * c), (a + 1.f) + (a - 1.f) * c - beta);
}

static void biquad_run(struct biquad *f, float *samples, int channels, int frames)
{
	if (!f->used)
		return;
	for (int c = 0; c < channels; c++) {
		float z1 = f->z1[c], z2 = f->z2[c];
		for (int i = c; i < frames * channels; i += channels) {
			float in = samples[i], out = f->b0 * in + z1;
			z1 = f->b1 * in - f->a1 * out + z2;
			z2 = f->b2 * in - f->a2 * out;
			samples[i] = out;
		}
		f->z1[c] = fabsf(z1) < 1e-15f ? 0.f : z1; // no denormals in silence
		f->z2[c] = fabsf(z2) < 1e-15f ? 0.f : z2;
	}
}

static void chain_run(struct chain *chain, const struct params *params, float *samples, int channels, int frames, int rate)
{
	if (chain->rate != rate || memcmp(&chain->params, params, sizeof(*params))) {
		chain->params = *params;
		chain->rate = rate;
		for (int i = 0; i < BANDS; i++)
			biquad_peak(&chain->bands[i], band_frequency[i], BAND_Q, params->band_db[i], rate);
		biquad_low_shelf(&chain->bass, 100.f, params->bass_db, rate);
		chain->gain = powf(10.f, params->loudness_db / 20.f);
	}
	for (int i = 0; i < BANDS; i++)
		biquad_run(&chain->bands[i], samples, channels, frames);
	biquad_run(&chain->bass, samples, channels, frames);
	if (params->width > 0.f && channels == 2) {
		for (int i = 0; i < frames * 2; i += 2) {
			float mid = (samples[i] + samples[i + 1]) * 0.5f, side = (samples[i] - samples[i + 1]) * 0.5f * (1.f + params->width);
			samples[i] = mid + side;
			samples[i + 1] = mid - side;
		}
	}
	/* the limiter: at once at a peak above full scale, back within a quarter of a second */
	float envelope = MAX(chain->limiter, 1.f), release = expf(-1.f / (0.25f * rate)), gain = chain->gain;
	for (int i = 0; i < frames; i++) {
		float peak = 0.f;
		for (int c = 0; c < channels; c++)
			peak = fmaxf(peak, fabsf(samples[i * channels + c] *= gain));
		envelope = fmaxf(peak, 1.f + (envelope - 1.f) * release);
		if (envelope > 1.f)
			for (int c = 0; c < channels; c++)
				samples[i * channels + c] /= envelope;
	}
	chain->limiter = envelope;
}

/* with the lock held */
static void capture(struct session *session, const void *source, const float *samples, int channels, int frames, int rate, int delay)
{
	gint64 now = g_get_monotonic_time();
	if (session->source != source) {
		if (session->source && now - session->write_time < G_USEC_PER_SEC / 2)
			return;
		session->source = source;
	}
	if (!session->ring)
		session->ring = g_new0(int16_t, RING_FRAMES);
	for (int i = 0; i < frames; i++) {
		float sum = 0.f;
		for (int c = 0; c < channels; c++)
			sum += samples[i * channels + c];
		session->ring[session->written++ % RING_FRAMES] = CLAMP(sum / channels, -1.f, 1.f) * 32767.f;
	}
	session->rate = rate;
	session->delay = delay + frames;
	session->write_time = now;
}

void audio_effects_process(struct audio_effects_state **state, int id, float *samples, int channels, int frames, int rate, int delay)
{
	if (channels < 1 || channels > MAX_CHANNELS || frames <= 0 || rate <= 0)
		return;
	if (!*state)
		*state = g_new0(struct audio_effects_state, 1);
	for (int i = 0; i < (id == 0 ? 1 : 2); i++) { // first the player's own session, then the output mix
		int current = i == 0 ? id : 0;
		struct params params;
		g_mutex_lock(&lock);
		struct session *session = get_session(current, FALSE);
		gboolean run = session && session->has_params;
		if (run)
			params = session->params;
		g_mutex_unlock(&lock);
		if (run)
			chain_run(&(*state)->chains[i], &params, samples, channels, frames, rate);
		g_mutex_lock(&lock);
		session = get_session(current, FALSE);
		if (session && session->visualizers > 0)
			capture(session, *state, samples, channels, frames, rate, delay);
		g_mutex_unlock(&lock);
	}
}

void audio_effects_process_s16(struct audio_effects_state **state, int id, int16_t *samples, int channels, int frames, int rate, int delay)
{
	if (!*state)
		*state = g_new0(struct audio_effects_state, 1);
	int count = frames * channels;
	if (count > (*state)->buffer_size) {
		(*state)->buffer = g_renew(float, (*state)->buffer, count);
		(*state)->buffer_size = count;
	}
	float *buffer = (*state)->buffer;
	for (int i = 0; i < count; i++)
		buffer[i] = samples[i] / 32768.f;
	audio_effects_process(state, id, buffer, channels, frames, rate, delay);
	for (int i = 0; i < count; i++)
		samples[i] = lrintf(CLAMP(buffer[i] * 32768.f, -32768.f, 32767.f));
}

void audio_effects_state_free(struct audio_effects_state *state)
{
	if (!state)
		return;
	g_free(state->buffer);
	g_free(state);
}

/* for AudioTrack's finalizer */
JNIEXPORT void JNICALL Java_android_media_audiofx_AudioEffect_native_1freeState(JNIEnv *env, jclass class, jlong state)
{
	audio_effects_state_free(_PTR(state));
}

/* --- Visualizer --- */

JNIEXPORT void JNICALL Java_android_media_audiofx_Visualizer_native_1setCapturing(JNIEnv *env, jclass class, jint id, jboolean capturing)
{
	g_mutex_lock(&lock);
	struct session *session = get_session(id, capturing);
	if (session) {
		session->visualizers = MAX(session->visualizers + (capturing ? 1 : -1), 0);
		drop_unused(id, session);
	}
	g_mutex_unlock(&lock);
}

/* the last count frames that can be heard now; false if nothing plays (with the lock held) */
static gboolean heard(struct session *session, int16_t *out, int count)
{
	if (!session || !session->ring || !session->rate)
		return FALSE;
	int64_t passed = (g_get_monotonic_time() - session->write_time) * session->rate / G_USEC_PER_SEC;
	if (passed > session->delay + session->rate) // stopped for a second (AOSP: MAX_STALL_TIME_MS)
		return FALSE;
	int64_t end = (int64_t)session->written - MIN(MAX(session->delay - passed, 0), RING_FRAMES - count);
	for (int i = 0; i < count; i++) {
		int64_t at = end - count + i;
		out[i] = at < 0 ? 0 : session->ring[at % RING_FRAMES];
	}
	return TRUE;
}

/* AOSP's 8 bit unsigned samples; normalized: as loud as they can be shown (VISUALIZER_SCALING_MODE_NORMALIZED) */
JNIEXPORT void JNICALL Java_android_media_audiofx_Visualizer_native_1capture(JNIEnv *env, jclass class, jint id, jbyteArray waveform, jint count, jboolean normalized)
{
	int16_t samples[1024];
	jbyte bytes[1024];
	count = CLAMP(count, 0, 1024);
	g_mutex_lock(&lock);
	gboolean playing = heard(get_session(id, FALSE), samples, count);
	g_mutex_unlock(&lock);
	int peak = 0;
	for (int i = 0; playing && i < count; i++)
		peak = MAX(peak, abs(samples[i]));
	float scale = !peak ? 0.f : normalized ? 126.f / peak : 1.f / 256.f;
	for (int i = 0; i < count; i++)
		bytes[i] = (jbyte)(playing ? (int)lrintf(samples[i] * scale) + 128 : 128);
	(*env)->SetByteArrayRegion(env, waveform, 0, count, bytes);
}

/* the peak and the root mean square of the last tenth of a second, in millibel below full scale */
JNIEXPORT void JNICALL Java_android_media_audiofx_Visualizer_native_1measure(JNIEnv *env, jclass class, jint id, jintArray out)
{
	int16_t samples[4800];
	g_mutex_lock(&lock);
	struct session *session = get_session(id, FALSE);
	int count = session ? CLAMP(session->rate / 10, 1, 4800) : 1;
	gboolean playing = heard(session, samples, count);
	g_mutex_unlock(&lock);
	int peak = 0;
	double sum = 0;
	for (int i = 0; playing && i < count; i++) {
		peak = MAX(peak, abs(samples[i]));
		sum += (double)samples[i] * samples[i];
	}
	jint result[2] = {-9600, -9600}; // AOSP's value for silence
	if (peak) {
		result[0] = lrint(2000 * log10(peak / 32767.));
		result[1] = lrint(2000 * log10(sqrt(sum / count) / 32767.));
	}
	(*env)->SetIntArrayRegion(env, out, 0, 2, result);
}

JNIEXPORT jint JNICALL Java_android_media_audiofx_Visualizer_native_1rate(JNIEnv *env, jclass class, jint id)
{
	g_mutex_lock(&lock);
	struct session *session = get_session(id, FALSE);
	int rate = session ? session->rate : 0;
	g_mutex_unlock(&lock);
	return rate;
}
