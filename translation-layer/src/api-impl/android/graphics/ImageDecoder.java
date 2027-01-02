/*
 * Copyright (C) 2017 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package android.graphics;

import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.ExifInterface;
import android.util.Size;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * A class for converting encoded images (like {@code PNG}, {@code JPEG},
 * {@code WEBP}, {@code GIF}, or {@code HEIF}) into {@link Bitmap} objects.
 *
 * ATL: AOSP's ImageDecoder is a front end for the native SkAndroidCodec. Here the API is the
 * same for the still image sources (File, byte[]) and decodeBitmap(); decoding goes through
 * BitmapFactory, followed by what SkAndroidCodec adds on top: the EXIF orientation and the
 * scaling to the target size. Drawables, animations, crop, post processors and the other
 * sources are not there.
 */
public final class ImageDecoder implements AutoCloseable {
	/**
	 * Source of encoded image data.
	 */
	public static abstract class Source {
		private Source() {}

		/* of a resource: what its size refers to */
		android.content.res.Resources mResources;
		int mDensity = Bitmap.DENSITY_NONE;

		/* from the start each time */
		abstract InputStream open() throws IOException;

		/* after an image was made of it */
		void done() {}
	}

	private static class ByteArraySource extends Source {
		private final byte[] mData;
		private final int mOffset;
		private final int mLength;

		ByteArraySource(byte[] data, int offset, int length) {
			mData = data;
			mOffset = offset;
			mLength = length;
		}

		@Override
		InputStream open() {
			return new ByteArrayInputStream(mData, mOffset, mLength);
		}
	}

	private static class FileSource extends Source {
		private final File mFile;

		FileSource(File file) {
			mFile = file;
		}

		@Override
		InputStream open() throws IOException {
			return new FileInputStream(mFile);
		}
	}

	private static class StreamSource extends Source {
		private final java.util.concurrent.Callable<InputStream> mOpener;

		StreamSource(java.util.concurrent.Callable<InputStream> opener) {
			mOpener = opener;
		}

		@Override
		InputStream open() throws IOException {
			try {
				InputStream in = mOpener.call();
				if (in == null)
					throw new java.io.FileNotFoundException("no data for the source");
				return in;
			} catch (IOException e) {
				throw e;
			} catch (Exception e) {
				throw new IOException(e);
			}
		}
	}

	/* As in AOSP the file is asked for once per image and closed after it; Coil gives the same descriptor each time. */
	private static class DescriptorSource extends Source {
		private final java.util.concurrent.Callable<android.content.res.AssetFileDescriptor> mOpener;
		private android.content.res.AssetFileDescriptor mFile;
		private long mStart;
		private byte[] mData; // of a pipe, which can be read only once

		DescriptorSource(java.util.concurrent.Callable<android.content.res.AssetFileDescriptor> opener) {
			mOpener = opener;
		}

		@Override
		InputStream open() throws IOException {
			if (mFile == null) {
				try {
					mFile = mOpener.call();
				} catch (IOException e) {
					throw e;
				} catch (Exception e) {
					throw new IOException(e);
				}
				if (mFile == null)
					throw new java.io.FileNotFoundException("no data for the source");
				try {
					mStart = mFile.getStartOffset();
					if (mStart == 0 && mFile.getDeclaredLength() < 0) // the whole file from where it stands
						mStart = android.system.Os.lseek(mFile.getFileDescriptor(), 0, android.system.OsConstants.SEEK_CUR);
					else
						android.system.Os.lseek(mFile.getFileDescriptor(), 0, android.system.OsConstants.SEEK_CUR);
				} catch (android.system.ErrnoException e) {
					try (InputStream in = new FileInputStream(mFile.getFileDescriptor())) {
						mData = in.readAllBytes();
					}
				}
			}
			if (mData != null)
				return new ByteArrayInputStream(mData);
			android.os.ParcelFileDescriptor file = mFile.getParcelFileDescriptor().dup();
			try {
				android.system.Os.lseek(file.getFileDescriptor(), mStart, android.system.OsConstants.SEEK_SET);
			} catch (android.system.ErrnoException e) {
				file.close();
				throw new IOException(e);
			}
			return new android.os.ParcelFileDescriptor.AutoCloseInputStream(file);
		}

		@Override
		void done() {
			android.content.res.AssetFileDescriptor file = mFile;
			mFile = null;
			mData = null;
			try {
				if (file != null)
					file.close();
			} catch (IOException e) {
				/* nothing was written */
			}
		}
	}

	/**
	 * Information about an encoded image.
	 */
	public static class ImageInfo {
		private final ImageDecoder mDecoder;

		private ImageInfo(ImageDecoder decoder) {
			mDecoder = decoder;
		}

		/**
		 * Size of the image, without scaling or cropping.
		 */
		public Size getSize() {
			return new Size(mDecoder.mWidth, mDecoder.mHeight);
		}

		/**
		 * The mimeType of the image.
		 */
		public String getMimeType() {
			return mDecoder.mMimeType;
		}

		/**
		 * Whether the image is animated.
		 */
		public boolean isAnimated() {
			return mDecoder.mAnimated;
		}

		/**
		 * The color space of the image.
		 */
		public ColorSpace getColorSpace() {
			return ColorSpace.get(ColorSpace.Named.SRGB);
		}
	}

	/**
	 * Interface for changing the default settings of a decode.
	 */
	public static interface OnHeaderDecodedListener {
		public void onHeaderDecoded(ImageDecoder decoder, ImageInfo info, Source source);
	}

	/**
	 * Information about an interrupted decode.
	 */
	public static final class DecodeException extends IOException {
		public static final int SOURCE_EXCEPTION = 1;
		public static final int SOURCE_INCOMPLETE = 2;
		public static final int SOURCE_MALFORMED_DATA = 3;

		final int mError;
		final Source mSource;

		DecodeException(int error, Throwable cause, Source source) {
			super(errorMessage(error, cause), cause);
			mError = error;
			mSource = source;
		}

		public int getError() {
			return mError;
		}

		public Source getSource() {
			return mSource;
		}

		private static String errorMessage(int error, Throwable cause) {
			switch (error) {
				case SOURCE_EXCEPTION:
					return "Exception in input: " + cause;
				case SOURCE_INCOMPLETE:
					return "Input was incomplete.";
				case SOURCE_MALFORMED_DATA:
					return "Input contained an error.";
				default:
					return "";
			}
		}
	}

	/**
	 * Interface for inspecting a {@link DecodeException DecodeException}.
	 */
	public static interface OnPartialImageListener {
		boolean onPartialImage(DecodeException exception);
	}

	public static final int ALLOCATOR_DEFAULT = 0;
	public static final int ALLOCATOR_SOFTWARE = 1;
	public static final int ALLOCATOR_SHARED_MEMORY = 2;
	public static final int ALLOCATOR_HARDWARE = 3;

	public static final int MEMORY_POLICY_LOW_RAM = 0;
	public static final int MEMORY_POLICY_DEFAULT = 1;

	private final int mWidth;
	private final int mHeight;
	private final String mMimeType;
	private boolean mAnimated;
	private int mDesiredWidth;
	private int mDesiredHeight;
	private int mAllocator = ALLOCATOR_DEFAULT;
	private int mMemoryPolicy = MEMORY_POLICY_DEFAULT;
	private OnPartialImageListener mOnPartialImageListener;
	private boolean mUnpremultipliedRequired = false;
	private PostProcessor mPostProcessor;

	public void setPostProcessor(PostProcessor postProcessor) {
		mPostProcessor = postProcessor;
	}

	public PostProcessor getPostProcessor() {
		return mPostProcessor;
	}

	private ImageDecoder(int width, int height, String mimeType) {
		mWidth = width;
		mHeight = height;
		mMimeType = mimeType;
		mDesiredWidth = width;
		mDesiredHeight = height;
	}

	/**
	 * Create a new {@link Source Source} from a byte array.
	 */
	public static Source createSource(byte[] data, int offset, int length) throws ArrayIndexOutOfBoundsException {
		if (data == null) {
			throw new NullPointerException("null byte[] in createSource!");
		}
		if (offset < 0 || length < 0 || offset >= data.length ||
		    offset + length > data.length) {
			throw new ArrayIndexOutOfBoundsException(
			    "invalid offset/length!");
		}
		return new ByteArraySource(data, offset, length);
	}

	/**
	 * See {@link #createSource(byte[], int, int).
	 */
	public static Source createSource(byte[] data) {
		return createSource(data, 0, data.length);
	}

	/** Create a new {@link Source Source} from a resource. */
	public static Source createSource(final android.content.res.Resources res, final int resId) {
		Source source = new StreamSource(() -> res.openRawResource(resId));
		source.mResources = res;
		try {
			android.util.TypedValue value = new android.util.TypedValue();
			res.getValue(resId, value, true);
			source.mDensity = resourceDensity(value);
		} catch (android.content.res.Resources.NotFoundException e) {
			/* open() throws it */
		}
		return source;
	}

	/** Create a new {@link Source Source} from a {@link android.net.Uri}. */
	public static Source createSource(final android.content.ContentResolver cr, final android.net.Uri uri) {
		if (uri == null)
			throw new IllegalArgumentException("Uri must not be null!");
		return new StreamSource(() -> cr.openInputStream(uri));
	}

	/** Create a new {@link Source Source} from a file in the assets directory. */
	public static Source createSource(final android.content.res.AssetManager assets, final String fileName) {
		return new StreamSource(() -> assets.open(fileName));
	}

	/** Create a new {@link Source Source} from a {@link java.nio.ByteBuffer} (from its position to its limit). */
	public static Source createSource(java.nio.ByteBuffer buffer) {
		final java.nio.ByteBuffer dup = buffer.slice();
		return new StreamSource(() -> {
			byte[] data = new byte[dup.remaining()];
			dup.duplicate().get(data);
			return new ByteArrayInputStream(data);
		});
	}

	/** Create a new {@link Source Source} from a {@link java.util.concurrent.Callable} that returns a new AssetFileDescriptor each time it is called. */
	public static Source createSource(final java.util.concurrent.Callable<android.content.res.AssetFileDescriptor> callable) {
		return new DescriptorSource(callable);
	}

	/**
	 * Create a new {@link Source Source} from a {@link java.io.File}.
	 */
	public static Source createSource(File file) {
		return new FileSource(file);
	}

	/**
	 * Specify the size of the output {@link Bitmap}.
	 */
	public void setTargetSize(int width, int height) {
		if (width <= 0 || height <= 0) {
			throw new IllegalArgumentException("Dimensions must be positive! "
			                                   + "provided (" + width + ", " + height + ")");
		}

		mDesiredWidth = width;
		mDesiredHeight = height;
	}

	/**
	 * Set the target size with a sampleSize. As SkAndroidCodec's generic sampling, each
	 * dimension is divided by sampleSize, but never below 1.
	 */
	public void setTargetSampleSize(int sampleSize) {
		if (sampleSize <= 0) {
			throw new IllegalArgumentException("sampleSize must be positive! "
			                                   + "provided " + sampleSize);
		}
		this.setTargetSize(Math.max(1, mWidth / sampleSize), Math.max(1, mHeight / sampleSize));
	}

	/**
	 * Choose the backing for the pixel memory. All Bitmaps are in software memory here.
	 */
	public void setAllocator(int allocator) {
		if (allocator < ALLOCATOR_DEFAULT || allocator > ALLOCATOR_HARDWARE) {
			throw new IllegalArgumentException("invalid allocator " + allocator);
		}
		mAllocator = allocator;
	}

	public int getAllocator() {
		return mAllocator;
	}

	/**
	 * Set (replace) the {@link OnPartialImageListener} on this object. BitmapFactory either
	 * decodes an image or fails, so it is never called.
	 */
	public void setOnPartialImageListener(OnPartialImageListener listener) {
		mOnPartialImageListener = listener;
	}

	public void setMemorySizePolicy(int policy) {
		mMemoryPolicy = policy;
	}

	public int getMemorySizePolicy() {
		return mMemoryPolicy;
	}

	/* AOSP ImageDecoder.setUnpremultipliedRequired(boolean) / isUnpremultipliedRequired() */
	public void setUnpremultipliedRequired(boolean unpremultipliedRequired) {
		mUnpremultipliedRequired = unpremultipliedRequired;
	}

	public boolean isUnpremultipliedRequired() {
		return mUnpremultipliedRequired;
	}

	/**
	 * Specify the desired {@link ColorSpace} for the output. Kept like AOSP's mDesiredColorSpace;
	 * ATL's decoders convert every image to sRGB, so it is not applied.
	 */
	/* AOSP ImageDecoder.setMutableRequired()/isMutableRequired(): the result is a mutable Bitmap */
	public void setMutableRequired(boolean mutable) {
		mMutable = mutable;
	}

	public boolean isMutableRequired() {
		return mMutable;
	}

	/* AOSP ImageDecoder.setCrop()/getCrop(): cut out of the (scaled) output, checked against its size by checkSubset() */
	public void setCrop(Rect subset) {
		mCropRect = subset;
	}

	public Rect getCrop() {
		return mCropRect;
	}

	/* AOSP ImageDecoder.isMimeTypeSupported(): the formats AOSP decodes in software and ATL decodes as well (PNG,
	 * JPEG, WebP, GIF, BMP, ICO). Not decoded by ATL, so false: WBMP, the RAW formats, and HEIF/HEIC/AVIF (AOSP
	 * answers those by the device's HEVC/AV1 decoder, which a device without one reports as unsupported) */
	public static boolean isMimeTypeSupported(String mimeType) {
		if (mimeType == null)
			throw new NullPointerException();
		switch (mimeType.toLowerCase(java.util.Locale.US)) {
			case "image/png":
			case "image/jpeg":
			case "image/webp":
			case "image/gif":
			case "image/bmp":
			case "image/x-ico":
				return true;
			default:
				return false;
		}
	}

	private boolean mMutable = false;
	private Rect mCropRect;

	private static void checkSubset(int width, int height, Rect r) {
		if (r == null)
			return;
		if (r.width() <= 0 || r.height() <= 0)
			throw new IllegalStateException("Subset " + r + " is empty/unsorted");
		if (r.left < 0 || r.top < 0 || r.right > width || r.bottom > height)
			throw new IllegalStateException("Subset " + r + " not contained by scaled image bounds: ("
			                                + width + " x " + height + ")");
	}

	public void setTargetColorSpace(ColorSpace colorSpace) {
		mDesiredColorSpace = colorSpace;
	}
	private ColorSpace mDesiredColorSpace;

	@Override
	public void close() {
	}

	/**
	 * Create a {@link Bitmap} from a {@code Source}.
	 */
	public static Bitmap decodeBitmap(Source src, OnHeaderDecodedListener listener) throws IOException {
		if (listener == null) {
			throw new IllegalArgumentException("listener cannot be null! "
			                                   + "Use decodeBitmap(Source) to not have a listener");
		}
		return decodeBitmapImpl(src, listener);
	}

	/**
	 * See {@link #decodeBitmap(Source, OnHeaderDecodedListener)}.
	 */
	public static Bitmap decodeBitmap(Source src) throws IOException {
		return decodeBitmapImpl(src, null);
	}

	/* the linear part of Skia's SkEncodedOriginToMatrix(); createBitmap() moves the result to
	 * the origin. null for ORIENTATION_NORMAL or an unknown value */
	private static Matrix orientationMatrix(int exifOrientation) {
		Matrix m = new Matrix();
		switch (exifOrientation) {
			case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
				m.postScale(-1, 1);
				break;
			case ExifInterface.ORIENTATION_ROTATE_180:
				m.postRotate(180);
				break;
			case ExifInterface.ORIENTATION_FLIP_VERTICAL:
				m.postScale(1, -1);
				break;
			case ExifInterface.ORIENTATION_TRANSPOSE:
				m.postRotate(90);
				m.postScale(-1, 1);
				break;
			case ExifInterface.ORIENTATION_ROTATE_90:
				m.postRotate(90);
				break;
			case ExifInterface.ORIENTATION_TRANSVERSE:
				m.postRotate(90);
				m.postScale(1, -1);
				break;
			case ExifInterface.ORIENTATION_ROTATE_270:
				m.postRotate(270);
				break;
			default:
				return null;
		}
		return m;
	}

	private static Bitmap decodeBitmapImpl(Source src, OnHeaderDecodedListener listener) throws IOException {
		try {
			return decodeBitmapOnce(src, listener);
		} finally {
			src.done();
		}
	}

	private static Bitmap decodeBitmapOnce(Source src, OnHeaderDecodedListener listener) throws IOException {
		/* the size alone first: the listener may ask for a small picture of a large photo, which is decoded small then */
		BitmapFactory.Options opts = new BitmapFactory.Options();
		Bitmap decoded = null;
		if (listener != null) {
			opts.inJustDecodeBounds = true;
			try (InputStream is = src.open()) {
				BitmapFactory.decodeStream(is, null, opts);
			}
			opts.inJustDecodeBounds = false;
		}
		if (listener == null || opts.outWidth <= 0 || opts.outHeight <= 0) {
			decoded = decodeWhole(src, opts);
			opts.outWidth = decoded.getWidth();
			opts.outHeight = decoded.getHeight();
		}

		/* SkAndroidCodec applies the EXIF orientation, so the header reports the oriented size */
		int exifOrientation = ExifInterface.ORIENTATION_NORMAL;
		try (InputStream is = src.open()) {
			exifOrientation = new ExifInterface(is).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
		} catch (IOException | RuntimeException e) {
			/* not an image with EXIF data */
		}
		Matrix orientation = orientationMatrix(exifOrientation);
		boolean turned = orientation != null && exifOrientation >= ExifInterface.ORIENTATION_TRANSPOSE;

		ImageDecoder decoder = new ImageDecoder(turned ? opts.outHeight : opts.outWidth, turned ? opts.outWidth : opts.outHeight, opts.outMimeType);
		if (listener != null) {
			decoder.mAnimated = openAnimated(src) != null;
			listener.onHeaderDecoded(decoder, new ImageInfo(decoder), src);
		}
		if (decoded == null) {
			opts.inSampleSize = 1;
			while (decoder.mWidth / (opts.inSampleSize * 2) >= decoder.mDesiredWidth && decoder.mHeight / (opts.inSampleSize * 2) >= decoder.mDesiredHeight)
				opts.inSampleSize *= 2;
			decoded = decodeWhole(src, opts);
		}
		if (orientation != null) {
			decoded = Bitmap.createBitmap(decoded, 0, 0, decoded.getWidth(), decoded.getHeight(), orientation, true);
		}
		if (decoder.mDesiredWidth != decoded.getWidth() || decoder.mDesiredHeight != decoded.getHeight()) {
			decoded = Bitmap.createScaledBitmap(decoded, decoder.mDesiredWidth, decoder.mDesiredHeight, true);
		}
		/* AOSP ImageDecoder.checkState() */
		checkSubset(decoder.mDesiredWidth, decoder.mDesiredHeight, decoder.mCropRect);
		if (decoder.mPostProcessor != null && decoder.mUnpremultipliedRequired)
			throw new IllegalStateException("Cannot draw to unpremultiplied pixels!");
		if (decoder.mCropRect != null)
			decoded = Bitmap.createBitmap(decoded, decoder.mCropRect.left, decoder.mCropRect.top,
			                              decoder.mCropRect.width(), decoder.mCropRect.height());
		if (decoder.mMutable && !decoded.isMutable())
			decoded = decoded.copy(decoded.getConfig(), true);
		if (decoder.mUnpremultipliedRequired)
			decoded.setPremultiplied(false);
		if (decoder.mPostProcessor != null) {
			if (!decoded.isMutable())
				decoded = decoded.copy(decoded.getConfig(), true);
			/* AOSP ImageDecoder_nDecodeBitmap() (libs/hwui/jni/ImageDecoder.cpp): the returned opacity
			 * sets the alpha type of the bitmap */
			int pixelFormat = decoder.mPostProcessor.onPostProcess(new Canvas(decoded));
			switch (pixelFormat) {
				case PixelFormat.UNKNOWN:
					break;
				case PixelFormat.TRANSLUCENT:
					decoded.setHasAlpha(true);
					break;
				case PixelFormat.OPAQUE:
					decoded.setHasAlpha(false);
					break;
				default:
					throw new IllegalArgumentException("invalid return from postProcess: " + pixelFormat);
			}
		}
		return decoded;
	}

	private static Bitmap decodeWhole(Source src, BitmapFactory.Options opts) throws IOException {
		try (InputStream is = src.open()) {
			Bitmap bitmap = BitmapFactory.decodeStream(is, null, opts);
			if (bitmap == null)
				throw new DecodeException(DecodeException.SOURCE_MALFORMED_DATA, null, src);
			return bitmap;
		}
	}

	/** @hide the Bitmap density of a file that a resource names */
	public static int resourceDensity(android.util.TypedValue value) {
		if (value.density == android.util.TypedValue.DENSITY_DEFAULT)
			return android.util.DisplayMetrics.DENSITY_DEFAULT;
		return value.density == android.util.TypedValue.DENSITY_NONE ? Bitmap.DENSITY_NONE : value.density;
	}

	/* the frames of an animated image, null for a still */
	private static android.atl.AnimatedImage openAnimated(Source src) throws IOException {
		try (InputStream is = src.open()) {
			return android.atl.AnimatedImage.decode(is);
		}
	}

	public static Drawable decodeDrawable(Source src, OnHeaderDecodedListener listener) throws IOException {
		if (listener == null) {
			throw new IllegalArgumentException("listener cannot be null! "
			                                   + "Use decodeDrawable(Source) to not have a listener");
		}
		return decodeDrawableImpl(src, listener);
	}

	public static Drawable decodeDrawable(Source src) throws IOException {
		return decodeDrawableImpl(src, null);
	}

	private static Drawable decodeDrawableImpl(Source src, OnHeaderDecodedListener listener) throws IOException {
		android.atl.AnimatedImage image = null;
		try {
			image = openAnimated(src);
		} finally {
			if (image != null)
				src.done();
		}
		if (image == null) {
			Bitmap bitmap = decodeBitmapImpl(src, listener);
			if (src.mResources == null)
				return new BitmapDrawable(bitmap);
			bitmap.setDensity(src.mDensity);
			return new BitmapDrawable(src.mResources, bitmap);
		}
		ImageDecoder decoder = new ImageDecoder(image.getWidth(), image.getHeight(), image.getMimeType());
		decoder.mAnimated = true;
		if (listener != null)
			listener.onHeaderDecoded(decoder, new ImageInfo(decoder), src);
		/* AOSP ImageDecoder.decodeDrawableImpl() */
		if (decoder.mUnpremultipliedRequired)
			throw new IllegalStateException("Cannot decode a Drawable with unpremultiplied pixels!");
		if (decoder.mMutable)
			throw new IllegalStateException("Cannot decode a mutable Drawable!");
		int width = decoder.mDesiredWidth, height = decoder.mDesiredHeight;
		Rect crop = decoder.mCropRect != null ? new Rect(decoder.mCropRect) : null;
		checkSubset(width, height, crop);
		android.graphics.Picture picture = null;
		if (decoder.mPostProcessor != null) {
			picture = new android.graphics.Picture();
			decoder.mPostProcessor.onPostProcess(crop != null ? picture.beginRecording(crop.width(), crop.height())
			                                                  : picture.beginRecording(width, height));
			picture.endRecording();
		}
		return newAnimatedDrawable(image, width, height, crop, picture, src.mResources, src.mDensity);
	}

	private static Drawable newAnimatedDrawable(android.atl.AnimatedImage image, int width, int height, Rect crop, android.graphics.Picture picture,
	                                            android.content.res.Resources res, int density) {
		if (res != null && density != Bitmap.DENSITY_NONE) {
			int target = res.getDisplayMetrics().densityDpi;
			width = Bitmap.scaleFromDensity(width, density, target);
			height = Bitmap.scaleFromDensity(height, density, target);
			if (crop != null)
				crop.set(Bitmap.scaleFromDensity(crop.left, density, target), Bitmap.scaleFromDensity(crop.top, density, target),
				         Bitmap.scaleFromDensity(crop.right, density, target), Bitmap.scaleFromDensity(crop.bottom, density, target));
		}
		return new android.graphics.drawable.AnimatedImageDrawable(image, width, height, crop, picture);
	}

	/** @hide for Resources: an AnimatedImageDrawable, or null if the stream holds a still */
	public static Drawable decodeAnimatedResource(android.content.res.Resources res, InputStream is, int density) throws IOException {
		android.atl.AnimatedImage image = android.atl.AnimatedImage.decode(is);
		return image != null ? newAnimatedDrawable(image, image.getWidth(), image.getHeight(), null, null, res, density) : null;
	}
}
