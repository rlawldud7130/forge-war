import Foundation

struct RelayConfig: Decodable {
    let left: [Double]
    let right: [Double]
    let confidence: Double
    let maxJump: Int64
    let stableFrames: Int
    let unchangedHeartbeatMs: Int
    static let standard = RelayConfig(left: [0.194, 0.143, 0.235, 0.022],
        right: [0.583, 0.143, 0.231, 0.022], confidence: 0.8,
        maxJump: 50_000, stableFrames: 2, unchangedHeartbeatMs: 200)
}

struct RelayScore: Decodable {
    let id: String
    let left: Int64
    let right: Int64
    let at: Int64
}

struct RelayOnline: Decodable {
    let online: Int
    let total: Int
    let at: Int64
    let seen: Int?
}

struct RelayCommand: Decodable {
    let action: String
    let by: String?
}

struct RelayState: Decodable {
    let war: Int
    let guilds: [String]
    let score: RelayScore?
    let command: RelayCommand?
    let teamOnline: Int
    let active: Int
    let live: Bool
    let lastSeen: Int64?
    let online: RelayOnline?
}

struct RelayEnvelope: Decodable {
    let type: String
    let config: RelayConfig?
    let history: [[Int64]]?
    let serverAt: Int64?
    let at: Int64?
    let seq: Int?
    let ok: Bool?
    let reason: String?
    let war: Int?
}

struct Guest: Decodable { let token: String }

struct ScoreSample: Identifiable {
    var id: Int64 { at }
    let at: Int64
    let left: Int64
    let right: Int64
}

struct Reading: Equatable {
    let left: Int64
    let right: Int64
    let confidence: Double
    let capturedAt: Int64
    let processingMs: Double

    func sameScores(as other: Reading) -> Bool {
        left == other.left && right == other.right
    }
}

struct StableReadings {
    private(set) var candidate: Reading?
    private(set) var count = 0
    private(set) var accepted: Reading?

    mutating func clear() { candidate = nil; accepted = nil; count = 0 }

    mutating func feed(_ value: Reading?, config: RelayConfig) -> Reading? {
        guard let value, value.confidence >= config.confidence else {
            candidate = nil; count = 0; return nil
        }
        if let candidate, value.sameScores(as: candidate) { count += 1 }
        else { candidate = value; count = 1 }
        let jump = accepted.map {
            abs(value.left - $0.left) > config.maxJump ||
            abs(value.right - $0.right) > config.maxJump
        } ?? false
        if count < min(10, max(3, config.stableFrames) + (jump ? 2 : 0)) { return nil }
        accepted = value
        return value
    }
}

func epochMilliseconds() -> Int64 {
    Int64(Date().timeIntervalSince1970 * 1000)
}
