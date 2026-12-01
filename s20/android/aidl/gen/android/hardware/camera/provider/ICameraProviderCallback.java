/*
 * This file is auto-generated.  DO NOT MODIFY.
 * Using: /tmp/claude-0/sdk/bt35/android-15/aidl --lang=java --structured --stability=vintf --min_sdk_version=30 -I src -o gen --version=1 --hash=5904a53ea55472ca9b45b731cb148c65d1090ba5 src/android/hardware/camera/provider/ConcurrentCameraIdCombination.aidl src/android/hardware/camera/provider/ICameraProviderCallback.aidl src/android/hardware/camera/provider/CameraIdAndStreamCombination.aidl src/android/hardware/camera/provider/ICameraProvider.aidl
 */
package android.hardware.camera.provider;
public interface ICameraProviderCallback extends android.os.IInterface
{
  /**
   * The version of this interface that the caller is built against.
   * This might be different from what {@link #getInterfaceVersion()
   * getInterfaceVersion} returns as that is the version of the interface
   * that the remote object is implementing.
   */
  public static final int VERSION = 1;
  public static final String HASH = "5904a53ea55472ca9b45b731cb148c65d1090ba5";
  /** Default implementation for ICameraProviderCallback. */
  public static class Default implements android.hardware.camera.provider.ICameraProviderCallback
  {
    @Override public void cameraDeviceStatusChange(java.lang.String cameraDeviceName, int newStatus) throws android.os.RemoteException
    {
    }
    @Override public void torchModeStatusChange(java.lang.String cameraDeviceName, int newStatus) throws android.os.RemoteException
    {
    }
    @Override public void physicalCameraDeviceStatusChange(java.lang.String cameraDeviceName, java.lang.String physicalCameraDeviceName, int newStatus) throws android.os.RemoteException
    {
    }
    @Override
    public int getInterfaceVersion() {
      return 0;
    }
    @Override
    public String getInterfaceHash() {
      return "";
    }
    @Override
    public android.os.IBinder asBinder() {
      return null;
    }
  }
  /** Local-side IPC implementation stub class. */
  public static abstract class Stub extends android.os.Binder implements android.hardware.camera.provider.ICameraProviderCallback
  {
    /** Construct the stub at attach it to the interface. */
    @SuppressWarnings("this-escape")
    public Stub()
    {
      s20cam.hal.Hidden.markVintfStability(this);
      this.attachInterface(this, DESCRIPTOR);
    }
    /**
     * Cast an IBinder object into an android.hardware.camera.provider.ICameraProviderCallback interface,
     * generating a proxy if needed.
     */
    public static android.hardware.camera.provider.ICameraProviderCallback asInterface(android.os.IBinder obj)
    {
      if ((obj==null)) {
        return null;
      }
      android.os.IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
      if (((iin!=null)&&(iin instanceof android.hardware.camera.provider.ICameraProviderCallback))) {
        return ((android.hardware.camera.provider.ICameraProviderCallback)iin);
      }
      return new android.hardware.camera.provider.ICameraProviderCallback.Stub.Proxy(obj);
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
      else if (code == TRANSACTION_getInterfaceVersion) {
        reply.writeNoException();
        reply.writeInt(getInterfaceVersion());
        return true;
      }
      else if (code == TRANSACTION_getInterfaceHash) {
        reply.writeNoException();
        reply.writeString(getInterfaceHash());
        return true;
      }
      switch (code)
      {
        case TRANSACTION_cameraDeviceStatusChange:
        {
          java.lang.String _arg0;
          _arg0 = data.readString();
          int _arg1;
          _arg1 = data.readInt();
          this.cameraDeviceStatusChange(_arg0, _arg1);
          reply.writeNoException();
          break;
        }
        case TRANSACTION_torchModeStatusChange:
        {
          java.lang.String _arg0;
          _arg0 = data.readString();
          int _arg1;
          _arg1 = data.readInt();
          this.torchModeStatusChange(_arg0, _arg1);
          reply.writeNoException();
          break;
        }
        case TRANSACTION_physicalCameraDeviceStatusChange:
        {
          java.lang.String _arg0;
          _arg0 = data.readString();
          java.lang.String _arg1;
          _arg1 = data.readString();
          int _arg2;
          _arg2 = data.readInt();
          this.physicalCameraDeviceStatusChange(_arg0, _arg1, _arg2);
          reply.writeNoException();
          break;
        }
        default:
        {
          return super.onTransact(code, data, reply, flags);
        }
      }
      return true;
    }
    private static class Proxy implements android.hardware.camera.provider.ICameraProviderCallback
    {
      private android.os.IBinder mRemote;
      Proxy(android.os.IBinder remote)
      {
        mRemote = remote;
      }
      private int mCachedVersion = -1;
      private String mCachedHash = "-1";
      @Override public android.os.IBinder asBinder()
      {
        return mRemote;
      }
      public java.lang.String getInterfaceDescriptor()
      {
        return DESCRIPTOR;
      }
      @Override public void cameraDeviceStatusChange(java.lang.String cameraDeviceName, int newStatus) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeString(cameraDeviceName);
          _data.writeInt(newStatus);
          boolean _status = mRemote.transact(Stub.TRANSACTION_cameraDeviceStatusChange, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method cameraDeviceStatusChange is unimplemented.");
          }
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      @Override public void torchModeStatusChange(java.lang.String cameraDeviceName, int newStatus) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeString(cameraDeviceName);
          _data.writeInt(newStatus);
          boolean _status = mRemote.transact(Stub.TRANSACTION_torchModeStatusChange, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method torchModeStatusChange is unimplemented.");
          }
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      @Override public void physicalCameraDeviceStatusChange(java.lang.String cameraDeviceName, java.lang.String physicalCameraDeviceName, int newStatus) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeString(cameraDeviceName);
          _data.writeString(physicalCameraDeviceName);
          _data.writeInt(newStatus);
          boolean _status = mRemote.transact(Stub.TRANSACTION_physicalCameraDeviceStatusChange, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method physicalCameraDeviceStatusChange is unimplemented.");
          }
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      @Override
      public int getInterfaceVersion() throws android.os.RemoteException {
        if (mCachedVersion == -1) {
          android.os.Parcel data = android.os.Parcel.obtain();
          android.os.Parcel reply = android.os.Parcel.obtain();
          try {
            data.writeInterfaceToken(DESCRIPTOR);
            boolean _status = mRemote.transact(Stub.TRANSACTION_getInterfaceVersion, data, reply, 0);
            reply.readException();
            mCachedVersion = reply.readInt();
          } finally {
            reply.recycle();
            data.recycle();
          }
        }
        return mCachedVersion;
      }
      @Override
      public synchronized String getInterfaceHash() throws android.os.RemoteException {
        if ("-1".equals(mCachedHash)) {
          android.os.Parcel data = android.os.Parcel.obtain();
          android.os.Parcel reply = android.os.Parcel.obtain();
          try {
            data.writeInterfaceToken(DESCRIPTOR);
            boolean _status = mRemote.transact(Stub.TRANSACTION_getInterfaceHash, data, reply, 0);
            reply.readException();
            mCachedHash = reply.readString();
          } finally {
            reply.recycle();
            data.recycle();
          }
        }
        return mCachedHash;
      }
    }
    static final int TRANSACTION_cameraDeviceStatusChange = (android.os.IBinder.FIRST_CALL_TRANSACTION + 0);
    static final int TRANSACTION_torchModeStatusChange = (android.os.IBinder.FIRST_CALL_TRANSACTION + 1);
    static final int TRANSACTION_physicalCameraDeviceStatusChange = (android.os.IBinder.FIRST_CALL_TRANSACTION + 2);
    static final int TRANSACTION_getInterfaceVersion = (android.os.IBinder.FIRST_CALL_TRANSACTION + 16777214);
    static final int TRANSACTION_getInterfaceHash = (android.os.IBinder.FIRST_CALL_TRANSACTION + 16777213);
  }
  /** @hide */
  public static final java.lang.String DESCRIPTOR = "android$hardware$camera$provider$ICameraProviderCallback".replace('$', '.');
  public void cameraDeviceStatusChange(java.lang.String cameraDeviceName, int newStatus) throws android.os.RemoteException;
  public void torchModeStatusChange(java.lang.String cameraDeviceName, int newStatus) throws android.os.RemoteException;
  public void physicalCameraDeviceStatusChange(java.lang.String cameraDeviceName, java.lang.String physicalCameraDeviceName, int newStatus) throws android.os.RemoteException;
  public int getInterfaceVersion() throws android.os.RemoteException;
  public String getInterfaceHash() throws android.os.RemoteException;
}
