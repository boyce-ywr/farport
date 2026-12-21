import Accelerate
import CFarportRDP
import Foundation
import WorkbenchCore

public struct RDPCertificate: Decodable, Equatable {
    public let sha256, subject, issuer: String
    public let notBefore, notAfter: TimeInterval
}

public struct RDPState: Decodable {
    public enum Phase: String, Decodable { case connecting, connected, reconnecting, failed, closed }
    public struct Failure: Decodable { public let kind, detail: String; public let code: UInt32? }
    public let state: Phase
    public let width, height, retry, delayMs, attempt: Int?
    public let nla, asksForCredentials, retryable: Bool?
    public let certificate: RDPCertificate?
    public let failure: Failure?
    private let message, messageTemplate, target: String?
    public var explanation: String {
        if let messageTemplate { return L10n.key(messageTemplate).replacingOccurrences(of: "{0}", with: target ?? "") }
        return message ?? L10n.text("远程桌面连接出错。")
    }
}

public struct RDPSize: Equatable {
    public let width, height: UInt16
    public let scale: UInt32
    public init(points: CGSize, backing: CGFloat) {
        width = UInt16(min(8192, max(200, (points.width * backing).rounded()))) & ~1
        height = UInt16(min(8192, max(200, (points.height * backing).rounded())))
        scale = UInt32(min(500, max(100, (backing * 100).rounded())))
    }
}

public enum RDPEvent {
    case state(RDPState), invalidState, frame
    case cursor([UInt8], Int, Int, Int, Int)
    case status(fps: Int, latency: Int, live: Bool, link: Int, received: Int, sent: Int)
    case rollback(Int, Int)
}

/// 画面处理开销与“输入→画面”耗时（性能验收用）。在会话线程写、主线程读，靠锁保护。
public struct RDPFrameCost: Equatable {
    /// 这段时间里交给界面的帧数、每帧拷进帧缓冲的平均与最长耗时（毫秒）。
    public var frames = 0, averageMs = 0.0, maxMs = 0.0
    /// 发出键盘或鼠标按键后到下一帧到达的耗时（毫秒），每次输入最多记一次。
    public var inputToFrameMs: [Double] = []
}

final class RDPFrameMeter: @unchecked Sendable {
    private let lock = NSLock()
    private var frames = 0, total: UInt64 = 0, longest: UInt64 = 0
    private var input: UInt64 = 0
    private var samples: [Double] = []
    func input(at time: UInt64 = DispatchTime.now().uptimeNanoseconds) { lock.withLock { if input == 0 { input = time } } }
    func frame(started: UInt64, finished: UInt64) {
        lock.withLock {
            frames += 1; total &+= finished &- started; longest = max(longest, finished &- started)
            if input != 0 {
                if samples.count < 4096 { samples.append(Double(started &- input) / 1e6) }
                input = 0
            }
        }
    }
    func take() -> RDPFrameCost {
        lock.withLock {
            defer { frames = 0; total = 0; longest = 0; samples = [] }
            return RDPFrameCost(frames: frames, averageMs: frames == 0 ? 0 : Double(total) / Double(frames) / 1e6, maxMs: Double(longest) / 1e6, inputToFrameMs: samples)
        }
    }
}

private final class RDPCallbacks: @unchecked Sendable {
    let framebuffer = RFBFramebuffer()
    let meter = RDPFrameMeter()
    let receive: @MainActor (RDPEvent) -> Void
    init(_ receive: @escaping @MainActor (RDPEvent) -> Void) { self.receive = receive }
    func post(_ event: RDPEvent) { DispatchQueue.main.async { self.receive(event) } }
    static func get(_ context: UnsafeMutableRawPointer?) -> RDPCallbacks {
        Unmanaged<RDPCallbacks>.fromOpaque(context!).takeUnretainedValue()
    }
    func callbacks() -> FarportRdpCallbacks {
        var callbacks = FarportRdpCallbacks()
        callbacks.context = Unmanaged.passUnretained(self).toOpaque()
        callbacks.on_state = { context, _, json in
            let state = json.flatMap { try? JSONDecoder().decode(RDPState.self, from: Data(bytes: $0, count: strlen($0))) }
            RDPCallbacks.get(context).post(state.map(RDPEvent.state) ?? .invalidState)
        }
        callbacks.on_frame = { context, _, full, width, height, pixels, rects, count in
            guard let pixels, let rects, width > 0, height > 0 else { return }
            let started = DispatchTime.now().uptimeNanoseconds
            let bridge = RDPCallbacks.get(context), buffer = bridge.framebuffer
            let columns = Int(width), rows = Int(height)
            let resized = buffer.width != columns || buffer.height != rows
            if resized { buffer.resize(width: columns, height: rows) }
            if resized || full {
                buffer.copyBGRX(pixels, area: CGRect(x: 0, y: 0, width: columns, height: rows))
            } else {
                for rect in UnsafeBufferPointer(start: rects, count: count) {
                    buffer.copyBGRX(pixels, area: CGRect(x: Int(rect.x), y: Int(rect.y), width: Int(rect.width), height: Int(rect.height)))
                }
            }
            bridge.meter.frame(started: started, finished: DispatchTime.now().uptimeNanoseconds)
            bridge.post(.frame)
        }
        callbacks.on_pointer = { context, kind, width, height, hotX, hotY, pixels in
            let bridge = RDPCallbacks.get(context)
            if kind == FARPORT_RDP_POINTER_HIDDEN { bridge.post(.cursor([0, 0, 0, 0], 1, 1, 0, 0)) }
            else if let pixels {
                let bytes = Array(UnsafeBufferPointer(start: pixels, count: Int(width) * Int(height) * 4))
                bridge.post(.cursor(bytes, Int(width), Int(height), Int(hotX), Int(hotY)))
            } else { bridge.post(.cursor([], 0, 0, 0, 0)) }
        }
        callbacks.on_status = { context, pointer in
            guard let status = pointer?.pointee else { return }
            RDPCallbacks.get(context).post(.status(fps: Int(status.fps), latency: Int(status.rtt_ms), live: status.rtt_live,
                                                  link: Int(status.link_kbps), received: Int(status.received_kbps), sent: Int(status.sent_kbps)))
        }
        callbacks.on_resize_rolled_back = { context, width, height in RDPCallbacks.get(context).post(.rollback(Int(width), Int(height))) }
        return callbacks
    }
}

extension RFBFramebuffer {
    func copyBGRX(_ source: UnsafePointer<UInt32>, area: CGRect) {
        guard area.width > 0, area.height > 0, area.maxX <= CGFloat(width), area.maxY <= CGFloat(height) else { return }
        withPixels { destination, stride, _ in
            let offset = Int(area.minY) * stride + Int(area.minX)
            var input = vImage_Buffer(data: UnsafeMutablePointer(mutating: source + offset), height: UInt(area.height), width: UInt(area.width), rowBytes: stride * 4)
            var output = input; output.data = UnsafeMutableRawPointer(destination + offset)
            vImageOverwriteChannelsWithScalar_ARGB8888(255, &input, &output, 1, vImage_Flags(kvImageNoFlags))
        }
        markDirty(area)
    }
}

@MainActor
public final class RDPClient {
    private let bridge: RDPCallbacks
    private let handle: OpaquePointer
    public var framebuffer: RFBFramebuffer { bridge.framebuffer }
    public init(endpoint: ScreenSharingEndpoint, username: String, domain: String, password: String, pin: String?,
                tunnel: [String], size: RDPSize, nla: Bool, receive: @escaping @MainActor (RDPEvent) -> Void) throws {
        guard farport_rdp_abi_version() == FARPORT_RDP_ABI_VERSION else { throw WorkbenchError.message(L10n.text("RDP 核心版本不匹配。")) }
        let bridge = RDPCallbacks(receive)
        self.bridge = bridge
        let values = [endpoint.host, username, domain, password, pin ?? ""] + tunnel
        guard !values.contains(where: { $0.contains("\0") }) else { throw WorkbenchError.message(L10n.text("远程桌面参数无效。")) }
        let strings = values.map { $0 as NSString }
        let session = withExtendedLifetime(strings) {
            let arguments = strings.dropFirst(5).map(\.utf8String) + [nil]
            return arguments.withUnsafeBufferPointer { words in
                var config = FarportRdpConfig()
                config.address = strings[0].utf8String; config.port = UInt16(endpoint.port)
                config.username = strings[1].utf8String; config.domain = strings[2].utf8String; config.password = strings[3].utf8String
                config.width = size.width; config.height = size.height; config.scale_percent = size.scale; config.nla = nla
                config.pinned_sha256 = pin == nil ? nil : strings[4].utf8String
                config.tunnel_argv = tunnel.isEmpty ? nil : words.baseAddress
                return farport_rdp_start(&config, bridge.callbacks())
            }
        }
        guard let session else { throw WorkbenchError.message(L10n.text("远程桌面参数无效。")) }
        handle = session
    }
    deinit {
        let address = UInt(bitPattern: handle)
        DispatchQueue.global(qos: .userInitiated).async { [bridge] in
            withExtendedLifetime(bridge) { farport_rdp_close(OpaquePointer(bitPattern: address)) }
        }
    }
    public func resize(_ size: RDPSize) { farport_rdp_resize(handle, size.width, size.height, size.scale) }
    public func pause(_ paused: Bool) { farport_rdp_set_paused(handle, paused) }
    public func reconnect() { farport_rdp_reconnect_now(handle) }
    public func releaseAll() { farport_rdp_release_all(handle) }
    public func key(_ scan: UInt16, down: Bool) {
        if down { bridge.meter.input() }
        farport_rdp_send_key(handle, UInt8(truncatingIfNeeded: scan), scan > 255, down)
    }
    public func move(x: UInt16, y: UInt16) { farport_rdp_send_mouse_move(handle, x, y) }
    public func button(_ number: UInt32, down: Bool) {
        if down { bridge.meter.input() }
        farport_rdp_send_mouse_button(handle, number, down)
    }
    /// 直接发 Unicode 字符（不经远端键盘布局和输入法）。只给验收脚本输入命令用，日常键盘仍只发扫描码。
    public func unicode(_ text: String) {
        for scalar in text.unicodeScalars {
            farport_rdp_send_unicode(handle, scalar.value, true); farport_rdp_send_unicode(handle, scalar.value, false)
        }
    }
    /// 取走上次调用以来的画面处理统计。
    public func takeFrameCost() -> RDPFrameCost { bridge.meter.take() }
    public func wheel(horizontal: Bool, delta: Int16) { farport_rdp_send_wheel(handle, horizontal, delta) }
}
