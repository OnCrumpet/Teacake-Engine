package android.graphics.drawable;

import android.atl.AnimatedImage;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.Picture;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;
import com.android.internal.R;
import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

/* AOSP android.graphics.drawable.AnimatedImageDrawable: what ImageDecoder makes of an animated GIF or WebP
 * (android.atl.AnimatedImage). The one of the public constructor is empty until inflate(). As in AOSP the animation
 * starts with start() and only goes on while it is drawn. The next frame is composed ahead on a thread of its own, so
 * a large picture does not hold up the app. */
public class AnimatedImageDrawable extends Drawable implements Animatable2 {

	public static final int REPEAT_INFINITE = -1;
	@Deprecated
	public static final int LOOP_INFINITE = REPEAT_INFINITE;
	private static final int REPEAT_UNDEFINED = -2;

	private static final ExecutorService sDecoder = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "AnimatedImageThread");
		thread.setDaemon(true);
		return thread;
	});

	private AnimatedImage mImage; /* null: empty */
	private int mIntrinsicWidth, mIntrinsicHeight;
	private Rect mSource; /* the cropped part of the image, null: all */
	private Picture mPostProcessed; /* drawn over each frame */
	private Bitmap mResult, mComposed; /* mResult is made of mComposed */
	private final Paint mPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

	private Bitmap mShown; /* the frame mIndex */
	private int mIndex;
	private int mDuration;
	private Bitmap mNext; /* the one after it, once mNextReady */
	private int mNextDuration;
	private boolean mNextReady;
	private boolean mNextAsked;
	private boolean mWaiting; /* the time for the next frame has come before the frame */
	private int mGeneration; /* counts the restarts: a frame asked for before one is of no use */

	private boolean mStarting;
	private boolean mRunning;
	private long mFrameEnd;
	private int mRepeated;
	private int mRepeatCount = REPEAT_UNDEFINED;
	private boolean mAutoMirrored;
	private Handler mHandler;
	private final Runnable mRunnable = this::invalidateSelf;
	private ArrayList<Animatable2.AnimationCallback> mAnimationCallbacks = null;

	public AnimatedImageDrawable() {}

	/** @hide width, height: the size asked for; crop: a part of that, or null */
	public AnimatedImageDrawable(AnimatedImage image, int width, int height, Rect crop, Picture postProcessed) {
		mImage = image;
		mIntrinsicWidth = width;
		mIntrinsicHeight = height;
		if (crop != null) {
			float sx = (float)image.getWidth() / width, sy = (float)image.getHeight() / height;
			mSource = new Rect(Math.round(crop.left * sx), Math.round(crop.top * sy), Math.round(crop.right * sx), Math.round(crop.bottom * sy));
			mIntrinsicWidth = crop.width();
			mIntrinsicHeight = crop.height();
		}
		mPostProcessed = postProcessed;
		mShown = Bitmap.createBitmap(image.getWidth(), image.getHeight(), Bitmap.Config.ARGB_8888);
		showFirst();
	}

	private static void fill(Bitmap bitmap, AnimatedImage image) {
		int width = image.getWidth();
		bitmap.setPixels(image.next(), 0, width, 0, 0, width, image.getHeight());
	}

	private void showFirst() {
		synchronized (mImage) {
			mGeneration++;
			mImage.rewind();
			fill(mShown, mImage);
			mDuration = mImage.getDuration();
		}
		mIndex = 0;
		mComposed = null;
		mNextReady = mNextAsked = false;
	}

	private void askForNext() {
		if (mNextAsked)
			return;
		mNextAsked = true;
		mNextReady = false;
		final int generation = mGeneration;
		final Bitmap target = mNext != null ? mNext : Bitmap.createBitmap(mImage.getWidth(), mImage.getHeight(), Bitmap.Config.ARGB_8888);
		mNext = null;
		sDecoder.execute(() -> {
			final int duration;
			synchronized (mImage) {
				if (generation != mGeneration)
					return;
				fill(target, mImage);
				duration = mImage.getDuration();
			}
			getHandler().post(() -> {
				if (generation != mGeneration)
					return;
				mNext = target;
				mNextDuration = duration;
				mNextReady = true;
				if (mWaiting) {
					mWaiting = false;
					invalidateSelf();
				}
			});
		});
	}

	/* the frame for this moment becomes mShown */
	private void advance(long now) {
		if (mStarting) {
			mStarting = false;
			if (mIndex != 0)
				showFirst();
			mRepeated = 0;
			mFrameEnd = now + mDuration;
			postOnAnimationStart();
		} else if (now >= mFrameEnd) {
			boolean last = mIndex == mImage.getFrameCount() - 1;
			int repeats = getRepeatCount();
			if (last && repeats != REPEAT_INFINITE && mRepeated >= repeats) {
				mRunning = false;
				postOnAnimationEnd();
				return;
			}
			if (!mNextReady) {
				askForNext();
				mWaiting = true;
				return;
			}
			Bitmap old = mShown;
			mShown = mNext;
			mComposed = null;
			mNext = old;
			mNextReady = mNextAsked = false;
			mDuration = mNextDuration;
			if (last) {
				mIndex = 0;
				mRepeated++;
			} else {
				mIndex++;
			}
			/* keep to the rhythm, but don't catch up on frames that were not drawn */
			mFrameEnd = Math.max(mFrameEnd + mDuration, now + 1);
			if (mFrameEnd < now + mDuration / 2)
				mFrameEnd = now + mDuration;
		}
		askForNext();
		unscheduleSelf(mRunnable);
		scheduleSelf(mRunnable, mFrameEnd);
	}

	@Override
	public void draw(Canvas canvas) {
		if (mImage == null)
			throw new IllegalStateException("called draw on empty AnimatedImageDrawable");
		if (mRunning)
			advance(SystemClock.uptimeMillis());
		Rect bounds = getBounds();
		boolean mirror = mAutoMirrored && getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
		int count = canvas.save();
		if (mirror)
			canvas.scale(-1, 1, bounds.exactCenterX(), 0);
		if (mPostProcessed == null) {
			canvas.drawBitmap(mShown, mSource, bounds, mPaint);
		} else {
			/* the post processor may erase parts of the picture, so it gets a picture of its own to draw on */
			Rect whole = new Rect(0, 0, mPostProcessed.getWidth(), mPostProcessed.getHeight());
			if (mComposed != mShown) {
				mResult = Bitmap.createBitmap(whole.width(), whole.height(), Bitmap.Config.ARGB_8888);
				Canvas result = new Canvas(mResult);
				result.drawBitmap(mShown, mSource, whole, new Paint(Paint.FILTER_BITMAP_FLAG));
				mPostProcessed.draw(result);
				mComposed = mShown;
			}
			canvas.drawBitmap(mResult, null, bounds, mPaint);
		}
		canvas.restoreToCount(count);
	}

	public void setRepeatCount(int repeatCount) {
		if (repeatCount < REPEAT_INFINITE)
			throw new IllegalArgumentException("invalid value passed to setRepeatCount" + repeatCount);
		mRepeatCount = repeatCount;
	}

	@Deprecated
	public void setLoopCount(int loopCount) {
		setRepeatCount(loopCount);
	}

	public int getRepeatCount() {
		if (mImage == null)
			throw new IllegalStateException("called getRepeatCount on empty AnimatedImageDrawable");
		return mRepeatCount == REPEAT_UNDEFINED ? mImage.getRepeatCount() : mRepeatCount;
	}

	@Deprecated
	public int getLoopCount(int loopCount) {
		return getRepeatCount();
	}

	@Override
	public void inflate(Resources r, XmlPullParser parser, AttributeSet attrs, Resources.Theme theme) throws XmlPullParserException, IOException {
		super.inflate(r, parser, attrs, theme);
		TypedArray a = obtainAttributes(r, theme, attrs, R.styleable.AnimatedImageDrawable);
		try {
			int src = a.getResourceId(R.styleable.AnimatedImageDrawable_src, 0);
			Drawable drawable = src != 0 ? ImageDecoder.decodeDrawable(ImageDecoder.createSource(r, src)) : null;
			if (!(drawable instanceof AnimatedImageDrawable))
				throw new XmlPullParserException(a.getPositionDescription() + ": <animated-image> requires a valid 'src' attribute");
			AnimatedImageDrawable other = (AnimatedImageDrawable)drawable;
			mImage = other.mImage;
			mShown = other.mShown;
			mDuration = other.mDuration;
			mIntrinsicWidth = other.mIntrinsicWidth;
			mIntrinsicHeight = other.mIntrinsicHeight;
			mAutoMirrored = a.getBoolean(R.styleable.AnimatedImageDrawable_autoMirrored, mAutoMirrored);
			int repeatCount = a.getInt(R.styleable.AnimatedImageDrawable_repeatCount, REPEAT_UNDEFINED);
			if (repeatCount != REPEAT_UNDEFINED)
				setRepeatCount(repeatCount);
			if (a.getBoolean(R.styleable.AnimatedImageDrawable_autoStart, false))
				start();
		} finally {
			a.recycle();
		}
	}

	@Override
	public int getIntrinsicWidth() {
		return mIntrinsicWidth;
	}

	@Override
	public int getIntrinsicHeight() {
		return mIntrinsicHeight;
	}

	@Override
	public void setAlpha(int alpha) {
		if (alpha < 0 || alpha > 255)
			throw new IllegalArgumentException("Alpha must be between 0 and 255! provided " + alpha);
		if (mImage == null)
			throw new IllegalStateException("called setAlpha on empty AnimatedImageDrawable");
		mPaint.setAlpha(alpha);
		invalidateSelf();
	}

	@Override
	public int getAlpha() {
		if (mImage == null)
			throw new IllegalStateException("called getAlpha on empty AnimatedImageDrawable");
		return mPaint.getAlpha();
	}

	@Override
	public void setColorFilter(ColorFilter colorFilter) {
		if (mImage == null)
			throw new IllegalStateException("called setColorFilter on empty AnimatedImageDrawable");
		if (colorFilter != mPaint.getColorFilter()) {
			mPaint.setColorFilter(colorFilter);
			invalidateSelf();
		}
	}

	@Override
	public ColorFilter getColorFilter() {
		return mPaint.getColorFilter();
	}

	@Override
	public int getOpacity() {
		return PixelFormat.TRANSLUCENT;
	}

	@Override
	public void setAutoMirrored(boolean mirrored) {
		if (mAutoMirrored != mirrored) {
			mAutoMirrored = mirrored;
			invalidateSelf();
		}
	}

	@Override
	public final boolean isAutoMirrored() {
		return mAutoMirrored;
	}

	@Override
	public boolean onLayoutDirectionChanged(int layoutDirection) {
		return mAutoMirrored && mImage != null;
	}

	@Override
	public boolean isRunning() {
		if (mImage == null)
			throw new IllegalStateException("called isRunning on empty AnimatedImageDrawable");
		return mRunning;
	}

	@Override
	public void start() {
		if (mImage == null)
			throw new IllegalStateException("called start on empty AnimatedImageDrawable");
		if (!mRunning) {
			mRunning = true;
			mStarting = true;
			invalidateSelf();
		}
	}

	@Override
	public void stop() {
		if (mImage == null)
			throw new IllegalStateException("called stop on empty AnimatedImageDrawable");
		if (mRunning) {
			mRunning = mStarting = mWaiting = false;
			unscheduleSelf(mRunnable);
			postOnAnimationEnd();
		}
	}

	@Override
	public void registerAnimationCallback(Animatable2.AnimationCallback callback) {
		if (callback == null)
			return;
		if (mAnimationCallbacks == null)
			mAnimationCallbacks = new ArrayList<Animatable2.AnimationCallback>();
		if (!mAnimationCallbacks.contains(callback))
			mAnimationCallbacks.add(callback);
	}

	@Override
	public boolean unregisterAnimationCallback(Animatable2.AnimationCallback callback) {
		if (callback == null || mAnimationCallbacks == null || !mAnimationCallbacks.remove(callback))
			return false;
		if (mAnimationCallbacks.isEmpty())
			clearAnimationCallbacks();
		return true;
	}

	@Override
	public void clearAnimationCallbacks() {
		mAnimationCallbacks = null;
	}

	private void postOnAnimationStart() {
		if (mAnimationCallbacks == null)
			return;
		getHandler().post(() -> {
			if (mAnimationCallbacks != null) {
				for (Animatable2.AnimationCallback callback : new ArrayList<>(mAnimationCallbacks))
					callback.onAnimationStart(this);
			}
		});
	}

	private void postOnAnimationEnd() {
		if (mAnimationCallbacks == null)
			return;
		getHandler().post(() -> {
			if (mAnimationCallbacks != null) {
				for (Animatable2.AnimationCallback callback : new ArrayList<>(mAnimationCallbacks))
					callback.onAnimationEnd(this);
			}
		});
	}

	private synchronized Handler getHandler() {
		if (mHandler == null)
			mHandler = new Handler(Looper.getMainLooper());
		return mHandler;
	}
}
