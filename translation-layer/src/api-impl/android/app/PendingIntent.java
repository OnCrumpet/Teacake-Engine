package android.app;

import android.atl.ATLLoadedApp;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;
import android.view.GestureDetector;
import java.lang.ref.WeakReference;
import java.util.HashMap;

public class PendingIntent implements Parcelable {
	public static final int FLAG_ONE_SHOT = 1 << 30;
	public static final int FLAG_NO_CREATE = 1 << 29;
	public static final int FLAG_CANCEL_CURRENT = 1 << 28;
	public static final int FLAG_UPDATE_CURRENT = 1 << 27;
	public static final int FLAG_IMMUTABLE = 1 << 26;
	public static final int FLAG_MUTABLE = 1 << 25;
	public static final int FLAG_ALLOW_UNSAFE_IMPLICIT_INTENT = 1 << 24;

	private int requestCode;
	Intent intent;
	/* API 31 */
	public boolean isActivity() {
		return type == 0;
	}

	public boolean isBroadcast() {
		return type == 2;
	}

	/* a foreground service start is a service start here; ATL keeps no difference */
	public boolean isForegroundService() {
		return false;
	}

	public boolean isService() {
		return type == 1;
	}

	int type; // 0: activity, 1: service, 2: broadcast, 3: result for an activity (Activity.createPendingResult())
	private Activity resultActivity;

	private PendingIntent(int requestCode, Intent intent, int type) {
		this.requestCode = requestCode;
		this.intent = intent;
		this.type = type;
	}

	/** @hide a question of the system that an app starts with Activity.startIntentSenderForResult(): on Android an activity
	 * of another app, here a dialog over the activity that asks */
	public interface Prompt {
		void show(Activity activity, PromptResult result);
	}

	/** @hide */
	public interface PromptResult {
		void onResult(int resultCode, Intent data);
	}

	Prompt prompt;

	/* ---------------- a PendingIntent of another process or app, which sends it itself, in its own name ---------------- */

	private static final int SEND = IBinder.FIRST_CALL_TRANSACTION;
	private static final int TYPE = IBinder.FIRST_CALL_TRANSACTION + 1;
	private static final int START_ACTIVITY = IBinder.FIRST_CALL_TRANSACTION + 2;

	private IBinder remote;

	boolean isRemote() {
		return remote != null;
	}

	private static PendingIntent ofOther(IBinder remote) {
		int type = 0;
		try {
			Parcel reply = Parcel.obtain();
			remote.transact(TYPE, Parcel.obtain(), reply, 0);
			type = reply.readInt();
		} catch (android.os.RemoteException e) {
			/* it is gone: sending it fails */
		}
		PendingIntent pendingIntent = new PendingIntent(0, new Intent(), type);
		pendingIntent.remote = remote;
		return pendingIntent;
	}

	private void sendRemote(int code, Intent fillIn) throws CanceledException {
		Parcel data = Parcel.obtain();
		data.writeInt(code);
		writeFillIn(data, fillIn);
		try {
			Parcel reply = Parcel.obtain();
			remote.transact(SEND, data, reply, 0);
			if (reply.readInt() == 0)
				throw new CanceledException();
		} catch (android.os.RemoteException e) {
			throw new CanceledException(e);
		}
	}

	private static void writeFillIn(Parcel data, Intent fillIn) {
		data.writeInt(fillIn != null ? 1 : 0);
		if (fillIn != null)
			fillIn.writeToParcel(data, 0);
	}

	/* Activity.startIntentSenderForResult(): the activity opens over the one of this process */
	void startActivity(Intent fillIn, int flagsMask, int flagsValues, boolean wantsResult, android.atl.ATLProcess.ActivityFinished finished) {
		Parcel data = Parcel.obtain();
		writeFillIn(data, fillIn);
		data.writeInt(flagsMask);
		data.writeInt(flagsValues);
		android.atl.ATLProcess.sendStart(remote, START_ACTIVITY, data, wantsResult, finished);
	}

	/* the intent with what the sender adds, which an immutable one ignores */
	private Intent filled(Intent fillIn, int flagsMask, int flagsValues) {
		Intent filled = new Intent(intent);
		if (!isImmutable()) {
			if (fillIn != null)
				filled.putExtras(fillIn);
			filled.setFlags((filled.getFlags() & ~flagsMask) | (flagsValues & flagsMask));
		}
		return filled;
	}

	/** @hide */
	public static PendingIntent forPrompt(Prompt prompt) {
		PendingIntent pendingIntent = new PendingIntent(0, new Intent(), 0);
		pendingIntent.prompt = prompt;
		return pendingIntent;
	}

	/* AOSP PendingIntentRecord.Key: the same type, request code, intent (Intent.filterEquals(), the
	 * extras do not count) and flags give the same PendingIntent. ATL has one app and one user, so
	 * package, feature, user and activity token are left out. */
	private static final class Key {
		final int type;
		final int requestCode;
		final Intent requestIntent;
		final int flags;

		Key(int type, int requestCode, Intent requestIntent, int flags) {
			this.type = type;
			this.requestCode = requestCode;
			this.requestIntent = requestIntent;
			this.flags = flags;
		}

		@Override
		public boolean equals(Object otherObj) {
			if (!(otherObj instanceof Key))
				return false;
			Key other = (Key)otherObj;
			if (type != other.type || requestCode != other.requestCode || flags != other.flags)
				return false;
			if (requestIntent != other.requestIntent) {
				if (requestIntent != null) {
					if (!requestIntent.filterEquals(other.requestIntent))
						return false;
				} else if (other.requestIntent != null) {
					return false;
				}
			}
			return true;
		}

		@Override
		public int hashCode() {
			int hash = 7;
			hash = (hash * 31) + flags;
			hash = (hash * 31) + requestCode;
			if (requestIntent != null)
				hash = (hash * 31) + requestIntent.filterHashCode();
			hash = (hash * 31) + type;
			return hash;
		}
	}

	/* AOSP PendingIntentController.mIntentSenderRecords */
	private static final HashMap<Key, WeakReference<PendingIntent>> sRecords = new HashMap<>();

	private Key key;
	private boolean canceled;

	/* AOSP PendingIntentController.getIntentSender(): an existing PendingIntent is returned
	 * (FLAG_UPDATE_CURRENT replaces its extras with the new intent's), FLAG_CANCEL_CURRENT cancels
	 * it and makes a new one, FLAG_NO_CREATE returns null instead of making one */
	private static PendingIntent getIntentSender(int type, int requestCode, Intent intent, int flags) {
		final boolean noCreate = (flags & FLAG_NO_CREATE) != 0;
		final boolean cancelCurrent = (flags & FLAG_CANCEL_CURRENT) != 0;
		final boolean updateCurrent = (flags & FLAG_UPDATE_CURRENT) != 0;
		flags &= ~(FLAG_NO_CREATE | FLAG_CANCEL_CURRENT | FLAG_UPDATE_CURRENT);
		Key key = new Key(type, requestCode, intent == null ? null : new Intent(intent), flags);
		synchronized (sRecords) {
			WeakReference<PendingIntent> ref = sRecords.get(key);
			PendingIntent rec = ref != null ? ref.get() : null;
			if (rec != null) {
				if (!cancelCurrent) {
					if (updateCurrent && rec.intent != null) {
						Bundle extras = intent != null ? intent.getExtras() : null;
						rec.intent.replaceExtras(extras != null ? new Bundle(extras) : null);
					}
					return rec;
				}
				rec.canceled = true;
				sRecords.remove(key);
			}
			if (noCreate)
				return rec;
			rec = new PendingIntent(requestCode, key.requestIntent, type);
			rec.key = key;
			sRecords.put(key, new WeakReference<>(rec));
			return rec;
		}
	}

	/* for AlarmManager's file: what getIntentSender() made this from; null when it cannot be made again */
	org.json.JSONObject toJson() throws org.json.JSONException {
		if (key == null || intent == null || canceled)
			return null;
		org.json.JSONObject json = new org.json.JSONObject().put("type", type).put("code", requestCode).put("flags", key.flags)
		                              .put("intent", intent.toUri(Intent.URI_INTENT_SCHEME));
		String extras = marshallExtras();
		return extras != null ? json.put("extras", extras) : json;
	}

	private static final int MAX_SAVED_EXTRAS = 1 << 16; // apk_starter/alarms.py reads 1 MB for all alarms

	/* toUri() leaves out all extras but text and numbers; null when there are none of them, or when they can't be
	 * kept (files and binders end with the process) */
	private String marshallExtras() {
		Bundle extras = intent.getExtras();
		if (extras == null)
			return null;
		Parcel parcel = Parcel.obtain();
		try {
			boolean other = false;
			for (String key : extras.keySet()) {
				Object value = extras.get(key);
				other |= value != null && !(value instanceof String || value instanceof Number || value instanceof Boolean || value instanceof Character);
			}
			if (!other)
				return null;
			parcel.writeBundle(extras);
			if (parcel.hasFileDescriptors() || parcel.hasBinders() || parcel.dataSize() > MAX_SAVED_EXTRAS)
				return null;
			return android.util.Base64.encodeToString(parcel.marshall(), android.util.Base64.NO_WRAP);
		} catch (RuntimeException e) {
			android.util.Log.w("PendingIntent", "cannot keep the extras of " + intent, e);
			return null;
		} finally {
			parcel.recycle();
		}
	}

	static PendingIntent fromJson(org.json.JSONObject json) throws org.json.JSONException, java.net.URISyntaxException {
		Intent intent = Intent.parseUri(json.getString("intent"), Intent.URI_INTENT_SCHEME);
		if (json.has("extras")) {
			byte[] bytes = android.util.Base64.decode(json.getString("extras"), 0);
			Parcel parcel = Parcel.obtain();
			parcel.unmarshall(bytes, 0, bytes.length);
			parcel.setDataPosition(0);
			Bundle extras = parcel.readBundle(android.atl.ATLLoadedApp.getPrimaryApplication().getApplication().getClassLoader());
			if (extras != null)
				intent.replaceExtras(extras);
			parcel.recycle();
		}
		return getIntentSender(json.getInt("type"), json.getInt("code"), intent, json.getInt("flags"));
	}

	public static PendingIntent getBroadcast(Context context, int requestCode, Intent intent, int flags) {
		return getIntentSender(2, requestCode, intent, flags);
	}

	/** @hide AOSP ActivityManagerService.isIntentSenderTargetedToPackage(): no intent may name both a package
	 * and a component */
	public boolean isTargetedToPackage() {
		return intent != null && !(intent.getPackage() != null && intent.getComponent() != null);
	}

	/* AOSP: getCachedInfo().isImmutable(), the record's FLAG_IMMUTABLE */
	public boolean isImmutable() {
		return key != null && (key.flags & FLAG_IMMUTABLE) != 0;
	}

	/** @hide AOSP asks the system server for it, ATL holds it */
	public Intent getIntent() {
		return intent;
	}

	public IntentSender getIntentSender() {
		return new IntentSender(this);
	}

	/* AOSP PendingIntent.send(Context, int, Intent): the system fills the extras of the given intent into the
	 * stored one (Intent.fillIn() always merges extras) */
	public void send(Context context, int code, Intent intent) throws CanceledException {
		send(context, code, intent, null, null, null, null);
	}

	/* AOSP OnFinished: called by the system once the send is done (FinishedDispatcher, on the handler if given) */
	public interface OnFinished {
		void onSendFinished(PendingIntent pendingIntent, Intent intent, int resultCode, String resultData, Bundle resultExtras);
	}

	public void send(int code, OnFinished onFinished, android.os.Handler handler) throws CanceledException {
		send(null, code, null, onFinished, handler, null, null);
	}

	public void send(Context context, int code, Intent intent, OnFinished onFinished, android.os.Handler handler) throws CanceledException {
		send(context, code, intent, onFinished, handler, null, null);
	}

	public void send(Context context, int code, Intent intent, OnFinished onFinished, android.os.Handler handler, String requiredPermission) throws CanceledException {
		send(context, code, intent, onFinished, handler, requiredPermission, null);
	}

	/* AOSP: the system's PendingIntentRecord.sendInner() fills the intent in and starts it; afterwards it calls the
	 * finished receiver: for an activity or service with result code 0, for a broadcast (sent ordered with the
	 * code as initial result) with the final result, here the initial code as ATL's broadcasts are not ordered.
	 * ATL grants every permission, so requiredPermission does not filter. */
	public void send(Context context, int code, Intent intent, final OnFinished onFinished, android.os.Handler handler, String requiredPermission, Bundle options) throws CanceledException {
		if (remote != null) {
			sendRemote(code, intent);
			if (onFinished != null) {
				Runnable r = () -> onFinished.onSendFinished(this, new Intent(), code, null, null);
				if (handler == null)
					r.run();
				else
					handler.post(r);
			}
			return;
		}
		Intent filled = this.intent;
		if (intent != null) {
			filled = new Intent(this.intent);
			filled.putExtras(intent);
		}
		dispatch(filled, code);
		if (onFinished != null) {
			final Intent finalIntent = new Intent(filled);
			final int resultCode = type == 2 ? code : 0;
			Runnable r = new Runnable() {
				@Override
				public void run() {
					onFinished.onSendFinished(PendingIntent.this, finalIntent, resultCode, null, null);
				}
			};
			if (handler == null)
				r.run();
			else
				handler.post(r);
		}
	}

	/* AOSP PendingIntent.send(int): send(null, code, null, null, null, null) */
	public void send(int code) throws CanceledException {
		send(null, code, null, null, null, null, null);
	}

	public void send() {
		try {
			if (remote != null)
				sendRemote(0, null);
			else
				dispatch(intent, 0);
		} catch (CanceledException e) {
			/* send() of the PendingIntent of an activity that is gone: AOSP throws the CanceledException
			 * only from the variants that declare it */
		}
	}

	public void send(Bundle options) throws CanceledException {
		send();
	}

	/** @hide AOSP: Activity.createPendingResult(); the PendingIntent delivers a result to the activity */
	static PendingIntent getActivityResult(Activity activity, int requestCode, Intent data) {
		PendingIntent pi = new PendingIntent(requestCode, data, 3);
		pi.resultActivity = activity;
		return pi;
	}

	/* AOSP PendingIntentRecord.sendInner(): a canceled PendingIntent is not sent; FLAG_ONE_SHOT
	 * cancels it with the first send */
	private void dispatch(Intent intent, int resultCode) throws CanceledException {
		if (key != null) {
			synchronized (sRecords) {
				if (canceled)
					throw new CanceledException();
				if ((key.flags & FLAG_ONE_SHOT) != 0)
					cancelLocked();
			}
		}
		if (type == 3) {
			resultActivity.deliverPendingResult(requestCode, resultCode, intent);
			return;
		}
		Context context = ATLLoadedApp.getPrimaryApplication().getApplication();
		if (type == 0) { // type Activity
			context.startActivity(intent);
		} else if (type == 1) { // type Service
			context.startService(intent);
		} else if (type == 2) { // type Broadcast: AOSP PendingIntentRecord sends it ordered with the code as initial result
			context.sendBroadcastWithResultCode(intent, resultCode);
		}
	}

	public static PendingIntent getActivity(Context context, int requestCode, Intent intent, int flags) {
		return getIntentSender(0, requestCode, intent, flags);
	}

	/* AOSP: the options are kept by the system for the activity start; ATL starts without them */
	public static PendingIntent getActivity(Context context, int requestCode, Intent intent, int flags, Bundle options) {
		return getActivity(context, requestCode, intent, flags);
	}

	public static PendingIntent getActivities(Context context, int requestCode, Intent[] intents, int flags) {
		return getActivities(context, requestCode, intents, flags, null);
	}

	public static PendingIntent getService(Context context, int requestCode, Intent intent, int flags) {
		return getIntentSender(1, requestCode, intent, flags);
	}

	public static PendingIntent getActivities(Context context, int requestCode, Intent[] intents, int flags, Bundle options) {
		return getIntentSender(0, requestCode, intents[0], flags);
	}

	public String toString() {
		return "PendingIntent [requestCode=" + requestCode + ", intent=" + intent + ", type="
		     + new String[] {"activity", "service", "broadcast"}[type] + "]";
	}

	/* AOSP PendingIntentController.cancelIntentSender(): the PendingIntent is canceled and
	 * forgotten, a later get*() with the same arguments makes a new one */
	public void cancel() {
		synchronized (sRecords) {
			cancelLocked();
		}
	}

	private void cancelLocked() {
		canceled = true;
		if (key != null) {
			WeakReference<PendingIntent> ref = sRecords.get(key);
			if (ref != null && ref.get() == this)
				sRecords.remove(key);
		}
	}

	public static class CanceledException extends android.util.AndroidException {
		public CanceledException() {
		}

		public CanceledException(String name) {
			super(name);
		}

		public CanceledException(Exception cause) {
			super(cause);
		}
	}

	/* AOSP: deprecated name of getCreatorPackage() */
	@Deprecated
	public String getTargetPackage() {
		return getCreatorPackage();
	}

	public String getCreatorPackage() {
		String other = remote instanceof android.os.BinderProxy ? android.atl.ATLBinderConnection.appOf((android.os.BinderProxy)remote) : null;
		if (other != null)
			return other;
		return ATLLoadedApp.getPrimaryApplication().pkg.packageName;
	}

	public int getCreatorUid() {
		if (remote != null && android.atl.ATLPartner.is(getCreatorPackage()))
			return android.atl.ATLPartner.uidOf(getCreatorPackage());
		return ATLLoadedApp.getPrimaryApplication().pkg.applicationInfo.uid;
	}

	/* AOSP writes the binder of the system's PendingIntentRecord, so that every PendingIntent read back is the
	 * same one. ATL has no system server; the binder written here is a token of this very object. Another process that
	 * reads it has this one send the PendingIntent. */
	private static class Token extends Binder {
		final PendingIntent target;

		Token(PendingIntent target) {
			this.target = target;
		}

		@Override
		protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws android.os.RemoteException {
			if (code == TYPE) {
				reply.writeInt(target.type);
				return true;
			}
			/* in the name of this app, whoever sends it */
			final String sender = android.atl.ATLBinderConnection.getCallingApp();
			final long identity = clearCallingIdentity();
			try {
				if (code == SEND) {
					int resultCode = data.readInt();
					Intent fillIn = readFillIn(data);
					int sent = 1;
					try {
						target.send(null, resultCode, target.isImmutable() ? null : fillIn);
					} catch (CanceledException e) {
						sent = 0;
					}
					reply.writeInt(sent);
					return true;
				}
				if (code == START_ACTIVITY) {
					Intent fillIn = readFillIn(data);
					Intent intent = target.filled(fillIn, data.readInt(), data.readInt());
					synchronized (sRecords) {
						if (target.canceled || target.type != 0 || target.prompt != null)
							throw new IllegalStateException("not an activity, or canceled");
					}
					android.atl.ATLProcess.startPending(intent, data, sender);
					return true;
				}
			} finally {
				restoreCallingIdentity(identity);
			}
			return super.onTransact(code, data, reply, flags);
		}

		private static Intent readFillIn(Parcel data) {
			if (data.readInt() == 0)
				return null;
			Intent fillIn = Intent.CREATOR.createFromParcel(data);
			fillIn.setExtrasClassLoader(ATLLoadedApp.getPrimaryApplication().class_loader);
			return fillIn;
		}
	}

	private Token token;

	private synchronized Token getToken() {
		if (token == null)
			token = new Token(this);
		return token;
	}

	@Override
	public void writeToParcel(Parcel out, int flags) {
		out.writeStrongBinder(toBinder(this));
	}

	private static PendingIntent fromBinder(IBinder b) {
		return b instanceof Token ? ((Token)b).target : b != null ? ofOther(b) : null;
	}

	private static IBinder toBinder(PendingIntent sender) {
		return sender == null ? null : sender.remote != null ? sender.remote : sender.getToken();
	}

	/* AOSP: equal when they stand for the same record */
	@Override
	public boolean equals(Object other) {
		return this == other || (remote != null && other instanceof PendingIntent && remote.equals(((PendingIntent)other).remote));
	}

	@Override
	public int hashCode() {
		return remote != null ? remote.hashCode() : System.identityHashCode(this);
	}

	public static final Parcelable.Creator<PendingIntent> CREATOR = new Parcelable.Creator<PendingIntent>() {
		public PendingIntent createFromParcel(Parcel in) {
			return fromBinder(in.readStrongBinder());
		}

		public PendingIntent[] newArray(int size) {
			return new PendingIntent[size];
		}
	};

	/**
	 * Convenience function for writing either a PendingIntent or null pointer to
	 * a Parcel.  You must use this with {@link #readPendingIntentOrNullFromParcel}
	 * for later reading it.
	 */
	public static void writePendingIntentOrNullToParcel(PendingIntent sender, Parcel out) {
		out.writeStrongBinder(toBinder(sender));
	}

	/**
	 * Convenience function for reading either a PendingIntent or null pointer from
	 * a Parcel.  You must have previously written the PendingIntent with
	 * {@link #writePendingIntentOrNullToParcel}.
	 */
	public static PendingIntent readPendingIntentOrNullFromParcel(Parcel in) {
		return fromBinder(in.readStrongBinder());
	}

	public static PendingIntent getForegroundService(Context context, int requestCode, Intent intent, int flags) {
		return getService(context, requestCode, intent, flags);
	}
}
