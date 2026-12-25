package android.app.slice;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/* no other app shows slices here (Android's launcher and assistant do), so none is ever pinned */
public class SliceManager {
	public static final String CATEGORY_SLICE = "android.app.slice.category.SLICE";
	public static final String SLICE_METADATA_KEY = "android.metadata.SLICE_URI";

	private final Context context;
	private final Set<Uri> pinned = new HashSet<>();

	public SliceManager(Context context) {
		this.context = context;
	}

	public synchronized void pinSlice(Uri uri, Set<SliceSpec> specs) {
		pinned.add(uri);
	}

	public synchronized void unpinSlice(Uri uri) {
		pinned.remove(uri);
	}

	public synchronized List<Uri> getPinnedSlices() {
		return new java.util.ArrayList<>(pinned);
	}

	public Set<SliceSpec> getPinnedSpecs(Uri uri) {
		return Collections.emptySet();
	}

	public Collection<Uri> getSliceDescendants(Uri uri) {
		return Collections.emptyList();
	}

	public Slice bindSlice(Uri uri, Set<SliceSpec> supportedSpecs) {
		return null;
	}

	public Slice bindSlice(Intent intent, Set<SliceSpec> supportedSpecs) {
		return null;
	}

	public Uri mapIntentToUri(Intent intent) {
		return intent.getData();
	}

	public int checkSlicePermission(Uri uri, int pid, int uid) {
		return PackageManager.PERMISSION_DENIED;
	}

	public void grantSlicePermission(String toPackage, Uri uri) {}

	public void revokeSlicePermission(String toPackage, Uri uri) {}
}
