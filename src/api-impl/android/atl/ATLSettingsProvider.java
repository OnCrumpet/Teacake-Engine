package android.atl;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.Settings;
import java.io.FileNotFoundException;
import java.util.List;

/* The provider of the authority "settings" (AOSP packages/SettingsProvider), for apps: single settings of the table
 * system, and the files of the default sounds behind Settings.System.DEFAULT_RINGTONE_URI, DEFAULT_NOTIFICATION_URI and
 * DEFAULT_ALARM_ALERT_URI. */
public class ATLSettingsProvider extends ContentProvider {

	/* the default sounds: setting, column of the media store, title (file name in res/sounds) */
	private static final String[][] SOUNDS = {
		{          "ringtone",     "is_ringtone",      "Tea Time"},
		{"notification_sound", "is_notification",      "Teaspoon"},
		{       "alarm_alert",        "is_alarm", "Morning Bells"}
	};

	/* the media store's URI of the default sound for the setting, null for other settings */
	public static Uri defaultSound(String setting) {
		for (String[] sound : SOUNDS) {
			if (!sound[0].equals(setting))
				continue;
			ContentResolver resolver = ATLLoadedApp.getPrimaryApplication().getApplication().getContentResolver();
			try (Cursor c = resolver.query(MediaStore.Audio.Media.INTERNAL_CONTENT_URI, new String[] {"_id"},
			                               sound[1] + "=1 AND title=?", new String[] {sound[2]}, null)) {
				if (c != null && c.moveToFirst())
					return Uri.withAppendedPath(MediaStore.Audio.Media.INTERNAL_CONTENT_URI, c.getString(0));
			}
		}
		return null;
	}

	@Override
	public boolean onCreate() {
		return true;
	}

	@Override
	public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
		MatrixCursor result = new MatrixCursor(new String[] {"_id", "name", "value"});
		List<String> segments = uri.getPathSegments();
		String name = segments.size() == 2 ? segments.get(1) : selectionArgs != null && selectionArgs.length == 1 ? selectionArgs[0] : null;
		String table = segments.isEmpty() ? "" : segments.get(0);
		String value = "system".equals(table) ? ATLSettings.getSystem(name)
		             : "secure".equals(table) ? ATLSettings.getSecure(name)
		             : "global".equals(table) ? ATLSettings.getGlobal(name) : null;
		if (value != null)
			result.addRow(new Object[] {1, name, value});
		if (projection == null)
			return result;
		MatrixCursor projected = new MatrixCursor(projection);
		while (result.moveToNext()) {
			MatrixCursor.RowBuilder row = projected.newRow();
			for (String column : projection)
				row.add(result.getString(result.getColumnIndexOrThrow(column)));
		}
		return projected;
	}

	@Override
	public String getType(Uri uri) {
		return uri.getPathSegments().size() == 1 ? "vnd.android.cursor.dir/" + uri.getPathSegments().get(0)
		                                         : "vnd.android.cursor.item/" + uri.getPathSegments().get(0);
	}

	@Override
	public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
		Uri sound = defaultSound(uri.getLastPathSegment());
		if (sound == null || !"r".equals(mode))
			throw new FileNotFoundException("Direct file access no longer supported; ringtone playback is available through android.media.Ringtone");
		return ATLLoadedApp.getPrimaryApplication().getApplication().getContentResolver().openFileDescriptor(sound, mode);
	}

	@Override
	public Uri insert(Uri uri, ContentValues values) {
		throw new SecurityException("Permission denial: writing to settings requires android.permission.WRITE_SETTINGS");
	}

	@Override
	public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
		throw new SecurityException("Permission denial: writing to settings requires android.permission.WRITE_SETTINGS");
	}

	@Override
	public int delete(Uri uri, String selection, String[] selectionArgs) {
		throw new SecurityException("Permission denial: writing to settings requires android.permission.WRITE_SETTINGS");
	}
}
