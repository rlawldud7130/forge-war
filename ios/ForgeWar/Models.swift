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

// Shared detector: search for the colored score strip instead of assuming a
// fixed Android screen coordinate. Coordinates are normalized top-left values.
struct ScoreBand: Equatable {
    let x: Double
    let y: Double
    let width: Double
    let height: Double

    var left: [Double] { [x + width * 0.015, y, width * 0.46, height] }
    var right: [Double] { [x + width * 0.525, y, width * 0.46, height] }
}

enum ScoreBandDetector {
    private struct Row {
        let y: Int
        let left: Int
        let right: Int
        let weight: Int
    }

    static func detect(width w: Int, height h: Int, rgb: (Int, Int) -> (Int, Int, Int)) -> ScoreBand? {
        guard w >= 100, h > w else { return nil } // portrait game only
        let minX = Int(Double(w) * 0.04), maxX = min(w, Int(ceil(Double(w) * 0.98)))
        let minY = Int(Double(h) * 0.04), maxY = Int(Double(h) * 0.45)
        var rows: [Row] = []
        for y in minY..<maxY {
            var blue = 0, red = 0, blueRun = 0, redRun = 0
            var firstBlue = w, lastBlue = -1, firstRed = w, lastRed = -1
            for x in minX..<maxX {
                let (r,g,b) = rgb(x,y)
                if b >= 45, Double(b-r) >= max(28, Double(b)*0.48), Double(b-g) >= max(12, Double(b)*0.15) {
                    blue += 1; blueRun += 1; redRun = 0
                    if blueRun >= 3 { firstBlue = min(firstBlue,x-blueRun+1); lastBlue = x }
                } else if r >= 55, Double(r-g) >= max(30, Double(r)*0.53), Double(r-b) >= max(22, Double(r)*0.46) {
                    red += 1; redRun += 1; blueRun = 0
                    if redRun >= 3 { firstRed = min(firstRed,x-redRun+1); lastRed = x }
                } else { blueRun = 0; redRun = 0 }
            }
            let span = lastRed-firstBlue+1
            if Double(blue) >= Double(w)*0.025, Double(red) >= Double(w)*0.025,
               Double(blue+red) >= Double(w)*0.20, Double(span) >= Double(w)*0.38,
               Double(lastBlue) < Double(firstRed)+Double(w)*0.06 {
                rows.append(Row(y:y,left:firstBlue,right:lastRed,weight:blue+red))
            }
        }
        var best: (ScoreBand,Int)?
        var i = 0
        while i < rows.count {
            let first = i
            i += 1
            while i < rows.count && rows[i].y-rows[i-1].y <= 2 { i += 1 }
            let group = rows[first..<i], start = rows[first].y, size = rows[i-1].y-start+1
            guard Double(size) >= max(5,Double(w)*0.025), Double(size) <= Double(w)*0.11,
                  Double(group.count) >= Double(size)*0.7 else { continue }
            let weight = group.reduce(0) { $0+$1.weight }
            if let best, weight <= best.1 { continue }
            let left = group.map(\.left).sorted(), right = group.map(\.right).sorted()
            let x0 = left[left.count/2], x1 = right[right.count/2]
            let band = ScoreBand(x:Double(x0)/Double(w),
                y:(Double(start)+Double(size)*0.08)/Double(h),
                width:Double(x1-x0+1)/Double(w),height:Double(size)*0.84/Double(h))
            best = (band,weight)
        }
        return best?.0
    }
}
