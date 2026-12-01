/*
 * This file is auto-generated.  DO NOT MODIFY.
 * Using: /tmp/claude-0/sdk/bt35/android-15/aidl --lang=java --structured --stability=vintf --min_sdk_version=30 -I src -o gen --version=1 --hash=ef5889d8da1473ff5dfc481b9ce32a3f173ea048 src/android/hardware/camera/device/Stream.aidl src/android/hardware/camera/device/CaptureRequest.aidl src/android/hardware/camera/device/OfflineStream.aidl src/android/hardware/camera/device/BufferRequest.aidl src/android/hardware/camera/device/BufferCache.aidl src/android/hardware/camera/device/ICameraOfflineSession.aidl src/android/hardware/camera/device/CameraBlobId.aidl src/android/hardware/camera/device/StreamRotation.aidl src/android/hardware/camera/device/BufferRequestStatus.aidl src/android/hardware/camera/device/NotifyMsg.aidl src/android/hardware/camera/device/StreamBuffer.aidl src/android/hardware/camera/device/BufferStatus.aidl src/android/hardware/camera/device/ICameraDeviceSession.aidl src/android/hardware/camera/device/StreamConfiguration.aidl src/android/hardware/camera/device/ErrorMsg.aidl src/android/hardware/camera/device/StreamBuffersVal.aidl src/android/hardware/camera/device/CaptureResult.aidl src/android/hardware/camera/device/ICameraInjectionSession.aidl src/android/hardware/camera/device/OfflineRequest.aidl src/android/hardware/camera/device/CameraBlob.aidl src/android/hardware/camera/device/StreamBufferRet.aidl src/android/hardware/camera/device/ShutterMsg.aidl src/android/hardware/camera/device/CameraOfflineSessionInfo.aidl src/android/hardware/camera/device/HalStream.aidl src/android/hardware/camera/device/PhysicalCameraSetting.aidl src/android/hardware/camera/device/StreamType.aidl src/android/hardware/camera/device/PhysicalCameraMetadata.aidl src/android/hardware/camera/device/ErrorCode.aidl src/android/hardware/camera/device/StreamConfigurationMode.aidl src/android/hardware/camera/device/ICameraDeviceCallback.aidl src/android/hardware/camera/device/ICameraDevice.aidl src/android/hardware/camera/device/StreamBufferRequestError.aidl src/android/hardware/camera/device/CameraMetadata.aidl src/android/hardware/camera/device/RequestTemplate.aidl
 */
package android.hardware.camera.device;
public interface ICameraInjectionSession extends android.os.IInterface
{
  /**
   * The version of this interface that the caller is built against.
   * This might be different from what {@link #getInterfaceVersion()
   * getInterfaceVersion} returns as that is the version of the interface
   * that the remote object is implementing.
   */
  public static final int VERSION = 1;
  public static final String HASH = "ef5889d8da1473ff5dfc481b9ce32a3f173ea048";
  /** Default implementation for ICameraInjectionSession. */
  public static class Default implements android.hardware.camera.device.ICameraInjectionSession
  {
    @Override public void configureInjectionStreams(android.hardware.camera.device.StreamConfiguration requestedConfiguration, android.hardware.camera.device.CameraMetadata characteristics) throws android.os.RemoteException
    {
    }
    @Override public android.hardware.camera.device.ICameraDeviceSession getCameraDeviceSession() throws android.os.RemoteException
    {
      return null;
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
  public static abstract class Stub extends android.os.Binder implements android.hardware.camera.device.ICameraInjectionSession
  {
    /** Construct the stub at attach it to the interface. */
    @SuppressWarnings("this-escape")
    public Stub()
    {
      s20cam.hal.Hidden.markVintfStability(this);
      this.attachInterface(this, DESCRIPTOR);
    }
    /**
     * Cast an IBinder object into an android.hardware.camera.device.ICameraInjectionSession interface,
     * generating a proxy if needed.
     */
    public static android.hardware.camera.device.ICameraInjectionSession asInterface(android.os.IBinder obj)
    {
      if ((obj==null)) {
        return null;
      }
      android.os.IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
      if (((iin!=null)&&(iin instanceof android.hardware.camera.device.ICameraInjectionSession))) {
        return ((android.hardware.camera.device.ICameraInjectionSession)iin);
      }
      return new android.hardware.camera.device.ICameraInjectionSession.Stub.Proxy(obj);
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
        case TRANSACTION_configureInjectionStreams:
        {
          android.hardware.camera.device.StreamConfiguration _arg0;
          _arg0 = data.readTypedObject(android.hardware.camera.device.StreamConfiguration.CREATOR);
          android.hardware.camera.device.CameraMetadata _arg1;
          _arg1 = data.readTypedObject(android.hardware.camera.device.CameraMetadata.CREATOR);
          this.configureInjectionStreams(_arg0, _arg1);
          reply.writeNoException();
          break;
        }
        case TRANSACTION_getCameraDeviceSession:
        {
          android.hardware.camera.device.ICameraDeviceSession _result = this.getCameraDeviceSession();
          reply.writeNoException();
          reply.writeStrongInterface(_result);
          break;
        }
        default:
        {
          return super.onTransact(code, data, reply, flags);
        }
      }
      return true;
    }
    private static class Proxy implements android.hardware.camera.device.ICameraInjectionSession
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
      @Override public void configureInjectionStreams(android.hardware.camera.device.StreamConfiguration requestedConfiguration, android.hardware.camera.device.CameraMetadata characteristics) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeTypedObject(requestedConfiguration, 0);
          _data.writeTypedObject(characteristics, 0);
          boolean _status = mRemote.transact(Stub.TRANSACTION_configureInjectionStreams, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method configureInjectionStreams is unimplemented.");
          }
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      @Override public android.hardware.camera.device.ICameraDeviceSession getCameraDeviceSession() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        android.hardware.camera.device.ICameraDeviceSession _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_getCameraDeviceSession, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method getCameraDeviceSession is unimplemented.");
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
    static final int TRANSACTION_configureInjectionStreams = (android.os.IBinder.FIRST_CALL_TRANSACTION + 0);
    static final int TRANSACTION_getCameraDeviceSession = (android.os.IBinder.FIRST_CALL_TRANSACTION + 1);
    static final int TRANSACTION_getInterfaceVersion = (android.os.IBinder.FIRST_CALL_TRANSACTION + 16777214);
    static final int TRANSACTION_getInterfaceHash = (android.os.IBinder.FIRST_CALL_TRANSACTION + 16777213);
  }
  /** @hide */
  public static final java.lang.String DESCRIPTOR = "android$hardware$camera$device$ICameraInjectionSession".replace('$', '.');
  public void configureInjectionStreams(android.hardware.camera.device.StreamConfiguration requestedConfiguration, android.hardware.camera.device.CameraMetadata characteristics) throws android.os.RemoteException;
  public android.hardware.camera.device.ICameraDeviceSession getCameraDeviceSession() throws android.os.RemoteException;
  public int getInterfaceVersion() throws android.os.RemoteException;
  public String getInterfaceHash() throws android.os.RemoteException;
}
