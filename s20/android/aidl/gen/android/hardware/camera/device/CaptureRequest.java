/*
 * This file is auto-generated.  DO NOT MODIFY.
 * Using: /tmp/claude-0/sdk/bt35/android-15/aidl --lang=java --structured --stability=vintf --min_sdk_version=30 -I src -o gen --version=1 --hash=ef5889d8da1473ff5dfc481b9ce32a3f173ea048 src/android/hardware/camera/device/Stream.aidl src/android/hardware/camera/device/CaptureRequest.aidl src/android/hardware/camera/device/OfflineStream.aidl src/android/hardware/camera/device/BufferRequest.aidl src/android/hardware/camera/device/BufferCache.aidl src/android/hardware/camera/device/ICameraOfflineSession.aidl src/android/hardware/camera/device/CameraBlobId.aidl src/android/hardware/camera/device/StreamRotation.aidl src/android/hardware/camera/device/BufferRequestStatus.aidl src/android/hardware/camera/device/NotifyMsg.aidl src/android/hardware/camera/device/StreamBuffer.aidl src/android/hardware/camera/device/BufferStatus.aidl src/android/hardware/camera/device/ICameraDeviceSession.aidl src/android/hardware/camera/device/StreamConfiguration.aidl src/android/hardware/camera/device/ErrorMsg.aidl src/android/hardware/camera/device/StreamBuffersVal.aidl src/android/hardware/camera/device/CaptureResult.aidl src/android/hardware/camera/device/ICameraInjectionSession.aidl src/android/hardware/camera/device/OfflineRequest.aidl src/android/hardware/camera/device/CameraBlob.aidl src/android/hardware/camera/device/StreamBufferRet.aidl src/android/hardware/camera/device/ShutterMsg.aidl src/android/hardware/camera/device/CameraOfflineSessionInfo.aidl src/android/hardware/camera/device/HalStream.aidl src/android/hardware/camera/device/PhysicalCameraSetting.aidl src/android/hardware/camera/device/StreamType.aidl src/android/hardware/camera/device/PhysicalCameraMetadata.aidl src/android/hardware/camera/device/ErrorCode.aidl src/android/hardware/camera/device/StreamConfigurationMode.aidl src/android/hardware/camera/device/ICameraDeviceCallback.aidl src/android/hardware/camera/device/ICameraDevice.aidl src/android/hardware/camera/device/StreamBufferRequestError.aidl src/android/hardware/camera/device/CameraMetadata.aidl src/android/hardware/camera/device/RequestTemplate.aidl
 */
package android.hardware.camera.device;
public class CaptureRequest implements android.os.Parcelable
{
  public int frameNumber = 0;
  public long fmqSettingsSize = 0L;
  public android.hardware.camera.device.CameraMetadata settings;
  public android.hardware.camera.device.StreamBuffer inputBuffer;
  public int inputWidth = 0;
  public int inputHeight = 0;
  public android.hardware.camera.device.StreamBuffer[] outputBuffers;
  public android.hardware.camera.device.PhysicalCameraSetting[] physicalCameraSettings;
     public final int getStability() { return 0x3f /* PARCELABLE_STABILITY_VINTF (hidden) */; }
  public static final android.os.Parcelable.Creator<CaptureRequest> CREATOR = new android.os.Parcelable.Creator<CaptureRequest>() {
    @Override
    public CaptureRequest createFromParcel(android.os.Parcel _aidl_source) {
      CaptureRequest _aidl_out = new CaptureRequest();
      _aidl_out.readFromParcel(_aidl_source);
      return _aidl_out;
    }
    @Override
    public CaptureRequest[] newArray(int _aidl_size) {
      return new CaptureRequest[_aidl_size];
    }
  };
  @Override public final void writeToParcel(android.os.Parcel _aidl_parcel, int _aidl_flag)
  {
    int _aidl_start_pos = _aidl_parcel.dataPosition();
    _aidl_parcel.writeInt(0);
    _aidl_parcel.writeInt(frameNumber);
    _aidl_parcel.writeLong(fmqSettingsSize);
    _aidl_parcel.writeTypedObject(settings, _aidl_flag);
    _aidl_parcel.writeTypedObject(inputBuffer, _aidl_flag);
    _aidl_parcel.writeInt(inputWidth);
    _aidl_parcel.writeInt(inputHeight);
    _aidl_parcel.writeTypedArray(outputBuffers, _aidl_flag);
    _aidl_parcel.writeTypedArray(physicalCameraSettings, _aidl_flag);
    int _aidl_end_pos = _aidl_parcel.dataPosition();
    _aidl_parcel.setDataPosition(_aidl_start_pos);
    _aidl_parcel.writeInt(_aidl_end_pos - _aidl_start_pos);
    _aidl_parcel.setDataPosition(_aidl_end_pos);
  }
  public final void readFromParcel(android.os.Parcel _aidl_parcel)
  {
    int _aidl_start_pos = _aidl_parcel.dataPosition();
    int _aidl_parcelable_size = _aidl_parcel.readInt();
    try {
      if (_aidl_parcelable_size < 4) throw new android.os.BadParcelableException("Parcelable too small");;
      if (_aidl_parcel.dataPosition() - _aidl_start_pos >= _aidl_parcelable_size) return;
      frameNumber = _aidl_parcel.readInt();
      if (_aidl_parcel.dataPosition() - _aidl_start_pos >= _aidl_parcelable_size) return;
      fmqSettingsSize = _aidl_parcel.readLong();
      if (_aidl_parcel.dataPosition() - _aidl_start_pos >= _aidl_parcelable_size) return;
      settings = _aidl_parcel.readTypedObject(android.hardware.camera.device.CameraMetadata.CREATOR);
      if (_aidl_parcel.dataPosition() - _aidl_start_pos >= _aidl_parcelable_size) return;
      inputBuffer = _aidl_parcel.readTypedObject(android.hardware.camera.device.StreamBuffer.CREATOR);
      if (_aidl_parcel.dataPosition() - _aidl_start_pos >= _aidl_parcelable_size) return;
      inputWidth = _aidl_parcel.readInt();
      if (_aidl_parcel.dataPosition() - _aidl_start_pos >= _aidl_parcelable_size) return;
      inputHeight = _aidl_parcel.readInt();
      if (_aidl_parcel.dataPosition() - _aidl_start_pos >= _aidl_parcelable_size) return;
      outputBuffers = _aidl_parcel.createTypedArray(android.hardware.camera.device.StreamBuffer.CREATOR);
      if (_aidl_parcel.dataPosition() - _aidl_start_pos >= _aidl_parcelable_size) return;
      physicalCameraSettings = _aidl_parcel.createTypedArray(android.hardware.camera.device.PhysicalCameraSetting.CREATOR);
    } finally {
      if (_aidl_start_pos > (Integer.MAX_VALUE - _aidl_parcelable_size)) {
        throw new android.os.BadParcelableException("Overflow in the size of parcelable");
      }
      _aidl_parcel.setDataPosition(_aidl_start_pos + _aidl_parcelable_size);
    }
  }
  @Override
  public int describeContents() {
    int _mask = 0;
    _mask |= describeContents(settings);
    _mask |= describeContents(inputBuffer);
    _mask |= describeContents(outputBuffers);
    _mask |= describeContents(physicalCameraSettings);
    return _mask;
  }
  private int describeContents(Object _v) {
    if (_v == null) return 0;
    if (_v instanceof Object[]) {
      int _mask = 0;
      for (Object o : (Object[]) _v) {
        _mask |= describeContents(o);
      }
      return _mask;
    }
    if (_v instanceof android.os.Parcelable) {
      return ((android.os.Parcelable) _v).describeContents();
    }
    return 0;
  }
}
