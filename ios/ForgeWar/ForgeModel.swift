import Foundation
import SwiftUI

@MainActor
final class ForgeModel: ObservableObject {
    @Published private(set) var connected = false
    @Published private(set) var connecting = false
    @Published private(set) var state: RelayState?
    @Published private(set) var history: [ScoreSample] = []
    @Published private(set) var rtt: Int?
    @Published private(set) var captured: Reading?
    @Published private(set) var capturing = false
    @Published private(set) var stopping = false
    @Published private(set) var acknowledged = false
    @Published private(set) var status = "아직 연결되지 않았습니다."
    @Published private(set) var senderStatus = "화면 공유 전"
    @Published private(set) var clockReady = false
    private let endpoint = URL(string: "https://jy7130.synology.me:8444/")!
    private let websocket = URL(string: "wss://jy7130.synology.me:8444/ws")!
    private var socket: URLSessionWebSocketTask?
    private var readerTask: Task<Void, Never>?
    private var pingTask: Task<Void, Never>?
    private var watchdogTask: Task<Void, Never>?
    private var connectionID = UUID()
    private var captureID = UUID()
    private var config = RelayConfig.standard
    private var clockOffset: Int64 = 0
    private var seq = 0
    private var lastSent: Int64 = 0
    private var lastStamp: Int64 = 0
    private var lastAck: Int64 = 0
    private var lastAckSeq = 0
    private var lastGoodFrame: Int64 = 0
    private var captureStartedAt: Int64 = 0
    private var acceptedAny = false
    private var sending = false
    private var modeReady = false
    private var pending: [Int: Int64] = [:]
    private var stable = StableReadings()
    let senderSupported = ScreenCapture.supported
    private let capture = ScreenCapture()

    init() {
        capture.onReading = { [weak self] value in
            Task { @MainActor in await self?.receiveReading(value) }
        }
        capture.onStarted = { [weak self] in
            Task { @MainActor in await self?.captureStarted() }
        }
        capture.onEnded = { [weak self] reason in
            Task { @MainActor in await self?.stopSender(reason) }
        }
    }

    func connect() async {
        guard socket == nil, !connecting else { return }
        let id = UUID(); connectionID = id
        connecting = true; status = "서버 연결 중"
        defer { if connectionID == id { connecting = false } }
        do {
            var request = URLRequest(url: endpoint.appendingPathComponent("api/guest"))
            request.httpMethod = "POST"
            request.httpBody = Data("{}".utf8)
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            let (data, response) = try await URLSession.shared.data(for: request)
            guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
            let guest = try JSONDecoder().decode(Guest.self, from: data)
            guard connectionID == id else { return }
            let ws = URLSession.shared.webSocketTask(with: websocket)
            socket = ws; seq = 0; lastStamp = 0; lastAckSeq = 0; clockReady = false
            ws.resume()
            try await write(["type":"auth", "token":guest.token, "tx":false, "rx":true], to: ws)
            readerTask = Task { [weak self] in
                guard let self else { return }
                await self.readLoop(ws, id: id)
            }
        } catch {
            if connectionID == id { await connectionLost("서버 연결에 실패했습니다.") }
        }
    }

    private func write(_ values: [String: Any], to ws: URLSessionWebSocketTask) async throws {
        let data = try JSONSerialization.data(withJSONObject: values)
        guard let text = String(data: data, encoding: .utf8) else { throw URLError(.cannotEncodeContentData) }
        try await ws.send(.string(text))
    }

    private func readLoop(_ ws: URLSessionWebSocketTask, id: UUID) async {
        do {
            while !Task.isCancelled && connectionID == id {
                let message = try await ws.receive()
                let data: Data
                switch message {
                case .string(let text): data = Data(text.utf8)
                case .data(let value): data = value
                @unknown default: continue
                }
                guard connectionID == id else { return }
                await handle(data, ws: ws)
            }
        } catch {
            if connectionID == id { await connectionLost("서버 연결이 끊겼습니다. 다시 연결하세요.") }
        }
    }

    private func handle(_ data: Data, ws: URLSessionWebSocketTask) async {
        guard let message = try? JSONDecoder().decode(RelayEnvelope.self, from: data) else { return }
        switch message.type {
        case "hello":
            connected = true; status = "서버 연결됨"
            if let c = message.config { config = c; capture.update(c) }
            if let records = message.history {
                history = records.compactMap { row -> ScoreSample? in
                    guard row.count == 3 else { return nil }
                    return ScoreSample(at: row[0], left: row[1], right: row[2])
                }.suffix(90).map { $0 }
            }
            pingTask?.cancel()
            pingTask = Task { [weak self] in
                guard let self else { return }
                while !Task.isCancelled && self.socket === ws {
                    do {
                        try await self.write(["type":"ping", "at":epochMilliseconds(), "rtt":self.rtt ?? 0], to: ws)
                    } catch {
                        if self.socket === ws { await self.connectionLost("서버 응답이 없습니다.") }
                        return
                    }
                    try? await Task.sleep(for: .seconds(2))
                }
            }
        case "pong":
            if let start = message.at, let server = message.serverAt {
                let end = epochMilliseconds()
                rtt = Int(min(60_000, max(0, end-start)))
                clockOffset = server - (start+end)/2
                clockReady = true
            }
        case "state":
            if let next = try? JSONDecoder().decode(RelayState.self, from: data) {
                if let previous = state, previous.war != next.war {
                    history = []
                    if capturing { await stopSender("전쟁이 변경되었습니다. 다시 시작하세요.") }
                }
                state = next
                if let score = next.score, history.last?.at != score.at {
                    history.append(ScoreSample(at:score.at,left:score.left,right:score.right))
                    if history.count > 90 { history.removeFirst(history.count-90) }
                }
            }
        case "config":
            if let c = message.config {
                config = c; capture.update(c)
                if capturing { await stopSender("인식 설정이 변경되었습니다. 다시 시작하세요.") }
            }
        case "ack":
            guard capturing, let n = message.seq, let sent = pending.removeValue(forKey:n),
                  n >= lastAckSeq else { return }
            lastAckSeq = n
            if message.ok == true && epochMilliseconds() - sent < 1000 {
                lastAck = epochMilliseconds(); acknowledged = true; senderStatus = "점수 송신 중 · 서버 확인 완료"
            } else {
                acknowledged = false; senderStatus = message.reason ?? "서버 확인 중"
            }
        case "error":
            if capturing { await stopSender(message.reason ?? "서버 송신 오류") }
        default: break
        }
    }

    private func connectionLost(_ message: String) async {
        connectionID = UUID()
        connected = false; connecting = false; clockReady = false; rtt = nil; status = message
        let old = socket; socket = nil
        readerTask?.cancel(); readerTask = nil
        pingTask?.cancel(); pingTask = nil
        old?.cancel(with: .goingAway, reason: nil)
        await stopSender("연결이 끊겨 송신을 중지했습니다.")
    }

    func prepareSender() {
        guard senderSupported, connected, clockReady, !capturing, !stopping else { return }
        captureID = UUID()
        stable.clear(); pending.removeAll(); captured = nil
        acknowledged = false; acceptedAny = false; modeReady = false
        lastGoodFrame = 0; lastAck = 0; lastSent = 0
        capturing = true; senderStatus = "시스템 화면 공유 권한 선택"
        capture.present()
    }

    private func captureStarted() async {
        guard capturing, connected, let ws = socket else {
            await stopSender("서버 연결을 확인하세요."); return
        }
        let id = captureID
        do {
            try await write(["type":"mode","tx":true,"rx":true], to:ws)
            guard id == captureID, capturing else { return }
            modeReady = true; captureStartedAt = epochMilliseconds(); senderStatus = "게임의 전쟁 점수 화면을 열어 주세요."
            watchdogTask?.cancel()
            watchdogTask = Task { [weak self] in
                guard let self else { return }
                while !Task.isCancelled && self.capturing && self.captureID == id {
                    try? await Task.sleep(for: .milliseconds(250))
                    if Task.isCancelled || !self.capturing || self.captureID != id { return }
                    let now = epochMilliseconds()
                    if !self.acceptedAny && now-self.captureStartedAt > 25_000 {
                        await self.stopSender("점수 화면을 확인하지 못해 송신을 중지했습니다."); return
                    }
                    if self.acceptedAny && now-self.lastGoodFrame > 1200 {
                        await self.stopSender("점수 화면을 잃어 송신을 중지했습니다."); return
                    }
                    if self.acknowledged && now-self.lastAck > 1000 {
                        self.acknowledged = false; self.senderStatus = "서버 확인 대기"
                    }
                }
            }
        } catch { await stopSender("송신 모드를 켜지 못했습니다.") }
    }

    private func receiveReading(_ value: Reading?) async {
        guard capturing, modeReady, connected, clockReady, let ws = socket else { return }
        if value != nil { lastGoodFrame = epochMilliseconds() }
        guard let reading = stable.feed(value, config:config) else {
            if acceptedAny && value == nil {
                await stopSender("점수 화면을 잃어 송신을 중지했습니다.")
            } else if value != nil {
                acknowledged = false; senderStatus = "숫자 확인 중"
            }
            return
        }
        captured = reading
        guard !sending else { return }
        let now = epochMilliseconds(), stamp = reading.capturedAt + clockOffset
        guard stamp > lastStamp, now-reading.capturedAt <= 700 else { return }
        guard lastSent == 0 || now-lastSent >= Int64(min(250,max(100,config.unchangedHeartbeatMs))) else { return }
        let id = captureID
        seq += 1; let n = seq
        lastStamp = stamp; lastSent = now; acceptedAny = true
        pending[n] = now; pending = pending.filter { now - $0.value < 2000 }
        sending = true
        defer { if id == captureID { sending = false } }
        do {
            try await write(["type":"score", "seq":n, "left":reading.left, "right":reading.right,
                "confidence":reading.confidence, "capturedAt":stamp, "ocrMs":min(5000,reading.processingMs),
                "captureMs":0], to:ws)
        } catch {
            if captureID == id { await stopSender("송신 연결 오류") }
        }
    }

    func stopSender(_ reason: String = "송신 중지") async {
        guard !stopping else { return }
        stopping = true
        defer { stopping = false }
        let wasActive = capturing
        captureID = UUID()
        capturing = false; modeReady = false; sending = false; acknowledged = false
        pending.removeAll(); stable.clear(); acceptedAny = false
        watchdogTask?.cancel(); watchdogTask = nil
        senderStatus = reason
        await capture.stop()
        if wasActive, let ws = socket, connected {
            try? await write(["type":"lost"], to:ws)
            try? await write(["type":"mode","tx":false,"rx":true], to:ws)
        }
    }
}
