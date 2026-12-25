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

    private func scoreBand(_ buffer: CVPixelBuffer) -> (Double, Double)? {
        guard CVPixelBufferGetPixelFormatType(buffer) == kCVPixelFormatType_32BGRA else { return nil }
        CVPixelBufferLockBaseAddress(buffer, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(buffer, .readOnly) }
        guard let base = CVPixelBufferGetBaseAddress(buffer) else { return nil }
        let w = CVPixelBufferGetWidth(buffer), h = CVPixelBufferGetHeight(buffer)
        guard w >= 100, h > w else { return nil } // portrait game captures only
        let bytes = base.assumingMemoryBound(to: UInt8.self), stride = CVPixelBufferGetBytesPerRow(buffer)
        let lx = Int(Double(w) * 0.182), rx = Int(Double(w) * 0.825)
        var start: Int?
        for y in Int(Double(h) * 0.04)...Int(Double(h) * 0.40) {
            let l = y * stride + lx * 4, r = y * stride + rx * 4
            let blue = Int(bytes[l]), redLeft = Int(bytes[l + 2]),
                red = Int(bytes[r + 2]), green = Int(bytes[r + 1])
            let matches = blue >= 45 && redLeft * 3 <= blue && red >= 55 && green * 100 <= red * 36
            if matches {
                if start == nil { start = y }
            } else if let first = start {
                let size = y - first
                if size >= Int(Double(w) * 0.045) && size <= Int(Double(w) * 0.085) {
                    return ((Double(first) + Double(size) * 0.08) / Double(h),
                            Double(size) * 0.84 / Double(h))
                }
                start = nil
            }
        }
        return nil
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
                              y: CGFloat(1 - band.0 - band.1) * size.height,
                              width: CGFloat(region[2]) * size.width,
                              height: CGFloat(band.1) * size.height).integral
            guard crop.width >= 8, crop.height >= 8, size.contains(crop) else { return nil }
            let scaled = image.cropped(to: crop).transformed(by: CGAffineTransform(scaleX: 2, y: 2))
            guard let cg = context.createCGImage(scaled, from: scaled.extent) else { return nil }
            let request = VNRecognizeTextRequest()
            request.recognitionLevel = .fast
            request.usesLanguageCorrection = false
            request.recognitionLanguages = ["en-US"]
            do { try VNImageRequestHandler(cgImage: cg, options: [:]).perform([request]) }
            catch { return nil }
            let values = request.results ?? []
            guard values.count == 1, let top = values.first?.topCandidates(1).first,
                  let n = Self.strictNumber(top.string) else { return nil }
            return (n, Double(top.confidence))
        }
        guard let l = number(config.left), let r = number(config.right) else { return nil }
        let confidence = min(l.1, r.1)
        guard confidence >= max(0.8, config.confidence) else { return nil }
        return Reading(left: l.0, right: r.0, confidence: confidence, capturedAt: start,
                       processingMs: Double(max(0, epochMilliseconds() - start)))
    }
}
