package android.graphics.pdf;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.IOException;

/**
 * Renders PDF pages to bitmaps (AOSP android.graphics.pdf.PdfRenderer), with pdfium as in AOSP. pdfium is not
 * thread-safe, so all documents share one lock.
 */
public final class PdfRenderer implements AutoCloseable {
	// constants of API 36 that native code and reflection look up by name
	public static final int DOCUMENT_LINEARIZED_TYPE_LINEARIZED = 1;
	public static final int DOCUMENT_LINEARIZED_TYPE_NON_LINEARIZED = 0;
	public static final int PDF_FORM_TYPE_ACRO_FORM = 1;
	public static final int PDF_FORM_TYPE_NONE = 0;
	public static final int PDF_FORM_TYPE_XFA_FOREGROUND = 3;
	public static final int PDF_FORM_TYPE_XFA_FULL = 2;

	private static final Object sPdfiumLock = new Object();

	private final int mPageCount;
	private long mNativeDocument;
	private ParcelFileDescriptor mInput;
	private Page mCurrentPage;

	public PdfRenderer(ParcelFileDescriptor input) throws IOException {
		this(input, null, false);
	}

	public PdfRenderer(ParcelFileDescriptor input, LoadParams params) throws IOException {
		this(input, params, true);
	}

	private PdfRenderer(ParcelFileDescriptor input, LoadParams params, boolean paramsNeeded) throws IOException {
		if (input == null) {
			throw new NullPointerException("input cannot be null");
		}
		if (paramsNeeded && params == null) {
			throw new NullPointerException("params cannot be null");
		}
		try {
			Os.lseek(input.getFileDescriptor(), 0, OsConstants.SEEK_SET);
			Os.fstat(input.getFileDescriptor());
		} catch (ErrnoException ee) {
			throw new IllegalArgumentException("file descriptor not seekable");
		}
		synchronized (sPdfiumLock) {
			mNativeDocument = nativeCreate(input.getFd(), params != null ? params.getPassword() : null);
			mPageCount = nativeGetPageCount(mNativeDocument);
		}
		mInput = input;
	}

	public void close() {
		throwIfClosed();
		throwIfPageOpened();
		doClose();
	}

	public int getPageCount() {
		throwIfClosed();
		return mPageCount;
	}

	public boolean shouldScaleForPrinting() {
		throwIfClosed();
		synchronized (sPdfiumLock) {
			return nativeScaleForPrinting(mNativeDocument);
		}
	}

	public int getPdfFormType() {
		throwIfClosed();
		synchronized (sPdfiumLock) {
			return nativeGetFormType(mNativeDocument);
		}
	}

	public Page openPage(int index) {
		throwIfClosed();
		throwIfPageOpened();
		throwIfPageNotInDocument(index);
		mCurrentPage = new Page(index);
		return mCurrentPage;
	}

	@Override
	protected void finalize() throws Throwable {
		try {
			doClose();
		} finally {
			super.finalize();
		}
	}

	private void doClose() {
		if (mCurrentPage != null) {
			mCurrentPage.doClose();
			mCurrentPage = null;
		}
		synchronized (sPdfiumLock) {
			if (mNativeDocument != 0)
				nativeClose(mNativeDocument);
			mNativeDocument = 0;
		}
		if (mInput != null) {
			try {
				mInput.close();
			} catch (IOException ignored) {
			}
			mInput = null;
		}
	}

	private static native long nativeCreate(int fd, String password) throws IOException;
	private static native void nativeClose(long document);
	private static native int nativeGetPageCount(long document);
	private static native int nativeGetFormType(long document);
	private static native boolean nativeScaleForPrinting(long document);
	private static native long nativeOpenPage(long document, int index, int[] size);
	private static native void nativeClosePage(long document, long page);
	private static native void nativeRenderPage(long document, long page, long surface, int left, int top, int right, int bottom,
	                                            float[] matrix, boolean print);

	private void throwIfClosed() {
		if (mInput == null) {
			throw new IllegalStateException("Already closed");
		}
	}

	private void throwIfPageOpened() {
		if (mCurrentPage != null) {
			throw new IllegalStateException("Current page not closed");
		}
	}

	private void throwIfPageNotInDocument(int pageIndex) {
		if (pageIndex < 0 || pageIndex >= mPageCount) {
			throw new IllegalArgumentException("Invalid page index");
		}
	}

	/**
	 * A page of the document.
	 */
	public final class Page implements AutoCloseable {
		public static final int RENDER_MODE_FOR_DISPLAY = 1;
		public static final int RENDER_MODE_FOR_PRINT = 2;

		private final int mIndex;
		private final int mWidth;
		private final int mHeight;
		private long mNativePage;

		private Page(int index) {
			mIndex = index;
			int[] size = new int[2];
			synchronized (sPdfiumLock) {
				mNativePage = nativeOpenPage(mNativeDocument, index, size);
			}
			if (mNativePage == 0) {
				throw new IllegalStateException("cannot load page");
			}
			mWidth = size[0];
			mHeight = size[1];
		}

		public int getIndex() {
			return mIndex;
		}

		public int getWidth() {
			return mWidth;
		}

		public int getHeight() {
			return mHeight;
		}

		public void render(Bitmap destination, Rect destClip, Matrix transform, int renderMode) {
			if (mNativePage == 0) {
				throw new NullPointerException();
			}
			if (destination == null) {
				throw new NullPointerException("bitmap null");
			}
			if (destination.getConfig() != Bitmap.Config.ARGB_8888) {
				throw new IllegalArgumentException("Unsupported pixel format");
			}
			if (destClip != null) {
				if (destClip.left < 0 || destClip.top < 0
				    || destClip.right > destination.getWidth()
				    || destClip.bottom > destination.getHeight()) {
					throw new IllegalArgumentException("destBounds not in destination");
				}
			}
			if (transform != null && !transform.isAffine()) {
				throw new IllegalArgumentException("transform not affine");
			}
			if (renderMode != RENDER_MODE_FOR_PRINT && renderMode != RENDER_MODE_FOR_DISPLAY) {
				throw new IllegalArgumentException("Unsupported render mode");
			}
			final int left = destClip != null ? destClip.left : 0;
			final int top = destClip != null ? destClip.top : 0;
			final int right = destClip != null ? destClip.right : destination.getWidth();
			final int bottom = destClip != null ? destClip.bottom : destination.getHeight();
			if (transform == null) { // the whole page into the clip
				transform = new Matrix();
				transform.postScale((float)(right - left) / mWidth, (float)(bottom - top) / mHeight);
				transform.postTranslate(left, top);
			}
			float[] values = new float[9];
			transform.getValues(values);
			synchronized (destination) {
				synchronized (sPdfiumLock) {
					nativeRenderPage(mNativeDocument, mNativePage, destination.getSurfaceForWrite(), left, top, right, bottom, values,
					                 renderMode == RENDER_MODE_FOR_PRINT);
				}
			}
		}

		public void render(Bitmap destination, Rect destClip, Matrix transform, RenderParams params) {
			if (params == null) {
				throw new NullPointerException("params cannot be null");
			}
			render(destination, destClip, transform, params.getRenderMode());
		}

		@Override
		public void close() {
			if (mNativePage == 0) {
				throw new IllegalStateException("Already closed");
			}
			doClose();
			mCurrentPage = null;
		}

		private void doClose() {
			synchronized (sPdfiumLock) {
				if (mNativePage != 0)
					nativeClosePage(mNativeDocument, mNativePage);
				mNativePage = 0;
			}
		}
	}
}
