package android.view;

import android.content.Context;

/** AOSP MotionPredictor: AOSP predicts only for a stylus on devices whose configuration enables it; none here */
public final class MotionPredictor {
	public MotionPredictor(Context context) {
		if (context == null)
			throw new NullPointerException("context");
	}

	public void record(MotionEvent event) {}

	public MotionEvent predict(long predictionTimeNanos) {
		return null;
	}

	public boolean isPredictionAvailable(int deviceId, int source) {
		return false;
	}
}
