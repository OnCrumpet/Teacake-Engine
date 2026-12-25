package android.atl;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/* The user's files (storage, media, "all files access"): the launcher keeps the app away from them until the user
 * allows it, names the permissions concerned in ATL_ASK_PERMISSIONS and has the question itself
 * (ATL_ALLOW_FILES_COMMAND), since an app must not be able to answer it. A running process cannot get more rights than
 * it began with, so after a yes the app starts again. */
public final class FilesPermission {
	private FilesPermission() {}

	/** apps ask for one permission after the other; a no counts for all that were asked for at once */
	private static final long WINDOW_MS = 5000;
	private static final long ONE_QUESTION_MS = 1000;
	private static final int ALLOWED = 0;
	private static final int REFUSED = 3;

	private static final Set<String> open = open();
	private static int refused = "1".equals(System.getenv("ATL_REFUSED_ONCE")) ? 1 : 0;
	private static long refusedAt = -ONE_QUESTION_MS;

	private static Set<String> open() {
		String list = System.getenv("ATL_ASK_PERMISSIONS");
		return list != null && System.getenv("ATL_ALLOW_FILES_COMMAND") != null
		    ? new HashSet<>(Arrays.asList(list.split(","))) : new HashSet<String>();
	}

	/** whether the app does not have the permission as the user has not allowed it (yet) */
	public static boolean missing(String permission) {
		return open.contains(permission);
	}

	/** as on Android: refused once, and the app may ask again */
	public static synchronized boolean refusedOnce(String permission) {
		return missing(permission) && refused == 1;
	}

	/** whether one of the permissions the app asks for needs the question */
	public static synchronized boolean needsQuestion(List<String> permissions) {
		if (refused > 1 || SystemClock.uptimeMillis() - refusedAt < ONE_QUESTION_MS)
			return false;
		List<String> requested = ATLLoadedApp.getPrimaryApplication().pkg.requestedPermissions;
		for (String permission : permissions)
			if (missing(permission) && requested.contains(permission))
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

	/** asks; `then` runs on the main thread after a no. After a yes the app ends and is started again */
	public static void ask(final Runnable then) {
		final long xid = android.app.Activity.nativeWindowXid(); // the question stays above the app's window
		new Thread("files permission") {
			@Override
			public void run() {
				int status = REFUSED;
				String handle = xid != 0 ? "x11:" + Long.toHexString(xid) : waylandHandle();
				String app = ATLLoadedApp.getPrimaryApplication().pkg.packageName;
				try {
					status = new ProcessBuilder(System.getenv("ATL_ALLOW_FILES_COMMAND").trim().split("\\s+")[0],
					                            "--allow-files", handle != null ? app + "@" + handle : app)
					             .inheritIO().start().waitFor();
				} catch (java.io.IOException | InterruptedException e) {
					e.printStackTrace();
				}
				synchronized (FilesPermission.class) {
					if (status == REFUSED)
						refused++;
					refusedAt = SystemClock.uptimeMillis();
				}
				final boolean allowed = status == ALLOWED;
				new Handler(Looper.getMainLooper()).post(() -> {
					if (allowed)
						System.exit(android.os.Process.EXIT_RESTART);
					then.run();
				});
			}
		}.start();
	}
}
