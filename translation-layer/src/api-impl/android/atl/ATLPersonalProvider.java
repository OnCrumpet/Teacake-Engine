package android.atl;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import java.io.File;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/* What the calendar and the contacts have in common: on Android both are databases that all apps with the permission
 * share. There is none on the desktop that apps could be let into without a question, so each app has its own, which
 * starts empty as on a new phone and lies in the app's data. The views of the databases have the columns of the
 * contracts, so an app's projection, selection and order go to SQLite as they are. */
abstract class ATLPersonalProvider extends ContentProvider {

	private final String file, readPermission, writePermission;
	private SQLiteDatabase db;

	ATLPersonalProvider(String file, String readPermission, String writePermission) {
		this.file = file;
		this.readPermission = readPermission;
		this.writePermission = writePermission;
	}

	@Override
	public boolean onCreate() {
		return true;
	}

	abstract int schemaVersion();
	abstract void createSchema(SQLiteDatabase db);

	static Context app() {
		return ATLLoadedApp.getPrimaryApplication().getApplication();
	}

	synchronized SQLiteDatabase db() {
		if (db == null) {
			File dir = new File(app().getDataDir(), "atl_personal");
			dir.mkdirs();
			SQLiteDatabase opened = SQLiteDatabase.openOrCreateDatabase(new File(dir, file), null);
			opened.beginTransaction(); // the app's other processes open it as well
			try {
				if (opened.getVersion() != schemaVersion()) {
					createSchema(opened);
					opened.setVersion(schemaVersion());
				}
				opened.setTransactionSuccessful();
			} finally {
				opened.endTransaction();
			}
			db = opened;
		}
		return db;
	}

	/* ContentProvider.enforceReadPermission(): the app needs the permission, as it does on Android */
	void check(boolean write, Uri uri) {
		String permission = write ? writePermission : readPermission;
		if (app().checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED)
			throw new SecurityException("Permission Denial: " + (write ? "writing " : "reading ") + getClass().getSimpleName() + " uri " + uri + " requires " + permission);
	}

	static boolean flag(Uri uri, String parameter) {
		String value = uri.getQueryParameter(parameter);
		return value != null && !"0".equals(value) && !"false".equalsIgnoreCase(value);
	}

	static String and(String selection, String condition) {
		if (selection == null || selection.trim().isEmpty())
			return condition;
		return condition == null ? selection : "(" + condition + ") AND (" + selection + ")";
	}

	/* the condition's arguments go before the app's own */
	static String[] args(String[] own, String... first) {
		if (own == null || own.length == 0)
			return first;
		String[] all = new String[first.length + own.length];
		System.arraycopy(first, 0, all, 0, first.length);
		System.arraycopy(own, 0, all, first.length, own.length);
		return all;
	}

	Cursor select(Uri uri, String view, String[] projection, String selection, String[] selectionArgs, String order) {
		Cursor c = db().query(view, projection, selection, selectionArgs, null, null, order, uri.getQueryParameter("limit"));
		c.setNotificationUri(app().getContentResolver(), notificationUri());
		return c;
	}

	abstract Uri notificationUri();

	/* a change that a sync adapter brought from the server is not to be sent there again */
	void changed(boolean bySyncAdapter) {
		app().getContentResolver().notifyChange(notificationUri(), null, !bySyncAdapter);
	}

	private final java.util.HashMap<String, Set<String>> columns = new java.util.HashMap<>();

	private synchronized Set<String> columnsOf(String table) {
		Set<String> names = columns.get(table);
		if (names == null) {
			names = new HashSet<>();
			try (Cursor c = db().rawQuery("PRAGMA table_info(" + table + ")", null)) {
				while (c.moveToNext())
					names.add(c.getString(1));
			}
			columns.put(table, names);
		}
		return names;
	}

	/* the values that are columns of the table: AOSP's providers leave out others silently or keep them elsewhere */
	ContentValues known(String table, ContentValues values) {
		ContentValues known = new ContentValues();
		if (values != null) {
			known.putAll(values);
			for (String key : new HashSet<>(known.keySet()))
				if (!columnsOf(table).contains(key))
					known.remove(key);
		}
		return known;
	}

	int count(String table, String where, String... args) {
		try (Cursor c = db().rawQuery("SELECT count(*) FROM " + table + " WHERE " + where, args)) {
			return c.moveToFirst() ? c.getInt(0) : 0;
		}
	}

	Set<Long> ids(String view, String column, String where, String[] args) {
		Set<Long> ids = new java.util.LinkedHashSet<>();
		try (Cursor c = db().query(true, view, new String[] {column}, where, args, null, null, null, null)) {
			while (c.moveToNext())
				ids.add(c.getLong(0));
		}
		return ids;
	}

	static String in(Set<Long> ids) {
		return "(" + android.text.TextUtils.join(",", ids) + ")";
	}
}
