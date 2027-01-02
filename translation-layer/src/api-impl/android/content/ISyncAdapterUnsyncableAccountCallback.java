/* made from AOSP's ISyncAdapterUnsyncableAccountCallback.aidl with the aidl of build-tools 36 */
package android.content;
public interface ISyncAdapterUnsyncableAccountCallback extends android.os.IInterface
{
  /** Default implementation for ISyncAdapterUnsyncableAccountCallback. */
  public static class Default implements android.content.ISyncAdapterUnsyncableAccountCallback
  {
    @Override public void onUnsyncableAccountDone(boolean isReady) throws android.os.RemoteException
    {
    }
    @Override
    public android.os.IBinder asBinder() {
      return null;
    }
  }
  /** Local-side IPC implementation stub class. */
  public static abstract class Stub extends android.os.Binder implements android.content.ISyncAdapterUnsyncableAccountCallback
  {
    /** Construct the stub and attach it to the interface. */
    @SuppressWarnings("this-escape")
    public Stub()
    {
      this.attachInterface(this, DESCRIPTOR);
    }
    /**
     * Cast an IBinder object into an android.content.ISyncAdapterUnsyncableAccountCallback interface,
     * generating a proxy if needed.
     */
    public static android.content.ISyncAdapterUnsyncableAccountCallback asInterface(android.os.IBinder obj)
    {
      if ((obj==null)) {
        return null;
      }
      android.os.IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
      if (((iin!=null)&&(iin instanceof android.content.ISyncAdapterUnsyncableAccountCallback))) {
        return ((android.content.ISyncAdapterUnsyncableAccountCallback)iin);
      }
      return new android.content.ISyncAdapterUnsyncableAccountCallback.Stub.Proxy(obj);
    }
    @Override public android.os.IBinder asBinder()
    {
      return this;
    }
    @Override public boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags) throws android.os.RemoteException
    {
      java.lang.String descriptor = DESCRIPTOR;
      if (code >= android.os.IBinder.FIRST_CALL_TRANSACTION && code <= android.os.IBinder.LAST_CALL_TRANSACTION) {
        data.enforceInterface(descriptor);
      }
      if (code == INTERFACE_TRANSACTION) {
        reply.writeString(descriptor);
        return true;
      }
      switch (code)
      {
        case TRANSACTION_onUnsyncableAccountDone:
        {
          boolean _arg0;
          _arg0 = (0!=data.readInt());
          this.onUnsyncableAccountDone(_arg0);
          break;
        }
        default:
        {
          return super.onTransact(code, data, reply, flags);
        }
      }
      return true;
    }
    private static class Proxy implements android.content.ISyncAdapterUnsyncableAccountCallback
    {
      private android.os.IBinder mRemote;
      Proxy(android.os.IBinder remote)
      {
        mRemote = remote;
      }
      @Override public android.os.IBinder asBinder()
      {
        return mRemote;
      }
      public java.lang.String getInterfaceDescriptor()
      {
        return DESCRIPTOR;
      }
      @Override public void onUnsyncableAccountDone(boolean isReady) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(((isReady)?(1):(0)));
          boolean _status = mRemote.transact(Stub.TRANSACTION_onUnsyncableAccountDone, _data, null, android.os.IBinder.FLAG_ONEWAY);
        }
        finally {
          _data.recycle();
        }
      }
    }
    /** @hide */
    public static final java.lang.String DESCRIPTOR = "android.content.ISyncAdapterUnsyncableAccountCallback";
    static final int TRANSACTION_onUnsyncableAccountDone = (android.os.IBinder.FIRST_CALL_TRANSACTION + 0);
  }
  public void onUnsyncableAccountDone(boolean isReady) throws android.os.RemoteException;
}
