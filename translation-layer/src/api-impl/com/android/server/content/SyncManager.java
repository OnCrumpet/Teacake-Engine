package com.android.server.content;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.atl.ATLLoadedApp;
import android.atl.ATLProcess;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ISyncAdapter;
import android.content.ISyncContext;
import android.content.Intent;
import android.content.PeriodicSync;
import android.content.ServiceConnection;
import android.content.SyncAdapterType;
import android.content.SyncInfo;
import android.content.SyncResult;
import android.content.SyncStatusObserver;
import android.content.pm.PackageManager;
import android.content.pm.PackageParser;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.content.res.XmlResourceParser;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Slog;
import android.util.Xml;
import com.android.internal.R;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.xmlpull.v1.XmlPullParser;

/**
 * What AOSP's SyncManager, SyncStorageEngine and SyncAdaptersCache (services/core/java/com/android/server/content,
 * core/java/android/content) do for the accounts of one app: it binds the app's sync adapters, also those in a
 * process of their own, and keeps which syncs are allowed, automatic and periodic. There is no system process, so it
 * lives in the app and syncs while the app is open; what came due in the meantime runs soon after the next start.
 * @hide
 */
public final class SyncManager {
	private static final String TAG = "SyncManager";

	private static final long START_DELAY = 15 * 1000;               /* the app's own start goes first */
	private static final long LOCAL_SYNC_DELAY = 30 * 1000;          /* AOSP's, several changes make one upload */
	private static final long MIN_PERIOD = 15 * 60;                  /* JobInfo.getMinPeriodMillis(), in seconds */
	private static final long INITIAL_RETRY = 30 * 1000;
	private static final long MAX_RETRY = 60 * 60 * 1000;
	private static final long ACTIVE_RETRY = 10 * 1000;
	private static final long NETWORK_RETRY = 60 * 1000;

	/* SyncAdaptersCache: a sync adapter service of the app */
	private static final class Adapter {
		final SyncAdapterType type;
		final ComponentName component;

		Adapter(SyncAdapterType type, ComponentName component) {
			this.type = type;
			this.component = component;
		}
	}

	/* SyncOperation and, once it is bound, ActiveSyncContext */
	private final class Operation extends ISyncContext.Stub implements ServiceConnection {
		final Adapter adapter;
		final Account account;
		final Bundle extras;
		final String key;
		final boolean needsNetwork;
		long due;
		long retryDelay;
		long startTime;
		Operation then; /* runs when this one, which prepares the adapter, has made the account syncable */
		ISyncAdapter service;

		Operation(Adapter adapter, Account account, Bundle extras, long delay, boolean needsNetwork) {
			this.adapter = adapter;
			this.account = account;
			this.extras = extras;
			this.key = extrasToString(extras);
			this.due = SystemClock.elapsedRealtime() + delay;
			this.needsNetwork = needsNetwork;
		}

		boolean is(Account account, String authority) {
			return (account == null || account.equals(this.account)) && (authority == null || authority.equals(adapter.type.authority));
		}

		boolean sameAs(Operation o) {
			return o.adapter == adapter && o.account.equals(account) && o.key.equals(key);
		}

		@Override
		public void onServiceConnected(ComponentName name, IBinder binder) {
			service = ISyncAdapter.Stub.asInterface(binder);
			try {
				service.startSync(this, adapter.type.authority, account, new Bundle(extras));
			} catch (Exception e) {
				Slog.w(TAG, "could not start " + this, e);
				finish(this, null);
			}
		}

		@Override
		public void onServiceDisconnected(ComponentName name) {
			service = null;
			finish(this, null);
		}

		@Override
		public void sendHeartbeat() {
		}

		@Override
		public void onFinished(final SyncResult result) {
			mHandler.post(() -> finish(this, result));
		}

		@Override
		public String toString() {
			return "sync of " + adapter.type.authority + " {" + key.replace('\n', ' ') + "}";
		}
	}

	private static final class StatusListener {
		final int mask;
		final SyncStatusObserver observer;

		StatusListener(int mask, SyncStatusObserver observer) {
			this.mask = mask;
			this.observer = observer;
		}
	}

	private static SyncManager sInstance;

	private final Handler mHandler = new Handler(Looper.getMainLooper());
	private final Runnable mPump = () -> pump();
	private final ArrayList<Operation> mPending = new ArrayList<>(); /* this and mActive are guarded by mPending */
	private final ArrayList<Operation> mActive = new ArrayList<>();
	private final ArrayList<StatusListener> mListeners = new ArrayList<>();
	private ExecutorService mListenerThread;
	private List<Adapter> mAdapters;
	private SQLiteDatabase mDatabase;

	public static synchronized SyncManager get() {
		if (sInstance == null)
			sInstance = new SyncManager();
		return sInstance;
	}

	/* null until the Application is created */
	private static Context context() {
		return ATLLoadedApp.getPrimaryApplication().getApplication();
	}

	private static File file() {
		return new File(context().getDataDir(), "atl_sync.db");
	}

	/* after the Application is created: only an app that has used syncs before needs its periodic ones watched */
	public static void onApplicationCreated() {
		if (!ATLProcess.isSecondary() && file().exists())
			get().wake(START_DELAY);
	}

	private void wake(long delay) {
		mHandler.removeCallbacks(mPump);
		mHandler.postDelayed(mPump, Math.max(delay, 0));
	}

	/* ---- the adapters ---- */

	private synchronized List<Adapter> adapters() {
		if (mAdapters != null)
			return mAdapters;
		List<Adapter> adapters = new ArrayList<>();
		for (PackageParser.Service service : ATLLoadedApp.getPrimaryApplication().pkg.services) {
			for (PackageParser.ServiceIntentInfo filter : service.intents) {
				if (filter.matchAction("android.content.SyncAdapter")) {
					Adapter adapter = parse(service.info);
					if (adapter != null)
						adapters.add(adapter);
					break;
				}
			}
		}
		mAdapters = Collections.unmodifiableList(adapters);
		return mAdapters;
	}

	/* RegisteredServicesCache.parseServiceInfo() with SyncAdaptersCache.parseServiceAttributes() */
	private Adapter parse(android.content.pm.ServiceInfo si) {
		PackageManager pm = context().getPackageManager();
		ComponentName component = new ComponentName(si.packageName, si.name);
		int setting = pm.getComponentEnabledSetting(component);
		if (setting == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ? !si.enabled : setting != PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
			return null;
		try (XmlResourceParser parser = si.loadXmlMetaData(pm, "android.content.SyncAdapter")) {
			if (parser == null)
				return null;
			int event;
			while ((event = parser.next()) != XmlPullParser.END_DOCUMENT && event != XmlPullParser.START_TAG) {
			}
			if (!"sync-adapter".equals(parser.getName()))
				return null;
			Resources res = pm.getResourcesForApplication(si.applicationInfo);
			TypedArray sa = res.obtainAttributes(Xml.asAttributeSet(parser), R.styleable.SyncAdapter);
			try {
				String authority = sa.getString(R.styleable.SyncAdapter_contentAuthority);
				String accountType = sa.getString(R.styleable.SyncAdapter_accountType);
				if (authority == null || authority.isEmpty() || accountType == null || accountType.isEmpty())
					return null;
				return new Adapter(new SyncAdapterType(authority, accountType,
				                                       sa.getBoolean(R.styleable.SyncAdapter_userVisible, true),
				                                       sa.getBoolean(R.styleable.SyncAdapter_supportsUploading, true),
				                                       sa.getBoolean(R.styleable.SyncAdapter_isAlwaysSyncable, false),
				                                       sa.getBoolean(R.styleable.SyncAdapter_allowParallelSyncs, false),
				                                       sa.getString(R.styleable.SyncAdapter_settingsActivity), si.packageName),
				                   component);
			} finally {
				sa.recycle();
			}
		} catch (Exception e) {
			Slog.w(TAG, "Unable to load sync adapter " + component, e);
			return null;
		}
	}

	public SyncAdapterType[] getSyncAdapterTypes() {
		List<Adapter> adapters = adapters();
		SyncAdapterType[] types = new SyncAdapterType[adapters.size()];
		for (int i = 0; i < types.length; i++)
			types[i] = adapters.get(i).type;
		return types;
	}

	/* ---- the settings (SyncStorageEngine); SQLite, since the app's processes share them ---- */

	private synchronized SQLiteDatabase database() {
		if (mDatabase == null) {
			mDatabase = SQLiteDatabase.openOrCreateDatabase(file(), null);
			mDatabase.execSQL("CREATE TABLE IF NOT EXISTS sync (name TEXT, type TEXT, authority TEXT, syncable INTEGER, automatic INTEGER, PRIMARY KEY (name, type, authority))");
			mDatabase.execSQL("CREATE TABLE IF NOT EXISTS periodic (name TEXT, type TEXT, authority TEXT, extras TEXT, period INTEGER, last INTEGER, PRIMARY KEY (name, type, authority, extras))");
		}
		return mDatabase;
	}

	private static final String WHICH = "name = ? AND type = ? AND authority = ?";

	/* the value as it was set, null if it never was. The master switch is kept under empty names */
	private Integer setting(Account account, String authority, String column) {
		if (!file().exists())
			return null;
		try (Cursor c = database().query("sync", new String[] {column}, WHICH, which(account, authority), null, null, null)) {
			return c.moveToFirst() && !c.isNull(0) ? c.getInt(0) : null;
		}
	}

	private static String[] which(Account account, String authority) {
		return account == null ? new String[] {"", "", ""} : new String[] {account.name, account.type, authority};
	}

	/* false if it was set to that already */
	private boolean set(Account account, String authority, String column, int value) {
		Integer old = setting(account, authority, column);
		if (old != null && old == value)
			return false;
		String[] which = which(account, authority);
		database().execSQL("INSERT OR IGNORE INTO sync (name, type, authority) VALUES (?, ?, ?)", which);
		ContentValues values = new ContentValues();
		values.put(column, value);
		database().update("sync", values, WHICH, which);
		report(ContentResolver.SYNC_OBSERVER_TYPE_SETTINGS);
		return true;
	}

	public int getIsSyncable(Account account, String authority) {
		Integer syncable = setting(account, authority, "syncable");
		return syncable == null ? -1 : syncable;
	}

	public void setIsSyncable(Account account, String authority, int syncable) {
		syncable = syncable > 0 ? 1 : syncable < 0 ? -1 : 0;
		if (!set(account, authority, "syncable", syncable))
			return;
		if (syncable > 0)
			requestAutomatic(account, authority);
		else
			cancel(account, authority);
	}

	public boolean getSyncAutomatically(Account account, String authority) {
		Integer automatic = setting(account, authority, "automatic");
		return automatic != null && automatic != 0;
	}

	public void setSyncAutomatically(Account account, String authority, boolean sync) {
		if (set(account, authority, "automatic", sync ? 1 : 0) && sync)
			requestAutomatic(account, authority);
	}

	public boolean getMasterSyncAutomatically() {
		Integer automatic = setting(null, null, "automatic");
		return automatic == null || automatic != 0;
	}

	public void setMasterSyncAutomatically(boolean sync) {
		if (sync == getMasterSyncAutomatically())
			return;
		set(null, null, "automatic", sync ? 1 : 0);
		if (sync)
			requestAutomatic(null, null);
	}

	/* ---- periodic syncs ---- */

	public void addPeriodicSync(Account account, String authority, Bundle extras, long period) {
		period = Math.max(period, MIN_PERIOD);
		String[] which = {account.name, account.type, authority, extrasToString(extras)};
		database().execSQL("INSERT OR IGNORE INTO periodic (name, type, authority, extras, last) VALUES (?, ?, ?, ?, " + System.currentTimeMillis() + ")", which);
		database().execSQL("UPDATE periodic SET period = " + period + " WHERE " + WHICH + " AND extras = ?", which);
		report(ContentResolver.SYNC_OBSERVER_TYPE_SETTINGS);
		if (!ATLProcess.isSecondary())
			mHandler.post(mPump);
	}

	public void removePeriodicSync(Account account, String authority, Bundle extras) {
		if (!file().exists())
			return;
		database().delete("periodic", WHICH + " AND extras = ?", new String[] {account.name, account.type, authority, extrasToString(extras)});
		report(ContentResolver.SYNC_OBSERVER_TYPE_SETTINGS);
	}

	public List<PeriodicSync> getPeriodicSyncs(Account account, String authority) {
		List<PeriodicSync> syncs = new ArrayList<>();
		if (!file().exists())
			return syncs;
		try (Cursor c = database().query("periodic", new String[] {"extras", "period"}, WHICH, which(account, authority), null, null, null)) {
			while (c.moveToNext())
				syncs.add(new PeriodicSync(account, authority, extrasFromString(c.getString(0)), c.getLong(1)));
		}
		return syncs;
	}

	/* asks for the periodic syncs that are due; the time until the next one */
	private long requestPeriodic() {
		if (ATLProcess.isSecondary() || !file().exists())
			return Long.MAX_VALUE;
		long now = System.currentTimeMillis();
		long next = Long.MAX_VALUE;
		List<Runnable> due = new ArrayList<>();
		try (Cursor c = database().query("periodic", new String[] {"name", "type", "authority", "extras", "period", "last"}, null, null, null, null, null)) {
			while (c.moveToNext()) {
				Account account = new Account(c.getString(0), c.getString(1));
				String authority = c.getString(2), extras = c.getString(3);
				long period = c.getLong(4) * 1000, last = c.getLong(5);
				/* a clock that was set back must not hold a sync up */
				long wait = last > now ? 0 : last + period - now;
				if (wait <= 0) {
					wait = period;
					due.add(() -> {
						database().execSQL("UPDATE periodic SET last = " + now + " WHERE " + WHICH + " AND extras = ?", new String[] {account.name, account.type, authority, extras});
						request(account, authority, extrasFromString(extras), 0, true);
					});
				}
				next = Math.min(next, wait);
			}
		}
		for (Runnable r : due)
			r.run();
		return next;
	}

	/* ---- requests (SyncManager.scheduleSync()) ---- */

	/* an account or authority of null stands for all */
	public void requestSync(Account account, String authority, Bundle extras) {
		request(account, authority, extras == null ? new Bundle() : new Bundle(extras), 0, false);
	}

	/* what AOSP asks for when a switch is turned on; the main process alone watches what was asked without the user */
	private void requestAutomatic(Account account, String authority) {
		if (!ATLProcess.isSecondary())
			request(account, authority, new Bundle(), 0, true);
	}

	private void request(Account account, String authority, Bundle extras, long delay, boolean automatic) {
		boolean known = false;
		for (Adapter adapter : adapters()) {
			if (authority != null && !authority.equals(adapter.type.authority))
				continue;
			if (account != null && !account.type.equals(adapter.type.accountType))
				continue;
			known = true;
			for (Account a : account != null ? new Account[] {account} : AccountManager.get(context()).getAccountsByType(adapter.type.accountType))
				request(adapter, a, extras, delay, automatic);
		}
		if (!known && !automatic)
			Slog.w(TAG, "no sync adapter for " + authority);
	}

	private void request(Adapter adapter, Account account, Bundle extras, long delay, boolean automatic) {
		String authority = adapter.type.authority;
		if (extras.getBoolean(ContentResolver.SYNC_EXTRAS_UPLOAD, false) && !adapter.type.supportsUploading())
			return;
		int syncable = getIsSyncable(account, authority);
		if (syncable == 0)
			return;
		if (syncable < 0 && adapter.type.isAlwaysSyncable()) {
			set(account, authority, "syncable", 1);
			syncable = 1;
		}
		Integer allowed = setting(account, authority, "automatic");
		/* one that was never set is not taken for "off" when the app itself asks: accounts from before this class
		 * was there have none, though their app may have switched it on */
		boolean on = getMasterSyncAutomatically() && (allowed != null ? allowed != 0 : !automatic);
		Operation sync = null;
		if (on || extras.getBoolean(ContentResolver.SYNC_EXTRAS_IGNORE_SETTINGS, false) || extras.getBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, false))
			sync = new Operation(adapter, account, extras, delay, automatic);
		if (syncable < 0) {
			Operation first = preparation(adapter, account, delay);
			first.then = sync;
			sync = first;
		}
		if (sync != null)
			add(sync);
	}

	private Operation preparation(Adapter adapter, Account account, long delay) {
		Bundle extras = new Bundle();
		extras.putBoolean(ContentResolver.SYNC_EXTRAS_INITIALIZE, true);
		return new Operation(adapter, account, extras, delay, false);
	}

	private void add(Operation sync) {
		synchronized (mPending) {
			for (Operation o : mPending) {
				if (o.sameAs(sync)) {
					o.due = Math.min(o.due, sync.due);
					if (o.then == null)
						o.then = sync.then;
					sync = null;
					break;
				}
			}
			if (sync != null)
				mPending.add(sync);
		}
		report(ContentResolver.SYNC_OBSERVER_TYPE_PENDING);
		mHandler.post(mPump);
	}

	/* ContentService.notifyChange() with NOTIFY_SYNC_TO_NETWORK: the app's own change goes to the server */
	public void onChange(Uri uri) {
		if (ATLProcess.isSecondary() || uri.getAuthority() == null || context() == null)
			return;
		for (Adapter adapter : adapters()) {
			if (!uri.getAuthority().equals(adapter.type.authority))
				continue;
			Bundle extras = new Bundle();
			extras.putBoolean(ContentResolver.SYNC_EXTRAS_UPLOAD, true);
			request(null, adapter.type.authority, extras, LOCAL_SYNC_DELAY, true);
			return;
		}
	}

	/* ---- running ---- */

	private boolean mayStart(Operation sync) {
		for (Operation o : mActive)
			if (o.adapter == sync.adapter && (o.account.equals(sync.account) || !sync.adapter.type.allowParallelSyncs()))
				return false;
		return true;
	}

	private void pump() {
		long next = requestPeriodic();
		long now = SystemClock.elapsedRealtime();
		List<Operation> start = new ArrayList<>();
		synchronized (mPending) {
			for (Operation o : new ArrayList<>(mPending)) {
				if (o.due <= now && o.needsNetwork && !isOnline())
					o.due = now + NETWORK_RETRY;
				if (o.due > now) {
					next = Math.min(next, o.due - now);
				} else if (mayStart(o)) { /* otherwise finish() comes back here */
					mPending.remove(o);
					mActive.add(o);
					o.startTime = now;
					start.add(o);
				}
			}
		}
		for (Operation o : start) {
			Slog.i(TAG, "starting " + o);
			Intent intent = new Intent("android.content.SyncAdapter").setComponent(o.adapter.component);
			if (!context().bindService(intent, o, Context.BIND_AUTO_CREATE))
				finish(o, null);
		}
		if (!start.isEmpty())
			report(ContentResolver.SYNC_OBSERVER_TYPE_PENDING | ContentResolver.SYNC_OBSERVER_TYPE_ACTIVE);
		if (next != Long.MAX_VALUE)
			wake(next);
	}

	private boolean isOnline() {
		try {
			NetworkInfo info = ((ConnectivityManager)context().getSystemService(Context.CONNECTIVITY_SERVICE)).getActiveNetworkInfo();
			return info != null && info.isConnected();
		} catch (SecurityException e) {
			return true; /* an app that may not look tries */
		}
	}

	/* SyncManager.runSyncFinishedOrCanceledH(); without a result it was cancelled */
	private void finish(Operation sync, SyncResult result) {
		synchronized (mPending) {
			if (!mActive.remove(sync))
				return;
		}
		Slog.i(TAG, (result != null ? "finished " : "cancelled ") + sync + (result != null ? ": " + result : ""));
		try {
			context().unbindService(sync);
		} catch (IllegalArgumentException e) {
			/* it was never bound */
		}
		report(ContentResolver.SYNC_OBSERVER_TYPE_ACTIVE);
		if (sync.then != null) {
			if (getIsSyncable(sync.account, sync.adapter.type.authority) > 0) {
				sync.then.due = SystemClock.elapsedRealtime();
				add(sync.then);
			}
		} else if (result != null && !sync.extras.getBoolean(ContentResolver.SYNC_EXTRAS_INITIALIZE, false)) {
			retry(sync, result);
		}
		mHandler.post(mPump);
	}

	/* SyncManager.maybeRescheduleSync() with increaseBackoffSetting() */
	private void retry(Operation sync, SyncResult result) {
		if (sync.extras.getBoolean(ContentResolver.SYNC_EXTRAS_DO_NOT_RETRY, false) && !result.syncAlreadyInProgress)
			return;
		if (!result.hasSoftError())
			return;
		long delay = ACTIVE_RETRY;
		if (!result.syncAlreadyInProgress) {
			sync.retryDelay = sync.retryDelay == 0 ? INITIAL_RETRY : Math.min(sync.retryDelay * 2, MAX_RETRY);
			delay = Math.max(sync.retryDelay, result.delayUntil * 1000 - System.currentTimeMillis());
		}
		Bundle extras = new Bundle(sync.extras);
		if (!result.syncAlreadyInProgress)
			extras.remove(ContentResolver.SYNC_EXTRAS_UPLOAD);
		Operation again = new Operation(sync.adapter, sync.account, extras, delay, true);
		again.retryDelay = sync.retryDelay;
		add(again);
	}

	public void cancel(Account account, String authority) {
		List<Operation> active = new ArrayList<>();
		synchronized (mPending) {
			mPending.removeIf(o -> o.is(account, authority));
			for (Operation o : mActive)
				if (o.is(account, authority))
					active.add(o);
		}
		report(ContentResolver.SYNC_OBSERVER_TYPE_PENDING);
		if (active.isEmpty())
			return;
		mHandler.post(() -> {
			for (Operation o : active) {
				try {
					if (o.service != null)
						o.service.cancelSync(o);
				} catch (Exception e) {
					Slog.w(TAG, "could not cancel " + o, e);
				}
				finish(o, null);
			}
		});
	}

	/* ---- what runs ---- */

	public boolean isActive(Account account, String authority) {
		return contains(mActive, account, authority);
	}

	public boolean isPending(Account account, String authority) {
		return contains(mPending, account, authority);
	}

	private boolean contains(List<Operation> list, Account account, String authority) {
		synchronized (mPending) {
			for (Operation o : list)
				if (o.is(account, authority))
					return true;
		}
		return false;
	}

	public List<SyncInfo> getCurrentSyncs() {
		List<SyncInfo> syncs = new ArrayList<>();
		synchronized (mPending) {
			for (Operation o : mActive)
				syncs.add(new SyncInfo(adapters().indexOf(o.adapter), o.account, o.adapter.type.authority, o.startTime));
		}
		return syncs;
	}

	public Object addStatusChangeListener(int mask, SyncStatusObserver observer) {
		StatusListener listener = new StatusListener(mask, observer);
		synchronized (mListeners) {
			mListeners.add(listener);
		}
		return listener;
	}

	public void removeStatusChangeListener(Object handle) {
		synchronized (mListeners) {
			mListeners.remove(handle);
			if (mListeners.isEmpty() && mListenerThread != null) {
				mListenerThread.shutdown();
				mListenerThread = null;
			}
		}
	}

	/* ContentService.reportChange(); AOSP calls the observers on a binder thread, never on the main one */
	private void report(int which) {
		synchronized (mListeners) {
			for (StatusListener listener : mListeners) {
				if ((listener.mask & which) == 0)
					continue;
				if (mListenerThread == null)
					mListenerThread = Executors.newSingleThreadExecutor();
				mListenerThread.execute(() -> listener.observer.onStatusChanged(which));
			}
		}
	}

	/* ---- changes of the accounts ---- */

	/* AOSP prepares the sync adapters of a new account (SyncManager.updateRunningAccounts()); a moment later, since apps
	 * set what is syncable right after they have added it */
	public static void onAccountAdded(Account account) {
		SyncManager manager = get();
		if (ATLProcess.isSecondary())
			return;
		manager.mHandler.postDelayed(() -> {
			for (Adapter adapter : manager.adapters())
				if (adapter.type.accountType.equals(account.type) && manager.getIsSyncable(account, adapter.type.authority) < 0)
					manager.add(manager.preparation(adapter, account, 0));
		}, 1000);
	}

	public static void onAccountRemoved(Account account) {
		SyncManager manager = get();
		if (!file().exists())
			return;
		manager.cancel(account, null);
		for (String table : new String[] {"sync", "periodic"})
			manager.database().delete(table, "name = ? AND type = ?", new String[] {account.name, account.type});
	}

	/* ---- extras as text: one "type key=value" per line, sorted, so that equal ones are equal ---- */

	private static String extrasToString(Bundle extras) {
		TreeSet<String> lines = new TreeSet<>();
		if (extras != null) {
			for (String key : extras.keySet()) {
				Object value = extras.get(key);
				if (value instanceof Account)
					lines.add("A " + Uri.encode(key) + "=" + Uri.encode(((Account)value).name) + "/" + Uri.encode(((Account)value).type));
				else if (value != null)
					lines.add(value.getClass().getSimpleName().charAt(0) + " " + Uri.encode(key) + "=" + Uri.encode(value.toString()));
			}
		}
		return String.join("\n", lines);
	}

	private static Bundle extrasFromString(String text) {
		Bundle extras = new Bundle();
		for (String line : text.split("\n")) {
			int equals = line.indexOf('=');
			if (equals < 0)
				continue;
			String key = Uri.decode(line.substring(2, equals)), value = line.substring(equals + 1);
			switch (line.charAt(0)) {
				case 'A':
					int slash = value.indexOf('/');
					extras.putParcelable(key, new Account(Uri.decode(value.substring(0, slash)), Uri.decode(value.substring(slash + 1))));
					break;
				case 'B':
					extras.putBoolean(key, Boolean.parseBoolean(value));
					break;
				case 'I':
					extras.putInt(key, Integer.parseInt(value));
					break;
				case 'L':
					extras.putLong(key, Long.parseLong(value));
					break;
				case 'F':
					extras.putFloat(key, Float.parseFloat(value));
					break;
				case 'D':
					extras.putDouble(key, Double.parseDouble(value));
					break;
				default:
					extras.putString(key, Uri.decode(value));
			}
		}
		return extras;
	}
}
