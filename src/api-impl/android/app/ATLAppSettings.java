package android.app;

import android.content.Context;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.LocaleList;
import android.os.Looper;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.Properties;

/**
 * What an app sets for itself in the system's settings and what lasts until it sets something else: its languages
 * (LocaleManager.setApplicationLocales()) and its night mode (UiModeManager.setApplicationNightMode()). Android's
 * services keep them per package, ATL in a file of the app's data folder. Both change the global configuration, as
 * the app is alone in it.
 * @hide
 */
public final class ATLAppSettings {
	private static final String LOCALES = "locales", NIGHT_MODE = "night-mode";

	private static final Properties settings = new Properties();
	private static File file;
	private static int desktopNight; // the night bits of the desktop's appearance

	private ATLAppSettings() {}

	/** once, before the app's code: the global configuration as the app left it */
	public static void load(File dataDir) {
		file = new File(dataDir, "atl_app_settings");
		desktopNight = Context.sys_config.uiMode & Configuration.UI_MODE_NIGHT_MASK;
		if (!file.exists())
			return;
		try (FileInputStream in = new FileInputStream(file)) {
			settings.load(in);
		} catch (IOException | IllegalArgumentException e) {
			Log.w("ATLAppSettings", "cannot read " + file, e);
		}
		Configuration config = new Configuration(Context.sys_config);
		config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | night();
		LocaleList locales = locales();
		if (!locales.isEmpty()) {
			LocaleManager.restore(locales);
			Locale.setDefault(locales.get(0));
			config.setLocale(locales.get(0));
		}
		ActivityThread.handleConfigurationChanged(config);
	}

	private static synchronized void set(String key, String value) {
		if (value == null)
			settings.remove(key);
		else
			settings.setProperty(key, value);
		File next = new File(file.getPath() + ".new");
		try (FileOutputStream out = new FileOutputStream(next)) {
			settings.store(out, null);
		} catch (IOException e) {
			Log.w("ATLAppSettings", "cannot write " + file, e);
			return;
		}
		next.renameTo(file);
	}

	private static synchronized LocaleList locales() {
		return LocaleList.forLanguageTags(settings.getProperty(LOCALES, ""));
	}

	static void setLocales(LocaleList locales) {
		set(LOCALES, locales.isEmpty() ? null : locales.toLanguageTags());
	}

	/** the night bits for the configuration: the app's own choice, else the desktop's */
	private static synchronized int night() {
		switch (settings.getProperty(NIGHT_MODE, "")) {
			case "yes":
				return Configuration.UI_MODE_NIGHT_YES;
			case "no":
				return Configuration.UI_MODE_NIGHT_NO;
			default:
				return desktopNight;
		}
	}

	/** the desktop's night bits */
	static int desktopNight() {
		return desktopNight;
	}

	/** the desktop's night bits changed: returns the ones for the app */
	static int setDesktopNight(int bits) {
		desktopNight = bits;
		return night();
	}

	/* UiModeManagerService.setApplicationNightMode(): MODE_NIGHT_AUTO and the custom times follow the system */
	static void setNightMode(int mode) {
		String value = mode == UiModeManager.MODE_NIGHT_YES ? "yes" : mode == UiModeManager.MODE_NIGHT_NO ? "no" : null;
		synchronized (ATLAppSettings.class) {
			if (java.util.Objects.equals(value, settings.getProperty(NIGHT_MODE)))
				return;
			set(NIGHT_MODE, value);
		}
		changeConfiguration(() -> {
			Configuration config = new Configuration(Context.sys_config);
			config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | night();
			return config;
		});
	}

	/* the change comes from the system on Android: after the call returned, on the main thread */
	static void changeConfiguration(java.util.function.Supplier<Configuration> config) {
		new Handler(Looper.getMainLooper()).post(() -> {
			ActivityThread.handleConfigurationChanged(config.get());
			Activity.nativeEnsureConfiguration();
		});
	}
}
