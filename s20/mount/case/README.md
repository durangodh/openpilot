# S20 FE 케이스 (레진 출력, EON 자석 마운트, 60 mm 팬)

폰(배터리 제거)을 안에 넣는 닫힌 케이스. 화면은 운전자 쪽, 뒷면 카메라는 도로 쪽, 가로. 벽·뒷판 2.5 mm, 화면 위 턱 2 mm.

- 폰 뒷면과 뒷판 사이 10 mm: 써멀 패드 + 작은 방열판 자리
- 60 mm 팬은 뒷판 **바깥**에 나사 4개(50 mm 간격)로, 공기 구멍 지름 57 mm
- 뒷판은 팬 구멍과 카메라 앞(렌즈 시야 모양으로 계산: 초광각 = openpilot 광각 화면 상하 47° / 좌우 60°, 주 카메라 = 도로 화면)만 열림
- 사방 막힘. USB 쪽 끝에 USB-C·스피커·마이크 구멍 하나, 옆 버튼 자리는 벽 안쪽 1.2 mm 얇게 (안 눌림)
- EON 자석 마운트 조각: 위쪽 가운데. 자석 면이 위를 보고 앞유리 쪽으로 21.5°, 머리는 케이스 윗면 3.9 mm 위. M3 나사 2개
- 3조각 (각 120 × 67 × 76 mm 레진 프린터에 이음면을 바닥으로 세워서 들어감). 이음매마다 M3 × 12 볼트 2개 (머리·너트 자리는 뒷면에서 열림, 풀 수 있음)

| 파일 | 조각 | 크기 (mm) |
|---|---|---|
| `S20FE_case_1_camera.stl` | 카메라 쪽 끝 | 80.1 × 55.2 × 23.1 |
| `S20FE_case_2_middle_EON.stl` | 가운데 (EON 받침) | 84.8 × 55.0 × 24.4 |
| `S20FE_case_3_USB.stl` | USB 쪽 끝 | 80.1 × 55.2 × 23.1 |

다시 만들기: `s20fe_holder.scad` 옆에 EON 조각 STL(`eon_piece.stl`, `EON_Magnetic_Mount_V3_EON_Chinese_Pins.stl`, 저장소에 없음)을 두고
`for p in shell add cuts eon; do openscad -D "part=\"$p\"" -o $p.stl s20fe_holder.scad; done` 뒤 `build.py` (trimesh + manifold3d)의
`body` 를 세 조각으로 자름 (y = ±27.5). 검사: 폰·카메라 섬·팬·EON 조각과 겹침 없음, EON 조각과 0.23 mm, 카메라 시야 가림 0 %.
