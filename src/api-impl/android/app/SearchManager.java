package android.app;

import android.atl.ATLLoadedApp;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;

public class SearchManager {
	// constants of API 36 that native code and reflection look up by name
	public static final String EXTRA_NEW_SEARCH = "new_search";
	public static final String EXTRA_SELECT_QUERY = "select_query";
	public static final String EXTRA_WEB_SEARCH_PENDINGINTENT = "web_search_pendingintent";
	public static final String INTENT_ACTION_GLOBAL_SEARCH = "android.search.action.GLOBAL_SEARCH";
	public static final String INTENT_ACTION_SEARCHABLES_CHANGED = "android.search.action.SEARCHABLES_CHANGED";
	public static final String INTENT_ACTION_SEARCH_SETTINGS = "android.search.action.SEARCH_SETTINGS";
	public static final String INTENT_ACTION_SEARCH_SETTINGS_CHANGED = "android.search.action.SETTINGS_CHANGED";
	public static final String INTENT_ACTION_WEB_SEARCH_SETTINGS = "android.search.action.WEB_SEARCH_SETTINGS";
	public static final String INTENT_GLOBAL_SEARCH_ACTIVITY_CHANGED = "android.search.action.GLOBAL_SEARCH_ACTIVITY_CHANGED";
	public static final char MENU_KEY = '\u0073';
	public static final int MENU_KEYCODE = 47;
	public static final String SHORTCUT_MIME_TYPE = "vnd.android.cursor.item/vnd.android.search.suggest";
	public static final String SUGGEST_COLUMN_AUDIO_CHANNEL_CONFIG = "suggest_audio_channel_config";
	public static final String SUGGEST_COLUMN_CONTENT_TYPE = "suggest_content_type";
	public static final String SUGGEST_COLUMN_DURATION = "suggest_duration";
	public static final String SUGGEST_COLUMN_IS_LIVE = "suggest_is_live";
	public static final String SUGGEST_COLUMN_LAST_ACCESS_HINT = "suggest_last_access_hint";
	public static final String SUGGEST_COLUMN_PRODUCTION_YEAR = "suggest_production_year";
	public static final String SUGGEST_COLUMN_PURCHASE_PRICE = "suggest_purchase_price";
	public static final String SUGGEST_COLUMN_RATING_SCORE = "suggest_rating_score";
	public static final String SUGGEST_COLUMN_RATING_STYLE = "suggest_rating_style";
	public static final String SUGGEST_COLUMN_RENTAL_PRICE = "suggest_rental_price";
	public static final String SUGGEST_COLUMN_RESULT_CARD_IMAGE = "suggest_result_card_image";
	public static final String SUGGEST_COLUMN_SHORTCUT_ID = "suggest_shortcut_id";
	public static final String SUGGEST_COLUMN_SPINNER_WHILE_REFRESHING = "suggest_spinner_while_refreshing";
	public static final String SUGGEST_COLUMN_VIDEO_HEIGHT = "suggest_video_height";
	public static final String SUGGEST_COLUMN_VIDEO_WIDTH = "suggest_video_width";
	public static final String SUGGEST_NEVER_MAKE_SHORTCUT = "_-1";
	public static final String SUGGEST_URI_PATH_SHORTCUT = "search_suggest_shortcut";


	/* AOSP SearchManager's keys and suggestion columns that SearchView and SuggestionsAdapter use */
	public final static String QUERY = "query";
	public final static String USER_QUERY = "user_query";
	public final static String APP_DATA = "app_data";
	public final static String ACTION_KEY = "action_key";
	public final static String EXTRA_DATA_KEY = "intent_extra_data_key";
	public final static String CURSOR_EXTRA_KEY_IN_PROGRESS = "in_progress";
	public final static String ACTION_MSG = "action_msg";
	public final static int FLAG_QUERY_REFINEMENT = 1 << 0;
	public final static String SUGGEST_URI_PATH_QUERY = "search_suggest_query";
	public final static String SUGGEST_PARAMETER_LIMIT = "limit";
	public final static String SUGGEST_COLUMN_TEXT_1 = "suggest_text_1";
	public final static String SUGGEST_COLUMN_TEXT_2 = "suggest_text_2";
	public final static String SUGGEST_COLUMN_TEXT_2_URL = "suggest_text_2_url";
	public final static String SUGGEST_COLUMN_ICON_1 = "suggest_icon_1";
	public final static String SUGGEST_COLUMN_ICON_2 = "suggest_icon_2";
	public final static String SUGGEST_COLUMN_INTENT_ACTION = "suggest_intent_action";
	public final static String SUGGEST_COLUMN_INTENT_DATA = "suggest_intent_data";
	public final static String SUGGEST_COLUMN_INTENT_EXTRA_DATA = "suggest_intent_extra_data";
	public final static String SUGGEST_COLUMN_INTENT_DATA_ID = "suggest_intent_data_id";
	public final static String SUGGEST_COLUMN_QUERY = "suggest_intent_query";
	public final static String SUGGEST_COLUMN_FLAGS = "suggest_flags";
	public final static String SUGGEST_MIME_TYPE = "vnd.android.cursor.dir/vnd.android.search.suggest";
	public final static String SUGGEST_COLUMN_FORMAT = "suggest_format";

	/* AOSP SearchManager.getSearchableInfo(): the search information the activity declares in its
	 * android.app.searchable meta-data, null if it declares none or an invalid one */
	public SearchableInfo getSearchableInfo(ComponentName componentName) {
		if (componentName == null) {
			return null;
		}
		Context context = ATLLoadedApp.getPrimaryApplication().getApplication();
		try {
			ActivityInfo ai = context.getPackageManager().getActivityInfo(componentName, PackageManager.GET_META_DATA);
			return SearchableInfo.getActivityMetaData(context, ai, 0);
		} catch (PackageManager.NameNotFoundException e) {
			return null;
		}
	}

	/* AOSP SearchManager.getSuggestions(): asks the suggestion provider of the searchable for suggestions on the
	 * query (content://<authority>/<path>/search_suggest_query[/<query>]?limit=<limit>) */
	public Cursor getSuggestions(SearchableInfo searchable, String query, int limit) {
		if (searchable == null) {
			return null;
		}
		String authority = searchable.getSuggestAuthority();
		if (authority == null) {
			return null;
		}
		Uri.Builder uriBuilder = new Uri.Builder()
		                             .scheme(ContentResolver.SCHEME_CONTENT)
		                             .authority(authority)
		                             .query("")
		                             .fragment("");
		final String contentPath = searchable.getSuggestPath();
		if (contentPath != null) {
			uriBuilder.appendEncodedPath(contentPath);
		}
		uriBuilder.appendPath(SearchManager.SUGGEST_URI_PATH_QUERY);
		String selection = searchable.getSuggestSelection();
		String[] selArgs = null;
		if (selection != null) {
			selArgs = new String[] {query};
		} else {
			uriBuilder.appendPath(query);
		}
		if (limit > 0) {
			uriBuilder.appendQueryParameter(SUGGEST_PARAMETER_LIMIT, String.valueOf(limit));
		}
		Uri uri = uriBuilder.build();
		Context context = ATLLoadedApp.getPrimaryApplication().getApplication();
		return context.getContentResolver().query(uri, null, selection, selArgs, null);
	}

	/* AOSP SearchManager.launchAssist(): returns when the search service (mService) is missing, as it is here */
	public void launchAssist(android.os.Bundle args) {}

	/* AOSP: the search dialog of the system; ATL has none */
	public interface OnDismissListener {
		void onDismiss();
	}

	public interface OnCancelListener {
		void onCancel();
	}

	public void setOnDismissListener(OnDismissListener listener) {}

	public void setOnCancelListener(OnCancelListener listener) {}

	public ComponentName getGlobalSearchActivity() {
		return null;
	}
}
