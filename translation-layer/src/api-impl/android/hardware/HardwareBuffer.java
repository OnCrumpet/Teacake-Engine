package android.hardware;

import android.graphics.Bitmap;
import android.os.BadParcelableException;
import android.os.Parcel;
import android.os.Parcelable;

import java.lang.ref.WeakReference;
import java.util.HashMap;

/* AOSP core/java/android/hardware/HardwareBuffer.java (android-16): the Java side of an AHardwareBuffer
 * (libandroid/hardware_buffer.c). A buffer cannot travel in a Parcel: ATL's binder has no gralloc handles. */
public final class HardwareBuffer implements Parcelable, AutoCloseable {
	public static final int RGBA_8888 = 1;
	public static final int RGBX_8888 = 2;
	public static final int RGB_888 = 3;
	public static final int RGB_565 = 4;
	public static final int RGBA_FP16 = 0x16;
	public static final int RGBA_1010102 = 0x2b;
	public static final int BLOB = 0x21;
	public static final int YCBCR_420_888 = 0x23;
	public static final int D_16 = 0x30;
	public static final int D_24 = 0x31;
	public static final int DS_24UI8 = 0x32;
	public static final int D_FP32 = 0x33;
	public static final int DS_FP32UI8 = 0x34;
	public static final int S_UI8 = 0x35;
	public static final int YCBCR_P010 = 0x36;
	public static final int YCBCR_P210 = 0x3c;
	public static final int R_8 = 0x38;
	public static final int R_16 = 0x39;
	public static final int RG_1616 = 0x3a;
	public static final int RGBA_10101010 = 0x3b;
	public static final int R_12 = 0x3d;
	public static final int R_14 = 0x3e;
	public static final int RG_1212 = 0x3f;
	public static final int RG_1414 = 0x40;
	public static final int RGBA_12121212 = 0x41;
	public static final int RGBA_14141414 = 0x42;
	public static final int BGRA_1010102 = 0x43;
	public static final int BGRX_1010102 = 0x44;
	public static final long USAGE_CPU_READ_RARELY = 2;
	public static final long USAGE_CPU_READ_OFTEN = 3;
	public static final long USAGE_CPU_WRITE_RARELY = 2 << 4;
	public static final long USAGE_CPU_WRITE_OFTEN = 3 << 4;
	public static final long USAGE_GPU_SAMPLED_IMAGE = 1 << 8;
	public static final long USAGE_GPU_COLOR_OUTPUT = 1 << 9;
	public static final long USAGE_COMPOSER_OVERLAY = 1 << 11;
	public static final long USAGE_PROTECTED_CONTENT = 1 << 14;
	public static final long USAGE_VIDEO_ENCODE = 1 << 16;
	public static final long USAGE_SENSOR_DIRECT_DATA = 1 << 23;
	public static final long USAGE_GPU_DATA_BUFFER = 1 << 24;
	public static final long USAGE_GPU_CUBE_MAP = 1 << 25;
	public static final long USAGE_GPU_MIPMAP_COMPLETE = 1 << 26;
	public static final long USAGE_FRONT_BUFFER = 1L << 32;

	/** @hide AOSP: @Retention(SOURCE) @LongDef(flag = true, value = {USAGE_*}) */
	public @interface Usage {};

	private long mNativeObject; /* one reference to an AHardwareBuffer; also read by AHardwareBuffer_fromHardwareBuffer() */

	/** @hide takes over a reference to the AHardwareBuffer */
	public HardwareBuffer(long nativeObject) {
		mNativeObject = nativeObject;
	}

	/** @hide the HardwareBuffer of an AHardwareBuffer that belongs to somebody else */
	public HardwareBuffer atl_dup() {
		if (mNativeObject == 0)
			throw new IllegalStateException("This HardwareBuffer has been closed and its buffer cannot be obtained.");
		return atl_of(mNativeObject);
	}

	/* what ATL itself drew into the buffers (HardwareBufferRenderer), by their ids */
	private static final HashMap<Long, WeakReference<Bitmap>> sPictures = new HashMap<>();

	/** @hide the bitmap that stands for the buffer's pixels where ATL draws it: nothing reads or writes the memory of
	 * the buffer then. null when ATL did not draw into the buffer, unless create is set */
	public Bitmap atl_picture(boolean create) {
		long id = getId();
		synchronized (sPictures) {
			WeakReference<Bitmap> reference = sPictures.get(id);
			Bitmap picture = reference != null ? reference.get() : null;
			if (picture == null && create) {
				picture = Bitmap.createBitmap(getWidth(), getHeight(), Bitmap.Config.ARGB_8888);
				sPictures.values().removeIf(other -> other.get() == null);
				sPictures.put(id, new WeakReference<>(picture));
			}
			return picture;
		}
	}

	/** @hide ATL: another reference to the native buffer */
	public static HardwareBuffer atl_of(long nativeObject) {
		nativeAcquire(nativeObject);
		return new HardwareBuffer(nativeObject);
	}

	private static void checkArguments(int width, int height, int format, int layers) {
		if (width <= 0) {
			throw new IllegalArgumentException("Invalid width " + width);
		}
		if (height <= 0) {
			throw new IllegalArgumentException("Invalid height " + height);
		}
		if (layers <= 0) {
			throw new IllegalArgumentException("Invalid layer count " + layers);
		}
		if (format == BLOB && height != 1) {
			throw new IllegalArgumentException("Height must be 1 when using the BLOB format");
		}
	}

	public static HardwareBuffer create(int width, int height, int format, int layers, long usage) {
		checkArguments(width, height, format, layers);
		long buffer = nativeCreate(width, height, format, layers, usage);
		if (buffer != 0)
			return new HardwareBuffer(buffer);
		throw new IllegalArgumentException("Unable to create a HardwareBuffer, either the " +
				"dimensions passed were too large, too many image layers were requested, " +
				"or an invalid set of usage flags or invalid format was passed");
	}

	public static boolean isSupported(int width, int height, int format, int layers, long usage) {
		checkArguments(width, height, format, layers);
		return nativeIsSupported(width, height, format, layers, usage);
	}

	public int getWidth() {
		return (int)describe("width", 0);
	}

	public int getHeight() {
		return (int)describe("height", 1);
	}

	public int getFormat() {
		return (int)describe("format", 2);
	}

	public int getLayers() {
		return (int)describe("layer count", 3);
	}

	public long getUsage() {
		return describe("usage", 4);
	}

	public long getId() {
		return describe("id", 5);
	}

	private synchronized long describe(String name, int index) {
		checkClosed(name);
		long[] description = new long[6];
		nativeDescribe(mNativeObject, description);
		return description[index];
	}

	private static native long nativeCreate(int width, int height, int format, int layers, long usage);
	private static native boolean nativeIsSupported(int width, int height, int format, int layers, long usage);
	private static native void nativeDescribe(long buffer, long[] description);
	private static native void nativeAcquire(long buffer);
	private static native void nativeRelease(long buffer);

	private void checkClosed(String name) {
		if (isClosed()) {
			throw new IllegalStateException("This HardwareBuffer has been closed and its "
					+ name + " cannot be obtained.");
		}
	}

	@Override
	public synchronized void close() {
		if (mNativeObject != 0)
			nativeRelease(mNativeObject);
		mNativeObject = 0;
	}

	@Override
	protected void finalize() throws Throwable {
		try {
			close();
		} finally {
			super.finalize();
		}
	}

	public boolean isClosed() {
		return mNativeObject == 0;
	}

	@Override
	public int describeContents() {
		return Parcelable.CONTENTS_FILE_DESCRIPTOR;
	}

	@Override
	public void writeToParcel(Parcel dest, int flags) {
		if (isClosed()) {
			throw new IllegalStateException("This HardwareBuffer has been closed and cannot be "
					+ "written to a parcel.");
		}
	}

	public static final Parcelable.Creator<HardwareBuffer> CREATOR = new Parcelable.Creator<HardwareBuffer>() {
		public HardwareBuffer createFromParcel(Parcel in) {
			if (in == null) {
				throw new NullPointerException("null passed to createFromParcel");
			}
			throw new BadParcelableException("Failed to read hardware buffer");
		}

		public HardwareBuffer[] newArray(int size) {
			return new HardwareBuffer[size];
		}
	};
}
