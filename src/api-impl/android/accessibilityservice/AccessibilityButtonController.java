package android.accessibilityservice;

import android.os.Handler;
import java.util.Objects;

/* AOSP AccessibilityButtonController without a service connection (see AccessibilityService): there is no accessibility
 * button, so its callbacks are never called */
public final class AccessibilityButtonController {

	AccessibilityButtonController() {}

	public boolean isAccessibilityButtonAvailable() {
		return false;
	}

	public void registerAccessibilityButtonCallback(AccessibilityButtonCallback callback) {
		Objects.requireNonNull(callback);
	}

	public void registerAccessibilityButtonCallback(AccessibilityButtonCallback callback, Handler handler) {
		Objects.requireNonNull(callback);
		Objects.requireNonNull(handler);
	}

	public void unregisterAccessibilityButtonCallback(AccessibilityButtonCallback callback) {
		Objects.requireNonNull(callback);
	}

	public static abstract class AccessibilityButtonCallback {
		public void onClicked(AccessibilityButtonController controller) {}

		public void onAvailabilityChanged(AccessibilityButtonController controller, boolean available) {}
	}
}
