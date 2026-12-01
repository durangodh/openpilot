/*
 * This file is auto-generated.  DO NOT MODIFY.
 * Using: /tmp/claude-0/sdk/bt35/android-15/aidl --lang=java --structured --stability=vintf --min_sdk_version=30 -I src -o gen src/android/hardware/camera/common/VendorTag.aidl src/android/hardware/camera/common/VendorTagSection.aidl src/android/hardware/camera/common/Status.aidl src/android/hardware/camera/common/CameraResourceCost.aidl src/android/hardware/camera/common/TorchModeStatus.aidl src/android/hardware/camera/common/CameraDeviceStatus.aidl src/android/hardware/camera/common/TagBoundaryId.aidl src/android/hardware/camera/common/CameraMetadataType.aidl src/android/hardware/camera/metadata/ScalerPhysicalCameraMultiResolutionStreamConfigurations.aidl src/android/hardware/camera/metadata/DepthDepthIsExclusive.aidl src/android/hardware/camera/metadata/ControlSceneMode.aidl src/android/hardware/camera/metadata/InfoSupportedBufferManagementVersion.aidl src/android/hardware/camera/metadata/ControlAfTrigger.aidl src/android/hardware/camera/metadata/ControlEffectMode.aidl src/android/hardware/camera/metadata/SensorPixelMode.aidl src/android/hardware/camera/metadata/DepthAvailableDepthStreamConfigurationsMaximumResolution.aidl src/android/hardware/camera/metadata/CameraMetadataSection.aidl src/android/hardware/camera/metadata/ControlAwbLockAvailable.aidl src/android/hardware/camera/metadata/DepthAvailableDepthStreamConfigurations.aidl src/android/hardware/camera/metadata/ControlVideoStabilizationMode.aidl src/android/hardware/camera/metadata/TonemapMode.aidl src/android/hardware/camera/metadata/SensorInfoTimestampSource.aidl src/android/hardware/camera/metadata/StatisticsSceneFlicker.aidl src/android/hardware/camera/metadata/LensState.aidl src/android/hardware/camera/metadata/HeicAvailableHeicStreamConfigurationsMaximumResolution.aidl src/android/hardware/camera/metadata/ScalerCroppingType.aidl src/android/hardware/camera/metadata/LensFacing.aidl src/android/hardware/camera/metadata/QuirksPartialResult.aidl src/android/hardware/camera/metadata/SyncMaxLatency.aidl src/android/hardware/camera/metadata/SyncFrameNumber.aidl src/android/hardware/camera/metadata/FlashMode.aidl src/android/hardware/camera/metadata/ColorCorrectionMode.aidl src/android/hardware/camera/metadata/HeicAvailableHeicStreamConfigurations.aidl src/android/hardware/camera/metadata/StatisticsHistogramMode.aidl src/android/hardware/camera/metadata/ControlAfMode.aidl src/android/hardware/camera/metadata/ControlExtendedSceneMode.aidl src/android/hardware/camera/metadata/CameraMetadataSectionStart.aidl src/android/hardware/camera/metadata/ScalerAvailableFormats.aidl src/android/hardware/camera/metadata/StatisticsSharpnessMapMode.aidl src/android/hardware/camera/metadata/ShadingMode.aidl src/android/hardware/camera/metadata/BlackLevelLock.aidl src/android/hardware/camera/metadata/SensorTestPatternMode.aidl src/android/hardware/camera/metadata/ScalerAvailableStreamConfigurationsMaximumResolution.aidl src/android/hardware/camera/metadata/ScalerAvailableStreamUseCases.aidl src/android/hardware/camera/metadata/ScalerAvailableRecommendedStreamConfigurations.aidl src/android/hardware/camera/metadata/ControlMode.aidl src/android/hardware/camera/metadata/SensorInfoLensShadingApplied.aidl src/android/hardware/camera/metadata/StatisticsOisDataMode.aidl src/android/hardware/camera/metadata/LensPoseReference.aidl src/android/hardware/camera/metadata/ControlAeLockAvailable.aidl src/android/hardware/camera/metadata/LedAvailableLeds.aidl src/android/hardware/camera/metadata/ControlAeAntibandingMode.aidl src/android/hardware/camera/metadata/ScalerRotateAndCrop.aidl src/android/hardware/camera/metadata/ControlAwbMode.aidl src/android/hardware/camera/metadata/StatisticsHotPixelMapMode.aidl src/android/hardware/camera/metadata/SensorRawBinningFactorUsed.aidl src/android/hardware/camera/metadata/LedTransmit.aidl src/android/hardware/camera/metadata/SensorInfoColorFilterArrangement.aidl src/android/hardware/camera/metadata/TonemapPresetCurve.aidl src/android/hardware/camera/metadata/CameraMetadataTag.aidl src/android/hardware/camera/metadata/HotPixelMode.aidl src/android/hardware/camera/metadata/RequestMetadataMode.aidl src/android/hardware/camera/metadata/LensInfoFocusDistanceCalibration.aidl src/android/hardware/camera/metadata/RequestAvailableCapabilities.aidl src/android/hardware/camera/metadata/SensorReferenceIlluminant1.aidl src/android/hardware/camera/metadata/DepthAvailableDynamicDepthStreamConfigurations.aidl src/android/hardware/camera/metadata/FlashInfoAvailable.aidl src/android/hardware/camera/metadata/ControlAfState.aidl src/android/hardware/camera/metadata/ControlAwbLock.aidl src/android/hardware/camera/metadata/DistortionCorrectionMode.aidl src/android/hardware/camera/metadata/AutomotiveLensFacing.aidl src/android/hardware/camera/metadata/RequestAvailableDynamicRangeProfilesMap.aidl src/android/hardware/camera/metadata/DemosaicMode.aidl src/android/hardware/camera/metadata/NoiseReductionMode.aidl src/android/hardware/camera/metadata/ControlAeLock.aidl src/android/hardware/camera/metadata/AutomotiveLocation.aidl src/android/hardware/camera/metadata/ControlAeState.aidl src/android/hardware/camera/metadata/StatisticsFaceDetectMode.aidl src/android/hardware/camera/metadata/ControlAfSceneChange.aidl src/android/hardware/camera/metadata/HeicInfoSupported.aidl src/android/hardware/camera/metadata/ScalerAvailableStreamConfigurations.aidl src/android/hardware/camera/metadata/EdgeMode.aidl src/android/hardware/camera/metadata/FlashState.aidl src/android/hardware/camera/metadata/StatisticsLensShadingMapMode.aidl src/android/hardware/camera/metadata/ColorCorrectionAberrationMode.aidl src/android/hardware/camera/metadata/DepthAvailableDynamicDepthStreamConfigurationsMaximumResolution.aidl src/android/hardware/camera/metadata/InfoSupportedHardwareLevel.aidl src/android/hardware/camera/metadata/ScalerMultiResolutionStreamSupported.aidl src/android/hardware/camera/metadata/ControlCaptureIntent.aidl src/android/hardware/camera/metadata/ControlEnableZsl.aidl src/android/hardware/camera/metadata/LensOpticalStabilizationMode.aidl src/android/hardware/camera/metadata/ControlAePrecaptureTrigger.aidl src/android/hardware/camera/metadata/RequestType.aidl src/android/hardware/camera/metadata/ControlAeMode.aidl src/android/hardware/camera/metadata/ControlAwbState.aidl src/android/hardware/camera/metadata/LogicalMultiCameraSensorSyncType.aidl src/android/hardware/common/MappableFile.aidl src/android/hardware/common/NativeHandle.aidl src/android/hardware/common/fmq/GrantorDescriptor.aidl src/android/hardware/common/fmq/SynchronizedReadWrite.aidl src/android/hardware/common/fmq/MQDescriptor.aidl src/android/hardware/common/fmq/UnsynchronizedWrite.aidl src/android/hardware/common/Ashmem.aidl src/android/hardware/graphics/common/XyColor.aidl src/android/hardware/graphics/common/Smpte2086.aidl src/android/hardware/graphics/common/BufferUsage.aidl src/android/hardware/graphics/common/Transform.aidl src/android/hardware/graphics/common/ChromaSiting.aidl src/android/hardware/graphics/common/PlaneLayout.aidl src/android/hardware/graphics/common/AlphaInterpretation.aidl src/android/hardware/graphics/common/PixelFormat.aidl src/android/hardware/graphics/common/PlaneLayoutComponentType.aidl src/android/hardware/graphics/common/Dataspace.aidl src/android/hardware/graphics/common/FRect.aidl src/android/hardware/graphics/common/HdrConversionCapability.aidl src/android/hardware/graphics/common/Cta861_3.aidl src/android/hardware/graphics/common/BlendMode.aidl src/android/hardware/graphics/common/ColorTransform.aidl src/android/hardware/graphics/common/Hdr.aidl src/android/hardware/graphics/common/DisplayDecorationSupport.aidl src/android/hardware/graphics/common/Interlaced.aidl src/android/hardware/graphics/common/StandardMetadataType.aidl src/android/hardware/graphics/common/Rect.aidl src/android/hardware/graphics/common/HardwareBufferDescription.aidl src/android/hardware/graphics/common/PlaneLayoutComponent.aidl src/android/hardware/graphics/common/Compression.aidl src/android/hardware/graphics/common/Point.aidl src/android/hardware/graphics/common/ExtendableType.aidl src/android/hardware/graphics/common/HardwareBuffer.aidl src/android/hardware/graphics/common/HdrConversionStrategy.aidl
 */
package android.hardware.graphics.common;
/** @hide */
public @interface Dataspace {
  public static final int UNKNOWN = 0;
  public static final int ARBITRARY = 1;
  public static final int STANDARD_SHIFT = 16;
  public static final int STANDARD_MASK = 4128768;
  public static final int STANDARD_UNSPECIFIED = 0;
  public static final int STANDARD_BT709 = 65536;
  public static final int STANDARD_BT601_625 = 131072;
  public static final int STANDARD_BT601_625_UNADJUSTED = 196608;
  public static final int STANDARD_BT601_525 = 262144;
  public static final int STANDARD_BT601_525_UNADJUSTED = 327680;
  public static final int STANDARD_BT2020 = 393216;
  public static final int STANDARD_BT2020_CONSTANT_LUMINANCE = 458752;
  public static final int STANDARD_BT470M = 524288;
  public static final int STANDARD_FILM = 589824;
  public static final int STANDARD_DCI_P3 = 655360;
  public static final int STANDARD_ADOBE_RGB = 720896;
  public static final int TRANSFER_SHIFT = 22;
  public static final int TRANSFER_MASK = 130023424;
  public static final int TRANSFER_UNSPECIFIED = 0;
  public static final int TRANSFER_LINEAR = 4194304;
  public static final int TRANSFER_SRGB = 8388608;
  public static final int TRANSFER_SMPTE_170M = 12582912;
  public static final int TRANSFER_GAMMA2_2 = 16777216;
  public static final int TRANSFER_GAMMA2_6 = 20971520;
  public static final int TRANSFER_GAMMA2_8 = 25165824;
  public static final int TRANSFER_ST2084 = 29360128;
  public static final int TRANSFER_HLG = 33554432;
  public static final int RANGE_SHIFT = 27;
  public static final int RANGE_MASK = 939524096;
  public static final int RANGE_UNSPECIFIED = 0;
  public static final int RANGE_FULL = 134217728;
  public static final int RANGE_LIMITED = 268435456;
  public static final int RANGE_EXTENDED = 402653184;
  public static final int SRGB_LINEAR = 138477568;
  public static final int SCRGB_LINEAR = 406913024;
  public static final int SRGB = 142671872;
  public static final int SCRGB = 411107328;
  public static final int JFIF = 146931712;
  public static final int BT601_625 = 281149440;
  public static final int BT601_525 = 281280512;
  public static final int BT709 = 281083904;
  public static final int DCI_P3_LINEAR = 139067392;
  public static final int DCI_P3 = 155844608;
  public static final int DISPLAY_P3_LINEAR = 139067392;
  public static final int DISPLAY_P3 = 143261696;
  public static final int ADOBE_RGB = 151715840;
  public static final int BT2020_LINEAR = 138805248;
  public static final int BT2020 = 147193856;
  public static final int BT2020_PQ = 163971072;
  public static final int DEPTH = 4096;
  public static final int SENSOR = 4097;
  public static final int BT2020_ITU = 281411584;
  public static final int BT2020_ITU_PQ = 298188800;
  public static final int BT2020_ITU_HLG = 302383104;
  public static final int BT2020_HLG = 168165376;
  public static final int DISPLAY_BT2020 = 142999552;
  public static final int DYNAMIC_DEPTH = 4098;
  public static final int JPEG_APP_SEGMENTS = 4099;
  public static final int HEIF = 4100;
  public static final int JPEG_R = 4101;
  public static final int BT709_FULL_RANGE = 146866176;
}
