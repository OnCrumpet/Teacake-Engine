package android.provider;

import android.net.Uri;

public class Contacts {
	// constants of API 36 that native code and reflection look up by name
	public static final int KIND_EMAIL = 1;
	public static final int KIND_IM = 3;
	public static final int KIND_ORGANIZATION = 4;
	public static final int KIND_PHONE = 5;
	public static final int KIND_POSTAL = 2;

	/* AOSP Contacts.AUTHORITY (deprecated) */
	public static final String AUTHORITY = "contacts";

	public static class People {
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
		public static final class Phones {
			// constants of API 36 that native code and reflection look up by name
			public static final String CONTENT_DIRECTORY = "phones";
			public static final String DEFAULT_SORT_ORDER = "number ASC";

			public static final String NUMBER = "number";
		}
	}

	/* ATL: AOSP legacy Contacts.Phones, only the two members the telephony provider uses */
	public static final class Phones {
		// constants of API 36 that native code and reflection look up by name
		public static final String CONTENT_ITEM_TYPE = "vnd.android.cursor.item/phone";
		public static final String CONTENT_TYPE = "vnd.android.cursor.dir/phone";
		public static final String DEFAULT_SORT_ORDER = "name ASC";

		public static final Uri CONTENT_FILTER_URL = Uri.parse("content://contacts/phones/filter");

		public static final String PERSON_ID = "person";
	}
}
