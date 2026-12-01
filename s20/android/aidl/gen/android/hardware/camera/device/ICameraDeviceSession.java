/*
 * This file is auto-generated.  DO NOT MODIFY.
 * Using: /tmp/claude-0/sdk/bt35/android-15/aidl --lang=java --structured --stability=vintf --min_sdk_version=30 -I src -o gen --version=1 --hash=ef5889d8da1473ff5dfc481b9ce32a3f173ea048 src/android/hardware/camera/device/Stream.aidl src/android/hardware/camera/device/CaptureRequest.aidl src/android/hardware/camera/device/OfflineStream.aidl src/android/hardware/camera/device/BufferRequest.aidl src/android/hardware/camera/device/BufferCache.aidl src/android/hardware/camera/device/ICameraOfflineSession.aidl src/android/hardware/camera/device/CameraBlobId.aidl src/android/hardware/camera/device/StreamRotation.aidl src/android/hardware/camera/device/BufferRequestStatus.aidl src/android/hardware/camera/device/NotifyMsg.aidl src/android/hardware/camera/device/StreamBuffer.aidl src/android/hardware/camera/device/BufferStatus.aidl src/android/hardware/camera/device/ICameraDeviceSession.aidl src/android/hardware/camera/device/StreamConfiguration.aidl src/android/hardware/camera/device/ErrorMsg.aidl src/android/hardware/camera/device/StreamBuffersVal.aidl src/android/hardware/camera/device/CaptureResult.aidl src/android/hardware/camera/device/ICameraInjectionSession.aidl src/android/hardware/camera/device/OfflineRequest.aidl src/android/hardware/camera/device/CameraBlob.aidl src/android/hardware/camera/device/StreamBufferRet.aidl src/android/hardware/camera/device/ShutterMsg.aidl src/android/hardware/camera/device/CameraOfflineSessionInfo.aidl src/android/hardware/camera/device/HalStream.aidl src/android/hardware/camera/device/PhysicalCameraSetting.aidl src/android/hardware/camera/device/StreamType.aidl src/android/hardware/camera/device/PhysicalCameraMetadata.aidl src/android/hardware/camera/device/ErrorCode.aidl src/android/hardware/camera/device/StreamConfigurationMode.aidl src/android/hardware/camera/device/ICameraDeviceCallback.aidl src/android/hardware/camera/device/ICameraDevice.aidl src/android/hardware/camera/device/StreamBufferRequestError.aidl src/android/hardware/camera/device/CameraMetadata.aidl src/android/hardware/camera/device/RequestTemplate.aidl
 */
package android.hardware.camera.device;
public interface ICameraDeviceSession extends android.os.IInterface
{
  /**
   * The version of this interface that the caller is built against.
   * This might be different from what {@link #getInterfaceVersion()
   * getInterfaceVersion} returns as that is the version of the interface
   * that the remote object is implementing.
   */
  public static final int VERSION = 1;
  public static final String HASH = "ef5889d8da1473ff5dfc481b9ce32a3f173ea048";
  /** Default implementation for ICameraDeviceSession. */
  public static class Default implements android.hardware.camera.device.ICameraDeviceSession
  {
    @Override public void close() throws android.os.RemoteException
    {
    }
    @Override public android.hardware.camera.device.HalStream[] configureStreams(android.hardware.camera.device.StreamConfiguration requestedConfiguration) throws android.os.RemoteException
    {
      return null;
    }
    @Override public android.hardware.camera.device.CameraMetadata constructDefaultRequestSettings(int type) throws android.os.RemoteException
    {
      return null;
    }
    @Override public void flush() throws android.os.RemoteException
    {
    }
    @Override public android.hardware.common.fmq.MQDescriptor<Byte,Byte> getCaptureRequestMetadataQueue() throws android.os.RemoteException
    {
      return null;
    }
    @Override public android.hardware.common.fmq.MQDescriptor<Byte,Byte> getCaptureResultMetadataQueue() throws android.os.RemoteException
    {
      return null;
    }
    @Override public boolean isReconfigurationRequired(android.hardware.camera.device.CameraMetadata oldSessionParams, android.hardware.camera.device.CameraMetadata newSessionParams) throws android.os.RemoteException
    {
      return false;
    }
    @Override public int processCaptureRequest(android.hardware.camera.device.CaptureRequest[] requests, android.hardware.camera.device.BufferCache[] cachesToRemove) throws android.os.RemoteException
    {
      return 0;
    }
    @Override public void signalStreamFlush(int[] streamIds, int streamConfigCounter) throws android.os.RemoteException
    {
    }
    @Override public android.hardware.camera.device.ICameraOfflineSession switchToOffline(int[] streamsToKeep, android.hardware.camera.device.CameraOfflineSessionInfo offlineSessionInfo) throws android.os.RemoteException
    {
      return null;
    }
    @Override public void repeatingRequestEnd(int frameNumber, int[] streamIds) throws android.os.RemoteException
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
  public static abstract class Stub extends android.os.Binder implements android.hardware.camera.device.ICameraDeviceSession
  {
    /** Construct the stub at attach it to the interface. */
    @SuppressWarnings("this-escape")
    public Stub()
    {
      s20cam.hal.Hidden.markVintfStability(this);
      this.attachInterface(this, DESCRIPTOR);
    }
    /**
     * Cast an IBinder object into an android.hardware.camera.device.ICameraDeviceSession interface,
     * generating a proxy if needed.
     */
    public static android.hardware.camera.device.ICameraDeviceSession asInterface(android.os.IBinder obj)
    {
      if ((obj==null)) {
        return null;
      }
      android.os.IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
      if (((iin!=null)&&(iin instanceof android.hardware.camera.device.ICameraDeviceSession))) {
        return ((android.hardware.camera.device.ICameraDeviceSession)iin);
      }
      return new android.hardware.camera.device.ICameraDeviceSession.Stub.Proxy(obj);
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
        case TRANSACTION_close:
        {
          this.close();
          reply.writeNoException();
          break;
        }
        case TRANSACTION_configureStreams:
        {
          android.hardware.camera.device.StreamConfiguration _arg0;
          _arg0 = data.readTypedObject(android.hardware.camera.device.StreamConfiguration.CREATOR);
          android.hardware.camera.device.HalStream[] _result = this.configureStreams(_arg0);
          reply.writeNoException();
          reply.writeTypedArray(_result, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
          break;
        }
        case TRANSACTION_constructDefaultRequestSettings:
        {
          int _arg0;
          _arg0 = data.readInt();
          android.hardware.camera.device.CameraMetadata _result = this.constructDefaultRequestSettings(_arg0);
          reply.writeNoException();
          reply.writeTypedObject(_result, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
          break;
        }
        case TRANSACTION_flush:
        {
          this.flush();
          reply.writeNoException();
          break;
        }
        case TRANSACTION_getCaptureRequestMetadataQueue:
        {
          android.hardware.common.fmq.MQDescriptor<Byte,Byte> _result = this.getCaptureRequestMetadataQueue();
          reply.writeNoException();
          reply.writeTypedObject(_result, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
          break;
        }
        case TRANSACTION_getCaptureResultMetadataQueue:
        {
          android.hardware.common.fmq.MQDescriptor<Byte,Byte> _result = this.getCaptureResultMetadataQueue();
          reply.writeNoException();
          reply.writeTypedObject(_result, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
          break;
        }
        case TRANSACTION_isReconfigurationRequired:
        {
          android.hardware.camera.device.CameraMetadata _arg0;
          _arg0 = data.readTypedObject(android.hardware.camera.device.CameraMetadata.CREATOR);
          android.hardware.camera.device.CameraMetadata _arg1;
          _arg1 = data.readTypedObject(android.hardware.camera.device.CameraMetadata.CREATOR);
          boolean _result = this.isReconfigurationRequired(_arg0, _arg1);
          reply.writeNoException();
          reply.writeBoolean(_result);
          break;
        }
        case TRANSACTION_processCaptureRequest:
        {
          android.hardware.camera.device.CaptureRequest[] _arg0;
          _arg0 = data.createTypedArray(android.hardware.camera.device.CaptureRequest.CREATOR);
          android.hardware.camera.device.BufferCache[] _arg1;
          _arg1 = data.createTypedArray(android.hardware.camera.device.BufferCache.CREATOR);
          int _result = this.processCaptureRequest(_arg0, _arg1);
          reply.writeNoException();
          reply.writeInt(_result);
          break;
        }
        case TRANSACTION_signalStreamFlush:
        {
          int[] _arg0;
          _arg0 = data.createIntArray();
          int _arg1;
          _arg1 = data.readInt();
          this.signalStreamFlush(_arg0, _arg1);
          break;
        }
        case TRANSACTION_switchToOffline:
        {
          int[] _arg0;
          _arg0 = data.createIntArray();
          android.hardware.camera.device.CameraOfflineSessionInfo _arg1;
          _arg1 = new android.hardware.camera.device.CameraOfflineSessionInfo();
          android.hardware.camera.device.ICameraOfflineSession _result = this.switchToOffline(_arg0, _arg1);
          reply.writeNoException();
          reply.writeStrongInterface(_result);
          reply.writeTypedObject(_arg1, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
          break;
        }
        case TRANSACTION_repeatingRequestEnd:
        {
          int _arg0;
          _arg0 = data.readInt();
          int[] _arg1;
          _arg1 = data.createIntArray();
          this.repeatingRequestEnd(_arg0, _arg1);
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
    private static class Proxy implements android.hardware.camera.device.ICameraDeviceSession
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
      @Override public void close() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_close, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method close is unimplemented.");
          }
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      @Override public android.hardware.camera.device.HalStream[] configureStreams(android.hardware.camera.device.StreamConfiguration requestedConfiguration) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        android.hardware.camera.device.HalStream[] _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeTypedObject(requestedConfiguration, 0);
          boolean _status = mRemote.transact(Stub.TRANSACTION_configureStreams, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method configureStreams is unimplemented.");
          }
          _reply.readException();
          _result = _reply.createTypedArray(android.hardware.camera.device.HalStream.CREATOR);
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public android.hardware.camera.device.CameraMetadata constructDefaultRequestSettings(int type) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        android.hardware.camera.device.CameraMetadata _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(type);
          boolean _status = mRemote.transact(Stub.TRANSACTION_constructDefaultRequestSettings, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method constructDefaultRequestSettings is unimplemented.");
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
      @Override public void flush() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_flush, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method flush is unimplemented.");
          }
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      @Override public android.hardware.common.fmq.MQDescriptor<Byte,Byte> getCaptureRequestMetadataQueue() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        android.hardware.common.fmq.MQDescriptor<Byte,Byte> _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_getCaptureRequestMetadataQueue, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method getCaptureRequestMetadataQueue is unimplemented.");
          }
          _reply.readException();
          _result = _reply.readTypedObject(android.hardware.common.fmq.MQDescriptor.CREATOR);
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public android.hardware.common.fmq.MQDescriptor<Byte,Byte> getCaptureResultMetadataQueue() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        android.hardware.common.fmq.MQDescriptor<Byte,Byte> _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_getCaptureResultMetadataQueue, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method getCaptureResultMetadataQueue is unimplemented.");
          }
          _reply.readException();
          _result = _reply.readTypedObject(android.hardware.common.fmq.MQDescriptor.CREATOR);
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public boolean isReconfigurationRequired(android.hardware.camera.device.CameraMetadata oldSessionParams, android.hardware.camera.device.CameraMetadata newSessionParams) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        boolean _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeTypedObject(oldSessionParams, 0);
          _data.writeTypedObject(newSessionParams, 0);
          boolean _status = mRemote.transact(Stub.TRANSACTION_isReconfigurationRequired, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method isReconfigurationRequired is unimplemented.");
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
      @Override public int processCaptureRequest(android.hardware.camera.device.CaptureRequest[] requests, android.hardware.camera.device.BufferCache[] cachesToRemove) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        int _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeTypedArray(requests, 0);
          _data.writeTypedArray(cachesToRemove, 0);
          boolean _status = mRemote.transact(Stub.TRANSACTION_processCaptureRequest, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method processCaptureRequest is unimplemented.");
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
      @Override public void signalStreamFlush(int[] streamIds, int streamConfigCounter) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeIntArray(streamIds);
          _data.writeInt(streamConfigCounter);
          boolean _status = mRemote.transact(Stub.TRANSACTION_signalStreamFlush, _data, null, android.os.IBinder.FLAG_ONEWAY);
          if (!_status) {
            throw new android.os.RemoteException("Method signalStreamFlush is unimplemented.");
          }
        }
        finally {
          _data.recycle();
        }
      }
      @Override public android.hardware.camera.device.ICameraOfflineSession switchToOffline(int[] streamsToKeep, android.hardware.camera.device.CameraOfflineSessionInfo offlineSessionInfo) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        android.hardware.camera.device.ICameraOfflineSession _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeIntArray(streamsToKeep);
          boolean _status = mRemote.transact(Stub.TRANSACTION_switchToOffline, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method switchToOffline is unimplemented.");
          }
          _reply.readException();
          _result = android.hardware.camera.device.ICameraOfflineSession.Stub.asInterface(_reply.readStrongBinder());
          if ((0!=_reply.readInt())) {
            offlineSessionInfo.readFromParcel(_reply);
          }
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public void repeatingRequestEnd(int frameNumber, int[] streamIds) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(frameNumber);
          _data.writeIntArray(streamIds);
          boolean _status = mRemote.transact(Stub.TRANSACTION_repeatingRequestEnd, _data, _reply, 0);
          if (!_status) {
            throw new android.os.RemoteException("Method repeatingRequestEnd is unimplemented.");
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
    static final int TRANSACTION_close = (android.os.IBinder.FIRST_CALL_TRANSACTION + 0);
    static final int TRANSACTION_configureStreams = (android.os.IBinder.FIRST_CALL_TRANSACTION + 1);
    static final int TRANSACTION_constructDefaultRequestSettings = (android.os.IBinder.FIRST_CALL_TRANSACTION + 2);
    static final int TRANSACTION_flush = (android.os.IBinder.FIRST_CALL_TRANSACTION + 3);
    static final int TRANSACTION_getCaptureRequestMetadataQueue = (android.os.IBinder.FIRST_CALL_TRANSACTION + 4);
    static final int TRANSACTION_getCaptureResultMetadataQueue = (android.os.IBinder.FIRST_CALL_TRANSACTION + 5);
    static final int TRANSACTION_isReconfigurationRequired = (android.os.IBinder.FIRST_CALL_TRANSACTION + 6);
    static final int TRANSACTION_processCaptureRequest = (android.os.IBinder.FIRST_CALL_TRANSACTION + 7);
    static final int TRANSACTION_signalStreamFlush = (android.os.IBinder.FIRST_CALL_TRANSACTION + 8);
    static final int TRANSACTION_switchToOffline = (android.os.IBinder.FIRST_CALL_TRANSACTION + 9);
    static final int TRANSACTION_repeatingRequestEnd = (android.os.IBinder.FIRST_CALL_TRANSACTION + 10);
    static final int TRANSACTION_getInterfaceVersion = (android.os.IBinder.FIRST_CALL_TRANSACTION + 16777214);
    static final int TRANSACTION_getInterfaceHash = (android.os.IBinder.FIRST_CALL_TRANSACTION + 16777213);
  }
  /** @hide */
  public static final java.lang.String DESCRIPTOR = "android$hardware$camera$device$ICameraDeviceSession".replace('$', '.');
  public void close() throws android.os.RemoteException;
  public android.hardware.camera.device.HalStream[] configureStreams(android.hardware.camera.device.StreamConfiguration requestedConfiguration) throws android.os.RemoteException;
  public android.hardware.camera.device.CameraMetadata constructDefaultRequestSettings(int type) throws android.os.RemoteException;
  public void flush() throws android.os.RemoteException;
  public android.hardware.common.fmq.MQDescriptor<Byte,Byte> getCaptureRequestMetadataQueue() throws android.os.RemoteException;
  public android.hardware.common.fmq.MQDescriptor<Byte,Byte> getCaptureResultMetadataQueue() throws android.os.RemoteException;
  public boolean isReconfigurationRequired(android.hardware.camera.device.CameraMetadata oldSessionParams, android.hardware.camera.device.CameraMetadata newSessionParams) throws android.os.RemoteException;
  public int processCaptureRequest(android.hardware.camera.device.CaptureRequest[] requests, android.hardware.camera.device.BufferCache[] cachesToRemove) throws android.os.RemoteException;
  public void signalStreamFlush(int[] streamIds, int streamConfigCounter) throws android.os.RemoteException;
  public android.hardware.camera.device.ICameraOfflineSession switchToOffline(int[] streamsToKeep, android.hardware.camera.device.CameraOfflineSessionInfo offlineSessionInfo) throws android.os.RemoteException;
  public void repeatingRequestEnd(int frameNumber, int[] streamIds) throws android.os.RemoteException;
  public int getInterfaceVersion() throws android.os.RemoteException;
  public String getInterfaceHash() throws android.os.RemoteException;
}
