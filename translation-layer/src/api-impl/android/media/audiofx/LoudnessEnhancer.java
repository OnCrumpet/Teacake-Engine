package android.media.audiofx;

import android.util.Log;

/* AOSP media/java/android/media/audiofx/LoudnessEnhancer.java */
public class LoudnessEnhancer extends AudioEffect {
	private final static String TAG = "LoudnessEnhancer";
	public static final int PARAM_TARGET_GAIN_MB = 0;

	private OnParameterChangeListener mParamListener = null;
	private final Object mParamListenerLock = new Object();

	public LoudnessEnhancer(int audioSession) {
		this(0, audioSession);
	}

	/** @hide */
	public LoudnessEnhancer(int priority, int audioSession) {
		super(EFFECT_TYPE_LOUDNESS_ENHANCER, EFFECT_TYPE_NULL, priority, audioSession);
		if (audioSession == 0) {
			Log.w(TAG, "WARNING: attaching a LoudnessEnhancer to global output mix is deprecated!");
		}
	}

	public void setTargetGain(int gainmB) {
		checkStatus(setParameter(PARAM_TARGET_GAIN_MB, gainmB));
	}

	public float getTargetGain() {
		int[] value = new int[1];
		checkStatus(getParameter(PARAM_TARGET_GAIN_MB, value));
		return value[0];
	}

	/** @hide */
	public interface OnParameterChangeListener {
		void onParameterChange(LoudnessEnhancer effect, int param, int value);
	}

	/** @hide */
	public void setParameterListener(OnParameterChangeListener listener) {
		synchronized (mParamListenerLock) {
			mParamListener = listener;
		}
	}

	/** @hide */
	public static class Settings {
		public int targetGainmB;

		public Settings() {
		}

		@Override
		public String toString() {
			return "LoudnessEnhancer;targetGainmB=" + targetGainmB;
		}
	}

	/** @hide */
	public LoudnessEnhancer.Settings getProperties() {
		Settings settings = new Settings();
		settings.targetGainmB = (int)getTargetGain();
		return settings;
	}

	/** @hide */
	public void setProperties(LoudnessEnhancer.Settings settings) {
		setTargetGain(settings.targetGainmB);
	}
}
