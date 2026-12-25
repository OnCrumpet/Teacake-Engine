package android.atl;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import android.Manifest;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/* What an app gets only after the user allowed it: the microphone and the user's files (storage, media, "all files
 * access"). The launcher keeps the app away from them until then, names the permissions concerned in
 * ATL_ASK_PERMISSIONS and has the question itself (ATL_ALLOW_COMMAND), since an app must not be able to answer it. The
 * launcher also remembers the answer. */
public final class AskedPermission {
	private static final long WINDOW_MS = 5000;
	/** apps ask for one permission after the other; a no counts for all that were asked for at once */
	private static final long ONE_QUESTION_MS = 1000;
	private static final int ALLOWED = 0;
	private static final int REFUSED = 3;

	public static final AskedPermission MICROPHONE = new AskedPermission("--allow-microphone", true);
	public static final AskedPermission FILES = new AskedPermission("--allow-files", false);

	private final String option;
	private final Set<String> open = new HashSet<>();
	private int refused;
	private long refusedAt = -ONE_QUESTION_MS;

	private AskedPermission(String option, boolean microphone) {
		this.option = option;
		if (System.getenv("ATL_ALLOW_COMMAND") == null)
			return;
		for (String permission : list("ATL_ASK_PERMISSIONS"))
			if (Manifest.permission.RECORD_AUDIO.equals(permission) == microphone)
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
		return MICROPHONE.has(permission) || FILES.has(permission);
	}

	/** as on Android: refused once, and the app may ask again */
	public static boolean refusedOnce(String permission) {
		return MICROPHONE.has(permission) && MICROPHONE.refused == 1 || FILES.has(permission) && FILES.refused == 1;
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

	/** asks if one of the permissions needs it; `then` runs on the main thread. After a yes to something that a running
	 * process cannot get any more (the files; sound devices where there is no sound server) the app starts again */
	public void ask(List<String> permissions, final Runnable then) {
		if (!needsQuestion(permissions)) {
			then.run();
			return;
		}
		final long xid = android.app.Activity.nativeWindowXid(); // the question stays above the app's window
		new Thread("permission") {
			@Override
			public void run() {
				int status = REFUSED;
				String handle = xid != 0 ? "x11:" + Long.toHexString(xid) : waylandHandle();
				String app = ATLLoadedApp.getPrimaryApplication().pkg.packageName;
				try {
					status = new ProcessBuilder(System.getenv("ATL_ALLOW_COMMAND"), option, handle != null ? app + "@" + handle : app)
					             .inheritIO().start().waitFor();
				} catch (java.io.IOException | InterruptedException e) {
					e.printStackTrace();
				}
				final boolean restart = status == ALLOWED && (AskedPermission.this == FILES || System.getenv("PULSE_SERVER") == null);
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
