#ifndef AUDIO_EFFECTS_H
#define AUDIO_EFFECTS_H

#include <glib.h>
#include <stdint.h>

/* The effects that android.media.audiofx puts on an audio session (equalizer, bass boost, virtualizer, loudness) and
 * the samples that a Visualizer looks at. Each player (AudioTrack, MediaPlayer) sends its samples through here just
 * before they go to the device. */

struct audio_effects_state; // the filters' memory of one player

/* whether a player of this session has to call audio_effects_process(): costs nothing while no app uses effects */
gboolean audio_effects_active(int session);

/* changes the interleaved samples in place; *state is made when needed and belongs to the caller.
 * delay: the frames that the device plays before these */
void audio_effects_process(struct audio_effects_state **state, int session, float *samples, int channels, int frames, int rate, int delay);
void audio_effects_process_s16(struct audio_effects_state **state, int session, int16_t *samples, int channels, int frames, int rate, int delay);

void audio_effects_state_free(struct audio_effects_state *state);

#endif
