/*
 * This file is auto-generated.  DO NOT MODIFY.
 * Using: /tmp/claude-0/sdk/bt35/android-15/aidl --lang=java --structured --stability=vintf --min_sdk_version=30 -I src -o gen src/android/hardware/camera/common/VendorTag.aidl src/android/hardware/camera/common/VendorTagSection.aidl src/android/hardware/camera/common/Status.aidl src/android/hardware/camera/common/CameraResourceCost.aidl src/android/hardware/camera/common/TorchModeStatus.aidl src/android/hardware/camera/common/CameraDeviceStatus.aidl src/android/hardware/camera/common/TagBoundaryId.aidl src/android/hardware/camera/common/CameraMetadataType.aidl src/android/hardware/camera/metadata/ScalerPhysicalCameraMultiResolutionStreamConfigurations.aidl src/android/hardware/camera/metadata/DepthDepthIsExclusive.aidl src/android/hardware/camera/metadata/ControlSceneMode.aidl src/android/hardware/camera/metadata/InfoSupportedBufferManagementVersion.aidl src/android/hardware/camera/metadata/ControlAfTrigger.aidl src/android/hardware/camera/metadata/ControlEffectMode.aidl src/android/hardware/camera/metadata/SensorPixelMode.aidl src/android/hardware/camera/metadata/DepthAvailableDepthStreamConfigurationsMaximumResolution.aidl src/android/hardware/camera/metadata/CameraMetadataSection.aidl src/android/hardware/camera/metadata/ControlAwbLockAvailable.aidl src/android/hardware/camera/metadata/DepthAvailableDepthStreamConfigurations.aidl src/android/hardware/camera/metadata/ControlVideoStabilizationMode.aidl src/android/hardware/camera/metadata/TonemapMode.aidl src/android/hardware/camera/metadata/SensorInfoTimestampSource.aidl src/android/hardware/camera/metadata/StatisticsSceneFlicker.aidl src/android/hardware/camera/metadata/LensState.aidl src/android/hardware/camera/metadata/HeicAvailableHeicStreamConfigurationsMaximumResolution.aidl src/android/hardware/camera/metadata/ScalerCroppingType.aidl src/android/hardware/camera/metadata/LensFacing.aidl src/android/hardware/camera/metadata/QuirksPartialResult.aidl src/android/hardware/camera/metadata/SyncMaxLatency.aidl src/android/hardware/camera/metadata/SyncFrameNumber.aidl src/android/hardware/camera/metadata/FlashMode.aidl src/android/hardware/camera/metadata/ColorCorrectionMode.aidl src/android/hardware/camera/metadata/HeicAvailableHeicStreamConfigurations.aidl src/android/hardware/camera/metadata/StatisticsHistogramMode.aidl src/android/hardware/camera/metadata/ControlAfMode.aidl src/android/hardware/camera/metadata/ControlExtendedSceneMode.aidl src/android/hardware/camera/metadata/CameraMetadataSectionStart.aidl src/android/hardware/camera/metadata/ScalerAvailableFormats.aidl src/android/hardware/camera/metadata/StatisticsSharpnessMapMode.aidl src/android/hardware/camera/metadata/ShadingMode.aidl src/android/hardware/camera/metadata/BlackLevelLock.aidl src/android/hardware/camera/metadata/SensorTestPatternMode.aidl src/android/hardware/camera/metadata/ScalerAvailableStreamConfigurationsMaximumResolution.aidl src/android/hardware/camera/metadata/ScalerAvailableStreamUseCases.aidl src/android/hardware/camera/metadata/ScalerAvailableRecommendedStreamConfigurations.aidl src/android/hardware/camera/metadata/ControlMode.aidl src/android/hardware/camera/metadata/SensorInfoLensShadingApplied.aidl src/android/hardware/camera/metadata/StatisticsOisDataMode.aidl src/android/hardware/camera/metadata/LensPoseReference.aidl src/android/hardware/camera/metadata/ControlAeLockAvailable.aidl src/android/hardware/camera/metadata/LedAvailableLeds.aidl src/android/hardware/camera/metadata/ControlAeAntibandingMode.aidl src/android/hardware/camera/metadata/ScalerRotateAndCrop.aidl src/android/hardware/camera/metadata/ControlAwbMode.aidl src/android/hardware/camera/metadata/StatisticsHotPixelMapMode.aidl src/android/hardware/camera/metadata/SensorRawBinningFactorUsed.aidl src/android/hardware/camera/metadata/LedTransmit.aidl src/android/hardware/camera/metadata/SensorInfoColorFilterArrangement.aidl src/android/hardware/camera/metadata/TonemapPresetCurve.aidl src/android/hardware/camera/metadata/CameraMetadataTag.aidl src/android/hardware/camera/metadata/HotPixelMode.aidl src/android/hardware/camera/metadata/RequestMetadataMode.aidl src/android/hardware/camera/metadata/LensInfoFocusDistanceCalibration.aidl src/android/hardware/camera/metadata/RequestAvailableCapabilities.aidl src/android/hardware/camera/metadata/SensorReferenceIlluminant1.aidl src/android/hardware/camera/metadata/DepthAvailableDynamicDepthStreamConfigurations.aidl src/android/hardware/camera/metadata/FlashInfoAvailable.aidl src/android/hardware/camera/metadata/ControlAfState.aidl src/android/hardware/camera/metadata/ControlAwbLock.aidl src/android/hardware/camera/metadata/DistortionCorrectionMode.aidl src/android/hardware/camera/metadata/AutomotiveLensFacing.aidl src/android/hardware/camera/metadata/RequestAvailableDynamicRangeProfilesMap.aidl src/android/hardware/camera/metadata/DemosaicMode.aidl src/android/hardware/camera/metadata/NoiseReductionMode.aidl src/android/hardware/camera/metadata/ControlAeLock.aidl src/android/hardware/camera/metadata/AutomotiveLocation.aidl src/android/hardware/camera/metadata/ControlAeState.aidl src/android/hardware/camera/metadata/StatisticsFaceDetectMode.aidl src/android/hardware/camera/metadata/ControlAfSceneChange.aidl src/android/hardware/camera/metadata/HeicInfoSupported.aidl src/android/hardware/camera/metadata/ScalerAvailableStreamConfigurations.aidl src/android/hardware/camera/metadata/EdgeMode.aidl src/android/hardware/camera/metadata/FlashState.aidl src/android/hardware/camera/metadata/StatisticsLensShadingMapMode.aidl src/android/hardware/camera/metadata/ColorCorrectionAberrationMode.aidl src/android/hardware/camera/metadata/DepthAvailableDynamicDepthStreamConfigurationsMaximumResolution.aidl src/android/hardware/camera/metadata/InfoSupportedHardwareLevel.aidl src/android/hardware/camera/metadata/ScalerMultiResolutionStreamSupported.aidl src/android/hardware/camera/metadata/ControlCaptureIntent.aidl src/android/hardware/camera/metadata/ControlEnableZsl.aidl src/android/hardware/camera/metadata/LensOpticalStabilizationMode.aidl src/android/hardware/camera/metadata/ControlAePrecaptureTrigger.aidl src/android/hardware/camera/metadata/RequestType.aidl src/android/hardware/camera/metadata/ControlAeMode.aidl src/android/hardware/camera/metadata/ControlAwbState.aidl src/android/hardware/camera/metadata/LogicalMultiCameraSensorSyncType.aidl src/android/hardware/common/MappableFile.aidl src/android/hardware/common/NativeHandle.aidl src/android/hardware/common/fmq/GrantorDescriptor.aidl src/android/hardware/common/fmq/SynchronizedReadWrite.aidl src/android/hardware/common/fmq/MQDescriptor.aidl src/android/hardware/common/fmq/UnsynchronizedWrite.aidl src/android/hardware/common/Ashmem.aidl src/android/hardware/graphics/common/XyColor.aidl src/android/hardware/graphics/common/Smpte2086.aidl src/android/hardware/graphics/common/BufferUsage.aidl src/android/hardware/graphics/common/Transform.aidl src/android/hardware/graphics/common/ChromaSiting.aidl src/android/hardware/graphics/common/PlaneLayout.aidl src/android/hardware/graphics/common/AlphaInterpretation.aidl src/android/hardware/graphics/common/PixelFormat.aidl src/android/hardware/graphics/common/PlaneLayoutComponentType.aidl src/android/hardware/graphics/common/Dataspace.aidl src/android/hardware/graphics/common/FRect.aidl src/android/hardware/graphics/common/HdrConversionCapability.aidl src/android/hardware/graphics/common/Cta861_3.aidl src/android/hardware/graphics/common/BlendMode.aidl src/android/hardware/graphics/common/ColorTransform.aidl src/android/hardware/graphics/common/Hdr.aidl src/android/hardware/graphics/common/DisplayDecorationSupport.aidl src/android/hardware/graphics/common/Interlaced.aidl src/android/hardware/graphics/common/StandardMetadataType.aidl src/android/hardware/graphics/common/Rect.aidl src/android/hardware/graphics/common/HardwareBufferDescription.aidl src/android/hardware/graphics/common/PlaneLayoutComponent.aidl src/android/hardware/graphics/common/Compression.aidl src/android/hardware/graphics/common/Point.aidl src/android/hardware/graphics/common/ExtendableType.aidl src/android/hardware/graphics/common/HardwareBuffer.aidl src/android/hardware/graphics/common/HdrConversionStrategy.aidl
 */
package android.hardware.graphics.common;
/** @hide */
public class PlaneLayout implements android.os.Parcelable
{
  public android.hardware.graphics.common.PlaneLayoutComponent[] components;
  public long offsetInBytes = 0L;
  public long sampleIncrementInBits = 0L;
  public long strideInBytes = 0L;
  public long widthInSamples = 0L;
  public long heightInSamples = 0L;
  public long totalSizeInBytes = 0L;
  public long horizontalSubsampling = 0L;
  public long verticalSubsampling = 0L;
     public final int getStability() { return 0x3f /* PARCELABLE_STABILITY_VINTF (hidden) */; }
  public static final android.os.Parcelable.Creator<PlaneLayout> CREATOR = new android.os.Parcelable.Creator<PlaneLayout>() {
    @Override
    public PlaneLayout createFromParcel(android.os.Parcel _aidl_source) {
      PlaneLayout _aidl_out = new PlaneLayout();
      _aidl_out.readFromParcel(_aidl_source);
      return _aidl_out;
    }
    @Override
    public PlaneLayout[] newArray(int _aidl_size) {
      return new PlaneLayout[_aidl_size];
    }
  };
  @Override public final void writeToParcel(android.os.Parcel _aidl_parcel, int _aidl_flag)
  {
    int _aidl_start_pos = _aidl_parcel.dataPosition();
    _aidl_parcel.writeInt(0);
    _aidl_parcel.writeTypedArray(components, _aidl_flag);
    _aidl_parcel.writeLong(offsetInBytes);
    _aidl_parcel.writeLong(sampleIncrementInBits);
    _aidl_parcel.writeLong(strideInBytes);
    _aidl_parcel.writeLong(widthInSamples);
    _aidl_parcel.writeLong(heightInSamples);
    _aidl_parcel.writeLong(totalSizeInBytes);
    _aidl_parcel.writeLong(horizontalSubsampling);
    _aidl_parcel.writeLong(verticalSubsampling);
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
      components = _aidl_parcel.createTypedArray(android.hardware.graphics.common.PlaneLayoutComponent.CREATOR);
      if (_aidl_parcel.dataPosition() - _aidl_start_pos >= _aidl_parcelable_size) return;
      offsetInBytes = _aidl_parcel.readLong();
      if (_aidl_parcel.dataPosition() - _aidl_start_pos >= _aidl_parcelable_size) return;
      sampleIncrementInBits = _aidl_parcel.readLong();
      if (_aidl_parcel.dataPosition() - _aidl_start_pos >= _aidl_parcelable_size) return;
      strideInBytes = _aidl_parcel.readLong();
      if (_aidl_parcel.dataPosition() - _aidl_start_pos >= _aidl_parcelable_size) return;
      widthInSamples = _aidl_parcel.readLong();
      if (_aidl_parcel.dataPosition() - _aidl_start_pos >= _aidl_parcelable_size) return;
      heightInSamples = _aidl_parcel.readLong();
      if (_aidl_parcel.dataPosition() - _aidl_start_pos >= _aidl_parcelable_size) return;
      totalSizeInBytes = _aidl_parcel.readLong();
      if (_aidl_parcel.dataPosition() - _aidl_start_pos >= _aidl_parcelable_size) return;
      horizontalSubsampling = _aidl_parcel.readLong();
      if (_aidl_parcel.dataPosition() - _aidl_start_pos >= _aidl_parcelable_size) return;
      verticalSubsampling = _aidl_parcel.readLong();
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
    _mask |= describeContents(components);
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
