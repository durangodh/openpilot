# s20pilot — Galaxy S20 FE(스냅드래곤 865) 포팅

콤마 공식 master(d95aef4, 2026-11-29 기준. 처음 af90646 0.11.4 에서 올림; tinygrad 는 S20 GPU 패치가 맞는 ec91b74 유지)를 갤럭시 S20 FE 5G에서 돌리기 위한 브랜치.
구조: LineageOS(r8q) + Magisk 루팅 → 안드로이드 최소화 → 우분투 24.04 arm64 chroot 안에서 openpilot 실행.

## 기기 조건
- **SM-G781N / SM-G781B** (S20 FE 5G, 스냅드래곤 865, Adreno 650)
- SM-G780F(엑시노스)는 불가
- tinygrad QCOM 백엔드는 Adreno 6xx(7.3 미만)만 허용 → 650 통과

## 구조
```
[안드로이드 (LineageOS, root)]
  ├─ 카메라 브리지 앱 (Camera2: 도로 + 광각) ──┐ 공유메모리
  ├─ GPS / 센서 전달                            │
  └─ 화면 표시                                  ▼
[우분투 chroot]  /data/s20pilot/rootfs
  ├─ openpilot (master)
  ├─ modeld → tinygrad QCOM (/dev/kgsl-3d0, Mesa IR3)
  └─ pandad → libusb (/dev/bus/usb, OTG)
```

## 폴더
| 폴더 | 내용 |
|---|---|
| `chroot/` | chroot 설치·진입 스크립트 |
| `tests/` | 단계별 검증 스크립트 |
| `android/` | 카메라 브리지 앱 (Camera2 → VisionIPC) |
| `calib/` | 카메라 화각(intrinsics) 보정값 |

## 단계 (각 단계 통과 못 하면 멈춤)
| 단계 | 내용 | 통과 기준 | 스크립트 |
|---|---|---|---|
| 1 | LineageOS + Magisk | 루트 쉘 | `root/README.md` — **통과 2026-11-28** (23.2-20261114-NIGHTLY-r8q, kgsl-3d0 확인) |
| 2 | 우분투 chroot | chroot 진입, apt 동작 | `chroot/setup_chroot.sh` — **통과 2026-11-28** |
| 3 | **GPU** | **통과 2026-11-28** (gpu_id 6.5.0, IR3, matmul 512² 4.58 ms) — tinygrad `DEV=QCOM:IR3` 연산 성공, gpu_id 6.5.x (QCOMCL 컴파일러는 a630 전용이라 Mesa ir3 사용) | `tests/stage3_gpu.sh` |
| 4 | 판다 | USB 인식, CAN 수신 | `tests/stage4_panda.sh` |
| 5 | 빌드 | `scons` 완료, 모델 컴파일 — `build.sh` **통과 2026-11-28** | `tests/stage5_model.sh` — 2026-11-28 주행 모델 컴파일·실행 통과: FLOAT16+NOLOCALS+JIT, **IMAGE=0 주행 54~56 ms/회, 운전자 모니터링 42~44 ms/회** (IMAGE=1 도 돌지만 커널 다수가 512 B spill + 48 레지스터 → NOOPT, ~100 ms. 기본값 IMAGE=0) |
| 6 | 카메라 브리지 | 도로·광각 20fps | `android/`, `camerad/` — 2026-11-28 도로 카메라 30fps 수신(지연 ~3 ms), 20Hz로 골라 VisionIPC 전송. 광각은 동시 열기 불가 (`s20camlist`: 논리 멀티카메라·동시 조합 없음) → **실험 토글 '광각 카메라로 두 영상'(설정 → S20, 기본 꺼짐)**: 광각(2번) 하나로 광각 영상은 카메라가 바로, 주행 영상은 더 큰 두 번째 출력의 가운데를 잘라 확대 (`android/src/s20cam/Split.java`, `/data/s20pilot/camera.mode` = main/uw). 2026-11-29 데모 측정 (`tests/model_stat.sh`): 도로·광각·모델 모두 20.0 Hz, 모델 실행 37.6 ms 평균 / 48.8 ms 최대, 프레임 손실 0.5 % 최대 → 통과 (일반 카메라만: 34.2 / 39.0 ms, 0 %). 브리지가 20 Hz 프레임만 쓰게 바꾼 뒤 60초: 36.5 ms 평균 / 58.0 ms 최대, 손실 0.5 % 최대 → 통과 (가끔 50 ms 넘는 튐, 실차에서 재확인). 주행 영상 부드러운 확대(쌍선형) 후 60초: 36.5 ms 평균 / 51.4 ms 최대, 손실 0.5 % → 통과. 주행 영상은 카메라가 알려주는 렌즈 왜곡(`LENS_DISTORTION`)도 보정 (가장자리 수~수십 px, 가운데 0; s20cam.log 의 plan 줄에 계수와 최대 이동량, `undistort=0` 으로 끔). 광각 영상은 보정하지 않음 (콤마 3 광각도 왜곡 렌즈이고 모델이 그대로 학습). 이 폰(카메라 2) 계수: k1 -0.0191 k2 0.0221 k3 -0.0218 → 주행 영상 가장자리 최대 2.6 px (모델 기준 1 px 미만), 60초 36.4 ms 평균 / 52.7 ms 최대, 손실 0 %. **2026-11-30 광각 모드의 주행 영상을 GPU로** (`android/src/s20cam/GpuSplit.java`): CPU 처리 때 광각 5분 데모 CPU 81°C / GPU 63°C, 광각 끄면 CPU 63°C → 자르기·확대·왜곡 보정을 셰이더로 옮김 (YUV 그대로 올려 색 변환 없음, NV12 를 링에 바로 읽어 씀, 실패하면 CPU 로 자동 복귀, `gpu=0` 으로 끔). 데스크톱 GL 에서 CPU 표와 비교: 모든 픽셀 1 단계 이내, 치우침 없음 (`android/tests/test_gpu_split.py`). 로그 `s20cam.log` 의 `road frame ... (gpu N ms (upload U, priority P))`. 지연 줄이기: 쓰는 영역만 올림 (실험 카메라 기준 24 %), NV12 한 번에 읽기, GPU 우선순위 높음 요청 (EGL_IMG_context_priority). 폰 측정 (광각, 데모, 팬 없음): 프레임 24~26 ms → 9.6~12.4 ms (올리기 2.0 ms, priority high), 20 fps; 5분 뒤 CPU 60 °C / GPU 60 °C (CPU 처리 때 81 / 63). **2026-11-29 IMAGE=1 모델로 카메라 20.1 Hz → modelV2 20.0 Hz, 모델 실행 34.2 ms 평균 / 39.0 ms 최대, 프레임 손실 0 % — 인게이지 가능 속도 통과** (`tests/stage6_pipeline.sh`) |
| 7 | 화면·GPS·센서 | UI 표시, 위치 수신 | 7a IMU `sensord/` — **통과 2026-11-28** (가속도·자이로 103 Hz, 정지 시 [-0.44, -0.09, -9.88]) / 7b GPS — **통과 2026-11-30** (`tests/gps_stat.sh`: fix, 위성 17개 사용 / 44개 보임, 최고 신호 33 dB-Hz, 정확도 ~20 m, gpsLocationExternal 1 Hz, 첫 위치까지 158 초) / 화면 남음 |
| 7c | 자동 시작 (c3처럼) | 부팅 로고 → 시작 스피너 → 오프로드 홈 → 주행 화면 — **통과 2026-11-28** (폰에서 확인) | `android/autostart.sh install`, `launch_s20.sh`, `ui/bootanim/` |
| 8 | 주행 | — | — |

## SSH · APM · 와이파이
- **SSH**: 설정 → 개발자 → "SSH 사용" 켜면 우분투 안에서 sshd 가 포트 **8022** 로 뜸 (`s20/ssh/`, autostart.sh `sshloop`).
  키로만 접속: 콤마 기본 키(`s20/ssh/comma_setup.pub`, EON·APM 과 같은 키) + 설정의 GitHub 아이디 키. 비밀번호 접속 없음
- **APM (APilotMan)**: EON 과 같은 경로를 만들어 둠 — `/data/openpilot` = 이 저장소, `/data/params` = 오파 설정,
  `/data/openpilot/selfdrive/apilot.json`·`apilot.py` (저장소 루트 `selfdrive/`). APM 에서 S20 IP, 포트 8022 로 접속
  (APM 이 S20 안에 있으면 127.0.0.1). SSH 셸의 `reboot` = 폰 재부팅, `s20restart` = 오파 다시 시작
- **와이파이**: 홈 사이드바에 네트워크 카드, 설정 → 네트워크 에서 켜기/끄기·찾기·연결(비밀번호)·IP·SSH 주소.
  폰 쪽 root 루프가 `cmd wifi …` 로 처리 (autostart.sh `netloop` → `share/net.json`, `cmdloop` wifi_* 명령)

## 차량 (실차 연결 전 메모)
- **제네시스 DH 2016** (현대, 일반 CAN, 레이더 있음). master 의 `HYUNDAI_GENESIS` ("Hyundai Genesis 2015-16", 플래그
  `LEGACY | CHECKSUM_6B`, 안전모드 hyundaiLegacy)
- 개조: **SCC(레이더)를 판다 버스 2 쪽으로 옮김** (g_blinker `SccConnectedBus2`), **판다 버스 1 = M-CAN** (g_blinker `BUS1_IS_MCAN`)
  **스마트 MDPS 장착** (MDPS 저속 제한을 하드웨어로 해제) → master 의 `minSteerSpeed` 60 km/h 만 낮추면 됨
- master 그대로면: SCC 크루즈 상태를 버스 0 에서 찾음(개조로 버스 2) → 인게이지 불가 가능성, 버스 1 을 레이더(0x500~)로 볼 수 있음,
  조향 60 km/h 이상만(`minSteerSpeed`), 오파 가감속 없음(LEGACY 는 알파도 불가)
- 판다 오면 할 일: ① CAN 수집으로 SCC 가 버스 2 에 있는지 확인 (코드는 준비됨: opendbc_s20.patch), 버스 1 레이더 해석 끔
  ② 저속 조향: `minSteerSpeed` 0 으로 바꿈 (opendbc 패치, 실차 확인 필요) ③ g_blinker 의 SCC 생성 방식으로 오파 가감속 이식

## 원칙
- master 코드 수정은 최소화하고 포팅 코드는 `s20/`에 모은다.
- master 코드를 고친 곳은 아래 목록에 기록한다 (업스트림 갱신 시 충돌 확인용).

### master 수정 목록
- `openpilot/common/hardware/pc/hardware.py`: `S20` 이면 `get_thermal_config` 가 폰 온도 센서(`s20/thermal.py`: cpu*, gpu*, ddr*
  thermal_zone)를 돌려줌. 없으면 오파가 온도를 0 으로 보고 과열 보호가 동작하지 않음
- `openpilot/system/manager/process_config.py`: 환경변수 `S20` 이 있으면 camerad 대신 `s20.camerad.s20camerad`,
  sensord 대신 `s20.sensord.s20sensord`, ui 대신 `s20.ui.s20uid`(안드로이드 앱용 데이터) 실행.
  S20 에서 끄는 것: soundd·micd(소리는 안드로이드), encoderd·stream_encoderd(하드웨어 인코더 없음),
  manage_athenad·uploader(comma connect 등록 안 함), webrtcd
- `openpilot/selfdrive/modeld/SConscript`: `S20` 이면 모델 컴파일 플래그 `DEV=QCOM:IR3 IMAGE=0 FLOAT16=1 NOLOCALS=1 ...`,
  주행 모델은 **IMAGE=1** (콤마 기기와 같은 텍스처 방식, `S20_IMAGE=0` 이면 IMAGE=0): 21.8 ms/회, IMAGE=0 은 56 ms (2026-11-29).
  IMAGE=1 에서 레지스터가 넘치던 커널 5개(행렬×벡터·그룹 합산, 공유메모리 256 B)는 그룹 없이 다시 컴파일 (`S20_NO_GROUP`),
  출력은 IMAGE=0 과 같음 (`tests/stage5_compare.sh`, 평균 차이 0.4~0.7 %, 상관 0.9999)
  주행 모델은 BEAM 으로 튜닝된 커널을 사용(`S20_BEAM`, 0이면 끔). 빌드 때는 탐색 안 함(`S20_BEAM_CACHE_ONLY=1`):
  튜닝된 커널만 BEAM 결과, 나머지는 기본 휴리스틱. 탐색은 `tests/stage5_beam.sh` (멈춰도 이어서 됨)
  - `tinygrad_a650.patch`: `S20_BEAM_CACHE_ONLY=1` 이면 BEAM 캐시에 있는 커널만 BEAM 적용 (`search.py`, `postrange.py`)
  - `realize.py`: a650 에서 GPU 타임스탬프(`CP_ALWAYS_ON_COUNTER`)가 0 으로 읽혀 모든 커널이 0 ms 로 재짐 → BEAM 이 사실상
    무작위로 골라 모델이 9.4 s/회가 됨 (2026-11-29). `S20_CPU_TIMER=1` 이면 제출~완료를 CPU 시계로 잼 (+고정 ~0.1 ms)
  - `search.py`: `S20_BEAM_GUARD` GPU 를 멈추게 한 후보 기록·건너뛰기, `S20_BEAM_VERIFY` 실제 크기로 BEAM vs 기본 비교,
    `S20_BEAM_N` 앞 N 개만 사용 (`tests/stage5_bisect.sh`) / `ops_qcom.py`: `S20_WAIT_MAX_S` GPU 응답 대기 절대 제한
- `openpilot/selfdrive/modeld/models/driving_supercombo.onnx`: 스냅샷(af90646, Cheddar) 이후 나온 콤마 최신 주행 모델
  **Crumbly Cheddar** (commaai/openpilot c162fdc, 2026-11-25)로 교체. 입출력·가중치 모양 동일, 그래프 노드 순서만 조금 다름
- `opendbc_repo` (서브모듈): `patches/opendbc_s20.patch`
  - 제네시스 DH `minSteerSpeed` 60 km/h → 0 (스마트 MDPS 장착)
  - 일반 CAN 현대: SCC12(0x421) 가 버스 2 에만 보이면 `CAMERA_SCC` (SCC 배선 개조) — 크루즈 상태·버튼을 버스 2 로
  - 판다 안전코드 `hyundai_legacy_init`: `CAMERA_SCC` 파라미터를 따름 (원래 강제로 끔) → 개조된 구형차도 인게이지 가능.
    테스트 `TestHyundaiLegacySafetyCameraSCC` 추가 (원래 코드는 5 개 실패, 수정 후 통과). 판다 펌웨어는 빌드 후 자동으로 다시 씀
  - `S20_BUS1_MCAN=1` (launch_s20.sh 기본): 버스 1 을 레이더로 해석하지 않음 (M-CAN)
  - **오파 가감속 (캐롯 방식)**, 개발자 → "openpilot 종방향 제어 (알파)" 토글 (기본 꺼짐) 로 켬. 구형차 + SCC 개조일 때만:
    오파가 레이더의 SCC11/12/14 를 복사해 가속·모드만 바꿔 버스 0 으로 보냄 (레이더의 AEB·VSM 필드 유지), SCC13·FCA·레이더 옵션은
    레이더 것이 그대로 통과. **레이더가 AEB 를 요청하는 동안은 오파 SCC12 를 안 보내고 판다가 레이더 SCC12 를 통과시킴**
    (마스터 테슬라와 같은 방식: 판다가 버스 2 SCC12 의 AEB 비트를 보고 전달/차단). 판다 안전테스트
    `TestHyundaiLegacyLongitudinalSafetyCameraSCC` (AEB 통과 테스트 포함), 현대 안전테스트 462 개 통과, 컨테이너 모의 실행 확인
    (평소: SCC11/12/14 송신·가속 반영·레이더 필드 유지 / 레이더 AEB: SCC12 송신 안 함, stockAeb 표시). 실차 확인 전
  - **블링커 핸들 버튼 (MAD)**, 설정 → 토글 → "블링커 핸들 버튼 (MAD)" (기본 켜짐, g_blinker MadModeEnabled 와 같음), DH + SCC 하네스:
    크루즈 메인 = 조향만 (끄면 전부 해제, wrongCarMode) / SET·RES = 가감속도 (SET 현재 속도·최소 30, RES 이전 속도와 현재 중 큰 값,
    짧게 ±1, 0.4초 누르면 10 단위로 반복) / 취소 = 가감속만 끔 (자동 재개 해제) / 브레이크 = 가감속만 멈춤 (조향 유지) /
    가속 페달: 30 km/h 이상·핸들 20° 이내·깜빡이 끔이면 재개 (AutoResumeFromGas), 30 미만에서 밟으면 멈춤, 설정속도보다 빠르면
    따라 올림, 0.6초 안 짧게 밟으면 그때 속도 + 5 / 갭 짧게 = 성향 다음 단계(가까움→멀리), 1.5초 = 티맵↔네이버 /
    후진 뒤 D 5 km/h 이상이면 조향 다시 켬. 코드: `s20/controls/mad.py` (card 가 가감속 상태·설정속도, `s20Mad` 메시지로
    controlsd 의 longActive 를 막음, selfdrived 가 인게이지 규칙). 판다: `HyundaiSafetyFlags.S20_MAD` (1024) 이면
    controls_allowed = 조향 허용 (레이더 SCC11 MainMode 상승 / 메인 켜진 상태의 SET·RES), 종방향은 `s20_long_allowed` 도 필요
    (SET·RES 로 켜짐, 브레이크·취소로 꺼짐), 메인 끄면 둘 다 끔. 안전테스트 `TestHyundaiLegacyMad*` + MISRA 통과.
    판다 펌웨어를 패치로 다시 빌드해 써야 함 (원래 펌웨어면 조향만 켤 때 controlsMismatch 로 바로 해제 = 안전하게 실패).
    g_blinker 와 다른 점: 갭은 콤마 성향 3 단계 (블링커는 4 단계), 가속 재개 때 가까운 앞차 검사 없음, SCC 원본(알파 꺼짐)에서
    버튼 스팸으로 설정속도 맞추기(SccSmoother) 없음
- `panda` (서브모듈): `patches/panda_s20.patch` — 레드판다 버스 0·1·2 를 g_blinker 처럼: 0 = C-CAN(차), 2 = SCC 개조(레이더),
  **1 = M-CAN 탭: 100 kbps 고정, 항상 듣기만** (ACK·송신·에러 프레임 없음, 안전 모드와 무관, 호스트가 속도를 못 바꿈).
  원래 펌웨어는 버스 1 이 500 kbps 이고 인게이지 준비 때 "살아나" 100 kbps M-CAN 에 에러 프레임을 낼 수 있음 → S20 펌웨어가
  올라가기 전에는 버스 1 을 연결하지 말 것. 빌드 확인: `scons board/obj/panda_h7.bin.signed` (opendbc 패치 포함, -Werror 통과).
  pandad 가 서명이 다르면 자동으로 다시 씀. `tests/panda_check.sh` 가 버스 1 속도(100)를 확인. M-CAN 은 저속 고장허용 CAN 이라
  g_blinker 처럼 변환기(CANBridge-LS)를 거쳐 연결. 판다 쪽 MISRA 검사는 여기서 못 돌림 (cppcheck 모듈 없음)
- **g_blinker 차로변경 · NOO · 블루투스 리모컨 · ESP32 깜빡이** (`s20/glb`, 설정 → 차로): g_blinker 의 DesireHelper, NOO
  (NavigationLaneChangeController), NavigationRouteData, lane_count, hud_remote, bt_remote, bcan_blinker 를 그대로 복사
  (import·파일 경로·master 의 enum 이름만 바꿈, `s20/glb/params.py` 가 g_blinker 의 Params 호출을 평문 파일로). g_blinker
  테스트 173 개 그대로 통과 (EON 0.8 의 lane/lateral planner 전용 12 개는 건너뜀).
  연결: modeld 는 차로변경 보조·NOO·리모컨 중 하나라도 켜지면 g_blinker DesireHelper, 아니면 콤마 기본
  (`s20/glb/modeld_hook.py`), NOO 상태는 `s20Noo` 메시지 (g_blinker 가 lateralPlan 에 싣던 값). card 가 리모컨의
  RES/SET/취소/갭을 핸들 버튼처럼 합침 — 단 오파 가감속을 처음 켜는 건 핸들 SET/RES 만 (판다가 차의 실제 버튼만 믿음),
  켜진 뒤 속도 조절·취소·갭은 리모컨도 됨. 프로세스 `s20btremote` (/dev/input 의 리모컨, 블루투스 켜기·페어링 화면은
  autostart.sh 의 `bt_on`/`bt_settings`), `s20bcanblinker` (ESP32: UDP 7290/7291, S20 허드 폰 핫스팟에 같이 연결).
  리모컨 학습: 설정 → 차로 → 누름 방식 고르고 기능의 "학습" → 리모컨 버튼 (P단 정차 / 시동 끔). 허드 앱 패킷에
  remote/blinker 상태.
  **NOO 회전감속·경로 커브 감속** (`s20/glb/noo_speed.py`, g_blinker cruise_helper 그대로): NOO + NooMode 0·3, 브레이크 안 밟을 때
  speed_limits_kph(NooTurnSpeed 30, NooTurnEndTime 6 초, 감속 1.2) — 현재·다음 회전 / TurnVisionControl 이면 경로선 곡률
  커브 속도 (MapTurnSpeedFactor 90 %, 최저 30, AutoCurveSpeedDecelRate). 내비 감속 훅(longitudinal planner)에서 오파 가감속일 때만,
  감속 하한 -(감속+0.2). g_blinker 의 카메라 기반 커브 감속(vision)은 아직 없음.
  **경로 모양 조향** (`s20/glb/route_steer.py`, NooRouteSteer 0 끔 / 1 표시만 / 2 조향): master 는 lateral MPC 가 없어 controlsd 에서
  모델 곡률에 경로선 곡률을 섞음 (g_blinker 는 MPC 기준 경로에 섞음). 같은 함수·한계: NOO 회전 3~60 m 앞, 50 km/h 이하,
  20 km/h 이하 최대 60 %, 들어갈 때 0.5 초·나올 때 0.25 초, 곡률 0.06·횡가속 2 m/s² 상한, 핸들 터치·반대 조작·경로 이상이면
  즉시 0. 따라가는 곡률은 v×조향지연 앞 지점 (모델 action 과 같은 방식), controlsd 의 clip_curvature 를 그대로 거침.
  화면: 설정 → 차로 → "경로 조향 비율". 테스트 `s20/glb/tests/test_noo_speed_steer.py` (실제 경로선 파일).
  NOO 회전조향은 모델에 turnLeft/turnRight desire 로 들어감 (master 모델의 반응은 실차 확인 필요). 테스트:
  `s20/glb/tests/test_s20_integration.py` (실제 모듈: 리모컨 좌 → 깜빡이 먼저 → 1초 뒤 차로변경, 브레이크 취소, ESP32 쪽 메시지)
- **업데이트 후 빌드 + tmux** (`s20/tmux_launch.sh`, `s20/launch_s20.sh`): 업데이트 버튼은 git pull 만 하므로, launch_s20.sh 가
  커밋이 바뀌었으면 시작 전에 `S20=1 scons -j4` (로그 `/s20share/log/build.log`, 이미 빌드한 커밋은 건너뜀 `/root/.s20_built`).
  빌드 중 화면: "업데이트 적용 중 (빌드 50%)" (scons 의 progress 줄, tmux 에도 "build N%"). 실패하면 멈춰서 화면에 "openpilot 빌드 실패" + 에러 줄 (다음 업데이트/다시 시작까지).
  openpilot 은 chroot 의 tmux 세션 `comma` 에서 돌아서 (EON 처럼) **APM 의 tmux log** = `tmux capture-pane` 에 빌드·실행 출력이
  보임. SSH 로 직접 보기: `tmux a -t comma`. tmux 가 없으면 설치를 시도하고, 안 되면 예전처럼 tmux 없이 실행
  설정 → 장치 → **전체 재빌드**: 다음 시작 때 `scons -c` 후 처음부터 빌드 (`/root/.s20_clean_build`, autostart "rebuild")
- **좌우 오프셋** (설정 → 차로 → 차로 안 위치, `LatOffsetCm` -15~15 cm, + 왼쪽, 기본 0): 드래곤파일럿 dp_lat_offset_cm 과 같은
  곡률 보정 2×오프셋/900 (30 m 앞에서 그 거리만큼) 을 modeld 의 모델 곡률에 더함 (`s20/controls/lat_offset.py`). 폰이 가운데가
  아니게 달려 차가 치우칠 때. 드래곤파일럿은 평활화·정차 유지 뒤에 더해 정차 중 쌓이는데, 여기선 그 전에 더함
- **통합 테스트 (판다·차 없이, 실제 프로세스 코드)**: `s20/tests/test_mad_card.py` (card + DH 인터페이스 + opendbc 패치: 안전 플래그,
  레이더 SCC11 메인, SET/RES/취소, s20Mad, 버스 1 HUD 프레임), `test_mad_selfdrived.py` (selfdrived 인게이지 규칙),
  `test_mad_controlsd.py` (longActive 는 SET/RES 뒤에만). msgq 빌드가 있어야 돌고, 없으면 건너뜀. PC 에서:
  `pip install comma-deps-capnproto comma-deps-acados comma-deps-ffmpeg comma-deps-zstd comma-deps-json11 comma-deps-eigen
  comma-deps-ncurses comma-deps-libusb comma-deps-bootstrap-icons comma-deps-imgui comma-deps-raylib nanobind sympy Cython scons`,
  `git submodule update --init rednose_repo teleoprtc_repo`, `bash s20/apply_patches.sh`,
  `scons -j16 msgq_repo/ openpilot/common/ openpilot/cereal/ openpilot/selfdrive/controls/ openpilot/selfdrive/locationd/ openpilot/selfdrive/pandad/`,
  `PYTHONPATH=.:opendbc_repo:msgq_repo:rednose_repo:tinygrad_repo pytest s20` (144 개 + 콤마 selfdrived/controls 테스트 통과)
- **순정 HUD 회전 안내 (M-CAN)**, 설정 → 허드 → "순정 HUD 회전 안내" (기본 꺼짐, g_blinker McanHudTbt): `s20/hud/mcan_hud.py` =
  g_blinker mcan_hud.py 그대로 (AVN 로그로 맞춘 0x115 회전·거리·교차로 모양, 0x123 거리 막대, 0x1E5 과속카메라 원, 0x4A9 방면 글자
  ISO-TP, 톨게이트·지하차도·회전교차로·유턴·고속도로 출구·도착, 시계·도착시각·신호시간·앞차출발·카메라 거리 글자). 내비 상태는
  `s20/hud/navi_route.py` (g_blinker NavigationRouteData, s20navid 가이드 파일). card 가 100 Hz 로 버스 1 에 보냄. g_blinker 테스트
  36 개 그대로 통과 + 가이드 파일→프레임 테스트. 판다: `HyundaiSafetyFlags.S20_MCAN_TX` (2048) 이면 버스 1 이 살아나고
  (아니면 듣기만), 안전코드가 버스 1 에 0x115/0x123/0x1E5/0x4A9 만 허용, 펌웨어가 우리 0x115/0x123/0x1E5 를 기억했다가 AVN 의 같은
  ID 프레임 직후마다 다시 보냄 (0.3 초 이내 것만, AVN 깜빡임 방지 — g_blinker 와 같음). 안전테스트 `TestHyundaiLegacyMcanHud`.
  **변환기(CANBridge-LS 등) 없이 켜지 말 것** (저속 내결함 M-CAN 에 고속 신호가 나감)
  게이트웨이(g_blinker `tools/dh_mcan_gateway`, ESP32-C6) 사용 중: 판다 버스 1 은 EON 메인 판다 버스 1 자리 그대로 = 게이트웨이의
  HUD 쪽. 게이트웨이가 HUD 쪽에서 우리 0x115 를 0.3 초 안에 보면 AVN 의 0x115/0x123/0x1E5/0x4A9 를 막음 (우리는 20 Hz 로 보냄).
  그때는 판다의 다시 보내기(echo)가 할 일이 없고, 스위치를 "차량"(직결)로 돌려도 echo 가 깜빡임을 줄임. 확인: 게이트웨이 상태
  화면의 "나가는 중 (순정 안내 막음)" / "막은 순정 안내" 숫자
- `tinygrad_repo` (서브모듈): `patches/tinygrad_a650.patch` — `s20/apply_patches.sh` 로 적용
  - `compiler_mesa.py`: IR3 컴파일러 a630 전용 제한에 a650 추가 (Mesa 장치 정보는 gpu_id 650 으로 조회)
  - `ops_qcom.py`: 개인 메모리(스택) 크기를 SP당 fiber 수(a630 2048, a650 4096)에 맞춤
  - `ops_qcom.py`: MERGEDREGS·PERWAVEMEMLAYOUT·wave 크기(THREAD128)를 컴파일 결과대로, a650 레지스터 64 vec4,
    셰이더 미리 올리기 127 단위, 스택 오프셋 2 KiB 단위 (S20_* 환경변수로 실험 가능)
  - `codegen/__init__.py`, `opt/heuristic.py`: a650 IR3 셰이더가 레지스터를 개인 메모리로 넘치면(spill)
    upcast 한도를 16→8→4→2→1, 마지막엔 NOOPT 로 다시 컴파일. 개인 메모리 쓰는 커널에서 a650 이 멈추기 때문
    (2026-11-28: 주행 모델 16번째 커널 r_16_32_3_3_25_8, pvt 1 KiB 에서 GPU hang, 레지스터 설정 8조합 모두 실패)

## 업스트림 갱신
이 브랜치는 콤마 master 스냅샷(이력 압축) 위에 있다. 갱신할 때:
1. 새 master를 받아 스냅샷 커밋을 새로 만든다.
2. `s20/` 커밋들을 그 위로 옮기고, 위 "master 수정 목록"의 파일만 충돌을 확인한다.

### 언락 경고 건너뛰기 (실험, 설정 → S20, 기본 꺼짐)
삼성 스냅드래곤 부트로더는 `misc` 파티션 맨 앞이 `qmmi` 이면 공장 테스트(QMMI) 모드로 부팅하며 잠금 해제 경고를
건너뜀. `autostart.sh` 는 앞 32바이트가 전부 0 ↔ `qmmi`+0 일 때만 바꾸고,
첫 사용 때 `misc` 앞 1 MB 를 `/data/s20pilot/backup/misc.orig.img` 에 보관. 안드로이드는 `ro.bootmode=qmmi` 로 켜짐.
안드로이드가 안 켜지면: 리커버리 → adb shell → `dd if=/dev/zero of=/dev/block/by-name/misc bs=8 count=1`.
2026-11-29 S20 FE (SM-G781N) 확인: 켜고 재부팅 → 잠금 해제 경고 없이 부팅, `ro.bootmode=qmmi`, SSH·홈 화면 정상. 리커버리로 재부팅하면 misc 가 덮여 꺼질 수 있음 (다시 켜면 됨). 경고 화면 대신 잠깐 검은 화면, 로고 화면에 노란 `Set Warranty Bit : Vbmeta/Kernel/Dtbo` (공장 모드 표시, 보증 비트는 잠금 해제 때 이미 설정됨). 홈 화면·충전·데모 모델(OK) 정상.

### 부팅 시간 (`s20boottime`, 2026-11-29)
커널 시작 후: `mount_all --late` 12.3 s (/data fsck 68 ms + mount 40 ms, 나머지는 암호화 키 준비 — 펌웨어 영역),
부팅 애니메이션 19.6 s, 안드로이드 부팅 완료 ~28 s. openpilot 을 안드로이드 부팅 완료 전에 시작하도록 바꾼 뒤
openpilot 준비 36.0 s → **22.8 s**, 화면 앱 33.6 s → 29.3 s. 2026-12-01: openpilot 을 Magisk post-fs-data 단계
(`/data/adb/post-fs-data.d/s20pilot.sh`, /data 가 붙은 직후, 백그라운드)에서 시작 — service.d 는 그대로 두고 이미 돌면 넘어감.
`s20boottime` 의 `early_start` 표시로 확인. 첫 측정: autostart 18.0 s (/data 는 17.2 s 에야 준비: 암호화 키, 펌웨어 영역), openpilot
시작 21.3 s, 준비 24.4 s, 화면 앱 30.0 s. 그 3.2 s 중 submodule·패치 확인(git)은 커밋이 바뀐 뒤에만 하도록 줄임 (`/root/.s20_prepared`).

### 부팅 화면 (GENESIS, g_blinker 부팅 로고)
충전기로 켜면 (2026-11-30 측정) 부트로더의 충전 링 ~27 초 (부트로더 ~7 초 + 커널 뒤에도 남아 있는 링 ~20 초: `/data` 암호화 키 준비 4.9→17.2 초) → 부팅 애니메이션 (19.8 초~) → 시작 화면. `ro.bootmode=qmmi` (안드로이드 충전 모드 아님): 링은 부트로더 그림 (`param` 에 없음, `up_param` 없음 → 못 바꿈).
- **초기 화면 `s20spin`** (`bootspin/`, 충전 링 구간에만): 커널 직후부터 `/data` 가 붙을 때까지 GENESIS 로고 + 도는 스피너 + "openpilot booting" 을 화면에 직접 (DRM dumb buffer) 그림, 가로 거치에 맞게 돌려서. 첫 그림을 올리고 **바로 DRM master 를 놓고** (그 뒤는 버퍼 메모리에만 그림), 백라이트를 켬 (70 %). `/data` (init 의 `/proc/1/mounts`) 또는 post-fs-data 서비스 / 화면 HAL 이 보이면 멈춤, 부팅 애니메이션이 뜨면 종료, 최대 60 초, 충전 모드면 안 함. 로그 `/dev/s20spin.log`. Magisk 부트 이미지 `overlay.d`: SSH `s20bootspin install` (boot 백업 `/data/s20pilot/backup/boot.before_s20spin.img` 처음 한 번, 쓰고 다시 읽어 비교) / `remove` / `status`. 2026-11-30 첫 시도: 링이 검게 바뀌고 그림 안 보임 (백라이트), 화면 HAL (18.99 s) 뒤까지 master 를 쥐어 부팅 뒤에도 검은 화면 → `remove` 로 복구 (mksh 에서 명령 목록 버그 수정 후). 고친 판 미검증.
- **부팅 애니메이션 / 시작 화면 (2026-12-02~)**: GC pilot 로고 (초록 GC + 도로 곡선 + PILOT, 빛이 2초마다 천천히 밝아졌다 어두워짐).
  삼성 로고 뒤 부팅 애니메이션 (`ui/bootanim/gcpilot.svg` → `node ui/bootanim/make_bootanim.js` → `bootanimation.zip`, 가로 거치에
  맞게 프레임을 시계 방향 90° 돌림, Magisk 모듈 `s20bootanim`) → 화면 앱 시작 화면 (`ui/app/logo/gcpilot.png`, "openpilot 시작 중"
  글자 없음, 빌드·문제 안내만). 부팅 애니메이션만 바꾸는 다른 모듈 (`lineage_short_boot`) 은 한 번 끔 (Magisk 앱에서 다시 켤 수 있음),
  다른 일도 하는 모듈은 경고만 (`autostart.log`).

### 두 카메라 동시 (콤마 방식, 기본)
주 카메라(0) = 주행 영상, 초광각(2) = 광각 영상을 **동시에** 씀. 이 폰의 카메라 서비스는 원래 거절함: 카메라마다 비용 100 / 한도
100, 그리고 삼성 HAL 이 0·2 를 "동시 사용 불가" 로 신고 (`s20camdiag` 로그 `rejected (existing client(s) with higher priority)`).
Android 16 은 카메라 서비스가 `/system/bin/cameraserver` 안에 들어 있어서, 그 사본의 4바이트 두 곳을 고쳐 덮어씀
(`android/campatch.sh`, bind mount, 재부팅하면 원래대로 → 카메라 브리지가 시작할 때마다 다시 켬):
`CameraClientManager()` 의 한도 `mov w8,#100` → `#300` (파일 0xc1fac), `ClientDescriptor::isConflicting()` 의 HAL 목록 검사 건너뜀
(0xf8ae8). 이 빌드(LineageOS 23 r8q 20261114, sha256 bd9871b0…) 와 바이트를 먼저 확인하고, 다르면 아무것도 안 바꾸고
**초광각 하나 모드로 자동 전환**. 2026-11-30 확인: 패치 후 0+2 동시 30 fps, 20 fps 고정에서 640×480 / 1920×824 /
4032×3024+4000×3000 모두 둘 다 20.0 fps. 브리지는 두 카메라의 모든 프레임을 쓰고(`pick=0`), `s20camerad` 가 주행 프레임을 20 Hz 로
고르며 각 주행 프레임에 시간이 가장 가까운 광각 프레임을 짝지어 보냄 (30 fps 에서 최대 ~17 ms 차이; 로그에 평균 차이).
2026-11-30 데모 측정 (`tests/model_stat.sh`): 주행·광각 20.0 Hz, 모델 19.9 Hz, 35.4 ms 평균 / 45.2 ms 최대, 프레임 손실 0.5 % 최대 → **통과**; 주행·광각 프레임 평균 3.9 ms 차이, 짝 못 찾은 프레임 0 (`/s20share/s20camerad.txt`).
**2026-12-01 콤마처럼 50 ms 마다 주행 1장 + 광각 1장만 복사** (`pick=pair`): 브리지가 주행 프레임을 20 Hz 격자로 고르고
(`Picker`, 격자 가장자리를 1/4 프레임으로 바꿔 30 fps 에서 판정이 흔들리지 않게), 광각은 고른 주행 프레임에 시간이 가장 가까운 것만
씀 (`PairPicker`; 아직 안 온 주행 프레임은 격자로 예측). PC 시뮬레이션 (`android/test_java.sh`): 어느 시간차·도착 순서에서도 광각
약 20 Hz, 20 ms 안에 짝 없는 주행 프레임 2 % 이하. 프레임 복사는 행 단위 메모리 복사 (`RingWriter.copyFast`; NV21 이면 8바이트씩
V,U 뒤집기, 결과는 예전 픽셀 복사와 바이트까지 같음), `s20camerad` 는 링에서 VisionIPC 로 한 번만 복사 (`Ring.frame`).
주행 중 카메라 HAL 의 성능 고정(sched_boost, 클러스터 최저 클럭)은 2초마다 풂 (`perf.sh unboost`), s20uid 는 화면 데이터를 20 Hz 로만
만듦. 같은 날 앞 단계(주행만 20 Hz + 고정 풀기) 측정: CPU 78 → 72 °C, GPU 72 → 68 °C, 큰 코어 평균 2309 → 1619 MHz,
모델 25.3 ms / 27.9 ms, 손실 0 %. 확인: `tests/cpu_stat.sh` (프로세스별 CPU, 코어별 부하·클럭, 부스트), `tests/model_stat.sh` (온도·클럭 포함),
s20cam.log 의 `copy N ms (nv12|nv21|loop)`.
같은 날 폰: `pick=pair` + 각 카메라 자기 스레드 + 바이트 단위 V,U 뒤집기 → 주행·광각·모델 20.0 Hz, 모델 25.7 / 30.7 ms, 손실 0 %,
CPU 70 °C / GPU 62 °C; 광각 신호를 주행 프레임 시각으로 보냄 (modeld 는 다음 주행 프레임이 마지막 광각보다 25 ms 늦어야 받아서,
광각이 늦게 찍힌 짝에선 모델이 10 Hz 로 떨어졌음). 복사 한 장 12~13 ms 중 Y 6.6 ms. 프레임 링을 RAM (`/dev/s20ring`, 링크) 으로
옮기는 시도는 폰에서 카메라가 안 켜져서 되돌림 (링은 /data 파일 그대로).
화면 앱은 새 카메라 프레임이 올 때만 그림 (20 Hz, 60 Hz 화면 요청; 화면 앱 24 → 21 %, surfaceflinger 14 → 9 %). GPU 를 모델
사이에 쉬게 하는 시도(`S20_GPU_REST=1`)는 GPU 70 °C, 모델 26.8 ms, 손실 1.2 % 라 기본은 예전처럼 항상 켬. 데모 10분 CPU 80 → 74 °C.
삼성 카메라 HAL 의 얼굴 인식(매 프레임, FD 엔진·하드웨어)을 끔: `persist.vendor.camera.fdcontrol=0` (autostart start, HAL 이 시작할 때
읽으므로 처음 한 번은 다음 재부팅부터).
**카메라 드라이버 직접 통신 (기본, `s20cammode hal|dual`)**: 이 리니지 빌드의 카메라 드라이버는 AIDL
(`android.hardware.camera.provider.ICameraProvider/internal/0`). `s20cam halauto` (`android/src/s20cam/HalAuto.java`, `hal/`)
가 카메라 서비스 없이 드라이버에 직접 두 카메라를 열고, 50 ms 마다 두 카메라에 함께 촬영 요청 → 드라이버가 모델이 쓰는
20 Hz 프레임만 만듦. gralloc 버퍼(dma-buf)를 소켓으로 chroot 에 넘기고 s20camerad 가 그대로 열어(복사 없음) 화각 맞춤 자르기
+ NV21→NV12 를 VisionIPC 로 한 번 복사 (AOSP AIDL 정의, camera_metadata 는 AOSP
검증 코드로 확인). 2026-12-01 폰 (데모): 모델 25.1 ms / 손실 0 %, 일반·광각 0.5 ms 차이 (짝 못 찾음 0), 전체 CPU 사용 245 →
176 % (카메라 드라이버 74 → 49 %, 브리지 58 → 4 %, cameraserver 13 → 0 %), CPU 72 °C (충전 중). 시험: `s20halprobe main|wide`.
SSH: `s20campatch on|off|status`, `s20camdiag`. 예전 단일 카메라 모드는 `echo main-only|uw-only > /data/s20pilot/camera.mode`.

### 코어 지정 (콤마처럼)
S20 은 openpilot 이 PC 로 보지만 SD865 는 콤마와 같은 배치 (0-3 저전력, 4-6 고성능, 7 최고성능): `S20` 이면 콤마처럼 코어와
실시간 우선순위를 줌 (`common/realtime.py`, pandad, loggerd; 실패해도 멈추지 않고 로그 한 줄). openpilot 은 top-app cpuset
(0-7, autostart.sh pilotloop), 주행 중에는 퀄컴 core_ctl 이 큰 코어를 쉬게 하지 않도록 min_cpus = max (`android/perf.sh`),
커널이 옮기면 5초마다 다시 고정. 2026-12-01 데모 (`tests/core_stat.sh`, `tests/model_stat.sh`): modeld 7번 코어 FIFO 54,
모델 25.4 ms 평균 / 31.4 ms 최대, 프레임 손실 0 % (코어 지정 전 33.6 / 39.6 ms, 그 전 35.4 / 45.2 ms).

### 주행 영상 화각 (콤마와 같게)
주 카메라를 16:9 (1920×1080, 위아래 64줄 검은 띠, 23.0°) 대신 4:3 으로 찍고 가운데를 잘라 넣음 (`Plan`, `RingWriter.cut`).
2026-12-01 폰: `capture 1920x1440 ... (its 1920x1208 at 0,116) -> 1928x1208 frame at (4,0), focal 2648` → 위아래 25.6° (콤마와 같음),
좌우 39.8° (양옆 4픽셀만 검음); 데모 모델 26.0 ms 평균 / 28.5 ms 최대, 손실 0 %.

### 화면 녹화 (주행 화면 오른쪽 녹화 버튼)
누르면 화면 전체를 안드로이드 `screenrecord`(하드웨어 인코더, 4 Mbps)로 녹화, 3분마다 새 파일
`/root/videos/YYYYMMDD-HHMMSS.mp4` (chroot 안, rootfs `/data/s20pilot/rootfs/root/videos`), 다시 누르거나 오프로드가 되면 멈춤.
녹화 중 버튼 안 점이 빨갛게 깜빡임. 여유 공간이 2 GB 아래면 오래된 녹화부터 지움.
보기: 다른 폰·PC 에서 SFTP(포트 8022, SSH 키) → `/root/videos`. `/sdcard` 는 파일 단위 암호화 키 문제로 쓰지 않음.
(`autostart.sh` rec_toggle / recloop, `OverlayView.recButton`)

### 재부팅 진동
재부팅 / 전원 끄기를 누르면 꺼지기 직전에 두 번 진동 (`byeloop`가 `sys.shutdown.requested` / `sys.powerctl`를 0.5초마다 확인).
이 폰의 모터는 `/sys/class/timed_output/vibrator` (세기 10000으로 맞춘 뒤 `enable`). 안드로이드 `cmd vibrator_manager`는
ok가 나와도 떨리지 않음. 시험: `s20buzz` (두 번), `s20buzz probe` (방법별로 하나씩).

### 조향 튜닝 (캐럿 방식, `controls/carrot_lat.py`)
ajouatom/openpilot carrot-wip 의 조향 설정을 master 토크 제어기에 옮김. 설정 → 차로 → "조향 튜닝 (캐럿 방식)", 1초 안에 반영,
기본은 모두 꺼짐 / 학습값 그대로. `LateralTorqueCustom` (토크 계수·마찰·P/I 게인·피드포워드 배율을 직접; master 의 PID 는
횡가속도 공간이라 P/I 기본은 master 의 0.8 / 0.15, DH 기본 튜닝 2.78 / 0.098), `SteerRatioRate` (학습 SR 배율), `CustomSR` (SR 고정),
`SteerActuatorDelay` (lagd 학습 지연 대신 고정), `NNFF` (Twilsonco 신경망 피드포워드, 캐럿과 같은 토크 공간 PID 1.0 / 0.1,
모델 `controls/nnff_models/HYUNDAI_GENESIS.json` = 캐럿 저장소의 DH 모델, 2023 다른 DH 데이터·순정 토크 한도; 조향이 꺼져 있을 때만
전환). 화면의 LT / SR 표시는 실제로 쓰는 값 (직접 설정·SR 배율 반영). `controls/test_carrot_lat.py`.

### GPS (`s20gpsd`)
화면 앱(GpsBridge)이 안드로이드 GNSS 위치를 `/s20share/gps.json` 에 쓰고, `s20gpsd` 가 `gpsLocationExternal`
(출처 android, 2 초 넘은 위치는 hasFix=false) 로 보냄 — 콤마의 ubloxd 역할. 권한·위치 켜기는 autostart.sh.
확인: `bash /root/openpilot/s20/tests/gps_stat.sh`.

### 판다 첫 연결 점검 (`tests/panda_check.sh`, 읽기 전용)
시동 ON + manager 모드에서 `bash /root/openpilot/s20/tests/panda_check.sh` → 판다 상태(하네스 방향·시동·안전 모드·버스별
속도/오류), 버스 0/1/2 의 주소별 Hz (C-CAN/M-CAN DBC 이름), 배선 점검(레이더 SCC 가 버스 2 에만, LKAS11 버스 2,
섀시 메시지 버스 0, M-CAN 버스 1), carParams(차종·플래그·종방향). `/s20share/log/panda_check_*.txt` 와 원본 `can_*.csv` 저장.

### 내비 연동 (티맵 / 네이버 / 카카오, g_blinker 방식)
메인폰의 g_blinker 내비 LSPosed 모듈 → `s20navid` (UDP 7705 로 S20 IP 방송, WebSocket 7714 수신, JSON 만 구독) →
`/dev/shm/s20navi_guide.json` → `s20/navi/speed.py` (과속카메라·방지턱·후면카메라·구간단속 감속, g_blinker 상수 그대로) →
`longitudinal_planner.py` 의 크루즈 속도 상한 + 감속 한도 -(감속+0.2) [-2.5, -1.2] (`s20/navi/planner_hook.py`).
설정 → 내비 (또는 APM 의 "내비" 그룹): `S20NaviSpeedCtrl`(기본 꺼짐: 표시만), `S20NaviApp`, `AutoNavi*`.
설정값은 params 폴더의 일반 파일 (`s20/navi/params_extra.py`, params_keys.h 수정 없음). 주행 화면: 제한속도 표지판,
카메라/방지턱/구간 + 거리 (감속 중 주황). tests: `s20/navi/test_*.py`.

### 주행 화면 (g_blinker 이온 화면 배치)
이온 2160x1080 좌표를 화면 높이에 맞춰 늘림 (왼쪽 패널은 왼쪽, 내비 패널은 오른쪽에 붙임). 테두리 색(해제 회색, 인게이지
하늘색, 경고 주황, 위험 빨강) + 사각지대 노란 띠, 상단 그라데이션, 차선(최대 0.7), 도로 가장자리, 가운데가 빈 두 줄 경로
(해제 검정 / 크루즈 초록 / 앞차 노랑 / 가속 주황 / 감속 빨강), 앞차 틀(레이더 주황 / 비전 파랑, 두번째 앞차 틀) + 거리 태그,
왼쪽 아래 캐롯 HUD (CPU·GPU 온도·부하, 속도 + speed_bg, 설정속도 초록, 내비 감속 속도·원인, 기어, 성향 막대·FAST/NORM/SAFE,
ACC/VIS/E2E, LIMIT/CAM/구간/BUMP), 왼쪽 위 카메라·구간 표지판 / 방지턱 그림 + 거리 + 구간 평균, 맨 위 IP·SCC 버스·LT·SR,
시계, 오른쪽 아래 내비 패널(안내문, 회전 그림 + 거리, 도착 예정·남은 거리, 도로명 / 안전 안내), 상자 없는 경고 문구.
TPMS 는 `s20tpmsd` 가 CAN 의 TPMS11(0x593)에서 읽음 (psi, 31 미만 빨강). 없는 데이터: 주행모드(→ 주행 성향), 지도 그림, NOO, B-CAN 깜빡이, 학습 문구.

### 설정 기억 (params_keys.h)
내비·허드 설정(params_extra, EonClusterHud*)은 `openpilot/common/params_keys.h` 에 PERSISTENT 키로 등록돼 있어야 함:
manager 의 clear_all 이 시작·온로드/오프로드 전환마다 키에 없는 파일을 지움(재부팅하면 기본값으로 돌아가던 원인).
새 설정을 넣으면 여기에도 추가. tests: `s20/tests/test_params_keys.py`.

### S20 허드 연동 (g_blinker remote HUD, 설정 → 허드 → "S20 허드 연동", 기본 꺼짐)
`s20/hud/remote_hud.py`: 이온이 S9 에 보내던 것과 같은 텔레메트리 v6 (UDP 7210 JSON 10 Hz, 앱이 "HUD1" 로 답하면 그
주소로 유니캐스트, HUDNAV1 = 허드 앱의 내비 버튼 → S20NaviApp) 와 그림 서버 TCP 7211 (MAP1/TBT1/TBT2/TBT3/XRD1/LANE/SIG1).
master 에 없는 값(문·창문·램프·연료·RPM·NOO·차로수 등)은 앱의 "모름" 값으로 보냄. TPMS 는 s20tpmsd, 카메라·구간·방지턱은
내비 감속 로직 값. 지도·회전 그림: 연동이 켜져 있으면 s20navid 가 내비 모듈에 그림 스트림(map_main JPEG 760x720,
EonClusterHudMapFps 기본 3, tbt/교차로/차로/신호 PNG)도 요청해 CNV2 바이너리·base64 를 /dev/shm/carrot_navi_* 로 저장
(같은 그림은 건너뜀, 앱이 지우면 삭제, 내비 앱이 바뀌면 삭제) → remote_hud 가 그대로 전달. 연동이 꺼져 있으면 그림은 요청도
저장도 안 함.
설정 → 허드: g_blinker S20HUD 그룹 설정 전부(출력·배치·네비모드·앱별 지도 크기·화면 모드·정보 박스·앞차 정보·경로 선·
분기 실사·티맵 그림·언어 / 밝기·주야간·테마 / 가드레일·원경 흐림·오르막 강도·기울기 반영·수평선 보정 / 회전·미러·주행화면 반전 /
FPS·지도 FPS·JPEG). 값은 `params_extra.HUD_DEFAULTS` (APM 도 같은 이름, apilot.json S20HUD). 네비모드 자동은 길안내 중
켜지고 끝난 뒤 5초에 꺼짐(NaviLayout → /dev/shm/hud_navi_layout), navid 가 탐색 방송에 hud_wide_map·hud_map_scale_* 를
실어 내비 모듈이 지도를 넓게 캡처. 아직: NOO, 차로 위치. tests: `s20/hud/test_remote_hud.py`, `s20/navi/test_navid.py`.
