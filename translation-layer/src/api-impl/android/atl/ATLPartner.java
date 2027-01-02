package android.atl;

import android.accounts.IAccountManagerResponse;
import android.annotation.Nullable;
import android.app.Activity;
import android.atl.annotation.Export;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ComponentInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageParser;
import android.content.pm.PermissionInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Slog;
import java.io.FileDescriptor;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Another installed app that this one uses, or that uses this one. Each app runs in an area of its own, so the app starter
 * connects the two (apk_starter/partners.py): it asks the user once for each pair, starts the other app without a window if
 * it is not open, and tells it who calls. From there on it is an ATLBinderConnection as between the processes of one app,
 * except that nothing the other side says about itself counts. The called side checks what Android's system checks: that
 * the component is exported and that the caller holds its permission.
 */
public final class ATLPartner {
	private static final String TAG = "ATLPartner";

	/* the socket for requests to the starter; without it there are no other apps */
	private static final String relay = System.getenv("APK_STARTER_RELAY");

	/* transactions to the context object of the called app */
	private static final int BIND_SERVICE = IBinder.FIRST_CALL_TRANSACTION;
	private static final int UNBIND_SERVICE = IBinder.FIRST_CALL_TRANSACTION + 1;
	private static final int START_SERVICE = IBinder.FIRST_CALL_TRANSACTION + 2;
	private static final int STOP_SERVICE = IBinder.FIRST_CALL_TRANSACTION + 3;
	private static final int START_ACTIVITY = IBinder.FIRST_CALL_TRANSACTION + 4;
	private static final int BROADCAST = IBinder.FIRST_CALL_TRANSACTION + 5;
	private static final int ACQUIRE_PROVIDER = IBinder.FIRST_CALL_TRANSACTION + 6;
	private static final int ACCOUNTS = IBinder.FIRST_CALL_TRANSACTION + 7; // ATLAccounts, both ways

	/* an app that only another one uses stays this long after the last call: it may have given out a PendingIntent */
	private static final long LINGER_MS = 5 * 60 * 1000;
	private static final long REBIND_MS = 60 * 1000;

	/** whether `packageName` is another installed app, which runs by itself (unlike Play Services) */
	public static boolean is(String packageName) {
		return relay != null && packageName != null && !ATLLoadedApp.play_services.contains(packageName)
		    && !packageName.equals(ATLLoadedApp.getPrimaryApplication().pkg.packageName)
		    && !ATLLoadedApp.play_services.contains(ATLLoadedApp.getPrimaryApplication().pkg.packageName)
		    && ATLLoadedAppManager.isInstalled(packageName);
	}

	/** the other app that an intent names, null if it names none */
	public static String of(Intent intent) {
		String name = intent.getComponent() != null ? intent.getComponent().getPackageName() : intent.getPackage();
		return is(name) ? name : null;
	}

	/** a uid for each app, the same in every process; Android numbers the apps as they are installed */
	public static int uidOf(String packageName) {
		java.util.zip.CRC32 crc = new java.util.zip.CRC32();
		crc.update(packageName.getBytes(StandardCharsets.UTF_8));
		return 11000 + (int)(crc.getValue() % 8000);
	}

	/* ---------------------------------------------------------------- the app that uses another one */

	private static final class Binding {
		final int id;
		final Intent intent;

		Binding(int id, Intent intent) {
			this.id = id;
			this.intent = intent;
		}
	}

	private static final class Other implements ATLBinderConnection.DeathListener {
		final String name;
		/* connecting and the calls, in their order; the user may take a while to answer the starter's question */
		final ExecutorService worker = Executors.newSingleThreadExecutor();
		final HashMap<ServiceConnection, Binding> bindings = new HashMap<>();
		ATLBinderConnection connection;
		int last_id;
		long rebound = -REBIND_MS;

		Other(String name) {
			this.name = name;
		}

		synchronized IBinder app() throws RemoteException {
			if (connection == null || connection.isDead())
				connection = connect(name, this);
			return connection.getContextObject();
		}

		/* ActiveServices.killServicesLocked(): the connections hear of it, and the system starts a service again that is
		 * still bound */
		@Override
		public void onConnectionDied(ATLBinderConnection dead) {
			Slog.i(TAG, name + " has ended");
			final HashMap<ServiceConnection, Binding> lost;
			synchronized (bindings) {
				lost = new HashMap<>(bindings);
			}
			if (lost.isEmpty())
				return;
			final boolean again = SystemClock.elapsedRealtime() - rebound > REBIND_MS;
			rebound = SystemClock.elapsedRealtime();
			new Handler(Looper.getMainLooper()).post(() -> {
				for (Map.Entry<ServiceConnection, Binding> e : lost.entrySet()) {
					synchronized (bindings) {
						if (bindings.get(e.getKey()) != e.getValue())
							continue;
					}
					e.getKey().onServiceDisconnected(e.getValue().intent.getComponent());
					if (again)
						bind(this, e.getKey(), e.getValue());
				}
			});
		}
	}

	private static final HashMap<String, Other> others = new HashMap<>();

	private static Other other(String name) {
		synchronized (others) {
			Other o = others.get(name);
			if (o == null)
				others.put(name, o = new Other(name));
			return o;
		}
	}

	private static int request(JSONObject request, int fd) {
		return ATLBinderConnection.nativeRelay(relay, request.toString().getBytes(StandardCharsets.UTF_8), fd);
	}

	private static JSONObject json(String key, Object value) {
		try {
			return new JSONObject().put(key, value);
		} catch (JSONException e) {
			throw new IllegalArgumentException(e);
		}
	}

	private static ATLBinderConnection connect(String name, ATLBinderConnection.DeathListener listener) throws RemoteException {
		int[] sv = ATLBinderConnection.nativeSocketPair();
		if (sv == null)
			throw new RemoteException("socketpair failed");
		Slog.i(TAG, "connecting to " + name);
		int answer;
		try {
			answer = request(json("partner", name).put("window", AskedPermission.windowName()), sv[1]);
		} catch (JSONException e) {
			throw new IllegalArgumentException(e);
		} finally {
			ATLProcess.closeFd(sv[1]);
		}
		if (answer != 0) {
			ATLProcess.closeFd(sv[0]);
			throw new RemoteException(answer == 3 ? "the user does not allow this app to use " + name : "no connection to " + name + ": " + answer);
		}
		return new ATLBinderConnection(sv[0], 0, new Used(name), listener, name);
	}

	/** ActiveServices.bindServiceLocked() for a service of another app; the intent names its component */
	public static boolean bindService(Intent intent, ServiceConnection conn) {
		intent = resolveService(intent);
		if (intent == null)
			return false;
		Other o = other(intent.getComponent().getPackageName());
		Binding binding;
		synchronized (o.bindings) {
			binding = new Binding(++o.last_id, new Intent(intent));
			o.bindings.put(conn, binding);
		}
		bind(o, conn, binding);
		return true;
	}

	private static void bind(Other o, ServiceConnection conn, Binding binding) {
		o.worker.execute(() -> {
			IBinder bound = null;
			try {
				Parcel data = Parcel.obtain();
				Parcel reply = Parcel.obtain();
				data.writeInt(binding.id);
				write(data, binding.intent, o.name);
				o.app().transact(BIND_SERVICE, data, reply, 0);
				reply.readException();
				bound = reply.readStrongBinder();
			} catch (RemoteException | RuntimeException e) {
				Slog.w(TAG, "bindService: " + binding.intent.getComponent() + ": " + e);
			}
			final IBinder binder = bound;
			new Handler(Looper.getMainLooper()).post(() -> {
				synchronized (o.bindings) {
					if (o.bindings.get(conn) != binding)
						return; // unbound meanwhile
				}
				if (binder != null)
					conn.onServiceConnected(binding.intent.getComponent(), binder);
				else
					conn.onNullBinding(binding.intent.getComponent());
			});
		});
	}

	/** false if the connection is none to a service of another app */
	public static boolean unbindService(ServiceConnection conn) {
		ArrayList<Other> all;
		synchronized (others) {
			all = new ArrayList<>(others.values());
		}
		for (final Other o : all) {
			final Binding binding;
			synchronized (o.bindings) {
				binding = o.bindings.remove(conn);
			}
			if (binding == null)
				continue;
			o.worker.execute(() -> {
				synchronized (o) {
					if (o.connection == null || o.connection.isDead())
						return;
				}
				Parcel data = Parcel.obtain();
				data.writeInt(binding.id);
				send(o, UNBIND_SERVICE, data, "unbindService: " + binding.intent.getComponent());
			});
			return true;
		}
		return false;
	}

	private static void send(Other o, int code, Parcel data, String what) {
		try {
			Parcel reply = Parcel.obtain();
			o.app().transact(code, data, reply, 0);
			reply.readException();
		} catch (RemoteException | RuntimeException e) {
			Slog.w(TAG, what + ": " + e);
		}
	}

	/** ActiveServices.startServiceLocked() and stopServiceLocked() for a service of another app */
	public static ComponentName startService(Intent asked, boolean start) {
		final Intent intent = resolveService(asked);
		if (intent == null)
			return null;
		final Other o = other(intent.getComponent().getPackageName());
		final Intent copy = new Intent(intent);
		o.worker.execute(() -> {
			Parcel data = Parcel.obtain();
			write(data, copy, o.name);
			send(o, start ? START_SERVICE : STOP_SERVICE, data, (start ? "startService: " : "stopService: ") + copy.getComponent());
		});
		return intent.getComponent();
	}

	/* the intent with the service of the other app that takes it; null if it has none */
	private static Intent resolveService(Intent intent) {
		if (intent.getComponent() != null)
			return intent;
		PackageParser.Package pkg = ATLLoadedAppManager.getPackageFromPackageName(intent.getPackage());
		PackageParser.Service best = null;
		int priority = Integer.MIN_VALUE;
		for (PackageParser.Service service : pkg != null ? pkg.services : new ArrayList<PackageParser.Service>()) {
			for (PackageParser.ServiceIntentInfo filter : service.intents) {
				if (service.info.exported && filter.matchAction(intent.getAction()) && filter.priority > priority) {
					best = service;
					priority = filter.priority;
				}
			}
		}
		return best != null ? new Intent(intent).setComponent(best.getComponentName()) : null;
	}

	/** a broadcast to one other app */
	public static void sendBroadcast(String app, final Intent intent, final int resultCode) {
		final Other o = other(app);
		final Intent copy = new Intent(intent);
		o.worker.execute(() -> {
			Parcel data = Parcel.obtain();
			data.writeInt(resultCode);
			write(data, copy, app);
			send(o, BROADCAST, data, "sendBroadcast: " + copy);
		});
	}

	/** ActivityStarter for an activity of another app, whose window opens over this one; the intent names its component */
	public static void startActivity(final Intent intent, final boolean wantsResult, final ATLProcess.ActivityFinished finished) {
		Activity.nativeExportWindow();
		final Other o = other(intent.getComponent().getPackageName());
		final ATLProcess.ResultTarget target = new ATLProcess.ResultTarget(finished, null);
		o.worker.execute(() -> {
			try {
				ATLUriGrants.grant(o.name, intent);
				ATLProcess.sendStart(o.app(), START_ACTIVITY, intent, wantsResult, target);
			} catch (RemoteException | RuntimeException e) {
				Slog.w(TAG, "startActivity: " + intent.getComponent() + ": " + e);
				target.finished(Activity.RESULT_CANCELED, null);
			}
		});
	}

	/** brings the other app up if it is closed, which then does what it does at its start */
	static void wake(String app) {
		final Other o = other(app);
		o.worker.execute(() -> {
			try {
				o.app();
			} catch (RemoteException | RuntimeException e) {
				Slog.w(TAG, app + ": " + e);
			}
		});
	}

	/* ATLAccounts: the answer comes to `response` */
	static void askAccounts(String app, Bundle args, IAccountManagerResponse response) {
		final Other o = other(app);
		o.worker.execute(() -> {
			try {
				askAccounts(o, args, response);
			} catch (RemoteException | RuntimeException e) {
				Slog.w(TAG, "accounts of " + app + ": " + e);
				try {
					if (response != null)
						response.onError(android.accounts.AccountManager.ERROR_CODE_REMOTE_EXCEPTION, "remote exception");
				} catch (RemoteException here) {
					Slog.w(TAG, "accounts: " + here);
				}
			}
		});
	}

	static Bundle askAccounts(String app, Bundle args) throws RemoteException {
		return askAccounts(other(app), args, null);
	}

	private static Bundle askAccounts(Other o, Bundle args, IAccountManagerResponse response) throws RemoteException {
		Parcel data = Parcel.obtain();
		Parcel reply = Parcel.obtain();
		data.writeStrongBinder(response != null ? response.asBinder() : null);
		data.writeBundle(args);
		o.app().transact(ACCOUNTS, data, reply, 0);
		reply.readException();
		return reply.readBundle();
	}

	/* ATLAccounts: to an app that uses this one and may know the accounts. It knows them when this returns, as on Android,
	 * where the system has them: Google's Play Store looks for the new account as soon as the sign-in page has closed */
	static void tellAccounts(String app, String[] names) {
		ArrayList<User> its;
		synchronized (users) {
			its = new ArrayList<>(users);
		}
		for (User user : its) {
			if (!user.name.equals(app) || user.connection == null)
				continue;
			Parcel data = Parcel.obtain();
			data.writeStringArray(names);
			try {
				user.connection.getContextObject().transact(ACCOUNTS, data, Parcel.obtain(), 0);
			} catch (RemoteException | RuntimeException e) {
				Slog.w(TAG, "accounts: " + e);
			}
		}
	}

	private static void write(Parcel data, Intent intent, String app) {
		ATLUriGrants.grant(app, intent);
		intent.writeToParcel(data, 0);
	}

	/** startActivity() without a result for an activity of another app: it opens by itself, in a window of its own. False if
	 * the intent names none or only opens the app as its menu entry does, which takes no connection */
	public static boolean startActivity(Intent asked) {
		String app = asked.getComponent() != null ? of(asked) : null;
		if (app == null || (Intent.ACTION_MAIN.equals(asked.getAction()) && asked.hasCategory(Intent.CATEGORY_LAUNCHER)))
			return false;
		final Intent intent = new Intent(asked);
		final Other o = other(app);
		o.worker.execute(() -> {
			Parcel data = Parcel.obtain();
			write(data, intent, o.name);
			data.writeInt(0);             // no result,
			data.writeStrongBinder(null); // nobody who waits for its end
			data.writeString(null);       // and no window below it
			send(o, START_ACTIVITY, data, "startActivity: " + intent.getComponent());
		});
		return true;
	}

	/* ---------------------------------------------------------------- data */

	/** the provider of another installed app for the authority, null if there is none that this app sees */
	public static PackageParser.Provider findProvider(String authority) {
		if (relay == null || authority == null)
			return null;
		for (String name : ATLLoadedAppManager.getInstalledPackageNames()) {
			if (!is(name) || !ATLLoadedAppManager.mayProvide(name, authority))
				continue;
			PackageParser.Package pkg = ATLLoadedAppManager.getPackageFromPackageName(name);
			for (PackageParser.Provider p : pkg != null ? pkg.providers : new ArrayList<PackageParser.Provider>()) {
				if (android.content.ContentProvider.atlHasAuthority(p.info, authority))
					return p;
			}
		}
		return null;
	}

	/** the Transport of a provider of another app. One that uses this app and gave it something of the provider has it on
	 * its own connection: the user has allowed the two to work together already. */
	static IBinder acquireProvider(String app, String authority) throws RemoteException {
		ArrayList<User> its;
		synchronized (users) {
			its = new ArrayList<>(users);
		}
		for (User user : its) {
			if (!user.name.equals(app) || user.connection == null || user.connection.isDead())
				continue;
			try {
				IBinder provider = acquire(user.connection.getContextObject(), authority);
				if (provider != null)
					return provider;
			} catch (RemoteException e) {
				Slog.w(TAG, "provider " + authority + " of " + app + ": " + e);
			}
		}
		return acquire(other(app).app(), authority);
	}

	private static IBinder acquire(IBinder from, String authority) throws RemoteException {
		Parcel data = Parcel.obtain();
		Parcel reply = Parcel.obtain();
		data.writeString(authority);
		from.transact(ACQUIRE_PROVIDER, data, reply, 0);
		reply.readException();
		return reply.readStrongBinder();
	}

	/* the context object for an app that this one uses: what this one gave it along with an intent, and nothing else.
	 * Google's services say when their accounts have changed */
	private static final class Used extends Binder {
		private final String name;

		Used(String name) {
			this.name = name;
		}

		@Override
		protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
			if (code == ACCOUNTS && ATLLoadedApp.GMS.equals(name)) {
				ATLAccounts.changedElsewhere(data.createStringArray());
				return true;
			}
			if (code != ACQUIRE_PROVIDER)
				return super.onTransact(code, data, reply, flags);
			String authority = data.readString();
			IBinder provider = authority != null && ATLUriGrants.grantedAny(name, authority) ? ATLRemoteContentProvider.transportFor(name, authority) : null;
			reply.writeNoException();
			reply.writeStrongBinder(provider);
			return true;
		}
	}

	/** Context.grantUriPermission(), revokeUriPermission() */
	public static void grantUriPermission(String app, android.net.Uri uri, int flags) {
		if (is(app))
			ATLUriGrants.grant(app, uri, flags);
	}

	public static void revokeUriPermission(String app, android.net.Uri uri, int flags) {
		ATLUriGrants.revoke(app, uri, flags);
	}

	/* the observers of this app at providers of others, and their ends for these */
	private static final class Observed extends Binder {
		final android.database.ContentObserver observer;
		final ATLRemoteContentProvider provider;

		Observed(android.database.ContentObserver observer, ATLRemoteContentProvider provider) {
			this.observer = observer;
			this.provider = provider;
		}

		@Override
		protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
			if (code != IBinder.FIRST_CALL_TRANSACTION)
				return super.onTransact(code, data, reply, flags);
			android.net.Uri uri = android.net.Uri.CREATOR.createFromParcel(data);
			observer.dispatchChange(false, uri, data.readInt());
			return true;
		}
	}

	private static final ArrayList<Observed> observed = new ArrayList<>();
	private static ExecutorService notifier;

	static synchronized void notify(Runnable r) {
		if (notifier == null)
			notifier = Executors.newSingleThreadExecutor();
		notifier.execute(r);
	}

	public static void observe(android.net.Uri uri, boolean descendants, android.database.ContentObserver observer) {
		String authority = uri.getAuthority();
		if (relay == null || authority == null || ATLUriGrants.own(authority) != null || findProvider(authority) == null)
			return;
		android.content.ContentProvider provider = android.content.ContentProvider.atl_find_content_provider(authority);
		if (!(provider instanceof ATLRemoteContentProvider))
			return;
		Observed o = new Observed(observer, (ATLRemoteContentProvider)provider);
		synchronized (observed) {
			observed.add(o);
		}
		notify(() -> {
			synchronized (observed) {
				if (!observed.contains(o))
					return;
			}
			try {
				o.provider.observe(uri, descendants, o);
			} catch (RemoteException | RuntimeException e) {
				Slog.w(TAG, "registerContentObserver: " + uri + ": " + e);
			}
		});
	}

	public static void unobserve(android.database.ContentObserver observer) {
		ArrayList<Observed> its = new ArrayList<>();
		synchronized (observed) {
			for (Observed o : observed) {
				if (o.observer == observer)
					its.add(o);
			}
			observed.removeAll(its);
		}
		for (Observed o : its) {
			notify(() -> {
				try {
					o.provider.unobserve(o);
				} catch (RemoteException | RuntimeException e) {
					Slog.w(TAG, "unregisterContentObserver: " + e);
				}
			});
		}
	}

	/* ---------------------------------------------------------------- the app that others use */

	private static final ArrayList<User> users = new ArrayList<>();
	private static long last_call;
	/* those that use a service in this process, connected to the main process */
	private static final java.util.HashSet<String> users_elsewhere = new java.util.HashSet<>();

	static void usedBy(String packageName) {
		synchronized (users) {
			users_elsewhere.add(packageName);
		}
	}

	/** the packages that use this app; as on Android, it sees them (PackageManager) */
	static boolean uses(String packageName) {
		synchronized (users) {
			if (users_elsewhere.contains(packageName))
				return true;
			for (User user : users) {
				if (user.name.equals(packageName))
					return true;
			}
		}
		return false;
	}

	/* an app that uses this one: the context object of its connection */
	private static final class User extends Binder implements ATLBinderConnection.DeathListener {
		final String name;
		volatile ATLBinderConnection connection;
		/* its bindings by its numbers for them */
		final HashMap<String, ServiceConnection> bound = new HashMap<>();
		boolean gone;

		User(String name) {
			this.name = name;
		}

		@Override
		protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
			last_call = SystemClock.elapsedRealtime();
			ATLLoadedApp app = ATLLoadedApp.getPrimaryApplication();
			switch (code) {
				case BIND_SERVICE: {
					String id = Integer.toString(data.readInt());
					Intent intent = Intent.CREATOR.createFromParcel(data);
					String process = allowedService(intent);
					ATLPush.onIntent(intent);
					IBinder binder = ATLProcess.bindHere(intent, process, bound, id);
					synchronized (bound) {
						if (!gone) {
							reply.writeNoException();
							reply.writeStrongBinder(binder);
							return true;
						}
					}
					onConnectionDied(null);
					return true;
				}
				case UNBIND_SERVICE:
					ATLProcess.unbindHere(Integer.toString(data.readInt()), bound);
					break;
				case START_SERVICE:
				case STOP_SERVICE: {
					Intent intent = Intent.CREATOR.createFromParcel(data);
					String process = allowedService(intent);
					ATLPush.onIntent(intent);
					if (code == START_SERVICE && process != null)
						ATLProcess.startService(intent, process);
					else if (code == START_SERVICE)
						app.startOrBindService(intent, null);
					else if (process != null)
						ATLProcess.stopService(intent, process);
					else
						app.stopService(intent);
					break;
				}
				case START_ACTIVITY: {
					Intent intent = Intent.CREATOR.createFromParcel(data);
					ComponentInfo info = null;
					for (PackageParser.Activity a : app.pkg.activities) {
						if (a.className.equals(className(intent)))
							info = a.info;
					}
					String permission = info != null ? ((android.content.pm.ActivityInfo)info).permission : null;
					/* the system's dialog, which shows this app's accounts (AccountManager.atlChooser()) */
					if (!android.accounts.ChooseTypeAndAccountActivity.class.getName().equals(className(intent)))
						allow(info, permission, intent);
					ATLProcess.startHere(intent, data, name);
					break;
				}
				case BROADCAST: {
					int resultCode = data.readInt();
					broadcast(Intent.CREATOR.createFromParcel(data), resultCode);
					break;
				}
				case ACQUIRE_PROVIDER: {
					IBinder provider = ATLRemoteContentProvider.transportFor(name, data.readString());
					reply.writeNoException();
					reply.writeStrongBinder(provider);
					return true;
				}
				case ACCOUNTS: {
					IBinder to = data.readStrongBinder();
					Bundle result = ATLAccounts.answer(name, data.readBundle(), to != null ? IAccountManagerResponse.Stub.asInterface(to) : null);
					reply.writeNoException();
					reply.writeBundle(result);
					return true;
				}
				default:
					return super.onTransact(code, data, reply, flags);
			}
			reply.writeNoException();
			return true;
		}

		private String className(Intent intent) {
			ComponentName c = intent.getComponent();
			return c != null && c.getPackageName().equals(ATLLoadedApp.getPrimaryApplication().pkg.packageName) ? c.getClassName() : null;
		}

		/* ActivityManagerService: an app reaches only what is exported, and with a permission only if it holds that */
		private void allow(ComponentInfo info, String permission, Intent intent) {
			if (info == null)
				throw new IllegalArgumentException("no such component: " + intent.getComponent());
			if (!info.exported)
				throw new SecurityException("Permission Denial: " + intent.getComponent() + " from " + name + " not exported");
			if (permission != null && !holds(name, permission))
				throw new SecurityException("Permission Denial: " + intent.getComponent() + " from " + name + " requires " + permission);
		}

		/* the process of the service, null for this one */
		private String allowedService(Intent intent) {
			android.content.pm.ServiceInfo info = null;
			for (PackageParser.Service s : ATLLoadedApp.getPrimaryApplication().pkg.services) {
				if (s.className.equals(className(intent)))
					info = s.info;
			}
			allow(info, info != null ? info.permission : null, intent);
			intent.setExtrasClassLoader(ATLLoadedApp.getPrimaryApplication().class_loader);
			return info.processName != null && !info.processName.equals(ATLProcess.myProcessName()) ? info.processName : null;
		}

		private void broadcast(Intent intent, int resultCode) {
			ATLLoadedApp app = ATLLoadedApp.getPrimaryApplication();
			intent.setExtrasClassLoader(app.class_loader);
			for (PackageParser.Activity receiver : app.pkg.receivers) {
				boolean takes = intent.getComponent() != null && receiver.className.equals(className(intent));
				for (PackageParser.ActivityIntentInfo filter : receiver.intents)
					takes |= intent.getComponent() == null && filter.match(app.getApplication().getContentResolver(), intent, true, TAG) >= 0;
				if (!takes || !receiver.info.exported || (receiver.info.permission != null && !holds(name, receiver.info.permission)))
					continue;
				Intent one = new Intent(intent).setComponent(receiver.getComponentName());
				new Handler(Looper.getMainLooper()).post(() -> app.getApplication().receiveBroadcastFromProcess(one, resultCode));
			}
		}

		@Override
		public void onConnectionDied(ATLBinderConnection dead) {
			ArrayList<String> ids;
			synchronized (bound) {
				gone = true;
				ids = new ArrayList<>(bound.keySet());
			}
			synchronized (users) {
				users.remove(this);
			}
			for (String id : ids)
				ATLProcess.unbindHere(id, bound);
		}
	}

	/** PackageManagerService.checkPermission() for another app: what it asks for in its manifest, and what is meant for
	 * the same signer only if it has that. The permission may be one of Google's services, which an app's receiver asks of
	 * who sends it push messages. They in turn do for apps what the user may have refused them, such as finding out where
	 * they are: the starter knows that */
	static boolean holds(String app, String permission) {
		PackageParser.Package caller = ATLLoadedAppManager.getInstalledPackage(app);
		if (caller == null || !caller.requestedPermissions.contains(permission))
			return false;
		ATLLoadedApp primary = ATLLoadedApp.getPrimaryApplication();
		int level = PermissionInfo.PROTECTION_SIGNATURE;
		PackageParser.Package owner = primary.pkg;
		ArrayList<PackageParser.Package> owners = new ArrayList<>();
		if (ATLLoadedApp.shared_services != null && !ATLLoadedApp.google_packages.contains(primary.pkg.packageName)
		    && permission.startsWith("com.google.") && ATLLoadedAppManager.isInstalled(ATLLoadedApp.GMS))
			owners.add(ATLLoadedAppManager.getInstalledPackage(ATLLoadedApp.GMS));
		owners.add(primary.pkg);
		owners.add(ATLLoadedApp.getSystemApplication().pkg);
		for (PackageParser.Package pkg : owners) {
			if (pkg == null)
				continue;
			for (PackageParser.Permission p : pkg.permissions) {
				if (permission.equals(p.info.name)) {
					if (pkg == ATLLoadedApp.getSystemApplication().pkg && (p.info.protectionLevel & PermissionInfo.PROTECTION_MASK_BASE) >= PermissionInfo.PROTECTION_SIGNATURE)
						return false; // for the system's own parts
					level = p.info.protectionLevel & PermissionInfo.PROTECTION_MASK_BASE;
					owner = pkg;
				}
			}
		}
		if (level == PermissionInfo.PROTECTION_DANGEROUS && ATLLoadedApp.isSharedServices() && permission.startsWith("android.permission."))
			return isAllowed(app, permission);
		return level < PermissionInfo.PROTECTION_SIGNATURE || sameSigner(caller, owner);
	}

	private static final HashMap<String, Long> allowed = new HashMap<>();
	private static final long ALLOWED_MS = 2000; // some ask for each position

	private static boolean isAllowed(String app, String permission) {
		String key = app + ":" + permission;
		synchronized (allowed) {
			Long time = allowed.get(key);
			if (time != null && SystemClock.elapsedRealtime() - time < ALLOWED_MS)
				return true;
		}
		int[] sv = ATLBinderConnection.nativeSocketPair(); // a request comes with a file
		if (sv == null)
			return false;
		int answer;
		try {
			answer = request(json("allowed", app).put("permission", permission), sv[1]);
		} catch (JSONException e) {
			throw new IllegalArgumentException(e);
		} finally {
			ATLProcess.closeFd(sv[0]);
			ATLProcess.closeFd(sv[1]);
		}
		synchronized (allowed) {
			if (answer == 0)
				allowed.put(key, SystemClock.elapsedRealtime());
			else
				allowed.remove(key);
		}
		return answer == 0;
	}

	/** whether the two are signed by the same */
	public static boolean sameSigner(PackageParser.Package a, PackageParser.Package b) {
		return a.mSignatures != null && a.mSignatures.length > 0 && b.mSignatures != null
		    && new java.util.HashSet<>(Arrays.asList(a.mSignatures)).equals(new java.util.HashSet<>(Arrays.asList(b.mSignatures)));
	}

	/** PackageManager.checkPermission() of a uid: null if it is none of another app */
	@Nullable
	public static Boolean holds(int uid, String permission) {
		if (uid == ATLLoadedApp.getPrimaryApplication().pkg.applicationInfo.uid)
			return null;
		for (String name : namesOf(uid))
			return holds(name, permission);
		return null;
	}

	/** the other apps with a uid, as far as this app sees them */
	public static List<String> namesOf(int uid) {
		ArrayList<String> names = new ArrayList<>();
		if (relay == null || uid < 11000 || uid >= 19000)
			return names;
		for (String name : ATLLoadedAppManager.getInstalledPackageNames()) {
			if (uidOf(name) == uid && is(name))
				names.add(name);
		}
		return names;
	}

	/* main.c: whether another app still uses this one, which was started for that */
	@Export
	static boolean isUsed() {
		if (ATLLoadedApp.isSharedServices()) {
			/* they have nothing to do on their own account: without an app there is nobody to give a message to */
			synchronized (users) {
				if (users.isEmpty())
					return false;
			}
		}
		if (ATLLoadedApp.getPrimaryApplication().hasRunningServices())
			return true;
		synchronized (users) {
			return !users.isEmpty() && SystemClock.elapsedRealtime() - last_call < LINGER_MS;
		}
	}

	/* the app is ready: from now on the starter hands it the connections of other apps */
	static void listen() {
		if (relay == null || ATLProcess.isSecondary())
			return;
		last_call = SystemClock.elapsedRealtime();
		Thread thread = new Thread(() -> {
			int[] sv = ATLBinderConnection.nativeSocketPair();
			if (sv == null)
				return;
			int answer = request(json("partners", true), sv[1]);
			ATLProcess.closeFd(sv[1]);
			if (answer != 0) {
				Slog.w(TAG, "other apps cannot use this one: " + answer);
				ATLProcess.closeFd(sv[0]);
				return;
			}
			int[] fds = new int[1 + ATLBinderConnection.MAX_FDS];
			byte[] message;
			while ((message = ATLBinderConnection.receive(sv[0], fds)) != null) {
				String name = null;
				try {
					name = new JSONObject(new String(message, StandardCharsets.UTF_8)).getString("from");
				} catch (JSONException e) {
					Slog.w(TAG, "malformed message of the starter: " + e);
				}
				if (name == null || fds[0] != 1) {
					for (int i = 1; i <= fds[0]; i++)
						ATLProcess.closeFd(fds[i]);
					continue;
				}
				Slog.i(TAG, name + " uses this app");
				User user = new User(name);
				synchronized (users) {
					last_call = SystemClock.elapsedRealtime();
					users.add(user);
				}
				user.connection = new ATLBinderConnection(fds[1], 0, user, user, name);
			}
		}, "partners");
		thread.setDaemon(true);
		thread.start();
	}
}
