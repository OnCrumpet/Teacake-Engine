package android.atl;

import android.content.ClipData;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.PackageParser;
import android.content.pm.PathPermission;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import android.os.PatternMatcher;
import android.provider.MediaStore;
import android.util.Slog;
import java.util.ArrayList;
import java.util.HashMap;

/**
 * What the providers of this app let other apps read and write: UriGrantsManagerService and the checks of
 * ContentProvider.Transport. A grant is given with an intent or by grantUriPermission(), and ends with the process.
 */
final class ATLUriGrants {
	private static final String TAG = "ATLUriGrants";
	static final int READ = Intent.FLAG_GRANT_READ_URI_PERMISSION;
	static final int WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION;

	private static final class Grant {
		Uri uri;
		boolean prefix;
		int flags;
	}

	/* by package name */
	private static final HashMap<String, ArrayList<Grant>> grants = new HashMap<>();

	/** the provider of this app for the authority, null if it has none */
	static ProviderInfo own(String authority) {
		for (PackageParser.Provider p : ATLLoadedApp.getPrimaryApplication().pkg.providers) {
			if (authority != null && ContentProvider.atlHasAuthority(p.info, authority))
				return p.info;
		}
		return null;
	}

	/** UriGrantsManagerService.checkGrantUriPermissionFromIntent() and its grant, for an intent that goes to another app */
	static void grant(String app, Intent intent) {
		if (intent == null)
			return;
		int flags = intent.getFlags();
		/* Intent.migrateExtraStreamToClipData() */
		String action = intent.getAction();
		if (Intent.ACTION_SEND.equals(action))
			grant(app, parcelable(intent, Intent.EXTRA_STREAM), READ);
		else if (Intent.ACTION_SEND_MULTIPLE.equals(action) && intent.hasExtra(Intent.EXTRA_STREAM)) {
			ArrayList<?> uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
			for (Object uri : uris != null ? uris : new ArrayList<Object>())
				grant(app, uri, READ);
		} else if (MediaStore.ACTION_IMAGE_CAPTURE.equals(action) || MediaStore.ACTION_VIDEO_CAPTURE.equals(action))
			grant(app, parcelable(intent, MediaStore.EXTRA_OUTPUT), READ | WRITE);
		if ((flags & (READ | WRITE)) == 0)
			return;
		grant(app, intent.getData(), flags);
		ClipData clip = intent.getClipData();
		for (int i = 0; clip != null && i < clip.getItemCount(); i++) {
			grant(app, clip.getItemAt(i).getUri(), flags);
			grant(app, clip.getItemAt(i).getIntent());
		}
	}

	private static Object parcelable(Intent intent, String name) {
		return intent.hasExtra(name) ? intent.getParcelableExtra(name) : null;
	}

	static void grant(String app, Object object, int flags) {
		if (!(object instanceof Uri) || (flags & (READ | WRITE)) == 0)
			return;
		Uri uri = (Uri)object;
		if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()))
			return;
		ProviderInfo info = own(uri.getAuthority());
		if (info == null)
			return;
		boolean allowed = info.grantUriPermissions && info.uriPermissionPatterns == null;
		for (PatternMatcher pattern : info.uriPermissionPatterns != null ? info.uriPermissionPatterns : new PatternMatcher[0])
			allowed |= pattern != null && uri.getPath() != null && pattern.match(uri.getPath());
		if (!allowed) {
			Slog.w(TAG, "provider " + info.name + " does not allow granting of Uri permissions");
			return;
		}
		Grant grant = new Grant();
		grant.uri = uri;
		grant.prefix = (flags & Intent.FLAG_GRANT_PREFIX_URI_PERMISSION) != 0;
		grant.flags = flags & (READ | WRITE);
		synchronized (grants) {
			ArrayList<Grant> list = grants.computeIfAbsent(app, k -> new ArrayList<>());
			for (Grant known : list) {
				if (known.uri.equals(uri) && known.prefix == grant.prefix) {
					known.flags |= grant.flags;
					return;
				}
			}
			list.add(grant);
		}
	}

	/** Context.revokeUriPermission(); app: null for all of them */
	static void revoke(String app, Uri uri, int flags) {
		synchronized (grants) {
			for (String name : grants.keySet()) {
				if (app != null && !app.equals(name))
					continue;
				for (Grant grant : grants.get(name)) {
					if (isPrefix(uri, grant.uri))
						grant.flags &= ~flags;
				}
				grants.get(name).removeIf(grant -> grant.flags == 0);
			}
		}
	}

	private static boolean isPrefix(Uri prefix, Uri uri) {
		java.util.List<String> a = prefix.getPathSegments(), b = uri.getPathSegments();
		return java.util.Objects.equals(prefix.getAuthority(), uri.getAuthority()) && a.size() <= b.size() && b.subList(0, a.size()).equals(a);
	}

	static boolean granted(String app, Uri uri, int flag) {
		synchronized (grants) {
			ArrayList<Grant> list = grants.get(app);
			for (Grant grant : list != null ? list : new ArrayList<Grant>()) {
				if ((grant.flags & flag) != 0 && (grant.prefix ? isPrefix(grant.uri, uri) : grant.uri.equals(uri)))
					return true;
			}
		}
		return false;
	}

	/** whether the app was given anything of the provider */
	static boolean grantedAny(String app, String authority) {
		synchronized (grants) {
			ArrayList<Grant> list = grants.get(app);
			for (Grant grant : list != null ? list : new ArrayList<Grant>()) {
				if (authority.equals(grant.uri.getAuthority()))
					return true;
			}
		}
		return false;
	}

	/** ActivityManagerService.checkContentProviderPermission(): whether the app may have the provider at all */
	static boolean mayOpen(String app, ProviderInfo info, String authority) {
		if (grantedAny(app, authority))
			return true;
		if (!info.exported)
			return false;
		if (holds(app, info.readPermission) || holds(app, info.writePermission))
			return true;
		for (PathPermission p : info.pathPermissions != null ? info.pathPermissions : new PathPermission[0]) {
			if ((p.getReadPermission() != null && holds(app, p.getReadPermission()))
			    || (p.getWritePermission() != null && holds(app, p.getWritePermission())))
				return true;
		}
		return false;
	}

	private static boolean holds(String app, String permission) {
		return permission == null || ATLPartner.holds(app, permission);
	}

	/** ContentProvider.enforceReadPermissionInner(), enforceWritePermissionInner() */
	static boolean may(String app, ProviderInfo info, Uri uri, int flag) {
		if (info.exported) {
			String permission = flag == READ ? info.readPermission : info.writePermission;
			if (permission != null && holds(app, permission))
				return true;
			boolean open = permission == null;
			String path = uri.getPath();
			for (PathPermission p : info.pathPermissions != null ? info.pathPermissions : new PathPermission[0]) {
				String one = flag == READ ? p.getReadPermission() : p.getWritePermission();
				if (one == null || path == null || !p.match(path))
					continue;
				if (holds(app, one))
					return true;
				open = false; // the path's permission counts instead of none for the whole provider
			}
			if (open)
				return true;
		}
		return granted(app, uri, flag);
	}

	static void enforce(String app, ProviderInfo info, Uri uri, int flag) {
		if (uri == null || uri.getAuthority() == null || !ContentProvider.atlHasAuthority(info, uri.getAuthority()))
			throw new SecurityException("The authority of the uri " + uri + " does not match the one of the contentProvider: " + info.authority);
		if (!may(app, info, uri, flag))
			throw new SecurityException("Permission Denial: " + (flag == READ ? "reading " : "writing ") + info.name + " uri " + uri + " from " + app
			                            + (info.exported ? " requires " + (flag == READ ? info.readPermission : info.writePermission) + ", or grantUriPermission()"
			                                             : " requires the provider be exported, or grantUriPermission()"));
	}
}
