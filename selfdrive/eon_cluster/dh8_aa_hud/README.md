# DH 8인치 순정 Android Auto → 순정 HUD

제네시스 DH 8인치 내비(안드로이드 2.3.4, `ST.DH.KR.E553.251022`)에서 도는 작은 앱이다.
순정 AA 수신 프로그램(`HKMC_GalReceiver`)은 폰이 보내는 회전 안내를 받지만 로그에만 쓰고
버린다. 이 앱이 그 로그를 읽어, 순정 내비가 쓰는 것과 같은 `com.hkmc.cluster.NavigationCluster`로
HUD에 보낸다. EON·판다·CAN 변환기가 필요 없고 펌웨어를 고치지 않는다.

**보류: 순정 상태에서 이 앱을 설치할 길을 찾지 못했다. 실차 미확인.**

- `PackageInstaller`는 있지만 APK 파일을 열어 줄 화면(파일 탐색기·브라우저·앱스토어)이 없다.
  엔지니어 모드의 "파일 탐색기"가 부르는 `com.hkmc.system.app.explorer`도 이 펌웨어에 없다.
- `adbd`는 부팅 때 켜지지만 TCP 포트 속성이 없으면 USB만 연다. USB를 기기 모드로 바꾸는
  `ADBSetting` 화면은 있어도 여는 메뉴가 없다.
- 업데이트 파일은 제조사 서명이 필요하다.

## 동작 (펌웨어 정적 분석으로 확인)

- 로그 태그 `GPMLocalService`: `onNextTurn() road/turnSide/event`,
  `onNextTurnDistance() distanceMeters`, `onStatus() status`.
- `updateTBTInfo`가 만드는 8바이트는 M-CAN `0x115`와 같다: 표시 종류, 옆길(2),
  방향(시계 방향 각도/7.5), 거리(2), 단위<<4, 막대<<4 | km 소수점.
- `updateTPCrossroadName`은 HUD 글자(`0xF0` + UTF-16LE)를 보낸다.
- 회전 종류→그림 표는 9.2인치용 `aa-hud.py`와 같다. 교차로 모양은 AA가 주지 않아 0이다.
- 순정 내비가 대기 화면을 계속 보내므로 안내 중에는 1초마다 다시 보낸다. 안내 종료,
  AA 연결 해제, 3분 동안 안내 없음이면 대기 화면(`08 .. f0`)을 보내고 멈춘다.
- 카메라·톨게이트(`0x123`/`0x1E5` 쪽 `updateTBTTrapInfo`)와 SCC·ADAS 함수는 부르지 않는다.
- 순정 내비에 목적지가 있으면 서로 덮어쓰므로 목적지를 지우고 쓴다.

## 빌드

`build.sh` 맨 위 사용법 참고. PC 검사(`tests/GuidanceCheck.java`)를 먼저 돌린다.
`stubs/`는 컴파일용 선언뿐이고 APK에 들어가지 않는다. 2.3.4는 SHA-1 v1 서명만 받는다.
