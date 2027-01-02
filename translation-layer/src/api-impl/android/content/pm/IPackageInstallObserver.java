package android.content.pm;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

/** @hide as made from AOSP's IPackageInstallObserver.aidl */
public interface IPackageInstallObserver extends IInterface {
	void packageInstalled(String packageName, int returnCode) throws RemoteException;

	public static abstract class Stub extends Binder implements IPackageInstallObserver {
		private static final String DESCRIPTOR = "android.content.pm.IPackageInstallObserver";
		static final int TRANSACTION_packageInstalled = IBinder.FIRST_CALL_TRANSACTION + 0;

		public Stub() {
			attachInterface(this, DESCRIPTOR);
		}

		public static IPackageInstallObserver asInterface(IBinder obj) {
			if (obj == null)
				return null;
			IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
			return iin instanceof IPackageInstallObserver ? (IPackageInstallObserver)iin : new Proxy(obj);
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
				case TRANSACTION_packageInstalled:
					data.enforceInterface(DESCRIPTOR);
					packageInstalled(data.readString(), data.readInt());
					return true;
				default:
					return super.onTransact(code, data, reply, flags);
			}
		}

		private static final class Proxy implements IPackageInstallObserver {
			private final IBinder remote;

			Proxy(IBinder remote) {
				this.remote = remote;
			}

			@Override
			public IBinder asBinder() {
				return remote;
			}

			@Override
			public void packageInstalled(String packageName, int returnCode) throws RemoteException {
				Parcel data = Parcel.obtain();
				try {
					data.writeInterfaceToken(DESCRIPTOR);
					data.writeString(packageName);
					data.writeInt(returnCode);
					remote.transact(TRANSACTION_packageInstalled, data, null, IBinder.FLAG_ONEWAY);
				} finally {
					data.recycle();
				}
			}
		}
	}
}
