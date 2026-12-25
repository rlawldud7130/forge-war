# Forge War iPhone v0.1.0 – White

iOS 27 이상을 대상으로 하는 SwiftUI 네이티브 송신 앱의 개발 버전입니다. iOS 26 SDK로는 수신 전용 빌드를 검사할 수 있습니다.

- 흰 배경, 진한 글씨, 아군 블루/적군 레드, 큰 점수와 고대비 그래프
- 기존 NAS 서버의 게스트 인증 및 WebSocket을 통해 실시간 점수, 지휘 명령, 온라인 인원 수신
- ScreenCaptureKit의 시스템 화면 공유 선택기, 기기 내 Vision OCR, 같은 점수 반복 확인, 서버 ACK 확인을 이용한 송신
- PC 송신기에서 검증한 동적 점수 막대 탐지 방식을 이식. 아군/적군 점수 막대 색·위치가 확인되는 세로 게임 화면만 인식. 화면, 오디오, 이름은 전송하지 않음.
- 화면 인식 상실, 서버 연결 끊김, 전쟁 변경 시 중지. 사용자가 다시 시작해야 함.
- iOS에서는 Android와 동일한 타 앱 위 임의 오버레이를 전제로 하지 않음. 적 명단 자동 스캔과 지휘 명령 송신은 미구현.

## 아이폰에서 바로 쓰는 수신 앱

[화이트 홈 화면 웹앱](https://jy7130.synology.me:8444/static/iphone.html)은 Safari의 공유 → 홈 화면에 추가로 설치할 수 있습니다. 기존 서버에서 실시간 점수, 온라인 인원, 명령, 그래프를 수신합니다. iOS의 타 앱 화면을 웹에서 실시간으로 캡처할 수 없으므로 송신은 지원하지 않습니다.

## 빌드 및 설치

1. iOS 27 SDK가 포함된 Xcode가 설치된 Mac에서 `ForgeWar.xcodeproj`를 엽니다.
2. 직접 연결한 iPhone 또는 Apple Developer 팀을 선택합니다. Signing & Capabilities에서 본인 팀과 고유 Bundle Identifier를 선택합니다.
3. 디바이스 빌드 및 Run. 서명된 TestFlight/IPA 배포는 Apple Developer 설정과 별도 승인 절차가 필요합니다.

GitHub Actions의 `iPhone build (unsigned)`는 서명 없이 빌드 가능성을 검사합니다. iOS 27 SDK가 설치된 경우 전체 앱을 컴파일하고, SDK 26만 설치된 경우 송신 기능을 제외하고 수신·UI 공통 코드를 컴파일합니다. 수신 전용 빌드는 화면 공유 권한 없이 실행되며 송신을 시작할 수 없습니다. 전체 송신 코드는 SDK 27에서 별도로 검증해야 합니다. 성공 시 서명되지 않은 개발 검증용 앱 파일을 Actions 아티팩트로 보관합니다. 설치 가능한 IPA가 아니며 반드시 Apple 서명 과정을 거쳐야 합니다.

## 검증 필요

현재 개발 버전은 실제 iPhone 및 게임 화면으로 테스트되지 않았습니다. Xcode 빌드 결과, 시스템 캡처 허용, 백그라운드에서 게임을 실행할 때의 캡처 프레임, iPhone 12 mini의 배터리/발열, 실제 숫자 OCR 정확도, 송신·수신 동시 동작과 중지 복구를 확인한 뒤 실전에 사용하세요. 실서버 점수에 임의 테스트 데이터를 보내지 마세요.

참조: [Apple ScreenCaptureKit iOS](https://developer.apple.com/documentation/screencapturekit/capturing-screen-content-on-ios), [Apple Vision OCR](https://developer.apple.com/documentation/vision/recognizing-text-in-images).
