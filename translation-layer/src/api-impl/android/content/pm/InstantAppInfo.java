package android.content.pm;

import android.graphics.drawable.Drawable;

/** An app that runs without being installed; there are none here (PackageManager.getInstantApps()). */
public final class InstantAppInfo {
	private final ApplicationInfo applicationInfo;
	private final String[] requested;
	private final String[] granted;

	public InstantAppInfo(ApplicationInfo appInfo, String[] requestedPermissions, String[] grantedPermissions) {
		applicationInfo = appInfo;
		requested = requestedPermissions;
		granted = grantedPermissions;
	}

	public ApplicationInfo getApplicationInfo() {
		return applicationInfo;
	}

	public String getPackageName() {
		return applicationInfo.packageName;
	}

	public CharSequence loadLabel(PackageManager packageManager) {
		return applicationInfo.loadLabel(packageManager);
	}

	public Drawable loadIcon(PackageManager packageManager) {
		return packageManager.getInstantAppIcon(getPackageName());
	}

	public String[] getRequestedPermissions() {
		return requested;
	}

	public String[] getGrantedPermissions() {
		return granted;
	}
}
