/*
 * This file is auto-generated.  DO NOT MODIFY.
 * Using: /tmp/claude-0/sdk/bt35/android-15/aidl --lang=java --structured --stability=vintf --min_sdk_version=30 -I src -o gen --version=1 --hash=ef5889d8da1473ff5dfc481b9ce32a3f173ea048 src/android/hardware/camera/device/Stream.aidl src/android/hardware/camera/device/CaptureRequest.aidl src/android/hardware/camera/device/OfflineStream.aidl src/android/hardware/camera/device/BufferRequest.aidl src/android/hardware/camera/device/BufferCache.aidl src/android/hardware/camera/device/ICameraOfflineSession.aidl src/android/hardware/camera/device/CameraBlobId.aidl src/android/hardware/camera/device/StreamRotation.aidl src/android/hardware/camera/device/BufferRequestStatus.aidl src/android/hardware/camera/device/NotifyMsg.aidl src/android/hardware/camera/device/StreamBuffer.aidl src/android/hardware/camera/device/BufferStatus.aidl src/android/hardware/camera/device/ICameraDeviceSession.aidl src/android/hardware/camera/device/StreamConfiguration.aidl src/android/hardware/camera/device/ErrorMsg.aidl src/android/hardware/camera/device/StreamBuffersVal.aidl src/android/hardware/camera/device/CaptureResult.aidl src/android/hardware/camera/device/ICameraInjectionSession.aidl src/android/hardware/camera/device/OfflineRequest.aidl src/android/hardware/camera/device/CameraBlob.aidl src/android/hardware/camera/device/StreamBufferRet.aidl src/android/hardware/camera/device/ShutterMsg.aidl src/android/hardware/camera/device/CameraOfflineSessionInfo.aidl src/android/hardware/camera/device/HalStream.aidl src/android/hardware/camera/device/PhysicalCameraSetting.aidl src/android/hardware/camera/device/StreamType.aidl src/android/hardware/camera/device/PhysicalCameraMetadata.aidl src/android/hardware/camera/device/ErrorCode.aidl src/android/hardware/camera/device/StreamConfigurationMode.aidl src/android/hardware/camera/device/ICameraDeviceCallback.aidl src/android/hardware/camera/device/ICameraDevice.aidl src/android/hardware/camera/device/StreamBufferRequestError.aidl src/android/hardware/camera/device/CameraMetadata.aidl src/android/hardware/camera/device/RequestTemplate.aidl
 */
package android.hardware.camera.device;
public interface ICameraDeviceCallback extends android.os.IInterface
{
  /**
   * The version of this interface that the caller is built against.
   * This might be different from what {@link #getInterfaceVersion()
   * getInterfaceVersion} returns as that is the version of the interface
   * that the remote object is implementing.
   */
  public static final int VERSION = 1;
  public static final String HASH = "ef5889d8da1473ff5dfc481b9ce32a3f173ea048";
  /** Default implementation for ICameraDeviceCallback. */
  public static class Default implements android.hardware.camera.device.ICameraDeviceCallback
  {
    @Override public void notify(android.hardware.camera.device.NotifyMsg[] msgs) throws android.os.RemoteException
    {
    }
    @Override public void processCaptureResult(android.hardware.camera.device.CaptureResult[] results) throws android.os.RemoteException
    {
    }
    @Override public int requestStreamBuffers(android.hardware.camera.device.BufferRequest[] bufReqs, android.hardware.camera.device.StreamBufferRet[] buffers) throws android.os.RemoteException
    {
      return 0;
    }
    @Override public void returnStreamBuffers(android.hardware.camera.device.StreamBuffer[] buffers) throws android.os.RemoteException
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
  public static abstract class Stub extends android.os.Binder implements android.hardware.camera.device.ICameraDeviceCallback
  {
    /** Construct the stub at attach it to the interface. */
    @SuppressWarnings("this-escape")
    public Stub()
    {
      s20cam.hal.Hidden.markVintfStability(this);
      this.attachInterface(this, DESCRIPTOR);
    }
    /**
     * Cast an IBinder object into an android.hardware.camera.device.ICameraDeviceCallback interface,
     * generating a proxy if needed.
     */
    public static android.hardware.camera.device.ICameraDeviceCallback asInterface(android.os.IBinder obj)
    {
      if ((obj==null)) {
        return null;
      }
      android.os.IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
      if (((iin!=null)&&(iin instanceof android.hardware.camera.device.ICameraDeviceCallback))) {
        return ((android.hardware.camera.device.ICameraDeviceCallback)iin);
      }
      return new android.hardware.camera.device.ICameraDeviceCallback.Stub.Proxy(obj);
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
        case TRANSACTION_notify:
        {
          android.hardware.camera.device.NotifyMsg[] _arg0;
          _arg0 = data.createTypedArray(android.hardware.camera.device.NotifyMsg.CREATOR);
          this.notify(_arg0);
          reply.writeNoException();
          break;
        }
        case TRANSACTION_processCaptureResult:
        {
          android.hardware.camera.device.CaptureResult[] _arg0;
          _arg0 = data.createTypedArray(android.hardware.camera.device.CaptureResult.CREATOR);
          this.processCaptureResult(_arg0);
          reply.writeNoException();
          break;
        }
        case TRANSACTION_requestStreamBuffers:
        {
          android.hardware.camera.device.BufferRequest[] _arg0;
          _arg0 = data.createTypedArray(android.hardware.camera.device.BufferRequest.CREATOR);
          android.hardware.camera.device.StreamBufferRet[] _arg1;
          int _arg1_length = data.readInt();
          if (_arg1_length < 0) {
            _arg1 = null;
          } else {
            _arg1 = new android.hardware.camera.device.StreamBufferRet[_arg1_length];
          }
          int _result = this.requestStreamBuffers(_arg0, _arg1);
          reply.writeNoException();
          reply.writeInt(_result);
          reply.writeTypedArray(_arg1, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
          break;
        }
        case TRANSACTION_returnStreamBuffers:
        {
          android.hardware.camera.device.StreamBuffer[] _arg0;
          _arg0 = data.createTypedArray(android.hardware.camera.device.StreamBuffer.CREATOR);
          this.returnStreamBuffers(_arg0);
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
    private static class Proxy implements android.hardware.camera.device.ICameraDeviceCallback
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
      @Override public void notify(android.hardware.camera.device.NotifyMsg[] msgs) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeTypedArray(msgs, 0);
          boolean _status = mRemote.transact(Stub.TRANSACTION_notify, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method notify is unimplemented.");
          }
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      @Override public void processCaptureResult(android.hardware.camera.device.CaptureResult[] results) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeTypedArray(results, 0);
          boolean _status = mRemote.transact(Stub.TRANSACTION_processCaptureResult, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method processCaptureResult is unimplemented.");
          }
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      @Override public int requestStreamBuffers(android.hardware.camera.device.BufferRequest[] bufReqs, android.hardware.camera.device.StreamBufferRet[] buffers) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        int _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeTypedArray(bufReqs, 0);
          _data.writeInt(buffers.length);
          boolean _status = mRemote.transact(Stub.TRANSACTION_requestStreamBuffers, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method requestStreamBuffers is unimplemented.");
          }
          _reply.readException();
          _result = _reply.readInt();
          _reply.readTypedArray(buffers, android.hardware.camera.device.StreamBufferRet.CREATOR);
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public void returnStreamBuffers(android.hardware.camera.device.StreamBuffer[] buffers) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeTypedArray(buffers, 0);
          boolean _status = mRemote.transact(Stub.TRANSACTION_returnStreamBuffers, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method returnStreamBuffers is unimplemented.");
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
    static final int TRANSACTION_notify = (android.os.IBinder.FIRST_CALL_TRANSACTION + 0);
    static final int TRANSACTION_processCaptureResult = (android.os.IBinder.FIRST_CALL_TRANSACTION + 1);
    static final int TRANSACTION_requestStreamBuffers = (android.os.IBinder.FIRST_CALL_TRANSACTION + 2);
    static final int TRANSACTION_returnStreamBuffers = (android.os.IBinder.FIRST_CALL_TRANSACTION + 3);
    static final int TRANSACTION_getInterfaceVersion = (android.os.IBinder.FIRST_CALL_TRANSACTION + 16777214);
    static final int TRANSACTION_getInterfaceHash = (android.os.IBinder.FIRST_CALL_TRANSACTION + 16777213);
  }
  /** @hide */
  public static final java.lang.String DESCRIPTOR = "android$hardware$camera$device$ICameraDeviceCallback".replace('$', '.');
  public void notify(android.hardware.camera.device.NotifyMsg[] msgs) throws android.os.RemoteException;
  public void processCaptureResult(android.hardware.camera.device.CaptureResult[] results) throws android.os.RemoteException;
  public int requestStreamBuffers(android.hardware.camera.device.BufferRequest[] bufReqs, android.hardware.camera.device.StreamBufferRet[] buffers) throws android.os.RemoteException;
  public void returnStreamBuffers(android.hardware.camera.device.StreamBuffer[] buffers) throws android.os.RemoteException;
  public int getInterfaceVersion() throws android.os.RemoteException;
  public String getInterfaceHash() throws android.os.RemoteException;
}
