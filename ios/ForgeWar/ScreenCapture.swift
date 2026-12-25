#if FORGE_SYSTEM_CAPTURE
import Foundation
import ScreenCaptureKit
import CoreMedia
import CoreVideo

// The system picker, not the app, grants permission for full-display capture.
// Delegate callbacks are serialized onto a local OCR queue; only numeric results leave it.
final class ScreenCapture: NSObject, SCContentSharingPickerObserver, SCStreamOutput, SCStreamDelegate {
    static let supported = true
    @MainActor private var picker: SCContentSharingPicker { .shared }
    private let queue = DispatchQueue(label: "forgewar.ocr", qos: .userInitiated)
    private let ocr = ScoreOCR()
    private let lock = NSLock()
    private var config = RelayConfig.standard
    private var activeStream: SCStream?
    private var generation = UUID()
    private var lastFrameAt: Int64 = 0
    private var observing = false
    var onReading: ((Reading?) -> Void)?
    var onStarted: (() -> Void)?
    var onEnded: ((String) -> Void)?

    func update(_ config: RelayConfig) {
        lock.lock(); self.config = config; lock.unlock()
    }

    @MainActor func present() {
        guard !observing else { return }
        var configuration = SCContentSharingPickerConfiguration()
        configuration.allowedPickerModes = [.singleDisplay]
        configuration.allowsChangingSelectedContent = false
        picker.defaultConfiguration = configuration
        picker.add(self)
        observing = true
        picker.isActive = true
        picker.present()
    }

    @MainActor func stop() async {
        let (stream, _) = detachStream()
        if observing {
            picker.remove(self); observing = false; picker.isActive = false
        }
        if let stream { try? await stream.stopCapture() }
    }

    private func detachStream() -> (SCStream?, UUID) {
        lock.lock()
        defer { lock.unlock() }
        let old = activeStream
        activeStream = nil
        generation = UUID()
        return (old, generation)
    }

    private func installStream(_ stream: SCStream, generation: UUID) -> Bool {
        lock.lock(); defer { lock.unlock() }
        guard self.generation == generation else { return false }
        activeStream = stream
        lastFrameAt = 0
        return true
    }

    @MainActor private func start(_ filter: SCContentFilter) async {
        guard observing else { return }
        let (old, id) = detachStream()
        if let old { try? await old.stopCapture() }
        let c = SCStreamConfiguration()
        // Preserve the display aspect and avoid collecting audio.
        let scale = CGFloat(filter.pointPixelScale)
        let width = filter.contentRect.width * scale, height = filter.contentRect.height * scale
        guard width > 0, height > 0 else {
            await stop(); onEnded?("화면 크기를 확인할 수 없습니다."); return
        }
        let factor = min(1.0, 1080.0 / width)
        c.width = max(2, Int(width * factor))
        c.height = max(2, Int(height * factor))
        c.pixelFormat = kCVPixelFormatType_32BGRA
        c.minimumFrameInterval = CMTime(value: 1, timescale: 8)
        c.queueDepth = 3
        c.capturesAudio = false
        let stream = SCStream(filter: filter, configuration: c, delegate: self)
        do {
            try stream.addStreamOutput(self, type: .screen, sampleHandlerQueue: queue)
            guard installStream(stream, generation: id) else { return }
            try await stream.startCapture()
            guard isCurrent(stream) else { try? await stream.stopCapture(); return }
            onStarted?()
        } catch {
            await stop(); onEnded?("화면 캡처를 시작하지 못했습니다.")
        }
    }

    private func isCurrent(_ stream: SCStream) -> Bool {
        lock.lock(); defer { lock.unlock() }
        return activeStream === stream
    }

    func contentSharingPicker(_ picker: SCContentSharingPicker, didUpdateWith filter: SCContentFilter, for stream: SCStream?) {
        Task { @MainActor [weak self] in await self?.start(filter) }
    }
    func contentSharingPicker(_ picker: SCContentSharingPicker, didCancelFor stream: SCStream?) {
        Task { @MainActor [weak self] in
            guard let self else { return }
            await self.stop(); self.onEnded?("화면 공유가 취소되었습니다.")
        }
    }
    func contentSharingPickerStartDidFailWithError(_ error: Error) {
        Task { @MainActor [weak self] in
            guard let self else { return }
            await self.stop(); self.onEnded?("화면 공유 권한을 확인하세요.")
        }
    }
    func stream(_ stream: SCStream, didStopWithError error: Error) {
        Task { @MainActor [weak self] in
            guard let self, self.isCurrent(stream) else { return }
            await self.stop(); self.onEnded?("화면 공유가 종료되었습니다.")
        }
    }

    func stream(_ stream: SCStream, didOutputSampleBuffer sampleBuffer: CMSampleBuffer, of type: SCStreamOutputType) {
        guard type == .screen, sampleBuffer.isValid, let pixels = sampleBuffer.imageBuffer else { return }
        if let array = CMSampleBufferGetSampleAttachmentsArray(sampleBuffer, createIfNecessary: false) as? [[SCStreamFrameInfo: Any]],
           let raw = array.first?[.status] as? Int,
           SCFrameStatus(rawValue: raw) != .complete { return }
        let t = epochMilliseconds()
        lock.lock()
        guard activeStream === stream, t - lastFrameAt >= 100 else { lock.unlock(); return }
        lastFrameAt = t
        let current = config
        lock.unlock()
        let result = ocr.read(buffer: pixels, config: current)
        guard isCurrent(stream) else { return }
        DispatchQueue.main.async { [weak self] in
            guard let self, self.isCurrent(stream) else { return }
            self.onReading?(result)
        }
    }
}
#else
import Foundation

// Build-time fallback: do not request screen capture or send data.
final class ScreenCapture {
    static let supported = false
    var onReading: ((Reading?) -> Void)?
    var onStarted: (() -> Void)?
    var onEnded: ((String) -> Void)?
    func update(_ config: RelayConfig) {}
    @MainActor func present() { onEnded?("이 빌드는 수신 전용입니다.") }
    @MainActor func stop() async {}
}
#endif
