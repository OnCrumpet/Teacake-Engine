package android.atl;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.UriMatcher;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.CallLog;

/* The log of phone calls (authority "call_log") after AOSP's CallLogProvider, for one app: a computer has no calls, so
 * it is empty but for what the app itself writes, such as a backup of calls that it restores. */
public class ATLCallLogProvider extends ATLPersonalProvider {
	private static final int CALLS = 1, CALLS_ID = 2, CALLS_FILTER = 3;
	private static final UriMatcher MATCHER = new UriMatcher(UriMatcher.NO_MATCH);
	static {
		MATCHER.addURI(CallLog.AUTHORITY, "calls", CALLS);
		MATCHER.addURI(CallLog.AUTHORITY, "calls/#", CALLS_ID);
		MATCHER.addURI(CallLog.AUTHORITY, "calls/filter/*", CALLS_FILTER);
	}

	public ATLCallLogProvider() {
		super("calls.db", android.Manifest.permission.READ_CALL_LOG, android.Manifest.permission.WRITE_CALL_LOG);
	}

	@Override
	Uri notificationUri() {
		return CallLog.Calls.CONTENT_URI;
	}

	@Override
	int schemaVersion() {
		return 1;
	}

	@Override
	void createSchema(SQLiteDatabase db) {
		/* CallLogDatabaseHelper */
		db.execSQL("CREATE TABLE calls (_id INTEGER PRIMARY KEY AUTOINCREMENT, number TEXT, presentation INTEGER NOT NULL DEFAULT 1, "
		           + "post_dial_digits TEXT NOT NULL DEFAULT '', via_number TEXT NOT NULL DEFAULT '', date INTEGER, duration INTEGER, "
		           + "data_usage INTEGER, type INTEGER, features INTEGER NOT NULL DEFAULT 0, subscription_component_name TEXT, subscription_id TEXT, "
		           + "phone_account_address TEXT, phone_account_hidden INTEGER NOT NULL DEFAULT 0, sub_id INTEGER DEFAULT -1, new INTEGER, "
		           + "name TEXT, numbertype INTEGER, numberlabel TEXT, countryiso TEXT, voicemail_uri TEXT, is_read INTEGER, "
		           + "geocoded_location TEXT, lookup_uri TEXT, matched_number TEXT, normalized_number TEXT, photo_id INTEGER NOT NULL DEFAULT 0, "
		           + "photo_uri TEXT, formatted_number TEXT, add_for_all_users INTEGER NOT NULL DEFAULT 1, last_modified INTEGER DEFAULT 0, "
		           + "call_screening_component_name TEXT, call_screening_app_name TEXT, block_reason INTEGER NOT NULL DEFAULT 0, "
		           + "missed_reason INTEGER NOT NULL DEFAULT 0, priority INTEGER NOT NULL DEFAULT 0, subject TEXT, location TEXT, "
		           + "composer_photo_uri TEXT, is_business_call INTEGER NOT NULL DEFAULT 0, asserted_display_name TEXT, transcription TEXT, "
		           + "transcription_state INTEGER NOT NULL DEFAULT 0)");
	}

	private static int match(Uri uri) {
		int match = MATCHER.match(uri);
		if (match == UriMatcher.NO_MATCH)
			throw new IllegalArgumentException("Unknown URL " + uri);
		return match;
	}

	@Override
	public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
		check(false, uri);
		switch (match(uri)) {
			case CALLS_ID:
				return select(uri, "calls", projection, and(selection, "_id = ?"), args(selectionArgs, uri.getLastPathSegment()), sortOrder);
			case CALLS_FILTER:
				return select(uri, "calls", projection, and(selection, "number = ?"), args(selectionArgs, uri.getPathSegments().get(2)), sortOrder);
			default:
				return select(uri, "calls", projection, selection, selectionArgs, sortOrder);
		}
	}

	@Override
	public String getType(Uri uri) {
		switch (MATCHER.match(uri)) {
			case CALLS:
			case CALLS_FILTER:
				return CallLog.Calls.CONTENT_TYPE;
			case CALLS_ID:
				return CallLog.Calls.CONTENT_ITEM_TYPE;
			default:
				return null;
		}
	}

	@Override
	public Uri insert(Uri uri, ContentValues values) {
		check(true, uri);
		if (match(uri) != CALLS)
			throw new UnsupportedOperationException("Cannot insert URL: " + uri);
		ContentValues known = known("calls", values);
		known.put(CallLog.Calls.LAST_MODIFIED, System.currentTimeMillis());
		long id = db().insert("calls", null, known);
		if (id < 0)
			return null;
		changed(false);
		return ContentUris.withAppendedId(CallLog.Calls.CONTENT_URI, id);
	}

	@Override
	public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
		check(true, uri);
		ContentValues known = known("calls", values);
		known.put(CallLog.Calls.LAST_MODIFIED, System.currentTimeMillis());
		boolean one = match(uri) == CALLS_ID;
		return told(db().update("calls", known, one ? and(selection, "_id = ?") : selection, one ? args(selectionArgs, uri.getLastPathSegment()) : selectionArgs));
	}

	@Override
	public int delete(Uri uri, String selection, String[] selectionArgs) {
		check(true, uri);
		boolean one = match(uri) == CALLS_ID;
		return told(db().delete("calls", one ? and(selection, "_id = ?") : selection, one ? args(selectionArgs, uri.getLastPathSegment()) : selectionArgs));
	}

	private int told(int rows) {
		if (rows > 0)
			changed(false);
		return rows;
	}
}
