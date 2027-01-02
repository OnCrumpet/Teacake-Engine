package android.atl;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.accounts.IAccountManagerResponse;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.os.RemoteException;
import android.util.Slog;
import com.android.server.accounts.AccountManagerService;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Google accounts, when Google's services have a process of their own for all apps: that process keeps them, and no app
 * gets to the login itself. An app asks there for what AccountManager offers. The services decide, and ask the user
 * before an app gets to an account (microG's AskPermissionActivity). Which accounts there are is told to Google's own
 * packages only, as Android hides them from apps until the user chose one.
 */
public final class ATLAccounts {
	private static final String TAG = "ATLAccounts";
	private static final String TYPE = "com.google";
	private static final String KNOWN = "atl_google_accounts";

	private ATLAccounts() {}

	/** whether the accounts of the type are kept by Google's services in their own process, and not here */
	public static boolean areElsewhere(String type) {
		return ATLLoadedApp.shared_services != null && TYPE.equals(type) && !ATLLoadedApp.isSharedServices() && ATLPartner.is(ATLLoadedApp.GMS);
	}

	private static boolean mayList(String packageName) {
		return ATLLoadedApp.google_packages.contains(packageName);
	}

	/* ---------------------------------------------------------------- the app */

	/** one of AccountManagerService's methods; `args` is changed by nobody else */
	public static void ask(IAccountManagerResponse response, String method, Bundle args) {
		args.putString("method", method);
		ATLPartner.askAccounts(ATLLoadedApp.GMS, args, response);
	}

	public static Bundle args(Account account, String type, String tokenType, String[] features, boolean expectActivityLaunch, Bundle options) {
		Bundle args = new Bundle();
		args.putParcelable("account", account);
		args.putString("type", type);
		args.putString("tokenType", tokenType);
		args.putStringArray("features", features);
		args.putBoolean("expectActivityLaunch", expectActivityLaunch);
		args.putBundle("options", options);
		return args;
	}

	private static List<Account> known;
	private static boolean asked;

	/** the accounts, for Google's own packages. Asking starts the services, which takes seconds: so only the first time an
	 * app ever asks it waits for them, and later it has the accounts of the last time until they answer */
	public static List<Account> list(Context context) {
		if (!areElsewhere(TYPE) || !mayList(ATLLoadedApp.getPrimaryPackage().packageName))
			return new ArrayList<>();
		synchronized (ATLAccounts.class) {
			if (known == null) {
				Set<String> names = preferences(context).getStringSet("names", null);
				if (names != null)
					known = accounts(names.toArray(new String[0]));
			}
			if (known != null) {
				if (!asked) {
					asked = true;
					ATLPartner.notify(ATLAccounts::refresh);
				}
				return new ArrayList<>(known);
			}
		}
		refresh();
		synchronized (ATLAccounts.class) {
			return known != null ? new ArrayList<>(known) : new ArrayList<>();
		}
	}

	private static SharedPreferences preferences(Context context) {
		return context.getApplicationContext().getSharedPreferences(KNOWN, Context.MODE_PRIVATE);
	}

	private static List<Account> accounts(String[] names) {
		List<Account> accounts = new ArrayList<>();
		for (String name : names)
			accounts.add(new Account(name, TYPE));
		return accounts;
	}

	private static void refresh() {
		Bundle args = new Bundle();
		args.putString("method", "list");
		try {
			Bundle result = ATLPartner.askAccounts(ATLLoadedApp.GMS, args);
			synchronized (ATLAccounts.class) {
				asked = true;
			}
			changedElsewhere(result.getStringArray("names"));
		} catch (RemoteException | RuntimeException e) {
			Slog.w(TAG, "no answer about the accounts: " + e);
		}
	}

	/* the services say which accounts there are */
	static void changedElsewhere(String[] names) {
		if (names == null)
			return;
		Context context = ATLLoadedApp.getPrimaryApplication().getApplication();
		boolean changed;
		synchronized (ATLAccounts.class) {
			List<Account> now = accounts(names);
			changed = known != null && !known.equals(now);
			if (known == null || changed)
				preferences(context).edit().putStringSet("names", new HashSet<>(Arrays.asList(names))).apply();
			known = now;
		}
		if (changed)
			AccountManager.get(context).atlChanged();
	}

	/** AccountManager.peekAuthToken() in the services */
	public static String peekAuthToken(Account account, String tokenType) {
		Bundle args = args(account, null, tokenType, null, false, null);
		args.putString("method", "peek");
		try {
			return ATLPartner.askAccounts(ATLLoadedApp.GMS, args).getString("token");
		} catch (RemoteException | RuntimeException e) {
			Slog.w(TAG, "peekAuthToken: " + e);
			return null;
		}
	}

	/* ---------------------------------------------------------------- Google's services */

	/** the accounts here have changed */
	public static void changedHere() {
		if (!ATLLoadedApp.isSharedServices())
			return;
		for (String app : ATLLoadedApp.google_packages)
			ATLPartner.tellAccounts(app, names());
	}

	private static final String DEVICE_SETTINGS = "com.google.android.gsf.gservices";
	private static boolean telling;

	/** What Google's server says about this device at its registration, such as its number. Google's own services tell apps
	 * when that changes, microG doesn't: Play, open since before the registration, went on with the number 0 and got
	 * nothing but errors. microG writes some 1,000 of them one by one; apps hear of them once */
	public static void deviceSettingChanged(ContentResolver resolver, Uri uri) {
		if (!DEVICE_SETTINGS.equals(uri.getAuthority()) || !ATLLoadedApp.isSharedServices())
			return;
		synchronized (ATLAccounts.class) {
			if (telling)
				return;
			telling = true;
		}
		new Handler(Looper.getMainLooper()).postDelayed(() -> {
			synchronized (ATLAccounts.class) {
				telling = false;
			}
			resolver.notifyChange(Uri.parse("content://" + DEVICE_SETTINGS), null);
		}, 1000);
	}

	private static String[] names() {
		Account[] accounts = AccountManager.get(ATLLoadedApp.getPrimaryApplication().getApplication()).getAccountsByType(TYPE);
		String[] names = new String[accounts.length];
		for (int i = 0; i < names.length; i++)
			names[i] = accounts[i].name;
		return names;
	}

	/* what the app `caller` asked for, with its answer (or null, when the response gets one) */
	static Bundle answer(String caller, Bundle args, IAccountManagerResponse response) {
		if (!ATLLoadedApp.isSharedServices())
			throw new SecurityException("no Google accounts here");
		args.setClassLoader(ATLLoadedApp.getPrimaryApplication().class_loader);
		Context context = ATLLoadedApp.getPrimaryApplication().getApplication();
		AccountManager accounts = AccountManager.get(context);
		AccountManagerService service = AccountManagerService.get(context);
		String method = args.getString("method", ""), type = args.getString("type"), tokenType = args.getString("tokenType");
		Account account = args.getParcelable("account");
		String[] features = args.getStringArray("features");
		boolean launch = args.getBoolean("expectActivityLaunch");
		Bundle options = args.getBundle("options") != null ? args.getBundle("options") : new Bundle();
		options.putString(AccountManager.KEY_ANDROID_PACKAGE_NAME, caller); // whatever the app says
		if ((account != null && !TYPE.equals(account.type)) || (type != null && !TYPE.equals(type)))
			throw new SecurityException("no Google account");
		switch (method) {
			case "list": {
				Bundle result = new Bundle();
				result.putStringArray("names", mayList(caller) ? names() : new String[0]);
				return result;
			}
			case "peek": {
				Bundle result = new Bundle();
				if (mayList(caller) && account != null && tokenType != null)
					result.putString("token", accounts.peekAuthToken(account, tokenType));
				return result;
			}
			case "invalidate": // the app has the token: nobody else can name it
				accounts.invalidateAuthToken(TYPE, args.getString("token"));
				break;
			case "hasFeatures":
				service.hasFeatures(response, account, features);
				break;
			case "getAccountsByFeatures":
				if (mayList(caller)) {
					service.getAccountsByFeatures(response, TYPE, features);
				} else {
					Bundle none = new Bundle();
					none.putParcelableArray(AccountManager.KEY_ACCOUNTS, new Parcelable[0]);
					try {
						response.onResult(none);
					} catch (RemoteException e) {
						Slog.w(TAG, method + ": " + e);
					}
				}
				break;
			case "getAuthToken":
				service.getAuthToken(response, account, tokenType, args.getBoolean("notify"), launch, options);
				break;
			case "addAccount":
				service.addAccount(response, TYPE, tokenType, features, launch, options);
				break;
			case "confirmCredentials":
				service.confirmCredentials(response, account, options, launch);
				break;
			case "updateCredentials":
				service.updateCredentials(response, account, tokenType, launch, options);
				break;
			default:
				throw new SecurityException(method + " is for the system");
		}
		return null;
	}
}
