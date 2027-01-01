package android.atl;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import android.Manifest;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/* What an app gets only after the user allowed it: the location, the camera, the microphone and the user's files
 * (storage, media, "all files access"). The desktop's own questions about location and camera are for the whole
 * engine: one yes there would count for every Android app. The launcher keeps the app away from them until then, names the permissions concerned in
 * ATL_ASK_PERMISSIONS and has the question itself (ATL_ALLOW_COMMAND), since an app must not be able to answer it. The
 * launcher also remembers the answer. */
public final class AskedPermission {
	private static final long WINDOW_MS = 5000;
	/** apps ask for one permission after the other; a no counts for all that were asked for at once */
	private static final long ONE_QUESTION_MS = 1000;
	private static final int ALLOWED = 0;
	private static final int REFUSED = 3;

	private static final Set<String> KNOWN = new HashSet<>(); // what belongs to one of the first three
	public static final AskedPermission LOCATION = new AskedPermission("--allow-location", Manifest.permission.ACCESS_FINE_LOCATION,
	                                                                   Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION);
	public static final AskedPermission CAMERA = new AskedPermission("--allow-camera", Manifest.permission.CAMERA);
	public static final AskedPermission MICROPHONE = new AskedPermission("--allow-microphone", Manifest.permission.RECORD_AUDIO);
	public static final AskedPermission FILES = new AskedPermission("--allow-files");
	private static final AskedPermission[] ALL = {LOCATION, CAMERA, MICROPHONE, FILES};

	private final String option;
	private final Set<String> open = new HashSet<>();
	private int refused;
	private long refusedAt = -ONE_QUESTION_MS;

	/* without permissions: all others */
	private AskedPermission(String option, String... permissions) {
		this.option = option;
		List<String> mine = Arrays.asList(permissions);
		KNOWN.addAll(mine);
		if (System.getenv("ATL_ALLOW_COMMAND") == null)
			return;
		for (String permission : list("ATL_ASK_PERMISSIONS"))
			if (mine.isEmpty() ? !KNOWN.contains(permission) : mine.contains(permission))
				open.add(permission);
		for (String permission : list("ATL_REFUSED_ONCE"))
			if (open.contains(permission))
				refused = 1;
	}

	private static List<String> list(String variable) {
		String list = System.getenv(variable);
		return Arrays.asList(list != null && !list.isEmpty() ? list.split(",") : new String[0]);
	}

	/** whether the app does not have the permission as the user has not allowed it (yet) */
	public static boolean missing(String permission) {
		for (AskedPermission asked : ALL)
			if (asked.has(permission))
				return true;
		return false;
	}

	/** as on Android: refused once, and the app may ask again */
	public static boolean refusedOnce(String permission) {
		for (AskedPermission asked : ALL)
			if (asked.has(permission) && asked.refused == 1)
				return true;
		return false;
	}

	/** asks for all that is among the permissions, one after the other. The files come last, as a yes starts the app
	 * again. There is no question about a location or a camera that this computer does not have */
	public static void askAll(List<String> permissions, final Runnable then) {
		askFrom(0, permissions, then);
	}

	private static void askFrom(int i, List<String> permissions, final Runnable then) {
		if (i == ALL.length) {
			then.run();
			return;
		}
		Runnable next = () -> askFrom(i + 1, permissions, then);
		if (ALL[i] == LOCATION && LOCATION.needsQuestion(permissions) && !android.location.LocationManager.available()
		    || ALL[i] == CAMERA && CAMERA.needsQuestion(permissions) && !android.hardware.camera2.impl.ExternalCameraDevice.available())
			next.run();
		else
			ALL[i].ask(permissions, next);
	}

	private synchronized boolean has(String permission) {
		return open.contains(permission);
	}

	private synchronized boolean needsQuestion(List<String> permissions) {
		if (refused > 1 || SystemClock.uptimeMillis() - refusedAt < ONE_QUESTION_MS)
			return false;
		List<String> requested = ATLLoadedApp.getPrimaryApplication().pkg.requestedPermissions;
		for (String permission : permissions)
			if (open.contains(permission) && requested.contains(permission))
				return true;
		return false;
	}

	/* on Wayland a window has its handle only once it is on the screen, and apps ask while they start */
	private static String waylandHandle() {
		Handler main = new Handler(Looper.getMainLooper());
		for (long end = SystemClock.uptimeMillis() + WINDOW_MS; SystemClock.uptimeMillis() < end; SystemClock.sleep(50)) {
			main.post(android.app.Activity::nativeExportWindow);
			String handle = android.app.Activity.nativeWaitWindowHandle(500);
			if (handle != null)
				return "wayland:" + handle;
		}
		return null;
	}

	/** the app's window as portals name it, for a question of the starter */
	static String windowName() {
		if (Looper.getMainLooper().isCurrentThread()) {
			long id = android.app.Activity.nativeWindowXid();
			String handle = id != 0 ? "x11:" + Long.toHexString(id) : android.app.Activity.nativeWaitWindowHandle(0);
			return handle == null || id != 0 ? handle : "wayland:" + handle;
		}
		java.util.concurrent.FutureTask<Long> xid = new java.util.concurrent.FutureTask<>(android.app.Activity::nativeWindowXid);
		new Handler(Looper.getMainLooper()).post(xid);
		try {
			long id = xid.get(WINDOW_MS, java.util.concurrent.TimeUnit.MILLISECONDS); // the main thread may wait for this one
			return id != 0 ? "x11:" + Long.toHexString(id) : waylandHandle();
		} catch (InterruptedException | java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
			return null;
		}
	}

	/** asks if one of the permissions needs it; `then` runs on the main thread. After a yes to something that a running
	 * process cannot get any more (the files; sound devices where there is no sound server) the app starts again */
	public void ask(List<String> permissions, final Runnable then) {
		if (!needsQuestion(permissions)) {
			then.run();
			return;
		}
		new Thread("permission") {
			@Override
			public void run() {
				int status = REFUSED;
				String handle = windowName(); // the question stays above the app's window
				String app = ATLLoadedApp.getPrimaryApplication().pkg.packageName;
				try {
					status = new ProcessBuilder(System.getenv("ATL_ALLOW_COMMAND"), option, handle != null ? app + "@" + handle : app)
					             .inheritIO().start().waitFor();
				} catch (java.io.IOException | InterruptedException e) {
					e.printStackTrace();
				}
				final boolean restart = status == ALLOWED && (AskedPermission.this == FILES || AskedPermission.this == MICROPHONE && System.getenv("PULSE_SERVER") == null);
				synchronized (AskedPermission.this) {
					if (status == ALLOWED) {
						open.clear();
					} else {
						refusedAt = SystemClock.uptimeMillis();
						if (status == REFUSED)
							refused++;
					}
				}
				new Handler(Looper.getMainLooper()).post(() -> {
					if (restart)
						System.exit(android.os.Process.EXIT_RESTART);
					then.run();
				});
			}
		}.start();
	}
}
