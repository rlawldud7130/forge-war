# PC 송신기 v0.1

- PC Chrome/Edge, HTTPS. 설치 파일 없이 점수판의 메뉴에서 실행.
- 공유할 게임 창을 선택 (에뮬레이터 또는 미러링 창). 전체 화면 공유는 허용하지 않음.
- 점수 막대 자동 탐지, 실패 시 아군/적군 숫자 영역 드래그 지정. 양쪽 값과 신뢰도를 확인하고 체크한 뒤 송신 시작.
- 브라우저에서 안드로이드의 숫자 모양 인식 알고리즘을 실행한다. 같은 값이 연속 인식되어야 하고 큰 변화는 추가 확인한다. 서버의 기존 게스트 인증, WebSocket 점수 규격, ACK 및 다중 송신 검증을 그대로 사용한다.
- 이미지는 저장하거나 전송하지 않는다. 브라우저 및 게임 창을 표시 상태로 유지한다. 창 크기 변화, 화면 인식 실패, 연결 유실 시 자동으로 중지하고 사용자 확인을 다시 요구한다.
- PC의 적 온라인 인원 자동 집계와 지휘 명령은 아직 지원하지 않는다. 기존 안드로이드 앱을 계속 사용할 수 있다.
- 실제 에뮬레이터 해상도별 인식률, 창 최소화/백그라운드 스케줄링, 실제 네트워크 지연은 별도 기기 검증이 필요하다. 브라우저가 백그라운드 타이머를 제한하면 상시 송신에 부적합하므로, 다음 단계에서는 네이티브 Windows 송신기를 검토한다.

## 검증

```sh
node --check web/sender.js
node --check web/sender-ocr.js
node --test tests/pc_sender.test.js
```

모의 템플릿과 가짜 화면/소켓 환경으로 테스트한다. 실제 운영 서버에 테스트 점수는 보내지 않는다.

## iPhone 검토

1. 단기: 화면 미러링을 PC 창에 표시하고 PC 송신기로 숫자 읽기. Mac의 AirPlay 수신 또는 Windows에서 별도 미러링 수신 장치/프로그램을 사용할 수 있다. iPhone 및 PC의 실기기 연결과 캡처 표시가 필요하다.
2. 중기: iOS 27 이상을 우선 대상으로 [ScreenCaptureKit](https://developer.apple.com/documentation/screencapturekit/capturing-screen-content-on-ios)의 시스템 캡처 선택기와 screen-capture 백그라운드 모드, [Vision OCR](https://developer.apple.com/documentation/vision/recognizing-text-in-images), 기존 WebSocket을 결합한다. iOS 27 미만은 이전 ReplayKit 방송 확장을 별도 검토한다. iPhone 12 mini는 [iOS 27 지원 모델](https://support.apple.com/ko-kr/guide/iphone/iphe3fa5df43/27/ios/27)이다. 사용자 동의, 숫자 영역 확인, 배터리·발열·장시간 실행·권한 종료 실기기 테스트 및 Apple 서명·배포 경로가 필요하다. 아직 구현하지 않은 계획이다.
3. 수신은 현재 웹 점수판을 유지한다. iOS에서 Android 방식의 임의 앱 위 오버레이는 전제로 삼지 않고, 수신 별도 방식은 별도로 검토한다.
