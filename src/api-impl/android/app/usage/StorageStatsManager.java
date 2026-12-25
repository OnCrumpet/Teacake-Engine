package android.app.usage;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.UserHandle;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;

/* AOSP StorageStatsManager.queryStatsForPackage(). AOSP's StorageStatsService asks installd for the sizes;
 * ATL has no installd, so the package's files are measured here as installd's getAppSize() does: code = the
 * APKs, data = the data directory (the cache included), cache = cache and code_cache */
public class StorageStatsManager {
	private final Context mContext;

	/** {@hide} */
	public StorageStatsManager(Context context) {
		mContext = context;
	}

	public StorageStats queryStatsForPackage(UUID storageUuid, String packageName, UserHandle user)
	    throws PackageManager.NameNotFoundException, IOException {
		final ApplicationInfo appInfo = mContext.getPackageManager().getApplicationInfo(packageName, 0);
		final StorageStats stats = new StorageStats();
		stats.codeBytes = sizeOf(appInfo.sourceDir);
		if (appInfo.splitSourceDirs != null) {
			for (String split : appInfo.splitSourceDirs)
				stats.codeBytes += sizeOf(split);
		}
		if (appInfo.dataDir != null) {
			stats.dataBytes = sizeOf(new File(appInfo.dataDir));
			stats.cacheBytes = sizeOf(new File(appInfo.dataDir, "cache")) + sizeOf(new File(appInfo.dataDir, "code_cache"));
		}
		return stats;
	}

	/* AOSP StorageStatsService.getTotalBytes()/getFreeBytes() for the internal volume: the size of /data and
	 * what is free there (AOSP also rounds the total up to a storage size and adds the clearable cache to
	 * the free bytes; ATL does neither). */
	public long getTotalBytes(UUID storageUuid) throws IOException {
		return android.os.Environment.getDataDirectory().getTotalSpace();
	}

	public long getFreeBytes(UUID storageUuid) throws IOException {
		return android.os.Environment.getDataDirectory().getUsableSpace();
	}

	/* AOSP queryStatsForUid(): the sum of the packages of the uid; ATL's only package is the app's own */
	public StorageStats queryStatsForUid(UUID storageUuid, int uid) throws IOException {
		if (uid != android.os.Process.myUid())
			return new StorageStats();
		try {
			return queryStatsForPackage(storageUuid, mContext.getPackageName(), android.os.Process.myUserHandle());
		} catch (PackageManager.NameNotFoundException e) {
			throw new IOException(e);
		}
	}

	/* AOSP queryStatsForUser(): the sum over the packages of the user; ATL's only package is the app's own */
	public StorageStats queryStatsForUser(UUID storageUuid, UserHandle user) throws IOException {
		return queryStatsForUid(storageUuid, android.os.Process.myUid());
	}

	/* AOSP queryExternalStatsForUser(): the user's shared files by kind, here those the app may read */
	public ExternalStorageStats queryExternalStatsForUser(UUID storageUuid, UserHandle user) throws IOException {
		ExternalStorageStats stats = new ExternalStorageStats();
		addExternal(stats, android.os.Environment.getExternalStorageDirectory(), 0);
		return stats;
	}

	private static void addExternal(ExternalStorageStats stats, File directory, int depth) {
		File[] children = directory.listFiles();
		if (children == null || depth > 32)
			return;
		for (File child : children) {
			/* the user's folders are links in the app's directory; below them links are not followed */
			if (depth > 0 && Files.isSymbolicLink(child.toPath()))
				continue;
			if (child.isDirectory()) {
				addExternal(stats, child, depth + 1);
				continue;
			}
			long size = child.length();
			String type = java.net.URLConnection.guessContentTypeFromName(child.getName());
			stats.totalBytes += size;
			if (type == null)
				continue;
			if (type.startsWith("audio/"))
				stats.audioBytes += size;
			else if (type.startsWith("video/"))
				stats.videoBytes += size;
			else if (type.startsWith("image/"))
				stats.imageBytes += size;
		}
	}

	private static long sizeOf(String path) {
		return path != null ? sizeOf(new File(path)) : 0;
	}

	/* installd calculate_tree_size(): the files below the directory, symlinks not followed */
	private static long sizeOf(File file) {
		if (Files.isSymbolicLink(file.toPath()))
			return 0;
		if (!file.isDirectory())
			return file.length();
		long size = 0;
		File[] children = file.listFiles();
		if (children != null) {
			for (File child : children)
				size += sizeOf(child);
		}
		return size;
	}
}
