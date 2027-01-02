package android.content.pm;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

/** @hide as made from AOSP's IPackageDataObserver.aidl */
public interface IPackageDataObserver extends IInterface {
	void onRemoveCompleted(String packageName, boolean succeeded) throws RemoteException;

	public static abstract class Stub extends Binder implements IPackageDataObserver {
		private static final String DESCRIPTOR = "android.content.pm.IPackageDataObserver";
		static final int TRANSACTION_onRemoveCompleted = IBinder.FIRST_CALL_TRANSACTION + 0;

		public Stub() {
			attachInterface(this, DESCRIPTOR);
		}

		public static IPackageDataObserver asInterface(IBinder obj) {
			if (obj == null)
				return null;
			IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
			return iin instanceof IPackageDataObserver ? (IPackageDataObserver)iin : new Proxy(obj);
		}

		@Override
		public IBinder asBinder() {
			return this;
		}

		@Override
		public boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
			switch (code) {
				case INTERFACE_TRANSACTION:
					reply.writeString(DESCRIPTOR);
					return true;
				case TRANSACTION_onRemoveCompleted:
					data.enforceInterface(DESCRIPTOR);
					onRemoveCompleted(data.readString(), data.readInt() != 0);
					return true;
				default:
					return super.onTransact(code, data, reply, flags);
			}
		}

		private static final class Proxy implements IPackageDataObserver {
			private final IBinder remote;

			Proxy(IBinder remote) {
				this.remote = remote;
			}

			@Override
			public IBinder asBinder() {
				return remote;
			}

			@Override
			public void onRemoveCompleted(String packageName, boolean succeeded) throws RemoteException {
				Parcel data = Parcel.obtain();
				try {
					data.writeInterfaceToken(DESCRIPTOR);
					data.writeString(packageName);
					data.writeInt(succeeded ? 1 : 0);
					remote.transact(TRANSACTION_onRemoveCompleted, data, null, IBinder.FLAG_ONEWAY);
				} finally {
					data.recycle();
				}
			}
		}
	}
}
