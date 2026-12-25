package android.service.media;

import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.ResultReceiver;

/* AOSP IMediaBrowserService.aidl as the Java interface aidl generates, without the Proxy and onTransact():
 * the service runs in the app's process, so Stub.asInterface() returns the implementation itself */
public interface IMediaBrowserService extends android.os.IInterface {
	public static abstract class Stub extends android.os.Binder implements IMediaBrowserService {
		private static final String DESCRIPTOR = "android.service.media.IMediaBrowserService";

		public Stub() {
			attachInterface(this, DESCRIPTOR);
		}

		public static IMediaBrowserService asInterface(IBinder obj) {
			if (obj == null)
				return null;
			IMediaBrowserService service = (IMediaBrowserService)obj.queryLocalInterface(DESCRIPTOR);
			/* a binder of another kind (Pocket Casts' service has a plain Binder when it has no session for the
			 * caller): on Android the calls go to it as transactions it does not know, and nothing happens */
			return service != null ? service : new Nothing();
		}

		@Override
		public IBinder asBinder() {
			return this;
		}

		private static final class Nothing extends Stub {
			@Override
			public void connect(String pkg, Bundle rootHints, IMediaBrowserServiceCallbacks callbacks) {}
			@Override
			public void disconnect(IMediaBrowserServiceCallbacks callbacks) {}
			@Override
			public void addSubscriptionDeprecated(String uri, IMediaBrowserServiceCallbacks callbacks) {}
			@Override
			public void removeSubscriptionDeprecated(String uri, IMediaBrowserServiceCallbacks callbacks) {}
			@Override
			public void getMediaItem(String uri, ResultReceiver cb, IMediaBrowserServiceCallbacks callbacks) {}
			@Override
			public void addSubscription(String uri, IBinder token, Bundle options, IMediaBrowserServiceCallbacks callbacks) {}
			@Override
			public void removeSubscription(String uri, IBinder token, IMediaBrowserServiceCallbacks callbacks) {}
		}
	}

	void connect(String pkg, Bundle rootHints, IMediaBrowserServiceCallbacks callbacks) throws RemoteException;
	void disconnect(IMediaBrowserServiceCallbacks callbacks) throws RemoteException;
	void addSubscriptionDeprecated(String uri, IMediaBrowserServiceCallbacks callbacks) throws RemoteException;
	void removeSubscriptionDeprecated(String uri, IMediaBrowserServiceCallbacks callbacks) throws RemoteException;
	void getMediaItem(String uri, ResultReceiver cb, IMediaBrowserServiceCallbacks callbacks) throws RemoteException;
	void addSubscription(String uri, IBinder token, Bundle options, IMediaBrowserServiceCallbacks callbacks) throws RemoteException;
	void removeSubscription(String uri, IBinder token, IMediaBrowserServiceCallbacks callbacks) throws RemoteException;
}
