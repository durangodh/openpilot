/*
 * This file is auto-generated.  DO NOT MODIFY.
 * Using: /tmp/claude-0/sdk/bt35/android-15/aidl --lang=java --structured --stability=vintf --min_sdk_version=30 -I src -o gen --version=1 --hash=5904a53ea55472ca9b45b731cb148c65d1090ba5 src/android/hardware/camera/provider/ConcurrentCameraIdCombination.aidl src/android/hardware/camera/provider/ICameraProviderCallback.aidl src/android/hardware/camera/provider/CameraIdAndStreamCombination.aidl src/android/hardware/camera/provider/ICameraProvider.aidl
 */
package android.hardware.camera.provider;
public interface ICameraProvider extends android.os.IInterface
{
  /**
   * The version of this interface that the caller is built against.
   * This might be different from what {@link #getInterfaceVersion()
   * getInterfaceVersion} returns as that is the version of the interface
   * that the remote object is implementing.
   */
  public static final int VERSION = 1;
  public static final String HASH = "5904a53ea55472ca9b45b731cb148c65d1090ba5";
  /** Default implementation for ICameraProvider. */
  public static class Default implements android.hardware.camera.provider.ICameraProvider
  {
    @Override public void setCallback(android.hardware.camera.provider.ICameraProviderCallback callback) throws android.os.RemoteException
    {
    }
    @Override public android.hardware.camera.common.VendorTagSection[] getVendorTags() throws android.os.RemoteException
    {
      return null;
    }
    @Override public java.lang.String[] getCameraIdList() throws android.os.RemoteException
    {
      return null;
    }
    @Override public android.hardware.camera.device.ICameraDevice getCameraDeviceInterface(java.lang.String cameraDeviceName) throws android.os.RemoteException
    {
      return null;
    }
    @Override public void notifyDeviceStateChange(long deviceState) throws android.os.RemoteException
    {
    }
    @Override public android.hardware.camera.provider.ConcurrentCameraIdCombination[] getConcurrentCameraIds() throws android.os.RemoteException
    {
      return null;
    }
    @Override public boolean isConcurrentStreamCombinationSupported(android.hardware.camera.provider.CameraIdAndStreamCombination[] configs) throws android.os.RemoteException
    {
      return false;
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
  public static abstract class Stub extends android.os.Binder implements android.hardware.camera.provider.ICameraProvider
  {
    /** Construct the stub at attach it to the interface. */
    @SuppressWarnings("this-escape")
    public Stub()
    {
      s20cam.hal.Hidden.markVintfStability(this);
      this.attachInterface(this, DESCRIPTOR);
    }
    /**
     * Cast an IBinder object into an android.hardware.camera.provider.ICameraProvider interface,
     * generating a proxy if needed.
     */
    public static android.hardware.camera.provider.ICameraProvider asInterface(android.os.IBinder obj)
    {
      if ((obj==null)) {
        return null;
      }
      android.os.IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
      if (((iin!=null)&&(iin instanceof android.hardware.camera.provider.ICameraProvider))) {
        return ((android.hardware.camera.provider.ICameraProvider)iin);
      }
      return new android.hardware.camera.provider.ICameraProvider.Stub.Proxy(obj);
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
        case TRANSACTION_setCallback:
        {
          android.hardware.camera.provider.ICameraProviderCallback _arg0;
          _arg0 = android.hardware.camera.provider.ICameraProviderCallback.Stub.asInterface(data.readStrongBinder());
          this.setCallback(_arg0);
          reply.writeNoException();
          break;
        }
        case TRANSACTION_getVendorTags:
        {
          android.hardware.camera.common.VendorTagSection[] _result = this.getVendorTags();
          reply.writeNoException();
          reply.writeTypedArray(_result, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
          break;
        }
        case TRANSACTION_getCameraIdList:
        {
          java.lang.String[] _result = this.getCameraIdList();
          reply.writeNoException();
          reply.writeStringArray(_result);
          break;
        }
        case TRANSACTION_getCameraDeviceInterface:
        {
          java.lang.String _arg0;
          _arg0 = data.readString();
          android.hardware.camera.device.ICameraDevice _result = this.getCameraDeviceInterface(_arg0);
          reply.writeNoException();
          reply.writeStrongInterface(_result);
          break;
        }
        case TRANSACTION_notifyDeviceStateChange:
        {
          long _arg0;
          _arg0 = data.readLong();
          this.notifyDeviceStateChange(_arg0);
          reply.writeNoException();
          break;
        }
        case TRANSACTION_getConcurrentCameraIds:
        {
          android.hardware.camera.provider.ConcurrentCameraIdCombination[] _result = this.getConcurrentCameraIds();
          reply.writeNoException();
          reply.writeTypedArray(_result, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
          break;
        }
        case TRANSACTION_isConcurrentStreamCombinationSupported:
        {
          android.hardware.camera.provider.CameraIdAndStreamCombination[] _arg0;
          _arg0 = data.createTypedArray(android.hardware.camera.provider.CameraIdAndStreamCombination.CREATOR);
          boolean _result = this.isConcurrentStreamCombinationSupported(_arg0);
          reply.writeNoException();
          reply.writeBoolean(_result);
          break;
        }
        default:
        {
          return super.onTransact(code, data, reply, flags);
        }
      }
      return true;
    }
    private static class Proxy implements android.hardware.camera.provider.ICameraProvider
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
      @Override public void setCallback(android.hardware.camera.provider.ICameraProviderCallback callback) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeStrongInterface(callback);
          boolean _status = mRemote.transact(Stub.TRANSACTION_setCallback, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method setCallback is unimplemented.");
          }
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      @Override public android.hardware.camera.common.VendorTagSection[] getVendorTags() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        android.hardware.camera.common.VendorTagSection[] _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_getVendorTags, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method getVendorTags is unimplemented.");
          }
          _reply.readException();
          _result = _reply.createTypedArray(android.hardware.camera.common.VendorTagSection.CREATOR);
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public java.lang.String[] getCameraIdList() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        java.lang.String[] _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_getCameraIdList, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method getCameraIdList is unimplemented.");
          }
          _reply.readException();
          _result = _reply.createStringArray();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public android.hardware.camera.device.ICameraDevice getCameraDeviceInterface(java.lang.String cameraDeviceName) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        android.hardware.camera.device.ICameraDevice _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeString(cameraDeviceName);
          boolean _status = mRemote.transact(Stub.TRANSACTION_getCameraDeviceInterface, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method getCameraDeviceInterface is unimplemented.");
          }
          _reply.readException();
          _result = android.hardware.camera.device.ICameraDevice.Stub.asInterface(_reply.readStrongBinder());
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public void notifyDeviceStateChange(long deviceState) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeLong(deviceState);
          boolean _status = mRemote.transact(Stub.TRANSACTION_notifyDeviceStateChange, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method notifyDeviceStateChange is unimplemented.");
          }
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      @Override public android.hardware.camera.provider.ConcurrentCameraIdCombination[] getConcurrentCameraIds() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        android.hardware.camera.provider.ConcurrentCameraIdCombination[] _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_getConcurrentCameraIds, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method getConcurrentCameraIds is unimplemented.");
          }
          _reply.readException();
          _result = _reply.createTypedArray(android.hardware.camera.provider.ConcurrentCameraIdCombination.CREATOR);
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public boolean isConcurrentStreamCombinationSupported(android.hardware.camera.provider.CameraIdAndStreamCombination[] configs) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        boolean _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeTypedArray(configs, 0);
          boolean _status = mRemote.transact(Stub.TRANSACTION_isConcurrentStreamCombinationSupported, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method isConcurrentStreamCombinationSupported is unimplemented.");
          }
          _reply.readException();
          _result = _reply.readBoolean();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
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
    static final int TRANSACTION_setCallback = (android.os.IBinder.FIRST_CALL_TRANSACTION + 0);
    static final int TRANSACTION_getVendorTags = (android.os.IBinder.FIRST_CALL_TRANSACTION + 1);
    static final int TRANSACTION_getCameraIdList = (android.os.IBinder.FIRST_CALL_TRANSACTION + 2);
    static final int TRANSACTION_getCameraDeviceInterface = (android.os.IBinder.FIRST_CALL_TRANSACTION + 3);
    static final int TRANSACTION_notifyDeviceStateChange = (android.os.IBinder.FIRST_CALL_TRANSACTION + 4);
    static final int TRANSACTION_getConcurrentCameraIds = (android.os.IBinder.FIRST_CALL_TRANSACTION + 5);
    static final int TRANSACTION_isConcurrentStreamCombinationSupported = (android.os.IBinder.FIRST_CALL_TRANSACTION + 6);
    static final int TRANSACTION_getInterfaceVersion = (android.os.IBinder.FIRST_CALL_TRANSACTION + 16777214);
    static final int TRANSACTION_getInterfaceHash = (android.os.IBinder.FIRST_CALL_TRANSACTION + 16777213);
  }
  /** @hide */
  public static final java.lang.String DESCRIPTOR = "android$hardware$camera$provider$ICameraProvider".replace('$', '.');
  public static final long DEVICE_STATE_NORMAL = 0L;
  public static final long DEVICE_STATE_BACK_COVERED = 1L;
  public static final long DEVICE_STATE_FRONT_COVERED = 2L;
  public static final long DEVICE_STATE_FOLDED = 4L;
  public void setCallback(android.hardware.camera.provider.ICameraProviderCallback callback) throws android.os.RemoteException;
  public android.hardware.camera.common.VendorTagSection[] getVendorTags() throws android.os.RemoteException;
  public java.lang.String[] getCameraIdList() throws android.os.RemoteException;
  public android.hardware.camera.device.ICameraDevice getCameraDeviceInterface(java.lang.String cameraDeviceName) throws android.os.RemoteException;
  public void notifyDeviceStateChange(long deviceState) throws android.os.RemoteException;
  public android.hardware.camera.provider.ConcurrentCameraIdCombination[] getConcurrentCameraIds() throws android.os.RemoteException;
  public boolean isConcurrentStreamCombinationSupported(android.hardware.camera.provider.CameraIdAndStreamCombination[] configs) throws android.os.RemoteException;
  public int getInterfaceVersion() throws android.os.RemoteException;
  public String getInterfaceHash() throws android.os.RemoteException;
}
