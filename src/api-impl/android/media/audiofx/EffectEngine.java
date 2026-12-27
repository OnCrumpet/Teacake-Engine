package android.media.audiofx;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

/* The parameters of one effect as AOSP's engines answer and check them (EffectBundle.cpp for the equalizer, bass boost
 * and virtualizer, EffectLoudness.cpp for the loudness enhancer). What they add up to goes to native code for each
 * session, see addTo() and audio_effects.c. */
abstract class EffectEngine {
	private static final int BANDS = 5;

	/* the parts of native code's struct params */
	static final int PARAM_BASS = BANDS;
	static final int PARAM_WIDTH = BANDS + 1;
	static final int PARAM_LOUDNESS = BANDS + 2;
	static final int PARAM_COUNT = BANDS + 3;

	static final AudioEffect.Descriptor[] DESCRIPTORS = {
		descriptor(AudioEffect.EFFECT_TYPE_EQUALIZER, "ce772f20-847d-11df-bb17-0002a5d5c51b", "Equalizer"),
		descriptor(AudioEffect.EFFECT_TYPE_BASS_BOOST, "8631f300-72e2-11df-b57e-0002a5d5c51b", "Dynamic Bass Boost"),
		descriptor(AudioEffect.EFFECT_TYPE_VIRTUALIZER, "1d4033c0-8557-11df-9f2d-0002a5d5c51b", "Virtualizer"),
		descriptor(AudioEffect.EFFECT_TYPE_LOUDNESS_ENHANCER, "fa415329-2034-4bea-b5dc-5b381c8d1e2c", "Loudness Enhancer"),
	};

	private static AudioEffect.Descriptor descriptor(UUID type, String uuid, String name) {
		return new AudioEffect.Descriptor(type.toString(), uuid, AudioEffect.EFFECT_INSERT, name, "Teacake");
	}

	static EffectEngine create(UUID type) {
		if (type.equals(AudioEffect.EFFECT_TYPE_EQUALIZER))
			return new Equalizer();
		if (type.equals(AudioEffect.EFFECT_TYPE_BASS_BOOST))
			return new Strength(PARAM_BASS, 15.f); // dB at full strength, as AOSP's highest boost
		if (type.equals(AudioEffect.EFFECT_TYPE_VIRTUALIZER))
			return new Strength(PARAM_WIDTH, 1.f);
		if (type.equals(AudioEffect.EFFECT_TYPE_LOUDNESS_ENHANCER))
			return new Loudness();
		return null;
	}

	/* a value, or null for a parameter that the engine does not have */
	abstract byte[] get(int param, int argument);

	/* false for a parameter or value that the engine refuses */
	abstract boolean set(int param, int argument, ByteBuffer value);

	abstract void addTo(float[] params);

	static byte[] shorts(int... values) {
		ByteBuffer b = ByteBuffer.allocate(values.length * 2).order(ByteOrder.nativeOrder());
		for (int v : values)
			b.putShort((short)v);
		return b.array();
	}

	static byte[] ints(int... values) {
		ByteBuffer b = ByteBuffer.allocate(values.length * 4).order(ByteOrder.nativeOrder());
		for (int v : values)
			b.putInt(v);
		return b.array();
	}

	private static class Equalizer extends EffectEngine {
		private static final int PRESET_CUSTOM = -1;
		private static final int[] FREQUENCIES = {60, 230, 910, 3600, 14000}; // Hz
		private static final int[][] FREQUENCY_RANGES = {{30000, 120000}, {120001, 460000}, {460001, 1800000}, {1800001, 7000000}, {7000001, 20000000}}; // mHz
		private static final String[] PRESETS = {"Normal", "Classical", "Dance", "Flat", "Folk", "Heavy Metal", "Hip Hop", "Jazz", "Pop", "Rock"};
		private static final int[][] PRESET_LEVELS = { // dB, EQNB_5BandSoftPresets
			{3, 0, 0, 0, 3}, {5, 3, -2, 4, 4}, {6, 0, 2, 4, 1}, {0, 0, 0, 0, 0}, {3, 0, 0, 2, -1},
			{4, 1, 9, 3, 0}, {5, 3, 0, 1, 3}, {4, 2, -2, 2, 5}, {-1, 2, 5, 1, -2}, {5, 3, -1, 3, 5},
		};
		private static final int MAX_LEVEL = 1500; // millibel

		private final int[] mLevels = PRESET_LEVELS[0].clone();
		private int mPreset = PRESET_CUSTOM;

		@Override
		byte[] get(int param, int argument) {
			switch (param) {
				case android.media.audiofx.Equalizer.PARAM_NUM_BANDS:
					return shorts(BANDS);
				case android.media.audiofx.Equalizer.PARAM_LEVEL_RANGE:
					return shorts(-MAX_LEVEL, MAX_LEVEL);
				case android.media.audiofx.Equalizer.PARAM_CURRENT_PRESET:
					return shorts(mPreset);
				case android.media.audiofx.Equalizer.PARAM_GET_NUM_OF_PRESETS:
					return shorts(PRESETS.length);
				case android.media.audiofx.Equalizer.PARAM_GET_PRESET_NAME:
					if (argument < 0 || argument >= PRESETS.length)
						return null;
					return Arrays.copyOf(PRESETS[argument].getBytes(StandardCharsets.ISO_8859_1), android.media.audiofx.Equalizer.PARAM_STRING_SIZE_MAX);
				case android.media.audiofx.Equalizer.PARAM_GET_BAND:
					for (int i = 0; i < BANDS; i++)
						if (argument >= FREQUENCY_RANGES[i][0] && argument <= FREQUENCY_RANGES[i][1])
							return shorts(i);
					return shorts(-1);
				case android.media.audiofx.Equalizer.PARAM_PROPERTIES:
					return shorts(mPreset, BANDS, mLevels[0] * 100, mLevels[1] * 100, mLevels[2] * 100, mLevels[3] * 100, mLevels[4] * 100);
			}
			if (argument < 0 || argument >= BANDS)
				return null;
			switch (param) {
				case android.media.audiofx.Equalizer.PARAM_BAND_LEVEL:
					return shorts(mLevels[argument] * 100);
				case android.media.audiofx.Equalizer.PARAM_CENTER_FREQ:
					return ints(FREQUENCIES[argument] * 1000);
				case android.media.audiofx.Equalizer.PARAM_BAND_FREQ_RANGE:
					return ints(FREQUENCY_RANGES[argument]);
			}
			return null;
		}

		@Override
		boolean set(int param, int argument, ByteBuffer value) {
			switch (param) {
				case android.media.audiofx.Equalizer.PARAM_BAND_LEVEL:
					return argument >= 0 && argument < BANDS && value.remaining() >= 2 && setLevel(argument, value.getShort());
				case android.media.audiofx.Equalizer.PARAM_CURRENT_PRESET:
					return value.remaining() >= 2 && setPreset(value.getShort());
				case android.media.audiofx.Equalizer.PARAM_PROPERTIES:
					if (value.remaining() < 4)
						return false;
					int preset = value.getShort();
					if (preset >= PRESETS.length)
						return false;
					if (preset >= 0)
						return setPreset(preset);
					if (value.getShort() != BANDS || value.remaining() < BANDS * 2)
						return false;
					for (int i = 0; i < BANDS; i++)
						if (!setLevel(i, value.getShort()))
							return false;
					return true;
			}
			return false;
		}

		/* AOSP keeps whole decibels */
		private boolean setLevel(int band, int level) {
			if (level < -MAX_LEVEL || level > MAX_LEVEL)
				return false;
			mLevels[band] = (level > 0 ? level + 50 : level - 50) / 100;
			mPreset = PRESET_CUSTOM;
			return true;
		}

		private boolean setPreset(int preset) {
			if (preset < 0 || preset >= PRESETS.length)
				return false;
			System.arraycopy(PRESET_LEVELS[preset], 0, mLevels, 0, BANDS);
			mPreset = preset;
			return true;
		}

		@Override
		void addTo(float[] params) {
			for (int i = 0; i < BANDS; i++)
				params[i] += mLevels[i];
		}
	}

	/* bass boost and virtualizer: one strength from 0 to 1000 */
	private static class Strength extends EffectEngine {
		private final int mIndex;
		private final float mFull;
		private int mStrength;

		Strength(int index, float full) {
			mIndex = index;
			mFull = full;
		}

		@Override
		byte[] get(int param, int argument) {
			if (param == BassBoost.PARAM_STRENGTH_SUPPORTED)
				return ints(1);
			if (param == BassBoost.PARAM_STRENGTH)
				return shorts(mStrength);
			return null;
		}

		@Override
		boolean set(int param, int argument, ByteBuffer value) {
			if (param != BassBoost.PARAM_STRENGTH || value.remaining() < 2)
				return false;
			int strength = value.getShort();
			if (strength < 0 || strength > 1000)
				return false;
			mStrength = strength;
			return true;
		}

		@Override
		void addTo(float[] params) {
			params[mIndex] += mStrength * mFull / 1000;
		}
	}

	private static class Loudness extends EffectEngine {
		private int mGain; // millibel

		@Override
		byte[] get(int param, int argument) {
			return param == LoudnessEnhancer.PARAM_TARGET_GAIN_MB ? ints(mGain) : null;
		}

		@Override
		boolean set(int param, int argument, ByteBuffer value) {
			if (param != LoudnessEnhancer.PARAM_TARGET_GAIN_MB || value.remaining() < 4)
				return false;
			mGain = value.getInt();
			return true;
		}

		@Override
		void addTo(float[] params) {
			params[PARAM_LOUDNESS] += Math.max(-9600, Math.min(mGain, 6000)) / 100.f;
		}
	}
}
