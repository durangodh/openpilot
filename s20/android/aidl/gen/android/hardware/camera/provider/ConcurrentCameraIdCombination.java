/*
 * This file is auto-generated.  DO NOT MODIFY.
 * Using: /tmp/claude-0/sdk/bt35/android-15/aidl --lang=java --structured --stability=vintf --min_sdk_version=30 -I src -o gen --version=1 --hash=5904a53ea55472ca9b45b731cb148c65d1090ba5 src/android/hardware/camera/provider/ConcurrentCameraIdCombination.aidl src/android/hardware/camera/provider/ICameraProviderCallback.aidl src/android/hardware/camera/provider/CameraIdAndStreamCombination.aidl src/android/hardware/camera/provider/ICameraProvider.aidl
 */
package android.hardware.camera.provider;
public class ConcurrentCameraIdCombination implements android.os.Parcelable
{
  public java.util.List<java.lang.String> combination;
     public final int getStability() { return 0x3f /* PARCELABLE_STABILITY_VINTF (hidden) */; }
  public static final android.os.Parcelable.Creator<ConcurrentCameraIdCombination> CREATOR = new android.os.Parcelable.Creator<ConcurrentCameraIdCombination>() {
    @Override
    public ConcurrentCameraIdCombination createFromParcel(android.os.Parcel _aidl_source) {
      ConcurrentCameraIdCombination _aidl_out = new ConcurrentCameraIdCombination();
      _aidl_out.readFromParcel(_aidl_source);
      return _aidl_out;
    }
    @Override
    public ConcurrentCameraIdCombination[] newArray(int _aidl_size) {
      return new ConcurrentCameraIdCombination[_aidl_size];
    }
  };
  @Override public final void writeToParcel(android.os.Parcel _aidl_parcel, int _aidl_flag)
  {
    int _aidl_start_pos = _aidl_parcel.dataPosition();
    _aidl_parcel.writeInt(0);
    _aidl_parcel.writeStringList(combination);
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
      combination = _aidl_parcel.createStringArrayList();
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
    return _mask;
  }
}
