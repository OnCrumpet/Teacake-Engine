package android.view;

import android.app.Activity;
import android.atl.GskCanvas;
import android.atl.annotation.Export;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Canvas;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.util.AttributeSet;
import java.util.ArrayList;

public class SurfaceView extends View {

	final ArrayList<SurfaceHolder.Callback> mCallbacks = new ArrayList<SurfaceHolder.Callback>();

	public SurfaceView(Context context) {
		this(context, null);
	}

	public SurfaceView(Context context, AttributeSet attrs) {
		this(context, attrs, 0);
	}

	public SurfaceView(Context context, AttributeSet attrs, int defStyleAttr) {
		this(context, attrs, defStyleAttr, 0);
	}

	public SurfaceView(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes) {
		this(context, attrs, defStyleAttr, defStyleRes, false);
	}

	/** @hide AOSP: disableBackgroundLayer only controls the background layer of the window compositor, which ATL does not have */
	public SurfaceView(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes, boolean disableBackgroundLayer) {
		super(context, attrs, defStyleAttr, defStyleRes);
		setWillNotDraw(true);

		gtk(() -> mSurface.widget = widget); // the SurfaceViewWidget is made on the main thread
		mSurface.atl_format = mRequestedFormat;
	}

	@Export
	private void surfaceChanged(int format, int width, int height) {
		mSurface.atl_width = width;
		mSurface.atl_height = height;
		/* AOSP reports the surface's format, the one requested with SurfaceHolder.setFormat() */
		for (SurfaceHolder.Callback c : getSurfaceCallbacks()) {
			c.surfaceChanged(mSurfaceHolder, mRequestedFormat, width, height);
		}
		/* AOSP: a new or resized surface has nothing drawn on it yet */
		for (SurfaceHolder.Callback c : getSurfaceCallbacks()) {
			if (c instanceof SurfaceHolder.Callback2)
				((SurfaceHolder.Callback2)c).surfaceRedrawNeededAsync(mSurfaceHolder, () -> {});
		}
	}

	/* AOSP: a copy, a callback may add or remove callbacks (SurfaceHolder.removeCallback() in surfaceDestroyed()) */
	private SurfaceHolder.Callback[] getSurfaceCallbacks() {
		SurfaceHolder.Callback[] callbacks;
		synchronized (mCallbacks) {
			callbacks = new SurfaceHolder.Callback[mCallbacks.size()];
			mCallbacks.toArray(callbacks);
		}
		return callbacks;
	}

	private boolean mSurfaceCreated;

	/* called when the widget is realized, or when the window is visible again (onWindowVisibilityChanged) */
	@Export
	private void surfaceCreated() {
		if (mSurfaceCreated)
			return;
		mSurfaceCreated = true;
		native_newSurface(widget);
		updateTranslucent();
		for (SurfaceHolder.Callback c : getSurfaceCallbacks()) {
			c.surfaceCreated(mSurfaceHolder);
		}
	}

	/* AOSP SurfaceView: surfaceDestroyed() before the surface goes away (the view leaves the window or is hidden);
	 * a later surfaceCreated() follows only after it */
	@Export
	private void surfaceDestroyed() {
		if (!mSurfaceCreated)
			return;
		mSurfaceCreated = false;
		for (SurfaceHolder.Callback c : getSurfaceCallbacks()) {
			c.surfaceDestroyed(mSurfaceHolder);
		}
	}

	/* AOSP SurfaceView.onWindowVisibilityChanged(): the surface exists only while the window is visible; when its
	 * activity stops the surface is destroyed, when it starts again a new one is created */
	@Override
	protected void onWindowVisibilityChanged(int visibility) {
		super.onWindowVisibilityChanged(visibility);
		if (visibility != VISIBLE) {
			surfaceDestroyed();
		} else if (!mSurfaceCreated && getWidth() > 0 && getHeight() > 0) {
			surfaceCreated();
			surfaceChanged(mRequestedFormat, surfaceWidth(), surfaceHeight());
		}
	}

	@Override
	protected native long native_constructor(Context context, AttributeSet attrs);

	protected static native void native_setFixedSize(long surfaceView, int width, int height);
	private static native void native_newSurface(long surfaceView);
	protected static native void native_setTranslucent(long surfaceView, boolean translucent);
	protected static native long native_createSnapshot();
	protected static native void native_postSnapshot(long surfaceView, long snapshot, boolean partial, int width, int height);
	private static native boolean native_hasFrame(long surfaceView, int width, int height);

	/* AOSP Surface::lock(): the canvas is cut to the dirty region and the rest of the last frame stays, or the region
	 * becomes the whole surface if there is no last frame of this size */
	static void lockRegion(long widget, GskCanvas canvas, Rect inOutDirty) {
		if (inOutDirty == null)
			return;
		if (native_hasFrame(widget, canvas.width, canvas.height)) {
			if (!inOutDirty.intersect(0, 0, canvas.width, canvas.height))
				inOutDirty.setEmpty();
			canvas.partial = true;
			canvas.clipRect(inOutDirty);
		} else {
			inOutDirty.set(0, 0, canvas.width, canvas.height);
		}
	}

	static void post(long widget, GskCanvas canvas) {
		native_postSnapshot(widget, canvas.snapshot, canvas.partial, canvas.width, canvas.height);
	}
	/* for an EGL window on this view's surface in another process (Surface.Endpoint): the socket for its buffers */
	static native int native_connectRemote(long surfaceView);
	/* the same for a SurfaceTexture: its frames are queued to it (SurfaceTexture.queueBuffer()) */
	static native int native_connectRemoteTexture(android.graphics.SurfaceTexture surfaceTexture);
	/** @hide SurfaceTexture.setDefaultBufferSize(): tells the producers of the SurfaceTexture the new size */
	public static native void native_resizeRemoteTexture(android.graphics.SurfaceTexture surfaceTexture, int width, int height);

	public SurfaceHolder getHolder() {
		return mSurfaceHolder;
	}

	private SurfaceControl mSurfaceControl;

	/* AOSP SurfaceView.getSurfaceControl() (API 29): the layer of this view's surface */
	public SurfaceControl getSurfaceControl() {
		if (mSurfaceControl == null)
			mSurfaceControl = new SurfaceControl(this, null, "SurfaceView");
		return mSurfaceControl;
	}

	/* the layers of SurfaceControl.Transaction, as the next frame of the surface */
	void atl_postLayers(java.util.function.Consumer<Canvas> drawing) {
		int width = surfaceWidth(), height = surfaceHeight();
		if (width <= 0 || height <= 0 || widget == 0)
			return;
		GskCanvas canvas = new GskCanvas(native_createSnapshot());
		canvas.width = width;
		canvas.height = height;
		canvas.clipped = true;
		canvas.offscreen = true;
		canvas.drawRenderNode(new android.graphics.RenderNode("empty")); // a frame without layers is one as well
		drawing.accept(canvas);
		canvas.finishRecording(this);
		post(widget, canvas);
	}

	final Surface mSurface = new Surface();
	/* AOSP SurfaceView: RGB_565 until SurfaceHolder.setFormat() */
	int mRequestedFormat = PixelFormat.RGB_565;

	/* AOSP SurfaceView: the size set with SurfaceHolder.setFixedSize(), -1 for the view's; the frames are scaled to
	 * the view */
	int mRequestedWidth = -1;
	int mRequestedHeight = -1;

	private int surfaceWidth() {
		return mRequestedWidth > 0 && mRequestedHeight > 0 ? mRequestedWidth : getWidth();
	}

	private int surfaceHeight() {
		return mRequestedWidth > 0 && mRequestedHeight > 0 ? mRequestedHeight : getHeight();
	}

	/* AOSP SurfaceView.onMeasure(): a view that may choose its size takes the surface's */
	@Override
	protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
		if (mRequestedWidth < 0) {
			super.onMeasure(widthMeasureSpec, heightMeasureSpec);
			return;
		}
		setMeasuredDimension(resolveSizeAndState(mRequestedWidth, widthMeasureSpec, 0),
		                     resolveSizeAndState(mRequestedHeight, heightMeasureSpec, 0));
	}

	private final SurfaceHolder mSurfaceHolder = new SurfaceHolder() {
		private static final String LOG_TAG = "SurfaceHolder";

		@Override
		public boolean isCreating() {
			//		return mIsCreating;
			return false;
		}

		@Override
		public void addCallback(Callback callback) {
			synchronized (mCallbacks) {
				if (mCallbacks.contains(callback) == false) {
					mCallbacks.add(callback);
				}
			}
		}

		@Override
		public void removeCallback(Callback callback) {
			synchronized (mCallbacks) {
				mCallbacks.remove(callback);
			}
		}

		@Override
		public void setFixedSize(int width, int height) {
			if (mRequestedWidth != width || mRequestedHeight != height) {
				mRequestedWidth = width;
				mRequestedHeight = height;
				gtk(() -> native_setFixedSize(widget, width, height));
				requestLayout();
			}
		}

		@Override
		public void setSizeFromLayout() {
			if (mRequestedWidth != -1 || mRequestedHeight != -1) {
				mRequestedWidth = mRequestedHeight = -1;
				gtk(() -> native_setFixedSize(widget, 0, 0));
				requestLayout();
			}
		}

		@Override
		public void setFormat(int format) {
			// for backward compatibility reason, OPAQUE always means 565 for SurfaceView (AOSP)
			if (format == PixelFormat.OPAQUE)
				format = PixelFormat.RGB_565;
			boolean changed = format != mRequestedFormat;
			mRequestedFormat = format;
			mSurface.atl_format = format;
			if (changed)
				updateTranslucent();
			/* AOSP updateSurface(): a new format of an existing surface is reported at once, also from within
			 * surfaceCreated() (Pocket Paint computes its scale in the second surfaceChanged()) */
			if (changed && mSurfaceCreated && getWidth() > 0 && getHeight() > 0)
				SurfaceView.this.surfaceChanged(format, surfaceWidth(), surfaceHeight());
		}


		/**
		 * @deprecated setType is now ignored.
		 */
		@Override
		@Deprecated
		public void setType(int type) {}

		@Override
		public void setKeepScreenOn(boolean screenOn) {
			//		Message msg = mHandler.obtainMessage(KEEP_SCREEN_ON_MSG);
			//		msg.arg1 = screenOn ? 1 : 0;
			//		mHandler.sendMessage(msg);
		}

		/**
		 * Gets a {@link Canvas} for drawing into the SurfaceView's Surface
		 *
		 * After drawing into the provided {@link Canvas}, the caller must
		 * invoke {@link #unlockCanvasAndPost} to post the new contents to the surface.
		 *
		 * The caller must redraw the entire surface.
		 * @return A canvas for drawing into the surface.
		 */
		@Override
		public Canvas lockCanvas() {
			return internalLockCanvas(null);
		}

		/**
		 * Gets a {@link Canvas} for drawing into the SurfaceView's Surface
		 *
		 * After drawing into the provided {@link Canvas}, the caller must
		 * invoke {@link #unlockCanvasAndPost} to post the new contents to the surface.
		 *
		 * @param inOutDirty A rectangle that represents the dirty region that the caller wants
		 * to redraw.  This function may choose to expand the dirty rectangle if for example
		 * the surface has been resized or if the previous contents of the surface were
		 * not available.  The caller must redraw the entire dirty region as represented
		 * by the contents of the inOutDirty rectangle upon return from this function.
		 * The caller may also pass <code>null</code> instead, in the case where the
		 * entire surface should be redrawn.
		 * @return A canvas for drawing into the surface.
		 */
		@Override
		public Canvas lockCanvas(Rect inOutDirty) {
			return internalLockCanvas(inOutDirty);
		}

		private final Canvas internalLockCanvas(Rect dirty) {
			/*		mSurfaceLock.lock();

					if (DEBUG) Log.i(TAG, "Locking canvas... stopped="
						+ mDrawingStopped + ", win=" + mWindow);

					Canvas c = null;
					if (!mDrawingStopped && mWindow != null) {
					try {
						c = mSurface.lockCanvas(dirty);
					} catch (Exception e) {
						Log.e(LOG_TAG, "Exception locking surface", e);
					}
					}

					if (DEBUG) Log.i(TAG, "Returned canvas: " + c);
					if (c != null) {
					mLastLockTime = SystemClock.uptimeMillis();
					return c;
					}

					// If the Surface is not ready to be drawn, then return null,
					// but throttle calls to this function so it isn't called more
					// than every 100ms.
					long now = SystemClock.uptimeMillis();
					long nextTime = mLastLockTime + 100;
					if (nextTime > now) {
					try {
						Thread.sleep(nextTime-now);
					} catch (InterruptedException e) {
					}
					now = SystemClock.uptimeMillis();
					}
					mLastLockTime = now;
					mSurfaceLock.unlock();
			*/
			if (getWidth() == 0 || getHeight() == 0)
				return null;

			mSurface.atl_awaitFrame();
			GskCanvas canvas = new GskCanvas(native_createSnapshot());
			canvas.width = surfaceWidth();
			canvas.height = surfaceHeight();
			canvas.clipped = true;
			canvas.offscreen = true; // as in Surface.lockCanvas()
			lockRegion(widget, canvas, dirty);
			return canvas;
		}

		/**
		 * Posts the new contents of the {@link Canvas} to the surface and
		 * releases the {@link Canvas}.
		 *
		 * @param canvas The canvas previously obtained from {@link #lockCanvas}.
		 */
		@Override
		public void unlockCanvasAndPost(Canvas canvas) {
			((GskCanvas)canvas).finishRecording(SurfaceView.this); // what the app left saved or clipped
			post(widget, (GskCanvas)canvas);
			//		mSurface.unlockCanvasAndPost(canvas);
			//		mSurfaceLock.unlock();
		}

		@Override
		public Surface getSurface() {
			return mSurface;
		}

		@Override
		public Rect getSurfaceFrame() {
			/* AOSP's mSurfaceFrame */
			return new Rect(0, 0, surfaceWidth(), surfaceHeight());
		}
	};

	/* AOSP SurfaceView.SURFACE_LIFECYCLE_* and setSurfaceLifecycle(): AOSP applies the requested
	 * strategy at the next updateSurface(). ATL's surface is the GTK widget's and follows its
	 * realization, so the request is stored only. */
	public static final int SURFACE_LIFECYCLE_DEFAULT = 0;
	public static final int SURFACE_LIFECYCLE_FOLLOWS_VISIBILITY = 1;
	public static final int SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT = 2;

	private int mRequestedSurfaceLifecycleStrategy = SURFACE_LIFECYCLE_DEFAULT;

	public void setSurfaceLifecycle(int lifecycleStrategy) {
		mRequestedSurfaceLifecycleStrategy = lifecycleStrategy;
	}

	/* AOSP SurfaceView sublayer (WindowManagerPolicyConstants): below the window by default, above it on top.
	 * ATL draws the surface as a GTK widget in view order, so the requested sublayer is kept only */
	private static final int APPLICATION_MEDIA_SUBLAYER = -2;
	private static final int APPLICATION_MEDIA_OVERLAY_SUBLAYER = -1;
	private static final int APPLICATION_PANEL_SUBLAYER = 1;

	private int mRequestedSubLayer = APPLICATION_MEDIA_SUBLAYER;

	public void setZOrderOnTop(boolean onTop) {
		mRequestedSubLayer = onTop ? APPLICATION_PANEL_SUBLAYER : APPLICATION_MEDIA_SUBLAYER;
		updateTranslucent();
	}

	public boolean isZOrderedOnTop() {
		return mRequestedSubLayer > 0;
	}

	/* AOSP isAboveParent(): mSubLayer >= 0 */
	private boolean isAboveParent() {
		return mRequestedSubLayer >= 0;
	}

	/* AOSP SurfaceView.draw(): the surface is a layer of its own, below the window (where draw() clears a hole for
	 * it) or above it; what the view draws (background, onDraw(), children, foreground) is on the window. When ATL
	 * draws the view through Java (it draws something itself, e.g. after setWillNotDraw(false)), the surface's
	 * widget goes into the same drawing: before the view's own drawing, or after it for a surface above the window */
	private boolean atl_drawsWithoutSurface; // set by the native code (draw_surface_view()), which draws the surface itself

	@Override
	public void draw(android.graphics.Canvas canvas) {
		/* a render thread that draws the view into the surface's own canvas (a common mistake that works on Android)
		 * gets only what the view draws */
		boolean surface = !atl_drawsWithoutSurface && canvas instanceof android.atl.GskCanvas && widget != 0 && android.os.Looper.getMainLooper().isCurrentThread();
		if (surface && !isAboveParent())
			android.atl.GtkDrawing.draw(canvas, getWidth(), getHeight(), snapshot -> native_drawContent(widget, snapshot));
		super.draw(canvas);
		if (surface && isAboveParent())
			android.atl.GtkDrawing.draw(canvas, getWidth(), getHeight(), snapshot -> native_drawContent(widget, snapshot));
	}

	/* AOSP: View.onDraw() draws nothing; the surface is drawn in draw() */
	@Override
	public void onDraw(android.graphics.Canvas canvas) {
	}

	public void setZOrderMediaOverlay(boolean mediaOverlay) {
		mRequestedSubLayer = mediaOverlay ? APPLICATION_MEDIA_OVERLAY_SUBLAYER : APPLICATION_MEDIA_SUBLAYER;
		updateTranslucent();
	}

	/* AOSP: a surface below its window (the default) shows through a hole in the window, so never the window's own
	 * background, whatever format it has (libGDX games ask for TRANSLUCENT and clear with an alpha of 0). Something
	 * shows through a format with an alpha channel only where the surface is above another one or above the window,
	 * or where the window itself is translucent. */
	private void updateTranslucent() {
		boolean translucent = false;
		if (PixelFormat.formatHasAlpha(mRequestedFormat)) {
			translucent = mRequestedSubLayer != APPLICATION_MEDIA_SUBLAYER;
			Context context = getContext();
			while (context instanceof ContextWrapper && !(context instanceof Activity))
				context = ((ContextWrapper)context).getBaseContext();
			Window window = context instanceof Activity ? ((Activity)context).getWindow() : null;
			if (window != null && window.isTranslucent)
				translucent = true;
		}
		final boolean shownThrough = translucent;
		gtk(() -> native_setTranslucent(widget, shownThrough));
	}

	/* AOSP: keeps the surface out of screenshots and non-secure displays; there are none to keep it from here */
	public void setSecure(boolean isSecure) {
	}

	/** AOSP: the HDR headroom wanted for the surface; ATL shows SDR */
	public void setDesiredHdrHeadroom(float desiredHeadroom) {}
}
