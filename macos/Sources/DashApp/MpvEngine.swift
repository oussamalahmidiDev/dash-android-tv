import AppKit
import CMpv
import Darwin
import Foundation
import OpenGL.GL3
import SwiftUI

struct MpvTrackInfo: Equatable, Sendable {
    let id: Int
    let type: String // "audio" | "sub" | "video"
    let title: String
    let lang: String
    let codec: String
    let channels: Int
    let selected: Bool
    let forced: Bool
}

final class MpvEngine: @unchecked Sendable {
    private let stateLock = NSLock()
    private var mpv: OpaquePointer?
    private var renderContext: OpaquePointer?
    private var renderContextCreating = false
    private var renderActive = false
    private var renderScheduled = false
    private var pausedForTransition = false
    private var persistentView: MpvOpenGLView?
    private weak var currentHostView: MpvVideoHostView?
    private var attachedGLContext: NSOpenGLContext?
    private var pendingLoad: (target: String, headers: [String: String], startSeconds: Double, forceLive: Bool)?

    private let eventQueue = DispatchQueue(label: "tv.afterglow.mpv.events", qos: .userInitiated)
    private let renderQueue = DispatchQueue(label: "tv.afterglow.mpv.render", qos: .userInteractive)
    private var shuttingDown = false

    // Callbacks (always delivered on MainActor)
    var onTimeUpdate: (@MainActor (Double) -> Void)?
    var onDurationUpdate: (@MainActor (Double) -> Void)?
    var onCacheTimeUpdate: (@MainActor (Double) -> Void)?
    var onPauseChanged: (@MainActor (Bool) -> Void)?
    var onBufferingChanged: (@MainActor (Bool) -> Void)?
    var onTracksChanged: (@MainActor ([MpvTrackInfo]) -> Void)?
    var onFileLoaded: (@MainActor () -> Void)?
    var onEndFile: (@MainActor (Int32, String?) -> Void)?

    init() {
        setupMpv()
    }

    private func setupMpv() {
        // C locale required by libmpv before mpv_create
        setlocale(LC_NUMERIC, "C")
        guard let handle = mpv_create() else { return }

        setOption(handle, "vo", "libmpv")
        // Use videotoolbox-copy so HEVC/10-bit/AV1 frames decode via Apple Silicon VideoToolbox
        // and upload cleanly to OpenGL without zero-copy black-frame glitches on macOS.
        setOption(handle, "hwdec", "videotoolbox-copy")
        setOption(handle, "keep-open", "yes")
        setOption(handle, "idle", "yes")
        setOption(handle, "ytdl", "no")
        setOption(handle, "osd-level", "0")
        setOption(handle, "input-default-bindings", "no")
        setOption(handle, "input-vo-keyboard", "no")
        setOption(handle, "cache", "yes")
        setOption(handle, "cache-on-disk", "yes")
        if let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first {
            let mediaCacheDir = caches.appendingPathComponent("DASH-MediaCache", isDirectory: true)
            try? FileManager.default.createDirectory(at: mediaCacheDir, withIntermediateDirectories: true)
            setOption(handle, "demuxer-cache-dir", mediaCacheDir.path)
        }
        setOption(handle, "cache-pause-wait", "1")
        setOption(handle, "demuxer-readahead-secs", "15")
        setOption(handle, "demuxer-max-bytes", "256MiB")
        setOption(handle, "demuxer-max-back-bytes", "128MiB")
        setOption(handle, "demuxer-lavf-probesize", "1048576")
        setOption(handle, "demuxer-lavf-analyzeduration", "1.5")
        setOption(handle, "network-timeout", "30")
        setOption(handle, "tls-verify", "no")
        setOption(handle, "sub-auto", "no")
        setOption(handle, "audio-client-name", "DASH")

        guard mpv_initialize(handle) >= 0 else {
            mpv_destroy(handle)
            return
        }

        mpv_observe_property(handle, 1, "time-pos", MPV_FORMAT_DOUBLE)
        mpv_observe_property(handle, 2, "duration", MPV_FORMAT_DOUBLE)
        mpv_observe_property(handle, 3, "demuxer-cache-time", MPV_FORMAT_DOUBLE)
        mpv_observe_property(handle, 4, "pause", MPV_FORMAT_FLAG)
        mpv_observe_property(handle, 5, "paused-for-cache", MPV_FORMAT_FLAG)
        mpv_observe_property(handle, 6, "track-list", MPV_FORMAT_NODE)

        stateLock.lock()
        self.mpv = handle
        stateLock.unlock()

        startEventLoop()
    }

    private func setOption(_ handle: OpaquePointer, _ name: String, _ value: String) {
        _ = mpv_set_option_string(handle, name, value)
    }

    func setPropertyString(_ name: String, _ value: String) {
        stateLock.lock()
        let handle = mpv
        stateLock.unlock()
        guard let handle else { return }
        _ = mpv_set_property_string(handle, name, value)
    }

    func setPropertyDouble(_ name: String, _ value: Double) {
        stateLock.lock()
        let handle = mpv
        stateLock.unlock()
        guard let handle else { return }
        var v = value
        _ = mpv_set_property(handle, name, MPV_FORMAT_DOUBLE, &v)
    }

    func setPropertyFlag(_ name: String, _ value: Bool) {
        stateLock.lock()
        let handle = mpv
        stateLock.unlock()
        guard let handle else { return }
        var v: Int32 = value ? 1 : 0
        _ = mpv_set_property(handle, name, MPV_FORMAT_FLAG, &v)
    }

    func command(_ args: [String]) {
        stateLock.lock()
        let handle = mpv
        stateLock.unlock()
        guard let handle else { return }
        var cStrings: [UnsafeMutablePointer<CChar>?] = args.map { strdup($0) }
        cStrings.append(nil)
        defer {
            for ptr in cStrings where ptr != nil { free(ptr) }
        }
        cStrings.withUnsafeMutableBufferPointer { buf in
            let constPtr = UnsafeMutableRawPointer(buf.baseAddress)?.assumingMemoryBound(to: UnsafePointer<CChar>?.self)
            _ = mpv_command_async(handle, 0, constPtr)
        }
    }

    func loadURL(_ url: URL, headers: [String: String] = [:], startSeconds: Double = 0, forceLive: Bool = false) {
        let target = url.isFileURL ? url.path : url.absoluteString
        stateLock.lock()
        let isReadyToRender = renderActive && renderContext != nil
        if !isReadyToRender {
            pendingLoad = (target, headers, startSeconds, forceLive)
            stateLock.unlock()
            return
        }
        pendingLoad = nil
        stateLock.unlock()
        executeLoad(target: target, headers: headers, startSeconds: startSeconds, forceLive: forceLive)
    }

    private func executeLoad(target: String, headers: [String: String], startSeconds: Double, forceLive: Bool) {
        let isLocalFile = target.hasPrefix("/")
        if isLocalFile {
            // Local downloaded files read directly from disk — disable network/disk cache pauses so playback & seeking are instant.
            setPropertyString("cache", "no")
            setPropertyString("cache-on-disk", "no")
            setPropertyString("http-header-fields", "")
        } else {
            setPropertyString("cache", "yes")
            setPropertyString("cache-on-disk", "yes")
            if !headers.isEmpty {
                let formatted = headers.map { "\($0.key): \($0.value)" }.joined(separator: ",")
                setPropertyString("http-header-fields", formatted)
            } else {
                setPropertyString("http-header-fields", "")
            }

            if let ua = headers.first(where: { $0.key.caseInsensitiveCompare("User-Agent") == .orderedSame })?.value {
                setPropertyString("user-agent", ua)
            } else {
                setPropertyString("user-agent", "DASH-macOS/3.0")
            }
        }

        setPropertyString("start", (!forceLive && startSeconds > 1.0) ? String(format: "%.2f", startSeconds) : "none")
        setPropertyFlag("pause", false)
        command(["loadfile", target, "replace"])
    }

    func stopPlayback() {
        stateLock.lock()
        pendingLoad = nil
        stateLock.unlock()
        command(["stop"])
    }

    // MARK: - Persistent OpenGL View Mounting (Seamless Full Player <-> PiP Handoff)

    @MainActor
    func mount(into host: MpvVideoHostView, onDoubleClick: (() -> Void)?) {
        let glView: MpvOpenGLView
        if let existing = persistentView {
            glView = existing
        } else {
            glView = MpvOpenGLView()
            glView.engine = self
            persistentView = glView
        }

        glView.onDoubleClick = onDoubleClick
        currentHostView = host

        // Pause rendering briefly while moving the OpenGL view between windows/hosts.
        stateLock.lock()
        renderActive = false
        pausedForTransition = false
        stateLock.unlock()

        if glView.superview !== host {
            glView.removeFromSuperview()
            glView.frame = host.bounds
            glView.autoresizingMask = [.width, .height]
            host.addSubview(glView)
        } else {
            glView.frame = host.bounds
        }

        glView.rebindOpenGLSurface(force: true)

        guard let glCtx = glView.openGLContext else { return }

        stateLock.lock()
        attachedGLContext = glCtx
        let hasRC = (renderContext != nil)
        let creating = renderContextCreating
        var queuedLoad: (target: String, headers: [String: String], startSeconds: Double, forceLive: Bool)?
        if hasRC {
            renderActive = true
            renderScheduled = false
            queuedLoad = pendingLoad
            pendingLoad = nil
        } else if !creating {
            renderContextCreating = true
        }
        stateLock.unlock()

        if hasRC {
            if let queuedLoad {
                executeLoad(
                    target: queuedLoad.target,
                    headers: queuedLoad.headers,
                    startSeconds: queuedLoad.startSeconds,
                    forceLive: queuedLoad.forceLive
                )
            }
            scheduleFrameRender()
            // Also re-sync once layout settles in the new window (handles PiP/Fullscreen frame sizing)
            DispatchQueue.main.async { [weak self, weak glView, weak host] in
                guard let self, let glView, let host, self.currentHostView === host else { return }
                glView.frame = host.bounds
                glView.rebindOpenGLSurface(force: true)
                self.scheduleFrameRender()
            }
        } else if !creating {
            createRenderContextOnce(for: glView, glCtx: glCtx)
        }
    }

    @MainActor
    func unmount(from host: MpvVideoHostView) {
        guard currentHostView === host else { return }
        currentHostView = nil

        stateLock.lock()
        renderActive = false
        stateLock.unlock()

        // Remove from the departing host WITHOUT freeing mpv_render_context,
        // so reparenting into PiP or back into Full Player resumes video immediately!
        if let glView = persistentView, glView.superview === host {
            glView.onDoubleClick = nil
            glView.removeFromSuperview()
        }
    }

    private func createRenderContextOnce(for view: MpvOpenGLView, glCtx: NSOpenGLContext) {
        renderQueue.async { [weak self, weak view] in
            guard let self, let view else { return }
            self.stateLock.lock()
            let handle = self.mpv
            let stopped = self.shuttingDown
            self.stateLock.unlock()
            guard !stopped, let handle else {
                self.stateLock.lock()
                self.renderContextCreating = false
                self.stateLock.unlock()
                return
            }

            if let cgl = glCtx.cglContextObj {
                CGLLockContext(cgl)
            }
            defer {
                if let cgl = glCtx.cglContextObj {
                    CGLUnlockContext(cgl)
                }
            }
            glCtx.makeCurrentContext()
            let glLib = dlopen("/System/Library/Frameworks/OpenGL.framework/OpenGL", RTLD_LAZY | RTLD_LOCAL)

            var glInitParams = mpv_opengl_init_params(
                get_proc_address: { ctx, name in
                    guard let name else { return nil }
                    if let lib = ctx {
                        return dlsym(lib, name)
                    }
                    return dlsym(UnsafeMutableRawPointer(bitPattern: -2), name)
                },
                get_proc_address_ctx: glLib
            )

            let apiType = strdup(MPV_RENDER_API_TYPE_OPENGL)
            defer { free(apiType) }

            var rc: OpaquePointer?
            let status: Int32 = withUnsafeMutablePointer(to: &glInitParams) { initPtr in
                var params: [mpv_render_param] = [
                    mpv_render_param(type: MPV_RENDER_PARAM_API_TYPE, data: UnsafeMutableRawPointer(apiType)),
                    mpv_render_param(type: MPV_RENDER_PARAM_OPENGL_INIT_PARAMS, data: UnsafeMutableRawPointer(initPtr)),
                    mpv_render_param(type: MPV_RENDER_PARAM_INVALID, data: nil)
                ]
                return params.withUnsafeMutableBufferPointer { buf in
                    mpv_render_context_create(&rc, handle, buf.baseAddress)
                }
            }

            guard status >= 0, let createdRC = rc else {
                self.stateLock.lock()
                self.renderContextCreating = false
                self.stateLock.unlock()
                return
            }

            self.stateLock.lock()
            self.renderContext = createdRC
            self.renderContextCreating = false
            self.attachedGLContext = glCtx
            self.renderActive = true
            self.renderScheduled = false
            let queued = self.pendingLoad
            self.pendingLoad = nil
            self.stateLock.unlock()

            let selfPtr = Unmanaged.passUnretained(self).toOpaque()
            mpv_render_context_set_update_callback(createdRC, { ctx in
                guard let ctx else { return }
                let engine = Unmanaged<MpvEngine>.fromOpaque(ctx).takeUnretainedValue()
                engine.scheduleFrameRender()
            }, selfPtr)

            if let queued {
                self.executeLoad(
                    target: queued.target,
                    headers: queued.headers,
                    startSeconds: queued.startSeconds,
                    forceLive: queued.forceLive
                )
            }
            DispatchQueue.main.async { [weak self, weak view] in
                view?.rebindOpenGLSurface(force: true)
                self?.scheduleFrameRender()
            }
        }
    }

    func setPausedForWindowTransition(_ paused: Bool) {
        stateLock.lock()
        pausedForTransition = paused
        stateLock.unlock()
        if !paused {
            scheduleFrameRender()
        }
    }

    private func detachLocked() {
        stateLock.lock()
        renderActive = false
        let rc = renderContext
        let glCtx = attachedGLContext
        renderContext = nil
        attachedGLContext = nil
        stateLock.unlock()

        if let rc {
            mpv_render_context_set_update_callback(rc, nil, nil)
            if let glCtx {
                if let cgl = glCtx.cglContextObj {
                    CGLLockContext(cgl)
                }
                glCtx.makeCurrentContext()
                mpv_render_context_free(rc)
                if let cgl = glCtx.cglContextObj {
                    CGLUnlockContext(cgl)
                }
            } else {
                mpv_render_context_free(rc)
            }
        }
    }

    func scheduleFrameRender() {
        stateLock.lock()
        guard renderActive, !pausedForTransition, !renderScheduled else {
            stateLock.unlock()
            return
        }
        renderScheduled = true
        stateLock.unlock()

        renderQueue.async { [weak self] in
            self?.renderFrameLocked()
        }
    }

    private func renderFrameLocked() {
        stateLock.lock()
        renderScheduled = false
        let active = renderActive && !pausedForTransition
        let rc = renderContext
        let view = persistentView
        let glCtx = attachedGLContext
        stateLock.unlock()
        guard active, let rc, let view, let glCtx, let cglCtx = glCtx.cglContextObj else { return }

        let size = view.backingPixelSize
        guard size.width > 0, size.height > 0 else { return }

        CGLLockContext(cglCtx)
        defer { CGLUnlockContext(cglCtx) }
        glCtx.makeCurrentContext()
        _ = mpv_render_context_update(rc)

        var fbo = mpv_opengl_fbo(
            fbo: 0,
            w: Int32(size.width),
            h: Int32(size.height),
            internal_format: 0
        )
        var flipY: Int32 = 1
        // Never sleep inside CGLLockContext waiting for target presentation time —
        // blocking here stalls AppKit's Main Thread during fullscreen/resize transitions.
        var blockForTargetTime: Int32 = 0
        withUnsafeMutablePointer(to: &fbo) { fboPtr in
            withUnsafeMutablePointer(to: &flipY) { flipPtr in
                withUnsafeMutablePointer(to: &blockForTargetTime) { blockPtr in
                    var params: [mpv_render_param] = [
                        mpv_render_param(type: MPV_RENDER_PARAM_OPENGL_FBO, data: UnsafeMutableRawPointer(fboPtr)),
                        mpv_render_param(type: MPV_RENDER_PARAM_FLIP_Y, data: UnsafeMutableRawPointer(flipPtr)),
                        mpv_render_param(type: MPV_RENDER_PARAM_BLOCK_FOR_TARGET_TIME, data: UnsafeMutableRawPointer(blockPtr)),
                        mpv_render_param(type: MPV_RENDER_PARAM_INVALID, data: nil)
                    ]
                    _ = params.withUnsafeMutableBufferPointer { buf in
                        mpv_render_context_render(rc, buf.baseAddress)
                    }
                }
            }
        }
        CGLFlushDrawable(cglCtx)
    }

    // MARK: - Event Loop

    private func startEventLoop() {
        eventQueue.async { [weak self] in
            while let self {
                self.stateLock.lock()
                let stop = self.shuttingDown
                let handle = self.mpv
                self.stateLock.unlock()
                if stop || handle == nil { break }

                guard let eventPtr = mpv_wait_event(handle, 0.25) else { continue }
                let event = eventPtr.pointee
                switch event.event_id {
                case MPV_EVENT_SHUTDOWN:
                    return
                case MPV_EVENT_FILE_LOADED:
                    Task { @MainActor [weak self] in
                        self?.onFileLoaded?()
                    }
                case MPV_EVENT_END_FILE:
                    var reason: Int32 = 0
                    var errText: String? = nil
                    if let dataPtr = event.data?.assumingMemoryBound(to: mpv_event_end_file.self) {
                        reason = Int32(dataPtr.pointee.reason.rawValue)
                        if dataPtr.pointee.error < 0, let cStr = mpv_error_string(dataPtr.pointee.error) {
                            errText = String(cString: cStr)
                        }
                    }
                    let finalReason = reason
                    let finalErrText = errText
                    Task { @MainActor [weak self] in
                        self?.onEndFile?(finalReason, finalErrText)
                    }
                case MPV_EVENT_PROPERTY_CHANGE:
                    guard let propPtr = event.data?.assumingMemoryBound(to: mpv_event_property.self) else { break }
                    let prop = propPtr.pointee
                    let name = String(cString: prop.name)
                    self.handlePropertyEvent(name: name, prop: prop)
                default:
                    break
                }
            }
        }
    }

    private func handlePropertyEvent(name: String, prop: mpv_event_property) {
        switch name {
        case "time-pos":
            if prop.format == MPV_FORMAT_DOUBLE, let ptr = prop.data?.assumingMemoryBound(to: Double.self) {
                let value = ptr.pointee
                Task { @MainActor [weak self] in self?.onTimeUpdate?(value) }
            }
        case "duration":
            if prop.format == MPV_FORMAT_DOUBLE, let ptr = prop.data?.assumingMemoryBound(to: Double.self) {
                let value = ptr.pointee
                Task { @MainActor [weak self] in self?.onDurationUpdate?(value) }
            }
        case "demuxer-cache-time":
            if prop.format == MPV_FORMAT_DOUBLE, let ptr = prop.data?.assumingMemoryBound(to: Double.self) {
                let value = ptr.pointee
                Task { @MainActor [weak self] in self?.onCacheTimeUpdate?(value) }
            }
        case "pause":
            if prop.format == MPV_FORMAT_FLAG, let ptr = prop.data?.assumingMemoryBound(to: Int32.self) {
                let paused = ptr.pointee != 0
                Task { @MainActor [weak self] in self?.onPauseChanged?(paused) }
            }
        case "paused-for-cache":
            if prop.format == MPV_FORMAT_FLAG, let ptr = prop.data?.assumingMemoryBound(to: Int32.self) {
                let buffering = ptr.pointee != 0
                Task { @MainActor [weak self] in self?.onBufferingChanged?(buffering) }
            }
        case "track-list":
            if prop.format == MPV_FORMAT_NODE, let ptr = prop.data?.assumingMemoryBound(to: mpv_node.self) {
                let parsed = parseTrackList(node: ptr.pointee)
                Task { @MainActor [weak self] in self?.onTracksChanged?(parsed) }
            }
        default:
            break
        }
    }

    private func parseTrackList(node: mpv_node) -> [MpvTrackInfo] {
        guard node.format == MPV_FORMAT_NODE_ARRAY, let listPtr = node.u.list else { return [] }
        let list = listPtr.pointee
        guard let values = list.values else { return [] }
        var result: [MpvTrackInfo] = []

        for i in 0..<Int(list.num) {
            let item = values[i]
            guard item.format == MPV_FORMAT_NODE_MAP, let mapPtr = item.u.list else { continue }
            let map = mapPtr.pointee
            guard let keys = map.keys, let mapValues = map.values else { continue }

            var id = 0
            var type = ""
            var title = ""
            var lang = ""
            var codec = ""
            var channels = 0
            var selected = false
            var forced = false

            for j in 0..<Int(map.num) {
                guard let keyCStr = keys[j] else { continue }
                let key = String(cString: keyCStr)
                let v = mapValues[j]
                switch key {
                case "id":
                    if v.format == MPV_FORMAT_INT64 { id = Int(v.u.int64) }
                case "type":
                    if v.format == MPV_FORMAT_STRING, let s = v.u.string { type = String(cString: s) }
                case "title":
                    if v.format == MPV_FORMAT_STRING, let s = v.u.string { title = String(cString: s) }
                case "lang":
                    if v.format == MPV_FORMAT_STRING, let s = v.u.string { lang = String(cString: s) }
                case "codec":
                    if v.format == MPV_FORMAT_STRING, let s = v.u.string { codec = String(cString: s) }
                case "demux-channel-count":
                    if v.format == MPV_FORMAT_INT64 { channels = Int(v.u.int64) }
                case "selected":
                    if v.format == MPV_FORMAT_FLAG { selected = v.u.flag != 0 }
                case "forced":
                    if v.format == MPV_FORMAT_FLAG { forced = v.u.flag != 0 }
                default:
                    break
                }
            }

            if !type.isEmpty && id > 0 {
                result.append(MpvTrackInfo(
                    id: id,
                    type: type,
                    title: title,
                    lang: lang,
                    codec: codec,
                    channels: channels,
                    selected: selected,
                    forced: forced
                ))
            }
        }
        return result
    }

    func shutdown() {
        stateLock.lock()
        if shuttingDown {
            stateLock.unlock()
            return
        }
        shuttingDown = true
        let handle = mpv
        stateLock.unlock()

        renderQueue.sync {
            detachLocked()
        }

        if let handle {
            mpv_terminate_destroy(handle)
        }
        stateLock.lock()
        mpv = nil
        stateLock.unlock()
    }

    deinit {
        shutdown()
    }
}

// MARK: - NSOpenGLView & SwiftUI Representable

final class MpvOpenGLView: NSOpenGLView {
    weak var engine: MpvEngine?
    var onDoubleClick: (() -> Void)?
    private let sizeLock = NSLock()
    private var _backingPixelSize: CGSize = .zero
    private var windowObservers: [NSObjectProtocol] = []
    private var inFullScreenTransition = false
    private weak var lastBoundWindow: NSWindow?

    override var mouseDownCanMoveWindow: Bool {
        window is NSPanel
    }

    override func mouseDown(with event: NSEvent) {
        if event.clickCount == 2, let onDoubleClick {
            onDoubleClick()
            return
        }
        if window is NSPanel {
            window?.performDrag(with: event)
            return
        }
        super.mouseDown(with: event)
    }

    var backingPixelSize: CGSize {
        sizeLock.lock()
        defer { sizeLock.unlock() }
        return _backingPixelSize
    }

    init() {
        let attrs: [NSOpenGLPixelFormatAttribute] = [
            UInt32(NSOpenGLPFAOpenGLProfile), UInt32(NSOpenGLProfileVersion3_2Core),
            UInt32(NSOpenGLPFADoubleBuffer),
            UInt32(NSOpenGLPFAAccelerated),
            UInt32(NSOpenGLPFAColorSize), 24,
            UInt32(NSOpenGLPFAAlphaSize), 8,
            0
        ]
        let pixelFormat = NSOpenGLPixelFormat(attributes: attrs) ?? NSOpenGLPixelFormat()
        super.init(frame: .zero, pixelFormat: pixelFormat)!
        wantsBestResolutionOpenGLSurface = true
        autoresizingMask = [.width, .height]
        var swapInterval: GLint = 0
        openGLContext?.setValues(&swapInterval, for: .swapInterval)
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    func rebindOpenGLSurface(force: Bool = false) {
        let backing = convertToBacking(bounds)
        sizeLock.lock()
        let changed = _backingPixelSize != backing.size
        _backingPixelSize = backing.size
        sizeLock.unlock()

        guard changed || force else { return }
        guard !inFullScreenTransition, window != nil else { return }
        var swapInterval: GLint = 0
        openGLContext?.setValues(&swapInterval, for: .swapInterval)
        if let glCtx = openGLContext, let cgl = glCtx.cglContextObj {
            CGLLockContext(cgl)
            if lastBoundWindow !== window {
                glCtx.clearDrawable()
                glCtx.view = self
                lastBoundWindow = window
            } else if glCtx.view !== self || force {
                glCtx.view = self
            }
            glCtx.update()
            CGLUnlockContext(cgl)
        } else {
            if lastBoundWindow !== window {
                openGLContext?.clearDrawable()
                openGLContext?.view = self
                lastBoundWindow = window
            } else if openGLContext?.view !== self || force {
                openGLContext?.view = self
            }
            openGLContext?.update()
        }
    }

    private func installWindowObservers(for window: NSWindow?) {
        for obs in windowObservers {
            NotificationCenter.default.removeObserver(obs)
        }
        windowObservers.removeAll()
        guard let window else { return }

        let nc = NotificationCenter.default
        let pause: (Notification) -> Void = { [weak self] _ in
            guard let self else { return }
            self.inFullScreenTransition = true
            self.engine?.setPausedForWindowTransition(true)
        }
        let resume: (Notification) -> Void = { [weak self] _ in
            guard let self else { return }
            self.inFullScreenTransition = false
            self.rebindOpenGLSurface(force: true)
            self.engine?.setPausedForWindowTransition(false)
        }
        windowObservers.append(nc.addObserver(forName: NSWindow.willEnterFullScreenNotification, object: window, queue: .main, using: pause))
        windowObservers.append(nc.addObserver(forName: NSWindow.willExitFullScreenNotification, object: window, queue: .main, using: pause))
        windowObservers.append(nc.addObserver(forName: NSWindow.didEnterFullScreenNotification, object: window, queue: .main, using: resume))
        windowObservers.append(nc.addObserver(forName: NSWindow.didExitFullScreenNotification, object: window, queue: .main, using: resume))
    }

    override func viewDidMoveToWindow() {
        super.viewDidMoveToWindow()
        installWindowObservers(for: window)
        if window != nil {
            rebindOpenGLSurface(force: true)
            engine?.scheduleFrameRender()
        }
    }

    override func reshape() {
        super.reshape()
        rebindOpenGLSurface()
        engine?.scheduleFrameRender()
    }

    override func layout() {
        super.layout()
        rebindOpenGLSurface()
    }

    override func draw(_ dirtyRect: NSRect) {
        engine?.scheduleFrameRender()
    }

    deinit {
        for obs in windowObservers {
            NotificationCenter.default.removeObserver(obs)
        }
    }
}

final class MpvVideoHostView: NSView {
    weak var engine: MpvEngine?
    var onDoubleClick: (() -> Void)?

    override func viewDidMoveToWindow() {
        super.viewDidMoveToWindow()
        if window != nil {
            engine?.mount(into: self, onDoubleClick: onDoubleClick)
        } else {
            engine?.unmount(from: self)
        }
    }

    override func layout() {
        super.layout()
        for sub in subviews {
            sub.frame = bounds
        }
    }
}

struct MpvVideoSurface: NSViewRepresentable {
    let engine: MpvEngine
    var onDoubleClick: (() -> Void)? = nil

    func makeNSView(context: Context) -> MpvVideoHostView {
        let host = MpvVideoHostView()
        host.engine = engine
        host.onDoubleClick = onDoubleClick
        return host
    }

    func updateNSView(_ nsView: MpvVideoHostView, context: Context) {
        nsView.onDoubleClick = onDoubleClick
        if nsView.engine !== engine {
            nsView.engine?.unmount(from: nsView)
            nsView.engine = engine
            if nsView.window != nil {
                engine.mount(into: nsView, onDoubleClick: onDoubleClick)
            }
        }
    }

    static func dismantleNSView(_ nsView: MpvVideoHostView, coordinator: ()) {
        nsView.onDoubleClick = nil
        nsView.engine?.unmount(from: nsView)
    }
}
