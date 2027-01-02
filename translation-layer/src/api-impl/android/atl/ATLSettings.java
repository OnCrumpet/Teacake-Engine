package android.atl;

import android.app.ActivityThread;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;

/**
 * The values of Settings.System, Settings.Secure and Settings.Global that a phone has after its setup. The defaults are
 * those of AOSP's SettingsProvider (res/values/defaults.xml, DatabaseHelper). A setting that is not here is not set: its
 * value is null, as on a phone.
 */
public class ATLSettings {
	private static final String TAG = "ATLSettings";
	/* in the app's data directory; the name begins like no file of an app */
	private static final String ANDROID_ID_FILE = ".atl-android-id";

	private static final String SPEECH_ENGINE_FILE = ".atl-speech-engine";

	private static String androidId;

	/* AOSP moved many settings from System to Secure and from there to Global; the old place still answers */
	public static String getSystem(String name) {
		if (name == null)
			return null;
		switch (name) {
			case "accelerometer_rotation":
			case "user_rotation":
			case "pointer_speed":
			case "screen_brightness_mode":
			case "vibrate_when_ringing":
				return "0";
			case "dim_screen":
			case "dtmf_tone":
			case "haptic_feedback_enabled":
			case "show_password":
			case "sound_effects_enabled":
			case "lockscreen_sounds_enabled":
				return "1";
			case "font_scale":
				return "1.0";
			case "screen_brightness":
				return "102";
			case "screen_off_timeout":
				return "60000";
			default:
				Uri sound = ATLSettingsProvider.defaultSound(name);
				return sound != null ? sound.toString() : getSecure(name);
		}
	}

	public static String getSecure(String name) {
		if (name == null)
			return null;
		switch (name) {
			case "android_id":
				return getAndroidId();
			case "tts_default_synth":
				return getSpeechEngine();
			case "advertising_id":
				return "";
			case "limit_ad_tracking":
			case "user_setup_complete":
				return "1";
			case "accessibility_enabled":
			case "accessibility_display_inversion_enabled":
			case "accessibility_display_magnification_enabled":
			case "high_text_contrast_enabled":
			case "mock_location":
			case "show_ime_with_hard_keyboard":
			case "touch_exploration_enabled":
				return "0";
			case "location_mode":
				return "3";
			case "long_press_timeout":
				return "400";
			case "default_input_method":
			case "enabled_input_methods":
				return "com.android.inputmethod.latin/.LatinIME";
			default:
				return getGlobal(name);
		}
	}

	/** The speech engine that the user picked for this app (TtsEngines.choose()); null: the one that comes along */
	public static void setSpeechEngine(String engine) {
		File file = new File(ActivityThread.currentApplication().getApplicationInfo().dataDir, SPEECH_ENGINE_FILE);
		if (engine == null) {
			file.delete();
			return;
		}
		try (FileOutputStream out = new FileOutputStream(file)) {
			out.write(engine.getBytes(StandardCharsets.UTF_8));
		} catch (IOException e) {
			Log.w(TAG, "the speech engine is not kept", e);
		}
	}

	private static String getSpeechEngine() {
		Context context = ActivityThread.currentApplication();
		return context == null ? null : read(new File(context.getApplicationInfo().dataDir, SPEECH_ENGINE_FILE), "[\\w.]+");
	}

	public static String getGlobal(String name) {
		if (name == null)
			return null;
		switch (name) {
			case "adb_enabled":
			case "airplane_mode_on":
			case "always_finish_activities":
			case "data_roaming":
			case "development_settings_enabled":
			case "install_non_market_apps":
			case "low_power":
			case "stay_on_while_plugged_in":
			case "wait_for_debugger":
			case "zen_mode":
				return "0";
			case "auto_time":
			case "auto_time_zone":
			case "bluetooth_on":
			case "boot_count":
			case "device_provisioned":
			case "mobile_data":
			case "wifi_on":
				return "1";
			case "mode_ringer":
			case "wifi_sleep_policy":
				return "2";
			case "airplane_mode_radios":
				return "cell,bluetooth,uwb,wifi,wimax";
			case "airplane_mode_toggleable_radios":
				return "bluetooth,wifi";
			case "animator_duration_scale":
			case "transition_animation_scale":
			case "window_animation_scale":
				return "1.0";
			case "device_name":
				return Build.MODEL;
			default:
				Log.v(TAG, "not set: " + name);
				return null;
		}
	}

	/* 64 random bits as hexadecimal digits, another number for each app, which stays until the app's data is deleted. Apps
	 * use it to know a guest's device again, so it must not be the same for two people; it tells nothing about the computer. */
	private static synchronized String getAndroidId() {
		if (androidId != null)
			return androidId;
		Context context = ActivityThread.currentApplication();
		if (context == null)
			context = ATLLoadedApp.getPrimaryApplication().getApplication();
		File file = new File(context.getApplicationInfo().dataDir, ANDROID_ID_FILE);
		androidId = read(file, "[0-9a-f]{16}");
		if (androidId != null)
			return androidId;
		String made = String.format(java.util.Locale.ROOT, "%016x", new SecureRandom().nextLong());
		File written = new File(file.getPath() + "." + android.os.Process.myPid());
		try {
			try (FileOutputStream out = new FileOutputStream(written)) {
				out.write(made.getBytes(StandardCharsets.US_ASCII));
			}
			/* another process of the app may have been faster: link() leaves its file as it is */
			Os.link(written.getPath(), file.getPath());
		} catch (IOException | ErrnoException e) {
			Log.i(TAG, "android_id: " + e);
		}
		written.delete();
		String kept = read(file, "[0-9a-f]{16}");
		androidId = kept != null ? kept : made;
		return androidId;
	}

	private static String read(File file, String pattern) {
		try {
			String text = file.exists() ? new String(Files.readAllBytes(file.toPath()), StandardCharsets.US_ASCII).trim() : "";
			return text.matches(pattern) ? text : null;
		} catch (IOException e) {
			return null;
		}
	}
}
