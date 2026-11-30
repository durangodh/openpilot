#include "selfdrive/ui/qt/offroad/settings.h"

#include <algorithm>
#include <array>
#include <cassert>
#include <cmath>
#include <map>
#include <string>
#include <tuple>

#include <QDebug>
#include <QUuid>

#ifndef QCOM
#include "selfdrive/ui/qt/offroad/networking.h"
#endif

#ifdef ENABLE_MAPS
#include "selfdrive/ui/qt/maps/map_settings.h"
#endif

#include "selfdrive/common/params.h"
#include "selfdrive/common/util.h"
#include "selfdrive/hardware/hw.h"
#include "selfdrive/ui/qt/widgets/controls.h"
#include "selfdrive/ui/qt/widgets/input.h"
#include "selfdrive/ui/qt/widgets/scrollview.h"
#include "selfdrive/ui/qt/widgets/ssh_keys.h"
#include "selfdrive/ui/qt/widgets/toggle.h"
#include "selfdrive/ui/ui.h"
#include "selfdrive/ui/qt/util.h"
#include "selfdrive/ui/qt/qt_window.h"

#include <QComboBox>
#include <QListView>
#include <QAbstractItemView>
#include <QScroller>
#include <QListView>
#include <QListWidget>
#include <QJsonDocument>
#include <QJsonObject>
#include <QDateTime>
#include <QStringList>
#include <QFile>
#include <QDir>
#include <QDialog>
#include <QPushButton>
#include <QTimer>
#include <QProcess>

namespace {

struct StepperWidgets {
  QWidget *container;
  QPushButton *minus;
  QLabel *value;
  QPushButton *plus;
};

StepperWidgets makeStepperWidgets(int value_width) {
  QWidget *container = new QWidget();
  QHBoxLayout *layout = new QHBoxLayout(container);
  layout->setContentsMargins(0, 8, 0, 8);
  layout->setSpacing(12);

  const QString button_style = R"(
    QPushButton {
      font-size: 48px;
      font-weight: bold;
      border-radius: 14px;
      background-color: #393939;
      color: #ffffff;
      min-width: 150px;
      max-width: 150px;
      min-height: 100px;
      max-height: 100px;
    }
    QPushButton:pressed { background-color: #4a4a4a; }
  )";

  QPushButton *minus = new QPushButton("−");
  minus->setStyleSheet(button_style);
  QLabel *value = new QLabel();
  value->setAlignment(Qt::AlignCenter);
  value->setStyleSheet(QString("font-size: 40px; color: #ffffff; min-width: %1px;")
                           .arg(value_width));
  QPushButton *plus = new QPushButton("+");
  plus->setStyleSheet(button_style);

  layout->addStretch();
  layout->addWidget(minus);
  layout->addWidget(value);
  layout->addWidget(plus);
  return {container, minus, value, plus};
}

}  // namespace

// ── AutoLaneChangeTimer Control ─────────────────────────────────
AutoLaneChangeTimerControl::AutoLaneChangeTimerControl(const QString &title,
                                                       const QString &desc,
                                                       const QString &icon,
                                                       QWidget *parent)
    : AbstractControl(title, desc, icon, parent) {

  // 버튼을 제목 아래에 배치
  QWidget *btn_widget = new QWidget();
  QHBoxLayout *btn_layout = new QHBoxLayout(btn_widget);
  btn_layout->setContentsMargins(0, 8, 0, 8);
  btn_layout->setSpacing(8);

  for (int i = 0; i < labels.size(); i++) {
    buttons[i] = new QPushButton(labels[i]);
    buttons[i]->setFixedHeight(70);
    buttons[i]->setCheckable(true);
    buttons[i]->setStyleSheet(R"(
      QPushButton {
        font-size: 30px;
        border-radius: 10px;
        background-color: #393939;
        color: #aaaaaa;
      }
      QPushButton:checked {
        background-color: #0064ff;
        color: #ffffff;
      }
      QPushButton:pressed {
        background-color: #4a4a4a;
      }
    )");

    connect(buttons[i], &QPushButton::clicked, [=]() {
      params.put("AutoLaneChangeTimer", std::to_string(i));
      refresh();
    });

    btn_layout->addWidget(buttons[i]);
  }

  qobject_cast<QVBoxLayout*>(layout())->addWidget(btn_widget);
  refresh();
}

void AutoLaneChangeTimerControl::refresh() {
  int val = std::atoi(params.get("AutoLaneChangeTimer").c_str());
  val = std::clamp(val, 0, (int)labels.size() - 1);
  for (int i = 0; i < labels.size(); i++) {
    buttons[i]->setChecked(i == val);
  }
}

// ── nTune steering parameter helpers ───────────────────────────────────
// Read and write the manual nTune steering settings.
static QString findNtuneTorqueFileS() {
  QDir dir("/data/ntune");
  const QStringList files = dir.entryList({"lat_torque*.json"}, QDir::Files, QDir::Name);
  if (!files.isEmpty()) return dir.filePath(files.first());
  return "/data/ntune/lat_torque_v4.json";
}

static void writeNtuneJsonValue(const QString &path, const QString &key, double value) {
  QJsonObject obj;
  QFile f(path);
  if (f.open(QIODevice::ReadOnly)) {
    obj = QJsonDocument::fromJson(f.readAll()).object();
    f.close();
  }
  obj[key] = value;
  QDir().mkpath("/data/ntune");
  if (f.open(QIODevice::WriteOnly | QIODevice::Truncate)) {
    f.write(QJsonDocument(obj).toJson(QJsonDocument::Indented));
    f.close();
    f.setPermissions(QFileDevice::ReadOwner | QFileDevice::WriteOwner |
                     QFileDevice::ReadGroup | QFileDevice::WriteGroup |
                     QFileDevice::ReadOther | QFileDevice::WriteOther);
  }
}

static void writeNtuneTorqueValueS(const QString &key, double value) {
  writeNtuneJsonValue(findNtuneTorqueFileS(), key, value);
}

static void writeNtuneCommonValueS(const QString &key, double value) {
  writeNtuneJsonValue("/data/ntune/common.json", key, value);
}

// 토크값(latAccelFactor/friction)은 nTune JSON 이 아니라 Params 에 있다.
static const std::map<QString, std::pair<QString, double>> kTorqueParamKey = {
  {"latAccelFactor", {"LateralTorqueAccelFactor", 1000.0}},
  {"friction",       {"LateralTorqueFriction",    1000.0}},
};

static bool torqueParamOf(const QString &key, QString *pkey, double *scale) {
  auto it = kTorqueParamKey.find(key);
  if (it == kTorqueParamKey.end()) return false;
  *pkey = it->second.first;
  *scale = it->second.second;
  return true;
}

static double readNtuneValueS(const QString &group, const QString &key, double def) {
  QString pkey; double scale;
  if (group == "torque" && torqueParamOf(key, &pkey, &scale)) {
    std::string v = Params().get(pkey.toStdString());
    return v.empty() ? def : std::atof(v.c_str()) / scale;
  }
  QString path = (group == "torque") ? findNtuneTorqueFileS() : "/data/ntune/common.json";
  QFile f(path);
  if (!f.open(QIODevice::ReadOnly)) return def;
  QJsonObject obj = QJsonDocument::fromJson(f.readAll()).object();
  f.close();
  return obj.contains(key) ? obj[key].toDouble(def) : def;
}

// ── Param Value Control (정수 Params) ────────────────────────────
ParamValueControlF::ParamValueControlF(const QString &param, const QString &title, const QString &desc,
                                       const QString &icon, int vmin, int vmax, int step, int decimals,
                                       int vdefault, QWidget *parent)
    : AbstractControl(title, desc, icon, parent),
      param_(param), vmin_(vmin), vmax_(vmax), step_(step), decimals_(decimals), vdefault_(vdefault) {

  const StepperWidgets stepper = makeStepperWidgets(170);
  minus_btn = stepper.minus;
  value_label = stepper.value;
  plus_btn = stepper.plus;
  connect(minus_btn, &QPushButton::clicked, [=]() { changeValue(-1); });
  connect(plus_btn, &QPushButton::clicked, [=]() { changeValue(+1); });
  qobject_cast<QVBoxLayout*>(layout())->addWidget(stepper.container);
  refresh_timer_.setInterval(1000);
  connect(&refresh_timer_, &QTimer::timeout, this, &ParamValueControlF::refresh);
  refresh();
}

void ParamValueControlF::showEvent(QShowEvent *event) {
  AbstractControl::showEvent(event);
  refresh();
  refresh_timer_.start();
}

void ParamValueControlF::hideEvent(QHideEvent *event) {
  refresh_timer_.stop();
  AbstractControl::hideEvent(event);
}

void ParamValueControlF::changeValue(int delta) {
  std::string cur = params.get(param_.toStdString());
  int v = cur.empty() ? vdefault_ : std::atoi(cur.c_str());
  const int step = std::max(1, step_);

  // 저장된 값이 step 격자에서 벗어나 있으면(APM 등 다른 도구가 1 단위로 쓴 경우)
  // 그냥 step 을 더하면 격자에 영원히 못 올라탄다. 예: step 5, 현재 97 -> 102/92 만
  // 오가고 100 에 닿지 못한다. 그래서 격자 밖이면 먼저 누른 방향의 격자점으로 붙인다.
  const int base = (int)std::floor((double)v / (double)step) * step;   // 음수 범위도 안전
  v = (v == base) ? v + delta * step
                  : ((delta > 0) ? base + step : base);

  v = std::max(vmin_, std::min(vmax_, v));
  params.put(param_.toStdString(), std::to_string(v));
  refresh();
}

void ParamValueControlF::refresh() {
  std::string cur = params.get(param_.toStdString());
  int v = cur.empty() ? vdefault_ : std::atoi(cur.c_str());
  v = std::max(vmin_, std::min(vmax_, v));
  if (param_ == "TrafficStopMode") {
    static const QStringList modes = {"ACC", "AUTO", "APILOT", "VISION"};
    value_label->setText(modes[v]);
  } else if (param_ == "InitMyDrivingMode") {
    static const QStringList modes = {"SAFE", "ECO", "NORMAL", "FAST", "AUTO"};
    value_label->setText(modes[v - 1]);
  } else if (vmin_ == 0 && vmax_ == 1) {
    value_label->setText(v > 0 ? "ON" : "OFF");
  } else {
    value_label->setText(QString::number(v));
  }
  minus_btn->setEnabled(v > vmin_);
  plus_btn->setEnabled(v < vmax_);
}

// ── nTune Value Control ──────────────────────────────────────────
NtuneValueControl::NtuneValueControl(const QString &group, const QString &key,
                                     const QString &title, const QString &desc, const QString &icon,
                                     double vmin, double vmax, double step, int decimals,
                                     double vdefault, QWidget *parent)
    : AbstractControl(title, desc, icon, parent),
      group_(group), key_(key), vmin_(vmin), vmax_(vmax), step_(step),
      vdefault_(vdefault), decimals_(decimals) {

  const StepperWidgets stepper = makeStepperWidgets(170);
  minus_btn = stepper.minus;
  value_label = stepper.value;
  plus_btn = stepper.plus;
  connect(minus_btn, &QPushButton::clicked, [=]() { changeValue(-1); });
  connect(plus_btn, &QPushButton::clicked, [=]() { changeValue(+1); });
  qobject_cast<QVBoxLayout*>(layout())->addWidget(stepper.container);
  refresh();
}

void NtuneValueControl::changeValue(int delta) {
  double v = readNtuneValueS(group_, key_, vdefault_);
  const double step = (step_ > 0.0) ? step_ : 1.0;

  // 격자 스냅 (ParamValueControlF 와 같은 이유). 예: step 0.005, 현재 0.097 이면
  // 0.102/0.092 만 오가므로 0.100 에 닿지 못한다. 격자 밖이면 먼저 붙인다.
  const double eps = step * 1e-6;
  const double base = std::floor(v / step + eps) * step;
  v = (std::fabs(v - base) < eps) ? v + delta * step
                                  : ((delta > 0) ? base + step : base);

  // 부동소수 오차 정리
  double round_scale = std::pow(10.0, decimals_);
  v = std::round(v * round_scale) / round_scale;
  v = std::max(vmin_, std::min(vmax_, v));

  QString pkey; double param_scale;
  if (group_ == "torque" && torqueParamOf(key_, &pkey, &param_scale)) {
    Params().put(pkey.toStdString(), std::to_string((int)std::llround(v * param_scale)));
    Params().put("LateralTorqueCustom", "1");
  } else if (group_ == "torque") {
    writeNtuneTorqueValueS(key_, v);
  } else {
    writeNtuneCommonValueS(key_, v);
  }
  refresh();
}

void NtuneValueControl::refresh() {
  double v = readNtuneValueS(group_, key_, vdefault_);
  if (decimals_ == 0) {
    value_label->setText(v > 0.5 ? "ON" : "OFF");
  } else {
    value_label->setText(QString::number(v, 'f', decimals_));
  }
  minus_btn->setEnabled(v > vmin_ + 1e-9);
  plus_btn->setEnabled(v < vmax_ - 1e-9);
}

TogglesPanel::TogglesPanel(SettingsWindow *parent) : QWidget(parent) {
  main_layout = new QStackedLayout(this);
  home = new ListWidget(this);
  main_layout->addWidget(home);

  QString selected = QString::fromStdString(params.get("SelectedCar"));
  select_car_btn = new QPushButton(selected.length() ? selected : "Select your car");
  select_car_btn->setObjectName("selectCarBtn");
  home->addItem(select_car_btn);

  auto select_car = new SelectCar(this);
  connect(select_car_btn, &QPushButton::clicked, [=]() { main_layout->setCurrentWidget(select_car); });
  connect(select_car, &SelectCar::backPress, [=]() { main_layout->setCurrentWidget(home); });
  connect(select_car, &SelectCar::selectedCar, [=]() {
    QString selected = QString::fromStdString(params.get("SelectedCar"));
    select_car_btn->setText(selected.length() ? selected : "Select your car");
    main_layout->setCurrentWidget(home);
  });
  main_layout->addWidget(select_car);

  setStyleSheet(R"(
    #back_btn, #selectCarBtn {
      font-size: 50px;
      margin: 0px;
      padding: 20px;
      border-width: 0;
      border-radius: 30px;
      color: #dddddd;
      background-color: #444444;
    }
  )");

  std::vector<std::tuple<QString, QString, QString, QString>> toggle_defs{
    {
      "OpenpilotEnabledToggle",
      "OPENPILOT ENABLED",
      "켜짐: 차간거리·속도 및 차선유지 보조를 사용합니다. 항상 전방을 주시해야 하며 설정은 차량 전원이 꺼진 뒤 적용됩니다.",
      "../assets/offroad/icon_openpilot.png",
    },
    {
      "IsLdwEnabled",
      "LDW ENABLED",
      "켜짐: 50km/h 이상에서 방향지시등 없이 차선을 벗어나면 경고합니다.",
      "../assets/offroad/icon_warning.png",
    },
    {
      "IsMetric",
      "METRIC UNITS",
      "켜짐: 속도를 km/h로 표시 / 꺼짐: mph로 표시합니다.",
      "../assets/offroad/icon_metric.png",
    },
    {
      "UseClusterSpeed",
      "USE CLUSTER SPEED",
      "켜짐: 제어용 차량속도를 계기판 속도로 사용합니다. / 꺼짐(권장): 휠 속도를 사용합니다. 변경 후 다음 주행부터 적용됩니다.",
      "../assets/offroad/icon_road.png",
    },
    {
      "RecordFront",
      "DRIVER CAMERA RECORDING",
      "켜짐: 운전자 모니터링 개선을 위해 실내 카메라 영상을 녹화하고 업로드합니다.",
      "../assets/offroad/icon_monitoring.png",
    },
    {
      "ExperimentalMode",
      "EXPERIMENTAL MODE",
      "켜짐: E2E 종방향 제어 등 알파 수준 기능을 사용합니다. 시험 기능이므로 안전 경고를 확인하십시오.",
      "../assets/img_experimental_white.svg",
    },
    {
      "ExperimentalLongitudinalEnabled",
      "EXPERIMENTAL LONGITUDINAL",
      "<b>주의: 이 차량의 종방향 제어는 시험 기능이며 순정 AEB가 비활성화될 수 있습니다.</b><br>\
          켜짐: 순정 ACC 대신 오픈파일럿이 가속과 제동을 제어합니다.",
      "../assets/offroad/icon_speed_limit.png",
    },
#ifdef ENABLE_MAPS
    {
      "NavSettingTime24h",
      "24-HOUR TIME",
      "켜짐: 도착예정시간을 24시간제로 표시 / 꺼짐: 오전·오후 형식으로 표시합니다.",
      "../assets/offroad/icon_metric.png",
    },
#endif
  };

  for (auto &[param, title, desc, icon] : toggle_defs) {
    auto toggle = new ParamControl(param, title, desc, icon, home);
    bool locked = params.getBool((param + "Lock").toStdString());
    toggle->setEnabled(!locked);
    home->addItem(toggle);
    toggles[param.toStdString()] = toggle;
  }

  toggles["ExperimentalMode"]->setActiveIcon("../assets/img_experimental.svg");
  toggles["ExperimentalMode"]->setConfirmation(true, true);
  toggles["ExperimentalLongitudinalEnabled"]->setConfirmation(true, false);

  connect(toggles["ExperimentalLongitudinalEnabled"], &ToggleControl::toggleFlipped, [=]() {
    updateToggles();
  });
}

void TogglesPanel::expandToggleDescription(const QString &param) {
  main_layout->setCurrentWidget(home);
  toggles[param.toStdString()]->showDescription();
}

void TogglesPanel::showEvent(QShowEvent *event) {
  main_layout->setCurrentWidget(home);
  updateToggles();
}

void TogglesPanel::updateToggles() {
  auto e2e_toggle = toggles["ExperimentalMode"];
  auto op_long_toggle = toggles["ExperimentalLongitudinalEnabled"];
  const QString e2e_description = tr("\
    오픈파일럿은 기본적으로 안정적인 <b>일반모드</b>로 주행합니다.\
    실험모드는 아직 일반모드에 포함되지 않은 <b>알파 수준 기능</b>을 활성화합니다.\
    주요 실험 기능:\
    <br> \
    <h4>🌮 E2E 종방향 제어 🌮</h4> \
    주행 모델이 가속과 제동을 제어하며 적색 신호와 정지표지판 정지를 포함한 사람과 유사한 주행을 시도합니다.");

  auto cp_bytes = params.get("CarParamsPersistent");
  if (!cp_bytes.empty()) {
    AlignedBuffer aligned_buf;
    capnp::FlatArrayMessageReader cmsg(aligned_buf.align(cp_bytes.data(), cp_bytes.size()));
    cereal::CarParams::Reader CP = cmsg.getRoot<cereal::CarParams>();

    if (!CP.getExperimentalLongitudinalAvailable()) {
      params.remove("ExperimentalLongitudinalEnabled");
    }
    op_long_toggle->setVisible(CP.getExperimentalLongitudinalAvailable());

    const bool op_long = CP.getOpenpilotLongitudinalControl() && !CP.getExperimentalLongitudinalAvailable();
    const bool exp_long_enabled = CP.getExperimentalLongitudinalAvailable() && params.getBool("ExperimentalLongitudinalEnabled");
    if (op_long || exp_long_enabled) {
      e2e_toggle->setEnabled(true);
      e2e_toggle->setDescription(e2e_description);
    } else {
      e2e_toggle->setEnabled(false);
      params.remove("ExperimentalMode");
      const QString no_long = "현재 차량에서는 오픈파일럿 종방향 제어를 사용할 수 없습니다.";
      const QString exp_long = "먼저 오픈파일럿 실험 종방향 제어를 켜십시오.";
      e2e_toggle->setDescription("<b>" + (CP.getExperimentalLongitudinalAvailable() ? exp_long : no_long) + "</b><br><br>" + e2e_description);
    }
    e2e_toggle->refresh();
  } else {
    e2e_toggle->setDescription(e2e_description);
    op_long_toggle->setVisible(true);
  }
}

DevicePanel::DevicePanel(SettingsWindow *parent) : ListWidget(parent) {
  setSpacing(50);
  addItem(new LabelControl("Dongle ID", getDongleId().value_or("N/A")));
  addItem(new LabelControl("Serial", params.get("HardwareSerial").c_str()));

  QHBoxLayout *reset_layout = new QHBoxLayout();
  reset_layout->setSpacing(30);

  QPushButton *restart_openpilot_btn = new QPushButton("Soft restart");
  restart_openpilot_btn->setStyleSheet("height: 120px;border-radius: 15px;background-color: #393939;");
  reset_layout->addWidget(restart_openpilot_btn);
  QObject::connect(restart_openpilot_btn, &QPushButton::released, [=]() {
    emit closeSettings();
    QTimer::singleShot(1000, []() {
      Params().putBool("SoftRestartTriggered", true);
    });
  });

  QPushButton *reset_calib_btn = new QPushButton("Reset Calibration");
  reset_calib_btn->setStyleSheet("height: 120px;border-radius: 15px;background-color: #393939;");
  reset_layout->addWidget(reset_calib_btn);
  QObject::connect(reset_calib_btn, &QPushButton::released, [=]() {
    if (ConfirmationDialog::confirm("Are you sure you want to reset calibration and live params?", this)) {
      Params().remove("CalibrationParams");
      Params().remove("LiveParameters");
      emit closeSettings();
      QTimer::singleShot(1000, []() {
        Params().putBool("SoftRestartTriggered", true);
      });
    }
  });

  addItem(reset_layout);

  auto dcamBtn = new ButtonControl("Driver Camera", "PREVIEW",
                                   "Preview the driver facing camera to help optimize device mounting position for best driver monitoring experience. (vehicle must be off)");
  connect(dcamBtn, &ButtonControl::clicked, [=]() { emit showDriverView(); });
  addItem(dcamBtn);

  auto resetCalibBtn = new ButtonControl("Reset Calibration", "RESET", " ");
  connect(resetCalibBtn, &ButtonControl::showDescription, this, &DevicePanel::updateCalibDescription);
  connect(resetCalibBtn, &ButtonControl::clicked, [&]() {
    if (ConfirmationDialog::confirm("Are you sure you want to reset calibration?", this)) {
      params.remove("CalibrationParams");
    }
  });
  addItem(resetCalibBtn);

  // 핸들 영점(paramsd 의 angleOffsetAverageDeg)만 0 으로 되돌린다. 조향비 등 다른 학습값과
  // 카메라 보정은 그대로 둔다. 얼라인먼트 뒤 다시 학습시킬 때 쓴다.
  auto resetSteerZeroBtn = new ButtonControl("핸들 영점 초기화", "RESET",
      "학습된 핸들 영점(angle offset)만 0 으로 되돌립니다. 조향비·카메라 보정은 유지합니다. "
      "휠 얼라인먼트 후 사용하세요. 직진 위주로 몇 분 달리면 다시 학습됩니다.");
  connect(resetSteerZeroBtn, &ButtonControl::clicked, [=]() {
    if (!ConfirmationDialog::confirm("핸들 영점만 초기화하고 오파를 다시 시작할까요?", this)) return;
    Params p;
    QJsonObject live = QJsonDocument::fromJson(QByteArray::fromStdString(p.get("LiveParameters"))).object();
    if (live.isEmpty()) return;   // 학습값이 없으면 이미 0 에서 시작한다.
    live["angleOffsetAverageDeg"] = 0.0;
    p.put("LiveParameters", QJsonDocument(live).toJson(QJsonDocument::Compact).toStdString());
    // paramsd 가 메모리의 값을 1분마다 다시 저장하므로 다시 시작해 0 부터 학습하게 한다.
    emit closeSettings();
    QTimer::singleShot(1000, []() {
      Params().putBool("SoftRestartTriggered", true);
    });
  });
  addItem(resetSteerZeroBtn);


  if (!params.getBool("Passive")) {
    auto retrainingBtn = new ButtonControl("Review Training Guide", "REVIEW", "Review the rules, features, and limitations of openpilot");
    connect(retrainingBtn, &ButtonControl::clicked, [=]() {
      if (ConfirmationDialog::confirm("Are you sure you want to review the training guide?", this)) {
        emit reviewTrainingGuide();
      }
    });
    addItem(retrainingBtn);
  }

  if (Hardware::TICI()) {
    auto regulatoryBtn = new ButtonControl("Regulatory", "VIEW", "");
    connect(regulatoryBtn, &ButtonControl::clicked, [=]() {
      const std::string txt = util::read_file("../assets/offroad/fcc.html");
      ConfirmationDialog::rich(QString::fromStdString(txt), this);
    });
    addItem(regulatoryBtn);
  }

  QHBoxLayout *power_layout = new QHBoxLayout();
  power_layout->setSpacing(30);

  QPushButton *rebuild_btn = new QPushButton("Rebuild");
  rebuild_btn->setObjectName("rebuild_btn");
  power_layout->addWidget(rebuild_btn);
  QObject::connect(rebuild_btn, &QPushButton::clicked, [=]() {
    if (ConfirmationDialog::confirm("Are you sure you want to rebuild?", this)) {
      std::system("cd /data/openpilot && scons -c");
      std::system("rm /data/openpilot/.sconsign.dblite");
      std::system("rm /data/openpilot/prebuilt");
      std::system("rm -rf /tmp/scons_cache");
      if (Hardware::TICI())
        std::system("sudo reboot");
      else
        std::system("reboot");
    }
  });

  QPushButton *reboot_btn = new QPushButton("Reboot");
  reboot_btn->setObjectName("reboot_btn");
  power_layout->addWidget(reboot_btn);
  QObject::connect(reboot_btn, &QPushButton::clicked, this, &DevicePanel::reboot);

  QPushButton *poweroff_btn = new QPushButton("Power Off");
  poweroff_btn->setObjectName("poweroff_btn");
  power_layout->addWidget(poweroff_btn);
  QObject::connect(poweroff_btn, &QPushButton::clicked, this, &DevicePanel::poweroff);

  if (Hardware::TICI()) {
    connect(uiState(), &UIState::offroadTransition, poweroff_btn, &QPushButton::setVisible);
  }

  setStyleSheet(R"(
    #reboot_btn { height: 120px; border-radius: 15px; background-color: #393939; }
    #reboot_btn:pressed { background-color: #4a4a4a; }
    #rebuild_btn { height: 120px; border-radius: 15px; background-color: #393939; }
    #rebuild_btn:pressed { background-color: #4a4a4a; }
    #poweroff_btn { height: 120px; border-radius: 15px; background-color: #E22C2C; }
    #poweroff_btn:pressed { background-color: #FF2424; }
  )");
  addItem(power_layout);
}

void DevicePanel::updateCalibDescription() {
  QString desc =
      "openpilot requires the device to be mounted within 4° left or right and "
      "within 5° up or 8° down. openpilot is continuously calibrating, resetting is rarely required.";
  std::string calib_bytes = Params().get("CalibrationParams");
  if (!calib_bytes.empty()) {
    try {
      AlignedBuffer aligned_buf;
      capnp::FlatArrayMessageReader cmsg(aligned_buf.align(calib_bytes.data(), calib_bytes.size()));
      auto calib = cmsg.getRoot<cereal::Event>().getLiveCalibration();
      if (calib.getCalStatus() != 0) {
        double pitch = calib.getRpyCalib()[1] * (180 / M_PI);
        double yaw = calib.getRpyCalib()[2] * (180 / M_PI);
        desc += QString(" Your device is pointed %1° %2 and %3° %4.")
                    .arg(QString::number(std::abs(pitch), 'g', 1), pitch > 0 ? "down" : "up",
                         QString::number(std::abs(yaw), 'g', 1), yaw > 0 ? "left" : "right");
      }
    } catch (kj::Exception) {
      qInfo() << "invalid CalibrationParams";
    }
  }
  qobject_cast<ButtonControl *>(sender())->setDescription(desc);
}

void DevicePanel::reboot() {
  if (!uiState()->engaged()) {
    if (ConfirmationDialog::confirm("Are you sure you want to reboot?", this)) {
      if (!uiState()->engaged()) {
        Params().putBool("DoReboot", true);
      }
    }
  } else {
    ConfirmationDialog::alert("Disengage to Reboot", this);
  }
}

void DevicePanel::poweroff() {
  if (!uiState()->engaged()) {
    if (ConfirmationDialog::confirm("Are you sure you want to power off?", this)) {
      if (!uiState()->engaged()) {
        Params().putBool("DoShutdown", true);
      }
    }
  } else {
    ConfirmationDialog::alert("Disengage to Power Off", this);
  }
}

SoftwarePanel::SoftwarePanel(QWidget* parent) : ListWidget(parent) {
  gitBranchLbl = new LabelControl("Git Branch");
  gitCommitLbl = new LabelControl("Git Commit");
  osVersionLbl = new LabelControl("OS Version");
  versionLbl = new LabelControl("Version", "", QString::fromStdString(params.get("ReleaseNotes")).trimmed());
  lastUpdateLbl = new LabelControl("Last Update Check", "", "The last time openpilot successfully checked for an update. The updater only runs while the car is off.");
  updateBtn = new ButtonControl("Check for Update", "");
  connect(updateBtn, &ButtonControl::clicked, [=]() {
    if (params.getBool("IsOffroad")) {
      fs_watch->addPath(QString::fromStdString(params.getParamPath("LastUpdateTime")));
      fs_watch->addPath(QString::fromStdString(params.getParamPath("UpdateFailedCount")));
      updateBtn->setText("CHECKING");
      updateBtn->setEnabled(false);
    }
    std::system("pkill -1 -f selfdrive.updated");
  });

  auto uninstallBtn = new ButtonControl("Uninstall " + getBrand(), "UNINSTALL");
  connect(uninstallBtn, &ButtonControl::clicked, [&]() {
    if (ConfirmationDialog::confirm("Are you sure you want to uninstall?", this)) {
      params.putBool("DoUninstall", true);
    }
  });
  connect(uiState(), &UIState::offroadTransition, uninstallBtn, &QPushButton::setEnabled);

  QWidget *widgets[] = {versionLbl, lastUpdateLbl, updateBtn, gitBranchLbl, gitCommitLbl, osVersionLbl, uninstallBtn};
  for (QWidget* w : widgets) {
    addItem(w);
  }

  fs_watch = new QFileSystemWatcher(this);
  QObject::connect(fs_watch, &QFileSystemWatcher::fileChanged, [=](const QString path) {
    if (path.contains("UpdateFailedCount") && std::atoi(params.get("UpdateFailedCount").c_str()) > 0) {
      lastUpdateLbl->setText("failed to fetch update");
      updateBtn->setText("CHECK");
      updateBtn->setEnabled(true);
    } else if (path.contains("LastUpdateTime")) {
      updateLabels();
    }
  });
}

void SoftwarePanel::showEvent(QShowEvent *event) {
  updateLabels();
}

void SoftwarePanel::updateLabels() {
  QString lastUpdate = "";
  auto tm = params.get("LastUpdateTime");
  if (!tm.empty()) {
    lastUpdate = timeAgo(QDateTime::fromString(QString::fromStdString(tm + "Z"), Qt::ISODate));
  }

  versionLbl->setText(getBrandVersion());
  lastUpdateLbl->setText(lastUpdate);
  updateBtn->setText("CHECK");
  updateBtn->setEnabled(true);
  gitBranchLbl->setText(QString::fromStdString(params.get("GitBranch")));
  gitCommitLbl->setText(QString::fromStdString(params.get("GitCommit")).left(10));
  osVersionLbl->setText(QString::fromStdString(Hardware::get_os_version()).trimmed());
}

C2NetworkPanel::C2NetworkPanel(QWidget *parent) : QWidget(parent) {
  QVBoxLayout *layout = new QVBoxLayout(this);
  layout->setContentsMargins(50, 0, 50, 0);

  ListWidget *list = new ListWidget();
  list->setSpacing(30);
  auto timezone_row = new QHBoxLayout();
  auto timezone_label = new QLabel(tr("타임존"));
  timezone_label->setToolTip(tr("선택한 시간대는 주행 종료 후 5초 이내에 적용됩니다."));
  timezone_row->addWidget(timezone_label, 1);
  timezone_select = new QComboBox(this);
  timezone_select->setView(new QListView(timezone_select));
  timezone_select->setMinimumSize(520, 100);
  timezone_select->setMaxVisibleItems(6);
  timezone_select->setStyleSheet(R"(
    QComboBox { font-size: 35px; padding: 20px; border-radius: 15px; background-color: #393939; }
    QComboBox QAbstractItemView { font-size: 35px; background-color: #393939; selection-background-color: #555555; }
    QComboBox QAbstractItemView::item { min-height: 80px; }
  )");
  QFile timezone_file("../assets/timezones.txt");
  if (timezone_file.open(QIODevice::ReadOnly | QIODevice::Text)) {
    QTextStream stream(&timezone_file);
    while (!stream.atEnd()) {
      const QString timezone_name = stream.readLine().trimmed();
      if (!timezone_name.isEmpty()) timezone_select->addItem(timezone_name);
    }
  }
  timezone_select->setEnabled(timezone_select->count() > 0);
  QScroller::grabGesture(timezone_select->view()->viewport(), QScroller::LeftMouseButtonGesture);
  QObject::connect(timezone_select, QOverload<int>::of(&QComboBox::activated), this, [=](int index) {
    if (Params().put("Timezone", timezone_select->itemText(index).toStdString()) != 0) {
      ConfirmationDialog::alert(tr("타임존을 저장하지 못했습니다. 다시 시도해 주세요."), this);
      const QString saved = QString::fromStdString(Params().get("Timezone"));
      timezone_select->setCurrentText(saved.isEmpty() ? "Asia/Seoul" : saved);
    }
  });
  timezone_row->addWidget(timezone_select);
  list->addItem(timezone_row);
#ifdef QCOM
  auto wifiBtn = new ButtonControl("Wi-Fi Settings", "OPEN");
  QObject::connect(wifiBtn, &ButtonControl::clicked, [=]() { HardwareEon::launch_wifi(); });
  list->addItem(wifiBtn);

  auto tetheringBtn = new ButtonControl("Tethering Settings", "OPEN");
  QObject::connect(tetheringBtn, &ButtonControl::clicked, [=]() { HardwareEon::launch_tethering(); });
  list->addItem(tetheringBtn);
#endif
  ipaddress = new LabelControl("IP Address", "");
  list->addItem(ipaddress);

  list->addItem(new SshToggle());
  list->addItem(new SshControl());
  layout->addWidget(list);
  layout->addStretch(1);
}

void C2NetworkPanel::showEvent(QShowEvent *event) {
  const QString saved_timezone = QString::fromStdString(Params().get("Timezone")).trimmed();
  timezone_select->setCurrentIndex(timezone_select->findText(saved_timezone.isEmpty() ? "Asia/Seoul" : saved_timezone));
  ipaddress->setText(getIPAddress());
}

QString C2NetworkPanel::getIPAddress() {
  std::string result = util::check_output("ifconfig wlan0");
  if (result.empty()) return "";

  const std::string inetaddrr = "inet addr:";
  std::string::size_type begin = result.find(inetaddrr);
  if (begin == std::string::npos) return "";

  begin += inetaddrr.length();
  std::string::size_type end = result.find(' ', begin);
  if (end == std::string::npos) return "";

  return result.substr(begin, end - begin).c_str();
}

QWidget *network_panel(QWidget *parent) {
#ifdef QCOM
  return new C2NetworkPanel(parent);
#else
  return new Networking(parent);
#endif
}

static QStringList get_list(const char* path)
{
  QStringList stringList;
  QFile textFile(path);
  if(textFile.open(QIODevice::ReadOnly))
  {
      QTextStream textStream(&textFile);
      while (true)
      {
        QString line = textStream.readLine();
        if (line.isNull())
            break;
        else
            stringList.append(line);
      }
  }
  return stringList;
}

void SettingsWindow::showEvent(QShowEvent *event) {
  setCurrentPanel(0);
}

void SettingsWindow::setCurrentPanel(int index, const QString &param) {
  panel_widget->setCurrentIndex(index);
  nav_btns->buttons()[index]->setChecked(true);
  if (!param.isEmpty()) {
    emit expandToggleDescription(param);
  }
}

SettingsWindow::SettingsWindow(QWidget *parent) : QFrame(parent) {

  sidebar_widget = new QWidget;
  QVBoxLayout *sidebar_layout = new QVBoxLayout(sidebar_widget);
  sidebar_layout->setMargin(0);
  panel_widget = new QStackedWidget();
  panel_widget->setStyleSheet(R"(
    border-radius: 30px;
    background-color: #292929;
  )");

  QPushButton *close_btn = new QPushButton("← Back");
  close_btn->setStyleSheet(R"(
    QPushButton {
      font-size: 50px;
      font-weight: bold;
      margin: 0px;
      padding: 15px;
      border-width: 0;
      border-radius: 30px;
      color: #dddddd;
      background-color: #444444;
    }
    QPushButton:pressed {
      background-color: #3B3B3B;
    }
  )");
  close_btn->setFixedSize(300, 110);
  sidebar_layout->addSpacing(10);
  sidebar_layout->addWidget(close_btn, 0, Qt::AlignRight);
  sidebar_layout->addSpacing(10);
  QObject::connect(close_btn, &QPushButton::clicked, this, &SettingsWindow::closeSettings);

  DevicePanel *device = new DevicePanel(this);
  QObject::connect(device, &DevicePanel::reviewTrainingGuide, this, &SettingsWindow::reviewTrainingGuide);
  QObject::connect(device, &DevicePanel::showDriverView, this, &SettingsWindow::showDriverView);
  QObject::connect(device, &DevicePanel::closeSettings, this, &SettingsWindow::closeSettings);

  TogglesPanel *toggles = new TogglesPanel(this);
  QObject::connect(this, &SettingsWindow::expandToggleDescription, toggles, &TogglesPanel::expandToggleDescription);

  QList<QPair<QString, QWidget *>> panels = {
    {"Device", device},
    {"Network", network_panel(this)},
    {"Toggles", toggles},
    {"Software", new SoftwarePanel(this)},
    {"UI 설정", new UISettingsPanel(this)},
    {"조향", new VIPPanel(this)},
    {"Cruise", new CruisePanel(this)},
    {"롱컨", new LongitudinalPanel(this)},
    {"네비MAP", new CommunityPanel(this)},
    {"NOO", new NooPanel(this)},
  };

#ifdef ENABLE_MAPS
  auto map_panel = new MapPanel(this);
  panels.push_back({"Navigation", map_panel});
  QObject::connect(map_panel, &MapPanel::closeSettings, this, &SettingsWindow::closeSettings);
#endif

  const int padding = panels.size() > 7 ? 10 : (panels.size() > 3 ? 25 : 35);
  // 10 tabs (NOO added 2026-11-21) do not fit the 1080 px sidebar at 60 px: use 52 px and 8 px.
  const int nav_font = panels.size() > 9 ? 52 : 60;
  const int nav_padding = panels.size() > 9 ? 8 : padding;

  nav_btns = new QButtonGroup(this);
  for (auto &[name, panel] : panels) {
    QPushButton *btn = new QPushButton(name);
    btn->setCheckable(true);
    btn->setChecked(nav_btns->buttons().size() == 0);
    btn->setStyleSheet(QString(R"(
      QPushButton {
        color: grey;
        border: none;
        background: none;
        font-size: %2px;
        font-weight: 500;
        padding-top: %1px;
        padding-bottom: %1px;
      }
      QPushButton:checked {
        color: white;
      }
      QPushButton:pressed {
        color: #ADADAD;
      }
    )").arg(nav_padding).arg(nav_font));

    nav_btns->addButton(btn);
    sidebar_layout->addWidget(btn, 0, Qt::AlignRight);

    const int lr_margin = name != "Network" ? 50 : 0;
    panel->setContentsMargins(lr_margin, 25, lr_margin, 25);

    ScrollView *panel_frame = new ScrollView(panel, this);
    panel_widget->addWidget(panel_frame);

    QObject::connect(btn, &QPushButton::clicked, [=, w = panel_frame]() {
      btn->setChecked(true);
      panel_widget->setCurrentWidget(w);
    });
  }
  sidebar_layout->setContentsMargins(50, 50, 100, 50);

  QHBoxLayout *main_layout = new QHBoxLayout(this);

  sidebar_widget->setFixedWidth(500);
  main_layout->addWidget(sidebar_widget);
  main_layout->addWidget(panel_widget);

  setStyleSheet(R"(
    * {
      color: white;
      font-size: 50px;
    }
    SettingsWindow {
      background-color: black;
    }
  )");
}

void SettingsWindow::hideEvent(QHideEvent *event) {
#ifdef QCOM
  HardwareEon::close_activities();
#endif
}

/////////////////////////////////////////////////////////////////////////

CommunityPanel::CommunityPanel(QWidget* parent) : QWidget(parent) {

  main_layout = new QStackedLayout(this);

  homeScreen = new QWidget(this);
  QVBoxLayout* vlayout = new QVBoxLayout(homeScreen);
  vlayout->setContentsMargins(0, 20, 0, 20);

  homeWidget = new QWidget(this);
  QVBoxLayout* toggleLayout = new QVBoxLayout(homeWidget);
  homeWidget->setObjectName("homeWidget");

  ScrollView *scroller = new ScrollView(homeWidget, this);
  scroller->setVerticalScrollBarPolicy(Qt::ScrollBarAsNeeded);

  main_layout->addWidget(homeScreen);

  vlayout->addSpacing(10);
  vlayout->addWidget(scroller, 1);

  QPalette pal = palette();
  pal.setColor(QPalette::Background, QColor(0x29, 0x29, 0x29));
  setAutoFillBackground(true);
  setPalette(pal);

  toggleLayout->addWidget(new ParamControl(
      "McanHudTbt", "STOCK HUD NAVER TBT (M-CAN)",
      "켜짐: 네이버 회전 안내(화살표·거리·방면)를 순정 HUD 에 보냅니다. 판다와 차 M-CAN 사이에 저속(내결함)↔고속 CAN 변환기가 있어야 합니다. 변환기 없이 켜지 마세요(판다가 저속 M-CAN 에 직접 신호를 냄). 순정 내비는 목적지 없이 두세요. 재부팅 후 적용.",
      "../assets/offroad/icon_road.png", this));
  toggleLayout->addWidget(new ParamControl(
      "McanHudClock", "STOCK HUD CLOCK",
      "켜짐: 순정 HUD 방향 글자 자리에 시계(오후 3:25)를 보여 줍니다. 다음 안내까지 1km 이상 남은 직진 구간과 정차 중에만 시계, 그 밖에는 방향 이름입니다. 카메라·구간단속·톨게이트·경로 탐색 중에는 바꾸지 않습니다.",
      "../assets/offroad/icon_road.png", this));
  toggleLayout->addWidget(new ParamControl(
      "McanHudEta", "STOCK HUD ETA",
      "켜짐: 다음 안내까지 1km 이상 남은 직진 구간에서 방향 이름 대신 도착 예정 시각(도착 오후 3:40)을 보여 줍니다. 꺼지면 시계 설정에 따릅니다.",
      "../assets/offroad/icon_road.png", this));
  toggleLayout->addWidget(new ParamControl(
      "McanHudSignalTime", "STOCK HUD SIGNAL TIME",
      "켜짐: 정차 중 앞 신호가 빨간불이고 네이버 신호 정보(C-ITS)가 있으면 남은 시간(신호 23초)을 보여 줍니다. 없으면 시계.",
      "../assets/offroad/icon_road.png", this));
  toggleLayout->addWidget(new ParamControl(
      "McanHudLeadGo", "STOCK HUD LEAD DEPARTED",
      "켜짐: 정차 중 앞차가 출발했는데 내 차가 서 있으면 '앞차 출발'을 보여 줍니다(최대 10초).",
      "../assets/offroad/icon_road.png", this));
  toggleLayout->addWidget(new ParamControl(
      "McanHudCameraText", "STOCK HUD CAMERA DISTANCE",
      "켜짐: 카메라350m, 후면단속300m, 구간3.2km 89처럼 남은 거리(구간은 평균속도)를 보여 줍니다. 꺼짐: 후면단속·구간단속 글자만.",
      "../assets/offroad/icon_road.png", this));

  // ── S9 외부 클러스터 HUD ──────────────────────────────────

  toggleLayout->addWidget(new ParamControl(
      "EonClusterHud", "S20 EXTERNAL HUD",
      "EON 주행 데이터를 S20 앱으로 전송합니다. 아래 출력 대상에서 외부 HUD와 S20 화면을 선택할 수 있습니다.",
      "../assets/offroad/icon_road.png", this));
  toggleLayout->addWidget(new ParamControl(
      "EonClusterHudShowOwnMap", "EON SHOW OWN MAP",
      "켜짐: S20 외부 HUD가 켜져 있어도 이온 자체 화면에 지도/ATC를 계속 표시합니다. 꺼짐(기본): S20 연결 중엔 이온 화면 지도가 숨겨집니다.",
      "../assets/offroad/icon_road.png", this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudFps", "S20 HUD FPS",
      "EON 주행정보 송신과 S20 렌더링 속도입니다. 권장값 10 / 0은 화면 정지(연결유지 2Hz) / 10 초과는 EON 송신 10Hz 상한.",
      "../assets/offroad/icon_road.png", 0, 15, 1, 0, 10, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudMapFps", "S20 HUD MAP FPS",
      "티맵 지도 수신·파일검사·S20 전송 속도입니다. 권장값 3 / 부하 최소 2 / 움직임 우선 5.",
      "../assets/offroad/icon_road.png", 2, 5, 1, 0, 3, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudBrightness", "S20 HUD BRIGHTNESS", "S20 외부 HUD 밝기: 0 주야간 자동 / 1~100 고정",
      "../assets/offroad/icon_road.png", 0, 100, 5, 0, 0, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudDayBrightness", "S20 HUD DAY BRIGHTNESS",
      "자동 밝기(0)에서 오전 7시부터 오후 7시 전까지 적용할 주간 밝기입니다.",
      "../assets/offroad/icon_road.png", 1, 100, 5, 0, 65, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudNightBrightness", "S20 HUD NIGHT BRIGHTNESS",
      "자동 밝기(0)에서 오후 7시부터 다음 날 오전 7시 전까지 적용할 야간 밝기입니다.",
      "../assets/offroad/icon_road.png", 1, 100, 5, 0, 35, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudJpegQuality", "S20 HUD JPEG QUALITY",
      "S20에서 생성해 외부 HUD로 보내는 JPEG 품질입니다. 권장값 55 / 선명도 우선 60. EON CPU 영향은 작습니다.",
      "../assets/offroad/icon_road.png", 20, 95, 1, 0, 55, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudOutputMode", "S20 HUD OUTPUT MODE",
      "1: 주행 / 지도 / 시스템   2: 실시간 디버그   3: S20 리모트(폰 상태·USB 진단)",
      "../assets/offroad/icon_road.png", 1, 3, 1, 0, 1, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudLayoutMode", "S20 HUD LAYOUT MODE",
      "1: 주행 + 티맵 + 시스템 정보 / 2: 주행 + 티맵만(우측 정보판 숨김, 티맵 폭 확장)",
      "../assets/offroad/icon_road.png", 1, 2, 1, 0, 1, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudNaviLayout", "S20 HUD NAVI LAYOUT",
      "0: 주행모드(위 LAYOUT MODE 배치) / 1: 네비모드(지도 8 : 주행 2) / 2: 자동(길안내 중에는 네비모드, 안내가 끝나고 5초 뒤 주행모드). 휴대폰 지도도 네비모드에서는 가로로 넓게 보냅니다.",
      "../assets/offroad/icon_road.png", 0, 2, 1, 0, 0, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudMapScaleTmap", "S20 HUD NAVI MAP SIZE TMAP",
      "네비모드에서 티맵 지도 크기(%). 휴대폰 앱 원본 지도를 100으로 볼 때의 크기입니다. 작을수록 더 넓게, 100보다 크면 원본보다 크게 보입니다(최대 200). 기본 70.",
      "../assets/offroad/icon_road.png", 30, 200, 5, 0, 70, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudMapScaleKakao", "S20 HUD NAVI MAP SIZE KAKAO",
      "네비모드에서 카카오 지도 크기(%). 휴대폰 앱 원본 지도를 100으로 볼 때의 크기입니다. 작을수록 더 넓게, 100보다 크면 원본보다 크게 보입니다(최대 200). 기본 70.",
      "../assets/offroad/icon_road.png", 30, 200, 5, 0, 70, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudMapScaleNaver", "S20 HUD NAVI MAP SIZE NAVER",
      "네비모드에서 네이버 지도 크기(%). 휴대폰 앱 원본 지도를 100으로 볼 때의 크기입니다. 작을수록 더 넓게, 100보다 크면 원본보다 크게 보입니다(최대 200). 기본 70.",
      "../assets/offroad/icon_road.png", 30, 200, 5, 0, 70, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudNavApp", "NAVIGATION APP",
      "EON에서 휴대폰 내비를 선택합니다. 0: 선택 안 함 / 1: 티맵 / 2: 네이버지도 / 3: 카카오내비. 변경하면 S20에서 선택한 앱이 자동 실행됩니다.",
      "../assets/offroad/icon_road.png", 0, 3, 1, 0, 1, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudGuardrail", "S20 HUD GUARDRAIL",
      "0: 끔 / 1: 켬. 모델이 인식한 도로경계 위에만 세웁니다. 경계가 없는 구간에는 나오지 않습니다.",
      "../assets/offroad/icon_road.png", 0, 1, 1, 0, 1, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudHaze", "S20 HUD HAZE",
      "지평선 근처 원경을 배경색으로 흐리는 정도(%). 0: 끔 / 55: 기본. 값이 클수록 먼 노면이 배경에 녹아듭니다.",
      "../assets/offroad/icon_road.png", 0, 100, 5, 0, 55, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudRoadZ", "S20 HUD ROAD Z",
      "오르막·내리막 표현 강도(%). 100: 모델 값 그대로 / 0: 평지 / 음수: 위아래 반전(오르막이 꺼져 보일 때 -100).",
      "../assets/offroad/icon_road.png", -300, 300, 10, 0, 100, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudPitchDyn", "S20 HUD PITCH DYN",
      "가감속·요철로 차가 기울 때 수평선이 따라 움직이는 정도(%). 0: 끔(정지 캘리브만), 클수록 화면이 많이 흔들립니다.",
      "../assets/offroad/icon_road.png", 0, 200, 10, 0, 60, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudViewPitch", "S20 HUD VIEW PITCH (X0.1°)",
      "주행씬 수평선의 차량별 장착 보정입니다. 값 증가(+): 도로가 화면 아래쪽으로 이동 / 값 감소(-): 위쪽으로 이동. 정지 상태에서 실제 도로 소실점과 맞추십시오.",
      "../assets/offroad/icon_road.png", -50, 50, 1, 0, 0, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudTmapIcon", "S20 HUD TMAP ICON",
      "0(기본): 앱 내장 화살표 그림.\n1: 티맵 compact 스트림 사용 — 이 스트림은 아이콘이 아니라 화살표+거리+도로명이 한 장에 그려진 미니 배너라, 켜면 검은 박스나 배너 중복으로 보일 수 있습니다.",
      "../assets/offroad/icon_road.png", 0, 1, 1, 0, 0, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudJunction", "S20 HUD JUNCTION",
      "티맵 분기 실사 이미지와 도착정보 바.\n0: 끔 / 1: 실사 이미지만 / 2: 실사 + 도착·분·km 바",
      "../assets/offroad/icon_road.png", 0, 2, 1, 0, 2, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudScreenMode", "S20 HUD SCREEN MODE", "1: 자동(길안내/주행리포트) / 2: 실시간 디버그 / 3: 주행리포트 고정",
      "../assets/offroad/icon_road.png", 1, 3, 1, 0, 1, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudInfoBox", "S20 HUD INFO BOX",
      "주행패널 오른쪽 정보 박스.\n1: HUD 정보(온도·CPU·TPMS·LIMIT) / 2: 주행요약(시간·거리·속도·자동주행·급가감속) / 3: 학습(조향 오토튠·롱컨 LONG LEARN). 경고 팝업은 어느 쪽이든 그 위에 표시됩니다. 리모컨 정보 박스 버튼으로 1→2→3 순서로 바뀝니다.",
      "../assets/offroad/icon_road.png", 1, 3, 1, 0, 1, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudTheme", "S20 HUD THEME", "0: 지도 밝기 자동 / 1: 다크 / 2: 라이트. 자동은 네이버·티맵 지도 배경 밝기에 맞춰 주행화면을 전환합니다. 판별 불가·지도 끊김 시 시간 기준을 사용합니다.",
      "../assets/offroad/icon_road.png", 0, 2, 1, 0, 0, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudOrientation", "S20 HUD ORIENTATION", "0: 기본 / 2: 180도 회전",
      "../assets/offroad/icon_road.png", 0, 2, 2, 0, 0, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudMirror", "S20 HUD MIRROR", "0: 기본 / 1: 좌우 미러",
      "../assets/offroad/icon_road.png", 0, 1, 1, 0, 0, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudPathFlip", "S20 HUD SCENE FLIP",
      "0: 정상 / 1: 주행화면 전체 좌우반전 (패스·차선·차량·배경·가드레일, 글자 제외)",
      "../assets/offroad/icon_road.png", 0, 1, 1, 0, 0, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudLanguage", "S20 HUD LANGUAGE", "0: 한국어 / 1: English",
      "../assets/offroad/icon_road.png", 0, 1, 1, 0, 0, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudRadarInfo", "S20 HUD RADAR INFO", "0: 숨김 / 1,3: 앞차 상대속도 / 2,4: 앞차 거리+상대속도",
      "../assets/offroad/icon_road.png", 0, 4, 1, 0, 4, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "EonClusterHudNavRoute", "S20 HUD NAV ROUTE",
      "1(기본): 근거리에서 modelV2 와 일치할 때만 티맵 경로 의도를 반투명 선으로 표시 / 0: 숨김",
      "../assets/offroad/icon_road.png", 0, 1, 1, 0, 1, this));

  toggleLayout->addWidget(horizontal_line());

  toggleLayout->addWidget(new LabelControl("NOO·리모컨·깜빡이",
      "", "NOO, 블루투스 리모컨, DH 깜빡이 설정은 왼쪽 NOO 탭으로 옮겼습니다."));

  toggleLayout->addWidget(horizontal_line());

  toggleLayout->addWidget(new LabelControl("커브 자동감속",
      "", "비전(카메라 모델)과 내비 경로(티맵·네이버 공통) 두 곳에서 커브 목표속도를 구해 더 낮은 쪽을 씁니다."));
  toggleLayout->addWidget(new ParamControl("TurnVisionControl",
                                           "커브 자동감속 사용",
                                           "켜짐: 커브 앞에서 자동으로 감속합니다. / 꺼짐: 커브 감속 없음.",
                                            "../assets/offroad/icon_road.png",
                                            this));
  toggleLayout->addWidget(new ParamValueControlF(
      "AutoCurveSpeedFactor", "1. 비전 커브 민감도 (×0.01)",
      "카메라 모델이 본 커브의 곡률을 얼마나 크게 볼지입니다. 값 증가(+): 같은 커브에서 더 많이 감속 / 값 감소(-): 덜 감속. 기본값: 120.",
      "../assets/offroad/icon_road.png", 50, 300, 5, 0, 120, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "MapTurnSpeedFactor", "2. 경로 커브 속도 비율 (%)",
      "내비 경로(티맵·네이버) 곡률로 계산한 커브 통과 속도에 곱하는 비율입니다. NOO 를 켰을 때만 적용됩니다. 값 증가(+): 더 빠르게 통과(감속 줄어듦) / 값 감소(-): 더 느리게. 기본값: 90.",
      "../assets/offroad/icon_road.png", 50, 150, 5, 0, 90, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "AutoCurveSpeedLowerLimit", "3. 커브 최저 속도 (km/h)",
      "비전·티맵 커브 목표속도가 이 값 아래로는 내려가지 않습니다. 값 증가(+): 급커브에서도 이 속도 유지 / 값 감소(-): 더 느리게까지 감속. 기본값: 30.",
      "../assets/offroad/icon_speed_limit.png", 5, 80, 5, 0, 30, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "AutoCurveSpeedDecelRate", "4. 커브 감속 세기 (×0.01m/s²)",
      "비전·내비 경로 커브 앞에서 감속을 시작하는 세기입니다(남은 거리로 계산). 값 감소(-): 일찍·부드럽게 / 값 증가(+): 늦게·강하게. 0: 카메라 감속 세기와 같은 값 사용. 기본값: 0.",
      "../assets/offroad/icon_road.png", 0, 300, 10, 0, 0, this));
  toggleLayout->addWidget(horizontal_line());
  toggleLayout->addWidget(new LabelControl("과속카메라·구간단속 감속",
      "", "감속 시작 거리는 '감속 세기'와 목표속도에서 자동 계산됩니다. 세기를 낮출수록 더 멀리서 부드럽게 시작하고, 높일수록 카메라 가까이에서 급하게 줄입니다."));
  toggleLayout->addWidget(new ParamValueControlF(
      "AutoNaviSpeedDecelRate", "1. 감속 세기 (×0.01m/s²)",
      "카메라·구간단속 감속 강도입니다(커브는 위 그룹의 '커브 감속 세기'가 0일 때만 이 값을 씀). 값 감소(-): 일찍·부드럽게 시작 / 값 증가(+): 늦게·강하게. 기본값: 80.",
      "../assets/offroad/icon_speed_limit.png", 10, 300, 10, 0, 80, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "AutoNaviSpeedCtrlEnd", "2. 감속 완료 지점 (카메라 N초 전)",
      "이 시점(카메라까지 남은 주행시간)에 제한속도 도달을 완료합니다. 값 증가(+): 더 멀리서 완료(감속 시작도 앞당겨짐) / 값 감소(-): 카메라 직전에 완료. 기본값: 7.",
      "../assets/offroad/icon_speed_limit.png", 3, 20, 1, 0, 7, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "AutoNaviSpeedReleaseDist", "3. 가속 복귀 지점 (카메라 N m 전)",
      "카메라 도달 N m 전에 감속 유지를 끝내고 설정속도로 복귀합니다. 0: 카메라를 지난 뒤 복귀(기본). 실제 단속 지점은 카메라보다 앞일 수 있어 10 이하를 권장합니다.",
      "../assets/offroad/icon_speed_limit.png", 0, 50, 5, 0, 0, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "AutoNaviSectionBoost", "4. 구간단속 보상 가속 (km/h)",
      "구간단속 중 평균속도가 제한속도보다 낮으면, 남은 거리에서 평균을 (제한속도-2)까지 맞추도록 목표속도를 최대 N km/h 올립니다. 구간 종점 앞에서는 다시 목표속도로 감속하며, 설정속도는 넘지 않습니다. 0: 끔. 기본값: 10.",
      "../assets/offroad/icon_speed_limit.png", 0, 30, 1, 0, 10, this));
  toggleLayout->addWidget(horizontal_line());
  toggleLayout->addWidget(new LabelControl("과속방지턱 감속", "", "카메라와 별도로 방지턱만의 목표속도·완료 지점입니다."));
  toggleLayout->addWidget(new ParamValueControlF(
      "AutoNaviSpeedBumpSpeed", "방지턱 통과 속도 (km/h)",
      "방지턱 통과 목표속도입니다(카메라 비율 미적용). 기본값: 35.",
      "../assets/offroad/icon_speed_limit.png", 10, 100, 5, 0, 35, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "AutoNaviSpeedBumpTime", "방지턱 감속 완료 지점 (N초 전)",
      "방지턱까지 남은 주행시간이 이 값일 때 목표속도 도달을 완료합니다. 기본값: 1.",
      "../assets/offroad/icon_speed_limit.png", 1, 50, 1, 0, 1, this));
  toggleLayout->addWidget(horizontal_line());
  toggleLayout->addWidget(new ParamControl("HapticFeedbackWhenSpeedCamera",
                                            "SPEED CAMERA HAPTIC",
                                            "켜짐: 과속카메라가 감지되면 핸들 진동으로 알립니다.",
                                            "../assets/offroad/icon_openpilot.png",
                                            this));
}

/////////////////////////////////////////////////////////////////////////

// NOO 탭: 내비 연동(NOO) 회전·차선변경, 블루투스 리모컨, DH B-CAN 깜빡이 (2026-11-21, 네비MAP 에서 분리).
NooPanel::NooPanel(QWidget* parent) : QWidget(parent) {
  QVBoxLayout *toggleLayout = new QVBoxLayout(this);
  toggleLayout->setContentsMargins(0, 20, 0, 20);

  // ── NOO ─────────────────────────────────────────────────
  toggleLayout->addWidget(new ParamControl(
      "NavigationOnOpenpilot", "NAVIGATION ON OPENPILOT",
      "티맵 경로 기반 회전조향·회전감속과 분기·권장차로 차선변경을 하나로 수행합니다. "
      "차선변경은 modelV2 현재차로, 차로 수, 도로경계와 BSD가 모두 확실할 때 한 차로씩만 작동합니다.",
      "../assets/offroad/icon_road.png", this));

  toggleLayout->addWidget(new ParamValueControlF(
      "NooMode", "NOO MODE",
      "캐럿식 적극 개입 기능을 고릅니다.\n0: 회전조향 + 조기 차로준비 + 회전감속 / 1: 회전조향 + 조기 차로준비 (회전감속 없음) / 2: 조기 차로준비만 / 3: 회전감속만",
      "../assets/offroad/icon_road.png", 0, 3, 1, 0, 3, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "NooTurnSpeed", "NOO TURN SPEED",
      "NOO 회전 구간 목표속도(km/h)입니다. 값 증가(+): 더 빠르게 회전 / 값 감소(-): 더 많이 감속.",
      "../assets/offroad/icon_speed_limit.png", 20, 60, 5, 0, 30, this));

  toggleLayout->addWidget(new ParamValueControlF(
      "NooTurnEndTime", "NOO DECEL TIMING",
      "NOO 회전감속 준비시간(초)입니다. 값 증가(+): 더 일찍 감속 시작 / 값 감소(-): 회전에 가까워져 감속.",
      "../assets/offroad/icon_road.png", 2, 12, 1, 0, 6, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "NooLaneChangeSpeed", "NOO LANE CHANGE MIN SPEED",
      "일반 NOO 차선준비의 최저속도(km/h)입니다. 회전차로 저속 대기가 켜져 있으면 현재 좌·우회전의 차로 준비는 예외로 10km/h 이상에서 실제 옆 차로·도로경계·BSD를 확인하고 시작합니다. 분기·다음 회전·리모컨·레버에는 예외가 적용되지 않습니다. 기본값: 30.",
      "../assets/offroad/icon_road.png", 10, 60, 10, 0, 30, this));
  toggleLayout->addWidget(new ParamControl(
      "NooTurnPocket", "NOO 회전차로 저속 대기",
      "현재 좌·우회전의 차로 준비를 정차 중에도 대기합니다. 설정 최저속도 미만에서는 10km/h 이상·실제 옆 차로·도로경계·BSD 조건을 모두 확인해야 진입합니다. 왼쪽은 설정과 관계없이 같은 방향 핸들 토크 확인이 필요합니다. 브레이크·반대 조향·경로 이탈·위치 오류 시 진입하지 않습니다. 기본값: 켜짐.",
      "../assets/offroad/icon_road.png", this));
  toggleLayout->addWidget(new ParamValueControlF(
      "LaneChangeNeedTorque", "NOO·리모컨 차선변경 시작 방식 (캐럿)",
      "NOO(내비 연동)와 리모컨의 가상 깜빡이 차선변경 시작 조건입니다. -1: NOO·리모컨 자동 차선변경 사용 안 함 / 0: 조건이 맞으면 즉시 시작 / 1: 깜빡이만 준비하고 운전자가 같은 방향으로 핸들을 살짝 밀어야 시작(토크 필요). 레버 깜빡이 차선변경에는 영향 없음. 기본값: 0.\\n"
      "※ NOO MODE 가 3(회전감속만)이면 이 값과 무관하게 NOO 차선변경은 작동하지 않습니다 — 둘 다 확인하세요.",
      "../assets/offroad/icon_road.png", -1, 1, 1, 0, 0, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "RemoteLaneChangeDelay", "REMOTE LANE CHANGE DELAY",
      "리모컨 차선변경: 깜빡이를 켜고 이 시간만큼 기다린 뒤 차선변경을 시작합니다(0.1초 단위, 10 = 1.0초). 0: 즉시. 레버의 AUTO LANE CHANGE DELAY와 별개입니다. 리모컨 차선변경의 최저속도는 NOO 값이 아니라 조향 탭의 AUTO LANE CHANGE MIN SPEED(기본 50km/h)를 따릅니다. 기본값: 10.",
      "../assets/offroad/icon_road.png", 0, 30, 1, 0, 10, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "NooRouteSteer", "NOO ROUTE STEER (경로선 회전 보조)",
      "NOO 회전 직전(60m 안, 50km/h 이하)에 내비 경로선의 모양을 조향에 섞습니다. 0: 끔 / 1: 표시만(화면 아래 map=NN%(표시), 조향은 그대로) / 2: 조향 적용(20km/h 이하 최대 60%, 50km/h에서 0%). 네이버는 NAVER HUD 모듈 업데이트(경로 앞 800m 원본 좌표) 후 정확해집니다. 핸들을 잡거나 반대로 돌리면 바로 꺼집니다. 처음엔 1로 회전마다 표시가 맞는지 확인한 뒤 2로 바꾸세요. 기본값: 0.",
      "../assets/offroad/icon_road.png", 0, 2, 1, 0, 0, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "NooHighwayPrepare", "NOO HIGHWAY EXIT PREPARE (m)",
      "고속도로(제한속도 80km/h 이상) 진출로(분기)에서 차로 준비를 시작하는 최대 거리(m)입니다. 옮길 차로 수 × 300m + 200m 만큼 앞에서 시작하고 이 값을 넘지 않습니다. 예: 3차로 옮김 → 1100m 지만 설정 1000이면 1000m. 0: 끔(예전처럼 약 350m). 진출 전 다른 출구 전용 차로로 빠지지 않는지 처음엔 지켜보세요. 기본값: 1000.",
      "../assets/offroad/icon_road.png", 0, 2000, 100, 0, 1000, this));
  toggleLayout->addWidget(new ParamValueControlF(
      "NooLaneChangeDelay", "NOO LANE CHANGE DELAY",
      "NOO(내비 연동) 차선변경: 깜빡이를 켜고 이 시간만큼 기다린 뒤 차선변경을 시작합니다(0.1초 단위, 10 = 1.0초). 0: 즉시(예전 동작). NOO 차선변경 시작 방식이 1(토크 필요)이면 이 값 대신 핸들 토크로 시작합니다. 기본값: 10.",
      "../assets/offroad/icon_road.png", 0, 30, 1, 0, 10, this));

  toggleLayout->addWidget(horizontal_line());

  // ── EON 블루투스 리모컨 (bt_remote) ───────────────────────

  auto btRemoteToggle = new ParamControl("BtRemoteEnabled", "BLUETOOTH REMOTE",
      "EON에 직접(UHID) 페어링한 클래식 블루투스 리모컨으로 크루즈 버튼과 차로변경 요청을 보냅니다. 켜면 EON 블루투스도 켜지고 재부팅 후에도 유지됩니다. 깜빡이 램프는 켜지지 않습니다.",
      "../assets/offroad/icon_openpilot.png", this);
  toggleLayout->addWidget(btRemoteToggle);
  toggleLayout->addWidget(new ParamControl("DhBcanBlinker", "DH B-CAN BLINKER (ESP32)",
      "켜짐: 리모컨·NOO 차로변경 때 B-CAN ESP32(휴대폰 핫스팟 2.4GHz로 연결)에 원터치 깜빡이를 요청해 외부 램프를 5번 깜빡입니다. 레버로 시작한 차로변경에는 보내지 않습니다. 연결 상태는 주행 화면과 S20 HUD에 표시됩니다.",
      "../assets/offroad/icon_openpilot.png", this));
  toggleLayout->addWidget(new ParamControl("DhBcanBlinkerHold", "DH BLINKER HOLD (REMOTE)",
      "켜짐: 리모컨 좌/우를 누르면 5번이 아니라 반대쪽 버튼을 누를 때까지 계속 깜빡입니다(레버를 끝까지 내린 것처럼). 운전자가 레버를 쓰거나, 차선을 넘어 차로변경이 끝나면(STOP AFTER LANE CHANGE 켜짐), 또는 3분이 지나면 꺼집니다. ESP32 펌웨어 2026-11-16 이후 필요. 꺼짐: 원터치 5번.",
      "../assets/offroad/icon_openpilot.png", this));
  toggleLayout->addWidget(new ParamControl("DhBcanBlinkerCancel", "DH BLINKER STOP AFTER LANE CHANGE",
      "켜짐: 리모컨·NOO 차로변경에서 차가 차선을 넘어가면(차선 인식, 없으면 시작 2초 후) ESP32가 반대쪽으로 레버를 짧게 쳐서 남은 원터치 점멸을 끕니다. 5번 다 깜빡이면 뒤차가 한 번 더 바꾸는 줄 알 수 있어서입니다. ESP32 펌웨어 2026-11-15 이후 필요. P단에서 시리얼 l 후 c로 반대쪽이 켜지지 않고 꺼지는지 먼저 확인하세요.",
      "../assets/offroad/icon_openpilot.png", this));
  auto remoteLearningAllowed = []() {
    if (Params().getBool("IsOffroad")) return true;
    const SubMaster &sm = *(uiState()->sm);
    if (!sm.alive("carState") || !sm.valid("carState")) return false;
    const auto car = sm["carState"].getCarState();
    return car.getCanValid() && car.getStandstill() &&
           car.getGearShifter() == cereal::CarState::GearShifter::PARK;
  };
  // A batteryless EON only runs with the ignition on, so pairing is allowed with the
  // engine running as long as the car is stopped in P (same rule as button learning).
  auto btRemotePair = new ButtonControl("리모컨 페어링 (Bluetooth 설정)", "OPEN",
      "Android Bluetooth 설정에서 리모컨을 페어링하세요. 위 BLUETOOTH REMOTE를 먼저 켜세요. 시동을 끄거나, 시동이 켜져 있으면 P단 정차 중에 여세요. 설정은 3분 후 닫힙니다. Android BACK은 누르지 마세요.");
  toggleLayout->addWidget(btRemotePair);
  connect(btRemotePair, &ButtonControl::clicked, [=]() {
    if (!remoteLearningAllowed()) {
      ConfirmationDialog::alert("P단에 놓고 정차한 상태에서 Bluetooth 설정을 여세요.", this);
      return;
    }
    // Android Settings is a separate activity from openpilot's native Qt UI.
    // Its Back button may reveal the NEOS setup launcher instead of returning
    // here, so close Settings ourselves after enough time to pair.
    if (!QProcess::startDetached("/system/bin/am", {"start", "-a", "android.settings.BLUETOOTH_SETTINGS"})) {
      ConfirmationDialog::alert("EON Android Bluetooth 설정을 열지 못했습니다.", this);
    } else {
      QTimer::singleShot(180000, this, []() {
        QProcess::startDetached("/system/bin/am", {"force-stop", "com.android.settings"});
      });
    }
  });
  auto btRemoteSetup = new ButtonControl("리모컨 버튼 설정", "LEARN",
      "기능과 누르기 방식을 고르고 리모컨 버튼을 눌러 배정합니다. 시동이 켜져 있어도 P단 정차 중에는 설정할 수 있습니다. 연결·끊김 기록과 반응 시간도 여기서 볼 수 있습니다.");
  toggleLayout->addWidget(btRemoteSetup);
  connect(btRemoteSetup, &ButtonControl::clicked, [=]() {
    if (!remoteLearningAllowed()) {
      ConfirmationDialog::alert("P단에 놓고 정차한 상태에서 버튼을 학습하세요.", this);
      return;
    }
    QDialog dialog(this);
    dialog.setWindowTitle("EON 블루투스 리모컨");
    dialog.setStyleSheet(
        "QDialog { background-color: #202020; }"
        "QLabel, QComboBox, QPushButton { color: white; font-size: 42px; }"
        "QComboBox { min-height: 90px; padding: 8px; background-color: #333333; }"
        "QPushButton { border-radius: 12px; background-color: #333333; }"
        "QPushButton:pressed { background-color: #555555; }"
        "QPushButton:disabled { color: #888888; }");
    auto layout = new QVBoxLayout(&dialog);
    layout->setContentsMargins(30, 30, 30, 30);
    layout->setSpacing(20);
    auto content = new QWidget(&dialog);
    auto contentLayout = new QVBoxLayout(content);
    contentLayout->setContentsMargins(10, 10, 30, 20);
    contentLayout->setSpacing(24);
    contentLayout->setSizeConstraint(QLayout::SetMinAndMaxSize);
    auto scroll = new ScrollView(content, &dialog);
    scroll->setVerticalScrollBarPolicy(Qt::ScrollBarAsNeeded);
    layout->addWidget(scroll, 1);
    auto instructions = new QLabel("리모컨을 EON에 페어링하고 켜 두세요.\n"
                                   "기능과 누르기 방식을 고른 다음 LEARN을 누르고 리모컨 버튼을 누르세요.\n"
                                   "첫 학습 버튼의 Bluetooth 장치만 이후 명령을 보낼 수 있습니다.\n"
                                   "아래 내용은 화면을 위로 밀어 확인하세요.");
    instructions->setWordWrap(true);
    instructions->setSizePolicy(QSizePolicy::Preferred, QSizePolicy::Minimum);
    contentLayout->addWidget(instructions);
    auto actions = new QComboBox(&dialog);
    // 음성 두 항목을 맨 위에 둔다. 12개는 EON 화면 높이를 넘어 아래쪽이 잘리고 스크롤바가 너무 작았다.
    const std::array<std::pair<const char *, const char *>, 12> remoteActions = {{
      {"음성 비서 (AI)", "voice"},
      {"RES / 속도 +1", "res"},
      {"SET / 속도 -1", "set"}, {"차간거리", "gap"}, {"ACC 취소", "cancel"},
      {"왼쪽 차선변경 요청", "lane_left"}, {"오른쪽 차선변경 요청", "lane_right"},
      {"RES 길게 / +10", "res_long"}, {"SET 길게 / -10", "set_long"},
      {"티맵 / 네이버 전환", "nav_toggle"}, {"HUD 정보 박스 전환", "hud_box"},
      {"NOO 켜기 / 끄기", "noo_toggle"}}};
    for (const auto &[label, command] : remoteActions) actions->addItem(label, command);
    // 화면 안에 들어가는 8개만 펼치고, 나머지는 목록을 손가락으로 끌어 스크롤한다.
    actions->setMaxVisibleItems(8);
    actions->view()->setVerticalScrollMode(QAbstractItemView::ScrollPerPixel);
    // 손가락으로 잡을 수 있게 스크롤바를 크게(폭 100px, 손잡이 최소 150px).
    actions->view()->setStyleSheet(
        "QScrollBar:vertical { width: 100px; background: #333333; }"
        "QScrollBar::handle:vertical { min-height: 150px; background: #888888; border-radius: 10px; }"
        "QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical { height: 0px; }");
    QScroller::grabGesture(actions->view()->viewport(), QScroller::LeftMouseButtonGesture);
    contentLayout->addWidget(actions);
    auto gestures = new QComboBox(&dialog);
    gestures->addItem("짧게 누르기", "short");
    gestures->addItem("길게 누르기", "long");
    gestures->addItem("두 번 누르기", "double");
    contentLayout->addWidget(gestures);
    auto status = new QLabel("LEARN을 누르면 45초 동안 리모컨 입력을 기다립니다.", &dialog);
    status->setWordWrap(true);
    status->setSizePolicy(QSizePolicy::Preferred, QSizePolicy::Minimum);
    contentLayout->addWidget(status);
    auto link = new QLabel(&dialog);
    link->setWordWrap(true);
    link->setSizePolicy(QSizePolicy::Preferred, QSizePolicy::Minimum);
    contentLayout->addWidget(link);
    auto saved = new QLabel(&dialog);
    saved->setWordWrap(true);
    saved->setSizePolicy(QSizePolicy::Preferred, QSizePolicy::Minimum);
    contentLayout->addWidget(saved);
    contentLayout->addStretch();
    auto showSaved = [&]() {
      auto json = QJsonDocument::fromJson(QByteArray::fromStdString(Params().get("BtRemoteMapping")));
      auto object = json.object();
      QStringList rows;
      for (auto it = object.begin(); it != object.end(); ++it) {
        rows << it.key() + " → " + it.value().toString();
      }
      saved->setText(rows.isEmpty() ? "저장된 버튼 없음" : "저장된 버튼:\n" + rows.join("\n"));
    };
    showSaved();
    // Keep these controls visible even when mappings and status span many lines.
    auto buttons = new QHBoxLayout();
    buttons->setSpacing(20);
    layout->addLayout(buttons);
    auto learn = new QPushButton("LEARN", &dialog);
    learn->setFixedHeight(110);
    buttons->addWidget(learn, 1);
    auto clear = new QPushButton("기기·배정 초기화", &dialog);
    clear->setFixedHeight(110);
    buttons->addWidget(clear, 1);
    auto close = new QPushButton("닫기", &dialog);
    close->setFixedHeight(110);
    buttons->addWidget(close, 1);
    connect(close, &QPushButton::clicked, &dialog, &QDialog::accept);
    QString request;
    QDateTime started;
    connect(clear, &QPushButton::clicked, &dialog, [&]() {
      if (!ConfirmationDialog::confirm("리모컨 기기 선택과 모든 버튼 배정을 지울까요?", &dialog)) return;
      if (!remoteLearningAllowed()) {
        status->setText("P단 정차 중에만 배정을 초기화할 수 있습니다.");
        return;
      }
      Params().remove("BtRemoteLearn");
      Params().remove("BtRemoteDevice");
      Params().remove("BtRemoteMapping");
      request.clear();
      learn->setEnabled(true);
      status->setText("배정을 지웠습니다. 기능을 선택하고 다시 학습하세요.");
      showSaved();
    });
    connect(learn, &QPushButton::clicked, &dialog, [&]() {
      if (!remoteLearningAllowed()) {
        status->setText("P단에 놓고 정차한 뒤 LEARN을 누르세요.");
        return;
      }
      request = actions->currentData().toString() + "|" + gestures->currentData().toString() + "|" +
                QUuid::createUuid().toString(QUuid::WithoutBraces).remove('-');
      Params().remove("BtRemoteStatus");
      if (Params().put("BtRemoteLearn", request.toStdString()) != 0) {
        status->setText("학습 요청을 저장하지 못했습니다.");
        request.clear();
        return;
      }
      started = QDateTime::currentDateTimeUtc();
      status->setText("리모컨 버튼을 누르세요. 마우스 커서 이동은 학습하지 않습니다.");
      learn->setEnabled(false);
    });
    QTimer poll(&dialog);
    connect(&poll, &QTimer::timeout, &dialog, [&]() {
      const bool allowed = remoteLearningAllowed();
      learn->setEnabled(allowed && request.isEmpty());
      clear->setEnabled(allowed);
      auto detail = QString::fromStdString(Params().get("BtRemoteStatus"));
      if (request.isEmpty()) link->setText(detail);
      if (!allowed) {
        if (!request.isEmpty()) {
          Params().remove("BtRemoteLearn");
          request.clear();
        }
        status->setText("학습 중지: P단에 놓고 정차한 뒤 LEARN을 누르세요.");
        return;
      }
      if (request.isEmpty()) return;
      auto pending = QString::fromStdString(Params().get("BtRemoteLearn"));
      if (pending.isEmpty()) {
        status->setText(detail);
        showSaved();
        request.clear();
        learn->setEnabled(true);
      } else if (started.secsTo(QDateTime::currentDateTimeUtc()) >= 45) {
        Params().remove("BtRemoteLearn");
        status->setText("입력 대기 시간이 지났습니다. 마지막 상태: " + detail);
        request.clear();
        learn->setEnabled(true);
      } else if (!detail.isEmpty()) {
        status->setText(detail);
      } else if (started.secsTo(QDateTime::currentDateTimeUtc()) >= 2) {
        status->setText("리모컨 입력 프로세스(bt_remote) 응답 없음");
      }
    });
    poll.start(250);
    setMainWindow(&dialog);
    dialog.exec();
    if (!request.isEmpty()) Params().remove("BtRemoteLearn");
    btRemoteToggle->refresh();
  });
}

SelectCar::SelectCar(QWidget* parent): QWidget(parent) {

  QVBoxLayout* main_layout = new QVBoxLayout(this);
  main_layout->setMargin(20);
  main_layout->setSpacing(20);

  QPushButton* back = new QPushButton("Back");
  back->setObjectName("back_btn");
  back->setFixedSize(500, 100);
  connect(back, &QPushButton::clicked, [=]() { emit backPress(); });
  main_layout->addWidget(back, 0, Qt::AlignLeft);

  QListWidget* list = new QListWidget(this);
  list->setStyleSheet("QListView {padding: 40px; background-color: #393939; border-radius: 15px; height: 140px;} QListView::item{height: 100px}");
  QScroller::grabGesture(list->viewport(), QScroller::LeftMouseButtonGesture);
  list->setVerticalScrollMode(QAbstractItemView::ScrollPerPixel);

  list->addItem("[ Not selected ]");

  QStringList items = get_list("/data/params/d/SupportedCars");
  list->addItems(items);
  list->setCurrentRow(0);

  QString selected = QString::fromStdString(Params().get("SelectedCar"));

  int index = 0;
  for(QString item : items) {
    if(selected == item) {
        list->setCurrentRow(index + 1);
        break;
    }
    index++;
  }

  QObject::connect(list, QOverload<QListWidgetItem*>::of(&QListWidget::itemClicked),
    [=](QListWidgetItem* item){
    if(list->currentRow() == 0)
        Params().remove("SelectedCar");
    else
        Params().put("SelectedCar", list->currentItem()->text().toStdString());
    emit selectedCar();
    });

  main_layout->addWidget(list);
}

CruisePanel::CruisePanel(QWidget* parent) : QWidget(parent) {
  QVBoxLayout* layout = new QVBoxLayout(this);
  layout->setContentsMargins(50, 20, 50, 20);
  layout->setSpacing(0);

  ListWidget* list = new ListWidget(this);
  list->setSpacing(0);

  list->addItem(new ParamValueControlF(
      "CruiseSpeedMin", "CRUISE SPEED MIN (km/h)",
      "롱컨의 최저 설정속도입니다. 값 증가(+): 처음 설정되는 속도가 높아짐 / 값 감소(-): 더 낮은 속도로 설정 가능.",
      "../assets/offroad/icon_road.png", 5, 30, 1, 0, 30, this));

  list->addItem(new ParamValueControlF(
      "SpeedFromPCM", "SPEED FROM PCM",
      "1: 순정 SCC 설정속도 사용 / 2: 오픈파일럿 설정속도와 사용자 크루즈 버튼 설정 사용.",
      "../assets/offroad/icon_road.png", 1, 2, 1, 0, 2, this));

  list->addItem(new ParamValueControlF(
      "AutoGasTokSpeed", "AUTO GAS TOK SPEED (km/h)",
      "가속페달 해제 후 자동재개가 가능한 최저속도입니다. 값 증가(+): 더 높은 속도에서만 재개 / 값 감소(-): 저속에서도 재개.",
      "../assets/offroad/icon_road.png", 5, 60, 1, 0, 30, this));

  list->addItem(new ParamValueControlF(
      "AutoGasCancelSpeed", "AUTO GAS CANCEL SPEED (km/h)",
      "이 속도 미만에서는 가속페달 해제 자동재개를 취소합니다. 값 증가(+): 자동재개 조건이 엄격해짐 / 값 감소(-): 저속 재개가 쉬워짐.",
      "../assets/offroad/icon_road.png", 0, 60, 1, 0, 30, this));

  list->addItem(new ParamValueControlF(
      "AutoGasTapSpeedIncrement", "GAS PEDAL TOK (km/h)",
      "자동 크루즈 활성 중 가속페달을 0.6초 미만으로 짧게 밟았다 놓을 때 설정속도를 올리는 값입니다. 0: 끔 / 5~30: 해당 km/h만큼 증가.",
      "../assets/offroad/icon_road.png", 0, 30, 5, 0, 5, this));

  list->addItem(new ParamValueControlF(
      "CruiseButtonMode", "CRUISE BUTTON MODE",
      "0: 기본 증감 / 1: RES·SET 사용자 단위 / 2: SET으로 현재속도 동기화 / 3: RES로 지정속도표 순환.",
      "../assets/offroad/icon_road.png", 0, 3, 1, 0, 0, this));

  list->addItem(new ParamValueControlF(
      "CruiseSpeedUnit", "CRUISE SPEED UNIT (km/h)",
      "버튼 모드 1~3의 속도 증감 단위입니다. 값 증가(+): 한 번에 속도가 크게 변함 / 값 감소(-): 세밀하게 변함.",
      "../assets/offroad/icon_road.png", 1, 20, 1, 0, 10, this));

  list->addItem(new ParamValueControlF(
      "CruiseSpeedUnitBasic", "CRUISE SPEED UNIT BASIC (km/h)",
      "버튼 모드 0에서 짧게 누를 때의 증감 단위입니다. 값 증가(+): 큰 폭으로 변경 / 값 감소(-): 작은 폭으로 변경.",
      "../assets/offroad/icon_road.png", 1, 10, 1, 0, 1, this));

  list->addItem(new ParamValueControlF(
      "CruiseButtonLongDelay", "CRUISE BUTTON LONG DELAY",
      "RES/SET 길게누름 판정시간(×0.01초)입니다. 값 증가(+): 더 오래 눌러야 작동 / 값 감소(-): 빠르게 길게누름으로 판정.",
      "../assets/offroad/icon_road.png", 30, 150, 5, 0, 40, this));

  const std::array<std::tuple<const char*, const char*, int, int>, 5> cruise_speed_table = {{
    {"CruiseSpeed1", "CRUISE SPEED1 (km/h)", 30, 0},
    {"CruiseSpeed2", "CRUISE SPEED2 (km/h)", 50, 30},
    {"CruiseSpeed3", "CRUISE SPEED3 (km/h)", 70, 30},
    {"CruiseSpeed4", "CRUISE SPEED4 (km/h)", 90, 30},
    {"CruiseSpeed5", "CRUISE SPEED5 (km/h)", 110, 30},
  }};
  for (const auto& [key, title, default_value, min_value] : cruise_speed_table) {
    list->addItem(new ParamValueControlF(
        key, title, "버튼 모드 3의 순환 설정속도입니다. 1단계 값 0: 현재 도로 제한속도 사용 / 값 증가(+): 해당 단계 속도가 높아짐.",
        "../assets/offroad/icon_road.png", min_value, 145, 5, 0, default_value, this));
  }

  list->addItem(new ParamValueControlF(
      "AutoSpeedUptoRoadSpeedLimit", "AUTO SPEED UPTO ROAD SPEED LIMIT (%)",
      "앞차를 따라 설정속도를 올릴 수 있는 도로 제한속도 비율입니다. 값 증가(+): 더 높은 속도까지 증속 / 값 감소(-): 증속 상한이 낮아짐 / 0: 끔.",
      "../assets/offroad/icon_road.png", 0, 120, 5, 0, 0, this));

  list->addItem(new ParamValueControlF(
      "AutoRoadSpeedAdjust", "AUTO ROAD SPEED ADJUST (%)",
      "0: 설정속도 유지 / +값 증가: 제한속도 하락을 더 많이 반영 / +값 감소: 천천히 반영 / 음수: 새 제한속도로 즉시 변경.",
      "../assets/offroad/icon_road.png", -100, 100, 10, 0, 0, this));

  list->addItem(new ParamValueControlF(
      "AutoRoadSpeedLimitOffset", "AUTO ROAD SPEED LIMIT OFFSET (km/h)",
      "도로 제한속도에 더하는 값입니다. 양수(+): 제한속도보다 높게 설정 / 음수(-): 제한속도보다 낮게 설정.",
      "../assets/offroad/icon_road.png", -30, 30, 1, 0, 0, this));

  list->addItem(new ParamValueControlF(
      "AutoNaviSpeedSafetyFactor", "AUTO NAVI SPEED SAFETY FACTOR (%)",
      "카메라·구간단속 목표속도 비율입니다. 값 증가(+): 목표속도가 높아져 감속이 줄어듦 / 값 감소(-): 더 낮게 감속 / 100: 원래 속도.",
      "../assets/offroad/icon_road.png", 80, 120, 1, 0, 105, this));

  list->addItem(new ParamControl(
      "AutoGasResumeGuard", "AUTO GAS RESUME GUARD",
      "켜짐: 가속페달 해제 자동재개 전에 크루즈 가능 상태와 안전조건을 확인합니다.",
      "../assets/offroad/icon_road.png", this));

  list->addItem(new ParamControl(
      "SccSmootherSyncGasPressed", "SCC SMOOTHER SYNC GAS PRESSED",
      "켜짐: 가속페달로 설정속도보다 빨라지면 현재 차량속도에 맞춰 설정속도를 올립니다.",
      "../assets/offroad/icon_road.png", this));

  list->addItem(new ParamValueControlF(
      "AutoResumeFromGas", "AUTO RESUME FROM GAS",
      "0: 끔 / 1: 조건 충족 시 재개 / 2: 조건 충족 또는 0.4초 미만의 짧은 가속 후 재개.",
      "../assets/offroad/icon_road.png", 0, 2, 1, 0, 1, this));

  list->addItem(new ParamValueControlF(
      "AutoResumeFromGasSpeedMode", "AUTO RESUME FROM GAS SPEED MODE",
      "0: 현재속도 / 1: 이전 설정속도 / 2: 앞차가 있을 때 이전 설정속도 / 3: 정지점 60m 초과·가속 1초 초과 시 이전 설정속도로 재개.",
      "../assets/offroad/icon_road.png", 0, 3, 1, 0, 0, this));

  list->addItem(new ParamControl(
      "AutoResumeFromBrakeRelease", "AUTO RESUME FROM BRAKE RELEASE",
      "켜짐: 브레이크를 놓을 때 조향·신호·앞차 거리 또는 속도 안전조건을 만족하면 롱컨을 재개합니다.",
      "../assets/offroad/icon_road.png", this));

  list->addItem(new ParamValueControlF(
      "AutoResumeFromBrakeCarSpeed", "AUTO RESUME FROM BRAKE CAR SPEED (km/h)",
      "브레이크 해제 재개가 동작하는 최저 속도입니다(앞차 유무와 관계없음). 이 속도 미만(정지 포함)에서는 브레이크를 놓아도 재개하지 않습니다. 값 증가(+): 더 높은 속도에서만 재개 / 값 감소(-): 저속에서도 재개.",
      "../assets/offroad/icon_road.png", 5, 60, 1, 0, 30, this));

  list->addItem(new ParamValueControlF(
      "AutoResumeFromBrakeReleaseDist", "AUTO RESUME FROM BRAKE RELEASE DIST",
      "브레이크 해제 재개에 필요한 앞차 거리입니다. 값 증가(+): 앞차가 더 멀어야 재개 / 값 감소(-): 가까워도 재개.",
      "../assets/offroad/icon_road.png", 2, 50, 1, 0, 10, this));

  ScrollView *scroller = new ScrollView(list, this);
  scroller->setVerticalScrollBarPolicy(Qt::ScrollBarAsNeeded);
  layout->addWidget(scroller);
}
/////////////////////////////////////////////////////////////////////////

LongitudinalPanel::LongitudinalPanel(QWidget* parent) : QWidget(parent) {
  QVBoxLayout* layout = new QVBoxLayout(this);
  layout->setContentsMargins(50, 20, 50, 20);
  layout->setSpacing(0);

  ListWidget* list = new ListWidget(this);
  list->setSpacing(0);

  list->addItem(new ParamControl(
      "LongControlEnabled", "LONGITUDINAL CONTROL",
      "켜짐: 배선 개조가 완료된 현대·기아 차량에서 오픈파일럿이 가속과 제동을 제어합니다. 배선 개조가 안 된 차량에서는 켜지 마십시오.",
      "../assets/offroad/icon_road.png", this));
  list->addItem(horizontal_line());

  list->addItem(new ParamValueControlF(
      "TrafficStopMode", "E2E / ACC MODE",
      "0 ACC: 신호정지 끔 / 1 AUTO: 원거리 신호정지·출발준비에서 E2E / 2 APILOT: 신호정지는 ACC, 출발준비에서만 E2E / 3 VISION: 신호정지 끔, 레이더 없이 카메라로만 잡힌 앞차(90m 이내)에서만 E2E.",
      "../assets/img_experimental_white.svg", 0, 3, 1, 0, 2, this));

  list->addItem(new ParamControl(
      "FcwBlended", "FCW → E2E BRAKE ASSIST",
      "켜짐(OPTECH/dragonpilot DEC 방식): 앞차와 충돌이 예측되면(MPC FCW) ACC 대신 E2E(blended)로 바꿔 제동을 더 빨리 겁니다. 0.5초 유지 후 ACC로 돌아갑니다. 정차 중에는 동작하지 않습니다. 화면 배지 FCW. / 꺼짐: 기존과 같습니다.",
      "../assets/img_experimental_white.svg"));

  list->addItem(new ParamControl(
      "MixRadarInfo", "RADAR / VISION ACCEL BLEND",
      "켜짐(apilot-c2 방식): 비전 모델의 앞차 가속도가 레이더보다 크면 비전 값을 사용합니다. / 꺼짐: 레이더 가속도만 사용합니다. 앞차 첫 인식 때 제동이 툭 들어가면 끄세요.",
      "../assets/offroad/icon_road.png"));

  list->addItem(new ParamValueControlF(
      "StartAccelApply", "START ACCEL",
      "정지 후 출발 가속도 상한(×0.02m/s²)입니다. 앞차 출발 시 MPC 계획보다 높게 강제하지 않습니다. 값 증가(+): 더 빠르고 강하게 출발 / 값 감소(-): 천천히 출발 / 0: 추가 출발가속 끔.",
      "../assets/offroad/icon_openpilot.png", 0, 100, 5, 0, 0, this));

  list->addItem(new ParamValueControlF(
      "JerkStartLimit", "START JERK LIMIT",
      "정지 후 출발 초기 저크 제한(×0.1m/s³)입니다. 값 증가(+): 가속 반응이 빨라짐 / 값 감소(-): 출발이 부드러워짐. 권장값: 10.",
      "../assets/offroad/icon_openpilot.png", 5, 50, 1, 0, 10, this));

  list->addItem(new ParamValueControlF(
      "StopAccelApply", "STOPPING ACCEL",
      "정지 마무리 제동값(×-0.02m/s²)입니다. 값 증가(+): 정지 직전 제동이 강해짐 / 값 감소(-): 부드러워짐 / 0: 추가 제동 끔.",
      "../assets/offroad/icon_openpilot.png", 0, 100, 5, 0, 30, this));

  list->addItem(new ParamValueControlF(
      "StoppingDecelRate", "STOPPING DECEL RATE",
      "정지 마무리 제동이 증가하는 속도(×0.01m/s³)입니다. 값 증가(+): 제동이 빠르게 강해짐 / 값 감소(-): 정지 직전 제동이 부드러워짐. 기본값: 120.",
      "../assets/offroad/icon_openpilot.png", 20, 200, 1, 0, 120, this));

  list->addItem(new ParamValueControlF(
      "LowSpeedJerkBoost", "LOW SPEED DEPART BOOST (%)",
      "앞차를 따라 출발할 때 출발 가속이 올라가는 속도 배율입니다(18km/h까지 적용, 30km/h에서 해제, START JERK LIMIT을 넘지 않음). 값 증가(+): 정체구간 앞차 출발에 더 빨리 따라붙음. 기본값: 100(=부스트 없음).",
      "../assets/offroad/icon_openpilot.png", 100, 500, 10, 0, 100, this));

  list->addItem(new ParamValueControlF(
      "StandstillHoldApply", "STANDSTILL HOLD ACCEL",
      "완전히 정지한 뒤에만 사용하는 유지 제동값(×-0.02m/s²)입니다. 정지 접근 제동에는 영향을 주지 않습니다. 기본값 55 = -1.10m/s².",
      "../assets/offroad/icon_openpilot.png", 10, 100, 5, 0, 55, this));

  list->addItem(new ParamValueControlF(
      "StandstillReleaseSpeed", "STANDSTILL RELEASE SPEED",
      "정지 선행차가 확인되지 않은 상태에서 자동 출발을 시작하는 플래너 목표속도(×0.1m/s)입니다. 정지 선행차가 확인되면 실제 이동을 레이더로 확인하고, 레이더가 장시간 끊기면 다시 플래너 기준으로 자동 출발합니다. 가속페달·RES 는 항상 즉시 출발. 기본값: 2 (=0.2m/s).",
      "../assets/offroad/icon_openpilot.png", 2, 20, 1, 0, 2, this));

  list->addItem(new ParamValueControlF(
      "StandstillReleaseMs", "STANDSTILL RELEASE DELAY",
      "플래너 출발 요구가 이어져야 하는 시간(ms)입니다. 정지 선행차가 확인되면 새 레이더 샘플 2회로 실제 이동을 확인하며, 레이더가 1.5초 이상 끊기면 이 지연값으로 자동 출발합니다. 기본값: 100.",
      "../assets/offroad/icon_openpilot.png", 50, 2000, 50, 0, 100, this));

  list->addItem(new ParamControl(
      "EarlyHoldRelax", "EARLY HOLD RELAX",
      "켜짐: 정지한 앞차가 움직이기 시작하는 기미가 보이면 출발 판정 전부터 정지유지 제동을 줄이고 StopReq를 미리 해제해 SCC 출발 지연을 줄입니다. 음수 제동 명령은 유지하며, 완전히 선 뒤 1초가 지나야 동작하고 0.8초 안에 출발이 이어지지 않거나 차가 움직이면 즉시 원래 유지 제동으로 돌아갑니다. 정지 중 차가 찔끔 움직이면 끄세요.",
      "../assets/offroad/icon_openpilot.png", this));

  list->addItem(new ParamControl(
      "FastLeadRelease", "FAST LEAD RELEASE",
      "켜짐: 정지 앞차의 출발을 필터 속도보다 0.1~0.25초 빠른 레이더 원래 속도로도 확인합니다(레이더 앞차·새 샘플 2회 연속 확인은 그대로). 잘못 출발하는 느낌이 있으면 끄세요.",
      "../assets/offroad/icon_openpilot.png", this));

  list->addItem(new ParamValueControlF(
      "SoftHoldMode", "SOFT HOLD MODE",
      "0: 끔, 1: 브레이크를 놓은 뒤 정지 유지, 2: aPilot SCC 호환 모드(일부 차량은 오토홀드/EPB가 작동할 수 있음). 가속페달 또는 RES/+로 해제합니다.",
      "../assets/offroad/icon_openpilot.png", 0, 2, 1, 0, 1, this));

  list->addItem(new ParamValueControlF(
      "TrafficStopAccel", "TRAFFIC STOP DECEL",
      "신호정지 감속 비율입니다. 값 증가(+): 늦고 강하게 감속 / 값 감소(-): 일찍 부드럽게 감속. aPilot 기본값: 80%.",
      "../assets/offroad/icon_road.png", 10, 120, 10, 0, 80, this));

  list->addItem(new ParamValueControlF(
      "TrafficStopDistanceAdjust", "TRAFFIC STOP DISTANCE ADJUST (cm)",
      "신호정지에만 적용됩니다. 양수(+): 정지선에 더 가까이 정차 / 음수(-): 정지선에서 더 멀리 정차. aPilot 기본값: +400cm.",
      "../assets/offroad/icon_road.png", -1000, 1000, 10, 0, 400, this));

  list->addItem(horizontal_line());

  const std::array<std::tuple<const char*, const char*, int>, 7> accel_controls = {{
    {"CruiseMaxVals1", "CRUISE MAX ACCEL 0 km/h", 110},
    {"CruiseMaxVals20", "CRUISE MAX ACCEL 20 km/h", 100},
    {"CruiseMaxVals2", "CRUISE MAX ACCEL 40 km/h", 90},
    {"CruiseMaxVals3", "CRUISE MAX ACCEL 60 km/h", 90},
    {"CruiseMaxVals4", "CRUISE MAX ACCEL 80 km/h", 80},
    {"CruiseMaxVals5", "CRUISE MAX ACCEL 110 km/h", 70},
    {"CruiseMaxVals6", "CRUISE MAX ACCEL 140 km/h", 60},
  }};
  for (const auto& [key, title, default_value] : accel_controls) {
    list->addItem(new ParamValueControlF(
        key, title, "해당 속도 기준점의 최대 가속 상한값(×0.01m/s²)입니다. 중간 속도는 인접한 두 기준점 값을 보간합니다. 값 증가(+): 허용 가속이 크고 강해짐 / 값 감소(-): 허용 가속이 작고 부드러워짐. 주행 중 약 1초 내에 반영됩니다.",
        "../assets/offroad/icon_openpilot.png", 10, 250, 5, 0, default_value, this));
  }

  list->addItem(horizontal_line());

  list->addItem(new ParamValueControlF(
      "NoLeadCruiseAccelFactor", "NO-LEAD CRUISE ACCEL (%)",
      "앞차가 없을 때 CRUISE MAX 가속 상한에 곱하는 비율입니다. 100%는 CRUISE MAX 그대로, 95%는 전 구간 5% 낮게, 105%는 전 구간 5% 높게 가속합니다. 감속에는 영향이 없습니다. 기본값: 100%.",
      "../assets/offroad/icon_openpilot.png", 50, 150, 5, 0, 100, this));
  list->addItem(new ParamValueControlF(
      "LeadCruiseAccelFactor", "LEAD CRUISE ACCEL (%)",
      "앞차가 있을 때 CRUISE MAX 가속 상한에 곱하는 비율입니다. 100%는 CRUISE MAX 그대로, 95%는 전 구간 5% 낮게, 105%는 전 구간 5% 높게 가속합니다. 감속과 차간거리 유지에는 영향이 없습니다. 기본값: 100%.",
      "../assets/offroad/icon_openpilot.png", 50, 150, 5, 0, 100, this));

  list->addItem(new ParamControl(
      "HumanAcceleration", "HUMAN-LIKE ACCELERATION",
      "켜짐: 목표 속도(커브·네비·카메라 제한 포함)에 가까워질수록 가속을 줄입니다. 18km/h 이내부터 줄이기 시작해 3.6km/h 차이에서 0.5m/s², 목표 속도에서 0. FrogPilot 방식.",
      "../assets/offroad/icon_road.png", this));

  list->addItem(new ParamControl(
      "ApplyLongDynamicCost", "DYNAMIC FOLLOWING RESPONSE",
      "켜짐: 18km/h까지 앞차 출발 반응을 동적으로 조정하고, 18~30km/h에서 점차 줄여 30km/h부터 일반 추종으로 복귀합니다.",
      "../assets/offroad/icon_road.png", this));

  const std::array<std::tuple<const char*, const char*, int>, 4> gap_controls = {{
    {"TFollowGap1", "T-FOLLOW GAP1", 110},
    {"TFollowGap2", "T-FOLLOW GAP2", 120},
    {"TFollowGap3", "T-FOLLOW GAP3", 140},
    {"TFollowGap4", "T-FOLLOW GAP4", 160},
  }};
  for (const auto& [key, title, default_value] : gap_controls) {
    list->addItem(new ParamValueControlF(
        key, title, "해당 GAP의 추종시간(×0.01초)입니다. 값 증가(+): 앞차와 멀어짐 / 값 감소(-): 앞차와 가까워짐.",
        "../assets/offroad/icon_openpilot.png", 70, 300, 1, 0, default_value, this));
  }

  list->addItem(new ParamValueControlF(
      "TFollowSpeedRatio", "HIGH-SPEED T-FOLLOW RATIO (%)",
      "100km/h에서 차간시간을 늘리는 비율입니다. 40km/h까지는 그대로이고 그 위로 점차 늘어납니다. 값 증가(+): 고속에서 차간거리 증가 / 값 감소(-): 고속 차간거리 감소.",
      "../assets/offroad/icon_openpilot.png", 100, 300, 5, 0, 120, this));
  list->addItem(new ParamValueControlF(
      "PrevCruiseGap", "PREVIOUS CRUISE GAP",
      "마지막 GAP을 저장·복원합니다. 값 증가(+): 더 먼 GAP / 값 감소(-): 더 가까운 GAP.",
      "../assets/offroad/icon_openpilot.png", 1, 4, 1, 0, 4, this));
  list->addItem(new ParamValueControlF(
      "MySafeModeFactor", "SAFE T-FOLLOW RATIO (%)",
      "ECO·SAFE 모드의 차간거리 보정값입니다. 값 증가(+): 차간거리가 짧아짐 / 값 감소(-): 차간거리가 길어짐.",
      "../assets/offroad/icon_openpilot.png", 50, 100, 5, 0, 80, this));
  list->addItem(new ParamValueControlF(
      "MyEcoModeFactor", "ECO ACCEL RATIO (%)",
      "ECO 최대가속 비율이며 SAFE에도 함께 적용됩니다. 값 증가(+): 가속이 빨라짐 / 값 감소(-): 가속이 느려짐.",
      "../assets/offroad/icon_openpilot.png", 10, 95, 5, 0, 80, this));
  list->addItem(new ParamValueControlF(
      "InitMyDrivingMode", "INITIAL DRIVING MODE",
      "시동 후 시작 모드입니다. 1: SAFE / 2: ECO / 3: NORMAL / 4: FAST / 5: AUTO.",
      "../assets/offroad/icon_openpilot.png", 1, 5, 1, 0, 3, this));

  list->addItem(horizontal_line());

  list->addItem(new ParamValueControlF(
      "LongTuningKpV", "LONGITUDINAL KP", "현재 속도오차 반응값(×0.01)이며 급접근 시 추가 피드백 제동의 증가 속도도 함께 조절합니다. 값 증가(+): 가감속 반응이 빠르고 강해짐 / 값 감소(-): 반응이 부드럽고 느려짐.",
      "../assets/offroad/icon_openpilot.png", 0, 200, 5, 0, 100, this));
  list->addItem(new ParamValueControlF(
      "LongTuningKiV", "LONGITUDINAL KI", "누적 속도오차 보정값(×0.001)입니다. 값 증가(+): 지속 오차를 빨리 보정 / 값 감소(-): 천천히 보정. 과도하면 출렁일 수 있습니다.",
      "../assets/offroad/icon_openpilot.png", 0, 2000, 5, 0, 200, this));
  list->addItem(new ParamValueControlF(
      "LongTuningKf", "LONGITUDINAL KF", "목표 가속도 반영값(×0.01)입니다. 값 증가(+): 가감속 명령이 강해짐 / 값 감소(-): 명령이 약해짐.",
      "../assets/offroad/icon_openpilot.png", 0, 200, 5, 0, 100, this));
  list->addItem(new ParamValueControlF(
      "LongitudinalActuatorDelayLowerBound", "LONG ACTUATOR DELAY",
      "가속·제동 지연 보정값(×0.01초, aPilot 하한)입니다. 이 값과 차량값(0.5초) 두 시점의 계획 중 작은 목표를 씁니다. 0.5초보다 크게: 제동을 더 일찍 / 0.5초보다 작게: 가속을 더 늦고 부드럽게 / 0: 차량 기본값.",
      "../assets/offroad/icon_openpilot.png", 0, 100, 5, 0, 0, this));

  list->addItem(horizontal_line());

  list->addItem(new ParamValueControlF(
      "ComfortBrake", "COMFORT BRAKE (X0.01m/s²)",
      "앞차에 접근할 때 상정하는 감속 능력입니다. 값 증가(+): 제동을 더 늦게 시작하고 강하게 / 값 감소(-): 더 일찍 부드럽게 감속. 앞차와 속도가 같을 때는 영향이 없습니다. 기본값: 250.",
      "../assets/offroad/icon_road.png", 150, 400, 5, 0, 250, this));

  list->addItem(new ParamValueControlF(
      "XEgoObstacleCost", "LEAD DISTANCE COST (X0.01)",
      "목표 차간거리 오차를 얼마나 급하게 없앨지 정합니다. 값 증가(+): 제동 시작이 이르고 단단해짐 / 값 감소(-): 제동이 늦고 부드러워짐. 기본값: 600.",
      "../assets/offroad/icon_road.png", 100, 1200, 25, 0, 600, this));

  list->addItem(new ParamValueControlF(
      "StopDistance", "STOP DISTANCE (cm)",
      "앞차 정지와 신호정지의 기본 여유거리입니다. 값 증가(+): 더 멀리 정차 / 값 감소(-): 더 가까이 정차. aPilot 기본값: 600cm.",
      "../assets/offroad/icon_road.png", 200, 1000, 50, 0, 600, this));

  list->addItem(new ParamControl("LongLearn",
      "LONG LEARN (내 운전 기록)",
      "켜짐: 롱컨·SCC 없이 직접 운전할 때 차간 시간, 앞차 뒤 정지 거리, 정지 감속, 출발 반응, 가속 세기를 기록합니다.\n"
      "설정은 바꾸지 않습니다. 추천값 보기: python selfdrive/debug/long_learn.py",
      "../assets/offroad/icon_road.png", this));
  list->addItem(new ParamControl("LongLearnApply",
      "LONG LEARN 적용",
      "켜짐: 기록이 충분히 쌓이면 내 운전의 차간 시간(현재 GAP), 앞차 뒤 정지 거리, 커브 속도, 앞차 접근 감속을 롱컨에 적용합니다.\n"
      "늘어나는(여유 있는) 쪽은 바로, 줄어드는 쪽은 1분에 0.02초 / 0.2m씩만. 차간 1.2초, 정지 3.5m 아래로는 내려가지 않습니다.\n"
      "커브는 2.1m/s² 보다 빠르게 돌지 않고, 접근 감속은 설정값보다 세지지 않습니다(더 일찍·부드럽게만). 끄면 설정값으로 바로 돌아갑니다.",
      "../assets/offroad/icon_road.png", this));
  list->addItem(new ParamControl("LongAutoDelay",
      "AUTO LONG DELAY",
      "켜짐: 롱컨 주행 중 가감속 명령 대비 실제 반응 지연을 재서 LONG ACTUATOR DELAY 대신 사용합니다.\n"
      "측정 10회 이후부터, 30초마다 0.02초씩, 0.2~0.8초 안에서 맞춥니다.",
      "../assets/offroad/icon_road.png", this));

  ScrollView *scroller = new ScrollView(list, this);
  scroller->setVerticalScrollBarPolicy(Qt::ScrollBarAsNeeded);
  layout->addWidget(scroller);
}

/////////////////////////////////////////////////////////////////////////

UISettingsPanel::UISettingsPanel(QWidget* parent) : QWidget(parent) {
  QVBoxLayout* layout = new QVBoxLayout(this);
  layout->setContentsMargins(50, 20, 50, 20);
  layout->setSpacing(0);

  ListWidget* list = new ListWidget(this);
  list->setSpacing(0);

  list->addItem(new ParamControl(
      "ShowCarrotHud", "LEFT HUD PANEL",
      "켜짐: 속도·크루즈·GAP·기어·주행모드·제한속도 HUD를 표시합니다.",
      "../assets/offroad/icon_road.png", this));
  list->addItem(new ParamControl(
      "ShowMapboxMap", "RIGHT MAP IMAGE",
      "켜짐: 우측 Mapbox 지도와 NOO 구간의 티맵 지도 이미지를 표시합니다. / 꺼짐: 지도 이미지를 즉시 숨깁니다. 티맵 방향·거리·카메라 감속 기능은 유지됩니다.",
      "../assets/offroad/icon_road.png", this));
  list->addItem(new ParamControl(
      "ShowRouteMapAlways", "ALWAYS SHOW ROUTE MAP",
      "켜짐: 목적지 경로가 활성화된 동안 NOO 구간이 아니어도 우측 티맵 지도 이미지를 계속 표시합니다. / 꺼짐: NOO 진입 구간에서만 표시합니다. '우측 지도 이미지 표시'가 켜져 있어야 적용됩니다.",
      "../assets/offroad/icon_road.png", this));
  list->addItem(new ParamControl(
      "ShowGearAnimation", "GEAR POPUP ANIMATION",
      "켜짐: 변속단이 바뀔 때 중앙 팝업 애니메이션을 표시합니다.",
      "../assets/offroad/icon_road.png", this));
  list->addItem(horizontal_line());
  auto *status_color = new ParamControl(
      "ShowPathStatusColor", "PATH STATUS COLOR",
      "켜짐: 활성=녹색, 정속=노란색, 가속=주황색, 감속=빨간색, 비활성=검은색으로 표시합니다.",
      "../assets/offroad/icon_road.png", this);
  status_color->showDescription();
  list->addItem(status_color);
  list->addItem(new ParamValueControlF(
      "ShowPathWidth", "PATH WIDTH (cm)",
      "차량 중심에서 경로 한쪽 끝까지의 표시 폭입니다. 값 증가(+): 경로가 넓게 표시 / 값 감소(-): 좁게 표시. 제어 경로에는 영향이 없습니다.",
      "../assets/offroad/icon_road.png", 30, 150, 10, 0, 90, this));

  ScrollView *scroller = new ScrollView(list, this);
  scroller->setVerticalScrollBarPolicy(Qt::ScrollBarAsNeeded);
  layout->addWidget(scroller);
}

/////////////////////////////////////////////////////////////////////////

VIPPanel::VIPPanel(QWidget* parent) : QWidget(parent) {
  QVBoxLayout* layout = new QVBoxLayout(this);
  layout->setContentsMargins(50, 20, 50, 20);
  layout->setSpacing(0);

  ListWidget* list = new ListWidget(this);
  list->setSpacing(0);

  // ── 조향 실시간 튜닝 (nTune 파일 직접 조절) ───────────────────
  list->addItem(horizontal_line());

  list->addItem(new ParamValueControlF("SteerRatioApply",
      "STEER RATIO APPLY",
      "aPilot 방식 고정 조향비(×0.1)입니다. 0이면 학습 조향비를 사용합니다.",
      "../assets/offroad/icon_openpilot.png", 0, 300, 2, 0, 0, this));

  list->addItem(new ParamValueControlF("LiveSteerRatioApply",
      "LIVE STEER RATIO APPLY",
      "liveParameters 학습 조향비 적용 비율(%)입니다.",
      "../assets/offroad/icon_openpilot.png", 50, 110, 1, 0, 100, this));

  list->addItem(new ParamValueControlF("SteerActuatorDelay",
      "SAD",
      "조향 지연 보정값(×0.01초)입니다. 값 증가(+): 더 미리 조향 / 값 감소(-): 조향 시작이 늦어짐.\n"
      "너무 높으면 커브 안쪽으로 치우치고 너무 낮으면 바깥쪽으로 밀릴 수 있습니다.\n"
      "범위: 0 ~ 100  /  aPilot 기본값: 30 (=0.30초)",
      "../assets/offroad/icon_openpilot.png", 0, 100, 1, 0, 30, this));

  list->addItem(new ParamValueControlF("SteeringRateCost",
      "MPC STEERING RATE COST",
      "목표 조향의 급격한 변화를 억제하는 MPC 비용값입니다.\n"
      "값 감소(-): 차선·경로 변화에 빠르게 반응 / 값 증가(+): 부드럽지만 반응이 느려짐.\n"
      "aPilot 기본값: 700  /  범위: 0 ~ 2000",
      "../assets/offroad/icon_openpilot.png", 0, 2000, 10, 0, 700, this));

  list->addItem(new ParamValueControlF("PathCostApply", "PATH COST APPLY",
      "aPilot 경로 추종 비용(×0.01).", "../assets/offroad/icon_openpilot.png", 0, 200, 5, 0, 100, this));
  list->addItem(new ParamValueControlF("LateralMotionCost", "LATERAL MOTION COST",
      "aPilot 횡방향 움직임 비용(×0.01).", "../assets/offroad/icon_openpilot.png", 0, 50, 1, 0, 11, this));
  list->addItem(new ParamValueControlF("LateralAccelCost", "LATERAL ACCEL COST",
      "aPilot 횡가속 비용(×0.01).", "../assets/offroad/icon_openpilot.png", 0, 300, 1, 0, 0, this));
  list->addItem(new ParamValueControlF("LateralJerkCost", "LATERAL JERK COST",
      "aPilot 횡저크 비용(×0.01).", "../assets/offroad/icon_openpilot.png", 0, 50, 1, 0, 5, this));
  list->addItem(new ParamValueControlF("MaxAngleFrames", "MAX ANGLE FRAMES",
      "고조향각 MDPS 보호 프레임 수. aPilot 기본값 89.", "../assets/offroad/icon_openpilot.png", 80, 100, 1, 0, 89, this));
  list->addItem(new ParamValueControlF("SteerDeltaUp", "STEER DELTA UP",
      "aPilot 조향 토크 증가 제한.", "../assets/offroad/icon_openpilot.png", 1, 20, 1, 0, 3, this));
  list->addItem(new ParamValueControlF("SteerDeltaDown", "STEER DELTA DOWN",
      "aPilot 조향 토크 감소 제한.", "../assets/offroad/icon_openpilot.png", 1, 20, 1, 0, 7, this));

  list->addItem(new ParamControl("NNFF",
      "NNFF (NEURAL FEEDFORWARD)",
      "켜짐: 이 차(DH = Hyundai Genesis 2015-16 플랫폼) 주행 데이터로 학습한 신경망이 조향 피드포워드와 오차 토크를 계산합니다(carrot-wip / twilsonco NNFF). LAT ACCEL FACTOR·FRICTION 대신 속도·노면 기울기·앞으로의 경로를 함께 봅니다. 켜져 있으면 LATERAL AUTO TUNE 은 FACTOR·FRICTION 학습을 멈춥니다(지연 학습은 계속). 화면 LT(NNFF). 모델이 없는 차에서는 아무 동작도 하지 않습니다. 재부팅 없이 1초 안에 적용.",
      "../assets/offroad/icon_openpilot.png", this));
  list->addItem(new ParamControl("LateralAutoTune",
      "LATERAL AUTO TUNE",
      "켜짐: 주행하며 FACTOR·FRICTION 을 직접 맞춥니다 (LiveTorque 대신 사용).\n"
      "커브에서 PID 가 메우는 양과 작은 조향의 지연을 보고 차 기본값의 ±25%(FRICTION -40~+50%) 안에서 30초마다 조금씩 고칩니다.\n"
      "CUSTOM TORQUE CONTROL 이 켜져 있으면 수동값이 우선입니다.",
      "../assets/offroad/icon_openpilot.png", this));
  list->addItem(new ParamControl("LateralAutoTuneDelay",
      "AUTO STEER DELAY",
      "켜짐: 주행 중 측정한 조향 반응 지연을 STEER ACTUATOR DELAY 대신 사용합니다.\n"
      "측정이 10회 이상 쌓인 뒤부터, 30초마다 0.01초씩만 움직이며 0.05~0.60초 안에서 맞춥니다.",
      "../assets/offroad/icon_openpilot.png", this));
  list->addItem(new ParamControl("LateralAutoCenter",
      "AUTO LANE CENTER",
      "켜짐: 직선 구간에서 양쪽 차선을 보고 차가 차로 중앙을 달리도록 PATH OFFSET 을 스스로 맞춥니다.\n"
      "지금 PATH OFFSET 에서 시작해 30초마다 최대 1cm, ±25cm 안에서 움직입니다. 화면 하단 offset 값으로 확인.",
      "../assets/offroad/icon_openpilot.png", this));
  list->addItem(new ParamControl("LateralTorqueCustom",
      "CUSTOM TORQUE CONTROL",
      "켜짐: 아래 G-MCAN 수동값 적용 / 꺼짐: LiveTorque 자동 학습값 사용.\n"
      "GENESIS 2015-2016 G-MCAN 기준값: FACTOR 2.747 / FRICTION 0.098.",
      "../assets/offroad/icon_openpilot.png", this));
  
  list->addItem(new NtuneValueControl("torque", "latAccelFactor",
      "LAT ACCEL FACTOR",
      "횡가속도 대비 토크 계수입니다. 값 증가(+): 조향이 약해짐 / 값 감소(-): 조향이 강해짐.\n"
      "범위: 1.00 ~ 4.00  /  Genesis G-MCAN 기본값: 2.747",
      "../assets/offroad/icon_openpilot.png", 1.0, 4.0, 0.001, 3, 2.747, this));

  list->addItem(new NtuneValueControl("torque", "friction",
      "FRICTION",
      "정지마찰 보상값입니다. 값 증가(+): 중앙 부근 조향 반응이 빨라짐 / 값 감소(-): 반응이 부드럽고 느려짐.\n"
      "너무 크면 직진에서 좌우로 흔들리고, MDPS 부하가 커집니다.\n"
      "범위: 0.000 ~ 1.000  /  Genesis G-MCAN 기본값: 0.098",
      "../assets/offroad/icon_openpilot.png", 0.0, 1.0, 0.001, 3, 0.098, this));

  // 횡제어 토크(2026-11-09 이전 컨트롤러, c4e491f 복구) 세부값. KP/KI/KF 는 CUSTOM TORQUE=1 일 때만.
  list->addItem(new ParamValueControlF("LateralTorqueKpV",
      "TORQUE KP", "현재 조향오차 반응값(×0.01)입니다. 값 증가(+): 조향 반응이 강하고 빠름 / 값 감소(-): 부드럽고 느림. 기본값: 100 (=1.00, 차량 정의값과 동일).",
      "../assets/offroad/icon_openpilot.png", 0, 500, 5, 0, 100, this));

  list->addItem(new ParamValueControlF("LateralTorqueKiV",
      "TORQUE KI", "누적 조향오차 보정값(×0.01)입니다. 값 증가(+): 지속 오차를 빨리 보정 / 값 감소(-): 천천히 보정.\n"
      "값이 크면 긴 커브에서 적분이 쌓여 안쪽으로 파고들 수 있습니다.\n"
      "DH 차량 정의 기본값: 10 (=0.10).",
      "../assets/offroad/icon_openpilot.png", 0, 200, 1, 0, 10, this));

  list->addItem(new ParamValueControlF("LateralTorqueKf",
      "TORQUE KF", "목표 조향토크 반영값(×0.01)입니다. 값 증가(+): 전체 조향 명령이 강해짐 / 값 감소(-): 약해짐. 기본값: 100 (=1.00, 차량 정의값과 동일).",
      "../assets/offroad/icon_openpilot.png", 0, 200, 5, 0, 100, this));

  list->addItem(new ParamValueControlF("LatAccelFrictionFactor",
      "LAT ACCEL FRICTION FACTOR",
      "횡가속도 오차를 마찰보상에 반영하는 비율(×0.01)입니다. 값 증가(+): 커브 조향 반응이 강해짐 / 값 감소(-): 부드러워짐. 기본값: 70.",
      "../assets/offroad/icon_openpilot.png", 0, 300, 5, 0, 70, this));

  list->addItem(new ParamValueControlF("LatJerkFrictionFactor",
      "LAT JERK FRICTION FACTOR",
      "예측 횡저크 반영비율(×0.01)입니다. 값 증가(+): 커브 진입 조향이 빨라짐 / 값 감소(-): 진입 반응이 느려짐 / 0: 사용 안 함. 기본값: 40.",
      "../assets/offroad/icon_openpilot.png", 0, 200, 5, 0, 40, this));

  list->addItem(new ParamValueControlF("LatCurveIDeadzone",
      "CURVE I DEADZONE (x0.001)",
      "커브에서 이 값보다 작은 조향 오차는 적분(I)이 바로잡지 않습니다(토크 ×0.001). 값 감소(-): 긴 커브에서 더 돌거나 덜 도는 것을 적분이 서서히 바로잡음 / 값 증가(+): 적분 개입 줄임. 긴 커브에서 인코스로 파고들면 낮추고, 커브 중 핸들이 서서히 출렁이면 올리세요. 기본값: 20 (예전 70).",
      "../assets/offroad/icon_openpilot.png", 0, 100, 5, 0, 20, this));

  list->addItem(new ParamValueControlF("LatLowSpeedCurvTauMs",
      "LOW SPEED JITTER FILTER (ms)",
      "5 km/h 이하, 거의 직진(반경 50 m 이상)일 때만 목표 곡률의 잔떨림을 걸러냅니다(9 km/h 까지 점감, 회전 중엔 자동 우회). 앞차 뒤 출발 시 핸들이 좌우로 잘게 흔들리면 올리세요(300~500). 0: 사용 안 함. 기본값: 300.",
      "../assets/offroad/icon_openpilot.png", 0, 1000, 50, 0, 300, this));
  list->addItem(new ParamValueControlF("LatLowSpeedIMinKph",
      "LOW SPEED I MIN SPEED (km/h)",
      "적분(I) 보정이 켜지는 최저속도(km/h)입니다. 이보다 느리면 적분을 멈춥니다. 값 감소(-): 저속 직진에서 한쪽으로 치우치는 것을 더 잘 잡음 / 값 증가(+): 정지 후 출발 때 핸들 떨림이 줄어듦. 출발 때 핸들이 떨리면 올리세요. 예전 고정값: 18. 기본값: 7.",
      "../assets/offroad/icon_openpilot.png", 0, 20, 1, 0, 7, this));


  list->addItem(horizontal_line());

  list->addItem(horizontal_line());

  // aPilot PathOffset: integer centimetres, common to lane and laneless.
  list->addItem(horizontal_line());
  list->addItem(new ParamValueControlF("PathOffset",
      "PATH OFFSET",
      "aPilot 방식의 공통 경로 좌우 보정값입니다. 레인모드와 레인리스에 동일하게 적용됩니다.\n"
      "음수(-): 왼쪽 / 양수(+): 오른쪽 / 단위: cm\n"
      "범위: -200 ~ +200cm (1cm 단위)  /  기본값: 0",
      "../assets/offroad/icon_road.png", -200, 200, 1, 0, 0, this));

  list->addItem(horizontal_line());
  list->addItem(new ParamValueControlF("UseLaneLineSpeed",
      "AUTO LANE MODE CHANGE SPEED",
      "aPilot 방식의 차선 사용 시작 속도(km/h)입니다.\n"
      "0: 항상 레인리스 / 0보다 크면 설정 속도 이상에서 차선 인식률에 따라 자동 전환.\n"
      "속도 전환에는 ±2km/h, 차선 확률에는 0.3/0.5 히스테리시스를 적용합니다.",
      "../assets/offroad/icon_road.png", 0, 200, 10, 0, 0, this));

  list->addItem(horizontal_line());

  // ── AutoLaneChangeTimer ──────────────────────────────────────
  auto *lc_timer = new AutoLaneChangeTimerControl(
      "AUTO LANE CHANGE DELAY",
      "차선변경 자동 시작까지의 대기 시간을 설정합니다.\n"
      "값 증가(+): 방향지시등 후 더 오래 기다림 / 값 감소(-): 더 빨리 차선변경 / 즉시: 조건 충족 즉시 시작.",
      "../assets/offroad/icon_road.png",
      this);
  lc_timer->showDescription();
  list->addItem(lc_timer);

  // ── AutoLaneChangeSpeed ────────────────────────────────────────
  list->addItem(new ParamValueControlF("AutoLaneChangeSpeed",
      "AUTO LANE CHANGE MIN SPEED",
      "자동·방향지시등 차선변경 허용 최저속도(km/h)입니다. 값 증가(+): 더 높은 속도에서만 작동 / 값 감소(-): 저속에서도 작동.",
      "../assets/offroad/icon_road.png", 0, 100, 10, 0, 50, this));

  list->addItem(horizontal_line());

  list->addItem(new ParamControl(
      "LaneChangeEnabled", "LANE CHANGE ASSIST",
      "켜짐: 방향지시등과 운전자 조향 입력으로 차선변경을 보조합니다. 주변 차량의 안전 여부는 운전자가 직접 확인해야 합니다.",
      "../assets/offroad/icon_road.png", this));
  list->addItem(new ParamControl(
      "AutoLaneChangeEnabled", "AUTO LANE CHANGE",
      "켜짐: 방향지시등 작동 후 별도의 핸들 입력 없이 차선변경을 시작합니다. 시험 기능이므로 주변을 직접 확인하십시오.",
      "../assets/offroad/icon_road.png", this));

  ScrollView *scroller = new ScrollView(list, this);
  scroller->setVerticalScrollBarPolicy(Qt::ScrollBarAsNeeded);
  layout->addWidget(scroller);
}

