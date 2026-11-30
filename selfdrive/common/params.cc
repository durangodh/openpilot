#include "selfdrive/common/params.h"

#include <dirent.h>
#include <sys/file.h>

#include <algorithm>
#include <csignal>
#include <unordered_map>

#include "selfdrive/common/swaglog.h"
#include "selfdrive/common/util.h"
#include "selfdrive/hardware/hw.h"

namespace {

volatile sig_atomic_t params_do_exit = 0;
void params_sig_handler(int signal) {
  params_do_exit = 1;
}

int fsync_dir(const std::string &path) {
  int result = -1;
  int fd = HANDLE_EINTR(open(path.c_str(), O_RDONLY, 0755));
  if (fd >= 0) {
    result = fsync(fd);
    close(fd);
  }
  return result;
}

bool create_params_path(const std::string &param_path, const std::string &key_path) {
  // Make sure params path exists
  if (!util::file_exists(param_path) && !util::create_directories(param_path, 0775)) {
    return false;
  }

  // See if the symlink exists, otherwise create it
  if (!util::file_exists(key_path)) {
    // 1) Create temp folder
    // 2) Symlink it to temp link
    // 3) Move symlink to <params>/d

    std::string tmp_path = param_path + "/.tmp_XXXXXX";
    // this should be OK since mkdtemp just replaces characters in place
    char *tmp_dir = mkdtemp((char *)tmp_path.c_str());
    if (tmp_dir == NULL) {
      return false;
    }

    std::string link_path = std::string(tmp_dir) + ".link";
    if (symlink(tmp_dir, link_path.c_str()) != 0) {
      return false;
    }

    // don't return false if it has been created by other
    if (rename(link_path.c_str(), key_path.c_str()) != 0 && errno != EEXIST) {
      return false;
    }
  }

  return true;
}

std::string ensure_params_path(const std::string &path = {}) {
  std::string params_path = path.empty() ? Path::params() : path;
  if (!create_params_path(params_path, params_path + "/d")) {
    throw std::runtime_error(util::string_format("Failed to ensure params path, errno=%d", errno));
  }
  return params_path;
}

class FileLock {
public:
  FileLock(const std::string &fn) {
    fd_ = HANDLE_EINTR(open(fn.c_str(), O_CREAT, 0775));
    if (fd_ < 0 || HANDLE_EINTR(flock(fd_, LOCK_EX)) < 0) {
      LOGE("Failed to lock file %s, errno=%d", fn.c_str(), errno);
    }
  }
  ~FileLock() { close(fd_); }

private:
  int fd_ = -1;
};

std::unordered_map<std::string, uint32_t> keys = {
    {"AccessToken", CLEAR_ON_MANAGER_START | DONT_LOG},
    {"AthenadPid", PERSISTENT},
    {"AthenadUploadQueue", PERSISTENT},
    {"AutoGasTokSpeed", PERSISTENT},
    {"AutoGasCancelSpeed", PERSISTENT},
    {"AutoGasTapSpeedIncrement", PERSISTENT},
    {"SpeedFromPCM", PERSISTENT},
    {"AutoSpeedUptoRoadSpeedLimit", PERSISTENT},
    {"AutoRoadSpeedAdjust", PERSISTENT},
    {"AutoRoadSpeedLimitOffset", PERSISTENT},
    {"AutoNaviSpeedCtrlEnd", PERSISTENT},
    {"AutoNaviSpeedReleaseDist", PERSISTENT},  // 카메라 앞 감속 해제 거리 m (default 0)
    {"AutoCurveSpeedDecelRate", PERSISTENT},   // 경로 커브 감속 세기 x0.01 m/s² (0=카메라 값 공용)
    {"AutoNaviSpeedBumpTime", PERSISTENT},
    {"AutoNaviSpeedBumpSpeed", PERSISTENT},
    {"AutoNaviSpeedSafetyFactor", PERSISTENT},
    {"AutoNaviSectionBoost", PERSISTENT},      // 구간단속 보상 가속 상한 km/h (0=off)
    {"CruiseButtonMode", PERSISTENT},
    {"CruiseSpeedUnit", PERSISTENT},
    {"CruiseSpeedUnitBasic", PERSISTENT},
    {"CruiseButtonLongDelay", PERSISTENT},
    {"CruiseSpeed1", PERSISTENT},
    {"CruiseSpeed2", PERSISTENT},
    {"CruiseSpeed3", PERSISTENT},
    {"CruiseSpeed4", PERSISTENT},
    {"CruiseSpeed5", PERSISTENT},
    {"AutoGasResumeGuard", PERSISTENT},            // 가속페달 재개 안전조건 (깜빡이/근접 앞차)   // 도로제한속도 대비 자동증속 상한(%), 0=off
    {"AutoResumeFromGas", PERSISTENT},
    {"AutoResumeFromGasSpeedMode", PERSISTENT},
    {"AutoResumeFromBrakeRelease", PERSISTENT},
    {"AutoResumeFromBrakeCarSpeed", PERSISTENT},
    {"AutoResumeFromBrakeReleaseDist", PERSISTENT},
    {"CalibrationParams", PERSISTENT},
    {"CarBatteryCapacity", PERSISTENT},
    {"CarParams", CLEAR_ON_MANAGER_START | CLEAR_ON_IGNITION_ON},
    {"CarParamsCache", CLEAR_ON_MANAGER_START},
    {"CarParamsPersistent", PERSISTENT},
    {"CarVin", CLEAR_ON_MANAGER_START | CLEAR_ON_IGNITION_ON},
    {"CellularUnmetered", PERSISTENT},
    {"CompletedTrainingVersion", PERSISTENT},
    {"ControlsReady", CLEAR_ON_MANAGER_START | CLEAR_ON_IGNITION_ON},
    {"CurrentRoute", CLEAR_ON_MANAGER_START | CLEAR_ON_IGNITION_ON},
    {"DisablePowerDown", PERSISTENT},
    {"ExperimentalLongitudinalEnabled", PERSISTENT}, // WARNING: THIS MAY DISABLE AEB
    {"DisableUpdates", PERSISTENT},
    {"DisengageOnAccelerator", PERSISTENT},
    {"DongleId", PERSISTENT},
    {"DoReboot", CLEAR_ON_MANAGER_START},
    {"DoShutdown", CLEAR_ON_MANAGER_START},
    {"DoUninstall", CLEAR_ON_MANAGER_START},
    {"ExperimentalMode", PERSISTENT},
    {"EnableWideCamera", CLEAR_ON_MANAGER_START},
    {"ForcePowerDown", CLEAR_ON_MANAGER_START},
    {"GitBranch", PERSISTENT},
    {"GitCommit", PERSISTENT},
    {"GitDiff", PERSISTENT},
    {"GithubSshKeys", PERSISTENT},
    {"GithubUsername", PERSISTENT},
    {"GitRemote", PERSISTENT},
    {"GsmApn", PERSISTENT},
    {"GsmRoaming", PERSISTENT},
    {"HardwareSerial", PERSISTENT},
    {"HasAcceptedTerms", PERSISTENT},
    {"IMEI", PERSISTENT},
    {"InstallDate", PERSISTENT},
    {"IsDriverViewEnabled", CLEAR_ON_MANAGER_START},
    {"IsEngaged", PERSISTENT},
    {"IsLdwEnabled", PERSISTENT},
    {"IsMetric", PERSISTENT},
    {"IsOffroad", CLEAR_ON_MANAGER_START},
    {"IsOnroad", PERSISTENT},
    {"IsRHD", PERSISTENT},
    {"IsTakingSnapshot", CLEAR_ON_MANAGER_START},
    {"IsUpdateAvailable", CLEAR_ON_MANAGER_START},
    {"JoystickDebugMode", CLEAR_ON_MANAGER_START | CLEAR_ON_IGNITION_OFF},
    {"LastAthenaPingTime", CLEAR_ON_MANAGER_START},
    {"LastGPSPosition", PERSISTENT},
    {"LastManagerExitReason", CLEAR_ON_MANAGER_START},
    {"LastPeripheralPandaType", PERSISTENT},
    {"LastPowerDropDetected", CLEAR_ON_MANAGER_START},
    {"LastSystemShutdown", CLEAR_ON_MANAGER_START},
    {"LastUpdateException", PERSISTENT},
    {"LastUpdateTime", PERSISTENT},
    {"LiveParameters", PERSISTENT},
    {"LiveTorqueCarParams", PERSISTENT | DONT_LOG},
    {"LiveTorqueParameters", PERSISTENT | DONT_LOG},
    {"MapboxToken", PERSISTENT | DONT_LOG},
    {"NavDestination", CLEAR_ON_MANAGER_START | CLEAR_ON_IGNITION_OFF},
    {"NavSettingTime24h", PERSISTENT},
    {"NavdRender", PERSISTENT},
    {"OpenpilotEnabledToggle", PERSISTENT},
    {"PandaHeartbeatLost", CLEAR_ON_MANAGER_START | CLEAR_ON_IGNITION_OFF},
    {"PandaSignatures", CLEAR_ON_MANAGER_START},
    {"Passive", PERSISTENT},
    {"PrimeRedirected", PERSISTENT},
    {"PrimeType", PERSISTENT},
    {"RecordFront", PERSISTENT},
    {"RecordFrontLock", PERSISTENT},  // for the internal fleet
    {"ReleaseNotes", PERSISTENT},
    {"ShouldDoUpdate", CLEAR_ON_MANAGER_START},
    {"SnoozeUpdate", CLEAR_ON_MANAGER_START | CLEAR_ON_IGNITION_OFF},
    {"SshEnabled", PERSISTENT},
    {"SubscriberInfo", PERSISTENT},
    {"TermsVersion", PERSISTENT},
    {"Timezone", PERSISTENT},
    {"TrainingVersion", PERSISTENT},
    {"TFollowSpeedRatio", PERSISTENT},
    {"UpdateAvailable", CLEAR_ON_MANAGER_START},
    {"UpdateFailedCount", CLEAR_ON_MANAGER_START},
    {"Version", PERSISTENT},
    {"MixRadarInfo", PERSISTENT},
    {"FcwBlended", PERSISTENT},
    {"PathOffset", PERSISTENT},
    {"ApiCache_Device", PERSISTENT},
    {"ApiCache_DriveStats", PERSISTENT},
    {"ApiCache_NavDestinations", PERSISTENT},
    {"ApiCache_Owner", PERSISTENT},
    {"Offroad_BadNvme", CLEAR_ON_MANAGER_START},
    {"Offroad_CarUnrecognized", CLEAR_ON_MANAGER_START | CLEAR_ON_IGNITION_ON},
    {"Offroad_ChargeDisabled", CLEAR_ON_MANAGER_START },
    {"Offroad_ConnectivityNeeded", CLEAR_ON_MANAGER_START},
    {"Offroad_ConnectivityNeededPrompt", CLEAR_ON_MANAGER_START},
    {"Offroad_InvalidTime", CLEAR_ON_MANAGER_START},
    {"Offroad_IsTakingSnapshot", CLEAR_ON_MANAGER_START},
    {"Offroad_NeosUpdate", CLEAR_ON_MANAGER_START},
    {"Offroad_NoFirmware", CLEAR_ON_MANAGER_START | CLEAR_ON_IGNITION_ON},
    {"Offroad_StorageMissing", CLEAR_ON_MANAGER_START},
    {"Offroad_TemperatureTooHigh", CLEAR_ON_MANAGER_START},
    {"Offroad_UnofficialHardware", CLEAR_ON_MANAGER_START},
    {"Offroad_UpdateFailed", CLEAR_ON_MANAGER_START},

    {"SelectedCar", PERSISTENT},
    {"UseClusterSpeed", PERSISTENT},
    {"LongControlEnabled", PERSISTENT},
    {"SccConnectedBus2", PERSISTENT},
    {"MadModeEnabled", PERSISTENT},
    {"CruiseSpeedMin", PERSISTENT},
    {"JerkStartLimit", PERSISTENT},
    {"StoppingDecelRate", PERSISTENT},
    {"LowSpeedJerkBoost", PERSISTENT},         // 저속(18km/h↓) 앞차출발 전용 부스트 (%, default 100)
    {"StandstillHoldApply", PERSISTENT},      // 완전정지 유지 제동값 (x-0.02 m/s^2)
    {"StandstillReleaseSpeed", PERSISTENT},   // 정차 후 자동출발 임계 목표속도 (x0.1 m/s, default 2)
    {"StandstillReleaseMs", PERSISTENT},      // 자동출발 요구 지속시간 ms (default 100)
    {"EarlyHoldRelax", PERSISTENT},           // 앞차 꿈틀 시 정지유지 제동 미리 줄이기 (default 1)
    {"FastLeadRelease", PERSISTENT},          // 레이더 원래 속도로 앞차 출발 빨리 확인 (default 1)

    {"UseLaneLineSpeed", PERSISTENT},
    {"SteeringRateCost", PERSISTENT},
    {"PathCostApply", PERSISTENT},
    {"LateralMotionCost", PERSISTENT},
    {"LateralAccelCost", PERSISTENT},
    {"LateralJerkCost", PERSISTENT},
    {"MaxAngleFrames", PERSISTENT},
    {"SteerDeltaUp", PERSISTENT},
    {"SteerDeltaDown", PERSISTENT},
    {"LaneChangeEnabled", PERSISTENT},
    {"AutoLaneChangeEnabled", PERSISTENT},
    {"LaneChangeNeedTorque", PERSISTENT},   // NOO 차선변경: -1 끔 / 0 즉시 / 1 토크필요 (carrot)
    {"SccSmootherSyncGasPressed", PERSISTENT},
    {"WideCameraOnly", PERSISTENT},
    {"AutoLaneChangeTimer", PERSISTENT},
    {"AutoLaneChangeSpeed", PERSISTENT},        // 자동/방향지시등 차선변경 허용 최저 속도 (km/h)
    {"NavigationOnOpenpilot", PERSISTENT},
    {"NooUnifiedMigrated", PERSISTENT},
    {"NooTurnSpeed", PERSISTENT},
    {"NooMode", PERSISTENT},
    {"NooRouteSteer", PERSISTENT},
    {"NooHighwayPrepare", PERSISTENT},
    {"NooTurnEndTime", PERSISTENT},
    {"NooLaneChangeSpeed", PERSISTENT},     // NOO 차선준비 최저속도(km/h)
    {"NooTurnPocket", PERSISTENT},         // carrot turn-pocket wait / >=10 km/h start
    {"RemoteLaneChangeDelay", PERSISTENT},  // 리모컨 차선변경 시작 대기(0.1 s)
    {"NooLaneChangeDelay", PERSISTENT},     // NOO 차선변경 시작 대기(0.1 s)
    {"LongLearn", PERSISTENT},                  // record the driver's own long habits (autotuned)
    {"LongLearnData", PERSISTENT},              // those records (JSON); selfdrive/debug/long_learn.py
    {"LongLearnApply", PERSISTENT},             // use the learned gap time / stop distance
    {"LongLearnApplied", PERSISTENT},           // the values in use (JSON)
    {"LongAutoDelay", PERSISTENT},              // use the measured long response delay
    {"LearnStatusText", CLEAR_ON_MANAGER_START},  // autotuned: two on-screen lines (LAT / LONG)
    {"StopDistance", PERSISTENT},                // shared ACC/E2E standstill distance (cm), default 600
    {"HumanAcceleration", PERSISTENT},
    {"ApplyLongDynamicCost", PERSISTENT},        // 동적 longitudinal MPC cost 적용
    {"MyDrivingMode", PERSISTENT},             // 주행모드 1:SAFE 2:ECO 3:NORM 4:FAST
    {"InitMyDrivingMode", PERSISTENT},         // 부팅모드 1~4, 5=AUTO
    {"MyEcoModeFactor", PERSISTENT},           // ECO 최대가속 비율 (x100)
    {"MySafeModeFactor", PERSISTENT},           // SAFE 모드 TR 비율 (x100)
    {"PrevCruiseGap", PERSISTENT},              // 마지막 소프트웨어 크루즈 갭 1~4
    {"ShowGearAnimation", PERSISTENT},
    {"ShowCarrotHud", PERSISTENT},              // 1=좌측 carrot HUD 박스 표시, 0=숨김
    {"EonClusterHud", PERSISTENT},
    {"EonClusterHudShowOwnMap", PERSISTENT},    // 1=S9 켜져도 이온 자체 지도/ATC 계속 표시
    {"EonClusterHudBrightness", PERSISTENT},
    {"EonClusterHudDayBrightness", PERSISTENT},
    {"EonClusterHudNightBrightness", PERSISTENT},
    {"EonClusterHudGuardrail", PERSISTENT},     // 도로경계 위 가드레일 0=끔 1=켬
    {"EonClusterHudHaze", PERSISTENT},          // 원경 헤이즈 강도 % (0..100)
    {"EonClusterHudTmapIcon", PERSISTENT},
    {"EonClusterHudJunction", PERSISTENT},
    {"EonClusterHudRoadZ", PERSISTENT},         // 노면 높낮이 배율 % (-300..300, 100=원본)
    {"EonClusterHudPitchDyn", PERSISTENT},      // 주행 중 pitch 반영 % (0..200)
    {"EonClusterHudViewPitch", PERSISTENT},     // 주행씬 수평선 보정 0.1도 (-50..50)
    {"EonClusterHudOutputMode", PERSISTENT},
    {"EonClusterHudLayoutMode", PERSISTENT},  // 1=3분할, 2=주행+티맵 2분할
    {"EonClusterHudNaviLayout", PERSISTENT},  // 0=주행모드, 1=네비모드(지도 8:주행 2), 2=자동(길안내 중 네비모드)
    {"EonClusterHudMapScaleTmap", PERSISTENT},   // 네비모드 HUD 지도 크기(주행모드 대비 %), 30~100
    {"EonClusterHudMapScaleKakao", PERSISTENT},
    {"EonClusterHudMapScaleNaver", PERSISTENT},
    {"BtRemoteEnabled", PERSISTENT},       // EON 블루투스 리모컨(bt_remote) 사용
    {"DhBcanBlinker", PERSISTENT},         // DH B-CAN 깜빡이 원터치(ESP32, bcan_blinker)
    {"DhBcanBlinkerCancel", PERSISTENT},   // 차로변경 끝나면 남은 원터치 점멸 끄기
    {"DhBcanBlinkerHold", PERSISTENT},     // 리모컨 깜빡이: 반대 버튼까지 계속 켜기
    {"BtRemoteDevice", PERSISTENT},        // 학습한 리모컨의 Bluetooth 주소
    {"BtRemoteMapping", PERSISTENT},       // 버튼@누르기 방식 -> 명령(JSON)
    {"BtRemoteLearn", CLEAR_ON_MANAGER_START},
    {"BtRemoteStatus", CLEAR_ON_MANAGER_START},
    {"EonClusterHudNavApp", PERSISTENT},      // 0=선택 안 함, 1=티맵, 2=네이버지도
    {"EonClusterHudConnected", CLEAR_ON_MANAGER_START},
    {"EonClusterHudHeartbeat", CLEAR_ON_MANAGER_START},
    {"EonClusterHudFps", PERSISTENT},
    {"EonClusterHudGeometryV2Migrated", PERSISTENT},
    {"EonClusterHudMapFps", PERSISTENT},
    {"EonClusterHudJpegQuality", PERSISTENT},
    {"EonClusterHudScreenMode", PERSISTENT},
    {"EonClusterHudInfoBox", PERSISTENT},
    {"EonClusterHudTheme", PERSISTENT},
    {"EonClusterHudOrientation", PERSISTENT},
    {"EonClusterHudMirror", PERSISTENT},
    {"EonClusterHudPathFlip", PERSISTENT},       // S9 주행 장면 전체 좌우반전 (0=정상, 1=반전)
    {"EonClusterHudLanguage", PERSISTENT},
    {"EonClusterHudRadarInfo", PERSISTENT},
    {"EonClusterHudNavRoute", PERSISTENT},      // 1=티맵 경로 의도 반투명 표시, 0=숨김
    {"ShowMapboxMap", PERSISTENT},              // 1=Mapbox/NOO Tmap 지도 이미지 표시, 0=모든 지도 이미지 숨김
    {"ShowRouteMapAlways", PERSISTENT},         // 1=목적지 경로 동안 Tmap 지도 이미지 상시 표시
    {"ShowPathWidth", PERSISTENT},               // 경로 반폭 cm (90=0.90m)
    {"ShowPathStatusColor", PERSISTENT},         // 가감속 상태에 따른 경로 색상
    {"LiveSteerRatioApply", PERSISTENT},
    {"SteerRatioApply", PERSISTENT},
    {"SteerActuatorDelay", PERSISTENT},
    {"LateralTorqueCustom", PERSISTENT},
    {"NNFF", PERSISTENT},                     // lateral NN feedforward (carrot-wip / twilsonco)
    {"NNFFModelName", CLEAR_ON_MANAGER_START},
    {"LateralAutoTune", PERSISTENT},          // autotuned: closed-loop factor / friction tune
    {"LateralAutoTuneValues", PERSISTENT},    // its learned values and status (JSON)
    {"LateralAutoTuneDelay", PERSISTENT},     // use the measured steer delay (sad) as SteerActuatorDelay
    {"LateralAutoCenter", PERSISTENT},        // learn PathOffset from the lane lines
    {"LateralAutoCenterValue", PERSISTENT},   // the learned offset, m
    {"LateralTorqueAccelFactor", PERSISTENT},
    {"LateralTorqueFriction", PERSISTENT},
    {"LateralTorqueKpV", PERSISTENT},          // kp x100
    {"LateralTorqueKiV", PERSISTENT},          // ki x100
    {"LateralTorqueKf", PERSISTENT},           // kf x100
    {"LatAccelFrictionFactor", PERSISTENT},    // friction 입력 횡가속 비율 x100
    {"LatJerkFrictionFactor", PERSISTENT},     // friction 입력 횡저크 비율 x100
    {"LatCurveIDeadzone", PERSISTENT},         // 커브 구간 적분 정지 기준 토크 x0.001
    {"LatLowSpeedIMinKph", PERSISTENT},        // 조향 적분이 켜지는 최저속도 km/h (예전 고정 18)
    {"LatLowSpeedCurvTauMs", PERSISTENT},      // 극저속 목표곡률 저역통과 시간상수 ms (0=끔)
    {"HapticFeedbackWhenSpeedCamera", PERSISTENT},
    {"TurnVisionControl", PERSISTENT},
    {"AutoCurveSpeedFactor", PERSISTENT},       // vision curvature multiplier, x100
    {"AutoCurveSpeedLowerLimit", PERSISTENT},   // minimum vision/map curve speed, km/h
    {"MapTurnSpeedFactor", PERSISTENT},         // Tmap route curve speed multiplier, x100
    {"AutoNaviSpeedDecelRate", PERSISTENT},     // map curve deceleration, x100 m/s^2
    {"SoftRestartTriggered", CLEAR_ON_MANAGER_START},
    // ── CarrotPilot Auto-Tuner (commit 9dd5e2c port) ──────────────────
    {"LongTuningKpV", PERSISTENT},
    {"LongTuningKiV", PERSISTENT},
    {"LongTuningKf", PERSISTENT},
    {"LongitudinalActuatorDelayLowerBound", PERSISTENT},
    // 학습 대상 파라미터 (x100 정수 저장)
    {"TFollowGap1", PERSISTENT},               // GAP1 (default 110 = 1.10s)
    {"TFollowGap2", PERSISTENT},               // GAP2 (default 120 = 1.20s)
    {"TFollowGap3", PERSISTENT},               // GAP3 (default 140 = 1.40s)
    {"TFollowGap4", PERSISTENT},               // GAP4 (default 160 = 1.60s)
    {"ComfortBrake", PERSISTENT},              // 접근 감속 기준 (x100, default 250 = 2.50m/s^2)
    {"XEgoObstacleCost", PERSISTENT},          // 차간거리 추종 강도 (x100, default 600 = 6.0)
    {"NoLeadCruiseAccelFactor", PERSISTENT},  // No-lead CruiseMax percentage
    {"LeadCruiseAccelFactor", PERSISTENT},    // With-lead CruiseMax percentage
    {"StartAccelApply", PERSISTENT},
    {"StopAccelApply", PERSISTENT},
    {"SoftHoldMode", PERSISTENT},
    {"McanHudTbt", PERSISTENT},
    {"McanHudClock", PERSISTENT},          // stock HUD extras (mcan_hud.HUD_OPTIONS), default on
    {"McanHudEta", PERSISTENT},
    {"McanHudSignalTime", PERSISTENT},
    {"McanHudLeadGo", PERSISTENT},
    {"McanHudCameraText", PERSISTENT},
    {"TrafficStopMode", PERSISTENT},         // 0: ACC, 1: E2E for far stop + departure, 2: E2E for departure only (aPilot), 3: ACC + vision-lead E2E
    {"TrafficStopAccel", PERSISTENT},        // traffic-signal deceleration factor, percent
    {"TrafficStopDistanceAdjust", PERSISTENT}, // traffic-stop line adjustment (cm), default +400

    {"CruiseMaxVals1", PERSISTENT},
    {"CruiseMaxVals2", PERSISTENT},
    {"CruiseMaxVals3", PERSISTENT},
    {"CruiseMaxVals4", PERSISTENT},
    {"CruiseMaxVals5", PERSISTENT},
    {"CruiseMaxVals6", PERSISTENT},
    {"CruiseMaxVals20", PERSISTENT},          // 20 km/h 최대가속 보간점 (x100)
};

} // namespace

Params::Params(const std::string &path) {
  static std::string default_param_path = ensure_params_path();
  params_path = path.empty() ? default_param_path : ensure_params_path(path);
}

std::vector<std::string> Params::allKeys() const {
  std::vector<std::string> ret;
  for (auto &p : keys) {
    ret.push_back(p.first);
  }
  return ret;
}


bool Params::checkKey(const std::string &key) {
  return keys.find(key) != keys.end();
}

ParamKeyType Params::getKeyType(const std::string &key) {
  return static_cast<ParamKeyType>(keys[key]);
}

int Params::put(const char* key, const char* value, size_t value_size) {
  // Information about safely and atomically writing a file: https://lwn.net/Articles/457667/
  // 1) Create temp file
  // 2) Write data to temp file
  // 3) fsync() the temp file
  // 4) rename the temp file to the real name
  // 5) fsync() the containing directory
  std::string tmp_path = params_path + "/.tmp_value_XXXXXX";
  int tmp_fd = mkstemp((char*)tmp_path.c_str());
  if (tmp_fd < 0) return -1;

  int result = -1;
  do {
    // Write value to temp.
    ssize_t bytes_written = HANDLE_EINTR(write(tmp_fd, value, value_size));
    if (bytes_written < 0 || (size_t)bytes_written != value_size) {
      result = -20;
      break;
    }

    // fsync to force persist the changes.
    if ((result = fsync(tmp_fd)) < 0) break;

    FileLock file_lock(params_path + "/.lock");

    // Move temp into place.
    if ((result = rename(tmp_path.c_str(), getParamPath(key).c_str())) < 0) break;

    // fsync parent directory
    result = fsync_dir(getParamPath());
  } while (false);

  close(tmp_fd);
  ::unlink(tmp_path.c_str());
  return result;
}

int Params::remove(const std::string &key) {
  FileLock file_lock(params_path + "/.lock");
  int result = unlink(getParamPath(key).c_str());
  if (result != 0) {
    return result;
  }
  return fsync_dir(getParamPath());
}

std::string Params::get(const std::string &key, bool block) {
  if (!block) {
    return util::read_file(getParamPath(key));
  } else {
    // blocking read until successful
    params_do_exit = 0;
    void (*prev_handler_sigint)(int) = std::signal(SIGINT, params_sig_handler);
    void (*prev_handler_sigterm)(int) = std::signal(SIGTERM, params_sig_handler);

    std::string value;
    while (!params_do_exit) {
      if (value = util::read_file(getParamPath(key)); !value.empty()) {
        break;
      }
      util::sleep_for(100);  // 0.1 s
    }

    std::signal(SIGINT, prev_handler_sigint);
    std::signal(SIGTERM, prev_handler_sigterm);
    return value;
  }
}

std::map<std::string, std::string> Params::readAll() {
  FileLock file_lock(params_path + "/.lock");
  return util::read_files_in_dir(getParamPath());
}

void Params::clearAll(ParamKeyType key_type) {
  FileLock file_lock(params_path + "/.lock");

  std::string path;
  for (auto &[key, type] : keys) {
    if (type & key_type) {
      unlink(getParamPath(key).c_str());
    }
  }

  fsync_dir(getParamPath());
}

