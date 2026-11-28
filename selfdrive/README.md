# APM (APilotMan) 연동 — s20_master

APM 은 SSH(포트 8022)로 접속해서 이 폴더의 두 파일만 씁니다 (g_blinker 와 같은 방식, README_APM.md 참고).
- `apilot.json`: APM 설정 목록 (ASCII 로만 저장 — APM 이 EUC-KR 로 읽음)
- `apilot.py`: 현재 값을 `/data/backup_params.json` 으로 덤프 (g_blinker 그대로)

S20 의 우분투 안에서 `/data/openpilot` 은 이 저장소, `/data/params` 는 오파 설정 폴더로 연결됩니다 (`s20/ssh/setup_ssh.sh`).
SSH 셸에서 `reboot` 는 폰 재부팅, `s20restart` 는 오파 다시 시작입니다.
