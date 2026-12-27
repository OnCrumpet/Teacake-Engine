package android.graphics.pdf;

/** How PdfRenderer draws a page (API 35). Annotations are always drawn, the flags are only kept. */
public final class RenderParams {
	public static final int RENDER_MODE_FOR_DISPLAY = 1;
	public static final int RENDER_MODE_FOR_PRINT = 2;

	public static final int FLAG_RENDER_TEXT_ANNOTATIONS = 1 << 1;
	public static final int FLAG_RENDER_HIGHLIGHT_ANNOTATIONS = 1 << 2;

	private static final int ALL_FLAGS = FLAG_RENDER_TEXT_ANNOTATIONS | FLAG_RENDER_HIGHLIGHT_ANNOTATIONS;

	private final int mRenderMode;
	private final int mRenderFlags;

	private RenderParams(int renderMode, int renderFlags) {
		mRenderMode = renderMode;
		mRenderFlags = renderFlags;
	}

	public int getRenderMode() {
		return mRenderMode;
	}

	public int getRenderFlags() {
		return mRenderFlags;
	}

	public static final class Builder {
		private final int mRenderMode;
		private int mRenderFlags;

		public Builder(int renderMode) {
			if (renderMode != RENDER_MODE_FOR_DISPLAY && renderMode != RENDER_MODE_FOR_PRINT) {
				throw new IllegalArgumentException("Invalid render mode");
			}
			mRenderMode = renderMode;
		}

		public Builder setRenderFlags(int renderFlags) {
			return setRenderFlags(renderFlags, ALL_FLAGS);
		}

		public Builder setRenderFlags(int renderFlags, int mask) {
			if ((mask & ~ALL_FLAGS) != 0) {
				throw new IllegalArgumentException("Invalid mask");
			}
			mRenderFlags = (mRenderFlags & ~mask) | (renderFlags & mask);
			return this;
		}

		public RenderParams build() {
			return new RenderParams(mRenderMode, mRenderFlags);
		}
	}
}
