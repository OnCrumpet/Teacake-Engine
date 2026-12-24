package android.atl;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContextWrapper;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;

/* The one permission that nobody else asks the user for: the desktop has a question for the camera and the location,
 * but whoever may play sound may also record it. As on Android, the app gets the microphone after it asked for it
 * and the user agreed; the answer is kept beside the app's data folder. */
public final class MicrophonePermission {
	private MicrophonePermission() {}

	private static final String ALLOWED = "allowed";
	private static final String DENIED = "denied";
	private static final String DENIED_TWICE = "denied twice"; // from then on Android does not ask any more

	private static File file() {
		String folder = System.getenv("ANDROID_APP_DATA_DIR");
		return folder != null ? new File(folder, "microphone") : null;
	}

	private static String answer() {
		File file = file();
		if (file == null || !file.isFile())
			return "";
		try {
			return new String(Files.readAllBytes(file.toPath())).trim();
		} catch (IOException e) {
			return "";
		}
	}

	private static ATLLoadedApp app() {
		return ATLLoadedApp.getPrimaryApplication();
	}

	private static boolean requested() {
		return app().pkg.requestedPermissions.contains(Manifest.permission.RECORD_AUDIO)
		    && !PackageManager.deniedByUser(Manifest.permission.RECORD_AUDIO);
	}

	/** apps from before Android 6 do not ask; Android grants them what their manifest names */
	public static boolean granted() {
		return requested() && (app().pkg.applicationInfo.targetSdkVersion < 23 || file() == null || answer().equals(ALLOWED));
	}

	public static boolean deniedOnce() {
		return requested() && !granted() && answer().equals(DENIED);
	}

	/** whether Activity.requestPermissions() has to show the question */
	public static boolean needsQuestion() {
		return requested() && !granted() && !answer().equals(DENIED_TWICE)
		    && android.media.AudioRecord.microphonePresent();
	}

	private static void keep(String answer) {
		try {
			Files.write(file().toPath(), answer.getBytes());
		} catch (IOException e) {
			e.printStackTrace();
		}
	}

	/** the activity, without the app's own theme and view classes: those would restyle the question */
	private static class PlainContext extends ContextWrapper {
		private final Resources.Theme theme;

		PlainContext(Activity activity) {
			super(activity);
			theme = activity.getResources().newTheme();
		}

		@Override
		public Resources.Theme getTheme() {
			return theme;
		}

		@Override
		public Object getSystemService(String name) {
			if (LAYOUT_INFLATER_SERVICE.equals(name))
				return getApplicationContext().getSystemService(name);
			return super.getSystemService(name);
		}
	}

	/** then runs once the user has answered, also when they close the question without an answer */
	public static void ask(Activity activity, Runnable then) {
		Resources system = Resources.getSystem();
		String action = system.getString(com.android.internal.R.string.permgroupdesc_microphone);
		CharSequence label = activity.getApplicationInfo().loadLabel(activity.getPackageManager());
		boolean night = (activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
		int theme = night ? android.R.style.Theme_DeviceDefault_Dialog_Alert : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
		boolean before = answer().equals(DENIED);
		AlertDialog dialog = new AlertDialog.Builder(new PlainContext(activity), theme)
		    .setTitle(label + " \u2013 " + system.getString(com.android.internal.R.string.permgrouplab_microphone))
		    .setMessage(action.substring(0, 1).toUpperCase() + action.substring(1) + "?")
		    .setPositiveButton(com.android.internal.R.string.allow, (d, which) -> keep(ALLOWED))
		    .setNegativeButton(com.android.internal.R.string.deny, (d, which) -> keep(before ? DENIED_TWICE : DENIED))
		    .create();
		dialog.setOnDismissListener(d -> then.run());
		dialog.show();
	}
}
