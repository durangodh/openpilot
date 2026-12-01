/*
 * This file is auto-generated.  DO NOT MODIFY.
 * Using: /tmp/claude-0/sdk/bt35/android-15/aidl --lang=java --structured --stability=vintf --min_sdk_version=30 -I src -o gen --version=1 --hash=ef5889d8da1473ff5dfc481b9ce32a3f173ea048 src/android/hardware/camera/device/Stream.aidl src/android/hardware/camera/device/CaptureRequest.aidl src/android/hardware/camera/device/OfflineStream.aidl src/android/hardware/camera/device/BufferRequest.aidl src/android/hardware/camera/device/BufferCache.aidl src/android/hardware/camera/device/ICameraOfflineSession.aidl src/android/hardware/camera/device/CameraBlobId.aidl src/android/hardware/camera/device/StreamRotation.aidl src/android/hardware/camera/device/BufferRequestStatus.aidl src/android/hardware/camera/device/NotifyMsg.aidl src/android/hardware/camera/device/StreamBuffer.aidl src/android/hardware/camera/device/BufferStatus.aidl src/android/hardware/camera/device/ICameraDeviceSession.aidl src/android/hardware/camera/device/StreamConfiguration.aidl src/android/hardware/camera/device/ErrorMsg.aidl src/android/hardware/camera/device/StreamBuffersVal.aidl src/android/hardware/camera/device/CaptureResult.aidl src/android/hardware/camera/device/ICameraInjectionSession.aidl src/android/hardware/camera/device/OfflineRequest.aidl src/android/hardware/camera/device/CameraBlob.aidl src/android/hardware/camera/device/StreamBufferRet.aidl src/android/hardware/camera/device/ShutterMsg.aidl src/android/hardware/camera/device/CameraOfflineSessionInfo.aidl src/android/hardware/camera/device/HalStream.aidl src/android/hardware/camera/device/PhysicalCameraSetting.aidl src/android/hardware/camera/device/StreamType.aidl src/android/hardware/camera/device/PhysicalCameraMetadata.aidl src/android/hardware/camera/device/ErrorCode.aidl src/android/hardware/camera/device/StreamConfigurationMode.aidl src/android/hardware/camera/device/ICameraDeviceCallback.aidl src/android/hardware/camera/device/ICameraDevice.aidl src/android/hardware/camera/device/StreamBufferRequestError.aidl src/android/hardware/camera/device/CameraMetadata.aidl src/android/hardware/camera/device/RequestTemplate.aidl
 */
package android.hardware.camera.device;
public final class NotifyMsg implements android.os.Parcelable {
  // tags for union fields
  public final static int error = 0;  // android.hardware.camera.device.ErrorMsg error;
  public final static int shutter = 1;  // android.hardware.camera.device.ShutterMsg shutter;

  private int _tag;
  private Object _value;

  public NotifyMsg() {
    android.hardware.camera.device.ErrorMsg _value = null;
    this._tag = error;
    this._value = _value;
  }

  private NotifyMsg(android.os.Parcel _aidl_parcel) {
    readFromParcel(_aidl_parcel);
  }

  private NotifyMsg(int _tag, Object _value) {
    this._tag = _tag;
    this._value = _value;
  }

  public int getTag() {
    return _tag;
  }

  // android.hardware.camera.device.ErrorMsg error;

  public static NotifyMsg error(android.hardware.camera.device.ErrorMsg _value) {
    return new NotifyMsg(error, _value);
  }

  public android.hardware.camera.device.ErrorMsg getError() {
    _assertTag(error);
    return (android.hardware.camera.device.ErrorMsg) _value;
  }

  public void setError(android.hardware.camera.device.ErrorMsg _value) {
    _set(error, _value);
  }

  // android.hardware.camera.device.ShutterMsg shutter;

  public static NotifyMsg shutter(android.hardware.camera.device.ShutterMsg _value) {
    return new NotifyMsg(shutter, _value);
  }

  public android.hardware.camera.device.ShutterMsg getShutter() {
    _assertTag(shutter);
    return (android.hardware.camera.device.ShutterMsg) _value;
  }

  public void setShutter(android.hardware.camera.device.ShutterMsg _value) {
    _set(shutter, _value);
  }

    public final int getStability() {
    return 0x3f /* PARCELABLE_STABILITY_VINTF (hidden) */;
  }

  public static final android.os.Parcelable.Creator<NotifyMsg> CREATOR = new android.os.Parcelable.Creator<NotifyMsg>() {
    @Override
    public NotifyMsg createFromParcel(android.os.Parcel _aidl_source) {
      return new NotifyMsg(_aidl_source);
    }
    @Override
    public NotifyMsg[] newArray(int _aidl_size) {
      return new NotifyMsg[_aidl_size];
    }
  };

  @Override
  public final void writeToParcel(android.os.Parcel _aidl_parcel, int _aidl_flag) {
    _aidl_parcel.writeInt(_tag);
    switch (_tag) {
    case error:
      _aidl_parcel.writeTypedObject(getError(), _aidl_flag);
      break;
    case shutter:
      _aidl_parcel.writeTypedObject(getShutter(), _aidl_flag);
      break;
    }
  }

  public void readFromParcel(android.os.Parcel _aidl_parcel) {
    int _aidl_tag;
    _aidl_tag = _aidl_parcel.readInt();
    switch (_aidl_tag) {
    case error: {
      android.hardware.camera.device.ErrorMsg _aidl_value;
      _aidl_value = _aidl_parcel.readTypedObject(android.hardware.camera.device.ErrorMsg.CREATOR);
      _set(_aidl_tag, _aidl_value);
      return; }
    case shutter: {
      android.hardware.camera.device.ShutterMsg _aidl_value;
      _aidl_value = _aidl_parcel.readTypedObject(android.hardware.camera.device.ShutterMsg.CREATOR);
      _set(_aidl_tag, _aidl_value);
      return; }
    }
    throw new IllegalArgumentException("union: unknown tag: " + _aidl_tag);
  }

  @Override
  public int describeContents() {
    int _mask = 0;
    switch (getTag()) {
    case error:
      _mask |= describeContents(getError());
      break;
    case shutter:
      _mask |= describeContents(getShutter());
      break;
    }
    return _mask;
  }
  private int describeContents(Object _v) {
    if (_v == null) return 0;
    if (_v instanceof android.os.Parcelable) {
      return ((android.os.Parcelable) _v).describeContents();
    }
    return 0;
  }

  private void _assertTag(int tag) {
    if (getTag() != tag) {
      throw new IllegalStateException("bad access: " + _tagString(tag) + ", " + _tagString(getTag()) + " is available.");
    }
  }

  private String _tagString(int _tag) {
    switch (_tag) {
    case error: return "error";
    case shutter: return "shutter";
    }
    throw new IllegalStateException("unknown field: " + _tag);
  }

  private void _set(int _tag, Object _value) {
    this._tag = _tag;
    this._value = _value;
  }
  public static @interface Tag {
    public static final int error = 0;
    public static final int shutter = 1;
  }
}
