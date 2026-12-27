package android.accessibilityservice;

import android.os.Handler;

/* AOSP FingerprintGestureController without a fingerprint reader: its callbacks are never called */
public final class FingerprintGestureController {

	public static final int FINGERPRINT_GESTURE_SWIPE_RIGHT = 1;
	public static final int FINGERPRINT_GESTURE_SWIPE_LEFT = 2;
	public static final int FINGERPRINT_GESTURE_SWIPE_UP = 4;
	public static final int FINGERPRINT_GESTURE_SWIPE_DOWN = 8;

	FingerprintGestureController() {}

	public boolean isGestureDetectionAvailable() {
		return false;
	}

	public void registerFingerprintGestureCallback(FingerprintGestureCallback callback, Handler handler) {}

	public void unregisterFingerprintGestureCallback(FingerprintGestureCallback callback) {}

	public abstract static class FingerprintGestureCallback {
		public void onGestureDetectionAvailabilityChanged(boolean available) {}

		public void onGestureDetected(int gesture) {}
	}
}
