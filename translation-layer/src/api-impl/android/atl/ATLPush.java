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
 * phone has started or is online. Here microG lives inside the app that uses it, so it is told when such an app
 * starts, and after it has registered. An app that never registered, or a microG whose Cloud Messaging is switched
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
		if (registrationTime() > 0 && isSwitchedOn() && receivesPush())
			new Handler(Looper.getMainLooper()).postDelayed(ATLPush::connect, START_DELAY_MS);
	}

	/* the app asks microG for an address for push messages: as soon as it is written down, messages can come */
	public static synchronized void registering() {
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
