package android.atl;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/* What the system tells apps when another app is installed, updated or uninstalled (AOSP BroadcastHelper): the
 * ACTION_PACKAGE_* broadcasts and LauncherApps.Callback. Other apps run in processes of their own and the starter
 * installs, so this looks at the folder of installed APKs; only from the moment on when something listens. */
public class ATLPackageMonitor {
	public interface Listener {
		void onPackageChange(String packageName, boolean existed, boolean exists);
	}

	/* the starter puts an app's files down one after the other */
	private static final int SETTLE_MS = 300;

	private static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
	private static FileObserver observer;
	/* the visible packages and when their APK was written; main thread only after start() */
	private static Map<String, Long> known;
	private static Handler handler;
	private static final Runnable scan = ATLPackageMonitor::scan;

	/* a receiver for `action` was registered */
	public static void receiverRegistered(String action) {
		if (Intent.ACTION_PACKAGE_ADDED.equals(action) || Intent.ACTION_PACKAGE_REMOVED.equals(action) ||
		    Intent.ACTION_PACKAGE_REPLACED.equals(action) || Intent.ACTION_PACKAGE_FULLY_REMOVED.equals(action))
			start();
	}

	public static void addListener(Listener listener) {
		listeners.add(listener);
		start();
	}

	public static void removeListener(Listener listener) {
		listeners.remove(listener);
	}

	private static synchronized void start() {
		if (observer != null)
			return;
		handler = new Handler(Looper.getMainLooper());
		known = installed();
		observer = new FileObserver(ATLPaths.installed_apks_dir,
		                            FileObserver.MOVED_TO | FileObserver.MOVED_FROM | FileObserver.CLOSE_WRITE | FileObserver.DELETE) {
			@Override
			public void onEvent(int event, String path) {
				if (path != null && path.endsWith(".apk")) {
					handler.removeCallbacks(scan);
					handler.postDelayed(scan, SETTLE_MS);
				}
			}
		};
		observer.startWatching();
	}

	/* the app itself just installed or uninstalled something: tell it without waiting (main thread) */
	public static void check() {
		synchronized (ATLPackageMonitor.class) {
			if (observer == null)
				return;
		}
		handler.removeCallbacks(scan);
		scan();
	}

	private static Map<String, Long> installed() {
		Map<String, Long> packages = new HashMap<>();
		for (String name : ATLLoadedAppManager.getInstalledPackageNames())
			packages.put(name, ATLLoadedAppManager.apkTime(name));
		return packages;
	}

	private static void scan() {
		Map<String, Long> before = known;
		Map<String, Long> now = known = installed();
		for (String name : before.keySet())
			if (!now.containsKey(name))
				changed(name, true, false);
		for (Map.Entry<String, Long> entry : now.entrySet())
			if (!entry.getValue().equals(before.get(entry.getKey())))
				changed(entry.getKey(), before.containsKey(entry.getKey()), true);
	}

	private static void changed(String packageName, boolean existed, boolean exists) {
		boolean replacing = existed && exists;
		List<String> actions = new ArrayList<>();
		if (existed)
			actions.add(Intent.ACTION_PACKAGE_REMOVED);
		if (!exists)
			actions.add(Intent.ACTION_PACKAGE_FULLY_REMOVED);
		if (exists)
			actions.add(Intent.ACTION_PACKAGE_ADDED);
		if (replacing)
			actions.add(Intent.ACTION_PACKAGE_REPLACED);
		for (String action : actions) {
			Intent intent = new Intent(action, Uri.fromParts("package", packageName, null));
			intent.putExtra(Intent.EXTRA_UID, android.os.Process.myUid());
			if (replacing)
				intent.putExtra(Intent.EXTRA_REPLACING, true);
			Context.sendBroadcastToReceivers(intent);
		}
		for (Listener listener : listeners)
			listener.onPackageChange(packageName, existed, exists);
	}
}
