package android.hardware.display;

import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Surface;
import java.util.concurrent.atomic.AtomicInteger;

/* AOSP core/java/android/hardware/display/VirtualDisplay.java. ATL composes no second display, so the only
 * virtual displays are those without a surface, which show nothing on Android either: apps use them to create
 * views (WebViews, mostly) before there is an activity. The members keep AOSP's local state without
 * DisplayManagerGlobal. */
public final class VirtualDisplay {
	private final Display mDisplay;
	private Object mToken;
	private Surface mSurface;

	/* a private display without a surface: its state is off (AOSP VirtualDisplayAdapter) */
	private static final class OffDisplay extends Display {
		private static final AtomicInteger sNextId = new AtomicInteger(DEFAULT_DISPLAY + 2); // AOSP: the ids after the built-in displays

		private final int mId = sNextId.getAndIncrement();
		private final String mName;
		private int mWidth;
		private int mHeight;
		private int mDensityDpi;

		OffDisplay(String name, int width, int height, int densityDpi) {
			mName = name;
			set(width, height, densityDpi);
		}

		void set(int width, int height, int densityDpi) {
			mWidth = width;
			mHeight = height;
			mDensityDpi = densityDpi;
		}

		@Override public int getDisplayId() { return mId; }
		@Override public String getName() { return mName; }
		@Override public int getState() { return STATE_OFF; }
		@Override public int getFlags() { return FLAG_PRIVATE; }
		@Override public int getWidth() { return mWidth; }
		@Override public int getHeight() { return mHeight; }
		@Override public int getRawWidth() { return mWidth; }
		@Override public int getRawHeight() { return mHeight; }

		@Override
		public void getMetrics(DisplayMetrics outMetrics) {
			outMetrics.widthPixels = mWidth;
			outMetrics.heightPixels = mHeight;
			outMetrics.densityDpi = mDensityDpi;
			outMetrics.density = mDensityDpi / (float)DisplayMetrics.DENSITY_DEFAULT;
			outMetrics.scaledDensity = outMetrics.density;
			outMetrics.xdpi = outMetrics.ydpi = mDensityDpi;
		}
	}

	static VirtualDisplay createOff(String name, int width, int height, int densityDpi) {
		return new VirtualDisplay(new OffDisplay(name, width, height, densityDpi), new Object(), null);
	}

	VirtualDisplay(Display display, Object token, Surface surface) {
		mDisplay = display;
		mToken = token;
		mSurface = surface;
	}

	public Display getDisplay() {
		return mDisplay;
	}

	public Surface getSurface() {
		return mSurface;
	}

	public void setSurface(Surface surface) {
		if (mSurface != surface)
			mSurface = surface;
	}

	public void resize(int width, int height, int densityDpi) {
		if (mDisplay instanceof OffDisplay)
			((OffDisplay)mDisplay).set(width, height, densityDpi);
	}

	public void release() {
		mToken = null;
	}

	@Override
	public String toString() {
		return "VirtualDisplay{display=" + mDisplay + ", token=" + mToken + ", surface=" + mSurface + "}";
	}

	/* AOSP VirtualDisplay.Callback */
	public static abstract class Callback {
		public void onPaused() {}

		public void onResumed() {}

		public void onStopped() {}
	}
}
