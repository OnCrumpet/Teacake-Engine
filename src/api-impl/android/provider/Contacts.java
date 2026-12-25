package android.provider;

import android.net.Uri;

public class Contacts {
	public interface PeopleColumns {
		String CUSTOM_RINGTONE = "custom_ringtone";
		String DISPLAY_NAME = "display_name";
		String LAST_TIME_CONTACTED = "last_time_contacted";
		String NAME = "name";
		String NOTES = "notes";
		String PHONETIC_NAME = "phonetic_name";
		String PHOTO_VERSION = "photo_version";
		String SEND_TO_VOICEMAIL = "send_to_voicemail";
		String STARRED = "starred";
		String TIMES_CONTACTED = "times_contacted";
	}

	public interface PhotosColumns {
		String DATA = "data";
		String DOWNLOAD_REQUIRED = "download_required";
		String EXISTS_ON_SERVER = "exists_on_server";
		String LOCAL_VERSION = "local_version";
		String PERSON_ID = "person";
		String SYNC_ERROR = "sync_error";
	}

	public interface PhonesColumns {
		String ISPRIMARY = "isprimary";
		String LABEL = "label";
		String NUMBER = "number";
		String NUMBER_KEY = "number_key";
		String TYPE = "type";
		int TYPE_CUSTOM = 0;
		int TYPE_FAX_HOME = 5;
		int TYPE_FAX_WORK = 4;
		int TYPE_HOME = 1;
		int TYPE_MOBILE = 2;
		int TYPE_OTHER = 7;
		int TYPE_PAGER = 6;
		int TYPE_WORK = 3;
	}

	public interface OrganizationColumns {
		String COMPANY = "company";
		String ISPRIMARY = "isprimary";
		String LABEL = "label";
		String PERSON_ID = "person";
		String TITLE = "title";
		String TYPE = "type";
		int TYPE_CUSTOM = 0;
		int TYPE_OTHER = 2;
		int TYPE_WORK = 1;
	}

	public interface ContactMethodsColumns {
		String AUX_DATA = "aux_data";
		String DATA = "data";
		String ISPRIMARY = "isprimary";
		String KIND = "kind";
		String LABEL = "label";
		String TYPE = "type";
		int TYPE_CUSTOM = 0;
		int TYPE_HOME = 1;
		int TYPE_OTHER = 3;
		int TYPE_WORK = 2;
	}

	public interface GroupsColumns {
		String NAME = "name";
		String NOTES = "notes";
		String SHOULD_SYNC = "should_sync";
		String SYSTEM_ID = "system_id";
	}

	public interface PresenceColumns {
		int AVAILABLE = 5;
		int AWAY = 2;
		int DO_NOT_DISTURB = 4;
		int IDLE = 3;
		String IM_ACCOUNT = "im_account";
		String IM_HANDLE = "im_handle";
		String IM_PROTOCOL = "im_protocol";
		int INVISIBLE = 1;
		int OFFLINE = 0;
		String PRESENCE_CUSTOM_STATUS = "status";
		String PRESENCE_STATUS = "mode";
		String PRIORITY = "priority";
	}

	public interface ExtensionsColumns {
		String NAME = "name";
		String VALUE = "value";
	}

	public interface SettingsColumns {
		String KEY = "key";
		String VALUE = "value";
		String _SYNC_ACCOUNT = "_sync_account";
		String _SYNC_ACCOUNT_TYPE = "_sync_account_type";
	}

	// constants of API 36 that native code and reflection look up by name
	public static final int KIND_EMAIL = 1;
	public static final int KIND_IM = 3;
	public static final int KIND_ORGANIZATION = 4;
	public static final int KIND_PHONE = 5;
	public static final int KIND_POSTAL = 2;

	/* AOSP Contacts.AUTHORITY (deprecated) */
	public static final String AUTHORITY = "contacts";

	public static class People implements BaseColumns, PeopleColumns, PhonesColumns, PresenceColumns {
		// constants of API 36 that native code and reflection look up by name
		public static final String CONTENT_ITEM_TYPE = "vnd.android.cursor.item/person";
		public static final String CONTENT_TYPE = "vnd.android.cursor.dir/person";
		public static final String DEFAULT_SORT_ORDER = "name ASC";
		public static final String PRIMARY_EMAIL_ID = "primary_email";
		public static final String PRIMARY_ORGANIZATION_ID = "primary_organization";
		public static final String PRIMARY_PHONE_ID = "primary_phone";

		public static final Uri CONTENT_URI = Uri.parse("content://com.android.contacts/people");

		public static final Uri CONTENT_FILTER_URI = Uri.parse("content://com.android.contacts/people_filter");

		/* AOSP Contacts.People.Phones, PhonesColumns.NUMBER */
		public static final class Phones implements BaseColumns, PeopleColumns, PhonesColumns {
			// constants of API 36 that native code and reflection look up by name
			public static final String CONTENT_DIRECTORY = "phones";
			public static final String DEFAULT_SORT_ORDER = "number ASC";

			public static final String NUMBER = "number";
		}
	}

	/* ATL: AOSP legacy Contacts.Phones, only the two members the telephony provider uses */
	public static final class Phones implements BaseColumns, PeopleColumns, PhonesColumns {
		// constants of API 36 that native code and reflection look up by name
		public static final String CONTENT_ITEM_TYPE = "vnd.android.cursor.item/phone";
		public static final String CONTENT_TYPE = "vnd.android.cursor.dir/phone";
		public static final String DEFAULT_SORT_ORDER = "name ASC";

		public static final Uri CONTENT_FILTER_URL = Uri.parse("content://contacts/phones/filter");

		public static final String PERSON_ID = "person";
	}
}
