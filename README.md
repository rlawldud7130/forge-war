# 포지마스터 점수판

모바일 게임 **포지마스터**의 길드 전쟁 점수를 실시간으로 모아 길드원에게 보여 주는 도구입니다.

안드로이드 앱이 게임 화면의 점수를 읽어 서버로 보내면, 웹 점수판과 다른 길드원의 앱에 바로 표시됩니다. 간부는 앱에서 **발사 대기**와 **발사** 지시를 모두에게 보낼 수 있습니다.

> 개인이 만든 비공식 도구이며 게임 제작사와 관련이 없습니다.

| 웹 점수판 | 안드로이드 팝업 창 크기 |
|:---:|:---:|
| <img src="docs/images/board.png" width="300" alt="점수, 격차, 온라인 인원과 점수 그래프가 있는 웹 점수판"> | <img src="docs/images/popup.png" width="240" alt="작은 창에 맞춘 점수판"> |

<sub>모의 점수로 찍은 화면입니다.</sub>

## 주요 기능

- **점수 자동 전송** — 전쟁 화면을 열어 두면 양쪽 점수를 읽어 보냅니다.
- **적 온라인 집계** — 적 길드 명단을 스크롤하면 온라인 인원을 자동으로 셉니다.
- **한눈에 보는 격차** — 막대는 작은 차이도 잘 보이도록 실제 비율보다 크게 기울어집니다. 숫자는 실제 점수입니다.
- **간부 지시** — 발사 대기는 창 전체가 노란색, 발사는 빨간색이 됩니다. 평시를 누르면 원래대로 돌아옵니다.
- **접속코드 없음** — 길드원은 바로 볼 수 있고, 지시를 보내는 간부만 코드를 사용합니다.

## 동작 방식

```mermaid
flowchart LR
    G[게임 화면] -->|화면 공유| A[송신 앱<br>숫자 인식 · 명단 집계]
    A -->|WebSocket| S[중계 서버<br>FastAPI]
    S --> D[(SQLite<br>전쟁 기록)]
    S -->|WebSocket| W[웹 점수판]
    S -->|WebSocket| R[수신 앱<br>오버레이]
    O[간부] -->|발사 대기 · 발사 · 평시| S
```

- 화면 인식은 전부 휴대폰 안에서 합니다. 화면 이미지와 상대 길드원 이름은 서버로 보내지 않습니다.
- 앱은 게임을 조작하지 않습니다. 자동 터치, 자동 스크롤, 접근성 권한을 쓰지 않습니다.

## 폴더 구성

| 위치 | 내용 |
|---|---|
| [`android/`](android) | 안드로이드 앱 (Kotlin, Android 8 이상) |
| [`ios/`](ios) | iPhone 앱 개발 버전 (SwiftUI, iOS 27 이상, 화이트 테마) |
| [`server/`](server) | 중계 서버 (Python 3.12, FastAPI, SQLite) |
| [`web/`](web) | 점수판과 관리 화면 (빌드 과정이 없는 HTML, CSS, JavaScript) |
| [`tests/`](tests) | 서버 시험과 모의 점수판 |
| [`ops/`](ops) | 배포 스크립트 (Windows, Synology NAS) |
| [`docs/`](docs) | 설명서와 검증 기록 |

### 먼저 읽으면 좋은 파일

| 파일 | 하는 일 |
|---|---|
| [`server/relay.py`](server/relay.py) | 점수 검증, 여러 송신자 조정, 지시 전달 |
| [`server/main.py`](server/main.py) | HTTP와 WebSocket 주소 |
| [`web/app.js`](web/app.js) | 점수판 화면 |
| [`BridgeService.kt`](android/app/src/main/java/kr/forgewar/app/BridgeService.kt) | 화면 캡처, 전송, 오버레이 |
| [`ScoreRecognizer.kt`](android/app/src/main/java/kr/forgewar/app/ScoreRecognizer.kt) | 점수 숫자 인식 |
| [`RosterScanner.kt`](android/app/src/main/java/kr/forgewar/app/RosterScanner.kt) | 적 명단 집계 |

## PC 송신기 (브라우저)

- 운영 점수판 메뉴에서 **PC 송신기**를 열거나 `/static/sender.html`로 접속합니다. 최신 PC Chrome/Edge 및 HTTPS를 사용하세요.
- 에뮬레이터나 휴대폰 미러링 게임 창을 공유하고 두 점수를 확인합니다. 필요하면 각각의 영역을 드래그 지정합니다.
- 점수가 일치하는지 확인한 다음 송신을 시작합니다. 게임 창을 최소화하지 말고 송신 탭을 표시해 두세요. 화면을 잃거나 연결이 끊기면 다시 확인 후 시작해야 합니다.
- 게임 조작은 하지 않으며 화면은 브라우저에서만 처리합니다. 이번 PC 버전은 점수 송신만 지원합니다. 적 명단 자동 집계와 지휘 기능은 안드로이드 앱을 이용하세요.
- 자세한 내용: [PC 송신기](docs/PC-sender.md).

## PC에서 실행해 보기

Python 3.12가 필요합니다. 휴대폰이나 게임 없이 모의 점수로 화면을 볼 수 있습니다.

```sh
python -m pip install -r requirements-test.txt
python -m tests.preview
```

- 점수판: <http://127.0.0.1:18767/>
- 관리 화면: <http://127.0.0.1:18767/admin> (모의 관리자 코드 `preview-board-2026`)

서버 시험은 이렇게 실행합니다.

```sh
python -m pytest -q
python -m server.check
```

## 아이폰 앱 (개발 버전)

화이트 테마의 점수판 및 송신기 소스는 [`ios/`](ios)에 있습니다. [Xcode 빌드 및 실기기 검증 안내](ios/README.md)를 확인하세요. 서명된 설치본은 아직 제공하지 않습니다.

## 앱 빌드

Android Studio와 Android SDK 36이 필요합니다.

1. [`android/app/build.gradle.kts`](android/app/build.gradle.kts)의 `guildEndpoint`를 자신의 서버 주소로 바꿉니다.
2. Windows에서 `.\android\scripts\build.ps1 -Action Debug`를 실행합니다.
3. `android/artifacts`에 APK가 생깁니다.

이미 설치한 앱을 업데이트하려면 같은 서명 키로 빌드해야 합니다. `Release.cmd`는 빌드한 APK를 NAS에 올려 설치된 앱이 스스로 업데이트하게 합니다. [배포와 운영](docs/운영.md)

## 문서

- [사용법](docs/사용법.md) — 길드원과 간부를 위한 설명
- [점수와 명단 인식](docs/OCR.md) — 인식 방법과 한계
- [통신 규격](PROTOCOL.md) — 앱과 서버가 주고받는 메시지
- [배포와 운영](docs/운영.md) — Synology NAS 배포
- [자동 배포](docs/자동배포.md) — `main`에 올린 변경이 점수판에 적용되는 과정
- [검증 기록](docs/검증.md) — 버전별로 확인한 것과 확인하지 못한 것

## 알아둘 점

- 점수판 주소를 아는 사람은 누구나 점수를 보고 보낼 수 있습니다. 지시는 간부만 보낼 수 있습니다.
- 휴대폰 기종과 화면 비율에 따라 인식이 다를 수 있습니다. 명단 집계는 다양한 기기에서 충분히 확인하지 못했습니다.
- 접속코드와 서명 키 같은 비밀 값은 이 저장소에 없습니다.

