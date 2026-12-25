package android.app.slice;

import android.app.PendingIntent;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import java.util.Collection;
import java.util.Collections;
import java.util.Set;

/* the API of AOSP's SliceProvider; no other app asks for slices here */
public abstract class SliceProvider extends ContentProvider {
	public static final String SLICE_TYPE = "vnd.android.slice";

	private final String[] autoGrantPermissions;

	public SliceProvider(String... autoGrantPermissions) {
		this.autoGrantPermissions = autoGrantPermissions;
	}

	public SliceProvider() {
		this(new String[0]);
	}

	public Slice onBindSlice(Uri sliceUri, Set<SliceSpec> supportedSpecs) {
		return null;
	}

	public void onSlicePinned(Uri sliceUri) {}

	public void onSliceUnpinned(Uri sliceUri) {}

	public Collection<Uri> onGetSliceDescendants(Uri uri) {
		return Collections.emptyList();
	}

	public Uri onMapIntentToUri(Intent intent) {
		throw new UnsupportedOperationException("This provider has not implemented intent to uri mapping");
	}

	public PendingIntent onCreatePermissionRequest(Uri sliceUri) {
		return null;
	}

	@Override
	public final int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
		return 0;
	}

	@Override
	public final int delete(Uri uri, String selection, String[] selectionArgs) {
		return 0;
	}

	@Override
	public final Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
		return null;
	}

	@Override
	public final Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder, CancellationSignal cancellationSignal) {
		return null;
	}

	@Override
	public final Uri insert(Uri uri, ContentValues values) {
		return null;
	}

	@Override
	public final String getType(Uri uri) {
		return SLICE_TYPE;
	}
}
