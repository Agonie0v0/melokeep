import AVFoundation
import AVKit
import CoreGraphics
import CoreMedia
import CoreVideo
import UIKit
import ComposeApp

final class PipSampleBufferHostView: UIView {
    override class var layerClass: AnyClass {
        AVSampleBufferDisplayLayer.self
    }

    var displayLayer: AVSampleBufferDisplayLayer {
        layer as! AVSampleBufferDisplayLayer
    }
}

final class PipLyricsManager: NSObject,
    IosPipLyricsPlatformDelegate,
    AVPictureInPictureControllerDelegate,
    AVPictureInPictureSampleBufferPlaybackDelegate {

    static let shared = PipLyricsManager()

    private enum CanvasMetrics {
        static let width: Int = 900
        static let singleLineHeight: Int = 210
        static let doubleLineHeight: Int = 300
        static let horizontalPadding: CGFloat = 48
        static let cornerRadius: CGFloat = 34
        static let marqueeStartPauseSec: TimeInterval = 0.6
        static let marqueeEndPauseSec: TimeInterval = 0.8
        static let marqueeFpsIntervalMs: Int = 50 // 20 fps
        static let marqueeMinOverflowPx: CGFloat = 4
        static let edgeFadeWidthPx: CGFloat = 36
    }

    private struct RenderConfig: Equatable {
        let primaryText: String
        let secondaryText: String
        let isPlaying: Bool
        let enabled: Bool
        let autoStartOnBackground: Bool
        let doubleLine: Bool
        let fontSizePt: Float
        let bold: Bool
        let textAlign: String
        let textColorHex: String
        let strokeEnabled: Bool
        let bgStyle: String
        let bgAlpha: Float
        let marqueeEnabled: Bool
        let marqueeSpeed: String

        static let warmupDefault = RenderConfig(
            primaryText: "MeloKeep",
            secondaryText: "",
            isPlaying: false,
            enabled: false,
            autoStartOnBackground: true,
            doubleLine: false,
            fontSizePt: 18,
            bold: true,
            textAlign: "center",
            textColorHex: "#FFFFFF",
            strokeEnabled: true,
            bgStyle: "dark",
            bgAlpha: 0.88,
            marqueeEnabled: true,
            marqueeSpeed: "normal"
        )

        init(
            primaryText: String,
            secondaryText: String,
            isPlaying: Bool,
            enabled: Bool,
            autoStartOnBackground: Bool,
            doubleLine: Bool,
            fontSizePt: Float,
            bold: Bool,
            textAlign: String,
            textColorHex: String,
            strokeEnabled: Bool,
            bgStyle: String,
            bgAlpha: Float,
            marqueeEnabled: Bool,
            marqueeSpeed: String
        ) {
            self.primaryText = primaryText
            self.secondaryText = secondaryText
            self.isPlaying = isPlaying
            self.enabled = enabled
            self.autoStartOnBackground = autoStartOnBackground
            self.doubleLine = doubleLine
            self.fontSizePt = fontSizePt
            self.bold = bold
            self.textAlign = textAlign
            self.textColorHex = textColorHex
            self.strokeEnabled = strokeEnabled
            self.bgStyle = bgStyle
            self.bgAlpha = bgAlpha
            self.marqueeEnabled = marqueeEnabled
            self.marqueeSpeed = marqueeSpeed
        }

        init(snapshot: IosPipLyricsSnapshot) {
            self.primaryText = snapshot.primaryText
            self.secondaryText = snapshot.secondaryText
            self.isPlaying = snapshot.isPlaying
            self.enabled = snapshot.enabled
            self.autoStartOnBackground = snapshot.autoStartOnBackground
            self.doubleLine = snapshot.doubleLine
            self.fontSizePt = snapshot.fontSizePt
            self.bold = snapshot.bold
            self.textAlign = snapshot.textAlign
            self.textColorHex = snapshot.textColorHex
            self.strokeEnabled = snapshot.strokeEnabled
            self.bgStyle = snapshot.bgStyle
            self.bgAlpha = snapshot.bgAlpha
            self.marqueeEnabled = snapshot.marqueeEnabled
            self.marqueeSpeed = snapshot.marqueeSpeed
        }
    }

    private var hostView: PipSampleBufferHostView?
    private var pipController: AVPictureInPictureController?
    private var possibleObservation: NSKeyValueObservation?

    private var currentSnapshot: IosPipLyricsSnapshot?
    private var currentRenderConfig: RenderConfig?
    private let stateLock = NSLock()
    private var cachedIsPlaying: Bool = false

    private var isDelegateRegistered: Bool = false
    private var isPipActive: Bool = false
    private var hasRenderedInitialFrame: Bool = false
    private var lastCanvasSize: CGSize = .zero

    private var pendingStartRequest: Bool = false
    private var pendingStartTimeoutWorkItem: DispatchWorkItem?

    private var marqueeTimer: DispatchSourceTimer?
    private var marqueeCycleStartTime: TimeInterval = 0
    private var lastRenderedMarqueeOffset: CGFloat = 0

    private override init() {
        super.init()
    }

    deinit {
        stopMarqueeTimer()
        pendingStartTimeoutWorkItem?.cancel()
        possibleObservation?.invalidate()
    }

    // MARK: - Lifecycle & View Attachment

    func attach(to viewController: UIViewController) {
        runOnMain { [weak self] in
            guard let self else { return }
            guard let targetView = viewController.view else { return }

            if let existingHost = self.hostView, existingHost.superview === targetView {
                if !self.isDelegateRegistered {
                    IosPipLyricsBridge.shared.registerDelegate(delegate: self)
                    self.isDelegateRegistered = true
                }
                return
            }

            let host: PipSampleBufferHostView
            if let existingHost = self.hostView {
                existingHost.removeFromSuperview()
                host = existingHost
            } else {
                let created = PipSampleBufferHostView(frame: CGRect(x: 0, y: 0, width: 4, height: 4))
                // Keep view non-hidden and non-zero alpha so AVKit treats the layer as visible.
                created.alpha = 0.01
                created.isHidden = false
                created.isUserInteractionEnabled = false
                created.backgroundColor = .clear
                created.displayLayer.videoGravity = .resizeAspect
                self.hostView = created
                host = created
            }

            targetView.insertSubview(host, at: 0)
            self.setupPipControllerIfNeeded(hostView: host)

            let wasRenderedBeforeRegister = self.hasRenderedInitialFrame
            if !self.isDelegateRegistered {
                IosPipLyricsBridge.shared.registerDelegate(delegate: self)
                self.isDelegateRegistered = true
            }

            if wasRenderedBeforeRegister || !self.hasRenderedInitialFrame {
                self.renderCurrentFrame(marqueeOffset: 0)
            }
        }
    }

    private func setupPipControllerIfNeeded(hostView: PipSampleBufferHostView) {
        guard pipController == nil else { return }
        guard AVPictureInPictureController.isPictureInPictureSupported() else { return }

        let contentSource = AVPictureInPictureController.ContentSource(
            sampleBufferDisplayLayer: hostView.displayLayer,
            playbackDelegate: self
        )
        let controller = AVPictureInPictureController(contentSource: contentSource)
        controller.delegate = self
        controller.requiresLinearPlayback = false

        if let snapshot = currentSnapshot {
            controller.canStartPictureInPictureAutomaticallyFromInline =
                snapshot.enabled && snapshot.autoStartOnBackground && snapshot.isPlaying
        } else {
            controller.canStartPictureInPictureAutomaticallyFromInline = false
        }

        possibleObservation = controller.observe(
            \.isPictureInPicturePossible,
            options: [.initial, .new]
        ) { [weak self] observedController, _ in
            DispatchQueue.main.async {
                self?.handlePipPossibleChanged(observedController.isPictureInPicturePossible)
            }
        }

        pipController = controller
    }

    // MARK: - IosPipLyricsPlatformDelegate

    func isPictureInPictureSupported() -> Bool {
        AVPictureInPictureController.isPictureInPictureSupported()
    }

    func startPictureInPicture() {
        runOnMain { [weak self] in
            guard let self else { return }
            guard AVPictureInPictureController.isPictureInPictureSupported() else {
                IosPipLyricsBridge.shared.notifyError(message: "当前设备不支持画中画功能")
                return
            }
            guard let controller = self.pipController else {
                IosPipLyricsBridge.shared.notifyError(message: "画中画控制器尚未就绪，请稍后再试")
                return
            }

            if controller.isPictureInPictureActive {
                self.cancelPendingStart()
                IosPipLyricsBridge.shared.notifyError(message: nil)
                IosPipLyricsBridge.shared.notifyPipActiveChanged(active: true)
                return
            }

            self.ensureAudioSessionForPipIfNeeded()
            self.renderCurrentFrame(marqueeOffset: 0)

            if controller.isPictureInPicturePossible {
                self.cancelPendingStart()
                IosPipLyricsBridge.shared.notifyError(message: nil)
                controller.startPictureInPicture()
            } else {
                self.schedulePendingStartRetry(timeoutSeconds: 3.0)
            }
        }
    }

    func stopPictureInPicture() {
        runOnMain { [weak self] in
            guard let self else { return }
            self.cancelPendingStart()
            guard let controller = self.pipController else { return }
            if controller.isPictureInPictureActive {
                controller.stopPictureInPicture()
            }
        }
    }

    func updateSnapshot(snapshot: IosPipLyricsSnapshot) {
        runOnMain { [weak self] in
            guard let self else { return }

            let previousSnapshot = self.currentSnapshot
            self.currentSnapshot = snapshot

            self.stateLock.lock()
            self.cachedIsPlaying = snapshot.isPlaying
            self.stateLock.unlock()

            let newConfig = RenderConfig(snapshot: snapshot)
            let previousConfig = self.currentRenderConfig
            self.currentRenderConfig = newConfig

            self.pipController?.canStartPictureInPictureAutomaticallyFromInline =
                snapshot.enabled && snapshot.autoStartOnBackground && snapshot.isPlaying

            if previousSnapshot?.isPlaying != snapshot.isPlaying {
                self.pipController?.invalidatePlaybackState()
            }

            let layoutOrTextChanged = previousConfig?.primaryText != newConfig.primaryText
                || previousConfig?.doubleLine != newConfig.doubleLine
                || previousConfig?.fontSizePt != newConfig.fontSizePt
                || previousConfig?.bold != newConfig.bold
                || previousConfig?.marqueeEnabled != newConfig.marqueeEnabled
                || previousConfig?.marqueeSpeed != newConfig.marqueeSpeed

            if layoutOrTextChanged || previousConfig == nil {
                self.marqueeCycleStartTime = self.monotonicSeconds()
                self.lastRenderedMarqueeOffset = 0
            }

            if previousConfig != newConfig || !self.hasRenderedInitialFrame {
                let offset = self.resolvedCurrentOffset(for: newConfig)
                self.renderFrame(config: newConfig, marqueeOffset: offset)
            }

            self.refreshMarqueeTimerState()
        }
    }

    // MARK: - AVPictureInPictureControllerDelegate

    func pictureInPictureControllerWillStartPictureInPicture(
        _ pictureInPictureController: AVPictureInPictureController
    ) {
        runOnMain { [weak self] in
            guard let self else { return }
            self.renderCurrentFrame(marqueeOffset: 0)
        }
    }

    func pictureInPictureControllerDidStartPictureInPicture(
        _ pictureInPictureController: AVPictureInPictureController
    ) {
        runOnMain { [weak self] in
            guard let self else { return }
            self.cancelPendingStart()
            self.isPipActive = true
            self.marqueeCycleStartTime = self.monotonicSeconds()
            self.lastRenderedMarqueeOffset = 0
            IosPipLyricsBridge.shared.notifyError(message: nil)
            IosPipLyricsBridge.shared.notifyPipActiveChanged(active: true)
            self.renderCurrentFrame(marqueeOffset: 0)
            self.refreshMarqueeTimerState()
        }
    }

    func pictureInPictureControllerDidStopPictureInPicture(
        _ pictureInPictureController: AVPictureInPictureController
    ) {
        runOnMain { [weak self] in
            guard let self else { return }
            self.isPipActive = false
            self.stopMarqueeTimer()
            IosPipLyricsBridge.shared.notifyPipActiveChanged(active: false)
        }
    }

    func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        failedToStartPictureInPictureWithError error: Error
    ) {
        runOnMain { [weak self] in
            guard let self else { return }
            self.cancelPendingStart()
            self.isPipActive = false
            self.stopMarqueeTimer()
            IosPipLyricsBridge.shared.notifyPipActiveChanged(active: false)
            IosPipLyricsBridge.shared.notifyError(
                message: "无法开启画中画：\(error.localizedDescription)"
            )
        }
    }

    func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        restoreUserInterfaceForPictureInPictureStopWithCompletionHandler completionHandler: @escaping (Bool) -> Void
    ) {
        completionHandler(true)
    }

    // MARK: - AVPictureInPictureSampleBufferPlaybackDelegate

    func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        setPlaying playing: Bool
    ) {
        runOnMain {
            IosPipLyricsBridge.shared.dispatchSetPlaying(playing: playing)
        }
    }

    func pictureInPictureControllerTimeRangeForPlayback(
        _ pictureInPictureController: AVPictureInPictureController
    ) -> CMTimeRange {
        CMTimeRange(start: .zero, duration: CMTime(seconds: 86400, preferredTimescale: 600))
    }

    func pictureInPictureControllerIsPlaybackPaused(
        _ pictureInPictureController: AVPictureInPictureController
    ) -> Bool {
        stateLock.lock()
        let playing = cachedIsPlaying
        stateLock.unlock()
        return !playing
    }

    func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        didTransitionToRenderSize newRenderSize: CMVideoDimensions
    ) {
        runOnMain { [weak self] in
            guard let self else { return }
            let config = self.currentRenderConfig ?? .warmupDefault
            self.renderFrame(config: config, marqueeOffset: self.resolvedCurrentOffset(for: config))
        }
    }

    func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        skipByInterval skipInterval: CMTime,
        completion completionHandler: @escaping () -> Void
    ) {
        let seconds = CMTimeGetSeconds(skipInterval)
        runOnMain {
            if seconds >= 0 {
                IosPipLyricsBridge.shared.dispatchSkipNext()
            } else {
                IosPipLyricsBridge.shared.dispatchSkipPrevious()
            }
            completionHandler()
        }
    }

    // MARK: - Pending Start & Audio Session Protection

    private func handlePipPossibleChanged(_ isPossible: Bool) {
        guard pendingStartRequest, isPossible else { return }
        guard let controller = pipController else { return }
        cancelPendingStart()
        if !controller.isPictureInPictureActive {
            ensureAudioSessionForPipIfNeeded()
            renderCurrentFrame(marqueeOffset: 0)
            IosPipLyricsBridge.shared.notifyError(message: nil)
            controller.startPictureInPicture()
        }
    }

    private func schedulePendingStartRetry(timeoutSeconds: TimeInterval) {
        cancelPendingStart()
        pendingStartRequest = true

        let workItem = DispatchWorkItem { [weak self] in
            guard let self, self.pendingStartRequest else { return }
            self.pendingStartRequest = false
            self.pendingStartTimeoutWorkItem = nil

            guard let controller = self.pipController else {
                IosPipLyricsBridge.shared.notifyError(message: "画中画控制器不可用")
                return
            }

            if controller.isPictureInPictureActive {
                IosPipLyricsBridge.shared.notifyError(message: nil)
                IosPipLyricsBridge.shared.notifyPipActiveChanged(active: true)
                return
            }

            if controller.isPictureInPicturePossible {
                self.ensureAudioSessionForPipIfNeeded()
                self.renderCurrentFrame(marqueeOffset: 0)
                IosPipLyricsBridge.shared.notifyError(message: nil)
                controller.startPictureInPicture()
            } else {
                IosPipLyricsBridge.shared.notifyError(
                    message: "画中画暂未就绪，请保持页面在前台或开始播放音乐后再试"
                )
            }
        }

        pendingStartTimeoutWorkItem = workItem
        DispatchQueue.main.asyncAfter(deadline: .now() + timeoutSeconds, execute: workItem)
    }

    private func cancelPendingStart() {
        pendingStartRequest = false
        pendingStartTimeoutWorkItem?.cancel()
        pendingStartTimeoutWorkItem = nil
    }

    private func ensureAudioSessionForPipIfNeeded() {
        let session = AVAudioSession.sharedInstance()
        if session.category != .playback {
            do {
                try session.setCategory(.playback, mode: .default, options: [])
                try session.setActive(true)
            } catch {
                // Keep existing audio session undisturbed if activation fails.
            }
        }
    }

    // MARK: - Marquee Timer

    private func refreshMarqueeTimerState() {
        guard isPipActive,
              let config = currentRenderConfig,
              config.isPlaying,
              config.marqueeEnabled,
              measurePrimaryOverflow(for: config) > CanvasMetrics.marqueeMinOverflowPx else {
            stopMarqueeTimer()
            return
        }

        if marqueeTimer != nil {
            return
        }

        let timer = DispatchSource.makeTimerSource(queue: .main)
        timer.schedule(
            deadline: .now() + .milliseconds(CanvasMetrics.marqueeFpsIntervalMs),
            repeating: .milliseconds(CanvasMetrics.marqueeFpsIntervalMs),
            leeway: .milliseconds(10)
        )
        timer.setEventHandler { [weak self] in
            self?.onMarqueeTick()
        }
        marqueeTimer = timer
        timer.resume()
    }

    private func stopMarqueeTimer() {
        guard let timer = marqueeTimer else { return }
        timer.setEventHandler {}
        timer.cancel()
        marqueeTimer = nil
    }

    private func onMarqueeTick() {
        guard isPipActive,
              let config = currentRenderConfig,
              config.isPlaying,
              config.marqueeEnabled else {
            stopMarqueeTimer()
            return
        }

        let overflow = measurePrimaryOverflow(for: config)
        guard overflow > CanvasMetrics.marqueeMinOverflowPx else {
            stopMarqueeTimer()
            return
        }

        let offset = computeMarqueeOffset(overflow: overflow, speed: config.marqueeSpeed)
        if abs(offset - lastRenderedMarqueeOffset) >= 0.35 {
            renderFrame(config: config, marqueeOffset: offset)
        }
    }

    private func resolvedCurrentOffset(for config: RenderConfig) -> CGFloat {
        guard isPipActive, config.isPlaying, config.marqueeEnabled else {
            return 0
        }
        let overflow = measurePrimaryOverflow(for: config)
        guard overflow > CanvasMetrics.marqueeMinOverflowPx else {
            return 0
        }
        return computeMarqueeOffset(overflow: overflow, speed: config.marqueeSpeed)
    }

    private func computeMarqueeOffset(overflow: CGFloat, speed: String) -> CGFloat {
        let pxPerSecond: Double
        switch speed {
        case "slow":
            pxPerSecond = 45.0
        case "fast":
            pxPerSecond = 115.0
        default:
            pxPerSecond = 78.0
        }

        let scrollDuration = Double(overflow) / pxPerSecond
        let cycleDuration = CanvasMetrics.marqueeStartPauseSec
            + scrollDuration
            + CanvasMetrics.marqueeEndPauseSec
        guard cycleDuration > 0 else { return 0 }

        let elapsed = max(0, monotonicSeconds() - marqueeCycleStartTime)
        let phase = elapsed.truncatingRemainder(dividingBy: cycleDuration)

        if phase < CanvasMetrics.marqueeStartPauseSec {
            return 0
        }
        let scrollPhase = phase - CanvasMetrics.marqueeStartPauseSec
        if scrollPhase < scrollDuration {
            return min(overflow, CGFloat(scrollPhase * pxPerSecond))
        }
        return overflow
    }

    // MARK: - CoreGraphics Rendering & Sample Buffer Enqueue

    private func renderCurrentFrame(marqueeOffset: CGFloat) {
        let config = currentRenderConfig ?? .warmupDefault
        renderFrame(config: config, marqueeOffset: marqueeOffset)
    }

    private func renderFrame(config: RenderConfig, marqueeOffset: CGFloat) {
        guard let displayLayer = hostView?.displayLayer else { return }

        let width = CanvasMetrics.width
        let height = config.doubleLine ? CanvasMetrics.doubleLineHeight : CanvasMetrics.singleLineHeight
        let targetSize = CGSize(width: width, height: height)

        guard let sampleBuffer = createRenderedSampleBuffer(
            config: config,
            width: width,
            height: height,
            marqueeOffset: marqueeOffset
        ) else {
            return
        }

        if #available(iOS 17.0, *) {
            let renderer = displayLayer.sampleBufferRenderer
            if renderer.status == .failed || lastCanvasSize != targetSize {
                renderer.flush()
                lastCanvasSize = targetSize
            }
            renderer.enqueue(sampleBuffer)
        } else {
            if displayLayer.status == .failed || lastCanvasSize != targetSize {
                displayLayer.flush()
                lastCanvasSize = targetSize
            }
            displayLayer.enqueue(sampleBuffer)
        }

        lastRenderedMarqueeOffset = marqueeOffset
        hasRenderedInitialFrame = true
    }

    private func createRenderedSampleBuffer(
        config: RenderConfig,
        width: Int,
        height: Int,
        marqueeOffset: CGFloat
    ) -> CMSampleBuffer? {
        let pixelBufferAttributes: [CFString: Any] = [
            kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary,
            kCVPixelBufferCGImageCompatibilityKey: true,
            kCVPixelBufferCGBitmapContextCompatibilityKey: true
        ]

        var pixelBufferOut: CVPixelBuffer?
        let createStatus = CVPixelBufferCreate(
            kCFAllocatorDefault,
            width,
            height,
            kCVPixelFormatType_32BGRA,
            pixelBufferAttributes as CFDictionary,
            &pixelBufferOut
        )
        guard createStatus == kCVReturnSuccess, let pixelBuffer = pixelBufferOut else {
            return nil
        }

        CVPixelBufferLockBaseAddress(pixelBuffer, [])
        defer { CVPixelBufferUnlockBaseAddress(pixelBuffer, []) }

        guard let baseAddress = CVPixelBufferGetBaseAddress(pixelBuffer) else {
            return nil
        }

        let bytesPerRow = CVPixelBufferGetBytesPerRow(pixelBuffer)
        let colorSpace = CGColorSpaceCreateDeviceRGB()
        let bitmapInfo = CGImageAlphaInfo.premultipliedFirst.rawValue
            | CGBitmapInfo.byteOrder32Little.rawValue

        guard let context = CGContext(
            data: baseAddress,
            width: width,
            height: height,
            bitsPerComponent: 8,
            bytesPerRow: bytesPerRow,
            space: colorSpace,
            bitmapInfo: bitmapInfo
        ) else {
            return nil
        }

        drawFrameContents(
            in: context,
            colorSpace: colorSpace,
            width: width,
            height: height,
            config: config,
            marqueeOffset: marqueeOffset
        )

        var formatDescriptionOut: CMVideoFormatDescription?
        let formatStatus = CMVideoFormatDescriptionCreateForImageBuffer(
            allocator: kCFAllocatorDefault,
            imageBuffer: pixelBuffer,
            formatDescriptionOut: &formatDescriptionOut
        )
        guard formatStatus == noErr, let formatDescription = formatDescriptionOut else {
            return nil
        }

        var timingInfo = CMSampleTimingInfo(
            duration: .invalid,
            presentationTimeStamp: CMClockGetTime(CMClockGetHostTimeClock()),
            decodeTimeStamp: .invalid
        )

        var sampleBufferOut: CMSampleBuffer?
        let sampleStatus = CMSampleBufferCreateForImageBuffer(
            allocator: kCFAllocatorDefault,
            imageBuffer: pixelBuffer,
            dataReady: true,
            makeDataReadyCallback: nil,
            refcon: nil,
            formatDescription: formatDescription,
            sampleTiming: &timingInfo,
            sampleBufferOut: &sampleBufferOut
        )
        guard sampleStatus == noErr, let sampleBuffer = sampleBufferOut else {
            return nil
        }

        if let attachments = CMSampleBufferGetSampleAttachmentsArray(sampleBuffer, createIfNecessary: true),
           CFArrayGetCount(attachments) > 0,
           let rawDict = CFArrayGetValueAtIndex(attachments, 0) {
            let dict = Unmanaged<CFMutableDictionary>.fromOpaque(rawDict).takeUnretainedValue()
            CFDictionarySetValue(
                dict,
                Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(),
                Unmanaged.passUnretained(kCFBooleanTrue).toOpaque()
            )
        }

        return sampleBuffer
    }

    private func drawFrameContents(
        in context: CGContext,
        colorSpace: CGColorSpace,
        width: Int,
        height: Int,
        config: RenderConfig,
        marqueeOffset: CGFloat
    ) {
        let bounds = CGRect(x: 0, y: 0, width: CGFloat(width), height: CGFloat(height))
        context.clear(bounds)

        context.saveGState()
        // Flip CoreGraphics coordinates to top-left origin for UIKit text rendering.
        context.translateBy(x: 0, y: CGFloat(height))
        context.scaleBy(x: 1, y: -1)

        UIGraphicsPushContext(context)
        defer {
            UIGraphicsPopContext()
            context.restoreGState()
        }

        drawBackground(in: context, colorSpace: colorSpace, bounds: bounds, config: config)
        drawLyrics(in: context, colorSpace: colorSpace, bounds: bounds, config: config, marqueeOffset: marqueeOffset)
    }

    private func drawBackground(
        in context: CGContext,
        colorSpace: CGColorSpace,
        bounds: CGRect,
        config: RenderConfig
    ) {
        let alpha = CGFloat(min(max(config.bgAlpha, 0.35), 1.0))

        let topColor: UIColor
        let bottomColor: UIColor
        let sheenColor: UIColor
        let borderColor: UIColor

        switch config.bgStyle {
        case "light":
            topColor = UIColor(red: 0.975, green: 0.982, blue: 0.996, alpha: alpha)
            bottomColor = UIColor(red: 0.906, green: 0.928, blue: 0.962, alpha: alpha)
            sheenColor = UIColor(white: 1.0, alpha: 0.55 * alpha)
            borderColor = UIColor(red: 0.08, green: 0.10, blue: 0.16, alpha: 0.14 * alpha)
        case "translucent":
            let mistAlpha = min(1.0, alpha * 0.86)
            topColor = UIColor(red: 0.20, green: 0.23, blue: 0.29, alpha: mistAlpha)
            bottomColor = UIColor(red: 0.12, green: 0.14, blue: 0.19, alpha: min(1.0, alpha * 0.92))
            sheenColor = UIColor(white: 1.0, alpha: 0.16 * alpha)
            borderColor = UIColor(white: 1.0, alpha: 0.24 * alpha)
        default: // "dark"
            topColor = UIColor(red: 0.086, green: 0.096, blue: 0.136, alpha: alpha)
            bottomColor = UIColor(red: 0.038, green: 0.044, blue: 0.068, alpha: alpha)
            sheenColor = UIColor(white: 1.0, alpha: 0.08 * alpha)
            borderColor = UIColor(white: 1.0, alpha: 0.16 * alpha)
        }

        if let bgGradient = CGGradient(
            colorsSpace: colorSpace,
            colors: [topColor.cgColor, bottomColor.cgColor] as CFArray,
            locations: [0.0, 1.0]
        ) {
            context.drawLinearGradient(
                bgGradient,
                start: CGPoint(x: 0, y: bounds.minY),
                end: CGPoint(x: 0, y: bounds.maxY),
                options: []
            )
        }

        if let sheenGradient = CGGradient(
            colorsSpace: colorSpace,
            colors: [sheenColor.cgColor, UIColor.clear.cgColor] as CFArray,
            locations: [0.0, 0.55]
        ) {
            context.drawLinearGradient(
                sheenGradient,
                start: CGPoint(x: 0, y: bounds.minY),
                end: CGPoint(x: 0, y: bounds.maxY),
                options: []
            )
        }

        let borderRect = bounds.insetBy(dx: 3, dy: 3)
        let borderPath = UIBezierPath(roundedRect: borderRect, cornerRadius: CanvasMetrics.cornerRadius)
        borderColor.setStroke()
        borderPath.lineWidth = 2.0
        borderPath.stroke()
    }

    private func drawLyrics(
        in context: CGContext,
        colorSpace: CGColorSpace,
        bounds: CGRect,
        config: RenderConfig,
        marqueeOffset: CGFloat
    ) {
        let horizontalPadding = CanvasMetrics.horizontalPadding
        let contentWidth = bounds.width - horizontalPadding * 2
        let primaryFont = primaryFont(for: config)
        let alignment = nsTextAlignment(from: config.textAlign)

        let rawColor = parseHexColor(config.textColorHex, fallback: .white)
        let palette = resolvedTextPalette(rawColor: rawColor, bgStyle: config.bgStyle, strokeEnabled: config.strokeEnabled)

        let primaryMeasure = (config.primaryText as NSString).size(withAttributes: [.font: primaryFont])
        let primaryLineHeight = ceil(max(primaryFont.lineHeight, primaryMeasure.height))
        let extraStrokeWidth: CGFloat = palette.drawStroke ? 8.0 : 0.0
        let primaryOverflow = max(0, primaryMeasure.width + extraStrokeWidth - contentWidth)

        let trimmedSecondary = config.secondaryText.trimmingCharacters(in: .whitespacesAndNewlines)
        let showSecondary = config.doubleLine && !trimmedSecondary.isEmpty
        let secondaryFont = secondaryFont(for: config)
        let secondaryLineHeight = ceil(secondaryFont.lineHeight)
        let lineSpacing: CGFloat = showSecondary ? 14.0 : 0.0

        let totalHeight = primaryLineHeight + (showSecondary ? (lineSpacing + secondaryLineHeight) : 0.0)
        let primaryOriginY = round((bounds.height - totalHeight) / 2.0)

        let shouldScrollMarquee = config.marqueeEnabled && primaryOverflow > CanvasMetrics.marqueeMinOverflowPx
        let effectiveOffset = shouldScrollMarquee ? min(max(0, marqueeOffset), primaryOverflow) : 0

        let primaryClipRect = CGRect(
            x: horizontalPadding,
            y: max(0, primaryOriginY - 12),
            width: contentWidth,
            height: min(bounds.height, primaryLineHeight + 24)
        )

        context.saveGState()
        context.clip(to: primaryClipRect)

        if shouldScrollMarquee {
            context.beginTransparencyLayer(in: primaryClipRect, auxiliaryInfo: nil)

            let drawWidth = ceil(primaryMeasure.width) + extraStrokeWidth + 8
            let drawRect = CGRect(
                x: horizontalPadding - effectiveOffset,
                y: primaryOriginY,
                width: drawWidth,
                height: primaryLineHeight
            )
            drawStyledText(
                config.primaryText,
                in: drawRect,
                font: primaryFont,
                alignment: .left,
                lineBreakMode: .byClipping,
                palette: palette,
                isSecondary: false
            )

            applyEdgeFadeMask(
                in: context,
                colorSpace: colorSpace,
                rect: primaryClipRect,
                offset: effectiveOffset,
                maxOffset: primaryOverflow
            )
            context.endTransparencyLayer()
        } else {
            let drawRect = CGRect(
                x: horizontalPadding,
                y: primaryOriginY,
                width: contentWidth,
                height: primaryLineHeight
            )
            drawStyledText(
                config.primaryText,
                in: drawRect,
                font: primaryFont,
                alignment: alignment,
                lineBreakMode: .byTruncatingTail,
                palette: palette,
                isSecondary: false
            )
        }

        context.restoreGState()

        if showSecondary {
            let secondaryOriginY = primaryOriginY + primaryLineHeight + lineSpacing
            let secondaryRect = CGRect(
                x: horizontalPadding,
                y: secondaryOriginY,
                width: contentWidth,
                height: secondaryLineHeight
            )
            let secondaryPalette = TextPalette(
                fillColor: palette.fillColor.withAlphaComponent(0.86),
                innerStrokeColor: palette.innerStrokeColor.withAlphaComponent(0.70),
                outerStrokeColor: palette.outerStrokeColor.withAlphaComponent(0.50),
                shadowColor: palette.shadowColor.withAlphaComponent(0.55),
                drawStroke: palette.drawStroke
            )
            drawStyledText(
                trimmedSecondary,
                in: secondaryRect,
                font: secondaryFont,
                alignment: alignment,
                lineBreakMode: .byTruncatingTail,
                palette: secondaryPalette,
                isSecondary: true
            )
        }
    }

    private func applyEdgeFadeMask(
        in context: CGContext,
        colorSpace: CGColorSpace,
        rect: CGRect,
        offset: CGFloat,
        maxOffset: CGFloat
    ) {
        let fadeFraction = min(0.12, CanvasMetrics.edgeFadeWidthPx / max(1, rect.width))
        let leftEdgeAlpha: CGFloat = offset <= 0.5 ? 1.0 : max(0.0, 1.0 - min(1.0, offset / 12.0))
        let remaining = maxOffset - offset
        let rightEdgeAlpha: CGFloat = remaining <= 0.5 ? 1.0 : max(0.0, 1.0 - min(1.0, remaining / 12.0))

        let colors: [CGColor] = [
            UIColor(white: 1.0, alpha: leftEdgeAlpha).cgColor,
            UIColor(white: 1.0, alpha: 1.0).cgColor,
            UIColor(white: 1.0, alpha: 1.0).cgColor,
            UIColor(white: 1.0, alpha: rightEdgeAlpha).cgColor
        ]
        let locations: [CGFloat] = [0.0, fadeFraction, 1.0 - fadeFraction, 1.0]

        guard let maskGradient = CGGradient(
            colorsSpace: colorSpace,
            colors: colors as CFArray,
            locations: locations
        ) else {
            return
        }

        context.saveGState()
        context.setBlendMode(.destinationIn)
        context.drawLinearGradient(
            maskGradient,
            start: CGPoint(x: rect.minX, y: rect.midY),
            end: CGPoint(x: rect.maxX, y: rect.midY),
            options: []
        )
        context.restoreGState()
    }

    private struct TextPalette {
        let fillColor: UIColor
        let innerStrokeColor: UIColor
        let outerStrokeColor: UIColor
        let shadowColor: UIColor
        let drawStroke: Bool
    }

    private func resolvedTextPalette(
        rawColor: UIColor,
        bgStyle: String,
        strokeEnabled: Bool
    ) -> TextPalette {
        let lum = relativeLuminance(of: rawColor)

        if bgStyle == "light" && lum > 0.72 {
            if strokeEnabled {
                return TextPalette(
                    fillColor: rawColor,
                    innerStrokeColor: UIColor(red: 0.08, green: 0.10, blue: 0.15, alpha: 0.88),
                    outerStrokeColor: UIColor(red: 0.04, green: 0.05, blue: 0.08, alpha: 0.55),
                    shadowColor: UIColor(white: 0.0, alpha: 0.48),
                    drawStroke: true
                )
            }
            // Bright text on light background without stroke falls back to high-contrast charcoal.
            return TextPalette(
                fillColor: UIColor(red: 0.094, green: 0.094, blue: 0.106, alpha: 1.0),
                innerStrokeColor: .clear,
                outerStrokeColor: .clear,
                shadowColor: UIColor(white: 0.0, alpha: 0.12),
                drawStroke: false
            )
        }

        if bgStyle != "light" && lum < 0.18 {
            return TextPalette(
                fillColor: rawColor,
                innerStrokeColor: UIColor(white: 1.0, alpha: 0.78),
                outerStrokeColor: UIColor(white: 1.0, alpha: 0.36),
                shadowColor: UIColor(white: 0.0, alpha: 0.65),
                drawStroke: strokeEnabled
            )
        }

        return TextPalette(
            fillColor: rawColor,
            innerStrokeColor: UIColor(white: 0.0, alpha: 0.86),
            outerStrokeColor: UIColor(white: 0.0, alpha: 0.44),
            shadowColor: UIColor(white: 0.0, alpha: 0.62),
            drawStroke: strokeEnabled
        )
    }

    private func drawStyledText(
        _ text: String,
        in rect: CGRect,
        font: UIFont,
        alignment: NSTextAlignment,
        lineBreakMode: NSLineBreakMode,
        palette: TextPalette,
        isSecondary: Bool
    ) {
        let paragraphStyle = NSMutableParagraphStyle()
        paragraphStyle.alignment = alignment
        paragraphStyle.lineBreakMode = lineBreakMode

        if palette.drawStroke {
            let outerShadow = NSShadow()
            outerShadow.shadowColor = palette.shadowColor
            outerShadow.shadowOffset = CGSize(width: 0, height: isSecondary ? 2 : 3)
            outerShadow.shadowBlurRadius = isSecondary ? 4 : 7

            let outerAttrs: [NSAttributedString.Key: Any] = [
                .font: font,
                .paragraphStyle: paragraphStyle,
                .strokeColor: palette.outerStrokeColor,
                .strokeWidth: isSecondary ? 7.0 : 9.0,
                .shadow: outerShadow
            ]
            NSAttributedString(string: text, attributes: outerAttrs).draw(in: rect)

            let innerAttrs: [NSAttributedString.Key: Any] = [
                .font: font,
                .paragraphStyle: paragraphStyle,
                .strokeColor: palette.innerStrokeColor,
                .strokeWidth: isSecondary ? 3.5 : 4.5
            ]
            NSAttributedString(string: text, attributes: innerAttrs).draw(in: rect)
        }

        var fillAttrs: [NSAttributedString.Key: Any] = [
            .font: font,
            .paragraphStyle: paragraphStyle,
            .foregroundColor: palette.fillColor
        ]
        if !palette.drawStroke {
            let subtleShadow = NSShadow()
            subtleShadow.shadowColor = palette.shadowColor
            subtleShadow.shadowOffset = CGSize(width: 0, height: 2)
            subtleShadow.shadowBlurRadius = 4
            fillAttrs[.shadow] = subtleShadow
        }
        NSAttributedString(string: text, attributes: fillAttrs).draw(in: rect)
    }

    // MARK: - Helpers

    private func primaryFont(for config: RenderConfig) -> UIFont {
        let clampedPt = CGFloat(min(max(config.fontSizePt, 14.0), 26.0))
        let pxSize = clampedPt * 2.75
        return UIFont.systemFont(ofSize: pxSize, weight: config.bold ? .bold : .regular)
    }

    private func secondaryFont(for config: RenderConfig) -> UIFont {
        let clampedPt = CGFloat(min(max(config.fontSizePt, 14.0), 26.0))
        let pxSize = max(24.0, clampedPt * 2.75 * 0.66)
        return UIFont.systemFont(ofSize: pxSize, weight: config.bold ? .semibold : .regular)
    }

    private func measurePrimaryOverflow(for config: RenderConfig) -> CGFloat {
        guard !config.primaryText.isEmpty else { return 0 }
        let font = primaryFont(for: config)
        let measured = (config.primaryText as NSString).size(withAttributes: [.font: font])
        let contentWidth = CGFloat(CanvasMetrics.width) - CanvasMetrics.horizontalPadding * 2
        let extraStroke: CGFloat = config.strokeEnabled ? 8.0 : 0.0
        return max(0, measured.width + extraStroke - contentWidth)
    }

    private func nsTextAlignment(from align: String) -> NSTextAlignment {
        switch align {
        case "start":
            return .left
        case "end":
            return .right
        default:
            return .center
        }
    }

    private func parseHexColor(_ hex: String, fallback: UIColor) -> UIColor {
        var cleaned = hex.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        if cleaned.hasPrefix("#") {
            cleaned.removeFirst()
        }
        guard (cleaned.count == 6 || cleaned.count == 8),
              let value = UInt64(cleaned, radix: 16) else {
            return fallback
        }
        if cleaned.count == 6 {
            let r = CGFloat((value & 0xFF0000) >> 16) / 255.0
            let g = CGFloat((value & 0x00FF00) >> 8) / 255.0
            let b = CGFloat(value & 0x0000FF) / 255.0
            return UIColor(red: r, green: g, blue: b, alpha: 1.0)
        }
        let a = CGFloat((value & 0xFF000000) >> 24) / 255.0
        let r = CGFloat((value & 0x00FF0000) >> 16) / 255.0
        let g = CGFloat((value & 0x0000FF00) >> 8) / 255.0
        let b = CGFloat(value & 0x000000FF) / 255.0
        return UIColor(red: r, green: g, blue: b, alpha: a)
    }

    private func relativeLuminance(of color: UIColor) -> CGFloat {
        var r: CGFloat = 0
        var g: CGFloat = 0
        var b: CGFloat = 0
        var a: CGFloat = 0
        if color.getRed(&r, green: &g, blue: &b, alpha: &a) {
            return 0.2126 * r + 0.7152 * g + 0.0722 * b
        }
        var white: CGFloat = 0
        if color.getWhite(&white, alpha: &a) {
            return white
        }
        return 1.0
    }

    private func monotonicSeconds() -> TimeInterval {
        CMTimeGetSeconds(CMClockGetTime(CMClockGetHostTimeClock()))
    }

    private func runOnMain(_ block: @escaping () -> Void) {
        if Thread.isMainThread {
            block()
        } else {
            DispatchQueue.main.async(execute: block)
        }
    }
}
