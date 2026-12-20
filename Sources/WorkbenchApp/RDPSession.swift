import AppKit
import Network
import OpenSSHBackend
import RemoteDesktop
import UniformTypeIdentifiers
import WorkbenchCore

/// 核心每秒报一次的统计（-1 表示没有）。
struct RDPStatusLine: Equatable {
    var fps = 0, latency = -1, link = -1, received = -1, sent = -1
    var live = false
}

/// 网络恢复或从睡眠中醒来时，正在等重连的桌面立刻重连，不必等满退避时间。
@MainActor
final class RDPNetworkWatch {
    static let shared = RDPNetworkWatch()
    static let restored = Notification.Name("farport.rdp.networkRestored")
    private let monitor = NWPathMonitor()
    private var satisfied = true
    private init() {
        monitor.pathUpdateHandler = { path in
            let ok = path.status == .satisfied
            DispatchQueue.main.async {
                let watch = RDPNetworkWatch.shared
                if ok && !watch.satisfied { NotificationCenter.default.post(name: Self.restored, object: nil) }
                watch.satisfied = ok
            }
        }
        monitor.start(queue: DispatchQueue(label: "local.sshworkbench.rdp-network"))
    }
}

extension RemoteDesktopSession {
    private var pins: RDPPins { RDPPins(paths: transport.paths, endpoint: endpoint) }
    var rdpAccount: String { "RDP|\(domain.utf8.count):\(domain)|\(savedUsername)" }

    func login(username: String, domain: String, password: String?, save: Bool) {
        guard phase == .rdpLogin, !username.isEmpty else { return }
        savedUsername = username; self.domain = domain; credentialError = nil; detail = ""
        if let password {
            pendingLogin = (password, save, false); startRDP(); return
        }
        phase = .connecting
        let account = rdpAccount, current = generation, identifier = host.id, target = endpoint
        Task { [weak self] in
            let stored = await Task.detached { RemoteDesktopCredentialStore.load(host: identifier, endpoint: target, username: account) }.value
            guard let self, generation == current else { return }
            guard let stored else {
                credentialError = L10n.text("钥匙串中没有这个账户的密码，请输入密码。")
                phase = .rdpLogin; return
            }
            pendingLogin = (stored, false, true); startRDP()
        }
    }

    func confirmCertificate(_ certificate: RDPCertificate) {
        guard case .certificate(let pending, _) = phase, pending == certificate else { return }
        do {
            try pins.save(.init(sha256: certificate.sha256, subject: certificate.subject, notAfter: Int(certificate.notAfter)), replacing: lastPin)
            if pendingLogin != nil { startRDP() } else { connect() }
        } catch { pendingLogin = nil; phase = .failed(error.localizedDescription) }
    }

    func observeNetworkForReconnect() {
        _ = RDPNetworkWatch.shared
        let retryNow: @Sendable (Notification) -> Void = { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self, case .retry = self.phase else { return }
                self.rdp?.reconnect()
            }
        }
        networkObservers = [
            NotificationCenter.default.addObserver(forName: RDPNetworkWatch.restored, object: nil, queue: .main, using: retryNow),
            NSWorkspace.shared.notificationCenter.addObserver(forName: NSWorkspace.didWakeNotification, object: nil, queue: .main, using: retryNow)
        ]
    }
    func stopObservingNetwork() {
        if let first = networkObservers.first { NotificationCenter.default.removeObserver(first) }
        if networkObservers.count > 1 { NSWorkspace.shared.notificationCenter.removeObserver(networkObservers[1]) }
        networkObservers = []
    }

    func continueWithoutNLA() {
        guard case .withoutNLA = phase else { return }
        nla = false; pendingLogin = ("", false, false); startRDP()
    }

    func startRDP() {
        guard let login = pendingLogin else { return }
        generation += 1
        let current = generation
        phase = .connecting; metrics = ""; detail = ""; size = .zero
        do {
            lastPin = try pins.lookup()
            var request = view.requestedSize ?? RDPSize(points: CGSize(width: 1280, height: 800), backing: 1)
            // 性能验收用：固定远端分辨率（例如 1920x1080），不随窗口。
            if let fixed = ProcessInfo.processInfo.environment["SWB_QA_RDP_SIZE"]?.split(separator: "x").compactMap({ Double($0) }), fixed.count == 2 {
                request = RDPSize(points: CGSize(width: fixed[0], height: fixed[1]), backing: 1)
            }
            lastRequest = request
            rdp = try RDPClient(endpoint: endpoint, username: savedUsername, domain: domain, password: login.password,
                                pin: lastPin, tunnel: transport.rdpTunnel(for: host, endpoint: endpoint), size: request, nla: nla) { [weak self] event in
                guard let self, current == self.generation else { return }
                self.receiveRDP(event)
            }
        } catch { pendingLogin = nil; phase = .failed(error.localizedDescription) }
    }

    func requestResolution() {
        guard phase == .connected, let rdp, !actualSize, host.desktopDynamicResolution != false, ProcessInfo.processInfo.environment["SWB_QA_RDP_SIZE"] == nil,
              let request = view.requestedSize, request != lastRequest else { return }
        lastRequest = request; rdp.resize(request)
    }

    func sendShortcut(_ scans: [UInt16]) {
        guard !readOnly else { show(L10n.text("只读模式下不发送按键。")); return }
        view.releaseInput()
        for scan in scans { rdp?.key(scan, down: true) }
        for scan in scans.reversed() { rdp?.key(scan, down: false) }
        view.window?.makeFirstResponder(view)
    }

    func receiveRDP(_ event: RDPEvent) {
        switch event {
        case .frame: view.framebufferChanged()
        case .cursor(let rgba, let width, let height, let hotX, let hotY): updateCursor(rgba, width, height, hotX, hotY)
        case .rollback(let width, let height): show(L10n.text("远端未接受新分辨率，仍为 \(width)×\(height)。"))
        case .status(let fps, let latency, let live, let link, let received, let sent):
            lastRDPStatus = RDPStatusLine(fps: fps, latency: latency, link: link, received: received, sent: sent, live: live)
            renderMetrics()
        case .invalidState:
            disconnect(); phase = .failed(L10n.text("无法读取 RDP 连接状态。"))
        case .state(let state):
            switch state.state {
            case .connecting:
                // 核心的 attempt 从 1 起；大于 1 是断线后的重连。
                reconnectAttempt = max(0, (state.attempt ?? 1) - 1); retryUntil = nil
                phase = .connecting; view.framebufferChanged()
            case .connected:
                size = CGSize(width: state.width ?? 0, height: state.height ?? 0)
                let first = phase != .connected
                if reconnectAttempt > 0 { show(L10n.text("已重新连接。")) }
                reconnectAttempt = 0; retryUntil = nil; retryReason = ""
                phase = .connected; nla = state.nla == true
                if first { startLatencyProbe() }
                if let login = pendingLogin {
                    reusablePassword = login.password
                    pendingLogin = nil
                    if nla {
                        onLogin?(savedUsername, domain)
                        if login.save {
                            let identifier = host.id, target = endpoint, account = rdpAccount
                            Task { [weak self] in
                                let saved = await Task.detached { RemoteDesktopCredentialStore.save(login.password, host: identifier, endpoint: target, username: account) }.value
                                if !saved { self?.show(L10n.text("未能将凭据保存到钥匙串。")) }
                            }
                        }
                    }
                }
                if first {
                    rdp?.pause(!visible); requestResolution()
                    if visible { view.window?.makeFirstResponder(view) }
                }
                view.framebufferChanged()
            case .reconnecting:
                let delay = state.delayMs ?? 1000
                view.releaseInput()
                reconnectAttempt = state.retry ?? 1
                retryUntil = Date().addingTimeInterval(Double(delay) / 1000); retryReason = state.explanation
                phase = .retry(state.retry ?? 1, delay / 1000); view.framebufferChanged()
            case .failed:
                rdp = nil; view.releaseInput(); stopLatencyProbe(); reconnectAttempt = 0; retryUntil = nil
                lastFailureRetryable = state.retryable == true
                view.framebufferChanged()
                detail = state.failure?.detail ?? ""
                if let certificate = state.certificate {
                    phase = .certificate(certificate, state.explanation); return
                }
                let rejected = pendingLogin
                pendingLogin = nil
                if state.asksForCredentials == true {
                    reusablePassword = nil
                    if state.failure?.kind == "credentials", let rejected, rejected.fromKeychain {
                        let identifier = host.id, target = endpoint, account = rdpAccount
                        Task.detached {
                            if RemoteDesktopCredentialStore.load(host: identifier, endpoint: target, username: account) == rejected.password {
                                RemoteDesktopCredentialStore.delete(host: identifier, endpoint: target, username: account)
                            }
                        }
                    }
                    credentialError = state.explanation; nla = true; phase = .rdpLogin
                } else if state.failure?.kind == "nlaNotEnabled" { phase = .withoutNLA(state.explanation) }
                else { phase = .failed(state.explanation) }
            case .closed: disconnect()
            }
        }
    }
}

extension RemoteDesktopSession {
    /// 断线后正在重连（含等待和正在连）时保留最后一帧，盖一层提示，不清成黑屏。
    var keepsLastFrame: Bool {
        if case .retry = phase { return true }
        return phase == .connecting && reconnectAttempt > 0
    }

    // MARK: 状态栏

    func renderMetrics() {
        guard let status = lastRDPStatus else { return }
        let delay: String
        if status.latency >= 0 && status.live { delay = "\(status.latency) ms" }
        else if let sample = latencySample, sample.live {
            delay = "\(sample.milliseconds) ms" + (sample.toSSHHost ? L10n.text("（到 SSH 主机）") : "")
        } else if status.latency >= 0 { delay = "\(status.latency) ms" + L10n.text("（连接时）") }
        else if let sample = latencySample {
            delay = "\(sample.milliseconds) ms" + (sample.toSSHHost ? L10n.text("（连接时，到 SSH 主机）") : L10n.text("（连接时）"))
        } else { delay = "—" }
        func rate(_ kbps: Int) -> String { kbps >= 10_000 ? String(format: "%.1f Mbps", Double(kbps) / 1000) : "\(kbps) kbps" }
        let speed = status.received >= 0 && status.sent >= 0 ? "↓\(rate(status.received)) ↑\(rate(status.sent))" : (status.link >= 0 ? rate(status.link) : "—")
        metrics = "\(status.fps) fps  ·  " + L10n.text("延迟 \(delay)  ·  带宽 \(speed)")
    }

    func startLatencyProbe() {
        stopLatencyProbe()
        let probe = RDPLatencyProbe(), current = generation
        latencyProbe = probe
        let arguments = (try? transport.rdpArguments(for: host, endpoint: endpoint)) ?? []
        let endpoint = endpoint
        Task.detached { [weak self] in
            guard let hop = RDPLatencyProbe.firstHop(arguments: arguments, endpoint: endpoint) else { return }
            probe.start(hop) { sample in
                DispatchQueue.main.async {
                    MainActor.assumeIsolated {
                        guard let self, self.generation == current, self.latencyProbe === probe else { return }
                        self.latencySample = sample; self.renderMetrics()
                    }
                }
            }
        }
    }

    func stopLatencyProbe() {
        latencyProbe?.stop(); latencyProbe = nil; latencySample = nil; lastRDPStatus = nil
    }

    // MARK: 截图

    /// 当前远端画面（逐像素，不含本地缩放）。
    func screenshotImage() -> CGImage? {
        guard let framebuffer, phase == .connected || keepsLastFrame else { return nil }
        let snapshot = framebuffer.snapshot()
        guard snapshot.width > 0, snapshot.height > 0, snapshot.pixels.count == snapshot.width * snapshot.height else { return nil }
        let data = snapshot.pixels.withUnsafeBufferPointer { Data(buffer: $0) } as CFData
        guard let provider = CGDataProvider(data: data) else { return nil }
        return CGImage(width: snapshot.width, height: snapshot.height, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: snapshot.width * 4,
                       space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue),
                       provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent)
    }

    static func pngData(_ image: CGImage) -> Data? {
        NSBitmapImageRep(cgImage: image).representation(using: .png, properties: [:])
    }

    var screenshotName: String {
        let formatter = DateFormatter(); formatter.dateFormat = "yyyyMMdd-HHmmss"
        let name = host.name.components(separatedBy: CharacterSet(charactersIn: "/:\\")).joined(separator: "-")
        return "Farport-\(name)-\(formatter.string(from: Date())).png"
    }

    func copyScreenshot() {
        guard let image = screenshotImage(), let png = Self.pngData(image) else { show(L10n.text("没有可截取的画面。")); return }
        let pasteboard = NSPasteboard.general
        pasteboard.clearContents(); pasteboard.setData(png, forType: .png)
        show(L10n.text("截图已拷贝到剪贴板（\(image.width)×\(image.height)）。"))
    }

    func saveScreenshot() {
        guard let image = screenshotImage(), let png = Self.pngData(image) else { show(L10n.text("没有可截取的画面。")); return }
        let panel = NSSavePanel()
        panel.allowedContentTypes = [.png]; panel.nameFieldStringValue = screenshotName; panel.canCreateDirectories = true
        let save: (NSApplication.ModalResponse) -> Void = { [weak self] response in
            guard response == .OK, let url = panel.url else { return }
            do { try png.write(to: url, options: .atomic); self?.show(L10n.text("截图已保存：\(url.lastPathComponent)")) }
            catch { self?.show(error.localizedDescription) }
        }
        if let window = view.window { panel.beginSheetModal(for: window, completionHandler: save) } else { save(panel.runModal()) }
    }
}
