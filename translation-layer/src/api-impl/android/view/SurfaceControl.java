package android.view;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.hardware.SyncFence;
import java.io.Closeable;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.function.Consumer;

/**
 * AOSP SurfaceControl (API 29): a layer of the compositor. ATL has none; a SurfaceControl is the surface of a
 * SurfaceView (getSurfaceControl()) or a child of one, and a Surface made from it draws into the SurfaceView's
 * widget. Such a child covers its SurfaceView, whatever its layer properties are, as a child layer that apps like
 * GeckoView make for their content does.
 * Layers that get buffers (Transaction.setBuffer(), as androidx.graphics does for the strokes of a pen) are drawn by
 * ATL: Transaction.apply() makes one picture of all layers of the SurfaceView, in the order and with the place, crop
 * and alpha they have, and gives it to the view as the next frame of its surface.
 * Parceled, it travels as the endpoint of its SurfaceView's widget, like a Surface (Surface.Endpoint).
 */
public final class SurfaceControl implements android.os.Parcelable {
	// constants of API 36 that native code and reflection look up by name
	public static final int BUFFER_TRANSFORM_IDENTITY = 0;
	public static final int BUFFER_TRANSFORM_MIRROR_HORIZONTAL = 1;
	public static final int BUFFER_TRANSFORM_MIRROR_VERTICAL = 2;
	public static final int BUFFER_TRANSFORM_ROTATE_180 = 3;
	public static final int BUFFER_TRANSFORM_ROTATE_270 = 7;
	public static final int BUFFER_TRANSFORM_ROTATE_90 = 4;

	private final SurfaceView view;
	private SurfaceControl parent;
	private final String name;
	private volatile boolean released;
	/* the layer, changed by Transaction.apply() with LOCK held */
	private static final Object LOCK = new Object();
	private static final ArrayList<Consumer<SyncFence>> sReleases = new ArrayList<>(); // for the buffers that apply() replaces
	private ArrayList<SurfaceControl> layers; // the children that have shown a buffer, or have such children
	private boolean visible = true;
	private int z;
	private float x, y, scaleX = 1, scaleY = 1, alpha = 1;
	private Rect crop;
	private int transform;
	private HardwareBuffer buffer;
	private Consumer<SyncFence> onRelease;
	/* of a SurfaceControl read from a parcel: the Surface.Endpoint it was written as, or that of another process */
	private android.os.IBinder endpoint;

	SurfaceControl(SurfaceView view, SurfaceControl parent, String name) {
		this.view = view;
		this.parent = parent;
		this.name = name;
	}

	/* the widget the surface of this layer draws into: that of its SurfaceView */
	long atl_widget() {
		if (view != null)
			return view.widget;
		if (endpoint instanceof Surface.Endpoint)
			return ((Surface.Endpoint)endpoint).widget;
		return parent != null ? parent.atl_widget() : 0;
	}

	/* the endpoint in another process a SurfaceControl read from a parcel draws into, or null */
	android.os.IBinder atl_remoteEndpoint() {
		if (view != null || endpoint instanceof Surface.Endpoint)
			return null;
		if (endpoint != null)
			return endpoint;
		return parent != null ? parent.atl_remoteEndpoint() : null;
	}

	public static final android.os.Parcelable.Creator<SurfaceControl> CREATOR = new android.os.Parcelable.Creator<SurfaceControl>() {
		@Override
		public SurfaceControl createFromParcel(android.os.Parcel source) {
			SurfaceControl sc = new SurfaceControl(null, null, source.readString());
			sc.endpoint = source.readStrongBinder();
			return sc;
		}

		@Override
		public SurfaceControl[] newArray(int size) {
			return new SurfaceControl[size];
		}
	};

	@Override
	public int describeContents() {
		return 0;
	}

	@Override
	public void writeToParcel(android.os.Parcel dest, int flags) {
		dest.writeString(name);
		android.os.IBinder remote = atl_remoteEndpoint();
		long widget = atl_widget();
		dest.writeStrongBinder(remote != null ? remote : widget != 0 ? new Surface.Endpoint(widget, null) : null);
	}

	public boolean isValid() {
		return !released;
	}

	public void release() {
		released = true;
		synchronized (LOCK) {
			if (layers == null || layers.isEmpty()) // otherwise its children still show
				leaveParent();
		}
	}

	private void joinParent() {
		if (parent == null)
			return;
		if (parent.layers == null)
			parent.layers = new ArrayList<>();
		if (!parent.layers.contains(this))
			parent.layers.add(this);
		parent.joinParent();
	}

	private void leaveParent() {
		if (parent != null && parent.layers != null)
			parent.layers.remove(this);
	}

	private SurfaceView rootView() {
		SurfaceControl sc = this;
		while (sc.parent != null)
			sc = sc.parent;
		return sc.view;
	}

	/** @hide how hwui and SurfaceFlinger turn what is drawn in a buffer of width x height (HAL_TRANSFORM_*) */
	public static Matrix atl_transformMatrix(int transform, int width, int height) {
		Matrix matrix = new Matrix();
		if (transform == BUFFER_TRANSFORM_ROTATE_90)
			matrix.setValues(new float[] {0, -1, width, 1, 0, 0, 0, 0, 1});
		else if (transform == BUFFER_TRANSFORM_ROTATE_270)
			matrix.setValues(new float[] {0, 1, 0, -1, 0, height, 0, 0, 1});
		else if (transform == BUFFER_TRANSFORM_ROTATE_180)
			matrix.setValues(new float[] {-1, 0, width, 0, -1, height, 0, 0, 1});
		else if (transform == BUFFER_TRANSFORM_MIRROR_HORIZONTAL)
			matrix.setValues(new float[] {-1, 0, width, 0, 1, 0, 0, 0, 1});
		else if (transform == BUFFER_TRANSFORM_MIRROR_VERTICAL)
			matrix.setValues(new float[] {1, 0, 0, 0, -1, height, 0, 0, 1});
		return matrix;
	}

	/* as SurfaceFlinger orders them: the children with a z below 0, the buffer, the other children */
	private void draw(android.graphics.Canvas canvas, float parentAlpha) {
		if (!visible)
			return;
		float alpha = this.alpha * parentAlpha;
		canvas.save();
		canvas.translate(x, y);
		canvas.scale(scaleX, scaleY);
		if (crop != null && !crop.isEmpty())
			canvas.clipRect(crop);
		ArrayList<SurfaceControl> children = layers != null ? new ArrayList<>(layers) : new ArrayList<>();
		children.sort((a, b) -> Integer.compare(a.z, b.z)); // equal ones stay in the order they came in
		int i = 0;
		while (i < children.size() && children.get(i).z < 0)
			children.get(i++).draw(canvas, alpha);
		if (buffer != null && alpha > 0) {
			Bitmap picture = buffer.atl_picture(false);
			if (picture == null)
				picture = Bitmap.wrapHardwareBuffer(buffer, null);
			if (picture != null) {
				Paint paint = new Paint();
				paint.setAlpha(Math.round(alpha * 255));
				boolean turned = (transform & BUFFER_TRANSFORM_ROTATE_90) != 0;
				canvas.save();
				canvas.concat(atl_transformMatrix(transform, turned ? picture.getHeight() : picture.getWidth(), turned ? picture.getWidth() : picture.getHeight()));
				canvas.drawBitmap(picture, 0, 0, paint);
				canvas.restore();
			}
		}
		while (i < children.size())
			children.get(i++).draw(canvas, alpha);
		canvas.restore();
	}

	@Override
	public String toString() {
		return "SurfaceControl(" + name + ")";
	}

	public static class Builder {
		private SurfaceControl parent;
		private String name;
		private boolean hidden;

		public Builder() {}

		public Builder setParent(SurfaceControl parent) {
			this.parent = parent;
			return this;
		}

		public Builder setName(String name) {
			this.name = name;
			return this;
		}

		public Builder setBufferSize(int width, int height) {
			return this;
		}

		public Builder setFormat(int format) {
			return this;
		}

		public Builder setOpaque(boolean opaque) {
			return this;
		}

		public Builder setHidden(boolean hidden) {
			this.hidden = hidden;
			return this;
		}

		public SurfaceControl build() {
			SurfaceControl sc = new SurfaceControl(null, parent, name);
			sc.visible = !hidden;
			return sc;
		}
	}

	/* AOSP SurfaceControl.JankData: SurfaceFlinger's classification of a frame of a surface */
	public static class JankData {
		public static final int JANK_NONE = 0;
		public static final int JANK_COMPOSER = 1 << 0;
		public static final int JANK_APPLICATION = 1 << 1;
		public static final int JANK_OTHER = 1 << 2;

		private final long mFrameVsyncId;
		private final int mJankType;
		private final long mFrameIntervalNs;
		private final long mScheduledAppFrameTimeNs;
		private final long mActualAppFrameTimeNs;

		public JankData(long frameVsyncId, int jankType, long frameIntervalNs, long scheduledAppFrameTimeNs,
				long actualAppFrameTimeNs) {
			mFrameVsyncId = frameVsyncId;
			mJankType = jankType;
			mFrameIntervalNs = frameIntervalNs;
			mScheduledAppFrameTimeNs = scheduledAppFrameTimeNs;
			mActualAppFrameTimeNs = actualAppFrameTimeNs;
		}

		public long getVsyncId() {
			return mFrameVsyncId;
		}

		public int getJankType() {
			return mJankType;
		}

		public long getFrameIntervalNanos() {
			return mFrameIntervalNs;
		}

		public long getScheduledAppFrameTimeNanos() {
			return mScheduledAppFrameTimeNs;
		}

		public long getActualAppFrameTimeNanos() {
			return mActualAppFrameTimeNs;
		}

		@Override
		public String toString() {
			return "JankData{vsync=" + mFrameVsyncId
					+ ", jankType=0x" + Integer.toHexString(mJankType)
					+ ", frameInterval=" + mFrameIntervalNs + "ns"
					+ ", scheduledAppTime=" + mScheduledAppFrameTimeNs + "ns"
					+ ", actualAppTime=" + mActualAppFrameTimeNs + "ns}";
		}
	}

	/* AOSP SurfaceControl.OnJankDataListener: called with the jank classification of a batch of frames */
	public interface OnJankDataListener {
		void onJankDataAvailable(java.util.List<JankData> jankData);
	}

	/* AOSP SurfaceControl.OnJankDataListenerRegistration: the handle of a registered listener. ATL's compositor
	 * delivers no jank data, so the only one is AOSP's NONE (the registration of a surface that is not valid) */
	public static class OnJankDataListenerRegistration {
		public static final OnJankDataListenerRegistration NONE = new OnJankDataListenerRegistration();

		private OnJankDataListenerRegistration() {}

		public void flush() {}

		public void removeAfter(long afterVsync) {}

		public void release() {}
	}

	/* AOSP SurfaceControl.Transaction: the changes wait until apply() */
	public static class Transaction implements Closeable, android.os.Parcelable {
		private interface Change {
			void make(SurfaceControl sc);
		}

		private static class Entry {
			SurfaceControl sc;
			Change change;
		}

		private ArrayList<Entry> changes = new ArrayList<>();

		public Transaction() {}

		private Transaction change(SurfaceControl sc, Change change) {
			if (sc == null)
				throw new NullPointerException("SurfaceControl must not be null");
			Entry entry = new Entry();
			entry.sc = sc;
			entry.change = change;
			changes.add(entry);
			return this;
		}

		public Transaction setVisibility(SurfaceControl sc, boolean visible) {
			return change(sc, layer -> layer.visible = visible);
		}

		public Transaction setBufferSize(SurfaceControl sc, int w, int h) {
			return this;
		}

		public Transaction setPosition(SurfaceControl sc, float x, float y) {
			return change(sc, layer -> {
				layer.x = x;
				layer.y = y;
			});
		}

		public Transaction setScale(SurfaceControl sc, float scaleX, float scaleY) {
			if (scaleX < 0 || scaleY < 0)
				throw new IllegalArgumentException("Negative value passed in for scale");
			return change(sc, layer -> {
				layer.scaleX = scaleX;
				layer.scaleY = scaleY;
			});
		}

		public Transaction setLayer(SurfaceControl sc, int z) {
			return change(sc, layer -> layer.z = z);
		}

		public Transaction setCrop(SurfaceControl sc, Rect crop) {
			Rect copy = crop != null ? new Rect(crop) : null;
			return change(sc, layer -> layer.crop = copy);
		}

		public Transaction setAlpha(SurfaceControl sc, float alpha) {
			return change(sc, layer -> layer.alpha = Math.max(0, Math.min(1, alpha)));
		}

		/* AOSP setGeometry(): the part sourceCrop of the buffer (all of it: null) fills destFrame of the parent */
		public Transaction setGeometry(SurfaceControl sc, Rect sourceCrop, Rect destFrame, int orientation) {
			Rect source = sourceCrop != null ? new Rect(sourceCrop) : null;
			Rect dest = destFrame != null ? new Rect(destFrame) : null;
			return change(sc, layer -> {
				Rect from = source != null ? source : layer.buffer != null ? new Rect(0, 0, layer.buffer.getWidth(), layer.buffer.getHeight()) : null;
				if (from == null || dest == null || from.isEmpty())
					return;
				layer.scaleX = (float)dest.width() / from.width();
				layer.scaleY = (float)dest.height() / from.height();
				layer.x = dest.left - from.left * layer.scaleX;
				layer.y = dest.top - from.top * layer.scaleY;
				layer.crop = source;
			});
		}

		/* a layer without parent is not shown; a Surface of ATL's child draws into the SurfaceView of the parent */
		public Transaction reparent(SurfaceControl sc, SurfaceControl newParent) {
			return change(sc, layer -> {
				boolean shows = layer.parent != null && layer.parent.layers != null && layer.parent.layers.contains(layer);
				layer.leaveParent();
				layer.parent = newParent;
				if (shows || layer.buffer != null || layer.layers != null)
					layer.joinParent();
			});
		}

		public Transaction setBuffer(SurfaceControl sc, HardwareBuffer buffer) {
			return setBuffer(sc, buffer, null, null);
		}

		public Transaction setBuffer(SurfaceControl sc, HardwareBuffer buffer, SyncFence fence) {
			return setBuffer(sc, buffer, fence, null);
		}

		/* AOSP: releaseCallback is called when the buffer is not shown anymore, since another one or none took its place */
		public Transaction setBuffer(SurfaceControl sc, HardwareBuffer buffer, SyncFence fence, Consumer<SyncFence> releaseCallback) {
			return change(sc, layer -> {
				if (fence != null && fence.isValid())
					fence.awaitForever();
				HardwareBuffer old = layer.buffer;
				if (old != null && layer.onRelease != null && (buffer == null || buffer.isClosed() || old.isClosed() || old.getId() != buffer.getId()))
					sReleases.add(layer.onRelease);
				layer.buffer = buffer != null && !buffer.isClosed() ? buffer.atl_dup() : null;
				layer.onRelease = releaseCallback;
				if (old != null)
					old.close();
				if (layer.buffer != null)
					layer.joinParent();
			});
		}

		public Transaction setBufferTransform(SurfaceControl sc, int transform) {
			return change(sc, layer -> layer.transform = transform);
		}

		/* hints and properties of the screen, without effect here: every picture is drawn as a whole, in sRGB, and as soon
		 * as it can be */
		public Transaction setDamageRegion(SurfaceControl sc, android.graphics.Region region) {
			return this;
		}

		public Transaction setOpaque(SurfaceControl sc, boolean isOpaque) {
			return this;
		}

		public Transaction setDataSpace(SurfaceControl sc, int dataspace) {
			return this;
		}

		public Transaction setExtendedRangeBrightness(SurfaceControl sc, float currentBufferRatio, float desiredRatio) {
			return this;
		}

		public Transaction setDesiredHdrHeadroom(SurfaceControl sc, float desiredRatio) {
			return this;
		}

		public Transaction setFrameTimeline(long vsyncId) {
			return this;
		}

		public Transaction setDesiredPresentTimeNanos(long desiredPresentTimeNanos) {
			return this;
		}

		public Transaction setFrameRate(SurfaceControl sc, float frameRate, int compatibility) {
			return this;
		}

		public Transaction setFrameRate(SurfaceControl sc, float frameRate, int compatibility, int changeFrameRateStrategy) {
			return this;
		}

		public Transaction clearFrameRate(SurfaceControl sc) {
			return this;
		}

		/* AOSP: the changes of the other transaction come after those of this one, and it is empty afterwards */
		public Transaction merge(Transaction other) {
			if (other == this)
				return this;
			changes.addAll(other.changes);
			other.changes = new ArrayList<>();
			if (other.committed != null) {
				if (committed == null)
					committed = new ArrayList<>();
				committed.addAll(other.committed);
				other.committed = null;
			}
			return this;
		}

		/* AOSP calls it on the executor when the compositor has taken over the transaction; apply() does it here */
		private ArrayList<Runnable> committed;

		public Transaction addTransactionCommittedListener(java.util.concurrent.Executor executor, TransactionCommittedListener listener) {
			if (committed == null)
				committed = new ArrayList<>();
			committed.add(() -> executor.execute(listener::onTransactionCommitted));
			return this;
		}

		public void apply() {
			ArrayList<Consumer<SyncFence>> releases;
			synchronized (LOCK) {
				LinkedHashSet<SurfaceView> views = new LinkedHashSet<>(); // before a change of the parent and after it
				for (Entry entry : changes) {
					views.add(entry.sc.rootView());
					entry.change.make(entry.sc);
					views.add(entry.sc.rootView());
				}
				changes.clear();
				releases = new ArrayList<>(sReleases);
				sReleases.clear();
				for (SurfaceView view : views)
					if (view != null && view.getSurfaceControl().layers != null)
						view.atl_postLayers(canvas -> view.getSurfaceControl().draw(canvas, 1));
			}
			for (Consumer<SyncFence> release : releases)
				release.accept(SyncFence.createEmpty());
			if (committed != null) {
				ArrayList<Runnable> listeners = committed;
				committed = null;
				for (Runnable listener : listeners)
					listener.run();
			}
		}

		@Override
		public void close() {
			changes.clear();
			committed = null;
		}

		@Override
		public int describeContents() {
			return 0;
		}

		/* AOSP sends the changes to another process, whose layers ATL does not draw */
		@Override
		public void writeToParcel(android.os.Parcel dest, int flags) {
			changes.clear();
		}

		public static final android.os.Parcelable.Creator<Transaction> CREATOR = new android.os.Parcelable.Creator<Transaction>() {
			@Override
			public Transaction createFromParcel(android.os.Parcel in) {
				return new Transaction();
			}

			@Override
			public Transaction[] newArray(int size) {
				return new Transaction[size];
			}
		};
	}

	/** AOSP SurfaceControl.TransactionCommittedListener */
	public interface TransactionCommittedListener {
		void onTransactionCommitted();
	}

	public void readFromParcel(android.os.Parcel in) {
		if (in == null)
			throw new IllegalArgumentException("source must not be null");
		in.readString();
		endpoint = in.readStrongBinder();
	}
}
