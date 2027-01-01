package android.accessibilityservice;

import android.app.Service;
import android.content.Intent;
import android.graphics.Region;
import android.os.Handler;
import android.os.IBinder;
import android.util.ArrayMap;
import android.util.SparseArray;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import android.graphics.ColorSpace;
import android.hardware.HardwareBuffer;

/* AOSP AccessibilityService (core/java/android/accessibilityservice/AccessibilityService.java) as it behaves while
 * the system has not connected it: mConnectionId is unset, so AccessibilityInteractionClient finds no connection.
 * ATL has no accessibility manager that binds such a service, so onServiceConnected()/onAccessibilityEvent() are
 * never called and the calls that need the connection answer with null, false or an empty list, as the AOSP code does. */
public abstract class AccessibilityService extends Service {
	// constants of API 36 that native code and reflection look up by name
	public static final int GESTURE_2_FINGER_DOUBLE_TAP = 20;
	public static final int GESTURE_2_FINGER_DOUBLE_TAP_AND_HOLD = 40;
	public static final int GESTURE_2_FINGER_SINGLE_TAP = 19;
	public static final int GESTURE_2_FINGER_SWIPE_DOWN = 26;
	public static final int GESTURE_2_FINGER_SWIPE_LEFT = 27;
	public static final int GESTURE_2_FINGER_SWIPE_RIGHT = 28;
	public static final int GESTURE_2_FINGER_SWIPE_UP = 25;
	public static final int GESTURE_2_FINGER_TRIPLE_TAP = 21;
	public static final int GESTURE_2_FINGER_TRIPLE_TAP_AND_HOLD = 43;
	public static final int GESTURE_3_FINGER_DOUBLE_TAP = 23;
	public static final int GESTURE_3_FINGER_DOUBLE_TAP_AND_HOLD = 41;
	public static final int GESTURE_3_FINGER_SINGLE_TAP = 22;
	public static final int GESTURE_3_FINGER_SINGLE_TAP_AND_HOLD = 44;
	public static final int GESTURE_3_FINGER_SWIPE_DOWN = 30;
	public static final int GESTURE_3_FINGER_SWIPE_LEFT = 31;
	public static final int GESTURE_3_FINGER_SWIPE_RIGHT = 32;
	public static final int GESTURE_3_FINGER_SWIPE_UP = 29;
	public static final int GESTURE_3_FINGER_TRIPLE_TAP = 24;
	public static final int GESTURE_3_FINGER_TRIPLE_TAP_AND_HOLD = 45;
	public static final int GESTURE_4_FINGER_DOUBLE_TAP = 38;
	public static final int GESTURE_4_FINGER_DOUBLE_TAP_AND_HOLD = 42;
	public static final int GESTURE_4_FINGER_SINGLE_TAP = 37;
	public static final int GESTURE_4_FINGER_SWIPE_DOWN = 34;
	public static final int GESTURE_4_FINGER_SWIPE_LEFT = 35;
	public static final int GESTURE_4_FINGER_SWIPE_RIGHT = 36;
	public static final int GESTURE_4_FINGER_SWIPE_UP = 33;
	public static final int GESTURE_4_FINGER_TRIPLE_TAP = 39;
	public static final int GESTURE_DOUBLE_TAP = 17;
	public static final int GESTURE_DOUBLE_TAP_AND_HOLD = 18;
	public static final int GESTURE_SWIPE_DOWN = 2;
	public static final int GESTURE_SWIPE_DOWN_AND_LEFT = 15;
	public static final int GESTURE_SWIPE_DOWN_AND_RIGHT = 16;
	public static final int GESTURE_SWIPE_DOWN_AND_UP = 8;
	public static final int GESTURE_SWIPE_LEFT = 3;
	public static final int GESTURE_SWIPE_LEFT_AND_DOWN = 10;
	public static final int GESTURE_SWIPE_LEFT_AND_RIGHT = 5;
	public static final int GESTURE_SWIPE_LEFT_AND_UP = 9;
	public static final int GESTURE_SWIPE_RIGHT = 4;
	public static final int GESTURE_SWIPE_RIGHT_AND_DOWN = 12;
	public static final int GESTURE_SWIPE_RIGHT_AND_LEFT = 6;
	public static final int GESTURE_SWIPE_RIGHT_AND_UP = 11;
	public static final int GESTURE_SWIPE_UP = 1;
	public static final int GESTURE_SWIPE_UP_AND_DOWN = 7;
	public static final int GESTURE_SWIPE_UP_AND_LEFT = 13;
	public static final int GESTURE_SWIPE_UP_AND_RIGHT = 14;
	public static final int GESTURE_UNKNOWN = 0;
	public static final int GLOBAL_ACTION_MEDIA_PLAY_PAUSE = 22;
	public static final int GLOBAL_ACTION_MENU = 21;
	public static final int SHOW_MODE_AUTO = 0;
	public static final int SHOW_MODE_HIDDEN = 1;
	public static final int SHOW_MODE_IGNORE_HARD_KEYBOARD = 2;

	public static final String SERVICE_INTERFACE = "android.accessibilityservice.AccessibilityService";
	public static final String SERVICE_META_DATA = "android.accessibilityservice";

	public static final int GLOBAL_ACTION_BACK = 1;
	public static final int GLOBAL_ACTION_HOME = 2;
	public static final int GLOBAL_ACTION_RECENTS = 3;
	public static final int GLOBAL_ACTION_NOTIFICATIONS = 4;
	public static final int GLOBAL_ACTION_QUICK_SETTINGS = 5;
	public static final int GLOBAL_ACTION_POWER_DIALOG = 6;
	public static final int GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN = 7;
	public static final int GLOBAL_ACTION_LOCK_SCREEN = 8;
	public static final int GLOBAL_ACTION_TAKE_SCREENSHOT = 9;
	public static final int GLOBAL_ACTION_KEYCODE_HEADSETHOOK = 10;
	public static final int GLOBAL_ACTION_ACCESSIBILITY_BUTTON = 11;
	public static final int GLOBAL_ACTION_ACCESSIBILITY_BUTTON_CHOOSER = 12;
	public static final int GLOBAL_ACTION_ACCESSIBILITY_SHORTCUT = 13;
	public static final int GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS = 14;
	public static final int GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE = 15;
	public static final int GLOBAL_ACTION_DPAD_UP = 16;
	public static final int GLOBAL_ACTION_DPAD_DOWN = 17;
	public static final int GLOBAL_ACTION_DPAD_LEFT = 18;
	public static final int GLOBAL_ACTION_DPAD_RIGHT = 19;
	public static final int GLOBAL_ACTION_DPAD_CENTER = 20;

	private AccessibilityServiceInfo mInfo;

	public abstract void onAccessibilityEvent(AccessibilityEvent event);

	public abstract void onInterrupt();

	protected void onServiceConnected() {}

	protected boolean onKeyEvent(KeyEvent event) {
		return false;
	}

	@Deprecated
	protected boolean onGesture(int gestureId) {
		return false;
	}

	public void onMotionEvent(MotionEvent event) {}

	public void onSystemActionsChanged() {}

	public final List<AccessibilityNodeInfo.AccessibilityAction> getSystemActions() {
		return new ArrayList<AccessibilityNodeInfo.AccessibilityAction>();
	}

	/* the cache of nodes belongs to the connection */
	public boolean setCacheEnabled(boolean enabled) {
		return false;
	}

	public boolean isCacheEnabled() {
		return false;
	}

	public boolean clearCache() {
		return false;
	}

	public boolean clearCachedSubtree(AccessibilityNodeInfo node) {
		return false;
	}

	public boolean isNodeInCache(AccessibilityNodeInfo node) {
		return false;
	}

	public void setAccessibilityFocusAppearance(int strokeWidth, int color) {}

	public void setGestureDetectionPassthroughRegion(int displayId, Region region) {}

	public void setTouchExplorationPassthroughRegion(int displayId, Region region) {}

	public void setAnimationScale(float scale) {}

	public final SparseArray<List<AccessibilityWindowInfo>> getWindowsOnAllDisplays() {
		return new SparseArray<List<AccessibilityWindowInfo>>();
	}

	public List<AccessibilityWindowInfo> getWindows() {
		return new ArrayList<AccessibilityWindowInfo>();
	}

	public AccessibilityNodeInfo getRootInActiveWindow() {
		return getRootInActiveWindow(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID);
	}

	/* ATL: no window content is exposed to accessibility services */
	public AccessibilityNodeInfo getRootInActiveWindow(int prefetchingStrategy) {
		return null;
	}

	public AccessibilityNodeInfo findFocus(int focus) {
		return null;
	}

	public final void disableSelf() {}

	public final boolean dispatchGesture(GestureDescription gesture, GestureResultCallback callback, Handler handler) {
		return false;
	}

	public final boolean performGlobalAction(int action) {
		return false;
	}

	public final AccessibilityServiceInfo getServiceInfo() {
		return null; // no connection: AOSP returns null, not mInfo
	}

	public final void setServiceInfo(AccessibilityServiceInfo info) {
		mInfo = info;
	}

	public final IBinder onBind(Intent intent) {
		return null; // the system's accessibility manager is the only caller that gets the client wrapper
	}

	public static abstract class GestureResultCallback {
		public void onCompleted(GestureDescription gestureDescription) {}

		public void onCancelled(GestureDescription gestureDescription) {}
	}

	public static final int ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR = 1;
	public static final int ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS = 2;
	public static final int ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT = 3;
	public static final int ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY = 4;
	public static final int ERROR_TAKE_SCREENSHOT_INVALID_WINDOW = 5;
	public static final int ERROR_TAKE_SCREENSHOT_SECURE_WINDOW = 6;

	private InputMethod mInputMethod;

	/* AOSP onCreateInputMethod() */
	public InputMethod onCreateInputMethod() {
		return new InputMethod(this);
	}

	/* AOSP getInputMethod(): set when the system connected the service with the input-method flag, else null */
	public final InputMethod getInputMethod() {
		return mInputMethod;
	}

	/* AOSP takeScreenshot(): the service connection takes it; ATL never connects an accessibility service to a system
	 * server, so (connection == null) the failure is reported on the executor */
	public void takeScreenshot(int displayId, Executor executor, TakeScreenshotCallback callback) {
		java.util.Objects.requireNonNull(executor, "executor cannot be null");
		java.util.Objects.requireNonNull(callback, "callback cannot be null");
		executor.execute(() -> callback.onFailure(ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR));
	}

	/* AOSP takeScreenshotOfWindow(): the interaction client without a connection fails the same way */
	public void takeScreenshotOfWindow(int accessibilityWindowId, Executor executor, TakeScreenshotCallback callback) {
		java.util.Objects.requireNonNull(executor, "executor cannot be null");
		java.util.Objects.requireNonNull(callback, "callback cannot be null");
		executor.execute(() -> callback.onFailure(ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR));
	}

	public interface TakeScreenshotCallback {
		void onSuccess(ScreenshotResult screenshot);
		void onFailure(int errorCode);
	}

	public static final class ScreenshotResult {
		private final HardwareBuffer mHardwareBuffer;
		private final ColorSpace mColorSpace;
		private final long mTimestamp;

		public ScreenshotResult(HardwareBuffer hardwareBuffer, ColorSpace colorSpace, long timestamp) {
			java.util.Objects.requireNonNull(hardwareBuffer, "hardwareBuffer cannot be null");
			java.util.Objects.requireNonNull(colorSpace, "colorSpace cannot be null");
			mHardwareBuffer = hardwareBuffer;
			mColorSpace = colorSpace;
			mTimestamp = timestamp;
		}

		public ColorSpace getColorSpace() {
			return mColorSpace;
		}

		public HardwareBuffer getHardwareBuffer() {
			return mHardwareBuffer;
		}

		public long getTimestamp() {
			return mTimestamp;
		}
	}

	private final Object mLock = new Object();
	private SoftKeyboardController mSoftKeyboardController;
	private FingerprintGestureController mFingerprintGestureController;
	private final SparseArray<MagnificationController> mMagnificationControllers = new SparseArray<>(0);
	private final SparseArray<AccessibilityButtonController> mAccessibilityButtonControllers = new SparseArray<>(0);

	public final SoftKeyboardController getSoftKeyboardController() {
		synchronized (mLock) {
			if (mSoftKeyboardController == null)
				mSoftKeyboardController = new SoftKeyboardController();
			return mSoftKeyboardController;
		}
	}

	public final MagnificationController getMagnificationController() {
		return getMagnificationController(android.view.Display.DEFAULT_DISPLAY);
	}

	public final MagnificationController getMagnificationController(int displayId) {
		synchronized (mLock) {
			MagnificationController controller = mMagnificationControllers.get(displayId);
			if (controller == null) {
				controller = new MagnificationController();
				mMagnificationControllers.put(displayId, controller);
			}
			return controller;
		}
	}

	public final FingerprintGestureController getFingerprintGestureController() {
		synchronized (mLock) {
			if (mFingerprintGestureController == null)
				mFingerprintGestureController = new FingerprintGestureController();
			return mFingerprintGestureController;
		}
	}

	public final AccessibilityButtonController getAccessibilityButtonController() {
		return getAccessibilityButtonController(android.view.Display.DEFAULT_DISPLAY);
	}

	public final AccessibilityButtonController getAccessibilityButtonController(int displayId) {
		synchronized (mLock) {
			AccessibilityButtonController controller = mAccessibilityButtonControllers.get(displayId);
			if (controller == null) {
				controller = new AccessibilityButtonController();
				mAccessibilityButtonControllers.put(displayId, controller);
			}
			return controller;
		}
	}

	/* the listeners are kept only to tell whether one was added; without a connection none is ever called */
	public static final class SoftKeyboardController {
		public static final int ENABLE_IME_SUCCESS = 0;
		public static final int ENABLE_IME_FAIL_BY_ADMIN = 1;
		public static final int ENABLE_IME_FAIL_UNKNOWN = 2;

		private final ArrayMap<OnShowModeChangedListener, Handler> mListeners = new ArrayMap<>();

		SoftKeyboardController() {}

		public void addOnShowModeChangedListener(OnShowModeChangedListener listener) {
			addOnShowModeChangedListener(listener, null);
		}

		public void addOnShowModeChangedListener(OnShowModeChangedListener listener, Handler handler) {
			synchronized (mListeners) {
				mListeners.put(listener, handler);
			}
		}

		public boolean removeOnShowModeChangedListener(OnShowModeChangedListener listener) {
			synchronized (mListeners) {
				boolean hasKey = mListeners.containsKey(listener);
				mListeners.remove(listener);
				return hasKey;
			}
		}

		public int getShowMode() {
			return SHOW_MODE_AUTO;
		}

		public boolean setShowMode(int showMode) {
			return false;
		}

		public boolean switchToInputMethod(String imeId) {
			return false;
		}

		public int setInputMethodEnabled(String imeId, boolean enabled) {
			return ENABLE_IME_FAIL_UNKNOWN;
		}

		public interface OnShowModeChangedListener {
			void onShowModeChanged(SoftKeyboardController controller, int showMode);
		}
	}

	public static final class MagnificationController {
		private final ArrayMap<OnMagnificationChangedListener, Handler> mListeners = new ArrayMap<>();

		MagnificationController() {}

		public void addListener(OnMagnificationChangedListener listener) {
			addListener(listener, null);
		}

		public void addListener(OnMagnificationChangedListener listener, Handler handler) {
			synchronized (mListeners) {
				mListeners.put(listener, handler);
			}
		}

		public boolean removeListener(OnMagnificationChangedListener listener) {
			synchronized (mListeners) {
				boolean hasKey = mListeners.containsKey(listener);
				mListeners.remove(listener);
				return hasKey;
			}
		}

		public MagnificationConfig getMagnificationConfig() {
			return null;
		}

		@Deprecated
		public float getScale() {
			return 1.0f;
		}

		@Deprecated
		public float getCenterX() {
			return 0.0f;
		}

		@Deprecated
		public float getCenterY() {
			return 0.0f;
		}

		@Deprecated
		public Region getMagnificationRegion() {
			return new Region();
		}

		public Region getCurrentMagnificationRegion() {
			return new Region();
		}

		public boolean reset(boolean animate) {
			return false;
		}

		public boolean resetCurrentMagnification(boolean animate) {
			return false;
		}

		public boolean setMagnificationConfig(MagnificationConfig config, boolean animate) {
			return false;
		}

		@Deprecated
		public boolean setScale(float scale, boolean animate) {
			return false;
		}

		@Deprecated
		public boolean setCenter(float centerX, float centerY, boolean animate) {
			return false;
		}

		public interface OnMagnificationChangedListener {
			@Deprecated
			void onMagnificationChanged(MagnificationController controller, Region region, float scale, float centerX, float centerY);

			default void onMagnificationChanged(MagnificationController controller, Region region, MagnificationConfig config) {
				if (config.getMode() == MagnificationConfig.MAGNIFICATION_MODE_FULLSCREEN)
					onMagnificationChanged(controller, region, config.getScale(), config.getCenterX(), config.getCenterY());
			}
		}
	}
}
