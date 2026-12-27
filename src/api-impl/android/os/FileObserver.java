package android.os;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/* AOSP FileObserver with its ObserverThread: one inotify instance for the app and a thread that reads it, started with
 * the first observer that watches. Two observers of one file share its watch (inotify has one per file and instance),
 * so each keeps its own mask; as in AOSP they are held weakly and stop when the app drops them. */
public abstract class FileObserver {
	public static final int ACCESS = 0x00000001;
	public static final int MODIFY = 0x00000002;
	public static final int ATTRIB = 0x00000004;
	public static final int CLOSE_WRITE = 0x00000008;
	public static final int CLOSE_NOWRITE = 0x00000010;
	public static final int OPEN = 0x00000020;
	public static final int MOVED_FROM = 0x00000040;
	public static final int MOVED_TO = 0x00000080;
	public static final int CREATE = 0x00000100;
	public static final int DELETE = 0x00000200;
	public static final int DELETE_SELF = 0x00000400;
	public static final int MOVE_SELF = 0x00000800;
	public static final int ALL_EVENTS = ACCESS | MODIFY | ATTRIB | CLOSE_WRITE | CLOSE_NOWRITE | OPEN | MOVED_FROM |
	                                     MOVED_TO | DELETE | CREATE | DELETE_SELF | MOVE_SELF;

	private final List<File> mFiles;
	/* the watch of each file, null while not watching */
	private int[] mDescriptors;
	private final int mMask;

	public FileObserver(String path) {
		this(new File(path));
	}

	public FileObserver(File file) {
		this(Arrays.asList(file));
	}

	public FileObserver(List<File> files) {
		this(files, ALL_EVENTS);
	}

	public FileObserver(String path, int mask) {
		this(new File(path), mask);
	}

	public FileObserver(File file, int mask) {
		this(Arrays.asList(file), mask);
	}

	public FileObserver(List<File> files, int mask) {
		mFiles = files;
		mMask = mask;
	}

	protected void finalize() {
		stopWatching();
	}

	public void startWatching() {
		synchronized (ObserverThread.observers) {
			if (mDescriptors != null || !ObserverThread.ensureStarted())
				return;
			int[] descriptors = new int[mFiles.size()];
			for (int i = 0; i < descriptors.length; i++) {
				descriptors[i] = native_addWatch(ObserverThread.fd, mFiles.get(i).getAbsolutePath(), mMask);
				if (descriptors[i] < 0)
					continue;
				List<WeakReference<FileObserver>> list = ObserverThread.observers.get(descriptors[i]);
				if (list == null)
					ObserverThread.observers.put(descriptors[i], list = new ArrayList<>());
				list.add(new WeakReference<>(this));
			}
			mDescriptors = descriptors;
		}
	}

	public void stopWatching() {
		synchronized (ObserverThread.observers) {
			if (mDescriptors == null)
				return;
			for (int descriptor : mDescriptors) {
				List<WeakReference<FileObserver>> list = ObserverThread.observers.get(descriptor);
				if (list == null)
					continue;
				/* finalize() comes here too, when the reference is already cleared */
				list.removeIf(ref -> ref.get() == null || ref.get() == this);
				if (list.isEmpty()) {
					ObserverThread.observers.remove(descriptor);
					native_removeWatch(ObserverThread.fd, descriptor);
				}
			}
			mDescriptors = null;
		}
	}

	public abstract void onEvent(int event, String path);

	private static class ObserverThread extends Thread {
		static final Map<Integer, List<WeakReference<FileObserver>>> observers = new HashMap<>();
		static int fd = -1;
		private static boolean started;

		ObserverThread() {
			super("FileObserver");
			setDaemon(true);
		}

		static boolean ensureStarted() {
			if (!started) {
				started = true;
				fd = native_init();
				if (fd >= 0)
					new ObserverThread().start();
			}
			return fd >= 0;
		}

		@Override
		public void run() {
			native_observe(fd);
		}
	}

	/* from native_observe() */
	private static void dispatch(int descriptor, int event, String path) {
		List<FileObserver> targets = new ArrayList<>();
		synchronized (ObserverThread.observers) {
			List<WeakReference<FileObserver>> list = ObserverThread.observers.get(descriptor);
			if (list == null)
				return;
			for (WeakReference<FileObserver> ref : list) {
				FileObserver observer = ref.get();
				/* what is no event of the list, as IN_IGNORED, goes to every observer */
				if (observer != null && ((event & ALL_EVENTS) == 0 || (event & observer.mMask) != 0))
					targets.add(observer);
			}
			if ((event & IN_IGNORED) != 0)
				ObserverThread.observers.remove(descriptor);
		}
		for (FileObserver observer : targets) {
			try {
				observer.onEvent(event, path);
			} catch (Throwable throwable) {
				android.util.Log.wtf("FileObserver", "Unhandled exception in FileObserver " + observer, throwable);
			}
		}
	}

	private static final int IN_IGNORED = 0x00008000;

	private static native int native_init();
	private static native int native_addWatch(int fd, String path, int mask);
	private static native void native_removeWatch(int fd, int descriptor);
	private static native void native_observe(int fd);
}
