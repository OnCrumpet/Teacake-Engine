/* //device/java/android/android/app/IActivityPendingResult.aidl
**
** Copyright 2007, The Android Open Source Project
**
** Licensed under the Apache License, Version 2.0 (the "License");
** you may not use this file except in compliance with the License.
** You may obtain a copy of the License at
**
**     http://www.apache.org/licenses/LICENSE-2.0
**
** Unless required by applicable law or agreed to in writing, software
** distributed under the License is distributed on an "AS IS" BASIS,
** WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
** See the License for the specific language governing permissions and
** limitations under the License.
*/

package android.os;

/**
 * @hide
 */
interface IMessenger extends IInterface {
	void send(Message msg) throws RemoteException;

	/* as the AIDL compiler generates it for AOSP's IMessenger.aidl (oneway) */
	abstract class Stub extends Binder implements IMessenger {
		private static final String DESCRIPTOR = "android.os.IMessenger";
		static final int TRANSACTION_send = IBinder.FIRST_CALL_TRANSACTION + 0;

		public Stub() {
			attachInterface(this, DESCRIPTOR);
		}

		public static IMessenger asInterface(IBinder obj) {
			if (obj == null)
				return null;
			IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
			if (iin instanceof IMessenger)
				return (IMessenger)iin;
			return new Proxy(obj);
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
				case TRANSACTION_send:
					data.enforceInterface(DESCRIPTOR);
					send(data.readInt() != 0 ? Message.CREATOR.createFromParcel(data) : null);
					return true;
				default:
					return super.onTransact(code, data, reply, flags);
			}
		}

		private static class Proxy implements IMessenger {
			private final IBinder mRemote;

			Proxy(IBinder remote) {
				mRemote = remote;
			}

			@Override
			public IBinder asBinder() {
				return mRemote;
			}

			@Override
			public void send(Message msg) throws RemoteException {
				Parcel data = Parcel.obtain();
				try {
					data.writeInterfaceToken(DESCRIPTOR);
					if (msg != null) {
						data.writeInt(1);
						msg.writeToParcel(data, 0);
					} else {
						data.writeInt(0);
					}
					mRemote.transact(TRANSACTION_send, data, null, IBinder.FLAG_ONEWAY);
				} finally {
					data.recycle();
				}
			}
		}
	}
}
