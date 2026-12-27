package android.media.audiofx;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/* AOSP media/java/android/media/audiofx/Visualizer.java with the capture of frameworks/base/media/jni/audioeffect/
 * Visualizer.cpp. It sees what the players of this app send to the device (audio_effects.c), for session 0 all of
 * them: never the sound of other programs. */
public class Visualizer {
	private static final String TAG = "Visualizer-JAVA";

	public static final int STATE_UNINITIALIZED = 0;
	public static final int STATE_INITIALIZED = 1;
	public static final int STATE_ENABLED = 2;

	public static final int SCALING_MODE_NORMALIZED = 0;
	public static final int SCALING_MODE_AS_PLAYED = 1;

	public static final int MEASUREMENT_MODE_NONE = 0;
	public static final int MEASUREMENT_MODE_PEAK_RMS = 1 << 0;

	public static final int SUCCESS = 0;
	public static final int ERROR = -1;
	public static final int ALREADY_EXISTS = -2;
	public static final int ERROR_NO_INIT = -3;
	public static final int ERROR_BAD_VALUE = -4;
	public static final int ERROR_INVALID_OPERATION = -5;
	public static final int ERROR_NO_MEMORY = -6;
	public static final int ERROR_DEAD_OBJECT = -7;

	private static final int CAPTURE_SIZE_MIN = 128; // VISUALIZER_CAPTURE_SIZE_MIN and _MAX
	private static final int CAPTURE_SIZE_MAX = 1024;
	private static final int CAPTURE_RATE_MAX = 20000; // mHz
	private static final int DEFAULT_SAMPLING_RATE = 44100000; // mHz, until something plays

	private final Object mStateLock = new Object();
	private int mState = STATE_INITIALIZED;
	private final int mSession;
	private int mCaptureSize = CAPTURE_SIZE_MAX;
	private int mScalingMode = SCALING_MODE_NORMALIZED;
	private int mMeasurementMode = MEASUREMENT_MODE_NONE;
	private OnServerDiedListener mServerDiedListener = null;

	private final Handler mHandler;
	private OnDataCaptureListener mCaptureListener;
	private int mCaptureInterval; // ms
	private boolean mCaptureWaveform;
	private boolean mCaptureFft;
	private final Runnable mCapture = this::capture;

	public Visualizer(int audioSession) throws UnsupportedOperationException, RuntimeException {
		mSession = audioSession;
		Looper looper = Looper.myLooper();
		mHandler = new Handler(looper != null ? looper : Looper.getMainLooper());
	}

	public static int[] getCaptureSizeRange() {
		return new int[] {CAPTURE_SIZE_MIN, CAPTURE_SIZE_MAX};
	}

	public static int getMaxCaptureRate() {
		return CAPTURE_RATE_MAX;
	}

	public void release() {
		synchronized (mStateLock) {
			if (mState == STATE_ENABLED)
				native_setCapturing(mSession, false);
			mState = STATE_UNINITIALIZED;
			mHandler.removeCallbacks(mCapture);
			mCaptureListener = null;
		}
	}

	@Override
	protected void finalize() {
		release();
	}

	/* with mStateLock held */
	private void checkInitialized(String method) {
		if (mState == STATE_UNINITIALIZED)
			throw new IllegalStateException(method + " called in wrong state: " + mState);
	}

	private void checkNotEnabled(String method) {
		if (mState != STATE_INITIALIZED)
			throw new IllegalStateException(method + " called in wrong state: " + mState);
	}

	public int setEnabled(boolean enabled) throws IllegalStateException {
		synchronized (mStateLock) {
			checkInitialized("setEnabled()");
			if (enabled != (mState == STATE_ENABLED)) {
				native_setCapturing(mSession, enabled);
				mState = enabled ? STATE_ENABLED : STATE_INITIALIZED;
				schedule();
			}
			return SUCCESS;
		}
	}

	public boolean getEnabled() {
		synchronized (mStateLock) {
			checkInitialized("getEnabled()");
			return mState == STATE_ENABLED;
		}
	}

	public int setCaptureSize(int size) throws IllegalStateException {
		synchronized (mStateLock) {
			checkNotEnabled("setCaptureSize()");
			if (size < CAPTURE_SIZE_MIN || size > CAPTURE_SIZE_MAX || Integer.bitCount(size) != 1)
				return ERROR_BAD_VALUE;
			mCaptureSize = size;
			return SUCCESS;
		}
	}

	public int getCaptureSize() throws IllegalStateException {
		synchronized (mStateLock) {
			checkInitialized("getCaptureSize()");
			return mCaptureSize;
		}
	}

	public int setScalingMode(int mode) throws IllegalStateException {
		synchronized (mStateLock) {
			checkInitialized("setScalingMode()");
			if (mode != SCALING_MODE_NORMALIZED && mode != SCALING_MODE_AS_PLAYED)
				return ERROR_BAD_VALUE;
			mScalingMode = mode;
			return SUCCESS;
		}
	}

	public int getScalingMode() throws IllegalStateException {
		synchronized (mStateLock) {
			checkInitialized("getScalingMode()");
			return mScalingMode;
		}
	}

	public int setMeasurementMode(int mode) throws IllegalStateException {
		synchronized (mStateLock) {
			checkInitialized("setMeasurementMode()");
			if ((mode & ~MEASUREMENT_MODE_PEAK_RMS) != 0)
				return ERROR_BAD_VALUE;
			mMeasurementMode = mode;
			return SUCCESS;
		}
	}

	public int getMeasurementMode() throws IllegalStateException {
		synchronized (mStateLock) {
			checkInitialized("getMeasurementMode()");
			return mMeasurementMode;
		}
	}

	/* in millihertz */
	public int getSamplingRate() throws IllegalStateException {
		synchronized (mStateLock) {
			checkInitialized("getSamplingRate()");
			int rate = native_rate(mSession);
			return rate > 0 ? rate * 1000 : DEFAULT_SAMPLING_RATE;
		}
	}

	public int getWaveForm(byte[] waveform) throws IllegalStateException {
		synchronized (mStateLock) {
			if (mState != STATE_ENABLED)
				throw new IllegalStateException("getWaveForm() called in wrong state: " + mState);
			if (waveform == null || waveform.length != mCaptureSize)
				return ERROR_BAD_VALUE;
			native_capture(mSession, waveform, mCaptureSize, mScalingMode == SCALING_MODE_NORMALIZED);
			return SUCCESS;
		}
	}

	public int getFft(byte[] fft) throws IllegalStateException {
		synchronized (mStateLock) {
			if (mState != STATE_ENABLED)
				throw new IllegalStateException("getFft() called in wrong state: " + mState);
			if (fft == null || fft.length != mCaptureSize)
				return ERROR_BAD_VALUE;
			byte[] waveform = new byte[mCaptureSize];
			native_capture(mSession, waveform, mCaptureSize, mScalingMode == SCALING_MODE_NORMALIZED);
			transform(waveform, fft);
			return SUCCESS;
		}
	}

	/* AOSP Visualizer::doFft(): the real part of the first and of the middle frequency, then real and imaginary part of
	 * the ones between. Its fixed point transform divides by the number of samples; the scale here is what is left of its
	 * shifts, and like there a part that does not fit into a byte is halved until it does. */
	private static void transform(byte[] waveform, byte[] fft) {
		int n = waveform.length;
		float[] re = new float[n], im = new float[n];
		int bits = Integer.numberOfTrailingZeros(n);
		for (int i = 0; i < n; i++)
			re[Integer.reverse(i) >>> (32 - bits)] = ((waveform[i] & 0xff) - 128) * 8.f / n;
		for (int size = 2; size <= n; size *= 2) {
			for (int k = 0; k < size / 2; k++) {
				double angle = -2 * Math.PI * k / size;
				float c = (float)Math.cos(angle), s = (float)Math.sin(angle);
				for (int a = k; a < n; a += size) {
					int b = a + size / 2;
					float x = re[b] * c - im[b] * s, y = re[b] * s + im[b] * c;
					re[b] = re[a] - x;
					im[b] = im[a] - y;
					re[a] += x;
					im[a] += y;
				}
			}
		}
		fft[0] = toByte(re[0]);
		fft[1] = toByte(re[n / 2]);
		for (int i = 1; i < n / 2; i++) {
			fft[i * 2] = toByte(re[i]);
			fft[i * 2 + 1] = toByte(im[i]);
		}
	}

	private static byte toByte(float value) {
		int v = Math.round(value);
		while (v > 127 || v < -128)
			v >>= 1;
		return (byte)v;
	}

	public static final class MeasurementPeakRms {
		public int mPeak;
		public int mRms;
	}

	public int getMeasurementPeakRms(MeasurementPeakRms measurement) {
		if (measurement == null) {
			Log.e(TAG, "Cannot store measurements in a null object");
			return ERROR_BAD_VALUE;
		}
		synchronized (mStateLock) {
			if (mState != STATE_ENABLED)
				throw new IllegalStateException("getMeasurementPeakRms() called in wrong state: " + mState);
			if ((mMeasurementMode & MEASUREMENT_MODE_PEAK_RMS) == 0)
				return ERROR_INVALID_OPERATION;
			int[] values = new int[2];
			native_measure(mSession, values);
			measurement.mPeak = values[0];
			measurement.mRms = values[1];
			return SUCCESS;
		}
	}

	public interface OnDataCaptureListener {
		void onWaveFormDataCapture(Visualizer visualizer, byte[] waveform, int samplingRate);

		void onFftDataCapture(Visualizer visualizer, byte[] fft, int samplingRate);
	}

	/* rate in millihertz */
	public int setDataCaptureListener(OnDataCaptureListener listener, int rate, boolean waveform, boolean fft) {
		synchronized (mStateLock) {
			if (mState == STATE_UNINITIALIZED)
				return ERROR_NO_INIT;
			if (listener == null) { // AOSP: nothing is captured without a listener
				waveform = false;
				fft = false;
			} else if (rate <= 0 || rate > CAPTURE_RATE_MAX) {
				return ERROR_BAD_VALUE;
			}
			mCaptureListener = listener;
			mCaptureInterval = rate > 0 ? 1000000 / rate : 0;
			mCaptureWaveform = waveform;
			mCaptureFft = fft;
			schedule();
			return SUCCESS;
		}
	}

	/* with mStateLock held */
	private void schedule() {
		mHandler.removeCallbacks(mCapture);
		if (mState == STATE_ENABLED && mCaptureListener != null && (mCaptureWaveform || mCaptureFft))
			mHandler.postDelayed(mCapture, mCaptureInterval);
	}

	private void capture() {
		OnDataCaptureListener listener;
		byte[] waveform, fft = null;
		boolean wantsWaveform;
		int rate;
		synchronized (mStateLock) {
			if (mState != STATE_ENABLED || mCaptureListener == null)
				return;
			schedule();
			listener = mCaptureListener;
			wantsWaveform = mCaptureWaveform;
			waveform = new byte[mCaptureSize];
			native_capture(mSession, waveform, mCaptureSize, mScalingMode == SCALING_MODE_NORMALIZED);
			if (mCaptureFft) {
				fft = new byte[mCaptureSize];
				transform(waveform, fft);
			}
			rate = getSamplingRate();
		}
		if (wantsWaveform)
			listener.onWaveFormDataCapture(this, waveform, rate);
		if (fft != null)
			listener.onFftDataCapture(this, fft, rate);
	}

	public interface OnServerDiedListener {
		void onServerDied();
	}

	public int setServerDiedListener(OnServerDiedListener listener) {
		synchronized (mStateLock) {
			mServerDiedListener = listener;
		}
		return SUCCESS;
	}

	private static native void native_setCapturing(int session, boolean capturing);
	private static native void native_capture(int session, byte[] waveform, int count, boolean normalized);
	private static native void native_measure(int session, int[] peakAndRms);
	private static native int native_rate(int session);
}
