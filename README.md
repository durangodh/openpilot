<div align="center">

<img src="s20/ui/bootanim/gcpilot_banner.png" alt="GC pilot" width="600">

<h1>GC pilot</h1>

<p><b>갤럭시 S20 FE 5G 한 대로 돌리는 openpilot</b><br>
콤마 장치 대신 S20 FE 폰 (스냅드래곤 865) 에서 콤마 공식 openpilot master 를 실행합니다.</p>

</div>

---

## 무엇인가

- 콤마 openpilot master 를 **갤럭시 S20 FE 5G** 에 옮긴 것입니다 (LineageOS + Magisk 루팅 + 우분투 chroot).
- 카메라 두 개 (주 카메라 = 주행 영상, 초광각 = 광각 영상) 를 콤마 장치처럼 동시에 씁니다.
- 폰을 켜면 콤마 장치처럼 바로 openpilot 이 뜹니다: 부팅 로고 → 홈 화면 → 시동 걸면 주행 화면.
- 주행 화면 (이온 스타일 배치), 화면 녹화, 내비 연동 (티맵 / 네이버 / 카카오), 블루투스 리모컨, 한국어 경고 등.
- 기본으로 맞춘 차량: **제네시스 DH (2016)**. 다른 차는 openpilot 이 지원하는 차라도 실차 시험 전입니다.

자세한 기술 내용·변경 목록: [`s20/README.md`](s20/README.md) · 원래 openpilot 소개: [`README_openpilot.md`](README_openpilot.md)

## 필요한 것

| | |
|---|---|
| 폰 | **SM-G781N 또는 SM-G781B** (S20 FE 5G, 스냅드래곤). 엑시노스 SM-G780F 는 안 됨 |
| 판다 | 콤마 판다 (USB-C, OTG 로 폰에 연결) + 내 차에 맞는 하네스 |
| PC | adb (platform-tools), samloader-rs (부트로더·리커버리 쓰기) |
| 기타 | 배터리 없이 차 USB 전원으로 쓰려면 배터리 제거·방열 작업 (선택) |

> ⚠️ 부트로더를 풀면 폰이 초기화되고 녹스가 영구히 끊어집니다 (삼성페이·보안폴더 불가). 오파 전용 공기계로 쓰세요.
> openpilot 은 운전 보조 장치입니다. 운전자는 항상 전방을 보고 바로 개입할 수 있어야 합니다.

## 설치

### 1. LineageOS + Magisk
[`s20/root/README.md`](s20/root/README.md) 를 순서대로 따라 합니다: 부트로더 잠금 해제 → LineageOS 리커버리 →
LineageOS 23.2 (r8q) 설치 → Magisk 루팅. `adb shell su -c id` 가 `uid=0` 이면 통과.

### 2. 우분투 chroot
PC 에서 우분투 24.04 arm64 base 파일을 받아 폰에 넣고 설치 스크립트를 실행합니다
([받는 곳](https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/)).
```
adb push ubuntu-base-24.04.*-base-arm64.tar.gz /data/local/tmp/ubuntu-base.tar.gz
adb push s20/chroot /data/local/tmp/s20chroot
adb shell su -c "sh /data/local/tmp/s20chroot/setup_chroot.sh"
```

### 3. GC pilot 받기 + 빌드 (30~90분)
```
adb shell su -c "sh /data/local/tmp/s20chroot/enter_chroot.sh"
# 이제 우분투 안:
cd /root && git clone -b main https://github.com/durangodh/GCpilot openpilot
cd /root/openpilot && bash s20/build.sh
```

### 4. 자동 실행 설치 → 재부팅
```
adb shell su -c "sh /data/s20pilot/rootfs/root/openpilot/s20/android/autostart.sh install"
adb reboot
```
부팅 애니메이션은 두 번째 부팅부터 GC pilot 로고로 나옵니다.

### 5. 확인
- 판다 없이 화면 시험: 설정 → S20 → 실행 모드 **demo** (판다 없이 모델만 돌려 주행 화면 확인)
- 판다 연결 후 실차: 실행 모드 **manager**

## 업데이트
- 폰에서: **설정 → S20 → 업데이트** (새 버전 받기 → 앱 다시 설치 → openpilot 다시 시작, 새 코드는 자동 빌드)
- APM (APilotMan): 포트 8022 SSH, `/data/openpilot` 에서 `git pull` 후 RESTART

## 문제 생겼을 때
- 기록: 폰의 `/data/s20pilot/share/log/` (SFTP 로는 `/s20share/log/`), APM 의 tmux log
- 원래 폰으로 돌리기: `autostart.sh uninstall`

---

<sub>openpilot 은 comma.ai 의 MIT 라이선스 소프트웨어입니다 (LICENSE). GC pilot 은 그 위에 S20 FE 포팅을 더한 개인 프로젝트로,
comma.ai 와 관계없습니다.</sub>
