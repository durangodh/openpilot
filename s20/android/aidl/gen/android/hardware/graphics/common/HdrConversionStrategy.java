/*
 * This file is auto-generated.  DO NOT MODIFY.
 * Using: /tmp/claude-0/sdk/bt35/android-15/aidl --lang=java --structured --stability=vintf --min_sdk_version=30 -I src -o gen src/android/hardware/camera/common/VendorTag.aidl src/android/hardware/camera/common/VendorTagSection.aidl src/android/hardware/camera/common/Status.aidl src/android/hardware/camera/common/CameraResourceCost.aidl src/android/hardware/camera/common/TorchModeStatus.aidl src/android/hardware/camera/common/CameraDeviceStatus.aidl src/android/hardware/camera/common/TagBoundaryId.aidl src/android/hardware/camera/common/CameraMetadataType.aidl src/android/hardware/camera/metadata/ScalerPhysicalCameraMultiResolutionStreamConfigurations.aidl src/android/hardware/camera/metadata/DepthDepthIsExclusive.aidl src/android/hardware/camera/metadata/ControlSceneMode.aidl src/android/hardware/camera/metadata/InfoSupportedBufferManagementVersion.aidl src/android/hardware/camera/metadata/ControlAfTrigger.aidl src/android/hardware/camera/metadata/ControlEffectMode.aidl src/android/hardware/camera/metadata/SensorPixelMode.aidl src/android/hardware/camera/metadata/DepthAvailableDepthStreamConfigurationsMaximumResolution.aidl src/android/hardware/camera/metadata/CameraMetadataSection.aidl src/android/hardware/camera/metadata/ControlAwbLockAvailable.aidl src/android/hardware/camera/metadata/DepthAvailableDepthStreamConfigurations.aidl src/android/hardware/camera/metadata/ControlVideoStabilizationMode.aidl src/android/hardware/camera/metadata/TonemapMode.aidl src/android/hardware/camera/metadata/SensorInfoTimestampSource.aidl src/android/hardware/camera/metadata/StatisticsSceneFlicker.aidl src/android/hardware/camera/metadata/LensState.aidl src/android/hardware/camera/metadata/HeicAvailableHeicStreamConfigurationsMaximumResolution.aidl src/android/hardware/camera/metadata/ScalerCroppingType.aidl src/android/hardware/camera/metadata/LensFacing.aidl src/android/hardware/camera/metadata/QuirksPartialResult.aidl src/android/hardware/camera/metadata/SyncMaxLatency.aidl src/android/hardware/camera/metadata/SyncFrameNumber.aidl src/android/hardware/camera/metadata/FlashMode.aidl src/android/hardware/camera/metadata/ColorCorrectionMode.aidl src/android/hardware/camera/metadata/HeicAvailableHeicStreamConfigurations.aidl src/android/hardware/camera/metadata/StatisticsHistogramMode.aidl src/android/hardware/camera/metadata/ControlAfMode.aidl src/android/hardware/camera/metadata/ControlExtendedSceneMode.aidl src/android/hardware/camera/metadata/CameraMetadataSectionStart.aidl src/android/hardware/camera/metadata/ScalerAvailableFormats.aidl src/android/hardware/camera/metadata/StatisticsSharpnessMapMode.aidl src/android/hardware/camera/metadata/ShadingMode.aidl src/android/hardware/camera/metadata/BlackLevelLock.aidl src/android/hardware/camera/metadata/SensorTestPatternMode.aidl src/android/hardware/camera/metadata/ScalerAvailableStreamConfigurationsMaximumResolution.aidl src/android/hardware/camera/metadata/ScalerAvailableStreamUseCases.aidl src/android/hardware/camera/metadata/ScalerAvailableRecommendedStreamConfigurations.aidl src/android/hardware/camera/metadata/ControlMode.aidl src/android/hardware/camera/metadata/SensorInfoLensShadingApplied.aidl src/android/hardware/camera/metadata/StatisticsOisDataMode.aidl src/android/hardware/camera/metadata/LensPoseReference.aidl src/android/hardware/camera/metadata/ControlAeLockAvailable.aidl src/android/hardware/camera/metadata/LedAvailableLeds.aidl src/android/hardware/camera/metadata/ControlAeAntibandingMode.aidl src/android/hardware/camera/metadata/ScalerRotateAndCrop.aidl src/android/hardware/camera/metadata/ControlAwbMode.aidl src/android/hardware/camera/metadata/StatisticsHotPixelMapMode.aidl src/android/hardware/camera/metadata/SensorRawBinningFactorUsed.aidl src/android/hardware/camera/metadata/LedTransmit.aidl src/android/hardware/camera/metadata/SensorInfoColorFilterArrangement.aidl src/android/hardware/camera/metadata/TonemapPresetCurve.aidl src/android/hardware/camera/metadata/CameraMetadataTag.aidl src/android/hardware/camera/metadata/HotPixelMode.aidl src/android/hardware/camera/metadata/RequestMetadataMode.aidl src/android/hardware/camera/metadata/LensInfoFocusDistanceCalibration.aidl src/android/hardware/camera/metadata/RequestAvailableCapabilities.aidl src/android/hardware/camera/metadata/SensorReferenceIlluminant1.aidl src/android/hardware/camera/metadata/DepthAvailableDynamicDepthStreamConfigurations.aidl src/android/hardware/camera/metadata/FlashInfoAvailable.aidl src/android/hardware/camera/metadata/ControlAfState.aidl src/android/hardware/camera/metadata/ControlAwbLock.aidl src/android/hardware/camera/metadata/DistortionCorrectionMode.aidl src/android/hardware/camera/metadata/AutomotiveLensFacing.aidl src/android/hardware/camera/metadata/RequestAvailableDynamicRangeProfilesMap.aidl src/android/hardware/camera/metadata/DemosaicMode.aidl src/android/hardware/camera/metadata/NoiseReductionMode.aidl src/android/hardware/camera/metadata/ControlAeLock.aidl src/android/hardware/camera/metadata/AutomotiveLocation.aidl src/android/hardware/camera/metadata/ControlAeState.aidl src/android/hardware/camera/metadata/StatisticsFaceDetectMode.aidl src/android/hardware/camera/metadata/ControlAfSceneChange.aidl src/android/hardware/camera/metadata/HeicInfoSupported.aidl src/android/hardware/camera/metadata/ScalerAvailableStreamConfigurations.aidl src/android/hardware/camera/metadata/EdgeMode.aidl src/android/hardware/camera/metadata/FlashState.aidl src/android/hardware/camera/metadata/StatisticsLensShadingMapMode.aidl src/android/hardware/camera/metadata/ColorCorrectionAberrationMode.aidl src/android/hardware/camera/metadata/DepthAvailableDynamicDepthStreamConfigurationsMaximumResolution.aidl src/android/hardware/camera/metadata/InfoSupportedHardwareLevel.aidl src/android/hardware/camera/metadata/ScalerMultiResolutionStreamSupported.aidl src/android/hardware/camera/metadata/ControlCaptureIntent.aidl src/android/hardware/camera/metadata/ControlEnableZsl.aidl src/android/hardware/camera/metadata/LensOpticalStabilizationMode.aidl src/android/hardware/camera/metadata/ControlAePrecaptureTrigger.aidl src/android/hardware/camera/metadata/RequestType.aidl src/android/hardware/camera/metadata/ControlAeMode.aidl src/android/hardware/camera/metadata/ControlAwbState.aidl src/android/hardware/camera/metadata/LogicalMultiCameraSensorSyncType.aidl src/android/hardware/common/MappableFile.aidl src/android/hardware/common/NativeHandle.aidl src/android/hardware/common/fmq/GrantorDescriptor.aidl src/android/hardware/common/fmq/SynchronizedReadWrite.aidl src/android/hardware/common/fmq/MQDescriptor.aidl src/android/hardware/common/fmq/UnsynchronizedWrite.aidl src/android/hardware/common/Ashmem.aidl src/android/hardware/graphics/common/XyColor.aidl src/android/hardware/graphics/common/Smpte2086.aidl src/android/hardware/graphics/common/BufferUsage.aidl src/android/hardware/graphics/common/Transform.aidl src/android/hardware/graphics/common/ChromaSiting.aidl src/android/hardware/graphics/common/PlaneLayout.aidl src/android/hardware/graphics/common/AlphaInterpretation.aidl src/android/hardware/graphics/common/PixelFormat.aidl src/android/hardware/graphics/common/PlaneLayoutComponentType.aidl src/android/hardware/graphics/common/Dataspace.aidl src/android/hardware/graphics/common/FRect.aidl src/android/hardware/graphics/common/HdrConversionCapability.aidl src/android/hardware/graphics/common/Cta861_3.aidl src/android/hardware/graphics/common/BlendMode.aidl src/android/hardware/graphics/common/ColorTransform.aidl src/android/hardware/graphics/common/Hdr.aidl src/android/hardware/graphics/common/DisplayDecorationSupport.aidl src/android/hardware/graphics/common/Interlaced.aidl src/android/hardware/graphics/common/StandardMetadataType.aidl src/android/hardware/graphics/common/Rect.aidl src/android/hardware/graphics/common/HardwareBufferDescription.aidl src/android/hardware/graphics/common/PlaneLayoutComponent.aidl src/android/hardware/graphics/common/Compression.aidl src/android/hardware/graphics/common/Point.aidl src/android/hardware/graphics/common/ExtendableType.aidl src/android/hardware/graphics/common/HardwareBuffer.aidl src/android/hardware/graphics/common/HdrConversionStrategy.aidl
 */
package android.hardware.graphics.common;
public final class HdrConversionStrategy implements android.os.Parcelable {
  // tags for union fields
  public final static int passthrough = 0;  // boolean passthrough;
  public final static int autoAllowedHdrTypes = 1;  // android.hardware.graphics.common.Hdr[] autoAllowedHdrTypes;
  public final static int forceHdrConversion = 2;  // android.hardware.graphics.common.Hdr forceHdrConversion;

  private int _tag;
  private Object _value;

  public HdrConversionStrategy() {
    boolean _value = true;
    this._tag = passthrough;
    this._value = _value;
  }

  private HdrConversionStrategy(android.os.Parcel _aidl_parcel) {
    readFromParcel(_aidl_parcel);
  }

  private HdrConversionStrategy(int _tag, Object _value) {
    this._tag = _tag;
    this._value = _value;
  }

  public int getTag() {
    return _tag;
  }

  // boolean passthrough;

  public static HdrConversionStrategy passthrough(boolean _value) {
    return new HdrConversionStrategy(passthrough, _value);
  }

  public boolean getPassthrough() {
    _assertTag(passthrough);
    return (boolean) _value;
  }

  public void setPassthrough(boolean _value) {
    _set(passthrough, _value);
  }

  // android.hardware.graphics.common.Hdr[] autoAllowedHdrTypes;

  public static HdrConversionStrategy autoAllowedHdrTypes(int[] _value) {
    return new HdrConversionStrategy(autoAllowedHdrTypes, _value);
  }

  public int[] getAutoAllowedHdrTypes() {
    _assertTag(autoAllowedHdrTypes);
    return (int[]) _value;
  }

  public void setAutoAllowedHdrTypes(int[] _value) {
    _set(autoAllowedHdrTypes, _value);
  }

  // android.hardware.graphics.common.Hdr forceHdrConversion;

  public static HdrConversionStrategy forceHdrConversion(int _value) {
    return new HdrConversionStrategy(forceHdrConversion, _value);
  }

  public int getForceHdrConversion() {
    _assertTag(forceHdrConversion);
    return (int) _value;
  }

  public void setForceHdrConversion(int _value) {
    _set(forceHdrConversion, _value);
  }

    public final int getStability() {
    return 0x3f /* PARCELABLE_STABILITY_VINTF (hidden) */;
  }

  public static final android.os.Parcelable.Creator<HdrConversionStrategy> CREATOR = new android.os.Parcelable.Creator<HdrConversionStrategy>() {
    @Override
    public HdrConversionStrategy createFromParcel(android.os.Parcel _aidl_source) {
      return new HdrConversionStrategy(_aidl_source);
    }
    @Override
    public HdrConversionStrategy[] newArray(int _aidl_size) {
      return new HdrConversionStrategy[_aidl_size];
    }
  };

  @Override
  public final void writeToParcel(android.os.Parcel _aidl_parcel, int _aidl_flag) {
    _aidl_parcel.writeInt(_tag);
    switch (_tag) {
    case passthrough:
      _aidl_parcel.writeBoolean(getPassthrough());
      break;
    case autoAllowedHdrTypes:
      _aidl_parcel.writeIntArray(getAutoAllowedHdrTypes());
      break;
    case forceHdrConversion:
      _aidl_parcel.writeInt(getForceHdrConversion());
      break;
    }
  }

  public void readFromParcel(android.os.Parcel _aidl_parcel) {
    int _aidl_tag;
    _aidl_tag = _aidl_parcel.readInt();
    switch (_aidl_tag) {
    case passthrough: {
      boolean _aidl_value;
      _aidl_value = _aidl_parcel.readBoolean();
      _set(_aidl_tag, _aidl_value);
      return; }
    case autoAllowedHdrTypes: {
      int[] _aidl_value;
      _aidl_value = _aidl_parcel.createIntArray();
      _set(_aidl_tag, _aidl_value);
      return; }
    case forceHdrConversion: {
      int _aidl_value;
      _aidl_value = _aidl_parcel.readInt();
      _set(_aidl_tag, _aidl_value);
      return; }
    }
    throw new IllegalArgumentException("union: unknown tag: " + _aidl_tag);
  }

  @Override
  public int describeContents() {
    int _mask = 0;
    switch (getTag()) {
    }
    return _mask;
  }

  private void _assertTag(int tag) {
    if (getTag() != tag) {
      throw new IllegalStateException("bad access: " + _tagString(tag) + ", " + _tagString(getTag()) + " is available.");
    }
  }

  private String _tagString(int _tag) {
    switch (_tag) {
    case passthrough: return "passthrough";
    case autoAllowedHdrTypes: return "autoAllowedHdrTypes";
    case forceHdrConversion: return "forceHdrConversion";
    }
    throw new IllegalStateException("unknown field: " + _tag);
  }

  private void _set(int _tag, Object _value) {
    this._tag = _tag;
    this._value = _value;
  }
  public static @interface Tag {
    public static final int passthrough = 0;
    public static final int autoAllowedHdrTypes = 1;
    public static final int forceHdrConversion = 2;
  }
}
