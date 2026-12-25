import CoreImage
import CoreVideo
import Foundation
import Vision

// Reads only the two score rectangles. No screenshot is stored, uploaded or logged.
final class ScoreOCR {
    private let context = CIContext(options: [.cacheIntermediates: false])

    static func strictNumber(_ text: String) -> Int64? {
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        // Reject alphabetic lookalikes and unrelated labels, do not silently repair them.
        guard value.range(of: #"^(?:[0-9]{1,10}|[0-9]{1,3}(?:,[0-9]{3}){1,3})$"#,
                          options: .regularExpression) != nil,
              let n = Int64(value.replacingOccurrences(of: ",", with: "")),
              n <= 9_999_999_999 else { return nil }
        return n
    }

    private func scoreBand(_ buffer: CVPixelBuffer) -> ScoreBand? {
        guard CVPixelBufferGetPixelFormatType(buffer) == kCVPixelFormatType_32BGRA,
              CVPixelBufferLockBaseAddress(buffer, .readOnly) == kCVReturnSuccess else { return nil }
        defer { CVPixelBufferUnlockBaseAddress(buffer, .readOnly) }
        guard let base = CVPixelBufferGetBaseAddress(buffer) else { return nil }
        let w = CVPixelBufferGetWidth(buffer), h = CVPixelBufferGetHeight(buffer)
        let bytes = base.assumingMemoryBound(to: UInt8.self), stride = CVPixelBufferGetBytesPerRow(buffer)
        return ScoreBandDetector.detect(width:w,height:h) { x,y in
            let i = y*stride+x*4
            return (Int(bytes[i+2]),Int(bytes[i+1]),Int(bytes[i]))
        }
    }

    func read(buffer: CVPixelBuffer, config: RelayConfig) -> Reading? {
        let start = epochMilliseconds()
        guard let band = scoreBand(buffer) else { return nil } // never read other screens
        let image = CIImage(cvPixelBuffer: buffer), size = image.extent
        func number(_ region: [Double]) -> (Int64, Double)? {
            guard region.count == 4, region.allSatisfy({ $0.isFinite && $0 >= 0 && $0 <= 1 }),
                  region[0] + region[2] <= 1 else { return nil }
            // Screen ROI is top-left origin. Core Image coordinates are bottom-left.
            let crop = CGRect(x: CGFloat(region[0]) * size.width,
                              y: CGFloat(1 - region[1] - region[3]) * size.height,
                              width: CGFloat(region[2]) * size.width,
                              height: CGFloat(region[3]) * size.height).integral
            guard crop.width >= 8, crop.height >= 8, size.contains(crop) else { return nil }
            let scale = max(2, min(4, 65 / crop.height))
            let scaled = image.cropped(to: crop).transformed(by: CGAffineTransform(scaleX: scale, y: scale))
            guard let cg = context.createCGImage(scaled, from: scaled.extent) else { return nil }
            func readText(_ level: VNRequestTextRecognitionLevel) -> (Int64, Double)? {
                let request = VNRecognizeTextRequest()
                request.recognitionLevel = level
                request.usesLanguageCorrection = false
                request.recognitionLanguages = ["en-US"]
                do { try VNImageRequestHandler(cgImage: cg, options: [:]).perform([request]) }
                catch { return nil }
                let values = request.results ?? []
                guard values.count == 1, let top = values.first?.topCandidates(1).first,
                      let n = Self.strictNumber(top.string) else { return nil }
                return (n, Double(top.confidence))
            }
            let fast = readText(.fast)
            if let fast, fast.1 >= max(0.8,config.confidence) { return fast }
            let accurate = readText(.accurate)
            // Two contradictory OCR results are not safe to transmit.
            if let fast, let accurate, fast.0 != accurate.0 { return nil }
            return accurate
        }
        guard let l = number(band.left), let r = number(band.right) else { return nil }
        let confidence = min(l.1, r.1)
        guard confidence >= max(0.8, config.confidence) else { return nil }
        return Reading(left: l.0, right: r.0, confidence: confidence, capturedAt: start,
                       processingMs: Double(max(0, epochMilliseconds() - start)))
    }
}
