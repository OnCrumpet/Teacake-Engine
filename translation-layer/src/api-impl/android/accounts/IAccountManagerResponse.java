package android.accounts;

import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

/* AOSP IAccountManagerResponse.aidl as the Java interface aidl generates. The accounts of Google's services, which have a
 * process of their own, are answered from there (ATLAccounts) */
public interface IAccountManagerResponse extends android.os.IInterface {
	public static abstract class Stub extends android.os.Binder implements IAccountManagerResponse {
		private static final String DESCRIPTOR = "android.accounts.IAccountManagerResponse";

		public Stub() {
			attachInterface(this, DESCRIPTOR);
		}

		public static IAccountManagerResponse asInterface(IBinder obj) {
			if (obj == null)
				return null;
			android.os.IInterface local = obj.queryLocalInterface(DESCRIPTOR);
			return local instanceof IAccountManagerResponse ? (IAccountManagerResponse)local : new Proxy(obj);
		}

		@Override
		protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
			switch (code) {
				case IBinder.FIRST_CALL_TRANSACTION:
					data.enforceInterface(DESCRIPTOR);
					onResult(data.readTypedObject(Bundle.CREATOR));
					return true;
				case IBinder.FIRST_CALL_TRANSACTION + 1:
					data.enforceInterface(DESCRIPTOR);
					onError(data.readInt(), data.readString());
					return true;
			}
			return super.onTransact(code, data, reply, flags);
		}

		private static final class Proxy implements IAccountManagerResponse {
			private final IBinder mRemote;

			Proxy(IBinder remote) {
				mRemote = remote;
			}

			@Override
			public IBinder asBinder() {
				return mRemote;
			}

			@Override
			public void onResult(Bundle value) throws RemoteException {
				Parcel data = Parcel.obtain();
				data.writeInterfaceToken(DESCRIPTOR);
				data.writeTypedObject(value, 0);
				mRemote.transact(IBinder.FIRST_CALL_TRANSACTION, data, null, IBinder.FLAG_ONEWAY);
				data.recycle();
			}

			@Override
			public void onError(int errorCode, String errorMessage) throws RemoteException {
				Parcel data = Parcel.obtain();
				data.writeInterfaceToken(DESCRIPTOR);
				data.writeInt(errorCode);
				data.writeString(errorMessage);
				mRemote.transact(IBinder.FIRST_CALL_TRANSACTION + 1, data, null, IBinder.FLAG_ONEWAY);
				data.recycle();
			}
		}

		@Override
		public IBinder asBinder() {
			return this;
		}
	}

	void onResult(Bundle value) throws RemoteException;
	void onError(int errorCode, String errorMessage) throws RemoteException;
}
