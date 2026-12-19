import AppKit
import OpenSSHBackend
import RemoteDesktop
import WorkbenchCore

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

    func continueWithoutNLA() {
        guard case .withoutNLA = phase else { return }
        nla = false; pendingLogin = ("", false, false); startRDP()
    }

    private func startRDP() {
        guard let login = pendingLogin else { return }
        generation += 1
        let current = generation
        phase = .connecting; metrics = ""; detail = ""; size = .zero
        do {
            lastPin = try pins.lookup()
            let request = view.requestedSize ?? RDPSize(points: CGSize(width: 1280, height: 800), backing: 1)
            lastRequest = request
            rdp = try RDPClient(endpoint: endpoint, username: savedUsername, domain: domain, password: login.password,
                                pin: lastPin, tunnel: transport.rdpTunnel(for: host, endpoint: endpoint), size: request, nla: nla) { [weak self] event in
                guard let self, current == self.generation else { return }
                self.receiveRDP(event)
            }
        } catch { pendingLogin = nil; phase = .failed(error.localizedDescription) }
    }

    func requestResolution() {
        guard phase == .connected, let rdp, !actualSize, host.desktopDynamicResolution != false,
              let request = view.requestedSize, request != lastRequest else { return }
        lastRequest = request; rdp.resize(request)
    }

    func sendShortcut(_ scans: [UInt16]) {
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
            let delay = latency < 0 ? "—" : "\(latency) ms" + (live ? "" : L10n.text("（连接时）"))
            let speed = received >= 0 && sent >= 0 ? "↓\(received) ↑\(sent) kbps" : (link >= 0 ? "\(link) kbps" : "—")
            metrics = "\(fps) fps  ·  " + L10n.text("延迟 \(delay)  ·  带宽 \(speed)")
        case .invalidState:
            disconnect(); phase = .failed(L10n.text("无法读取 RDP 连接状态。"))
        case .state(let state):
            switch state.state {
            case .connecting: phase = .connecting
            case .connected:
                size = CGSize(width: state.width ?? 0, height: state.height ?? 0)
                let first = phase != .connected
                phase = .connected; nla = state.nla == true
                if let login = pendingLogin {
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
                view.releaseInput(); phase = .retry(state.retry ?? 1, (state.delayMs ?? 1000) / 1000); view.framebufferChanged()
            case .failed:
                rdp = nil; view.releaseInput(); view.framebufferChanged()
                detail = state.failure?.detail ?? ""
                if let certificate = state.certificate {
                    phase = .certificate(certificate, state.explanation); return
                }
                let rejected = pendingLogin
                pendingLogin = nil
                if state.asksForCredentials == true {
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
