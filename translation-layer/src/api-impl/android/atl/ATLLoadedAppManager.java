package android.atl;

import android.annotation.Nullable;
import android.content.pm.PackageParser;
import android.util.DisplayMetrics;
import android.util.Slog;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

public final class ATLLoadedAppManager {
	private static final String TAG = "ATLLoadedAppManager";
	private static final ConcurrentHashMap<String, ATLLoadedApp> loaded_apps = new ConcurrentHashMap<>();
	private static final HashMap<String, PackageParser.Package> loaded_packages = new HashMap<>();
	/* when the APKs of loaded_packages were written: another one there means the app was updated */
	private static final HashMap<String, Long> loaded_package_times = new HashMap<>();
	private static final Object load_lock = new Object();
	private static final HashSet<String> always_visible_packages = new HashSet<>();
	private static final HashSet<String> always_allow_query_all_packages = new HashSet<>();

	static {
		// Always allow MicroG to be visible for application compatibility.
		always_visible_packages.addAll(ATLLoadedApp.google_packages);
		// Always allow MicroG to see all applications for compatibility.
		always_allow_query_all_packages.addAll(ATLLoadedApp.google_packages);
	}

	private ATLLoadedAppManager() {}

	/* adds a dir with bionic-linked libraries of a package loaded into the process to the linker's path */
	private static native void native_addLibrarySearchPath(String dir);

	@Nullable
	public static PackageParser.Package getPackageFromPackageName(String packageName) {
		ATLLoadedApp app = ATLLoadedApp.getPrimaryApplication();
		if (app.pkg.packageName.equals(packageName)) {
			return app.pkg;
		}
		if ("android".equals(packageName) || "atl".equals(packageName)) {
			return ATLLoadedApp.getSystemApplication().pkg;
		}
		app = packageName != null ? loaded_apps.get(packageName) : null;
		if (app != null) {
			return app.pkg;
		}
		return loadPackage(packageName);
	}

	@Nullable
	public static ATLLoadedApp peekAppFromPackageName(String packageName) {
		ATLLoadedApp app = ATLLoadedApp.getPrimaryApplication();
		if (app.pkg.packageName.equals(packageName)) {
			return app;
		}
		if ("android".equals(packageName) || "atl".equals(packageName)) {
			return ATLLoadedApp.getSystemApplication();
		}
		return packageName != null ? loaded_apps.get(packageName) : null;
	}

	@Nullable
	public static ATLLoadedApp getAppFromPackageName(String packageName) {
		ATLLoadedApp app = peekAppFromPackageName(packageName);
		if (app != null) {
			return app;
		}
		return loadApplication(packageName);
	}

	/* whether another package than the app runs in this process */
	static boolean hasLoadedApps() {
		synchronized (load_lock) {
			return !loaded_apps.isEmpty();
		}
	}

	/* whether a class loader is the one of another package in this process than `app` */
	static boolean isOfOtherApp(ClassLoader loader, ATLLoadedApp app) {
		if (loader == null || loader == app.class_loader)
			return false;
		if (loader == ATLLoadedApp.getPrimaryApplication().class_loader)
			return true;
		synchronized (load_lock) {
			for (ATLLoadedApp other : loaded_apps.values()) {
				if (other.isLoader(loader))
					return true;
			}
		}
		return false;
	}

	private static PackageParser.Package loadPackage(String packageName) {
		if (!isPackageVisible(ATLLoadedApp.getPrimaryApplication().pkg.packageName, packageName)) {
			// No right to view this package.
			return null;
		}
		return getInstalledPackage(packageName);
	}

	/* also one that the app does not see */
	public static PackageParser.Package getInstalledPackage(String packageName) {
		PackageParser.Package pkg;
		synchronized (load_lock) {
			ATLLoadedApp app = packageName != null ? loaded_apps.get(packageName) : null;
			if (app != null) {
				return app.pkg;
			}
			long written = apkTime(packageName);
			pkg = loaded_packages.get(packageName);
			if (pkg != null && loaded_package_times.getOrDefault(packageName, written) == written) {
				return pkg;
			}
			File installed_apk_location = new File(ATLPaths.installed_apks_dir, packageName + ".apk");
			if (!installed_apk_location.isFile()) {
				return null;
			}
			PackageParser packageParser = new PackageParser(installed_apk_location.getPath());
			pkg = packageParser.parsePackage(installed_apk_location,
			                                 installed_apk_location.getPath(), new DisplayMetrics(), 0);
			if (pkg != null) {
				setInstalledPaths(pkg);
				packageParser.collectCertificates(pkg, 0);
				if (ATLLoadedApp.google_packages.contains(packageName)) {
					ATLSigHelper.addGMSSignatures(pkg);
				}
				loaded_packages.put(packageName, pkg);
				loaded_package_times.put(packageName, written);
			} else {
				Slog.e(TAG, "Failed to load package " + packageName);
			}
		}
		return pkg;
	}

	private static ATLLoadedApp loadApplication(String packageName) {
		if (!isPackageVisible(ATLLoadedApp.getPrimaryApplication().pkg.packageName, packageName)) {
			// No right to view this package.
			return null;
		}
		ATLLoadedApp app;
		synchronized (load_lock) {
			app = loaded_apps.get(packageName);
			if (app != null) {
				return app;
			}
			Slog.i(TAG, "Attempting to load " + packageName + " into " + ATLLoadedApp.getPrimaryApplication().pkg.packageName);
			File installed_apk_location = new File(ATLPaths.installed_apks_dir, packageName + ".apk");
			File installed_lib_location = ATLPaths.nativeLibraryDir(getDataDir(packageName));
			if (!installed_apk_location.isFile()) {
				return null;
			}
			String apk_path = installed_apk_location.getPath();
			String lib_path = installed_lib_location.isDirectory() ? installed_lib_location.getPath() : null;
			try {
				boolean runs_here = ATLLoadedApp.play_services.contains(packageName);
				app = ATLLoadedApp.loadOther(apk_path, lib_path, runs_here);
				setInstalledPaths(app.pkg);
				app.pkg.applicationInfo.nativeLibraryDir = lib_path;
				/* like the linker namespace AOSP creates for the class loader (LoadedApk), so that
				 * System.loadLibrary() from the package's code can load its libraries */
				if (runs_here && lib_path != null)
					native_addLibrarySearchPath(lib_path);
				/* LoadedApk.makePaths(): and the libraries stored uncompressed in the APK */
				if (runs_here && app.pkg.applicationInfo.primaryCpuAbi != null)
					native_addLibrarySearchPath(apk_path + "!/lib/" + app.pkg.applicationInfo.primaryCpuAbi);
				Slog.i(TAG, "loadApplication(\"" + packageName + "\")");
				loaded_packages.put(packageName, app.pkg);
				loaded_apps.put(packageName, app);
			} catch (IOException e) {
				Slog.e(TAG, "Failed to load " + packageName, e);
				return null;
			}
		}
		return app;
	}

	/**
	 * The data directory of an installed package: the one main.c gives the package when it is
	 * started from its file in _installed_apks_, so the package keeps its data whether it runs as
	 * the app or is loaded into another app's process.
	 */
	public static File getDataDir(String packageName) {
		return new File(ATLPaths.app_data_dir_base, packageName + ".apk_");
	}

	/* when the APK of an installed package was written, 0 when it is not installed */
	static long apkTime(String packageName) {
		return new File(ATLPaths.installed_apks_dir, packageName + ".apk").lastModified();
	}

	public static boolean isInstalled(String packageName) {
		return new File(ATLPaths.installed_apks_dir, packageName + ".apk").isFile();
	}

	/**
	 * Start an activity of another installed package, as Android starts it in that package's own
	 * process: ATL hands the package to the program in ATL_LAUNCH_COMMAND (an app starter), or
	 * starts its file in _installed_apks_ with android-translation-layer. False when the package is
	 * the caller's own, runs in the app's process (Play Services) or is not installed.
	 */
	public static boolean startInstalledApp(String callerPackageName, String packageName) {
		return startInstalledApp(callerPackageName, packageName, null);
	}

	/* uri: a link for the app, as from its menu entry (--uri) */
	public static boolean startInstalledApp(String callerPackageName, String packageName, String uri) {
		if (packageName == null || packageName.equals(callerPackageName) ||
		    ATLLoadedApp.play_services.contains(packageName) || !isInstalled(packageName))
			return false;
		List<String> command = new ArrayList<>();
		String launchCommand = System.getenv("ATL_LAUNCH_COMMAND");
		if (launchCommand != null && !launchCommand.trim().isEmpty()) {
			command.addAll(Arrays.asList(launchCommand.trim().split("\\s+")));
			if (uri != null)
				command.addAll(Arrays.asList("--uri", uri));
			command.add(packageName);
		} else {
			command.addAll(Arrays.asList("/usr/bin/env", "android-translation-layer",
			                             new File(ATLPaths.installed_apks_dir, packageName + ".apk").getPath()));
			if (uri != null)
				command.add("--uri=" + uri);
		}
		Slog.i(TAG, "starting installed app " + packageName + ": " + command);
		try {
			new ProcessBuilder(command).inheritIO().start();
			return true;
		} catch (IOException e) {
			Slog.e(TAG, "cannot start " + packageName, e);
			return false;
		}
	}

	private static void setInstalledPaths(PackageParser.Package pkg) {
		File apk = new File(ATLPaths.installed_apks_dir, pkg.packageName + ".apk");
		pkg.applicationInfo.uid = ATLPartner.uidOf(pkg.packageName);
		pkg.applicationInfo.sourceDir = apk.getPath();
		pkg.applicationInfo.publicSourceDir = apk.getPath();
		pkg.applicationInfo.dataDir = getDataDir(pkg.packageName).getPath();
		pkg.applicationInfo.deviceProtectedDataDir = pkg.applicationInfo.dataDir + "/user_de";
		pkg.applicationInfo.nativeLibraryDir = ATLPaths.nativeLibraryDir(getDataDir(pkg.packageName)).getPath();
	}

	/**
	 * The packages the app sees, as AOSP's getInstalledPackages() with package visibility: the app
	 * itself and the packages in _installed_apks_ that it may see.
	 */
	public static List<String> getInstalledPackageNames() {
		return getInstalledPackageNames(true);
	}

	/** `visible_only` false: also those the app does not see; on Android it starts their activities all the same */
	public static List<String> getInstalledPackageNames(boolean visible_only) {
		String primaryPackageName = ATLLoadedApp.getPrimaryApplication().pkg.packageName;
		List<String> names = new ArrayList<>();
		names.add(primaryPackageName);
		String[] files = ATLPaths.installed_apks_dir.list();
		if (files != null) {
			Arrays.sort(files);
			for (String file : files) {
				if (!file.endsWith(".apk"))
					continue;
				String packageName = file.substring(0, file.length() - ".apk".length());
				if (!packageName.equals(primaryPackageName) && (!visible_only || isPackageVisible(primaryPackageName, packageName)))
					names.add(packageName);
			}
		}
		return names;
	}

	/**
	 * The package that installed `packageName` (AOSP InstallSource.mInstallerPackageName): the starter keeps it as
	 * "installer" in the PACKAGE.json next to the APK when an app store installed the app through ATL's
	 * PackageInstaller (ATL_INSTALLER_PACKAGE of ATL_INSTALL_COMMAND); null if it did not record one.
	 */
	public static String recordedInstaller(String packageName) {
		File meta = new File(ATLPaths.installed_apks_dir, packageName + ".json");
		if (!meta.isFile())
			return null;
		try {
			org.json.JSONObject json = new org.json.JSONObject(new String(java.nio.file.Files.readAllBytes(meta.toPath()),
			                                                              java.nio.charset.StandardCharsets.UTF_8));
			String installer = json.optString("installer", "");
			return installer.isEmpty() ? null : installer;
		} catch (IOException | org.json.JSONException e) {
			Slog.w(TAG, "cannot read " + meta + ": " + e);
			return null;
		}
	}

	/**
	 * The other installed apps that take `type` shared (SEND/SEND_MULTIPLE), for the share sheet, which is system UI
	 * and sees every app: {package, label, icon file}. The starter keeps the types each app takes in "share_types"
	 * of the PACKAGE.json next to its APK (from the app's filters in CATEGORY_DEFAULT); apps installed before it
	 * did lack them and are not offered.
	 */
	public static List<String[]> shareTargets(String type, String ownPackageName) {
		List<String[]> targets = new ArrayList<>();
		String[] files = ATLPaths.installed_apks_dir.list();
		if (files == null || type == null)
			return targets;
		Arrays.sort(files);
		String wanted = type.toLowerCase(java.util.Locale.ROOT);
		for (String file : files) {
			if (!file.endsWith(".json"))
				continue;
			String packageName = file.substring(0, file.length() - ".json".length());
			if (packageName.equals(ownPackageName) || always_visible_packages.contains(packageName)
			    || !new File(ATLPaths.installed_apks_dir, packageName + ".apk").isFile())
				continue;
			try {
				org.json.JSONObject meta = new org.json.JSONObject(new String(java.nio.file.Files.readAllBytes(
				    new File(ATLPaths.installed_apks_dir, file).toPath()), java.nio.charset.StandardCharsets.UTF_8));
				org.json.JSONArray types = meta.optJSONArray("share_types");
				if (types == null)
					continue;
				for (int i = 0; i < types.length(); i++) {
					if (mimeMatches(types.getString(i).toLowerCase(java.util.Locale.ROOT), wanted)) {
						File icon = new File(ATLPaths.installed_apks_dir, packageName + ".png");
						targets.add(new String[] {packageName, meta.optString("label", packageName),
						                          icon.isFile() ? icon.getPath() : null});
						break;
					}
				}
			} catch (IOException | org.json.JSONException e) {
				Slog.w(TAG, "shareTargets: cannot read " + file + ": " + e);
			}
		}
		return targets;
	}

	/* a filter's type against what is shared, both possibly with a * subtype (as Intent.normalizeMimeType/IntentFilter) */
	private static boolean mimeMatches(String filter, String type) {
		if (filter.equals("*/*") || filter.equals("*") || filter.equals(type))
			return true;
		int f = filter.indexOf('/'), t = type.indexOf('/');
		if (f < 0 || t < 0)
			return false;
		String fMain = filter.substring(0, f), tMain = type.substring(0, t);
		return fMain.equals(tMain) && (filter.endsWith("/*") || type.endsWith("/*"));
	}

	/**
	 * Find an exported content provider of another package, as AOSP's provider lookup over all
	 * packages; ATL looks only at the packages every app may see (Play Services), the provider
	 * then runs in the app's process like the rest of the package.
	 */
	@Nullable
	public static PackageParser.Provider findForeignProvider(String authority) {
		String primaryPackageName = ATLLoadedApp.getPrimaryApplication().pkg.packageName;
		for (String packageName : ATLLoadedApp.play_services) {
			if (packageName.equals(primaryPackageName)) {
				continue;
			}
			PackageParser.Package pkg = getPackageFromPackageName(packageName);
			if (pkg == null) {
				continue;
			}
			for (PackageParser.Provider provider : pkg.providers) {
				if (provider.info.exported && android.content.ContentProvider.atlHasAuthority(provider.info, authority)) {
					return provider;
				}
			}
		}
		return null;
	}

	/**
	 * Whether an app may have a component for the intent: the starter keeps the actions of an app's filters next to its APK,
	 * which is much faster to read than the APK.
	 */
	public static boolean mayTake(String packageName, android.content.Intent intent) {
		if (intent.getAction() == null || packageName.equals(ATLLoadedApp.getPrimaryApplication().pkg.packageName))
			return true;
		File meta = new File(ATLPaths.installed_apks_dir, packageName + ".json");
		synchronized (offered_actions) {
			HashSet<String> actions = offered_actions.get(packageName + meta.lastModified());
			if (actions == null) {
				try {
					org.json.JSONArray array = new org.json.JSONObject(new String(java.nio.file.Files.readAllBytes(meta.toPath()),
					                                                              java.nio.charset.StandardCharsets.UTF_8)).optJSONArray("actions");
					if (array == null)
						return true; // installed by an older starter
					actions = new HashSet<>();
					for (int i = 0; i < array.length(); i++)
						actions.add(array.getString(i));
				} catch (IOException | org.json.JSONException e) {
					return true;
				}
				offered_actions.put(packageName + meta.lastModified(), actions);
			}
			return actions.contains(intent.getAction());
		}
	}

	private static final HashMap<String, HashSet<String>> offered_actions = new HashMap<>();
	private static final HashMap<String, List<String>> offered_authorities = new HashMap<>();

	/** whether an app may have a provider for the authority, from the same file */
	static boolean mayProvide(String packageName, String authority) {
		File meta = new File(ATLPaths.installed_apks_dir, packageName + ".json");
		synchronized (offered_authorities) {
			String key = packageName + meta.lastModified();
			if (!offered_authorities.containsKey(key)) {
				List<String> authorities = null; // installed by an older starter
				try {
					org.json.JSONArray array = new org.json.JSONObject(new String(java.nio.file.Files.readAllBytes(meta.toPath()),
					                                                              java.nio.charset.StandardCharsets.UTF_8)).optJSONArray("authorities");
					if (array != null) {
						authorities = new ArrayList<>();
						for (int i = 0; i < array.length(); i++)
							authorities.add(array.getString(i));
					}
				} catch (IOException | org.json.JSONException e) {
					Slog.w(TAG, "cannot read " + meta + ": " + e);
				}
				offered_authorities.put(key, authorities);
			}
			List<String> authorities = offered_authorities.get(key);
			return authorities == null || authorities.contains(authority) || authorities.contains("?");
		}
	}
	/* what the app sees by its <queries>, by package and the time of its APK */
	private static final HashMap<String, Boolean> queried = new HashMap<>();

	/* AOSP AppsFilterUtils.canQueryViaComponents(), canQueryViaPackage() */
	private static boolean isQueried(PackageParser.Package by, String packageName) {
		if (by.queriesPackages.contains(packageName))
			return true;
		if (by.queriesIntents.isEmpty() && by.queriesProviders.isEmpty())
			return false;
		String key = packageName + apkTime(packageName);
		synchronized (queried) {
			Boolean known = queried.get(key);
			if (known != null)
				return known;
		}
		boolean sees = false;
		PackageParser.Package pkg = null;
		for (android.content.Intent intent : by.queriesIntents) {
			if (sees || !mayTake(packageName, intent))
				continue;
			if (pkg == null && (pkg = getInstalledPackage(packageName)) == null)
				return false;
			for (List<? extends PackageParser.Component<? extends PackageParser.IntentInfo>> components : Arrays.asList(pkg.activities, pkg.services, pkg.receivers)) {
				for (PackageParser.Component<? extends PackageParser.IntentInfo> component : components) {
					boolean exported = component instanceof PackageParser.Service ? ((PackageParser.Service)component).info.exported
					                                                              : ((PackageParser.Activity)component).info.exported;
					for (PackageParser.IntentInfo filter : component.intents)
						sees |= exported && filter.matchAction(intent.getAction()) && filter.matchCategories(intent.getCategories()) == null
						    && (intent.getScheme() == null || filter.hasDataScheme(intent.getScheme()));
				}
			}
		}
		if (!sees && !by.queriesProviders.isEmpty() && (pkg != null || (pkg = getInstalledPackage(packageName)) != null)) {
			for (PackageParser.Provider provider : pkg.providers) {
				for (String authority : by.queriesProviders)
					sees |= provider.info.exported && android.content.ContentProvider.atlHasAuthority(provider.info, authority);
			}
		}
		synchronized (queried) {
			queried.put(key, sees);
		}
		return sees;
	}

	/* AOSP AppsFilterImpl.shouldFilterApplication(): an app holding QUERY_ALL_PACKAGES, or one that targets SDK 29 or
	 * lower, sees every package, others what their <queries> name and the apps that use them */
	static boolean isPackageVisible(String sourcePackageName, String targetPackageName) {
		if (always_visible_packages.contains(targetPackageName) || always_allow_query_all_packages.contains(sourcePackageName))
			return true;
		ATLLoadedApp primary = ATLLoadedApp.getPrimaryApplication();
		if (!primary.pkg.packageName.equals(sourcePackageName))
			return false;
		return primary.pkg.applicationInfo.targetSdkVersion <= 29
		    || primary.pkg.requestedPermissions.contains("android.permission.QUERY_ALL_PACKAGES")
		    || ATLPartner.uses(targetPackageName) || isQueried(primary.pkg, targetPackageName);
	}
}
