package android.atl;

import android.graphics.Movie;

/** The frames of an animated GIF or WebP, one after the other. AnimatedImageDrawable shows them. */
public abstract class AnimatedImage {
	public static final int INFINITE = -1;
	/* a larger picture (64 megapixels) stays a still */
	private static final long MAX_PIXELS = 64L << 20;

	protected int mWidth, mHeight, mCount, mRepeatCount;
	protected int mNext = 0;
	private int mDuration;

	/** Whether these first bytes (30 at most are looked at) may belong to an animated image */
	public static boolean mayBeAnimated(byte[] head, int length) {
		if (length >= 6 && head[0] == 'G' && head[1] == 'I' && head[2] == 'F' && head[3] == '8')
			return true;
		/* the animation flag of an extended WebP's VP8X chunk */
		return length >= 30 && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F' && head[8] == 'W'
		    && head[9] == 'E' && head[10] == 'B' && head[11] == 'P' && head[12] == 'V' && head[13] == 'P' && head[14] == '8'
		    && head[15] == 'X' && (head[20] & 0x02) != 0;
	}

	/** null for a still or damaged image, or one of another format */
	public static AnimatedImage decode(byte[] data) {
		if (!mayBeAnimated(data, data.length))
			return null;
		AnimatedImage image = data[0] == 'G' ? Gif.open(data) : WebP.open(data);
		return image != null && image.mCount > 1 && image.mWidth > 0 && image.mHeight > 0
		        && (long)image.mWidth * image.mHeight <= MAX_PIXELS ? image : null;
	}

	/** The same for a stream, which is read to its end if it holds an animated image */
	public static AnimatedImage decode(java.io.InputStream in) throws java.io.IOException {
		byte[] buffer = new byte[30];
		int length = 0, n;
		while (length < buffer.length && (n = in.read(buffer, length, buffer.length - length)) > 0)
			length += n;
		if (!mayBeAnimated(buffer, length))
			return null;
		java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(Math.max(8192, in.available() + length));
		out.write(buffer, 0, length);
		buffer = new byte[8192];
		while ((n = in.read(buffer)) > 0)
			out.write(buffer, 0, n);
		return decode(out.toByteArray());
	}

	public int getWidth() {
		return mWidth;
	}

	public int getHeight() {
		return mHeight;
	}

	public String getMimeType() {
		return this instanceof Gif ? "image/gif" : "image/webp";
	}

	public int getFrameCount() {
		return mCount;
	}

	/** How often the frames come again after the first time, or INFINITE */
	public int getRepeatCount() {
		return mRepeatCount;
	}

	/** The next frame (after the last one the first), composed: ARGB, not premultiplied. Valid until the next call. */
	public int[] next() {
		if (mNext == mCount)
			mNext = 0;
		int[] pixels = compose(mNext);
		int duration = duration(mNext);
		/* as browsers do: 10 ms or less stand for "no time given" in old files */
		mDuration = duration <= 10 ? 100 : duration;
		mNext++;
		return pixels;
	}

	/** Milliseconds for which the frame that next() returned last is shown */
	public int getDuration() {
		return mDuration;
	}

	/** next() gives the first frame again */
	public void rewind() {
		mNext = 0;
	}

	protected abstract int[] compose(int index);

	protected abstract int duration(int index);

	private static final class Gif extends AnimatedImage {
		private Movie mMovie;

		static Gif open(byte[] data) {
			Movie movie = Movie.decodeForAnimation(data);
			if (movie == null)
				return null;
			Gif gif = new Gif();
			gif.mMovie = movie;
			gif.mWidth = movie.width();
			gif.mHeight = movie.height();
			gif.mCount = movie.getFrameCount();
			gif.mRepeatCount = movie.getRepeatCount();
			return gif;
		}

		@Override
		protected int[] compose(int index) {
			return mMovie.composeFrame(index);
		}

		@Override
		protected int duration(int index) {
			return mMovie.getFrameDelay(index);
		}
	}

	private static final class WebP extends AnimatedImage {
		private long mNative;
		private int[] mPixels;
		private int mEnd; /* time at which the last frame ends */
		private int mLast;

		static WebP open(byte[] data) {
			int[] info = new int[4];
			long handle = native_webp_open(data, info);
			if (handle == 0)
				return null;
			WebP webp = new WebP();
			webp.mNative = handle;
			webp.mWidth = info[0];
			webp.mHeight = info[1];
			webp.mCount = info[2];
			webp.mRepeatCount = info[3] == 0 ? INFINITE : info[3] - 1; /* the file counts every showing */
			return webp;
		}

		@Override
		protected int[] compose(int index) {
			if (mPixels == null)
				mPixels = new int[mWidth * mHeight];
			if (index == 0) {
				native_webp_reset(mNative);
				mEnd = 0;
			}
			int end = native_webp_next(mNative, mPixels); /* a damaged frame: the one before stays */
			mLast = end >= 0 ? end - mEnd : 100;
			if (end >= 0)
				mEnd = end;
			return mPixels;
		}

		@Override
		protected int duration(int index) {
			return mLast;
		}

		@Override
		protected void finalize() {
			if (mNative != 0)
				native_webp_free(mNative);
			mNative = 0;
		}
	}

	private static native long native_webp_open(byte[] data, int[] info);
	private static native int native_webp_next(long handle, int[] pixels);
	private static native void native_webp_reset(long handle);
	private static native void native_webp_free(long handle);
}
