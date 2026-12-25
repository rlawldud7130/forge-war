# 포지마스터 개발 인수인계

2026-12-25 기준으로 NAS 중계 1.3과 Android 0.1.3을 배포했다. [점수판](https://jy7130.synology.me:8444/)과 NAS의 `home/forge-war-0.1.3.apk`가 현재 배포본이다.

## 구현한 기능

- `android/app/src/main/java/kr/forgewar/app/`의 `ScoreRecognizer.kt`는 두 점수 영역의 밝기를 각각 보정한다. 명단 팝업이 떠도 제목이나 배경색을 검사하지 않는다. `BridgeService.kt`가 점수와 간부의 발사 대기·발사 지시를 보내고 `OverlayOptions.kt`가 수신창 드래그와 위치 저장을 처리한다.
- `RosterScanner.kt`는 간부가 온라인 체크를 누르고 상대 명단을 직접 스크롤할 때만 동작한다. 중복을 걸러 전체 회원 수와 일치한 집계만 전송한다. 자동 스크롤과 접근성 권한은 사용하지 않는다.
- `server/`는 FastAPI, WebSocket, SQLite로 여러 송신자의 점수와 명령, 조사 이력을 중계한다. 닉네임은 선택 사항이며 접속코드로만 권한을 정한다. `web/`은 파란색 왼쪽 점수, 빨간색 오른쪽 점수, 격차, 명령, 그래프를 표시한다. PIP는 제거했다.
- 송신자는 최근 정상 점수를 보낸 수다. 우리 팀 온라인은 활성 로그인 수이며 한 로그인으로 송수신해도 한 번만 센다. 별도 로그인은 닉네임이 같아도 각각 센다.

## 이어서 확인할 일

1. Python 3.12 환경에서 `python -m pip install -r requirements-test.txt`, `python -m pytest -q`, `python -m server.check`를 실행한다. 모의 점수판은 `python -m tests.preview`로 실행한다. [README](README.md)에 시험용 접속법이 있다.
2. Windows에서 Android SDK 36과 Android Studio JBR을 사용한다. `.\android\scripts\build.ps1 -Action Debug`로 빌드하고 전용 에뮬레이터에서 `-Action Instrumented`로 시험한다. 첨부 캡처 3장을 쓰는 별도 검사는 `tests/emulator_frames.py`에 있다. 원본 사진과 서명 키는 Git에 없다. 기존 앱을 업데이트하려면 같은 서명이 필요하다.
3. 서버 시험 6개, Android 기본 시험 8개와 별도 캡처 시험 1개를 통과했다. 실제 휴대폰의 해상도별 인식과 오버레이 간섭, 상대 명단 전체 완주, 외부 회선 지연은 추가 확인이 필요하다. 같은 위치의 다른 숫자도 점수로 읽을 수 있다.

DSM의 `forge-war` 전용 프로젝트와 `records` 볼륨을 유지한다. 배포 시 이미지 태그를 올린다. 운영 비밀 값은 NAS와 운영자 PC의 별도 저장소에 있다. 운영 서버로 모의 명령을 보내지 않는다. [운영](docs/운영.md) · [검증](docs/검증.md) · [OCR](docs/OCR.md) · [통신 규격](PROTOCOL.md)
