package android.graphics;

import android.hardware.HardwareBuffer;
import android.hardware.SyncFence;
import android.view.SurfaceControl;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/* AOSP android.graphics.HardwareBufferRenderer (API 34): draws a RenderNode into a HardwareBuffer. hwui does it on its
 * render thread with the graphics card; here the drawing is done when draw() returns, into a bitmap that stands for
 * the buffer wherever ATL shows it (HardwareBuffer.atl_picture()). androidx.graphics draws the pen strokes of note and
 * drawing apps that way. As on AOSP the buffer keeps what it holds, unless the node clears it. */
public class HardwareBufferRenderer implements AutoCloseable {
	private final HardwareBuffer mHardwareBuffer;
	private final RenderRequest mRenderRequest = new RenderRequest();
	private final RenderNode mRootNode = new RenderNode("HardwareBufferRenderer");
	private final Bitmap mPicture;
	private boolean mClosed;

	public HardwareBufferRenderer(HardwareBuffer buffer) {
		mHardwareBuffer = buffer;
		mPicture = buffer.atl_picture(true);
		mRootNode.setClipToBounds(false);
	}

	public void setContentRoot(RenderNode content) {
		RecordingCanvas canvas = mRootNode.beginRecording();
		if (content != null)
			canvas.drawRenderNode(content);
		mRootNode.endRecording();
	}

	public RenderRequest obtainRenderRequest() {
		mRenderRequest.reset();
		return mRenderRequest;
	}

	public boolean isClosed() {
		return mClosed;
	}

	@Override
	public void close() {
		mRootNode.discardDisplayList();
		mClosed = true;
	}

	/* the light only matters for shadows, which are drawn with the window's light here */
	public void setLightSourceGeometry(float lightX, float lightY, float lightZ, float lightRadius) {
		validateFinite(lightX, "lightX");
		validateFinite(lightY, "lightY");
		validatePositive(lightZ, "lightZ");
		validatePositive(lightRadius, "lightRadius");
	}

	public void setLightSourceAlpha(float ambientShadowAlpha, float spotShadowAlpha) {
		validateAlpha(ambientShadowAlpha, "ambientShadowAlpha");
		validateAlpha(spotShadowAlpha, "spotShadowAlpha");
	}

	public static final class RenderResult {
		public static final int SUCCESS = 0;
		public static final int ERROR_UNKNOWN = 1;

		private final SyncFence mFence;
		private final int mResultStatus;

		private RenderResult(SyncFence fence, int resultStatus) {
			mFence = fence;
			mResultStatus = resultStatus;
		}

		public SyncFence getFence() {
			return mFence;
		}

		public int getStatus() {
			return mResultStatus;
		}
	}

	public final class RenderRequest {
		private int mTransform = SurfaceControl.BUFFER_TRANSFORM_IDENTITY;

		private RenderRequest() {}

		public void draw(Executor executor, Consumer<RenderResult> renderCallback) {
			if (isClosed())
				throw new IllegalStateException("Attempt to draw with a HardwareBufferRenderer "
						+ "instance that has already been closed");
			synchronized (mPicture) {
				Canvas canvas = new Canvas(mPicture);
				canvas.concat(SurfaceControl.atl_transformMatrix(mTransform, mPicture.getWidth(), mPicture.getHeight()));
				mRootNode.erase(canvas);
				canvas.atl_drawRenderNode(mRootNode);
			}
			RenderResult result = new RenderResult(SyncFence.createEmpty(), RenderResult.SUCCESS);
			executor.execute(() -> renderCallback.accept(result));
		}

		private void reset() {
			mTransform = SurfaceControl.BUFFER_TRANSFORM_IDENTITY;
		}

		/* ATL's bitmaps are sRGB */
		public RenderRequest setColorSpace(ColorSpace colorSpace) {
			return this;
		}

		public RenderRequest setBufferTransform(int bufferTransform) {
			if (bufferTransform != SurfaceControl.BUFFER_TRANSFORM_IDENTITY && bufferTransform != SurfaceControl.BUFFER_TRANSFORM_ROTATE_90
			    && bufferTransform != SurfaceControl.BUFFER_TRANSFORM_ROTATE_180 && bufferTransform != SurfaceControl.BUFFER_TRANSFORM_ROTATE_270)
				throw new IllegalArgumentException("Invalid transform provided, must be one of"
						+ "the SurfaceControl.BufferTransform values");
			mTransform = bufferTransform;
			return this;
		}
	}

	private static void validateAlpha(float alpha, String argumentName) {
		if (!(alpha >= 0.0f && alpha <= 1.0f))
			throw new IllegalArgumentException(argumentName + " must be a valid alpha, "
					+ alpha + " is not in the range of 0.0f to 1.0f");
	}

	private static void validateFinite(float f, String argumentName) {
		if (Float.isNaN(f) || Float.isInfinite(f))
			throw new IllegalArgumentException(argumentName + " must be finite, given=" + f);
	}

	private static void validatePositive(float f, String argumentName) {
		if (Float.isNaN(f) || Float.isInfinite(f) || f < 0)
			throw new IllegalArgumentException(argumentName + " must be a finite positive, given=" + f);
	}
}
