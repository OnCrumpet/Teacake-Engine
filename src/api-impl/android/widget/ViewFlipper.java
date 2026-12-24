package android.widget;

import android.content.Context;
import android.content.res.TypedArray;
import android.util.AttributeSet;

/** AOSP ViewFlipper: shows its children in turn */
public class ViewFlipper extends ViewAnimator {
	private static final int DEFAULT_INTERVAL = 3000;

	private int mFlipInterval = DEFAULT_INTERVAL;
	private boolean mAutoStart = false;
	private boolean mRunning = false;
	private boolean mStarted = false;
	private boolean mVisible = false;

	private final Runnable mFlipRunnable = new Runnable() {
		@Override
		public void run() {
			if (mRunning) {
				showNext();
				postDelayed(mFlipRunnable, mFlipInterval);
			}
		}
	};

	public ViewFlipper(Context context) {
		this(context, null);
	}

	public ViewFlipper(Context context, AttributeSet attrs) {
		super(context, attrs);
		if (attrs != null) {
			TypedArray a = context.obtainStyledAttributes(attrs, new int[] {android.R.attr.flipInterval, android.R.attr.autoStart});
			mFlipInterval = a.getInt(0, DEFAULT_INTERVAL);
			mAutoStart = a.getBoolean(1, false);
			a.recycle();
		}
	}

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		mVisible = getWindowVisibility() == VISIBLE;
		if (mAutoStart)
			startFlipping();
		else
			updateRunning();
	}

	@Override
	protected void onDetachedFromWindow() {
		super.onDetachedFromWindow();
		mVisible = false;
		updateRunning();
	}

	@Override
	protected void onWindowVisibilityChanged(int visibility) {
		super.onWindowVisibilityChanged(visibility);
		mVisible = visibility == VISIBLE;
		updateRunning();
	}

	public void setFlipInterval(int milliseconds) {
		mFlipInterval = milliseconds;
	}

	public int getFlipInterval() {
		return mFlipInterval;
	}

	public void startFlipping() {
		mStarted = true;
		updateRunning();
	}

	public void stopFlipping() {
		mStarted = false;
		updateRunning();
	}

	public boolean isFlipping() {
		return mStarted;
	}

	public void setAutoStart(boolean autoStart) {
		mAutoStart = autoStart;
	}

	public boolean isAutoStart() {
		return mAutoStart;
	}

	private void updateRunning() {
		boolean running = mVisible && mStarted;
		if (running != mRunning) {
			mRunning = running;
			removeCallbacks(mFlipRunnable);
			if (running)
				postDelayed(mFlipRunnable, mFlipInterval);
		}
	}
}
