/*
 * This file is auto-generated.  DO NOT MODIFY.
 * Using: /tmp/claude-0/sdk/bt35/android-15/aidl --lang=java --structured --stability=vintf --min_sdk_version=30 -I src -o gen --version=1 --hash=ef5889d8da1473ff5dfc481b9ce32a3f173ea048 src/android/hardware/camera/device/Stream.aidl src/android/hardware/camera/device/CaptureRequest.aidl src/android/hardware/camera/device/OfflineStream.aidl src/android/hardware/camera/device/BufferRequest.aidl src/android/hardware/camera/device/BufferCache.aidl src/android/hardware/camera/device/ICameraOfflineSession.aidl src/android/hardware/camera/device/CameraBlobId.aidl src/android/hardware/camera/device/StreamRotation.aidl src/android/hardware/camera/device/BufferRequestStatus.aidl src/android/hardware/camera/device/NotifyMsg.aidl src/android/hardware/camera/device/StreamBuffer.aidl src/android/hardware/camera/device/BufferStatus.aidl src/android/hardware/camera/device/ICameraDeviceSession.aidl src/android/hardware/camera/device/StreamConfiguration.aidl src/android/hardware/camera/device/ErrorMsg.aidl src/android/hardware/camera/device/StreamBuffersVal.aidl src/android/hardware/camera/device/CaptureResult.aidl src/android/hardware/camera/device/ICameraInjectionSession.aidl src/android/hardware/camera/device/OfflineRequest.aidl src/android/hardware/camera/device/CameraBlob.aidl src/android/hardware/camera/device/StreamBufferRet.aidl src/android/hardware/camera/device/ShutterMsg.aidl src/android/hardware/camera/device/CameraOfflineSessionInfo.aidl src/android/hardware/camera/device/HalStream.aidl src/android/hardware/camera/device/PhysicalCameraSetting.aidl src/android/hardware/camera/device/StreamType.aidl src/android/hardware/camera/device/PhysicalCameraMetadata.aidl src/android/hardware/camera/device/ErrorCode.aidl src/android/hardware/camera/device/StreamConfigurationMode.aidl src/android/hardware/camera/device/ICameraDeviceCallback.aidl src/android/hardware/camera/device/ICameraDevice.aidl src/android/hardware/camera/device/StreamBufferRequestError.aidl src/android/hardware/camera/device/CameraMetadata.aidl src/android/hardware/camera/device/RequestTemplate.aidl
 */
package android.hardware.camera.device;
public interface ICameraDevice extends android.os.IInterface
{
  /**
   * The version of this interface that the caller is built against.
   * This might be different from what {@link #getInterfaceVersion()
   * getInterfaceVersion} returns as that is the version of the interface
   * that the remote object is implementing.
   */
  public static final int VERSION = 1;
  public static final String HASH = "ef5889d8da1473ff5dfc481b9ce32a3f173ea048";
  /** Default implementation for ICameraDevice. */
  public static class Default implements android.hardware.camera.device.ICameraDevice
  {
    @Override public android.hardware.camera.device.CameraMetadata getCameraCharacteristics() throws android.os.RemoteException
    {
      return null;
    }
    @Override public android.hardware.camera.device.CameraMetadata getPhysicalCameraCharacteristics(java.lang.String physicalCameraId) throws android.os.RemoteException
    {
      return null;
    }
    @Override public android.hardware.camera.common.CameraResourceCost getResourceCost() throws android.os.RemoteException
    {
      return null;
    }
    @Override public boolean isStreamCombinationSupported(android.hardware.camera.device.StreamConfiguration streams) throws android.os.RemoteException
    {
      return false;
    }
    @Override public android.hardware.camera.device.ICameraDeviceSession open(android.hardware.camera.device.ICameraDeviceCallback callback) throws android.os.RemoteException
    {
      return null;
    }
    @Override public android.hardware.camera.device.ICameraInjectionSession openInjectionSession(android.hardware.camera.device.ICameraDeviceCallback callback) throws android.os.RemoteException
    {
      return null;
    }
    @Override public void setTorchMode(boolean on) throws android.os.RemoteException
    {
    }
    @Override public void turnOnTorchWithStrengthLevel(int torchStrength) throws android.os.RemoteException
    {
    }
    @Override public int getTorchStrengthLevel() throws android.os.RemoteException
    {
      return 0;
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
  public static abstract class Stub extends android.os.Binder implements android.hardware.camera.device.ICameraDevice
  {
    /** Construct the stub at attach it to the interface. */
    @SuppressWarnings("this-escape")
    public Stub()
    {
      s20cam.hal.Hidden.markVintfStability(this);
      this.attachInterface(this, DESCRIPTOR);
    }
    /**
     * Cast an IBinder object into an android.hardware.camera.device.ICameraDevice interface,
     * generating a proxy if needed.
     */
    public static android.hardware.camera.device.ICameraDevice asInterface(android.os.IBinder obj)
    {
      if ((obj==null)) {
        return null;
      }
      android.os.IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
      if (((iin!=null)&&(iin instanceof android.hardware.camera.device.ICameraDevice))) {
        return ((android.hardware.camera.device.ICameraDevice)iin);
      }
      return new android.hardware.camera.device.ICameraDevice.Stub.Proxy(obj);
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
        case TRANSACTION_getCameraCharacteristics:
        {
          android.hardware.camera.device.CameraMetadata _result = this.getCameraCharacteristics();
          reply.writeNoException();
          reply.writeTypedObject(_result, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
          break;
        }
        case TRANSACTION_getPhysicalCameraCharacteristics:
        {
          java.lang.String _arg0;
          _arg0 = data.readString();
          android.hardware.camera.device.CameraMetadata _result = this.getPhysicalCameraCharacteristics(_arg0);
          reply.writeNoException();
          reply.writeTypedObject(_result, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
          break;
        }
        case TRANSACTION_getResourceCost:
        {
          android.hardware.camera.common.CameraResourceCost _result = this.getResourceCost();
          reply.writeNoException();
          reply.writeTypedObject(_result, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
          break;
        }
        case TRANSACTION_isStreamCombinationSupported:
        {
          android.hardware.camera.device.StreamConfiguration _arg0;
          _arg0 = data.readTypedObject(android.hardware.camera.device.StreamConfiguration.CREATOR);
          boolean _result = this.isStreamCombinationSupported(_arg0);
          reply.writeNoException();
          reply.writeBoolean(_result);
          break;
        }
        case TRANSACTION_open:
        {
          android.hardware.camera.device.ICameraDeviceCallback _arg0;
          _arg0 = android.hardware.camera.device.ICameraDeviceCallback.Stub.asInterface(data.readStrongBinder());
          android.hardware.camera.device.ICameraDeviceSession _result = this.open(_arg0);
          reply.writeNoException();
          reply.writeStrongInterface(_result);
          break;
        }
        case TRANSACTION_openInjectionSession:
        {
          android.hardware.camera.device.ICameraDeviceCallback _arg0;
          _arg0 = android.hardware.camera.device.ICameraDeviceCallback.Stub.asInterface(data.readStrongBinder());
          android.hardware.camera.device.ICameraInjectionSession _result = this.openInjectionSession(_arg0);
          reply.writeNoException();
          reply.writeStrongInterface(_result);
          break;
        }
        case TRANSACTION_setTorchMode:
        {
          boolean _arg0;
          _arg0 = data.readBoolean();
          this.setTorchMode(_arg0);
          reply.writeNoException();
          break;
        }
        case TRANSACTION_turnOnTorchWithStrengthLevel:
        {
          int _arg0;
          _arg0 = data.readInt();
          this.turnOnTorchWithStrengthLevel(_arg0);
          reply.writeNoException();
          break;
        }
        case TRANSACTION_getTorchStrengthLevel:
        {
          int _result = this.getTorchStrengthLevel();
          reply.writeNoException();
          reply.writeInt(_result);
          break;
        }
        default:
        {
          return super.onTransact(code, data, reply, flags);
        }
      }
      return true;
    }
    private static class Proxy implements android.hardware.camera.device.ICameraDevice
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
      @Override public android.hardware.camera.device.CameraMetadata getCameraCharacteristics() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        android.hardware.camera.device.CameraMetadata _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_getCameraCharacteristics, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method getCameraCharacteristics is unimplemented.");
          }
          _reply.readException();
          _result = _reply.readTypedObject(android.hardware.camera.device.CameraMetadata.CREATOR);
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public android.hardware.camera.device.CameraMetadata getPhysicalCameraCharacteristics(java.lang.String physicalCameraId) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        android.hardware.camera.device.CameraMetadata _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeString(physicalCameraId);
          boolean _status = mRemote.transact(Stub.TRANSACTION_getPhysicalCameraCharacteristics, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method getPhysicalCameraCharacteristics is unimplemented.");
          }
          _reply.readException();
          _result = _reply.readTypedObject(android.hardware.camera.device.CameraMetadata.CREATOR);
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public android.hardware.camera.common.CameraResourceCost getResourceCost() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        android.hardware.camera.common.CameraResourceCost _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_getResourceCost, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method getResourceCost is unimplemented.");
          }
          _reply.readException();
          _result = _reply.readTypedObject(android.hardware.camera.common.CameraResourceCost.CREATOR);
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public boolean isStreamCombinationSupported(android.hardware.camera.device.StreamConfiguration streams) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        boolean _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeTypedObject(streams, 0);
          boolean _status = mRemote.transact(Stub.TRANSACTION_isStreamCombinationSupported, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method isStreamCombinationSupported is unimplemented.");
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
      @Override public android.hardware.camera.device.ICameraDeviceSession open(android.hardware.camera.device.ICameraDeviceCallback callback) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        android.hardware.camera.device.ICameraDeviceSession _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeStrongInterface(callback);
          boolean _status = mRemote.transact(Stub.TRANSACTION_open, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method open is unimplemented.");
          }
          _reply.readException();
          _result = android.hardware.camera.device.ICameraDeviceSession.Stub.asInterface(_reply.readStrongBinder());
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public android.hardware.camera.device.ICameraInjectionSession openInjectionSession(android.hardware.camera.device.ICameraDeviceCallback callback) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        android.hardware.camera.device.ICameraInjectionSession _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeStrongInterface(callback);
          boolean _status = mRemote.transact(Stub.TRANSACTION_openInjectionSession, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method openInjectionSession is unimplemented.");
          }
          _reply.readException();
          _result = android.hardware.camera.device.ICameraInjectionSession.Stub.asInterface(_reply.readStrongBinder());
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public void setTorchMode(boolean on) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeBoolean(on);
          boolean _status = mRemote.transact(Stub.TRANSACTION_setTorchMode, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method setTorchMode is unimplemented.");
          }
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      @Override public void turnOnTorchWithStrengthLevel(int torchStrength) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(torchStrength);
          boolean _status = mRemote.transact(Stub.TRANSACTION_turnOnTorchWithStrengthLevel, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method turnOnTorchWithStrengthLevel is unimplemented.");
          }
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      @Override public int getTorchStrengthLevel() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        int _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_getTorchStrengthLevel, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method getTorchStrengthLevel is unimplemented.");
          }
          _reply.readException();
          _result = _reply.readInt();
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
    static final int TRANSACTION_getCameraCharacteristics = (android.os.IBinder.FIRST_CALL_TRANSACTION + 0);
    static final int TRANSACTION_getPhysicalCameraCharacteristics = (android.os.IBinder.FIRST_CALL_TRANSACTION + 1);
    static final int TRANSACTION_getResourceCost = (android.os.IBinder.FIRST_CALL_TRANSACTION + 2);
    static final int TRANSACTION_isStreamCombinationSupported = (android.os.IBinder.FIRST_CALL_TRANSACTION + 3);
    static final int TRANSACTION_open = (android.os.IBinder.FIRST_CALL_TRANSACTION + 4);
    static final int TRANSACTION_openInjectionSession = (android.os.IBinder.FIRST_CALL_TRANSACTION + 5);
    static final int TRANSACTION_setTorchMode = (android.os.IBinder.FIRST_CALL_TRANSACTION + 6);
    static final int TRANSACTION_turnOnTorchWithStrengthLevel = (android.os.IBinder.FIRST_CALL_TRANSACTION + 7);
    static final int TRANSACTION_getTorchStrengthLevel = (android.os.IBinder.FIRST_CALL_TRANSACTION + 8);
    static final int TRANSACTION_getInterfaceVersion = (android.os.IBinder.FIRST_CALL_TRANSACTION + 16777214);
    static final int TRANSACTION_getInterfaceHash = (android.os.IBinder.FIRST_CALL_TRANSACTION + 16777213);
  }
  /** @hide */
  public static final java.lang.String DESCRIPTOR = "android$hardware$camera$device$ICameraDevice".replace('$', '.');
  public android.hardware.camera.device.CameraMetadata getCameraCharacteristics() throws android.os.RemoteException;
  public android.hardware.camera.device.CameraMetadata getPhysicalCameraCharacteristics(java.lang.String physicalCameraId) throws android.os.RemoteException;
  public android.hardware.camera.common.CameraResourceCost getResourceCost() throws android.os.RemoteException;
  public boolean isStreamCombinationSupported(android.hardware.camera.device.StreamConfiguration streams) throws android.os.RemoteException;
  public android.hardware.camera.device.ICameraDeviceSession open(android.hardware.camera.device.ICameraDeviceCallback callback) throws android.os.RemoteException;
  public android.hardware.camera.device.ICameraInjectionSession openInjectionSession(android.hardware.camera.device.ICameraDeviceCallback callback) throws android.os.RemoteException;
  public void setTorchMode(boolean on) throws android.os.RemoteException;
  public void turnOnTorchWithStrengthLevel(int torchStrength) throws android.os.RemoteException;
  public int getTorchStrengthLevel() throws android.os.RemoteException;
  public int getInterfaceVersion() throws android.os.RemoteException;
  public String getInterfaceHash() throws android.os.RemoteException;
}
