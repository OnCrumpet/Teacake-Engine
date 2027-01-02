package android.atl;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageParser;
import android.os.Handler;
import android.os.Looper;
import android.util.Slog;
import android.atl.annotation.Export;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/* Push messages through microG. On a phone microG opens its connection to Google when the system tells it that the
 * phone has started or is online. Here it is told when it starts itself, and after an app has registered. With one microG
 * for all apps, an app that has registered once starts it with itself. Where microG lives inside the app that uses it,
 * it is told when such an app starts. An app that never registered, or a microG whose Cloud Messaging is switched
 * off (as it is at first), costs nothing but the look at two files. */
public final class ATLPush {
	private static final String TAG = "ATLPush";
	private static final String GMS = "com.google.android.gms";
	private static final String RECEIVE = "com.google.android.c2dm.intent.RECEIVE";
	private static final int START_DELAY_MS = 3000; // the app's first page goes first
	private static boolean waiting = false;

	private ATLPush() {}

	/* after Application.onCreate() of the main process */
	@Export
	static void start() {
		if (ATLLoadedApp.shared_services != null && !ATLLoadedApp.isSharedServices()) {
			if ("push".equals(ATLLoadedApp.shared_services) && registeredFile().exists())
				new Handler(Looper.getMainLooper()).postDelayed(() -> ATLPartner.wake(GMS), START_DELAY_MS);
			return;
		}
		if (registrationTime() > 0 && isSwitchedOn() && (ATLLoadedApp.isSharedServices() || receivesPush()))
			new Handler(Looper.getMainLooper()).postDelayed(ATLPush::connect, START_DELAY_MS);
	}

	private static File registeredFile() {
		return new File(ATLLoadedApp.getPrimaryApplication().getApplication().getNoBackupFilesDir(), "atl_registered_for_push");
	}

	/** an intent for a service of this app or of another one: an app registers for push messages */
	public static void onIntent(Intent intent) {
		if (!"com.google.android.c2dm.intent.REGISTER".equals(intent.getAction()))
			return;
		if (ATLLoadedApp.shared_services == null || ATLLoadedApp.isSharedServices()) {
			registering();
			return;
		}
		try {
			registeredFile().createNewFile();
		} catch (IOException e) {
			Slog.w(TAG, "push messages will not come at the next start: " + e);
		}
	}

	/* the app asks microG for an address for push messages: as soon as it is written down, messages can come */
	private static synchronized void registering() {
		if (waiting || !isSwitchedOn())
			return;
		waiting = true;
		retry(registrationTime(), 1000);
	}

	private static void retry(long before, long delay) {
		new Handler(Looper.getMainLooper()).postDelayed(() -> {
			boolean registered = registrationTime() > before;
			if (registered)
				connect();
			if (registered || delay > 60000) {
				synchronized (ATLPush.class) {
					waiting = false;
				}
			} else {
				retry(before, delay * 2);
			}
		}, delay);
	}

	/* microG does nothing more when it is connected already, or offline */
	private static void connect() {
		Slog.i(TAG, "microG, connect for push messages");
		Intent intent = new Intent("org.microg.gms.gcm.RECONNECT");
		intent.setComponent(new ComponentName(GMS, "org.microg.gms.gcm.TriggerReceiver"));
		ATLLoadedApp.getPrimaryApplication().getApplication().sendBroadcast(intent);
	}

	private static boolean receivesPush() {
		for (PackageParser.Activity receiver : ATLLoadedApp.getPrimaryApplication().pkg.receivers) {
			if (receiver.intents == null)
				continue;
			for (PackageParser.IntentInfo filter : receiver.intents) {
				if (filter.matchAction(RECEIVE))
					return true;
			}
		}
		return false;
	}

	/* when microG last wrote to its list of registered apps; 0: there is none */
	private static long registrationTime() {
		File database = new File(ATLLoadedAppManager.getDataDir(GMS), "databases/gcmstatus");
		return Math.max(database.lastModified(), new File(database + "-wal").lastModified());
	}

	private static boolean isSwitchedOn() {
		if (!ATLLoadedAppManager.isInstalled(GMS))
			return false;
		File settings = new File(ATLLoadedAppManager.getDataDir(GMS), "shared_prefs/" + GMS + "_preferences.xml");
		try {
			return new String(Files.readAllBytes(settings.toPath()), StandardCharsets.UTF_8)
			    .matches("(?s).*<boolean name=\"gcm_enable_mcs_service\" value=\"true\".*");
		} catch (IOException e) {
			return false;
		}
	}
}
