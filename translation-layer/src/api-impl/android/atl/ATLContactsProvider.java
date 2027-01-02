package android.atl;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.UriMatcher;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.ContactsContract;
import android.telephony.PhoneNumberUtils;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/* The contacts of Android (authority "com.android.contacts") after AOSP's ContactsProvider2, for one app: raw contacts
 * with their data rows, the contacts made of them, groups and the lookups by number and address. Raw contacts are
 * joined to one contact only when the app asks for it (AggregationExceptions). */
public class ATLContactsProvider extends ATLPersonalProvider {
	/* ContactsContract.SimContacts and Settings ask with these and take an answer for granted: there are no SIM
	 * accounts and no default account */
	@Override
	public Bundle call(String method, String arg, Bundle extras) {
		if (ContactsContract.SimContacts.QUERY_SIM_ACCOUNTS_METHOD.equals(method) || ContactsContract.Settings.QUERY_DEFAULT_ACCOUNT_METHOD.equals(method))
			return new Bundle();
		return super.call(method, arg, extras);
	}


	private static final int CONTACTS = 1, CONTACTS_ID = 2, CONTACTS_ID_DATA = 3, CONTACTS_ID_PHOTO = 4, CONTACTS_FILTER = 5, CONTACTS_ALL = 6;
	private static final int CONTACTS_LOOKUP = 7, CONTACTS_LOOKUP_ID = 8, CONTACTS_LOOKUP_DATA = 9, CONTACTS_LOOKUP_ID_DATA = 10, CONTACTS_LOOKUP_PHOTO = 11;
	private static final int CONTACTS_STREQUENT = 12, CONTACTS_STREQUENT_FILTER = 13, CONTACTS_GROUP = 14, CONTACTS_VCARD = 15, CONTACTS_VCARDS = 16;
	private static final int CONTACTS_LOOKUP_ID_PHOTO = 17;
	private static final int RAW_CONTACTS = 20, RAW_CONTACTS_ID = 21, RAW_CONTACTS_ID_DATA = 22, RAW_CONTACTS_ID_ENTITY = 23, RAW_CONTACT_ENTITIES = 24, RAW_CONTACT_ENTITIES_ID = 25;
	private static final int DATA = 30, DATA_ID = 31, PHONES = 32, PHONES_FILTER = 33, EMAILS = 34, EMAILS_LOOKUP = 35, EMAILS_FILTER = 36, POSTALS = 37;
	private static final int CONTACTABLES = 38, CONTACTABLES_FILTER = 39, PHONE_LOOKUP = 40;
	private static final int GROUPS = 50, GROUPS_ID = 51, GROUPS_SUMMARY = 52, AGGREGATION = 53, SETTINGS = 54, SYNCSTATE = 55, SYNCSTATE_ID = 56;
	private static final int DIRECTORIES = 60, PROVIDER_STATUS = 61, EMPTY = 62, DELETED_CONTACTS = 63, PHOTO_DIMENSIONS = 64;

	private static final UriMatcher MATCHER = new UriMatcher(UriMatcher.NO_MATCH);
	static {
		Object[][] uris = {
			{"contacts", CONTACTS}, {"contacts/#", CONTACTS_ID}, {"contacts/#/data", CONTACTS_ID_DATA}, {"contacts/#/entities", CONTACTS_ID_DATA},
			{"contacts/#/photo", CONTACTS_ID_PHOTO}, {"contacts/#/display_photo", CONTACTS_ID_PHOTO}, {"contacts/filter", CONTACTS}, {"contacts/filter/*", CONTACTS_FILTER},
			{"contacts/lookup/*", CONTACTS_LOOKUP}, {"contacts/lookup/*/data", CONTACTS_LOOKUP_DATA}, {"contacts/lookup/*/entities", CONTACTS_LOOKUP_DATA},
			{"contacts/lookup/*/photo", CONTACTS_LOOKUP_PHOTO}, {"contacts/lookup/*/display_photo", CONTACTS_LOOKUP_PHOTO}, {"contacts/lookup/*/#", CONTACTS_LOOKUP_ID},
			{"contacts/lookup/*/#/data", CONTACTS_LOOKUP_ID_DATA}, {"contacts/lookup/*/#/entities", CONTACTS_LOOKUP_ID_DATA},
			{"contacts/lookup/*/#/photo", CONTACTS_LOOKUP_ID_PHOTO}, {"contacts/lookup/*/#/display_photo", CONTACTS_LOOKUP_ID_PHOTO},
			{"contacts/as_vcard/*", CONTACTS_VCARD}, {"contacts/as_multi_vcard/*", CONTACTS_VCARDS}, {"contacts/strequent", CONTACTS_STREQUENT},
			{"contacts/strequent/filter/*", CONTACTS_STREQUENT_FILTER}, {"contacts/frequent", EMPTY}, {"contacts/group/*", CONTACTS_GROUP},
			{"raw_contacts", RAW_CONTACTS}, {"raw_contacts/#", RAW_CONTACTS_ID}, {"raw_contacts/#/data", RAW_CONTACTS_ID_DATA}, {"raw_contacts/#/entity", RAW_CONTACTS_ID_ENTITY},
			{"raw_contact_entities", RAW_CONTACT_ENTITIES}, {"raw_contact_entities/#", RAW_CONTACT_ENTITIES_ID},
			{"data", DATA}, {"data/#", DATA_ID}, {"data/phones", PHONES}, {"data/phones/#", DATA_ID}, {"data/phones/filter", PHONES}, {"data/phones/filter/*", PHONES_FILTER},
			{"data/emails", EMAILS}, {"data/emails/#", DATA_ID}, {"data/emails/lookup/*", EMAILS_LOOKUP}, {"data/emails/filter", EMAILS}, {"data/emails/filter/*", EMAILS_FILTER},
			{"data/postals", POSTALS}, {"data/postals/#", DATA_ID}, {"data/contactables", CONTACTABLES}, {"data/contactables/filter/*", CONTACTABLES_FILTER},
			{"data/callables", PHONES}, {"data/callables/filter/*", PHONES_FILTER}, {"phone_lookup/*", PHONE_LOOKUP},
			{"groups", GROUPS}, {"groups/#", GROUPS_ID}, {"groups_summary", GROUPS_SUMMARY}, {"aggregation_exceptions", AGGREGATION}, {"settings", SETTINGS},
			{"syncstate", SYNCSTATE}, {"syncstate/#", SYNCSTATE_ID}, {"directories", DIRECTORIES}, {"directories/#", DIRECTORIES}, {"provider_status", PROVIDER_STATUS}, {"photo_dimensions", PHOTO_DIMENSIONS},
			{"deleted_contacts", DELETED_CONTACTS}, {"profile", EMPTY}, {"profile/*", EMPTY}, {"profile/*/*", EMPTY}, {"profile/*/*/*", EMPTY},
			{"status_updates", EMPTY}, {"stream_items", EMPTY}, {"stream_items/*", EMPTY},
			/* the same with the contacts of a work profile, which there is none of */
			{"contacts/enterprise", CONTACTS}, {"contacts/filter_enterprise", CONTACTS}, {"contacts/filter_enterprise/*", CONTACTS_FILTER}, {"data_enterprise/phones", PHONES},
			{"data/phones/filter_enterprise", PHONES}, {"data/phones/filter_enterprise/*", PHONES_FILTER}, {"data/callables/filter_enterprise", PHONES},
			{"data/callables/filter_enterprise/*", PHONES_FILTER}, {"data/emails/filter_enterprise", EMAILS}, {"data/emails/filter_enterprise/*", EMAILS_FILTER},
			{"data/emails/lookup_enterprise/*", EMAILS_LOOKUP}, {"phone_lookup_enterprise/*", PHONE_LOOKUP}, {"directories_enterprise", DIRECTORIES}, {"directories_enterprise/#", DIRECTORIES}
		};
		for (Object[] uri : uris)
			MATCHER.addURI(ContactsContract.AUTHORITY, (String)uri[0], (Integer)uri[1]);
	}

	private static final String TYPE = "vnd.android.cursor.item/";
	private static final String PHONE = TYPE + "phone_v2", EMAIL = TYPE + "email_v2", NAME = TYPE + "name", POSTAL = TYPE + "postal-address_v2", PHOTO = TYPE + "photo";
	private static final String GROUP = TYPE + "group_membership", ORGANIZATION = TYPE + "organization", NICKNAME = TYPE + "nickname";

	public ATLContactsProvider() {
		super("contacts.db", android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.WRITE_CONTACTS);
	}

	@Override
	Uri notificationUri() {
		return ContactsContract.AUTHORITY_URI;
	}

	@Override
	int schemaVersion() {
		return 1;
	}

	private static final String[] RAW_SHARED = {"account_name", "account_type", "data_set", "sourceid", "backup_id", "version", "dirty"};
	private static final String[] CONTACT_SHARED = {"display_name", "display_name_alt", "display_name_source", "phonetic_name", "phonetic_name_style", "sort_key", "sort_key_alt",
	                                                "phonebook_label", "phonebook_bucket", "phonebook_label_alt", "phonebook_bucket_alt", "starred", "pinned", "send_to_voicemail",
	                                                "custom_ringtone", "times_contacted", "last_time_contacted", "x_times_contacted", "x_last_time_contacted", "lookup", "photo_id",
	                                                "photo_file_id", "photo_uri", "photo_thumb_uri", "has_phone_number", "in_visible_group", "in_default_directory",
	                                                "name_raw_contact_id", "contact_last_updated_timestamp", "is_user_profile", "contact_presence", "contact_chat_capability",
	                                                "contact_status", "contact_status_ts", "contact_status_res_package", "contact_status_label", "contact_status_icon"};

	private static String columns(String table, String[] names) {
		StringBuilder sql = new StringBuilder();
		for (String name : names)
			sql.append(", ").append(table).append('.').append(name).append(" AS ").append(name);
		return sql.toString();
	}

	private static final String ACCOUNT_AND_SET = "CASE WHEN raw_contacts.data_set IS NULL THEN raw_contacts.account_type "
	                                            + "ELSE raw_contacts.account_type || '/' || raw_contacts.data_set END AS account_type_and_data_set";

	@Override
	void createSchema(SQLiteDatabase db) {
		db.execSQL("CREATE TABLE raw_contacts (_id INTEGER PRIMARY KEY AUTOINCREMENT, contact_id INTEGER, account_name TEXT, account_type TEXT, data_set TEXT, "
		           + "sourceid TEXT, backup_id TEXT, version INTEGER NOT NULL DEFAULT 1, dirty INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0, "
		           + "raw_contact_is_read_only INTEGER NOT NULL DEFAULT 0, raw_contact_is_user_profile INTEGER NOT NULL DEFAULT 0, metadata_dirty INTEGER NOT NULL DEFAULT 0, "
		           + "aggregation_mode INTEGER NOT NULL DEFAULT 0, display_name TEXT, display_name_alt TEXT, display_name_source INTEGER NOT NULL DEFAULT 0, "
		           + "phonetic_name TEXT, phonetic_name_style TEXT, sort_key TEXT COLLATE LOCALIZED, sort_key_alt TEXT COLLATE LOCALIZED, phonebook_label TEXT, "
		           + "phonebook_bucket INTEGER, phonebook_label_alt TEXT, phonebook_bucket_alt INTEGER, name_verified INTEGER NOT NULL DEFAULT 0, "
		           + "starred INTEGER NOT NULL DEFAULT 0, pinned INTEGER NOT NULL DEFAULT 0, send_to_voicemail INTEGER DEFAULT 0, custom_ringtone TEXT, "
		           + "times_contacted INTEGER NOT NULL DEFAULT 0, last_time_contacted INTEGER, x_times_contacted INTEGER NOT NULL DEFAULT 0, x_last_time_contacted INTEGER, "
		           + "updated INTEGER NOT NULL DEFAULT 0, sync1 TEXT, sync2 TEXT, sync3 TEXT, sync4 TEXT)");
		db.execSQL("CREATE INDEX raw_contact_id ON raw_contacts (contact_id)");
		db.execSQL("CREATE TABLE data (_id INTEGER PRIMARY KEY AUTOINCREMENT, raw_contact_id INTEGER NOT NULL, mimetype TEXT NOT NULL, res_package TEXT, hash_id TEXT, "
		           + "is_read_only INTEGER NOT NULL DEFAULT 0, is_primary INTEGER NOT NULL DEFAULT 0, is_super_primary INTEGER NOT NULL DEFAULT 0, "
		           + "data_version INTEGER NOT NULL DEFAULT 0, carrier_presence INTEGER NOT NULL DEFAULT 0, preferred_phone_account_component_name TEXT, "
		           + "preferred_phone_account_id TEXT, data1 TEXT, data2 TEXT, data3 TEXT, data4 TEXT, data5 TEXT, data6 TEXT, data7 TEXT, data8 TEXT, data9 TEXT, "
		           + "data10 TEXT, data11 TEXT, data12 TEXT, data13 TEXT, data14 TEXT, data15 TEXT, data_sync1 TEXT, data_sync2 TEXT, data_sync3 TEXT, data_sync4 TEXT)");
		db.execSQL("CREATE INDEX data_raw_contact ON data (raw_contact_id)");
		db.execSQL("CREATE INDEX data_type ON data (mimetype, data1)");
		db.execSQL("CREATE TABLE groups (_id INTEGER PRIMARY KEY AUTOINCREMENT, account_name TEXT, account_type TEXT, data_set TEXT, sourceid TEXT, "
		           + "version INTEGER NOT NULL DEFAULT 1, dirty INTEGER NOT NULL DEFAULT 0, title TEXT, title_res INTEGER, res_package TEXT, notes TEXT, system_id TEXT, "
		           + "deleted INTEGER NOT NULL DEFAULT 0, group_visible INTEGER NOT NULL DEFAULT 0, should_sync INTEGER NOT NULL DEFAULT 1, auto_add INTEGER NOT NULL DEFAULT 0, "
		           + "favorites INTEGER NOT NULL DEFAULT 0, group_is_read_only INTEGER NOT NULL DEFAULT 0, sync1 TEXT, sync2 TEXT, sync3 TEXT, sync4 TEXT)");
		db.execSQL("CREATE TABLE settings (account_name TEXT, account_type TEXT, data_set TEXT, ungrouped_visible INTEGER NOT NULL DEFAULT 1, should_sync INTEGER NOT NULL DEFAULT 1, "
		           + "any_unsynced INTEGER NOT NULL DEFAULT 0, ungrouped_count INTEGER, ungrouped_phones INTEGER)");
		db.execSQL("CREATE TABLE aggregation_exceptions (_id INTEGER PRIMARY KEY, type INTEGER, raw_contact_id1 INTEGER, raw_contact_id2 INTEGER)");
		db.execSQL("CREATE TABLE syncstate (_id INTEGER PRIMARY KEY, account_name TEXT NOT NULL, account_type TEXT NOT NULL, data BLOB, UNIQUE(account_name, account_type) ON CONFLICT REPLACE)");
		db.execSQL("CREATE TABLE deleted_contacts (contact_id INTEGER PRIMARY KEY, contact_deleted_timestamp INTEGER)");
		String uri = "'" + ContactsContract.AUTHORITY_URI + "/contacts/'";
		/* a contact made of several raw contacts has the name of the best one */
		String rows = " FROM data d JOIN raw_contacts r ON d.raw_contact_id = r._id WHERE r.contact_id = n.contact_id AND d.mimetype = '";
		db.execSQL("CREATE VIEW view_contacts AS SELECT c.*, CASE WHEN photo_id IS NOT NULL THEN " + uri + " || _id || '/photo' END AS photo_uri, "
		           + "CASE WHEN photo_id IS NOT NULL THEN " + uri + " || _id || '/photo' END AS photo_thumb_uri FROM (SELECT contact_id AS _id, _id AS name_raw_contact_id, "
		           + "display_name, display_name_alt, display_name_source, phonetic_name, phonetic_name_style, sort_key, sort_key_alt, phonebook_label, phonebook_bucket, "
		           + "phonebook_label_alt, phonebook_bucket_alt, starred, pinned, send_to_voicemail, custom_ringtone, times_contacted, last_time_contacted, x_times_contacted, "
		           + "x_last_time_contacted, updated AS contact_last_updated_timestamp, 'r' || contact_id AS lookup, "
		           + "(SELECT d._id" + rows + PHOTO + "' AND d.data15 IS NOT NULL ORDER BY d.is_super_primary DESC, d.is_primary DESC LIMIT 1) AS photo_id, NULL AS photo_file_id, "
		           + "EXISTS (SELECT 1" + rows + PHONE + "' AND d.data1 IS NOT NULL) AS has_phone_number, 1 AS in_visible_group, 1 AS in_default_directory, 0 AS is_user_profile, "
		           + "NULL AS contact_presence, NULL AS contact_chat_capability, NULL AS contact_status, NULL AS contact_status_ts, NULL AS contact_status_res_package, "
		           + "NULL AS contact_status_label, NULL AS contact_status_icon FROM raw_contacts n WHERE n._id = (SELECT b._id FROM raw_contacts b WHERE b.contact_id = n.contact_id "
		           + "AND b.deleted = 0 ORDER BY b.display_name_source DESC, b._id LIMIT 1)) c");
		db.execSQL("CREATE VIEW view_raw_contacts AS SELECT raw_contacts.*, " + ACCOUNT_AND_SET + " FROM raw_contacts");
		String dataColumns = "mimetype, res_package, hash_id, is_read_only, is_primary, is_super_primary, data_version, carrier_presence, preferred_phone_account_component_name, "
		                   + "preferred_phone_account_id, data1, data2, data3, data4, data5, data6, data7, data8, data9, data10, data11, data12, data13, data14, data15, data_sync1, "
		                   + "data_sync2, data_sync3, data_sync4";
		String group = "(SELECT g.sourceid FROM groups g WHERE data.mimetype = '" + GROUP + "' AND g._id = data.data1) AS group_sourceid";
		db.execSQL("CREATE VIEW view_data AS SELECT data._id AS _id, data.raw_contact_id AS raw_contact_id, raw_contacts.contact_id AS contact_id, "
		           + "raw_contacts.raw_contact_is_user_profile AS raw_contact_is_user_profile, " + dataColumns + columns("raw_contacts", RAW_SHARED) + ", " + ACCOUNT_AND_SET + ", " + group
		           + columns("c", CONTACT_SHARED) + ", NULL AS mode, NULL AS chat_capability, NULL AS status, NULL AS status_ts, NULL AS status_res_package, NULL AS status_label, "
		           + "NULL AS status_icon, 0 AS times_used, 0 AS last_time_used FROM data JOIN raw_contacts ON data.raw_contact_id = raw_contacts._id JOIN view_contacts c ON "
		           + "c._id = raw_contacts.contact_id WHERE raw_contacts.deleted = 0");
		db.execSQL("CREATE VIEW view_entities AS SELECT raw_contacts._id AS _id, raw_contacts._id AS raw_contact_id, data._id AS data_id, raw_contacts.contact_id AS contact_id, "
		           + "raw_contacts.deleted AS deleted, raw_contacts.starred AS starred, raw_contacts.raw_contact_is_user_profile AS raw_contact_is_user_profile, "
		           + "raw_contacts.sync1 AS sync1, raw_contacts.sync2 AS sync2, raw_contacts.sync3 AS sync3, raw_contacts.sync4 AS sync4, " + dataColumns
		           + columns("raw_contacts", RAW_SHARED) + ", " + ACCOUNT_AND_SET + ", " + group + " FROM raw_contacts LEFT JOIN data ON data.raw_contact_id = raw_contacts._id");
		db.execSQL("CREATE VIEW view_groups AS SELECT groups.*, CASE WHEN data_set IS NULL THEN account_type ELSE account_type || '/' || data_set END AS account_type_and_data_set, "
		           + "(SELECT count(DISTINCT r.contact_id) FROM data d JOIN raw_contacts r ON d.raw_contact_id = r._id WHERE d.mimetype = '" + GROUP
		           + "' AND d.data1 = groups._id AND r.deleted = 0) AS summ_count, 0 AS summ_phones FROM groups");
		db.execSQL("CREATE TRIGGER raw_contact_gone AFTER DELETE ON raw_contacts BEGIN DELETE FROM data WHERE raw_contact_id = OLD._id; END");
	}

	private static String quoted(String text) {
		return DatabaseUtils.sqlEscapeString(text);
	}

	private static long parse(String number) {
		try {
			return Long.parseLong(number);
		} catch (NumberFormatException e) {
			return -1;
		}
	}

	/* the contact of a lookup key ("r12"; with a contact id behind it the id counts if the key has none) */
	private static long lookup(List<String> path) {
		String key = path.get(2);
		long id = key.startsWith("r") ? parse(key.substring(1)) : -1;
		return id < 0 && path.size() > 3 ? parse(path.get(3)) : id;
	}

	private static String digits(String number) {
		return PhoneNumberUtils.normalizeNumber(number == null ? "" : number);
	}

	/* the contacts whose name, number or address has a word that starts with the text */
	private String matching(String text) {
		String clean = text.trim();
		if (clean.isEmpty())
			return "0";
		String condition = "1";
		for (String word : clean.split("\\s+"))
			condition += " AND (' ' || replace(coalesce(display_name, ''), '-', ' ') LIKE " + quoted("% " + word + "%") + " OR _id IN (SELECT r.contact_id FROM data d JOIN raw_contacts r "
			           + "ON d.raw_contact_id = r._id WHERE d.mimetype NOT IN ('" + PHOTO + "', '" + GROUP + "') AND ' ' || d.data1 LIKE " + quoted("% " + word + "%") + "))";
		String number = digits(clean);
		if (number.length() >= 2 && clean.matches("[-+().\\d\\s]+"))
			condition = "(" + condition + ") OR _id IN (SELECT r.contact_id FROM data d JOIN raw_contacts r ON d.raw_contact_id = r._id WHERE d.mimetype = '" + PHONE + "' AND " + PLAIN_NUMBER
			          + " LIKE " + quoted("%" + number + "%") + ")";
		return "(" + condition + ")";
	}

	private static final String PLAIN_NUMBER = "replace(replace(replace(replace(replace(replace(data1, ' ', ''), '-', ''), '(', ''), ')', ''), '.', ''), '/', '')";

	@Override
	public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String order) {
		check(false, uri);
		List<String> path = uri.getPathSegments();
		int match = MATCHER.match(uri);
		String view = "view_contacts", condition = null;
		switch (match) {
			case CONTACTS:
				break;
			case CONTACTS_ID:
				condition = "_id = " + path.get(1);
				break;
			case CONTACTS_LOOKUP:
			case CONTACTS_LOOKUP_ID:
				condition = "_id = " + lookup(path);
				break;
			case CONTACTS_FILTER:
				condition = matching(path.get(2));
				break;
			case CONTACTS_STREQUENT:
				condition = "starred = 1";
				break;
			case CONTACTS_STREQUENT_FILTER:
				condition = "starred = 1 AND " + matching(path.get(3));
				break;
			case CONTACTS_GROUP:
				condition = "_id IN (SELECT r.contact_id FROM data d JOIN raw_contacts r ON d.raw_contact_id = r._id JOIN groups g ON d.data1 = g._id WHERE d.mimetype = '" + GROUP
				          + "' AND g.title = " + quoted(path.get(2)) + ")";
				break;
			case CONTACTS_VCARD:
			case CONTACTS_VCARDS: {
				MatrixCursor c = new MatrixCursor(new String[] {"_display_name", "_size"});
				c.addRow(new Object[] {"contact.vcf", null});
				return c;
			}
			case CONTACTS_ID_PHOTO:
			case CONTACTS_LOOKUP_PHOTO:
			case CONTACTS_LOOKUP_ID_PHOTO:
				view = "view_data";
				condition = "_id = (SELECT photo_id FROM view_contacts WHERE _id = " + (match == CONTACTS_ID_PHOTO ? parse(path.get(1)) : lookup(path)) + ")";
				break;
			case CONTACTS_ID_DATA:
			case CONTACTS_LOOKUP_DATA:
			case CONTACTS_LOOKUP_ID_DATA: {
				String contact = "contact_id = " + (match == CONTACTS_ID_DATA ? parse(path.get(1)) : lookup(path));
				if (path.get(path.size() - 1).equals("entities")) // the rows of the data with the id of the raw contact
					view = "(SELECT v.*, v._id AS data_id FROM view_data v)";
				else
					view = "view_data";
				condition = contact;
				break;
			}
			case RAW_CONTACTS_ID:
				condition = "_id = " + path.get(1);
			case RAW_CONTACTS:
				view = "view_raw_contacts";
				break;
			case RAW_CONTACTS_ID_DATA:
				view = "view_data";
				condition = "raw_contact_id = " + path.get(1);
				break;
			case RAW_CONTACTS_ID_ENTITY:
			case RAW_CONTACT_ENTITIES_ID:
				condition = "_id = " + path.get(1);
			case RAW_CONTACT_ENTITIES:
				view = "view_entities";
				break;
			case DATA_ID:
				condition = "_id = " + parse(uri.getLastPathSegment());
			case DATA:
				view = "view_data";
				break;
			case PHONES:
			case PHONES_FILTER:
				view = "view_data";
				condition = "mimetype = '" + PHONE + "'";
				break;
			case EMAILS:
			case EMAILS_FILTER:
				view = "view_data";
				condition = "mimetype = '" + EMAIL + "'";
				break;
			case EMAILS_LOOKUP:
				view = "view_data";
				condition = "mimetype = '" + EMAIL + "' AND lower(data1) = lower(" + quoted(path.get(3)) + ")";
				break;
			case POSTALS:
				view = "view_data";
				condition = "mimetype = '" + POSTAL + "'";
				break;
			case CONTACTABLES:
			case CONTACTABLES_FILTER:
				view = "view_data";
				condition = "mimetype IN ('" + PHONE + "', '" + EMAIL + "')";
				break;
			case PHONE_LOOKUP:
				return phoneLookup(uri, path.get(1), projection, selection, selectionArgs, order);
			case GROUPS_ID:
				condition = "_id = " + path.get(1);
			case GROUPS:
			case GROUPS_SUMMARY:
				view = "view_groups";
				break;
			case AGGREGATION:
				view = "aggregation_exceptions";
				break;
			case SETTINGS:
				view = "settings";
				break;
			case SYNCSTATE_ID:
				condition = "_id = " + path.get(1);
			case SYNCSTATE:
				view = "syncstate";
				break;
			case DELETED_CONTACTS:
				view = "deleted_contacts";
				break;
			case DIRECTORIES:
				view = "(SELECT 0 AS _id, NULL AS accountType, NULL AS accountName, 'com.android.providers.contacts' AS packageName, NULL AS typeResourceId, NULL AS displayName, "
				     + "'com.android.contacts' AS authority, 0 AS exportSupport, 2 AS shortcutSupport, 3 AS photoSupport)";
				if (path.size() > 1)
					condition = "_id = " + path.get(1);
				break;
			case PROVIDER_STATUS:
				view = "(SELECT 0 AS status, 0 AS database_creation_timestamp)";
				break;
			case PHOTO_DIMENSIONS: // the sizes of AOSP's PhotoProcessor
				view = "(SELECT 720 AS display_max_dim, 96 AS thumbnail_max_dim)";
				break;
			case EMPTY:
				view = path.contains("raw_contacts") ? "view_raw_contacts" : path.contains("data") ? "view_data" : "view_contacts";
				if (projection == null || !(path.get(0).equals("profile") || path.get(0).equals("contacts")))
					return new MatrixCursor(projection != null ? projection : new String[] {"_id"});
				condition = "0";
				break;
			default:
				throw new IllegalArgumentException("Unknown URL " + uri);
		}
		if (match == PHONES_FILTER || match == EMAILS_FILTER || match == CONTACTABLES_FILTER)
			condition += " AND contact_id IN (SELECT _id FROM view_contacts WHERE " + matching(uri.getLastPathSegment()) + ")";
		if (match == CONTACTS_FILTER && order == null)
			order = "sort_key";
		/* a sync adapter gives its account in the URI (AOSP appendAccountFromParameter()) */
		if (uri.getQueryParameter("account_name") != null && (view.equals("view_raw_contacts") || view.equals("view_groups") || view.equals("view_data") || view.equals("view_entities")
		                                                     || view.equals("settings"))) {
			condition = and(condition, "account_name = " + quoted(uri.getQueryParameter("account_name")));
			if (uri.getQueryParameter("account_type") != null)
				condition = and(condition, "account_type = " + quoted(uri.getQueryParameter("account_type")));
		}
		Cursor c = select(uri, view, projection, condition == null ? selection : and(selection, condition), selectionArgs, order);
		if (flag(uri, "android.provider.extra.ADDRESS_BOOK_INDEX") || flag(uri, "address_book_index_extras"))
			addIndex(c, view, condition == null ? selection : and(selection, condition), selectionArgs);
		return c;
	}

	/* ContactsContract.Contacts.EXTRA_ADDRESS_BOOK_INDEX: the letters of the list and how many rows each has */
	private void addIndex(Cursor c, String view, String selection, String[] selectionArgs) {
		java.util.ArrayList<String> titles = new java.util.ArrayList<>();
		java.util.ArrayList<Integer> counts = new java.util.ArrayList<>();
		try (Cursor letters = db().query(view, new String[] {"phonebook_label", "count(*)"}, selection, selectionArgs, "phonebook_label", null, "sort_key")) {
			while (letters.moveToNext()) {
				titles.add(letters.isNull(0) ? "" : letters.getString(0));
				counts.add(letters.getInt(1));
			}
		}
		Bundle extras = new Bundle();
		extras.putStringArray("android.provider.extra.ADDRESS_BOOK_INDEX_TITLES", titles.toArray(new String[0]));
		int[] numbers = new int[counts.size()];
		for (int i = 0; i < numbers.length; i++)
			numbers[i] = counts.get(i);
		extras.putIntArray("android.provider.extra.ADDRESS_BOOK_INDEX_COUNTS", numbers);
		c.setExtras(extras);
	}

	/* PhoneLookup: the contacts with this number, however it is written */
	private Cursor phoneLookup(Uri uri, String number, String[] projection, String selection, String[] selectionArgs, String order) {
		StringBuilder found = new StringBuilder("-1");
		if (flag(uri, "sip")) {
			try (Cursor c = db().rawQuery("SELECT _id FROM data WHERE mimetype = '" + TYPE + "sip_address' AND lower(data1) = lower(?)", new String[] {number})) {
				while (c.moveToNext())
					found.append(',').append(c.getLong(0));
			}
		} else if (!digits(number).isEmpty()) {
			try (Cursor c = db().rawQuery("SELECT _id, data1 FROM data WHERE mimetype = '" + PHONE + "' AND data1 IS NOT NULL", null)) {
				while (c.moveToNext())
					if (PhoneNumberUtils.compare(c.getString(1), number))
						found.append(',').append(c.getLong(0));
			}
		}
		String view = "(SELECT c.*, d.contact_id AS contact_id, d._id AS data_id, d.data1 AS number, d.data2 AS type, d.data3 AS label, d.data4 AS normalized_number, "
		            + "d.preferred_phone_account_component_name AS preferred_phone_account_component_name, d.preferred_phone_account_id AS preferred_phone_account_id "
		            + "FROM view_data d JOIN view_contacts c ON d.contact_id = c._id WHERE d._id IN (" + found + "))";
		return select(uri, view, projection, selection, selectionArgs, order);
	}

	/* ---- changes ---- */

	private static String text(ContentValues values, String key) {
		String text = values.getAsString(key);
		return text == null || text.trim().isEmpty() ? null : text.trim();
	}

	private static String joined(String... parts) {
		StringBuilder text = new StringBuilder();
		for (String part : parts)
			if (part != null)
				text.append(text.length() > 0 ? " " : "").append(part);
		return text.length() > 0 ? text.toString() : null;
	}

	/* DataRowHandlerForStructuredName: the whole name and its parts fill each other in */
	private static void completeName(ContentValues row) {
		String[] parts = {"data4", "data2", "data5", "data3", "data6"}; // prefix, given, middle, family, suffix
		boolean hasParts = false;
		for (String part : parts)
			hasParts |= text(row, part) != null;
		String name = text(row, "data1");
		if (name == null && hasParts) {
			row.put("data1", joined(text(row, "data4"), text(row, "data2"), text(row, "data5"), text(row, "data3"), text(row, "data6")));
		} else if (name != null && !hasParts) {
			int comma = name.indexOf(','), space = name.lastIndexOf(' ');
			if (comma > 0) {
				row.put("data3", name.substring(0, comma).trim());
				row.put("data2", name.substring(comma + 1).trim());
			} else if (space > 0) {
				int first = name.indexOf(' ');
				row.put("data2", name.substring(0, first));
				if (first < space)
					row.put("data5", name.substring(first + 1, space).trim());
				row.put("data3", name.substring(space + 1));
			} else {
				row.put("data2", name);
			}
		}
	}

	private static void complete(String type, ContentValues row) {
		if (NAME.equals(type)) {
			completeName(row);
		} else if (PHONE.equals(type) && row.getAsString("data1") != null && row.getAsString("data4") == null) {
			row.put("data4", digits(row.getAsString("data1")));
		} else if (POSTAL.equals(type) && text(row, "data1") == null) {
			StringBuilder address = new StringBuilder();
			for (String part : new String[] {"data4", "data5", "data6", "data7", "data8", "data9", "data10"})
				if (text(row, part) != null)
					address.append(address.length() > 0 ? "\n" : "").append(text(row, part));
			if (address.length() > 0)
				row.put("data1", address.toString());
		}
	}

	/* NameSplitter and AbstractContactAggregator.updateDisplayName(): the name a raw contact is shown with comes from its
	 * name, else its nickname, company, number or mail address */
	private void updateName(long raw, boolean sync) {
		String name = null, alternative = null, phonetic = null;
		int source = 0;
		String rank = "CASE mimetype WHEN '" + NAME + "' THEN 40 WHEN '" + NICKNAME + "' THEN 35 WHEN '" + ORGANIZATION + "' THEN 30 WHEN '" + PHONE + "' THEN 20 WHEN '" + EMAIL + "' THEN 10 ELSE 0 END";
		try (Cursor c = db().rawQuery("SELECT " + rank + " AS source, coalesce(data1, CASE WHEN mimetype = '" + ORGANIZATION + "' THEN data4 END), data2, data3, data7, data8, data9 FROM data "
		                              + "WHERE raw_contact_id = " + raw + " AND source > 0 ORDER BY source DESC, is_primary DESC, _id", null)) {
			while (name == null && c.moveToNext()) {
				if (c.isNull(1) || c.getString(1).trim().isEmpty())
					continue;
				source = c.getInt(0);
				name = alternative = c.getString(1).trim();
				if (source == 40) {
					if (!c.isNull(2) && !c.isNull(3) && !c.getString(3).trim().isEmpty() && !c.getString(2).trim().isEmpty())
						alternative = c.getString(3).trim() + ", " + name.replace(c.getString(3).trim(), "").trim();
					phonetic = joined(c.getString(6), c.getString(5), c.getString(4)); // family, middle, given
				}
			}
		}
		ContentValues row = new ContentValues();
		row.put("display_name", name);
		row.put("display_name_alt", alternative);
		row.put("display_name_source", source);
		row.put("phonetic_name", phonetic);
		row.put("phonetic_name_style", "0");
		row.put("sort_key", phonetic != null ? phonetic : name);
		row.put("sort_key_alt", phonetic != null ? phonetic : alternative);
		for (String suffix : new String[] {"", "_alt"}) {
			String key = suffix.isEmpty() ? row.getAsString("sort_key") : row.getAsString("sort_key_alt");
			String letter = key == null ? "" : java.text.Normalizer.normalize(key.substring(0, key.offsetByCodePoints(0, 1)), java.text.Normalizer.Form.NFD);
			letter = letter.isEmpty() ? "…" : letter.substring(0, letter.offsetByCodePoints(0, 1)).toUpperCase();
			boolean isLetter = Character.isLetter(letter.codePointAt(0));
			row.put("phonebook_label" + suffix, isLetter || key == null ? letter : "#");
			row.put("phonebook_bucket" + suffix, isLetter ? letter.codePointAt(0) : 0);
		}
		row.put("updated", System.currentTimeMillis());
		if (!sync)
			row.put("dirty", 1);
		db().update("raw_contacts", row, "_id = " + raw, null);
		db().execSQL("UPDATE raw_contacts SET version = version + 1 WHERE _id = " + raw);
	}

	private void account(Uri uri, ContentValues row) {
		for (String key : new String[] {"account_name", "account_type", "data_set"})
			if (!row.containsKey(key) && uri.getQueryParameter(key) != null)
				row.put(key, uri.getQueryParameter(key));
		if ((text(row, "account_name") == null) != (text(row, "account_type") == null))
			throw new IllegalArgumentException("Must specify both or neither of ACCOUNT_NAME and ACCOUNT_TYPE");
	}

	private long insertData(ContentValues values, boolean sync) {
		ContentValues row = known("data", values);
		row.remove("_id");
		String type = text(values, "mimetype");
		if (type == null)
			throw new IllegalArgumentException("mimetype is required");
		Long raw = row.getAsLong("raw_contact_id");
		if (raw == null)
			throw new IllegalArgumentException("raw_contact_id is required");
		if (GROUP.equals(type) && !row.containsKey("data1") && values.getAsString("group_sourceid") != null)
			row.put("data1", groupOf(raw, values.getAsString("group_sourceid")));
		complete(type, row);
		row.put("mimetype", type);
		onlyPrimary(row, raw, type);
		long id = db().insertOrThrow("data", null, row);
		updateName(raw, sync);
		return id;
	}

	private long groupOf(long raw, String sourceId) {
		String[] account = {null, null};
		try (Cursor c = db().rawQuery("SELECT account_name, account_type FROM raw_contacts WHERE _id = " + raw, null)) {
			if (c.moveToFirst()) {
				account[0] = c.getString(0);
				account[1] = c.getString(1);
			}
		}
		try (Cursor c = db().rawQuery("SELECT _id FROM groups WHERE sourceid = ? AND account_name IS ? AND account_type IS ?", new String[] {sourceId, String.valueOf(account[0]), String.valueOf(account[1])})) {
			if (c.moveToFirst())
				return c.getLong(0);
		}
		ContentValues group = new ContentValues();
		group.put("sourceid", sourceId);
		group.put("account_name", account[0]);
		group.put("account_type", account[1]);
		return db().insertOrThrow("groups", null, group);
	}

	/* a row that becomes the primary one of its kind takes that from the others */
	private void onlyPrimary(ContentValues row, long raw, String type) {
		String same = " AND mimetype = " + quoted(type);
		Integer isSuper = row.getAsInteger("is_super_primary"), primary = row.getAsInteger("is_primary");
		if (isSuper != null && isSuper != 0) {
			row.put("is_primary", 1);
			db().execSQL("UPDATE data SET is_super_primary = 0 WHERE raw_contact_id IN (SELECT _id FROM raw_contacts WHERE contact_id = (SELECT contact_id FROM raw_contacts WHERE _id = " + raw + "))" + same);
		}
		if ((isSuper != null && isSuper != 0) || (primary != null && primary != 0))
			db().execSQL("UPDATE data SET is_primary = 0 WHERE raw_contact_id = " + raw + same);
	}

	@Override
	public Uri insert(Uri uri, ContentValues values) {
		check(true, uri);
		boolean sync = flag(uri, ContactsContract.CALLER_IS_SYNCADAPTER);
		ContentValues given = values != null ? new ContentValues(values) : new ContentValues();
		long id;
		switch (MATCHER.match(uri)) {
			case RAW_CONTACTS:
			case CONTACTS: {
				if (MATCHER.match(uri) == CONTACTS)
					throw new UnsupportedOperationException("Aggregate contacts are created automatically");
				ContentValues row = known("raw_contacts", given);
				row.remove("_id");
				row.remove("contact_id");
				account(uri, row);
				row.put("updated", System.currentTimeMillis());
				if (!sync)
					row.put("dirty", 1);
				id = db().insertOrThrow("raw_contacts", null, row);
				/* the contact has the number of its first raw contact */
				db().execSQL("UPDATE raw_contacts SET contact_id = _id WHERE _id = " + id);
				break;
			}
			case RAW_CONTACTS_ID_DATA:
			case RAW_CONTACTS_ID_ENTITY:
				given.put("raw_contact_id", parse(uri.getPathSegments().get(1)));
			case DATA:
				id = insertData(given, sync);
				break;
			case GROUPS: {
				ContentValues row = known("groups", given);
				account(uri, row);
				if (!sync)
					row.put("dirty", 1);
				id = db().insertOrThrow("groups", null, row);
				break;
			}
			case SETTINGS: {
				ContentValues row = known("settings", given);
				account(uri, row);
				db().delete("settings", "account_name = ? AND account_type = ?", new String[] {String.valueOf(row.getAsString("account_name")), String.valueOf(row.getAsString("account_type"))});
				id = db().insertOrThrow("settings", null, row);
				break;
			}
			case SYNCSTATE: {
				ContentValues row = known("syncstate", given);
				account(uri, row);
				id = db().insertOrThrow("syncstate", null, row);
				break;
			}
			case EMPTY:
				throw new UnsupportedOperationException("not available here: " + uri);
			default:
				throw new IllegalArgumentException("Unknown URL " + uri);
		}
		changed(sync);
		return ContentUris.withAppendedId(uri, id);
	}

	@Override
	public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
		check(true, uri);
		boolean sync = flag(uri, ContactsContract.CALLER_IS_SYNCADAPTER);
		List<String> path = uri.getPathSegments();
		int match = MATCHER.match(uri), count;
		switch (match) {
			case DATA_ID:
				selection = and(selection, "_id = " + parse(uri.getLastPathSegment()));
			case DATA:
			case PHONES:
			case EMAILS:
			case POSTALS:
			case RAW_CONTACTS_ID_DATA: {
				if (match == RAW_CONTACTS_ID_DATA)
					selection = and(selection, "raw_contact_id = " + path.get(1));
				Set<Long> rows = ids("view_data", "_id", selection, selectionArgs);
				for (long id : rows) {
					ContentValues row = known("data", values);
					row.remove("_id");
					row.remove("raw_contact_id");
					long raw;
					String type;
					try (Cursor c = db().rawQuery("SELECT raw_contact_id, mimetype FROM data WHERE _id = " + id, null)) {
						c.moveToFirst();
						raw = c.getLong(0);
						type = c.getString(1);
					}
					if (NAME.equals(type) && row.containsKey("data1") != (row.containsKey("data2") || row.containsKey("data3") || row.containsKey("data5"))) {
						if (row.containsKey("data1")) { // a new whole name has new parts, and the other way round
							for (String part : new String[] {"data2", "data3", "data4", "data5", "data6"})
								row.putNull(part);
						} else {
							try (Cursor c = db().rawQuery("SELECT data2, data3, data4, data5, data6 FROM data WHERE _id = " + id, null)) {
								c.moveToFirst();
								for (int i = 0; i < 5; i++)
									if (!row.containsKey("data" + (i + 2)))
										row.put("data" + (i + 2), c.getString(i));
							}
							row.putNull("data1");
						}
					} else if (PHONE.equals(type) && row.containsKey("data1") && !row.containsKey("data4")) {
						row.putNull("data4");
					}
					if (!row.keySet().isEmpty()) {
						if (row.containsKey("data1") || NAME.equals(type))
							complete(type, row);
						onlyPrimary(row, raw, type);
						db().update("data", row, "_id = " + id, null);
						db().execSQL("UPDATE data SET data_version = data_version + 1 WHERE _id = " + id);
						updateName(raw, sync);
					}
				}
				count = rows.size();
				break;
			}
			case RAW_CONTACTS_ID:
				selection = and(selection, "_id = " + path.get(1));
			case RAW_CONTACTS: {
				ContentValues row = known("raw_contacts", values);
				row.remove("_id");
				row.remove("contact_id");
				if (!sync && !row.containsKey("dirty"))
					row.put("dirty", 1);
				row.put("updated", System.currentTimeMillis());
				Set<Long> rows = ids("view_raw_contacts", "_id", selection, selectionArgs);
				count = rows.isEmpty() ? 0 : db().update("raw_contacts", row, "_id IN " + in(rows), null);
				break;
			}
			case CONTACTS_ID:
			case CONTACTS_LOOKUP:
			case CONTACTS_LOOKUP_ID:
				selection = and(selection, "_id = " + (match == CONTACTS_ID ? parse(path.get(1)) : lookup(path)));
			case CONTACTS: {
				ContentValues row = new ContentValues();
				for (String key : new String[] {"starred", "pinned", "send_to_voicemail", "custom_ringtone", "times_contacted", "last_time_contacted"})
					if (values.containsKey(key))
						row.put(key, values.getAsString(key));
				Set<Long> rows = ids("view_contacts", "_id", selection, selectionArgs);
				count = rows.isEmpty() || row.size() == 0 ? 0 : rows.size();
				if (count > 0) {
					row.put("updated", System.currentTimeMillis());
					db().update("raw_contacts", row, "contact_id IN " + in(rows), null);
				}
				break;
			}
			case GROUPS_ID:
				selection = and(selection, "_id = " + path.get(1));
			case GROUPS: {
				ContentValues row = known("groups", values);
				if (!sync && !row.containsKey("dirty"))
					row.put("dirty", 1);
				count = db().update("groups", row, selection, selectionArgs);
				break;
			}
			case AGGREGATION: {
				ContentValues row = known("aggregation_exceptions", values);
				long one = row.getAsLong("raw_contact_id1"), two = row.getAsLong("raw_contact_id2");
				long low = Math.min(one, two), high = Math.max(one, two);
				int type = row.getAsInteger("type");
				db().delete("aggregation_exceptions", "raw_contact_id1 = " + low + " AND raw_contact_id2 = " + high, null);
				if (type != ContactsContract.AggregationExceptions.TYPE_AUTOMATIC) {
					row.put("raw_contact_id1", low);
					row.put("raw_contact_id2", high);
					db().insertOrThrow("aggregation_exceptions", null, row);
				}
				if (type == ContactsContract.AggregationExceptions.TYPE_KEEP_TOGETHER)
					db().execSQL("UPDATE raw_contacts SET contact_id = (SELECT contact_id FROM raw_contacts WHERE _id = " + low + ") WHERE contact_id = (SELECT contact_id FROM raw_contacts WHERE _id = " + high + ")");
				else // on its own again, with a number no other contact has
					db().execSQL("UPDATE raw_contacts SET contact_id = CASE WHEN EXISTS (SELECT 1 FROM raw_contacts o WHERE o.contact_id = raw_contacts._id AND o._id != raw_contacts._id) "
					             + "THEN (SELECT max(max(contact_id), max(_id)) + 1 FROM raw_contacts) ELSE _id END WHERE _id = " + high
					             + " AND contact_id = (SELECT contact_id FROM raw_contacts WHERE _id = " + low + ")");
				count = 1;
				break;
			}
			case SETTINGS:
				count = db().update("settings", known("settings", values), selection, selectionArgs);
				break;
			case SYNCSTATE_ID:
				selection = and(selection, "_id = " + path.get(1));
			case SYNCSTATE:
				count = db().update("syncstate", known("syncstate", values), selection, selectionArgs);
				break;
			case EMPTY:
				count = 0;
				break;
			default:
				throw new IllegalArgumentException("Unknown URL " + uri);
		}
		if (count > 0)
			changed(sync);
		return count;
	}

	@Override
	public int delete(Uri uri, String selection, String[] selectionArgs) {
		check(true, uri);
		boolean sync = flag(uri, ContactsContract.CALLER_IS_SYNCADAPTER);
		List<String> path = uri.getPathSegments();
		int match = MATCHER.match(uri), count;
		switch (match) {
			case CONTACTS_ID:
			case CONTACTS_LOOKUP:
			case CONTACTS_LOOKUP_ID:
				selection = and(selection, "_id = " + (match == CONTACTS_ID ? parse(path.get(1)) : lookup(path)));
			case CONTACTS: {
				Set<Long> contacts = ids("view_contacts", "_id", selection, selectionArgs);
				count = contacts.size();
				if (count > 0)
					deleteRaw(ids("raw_contacts", "_id", "contact_id IN " + in(contacts), null), sync);
				break;
			}
			case RAW_CONTACTS_ID:
				selection = and(selection, "_id = " + path.get(1));
			case RAW_CONTACTS: {
				Set<Long> rows = ids("view_raw_contacts", "_id", selection, selectionArgs);
				count = rows.size();
				if (count > 0)
					deleteRaw(rows, sync);
				break;
			}
			case DATA_ID:
				selection = and(selection, "_id = " + parse(uri.getLastPathSegment()));
			case DATA:
			case PHONES:
			case EMAILS:
			case POSTALS:
			case RAW_CONTACTS_ID_DATA: {
				if (match == RAW_CONTACTS_ID_DATA)
					selection = and(selection, "raw_contact_id = " + path.get(1));
				Set<Long> rows = ids("view_data", "_id", selection, selectionArgs);
				count = rows.size();
				if (count > 0) {
					Set<Long> raws = ids("data", "raw_contact_id", "_id IN " + in(rows), null);
					db().delete("data", "_id IN " + in(rows), null);
					for (long raw : raws)
						updateName(raw, sync);
				}
				break;
			}
			case GROUPS_ID:
				selection = and(selection, "_id = " + path.get(1));
			case GROUPS: {
				Set<Long> rows = ids("view_groups", "_id", selection, selectionArgs);
				count = rows.size();
				if (count > 0 && !sync)
					db().execSQL("UPDATE groups SET deleted = 1, dirty = 1 WHERE sourceid IS NOT NULL AND _id IN " + in(rows));
				if (count > 0) {
					db().delete("data", "mimetype = '" + GROUP + "' AND data1 IN (SELECT _id FROM groups WHERE _id IN " + in(rows) + ")", null);
					db().delete("groups", "_id IN " + in(rows) + (sync ? "" : " AND sourceid IS NULL"), null);
				}
				break;
			}
			case SETTINGS:
				count = db().delete("settings", selection, selectionArgs);
				break;
			case SYNCSTATE_ID:
				selection = and(selection, "_id = " + path.get(1));
			case SYNCSTATE:
				count = db().delete("syncstate", selection, selectionArgs);
				break;
			case EMPTY:
				count = 0;
				break;
			default:
				throw new IllegalArgumentException("Unknown URL " + uri);
		}
		if (count > 0)
			changed(sync);
		return count;
	}

	/* contacts of an account with a server stay as deleted until the app's own sync adapter has deleted them there */
	private void deleteRaw(Set<Long> rows, boolean sync) {
		db().execSQL("INSERT OR REPLACE INTO deleted_contacts SELECT contact_id, " + System.currentTimeMillis() + " FROM raw_contacts WHERE _id IN " + in(rows));
		if (!sync)
			db().execSQL("UPDATE raw_contacts SET deleted = 1, dirty = 1, version = version + 1 WHERE sourceid IS NOT NULL AND _id IN " + in(rows));
		db().delete("raw_contacts", "_id IN " + in(rows) + (sync ? "" : " AND sourceid IS NULL"), null);
	}

	/* ---- pictures and vCards ---- */

	private byte[] photo(long contact) {
		try (Cursor c = db().rawQuery("SELECT data15 FROM data WHERE _id = (SELECT photo_id FROM view_contacts WHERE _id = " + contact + ")", null)) {
			return c.moveToFirst() ? c.getBlob(0) : null;
		}
	}

	private static String escaped(String text) {
		return text.replace("\\", "\\\\").replace("\n", "\\n").replace(",", "\\,").replace(";", "\\;");
	}

	private String vcard(long contact) {
		StringBuilder card = new StringBuilder("BEGIN:VCARD\r\nVERSION:3.0\r\n");
		boolean named = false;
		try (Cursor c = db().rawQuery("SELECT mimetype, data1, data2, data3, data4, data5, data6 FROM view_data WHERE contact_id = " + contact + " AND data1 IS NOT NULL", null)) {
			while (c.moveToNext()) {
				String type = c.getString(0), value = escaped(c.getString(1));
				String[] part = new String[7];
				for (int i = 2; i < 7; i++)
					part[i] = c.isNull(i) ? "" : escaped(c.getString(i));
				if (NAME.equals(type) && !named) {
					card.append("N:").append(part[3]).append(';').append(part[2]).append(';').append(part[5]).append(';').append(part[4]).append(';').append(part[6]).append("\r\nFN:").append(value).append("\r\n");
					named = true;
				} else if (PHONE.equals(type)) {
					card.append("TEL;TYPE=").append("2".equals(part[2]) ? "CELL" : "3".equals(part[2]) ? "WORK" : "1".equals(part[2]) ? "HOME" : "VOICE").append(':').append(value).append("\r\n");
				} else if (EMAIL.equals(type)) {
					card.append("EMAIL;TYPE=").append("2".equals(part[2]) ? "WORK" : "INTERNET").append(':').append(value).append("\r\n");
				} else if (ORGANIZATION.equals(type)) {
					card.append("ORG:").append(value).append("\r\n");
				} else if (type.equals(TYPE + "note")) {
					card.append("NOTE:").append(value).append("\r\n");
				} else if (type.equals(TYPE + "website")) {
					card.append("URL:").append(value).append("\r\n");
				} else if (POSTAL.equals(type)) {
					card.append("ADR:;;").append(value).append(";;;;\r\n");
				}
			}
		}
		if (!named) {
			try (Cursor c = db().rawQuery("SELECT display_name FROM view_contacts WHERE _id = " + contact, null)) {
				String name = c.moveToFirst() && !c.isNull(0) ? escaped(c.getString(0)) : "";
				card.append("N:").append(name).append(";;;;\r\nFN:").append(name).append("\r\n");
			}
		}
		return card.append("END:VCARD\r\n").toString();
	}

	@Override
	public AssetFileDescriptor openAssetFile(Uri uri, String mode) throws FileNotFoundException {
		if (!"r".equals(mode))
			throw new FileNotFoundException("only for reading: " + uri);
		check(false, uri);
		List<String> path = uri.getPathSegments();
		byte[] bytes = null;
		switch (MATCHER.match(uri)) {
			case CONTACTS_ID:
			case CONTACTS_ID_PHOTO:
				bytes = photo(parse(path.get(1)));
				break;
			case CONTACTS_LOOKUP_PHOTO:
			case CONTACTS_LOOKUP_ID_PHOTO:
				bytes = photo(lookup(path));
				break;
			case CONTACTS_VCARD:
				bytes = vcard(lookup(path)).getBytes(StandardCharsets.UTF_8);
				break;
			case CONTACTS_VCARDS: {
				StringBuilder cards = new StringBuilder();
				for (String key : path.get(2).split(":"))
					cards.append(vcard(key.startsWith("r") ? parse(key.substring(1)) : -1));
				bytes = cards.toString().getBytes(StandardCharsets.UTF_8);
				break;
			}
			default:
				break;
		}
		if (bytes == null)
			throw new FileNotFoundException("No such file: " + uri);
		final byte[] content = bytes;
		try {
			ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
			new Thread(() -> {
				try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
					out.write(content);
				} catch (IOException e) {
					// the reader has closed it
				}
			}, "contact file").start();
			return new AssetFileDescriptor(pipe[0], 0, AssetFileDescriptor.UNKNOWN_LENGTH);
		} catch (IOException e) {
			throw new FileNotFoundException(e.toString());
		}
	}

	@Override
	public String getType(Uri uri) {
		List<String> path = uri.getPathSegments();
		switch (MATCHER.match(uri)) {
			case CONTACTS:
			case CONTACTS_FILTER:
			case CONTACTS_STREQUENT:
			case CONTACTS_GROUP:
			case CONTACTS_LOOKUP:
				return MATCHER.match(uri) == CONTACTS_LOOKUP ? ContactsContract.Contacts.CONTENT_ITEM_TYPE : ContactsContract.Contacts.CONTENT_TYPE;
			case CONTACTS_ID:
			case CONTACTS_LOOKUP_ID: return ContactsContract.Contacts.CONTENT_ITEM_TYPE;
			case CONTACTS_VCARD:
			case CONTACTS_VCARDS: return ContactsContract.Contacts.CONTENT_VCARD_TYPE;
			case CONTACTS_ID_PHOTO:
			case CONTACTS_LOOKUP_PHOTO:
			case CONTACTS_LOOKUP_ID_PHOTO: return "image/jpeg";
			case RAW_CONTACTS: return ContactsContract.RawContacts.CONTENT_TYPE;
			case RAW_CONTACTS_ID: return ContactsContract.RawContacts.CONTENT_ITEM_TYPE;
			case DATA: return ContactsContract.Data.CONTENT_TYPE;
			case DATA_ID:
				try (Cursor c = db().rawQuery("SELECT mimetype FROM data WHERE _id = " + parse(uri.getLastPathSegment()), null)) {
					return c.moveToFirst() ? c.getString(0) : null;
				}
			case PHONES: return "vnd.android.cursor.dir/phone_v2";
			case EMAILS: return "vnd.android.cursor.dir/email_v2";
			case POSTALS: return "vnd.android.cursor.dir/postal-address_v2";
			case PHONE_LOOKUP: return "vnd.android.cursor.dir/phone_lookup";
			case GROUPS: return ContactsContract.Groups.CONTENT_TYPE;
			case GROUPS_ID: return ContactsContract.Groups.CONTENT_ITEM_TYPE;
			default: return null;
		}
	}
}
