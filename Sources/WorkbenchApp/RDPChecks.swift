import AppKit
import OpenSSHBackend
import RemoteDesktop
import WorkbenchCore

@MainActor
enum RDPChecks {
    static func run(workspace: Workspace) async throws {
        let environment = ProcessInfo.processInfo.environment
        let remote = environment["SWB_QA_RDP_PASSWORD_FILE"]
        let fixturePort = environment["SWB_QA_RDP_FIXTURE"].flatMap(Int.init)
        var host = HostProfile(name: "RDP QA", address: "127.0.0.1")
        host.protocol = "rdp"; host.desktopPort = 1
        if let fixturePort {
            host.desktopPort = fixturePort; host.desktopDynamicResolution = false; host.desktopUsername = "alice"; host.domain = "CORP"
        } else if remote != nil {
            guard let fixture = workspace.store.hosts.first, fixture.desktopUsername?.hasPrefix("farport-probe") == true, !fixture.hasSSH else {
                throw WorkbenchError.message("实机验证需要专用临时账户与隔离工作区")
            }
            host = fixture
        }
        let endpoint = try ScreenSharingEndpoint(host: host.rdpAddress, port: host.rdpPort)
        func open() throws -> RemoteDesktopSession {
            workspace.openDesktop(host: host, endpoint: endpoint, throughSSH: host.rdpRoute != "direct", isRDP: true)
            guard let desktop = workspace.desktops.last, desktop.phase == .rdpLogin else { throw WorkbenchError.message("未显示 RDP 登录框") }
            return desktop
        }
        let desktop = try open()
        defer { for session in workspace.desktops { session.close() } }
        func wait(_ label: String, seconds: Int = 15, _ test: () -> Bool) async throws {
            let deadline = Date().addingTimeInterval(Double(seconds))
            while !test() {
                guard Date() < deadline else { throw WorkbenchError.message("超时：\(label) · \(desktop.phase) · \(desktop.credentialError ?? "")") }
                try await Task.sleep(for: .milliseconds(80))
            }
        }
        try await wait("桌面标签可见") { desktop.view.window != nil && desktop.view.bounds.width > 100 }
        guard let window = desktop.view.window else { throw WorkbenchError.message("无桌面窗口") }
        window.makeKeyAndOrderFront(nil)
        if let remote {
            let attributes = try FileManager.default.attributesOfItem(atPath: remote)
            guard attributes[.posixPermissions] as? Int == 0o600, attributes[.type] as? FileAttributeType == .typeRegular,
                  let pin = environment["SWB_QA_RDP_PIN"], pin.count == 64 else { throw WorkbenchError.message("需要 0600 口令文件及独立核对的指纹") }
            let password = try String(contentsOfFile: remote, encoding: .utf8).trimmingCharacters(in: .newlines)
            desktop.login(username: desktop.savedUsername, domain: desktop.domain, password: password, save: false)
            try await wait("TLS 证书确认", seconds: 30) { desktop.phase != .connecting }
            guard case .certificate(let certificate, _) = desktop.phase, certificate.sha256 == pin else { throw WorkbenchError.message("未得到匹配的证书：\(desktop.phase)") }
            desktop.confirmCertificate(certificate)
            try await wait("NLA 登录", seconds: 35) { desktop.phase != .connecting }
            guard desktop.phase == .connected, desktop.nla else { throw WorkbenchError.message("登录失败：\(desktop.phase) · \(desktop.credentialError ?? "")") }
            try await wait("IOSurface 非黑且不透明", seconds: 35) {
                desktop.view.displayedSnapshot()?.contains { $0 > 0xFF000000 } == true && !desktop.metrics.isEmpty
            }
            print("PASS · TLS 指纹、NLA、IOSurface、\(desktop.size) · \(desktop.metrics)")
            if fixturePort != nil {
                try await exerciseInput(desktop, window: window)
                return
            }
            try await wait("状态栏延迟有数字", seconds: 20) { desktop.metrics.contains(" ms") }
            print("PASS · 状态栏：\(desktop.metrics) · 第一跳 \(desktop.latencySample.map { "\($0)" } ?? "核心")")
            if environment["SWB_QA_RDP_LIVE"] != nil {
                try await RDPLiveChecks.run(desktop, window: window, output: URL(fileURLWithPath: environment["SWB_QA_OUTPUT"] ?? "screen.png").deletingLastPathComponent())
                return
            }
            let original = desktop.size
            window.setContentSize(NSSize(width: window.frame.width + 96, height: window.frame.height - 94))
            try await wait("跟随窗口修改分辨率") { desktop.size != original && Int(desktop.size.width) == Int(desktop.lastRequest?.width ?? 0) }
            try await wait("变更后完整画面") { desktop.view.displayedSnapshot()?.count == Int(desktop.size.width * desktop.size.height) }
            print("PASS · 动态分辨率 \(original) → \(desktop.size)")
            try await Task.sleep(for: .seconds(3))
            let before = desktop.view.displayedSnapshot()
            desktop.sendShortcut([0xE05B])
            try await wait("Win 键后画面变化") { desktop.view.displayedSnapshot() != before }
            desktop.sendShortcut([0x01]); print("PASS · 扫描码发送后有画面变化（非按键语义断言）")
        } else {
            try offlineChecks(desktop)
            let second = try open()
            guard workspace.desktops.count == 2, workspace.selectedDesktopID == second.id else { throw WorkbenchError.message("桌面标签冲突") }
            second.close(); workspace.chooseDesktop(desktop)
            desktop.domain = "QA"; desktop.savedUsername = "qa"
            let account = desktop.rdpAccount, value = UUID().uuidString
            defer { RemoteDesktopCredentialStore.deleteAll(host: host.id) }
            RemoteDesktopCredentialStore.save(value, host: host.id, endpoint: endpoint, username: account)
            guard RemoteDesktopCredentialStore.load(host: host.id, endpoint: endpoint, username: account) == value,
                  RemoteDesktopCredentialStore.load(host: host.id, endpoint: endpoint, username: "qa") == nil,
                  RemoteDesktopCredentialStore.load(host: UUID(), endpoint: endpoint, username: account) == nil,
                  RemoteDesktopCredentialStore.load(host: host.id, endpoint: try ScreenSharingEndpoint(host: host.address, port: 2), username: account) == nil else {
                throw WorkbenchError.message("钥匙串读写或隔离失败")
            }
            desktop.login(username: "qa", domain: "QA", password: nil, save: false)
            try await wait("回环端口拒绝连接") { if case .failed = desktop.phase { return true }; return false }
            RemoteDesktopCredentialStore.delete(host: host.id, endpoint: endpoint, username: account)
            guard RemoteDesktopCredentialStore.load(host: host.id, endpoint: endpoint, username: account) == nil else { throw WorkbenchError.message("测试密码未删除") }
            desktop.connect()
            let failure = try JSONDecoder().decode(RDPState.self, from: Data(#"{"state":"failed","asksForCredentials":true,"message":"NLA","failure":{"kind":"nla","detail":"test"}}"#.utf8))
            desktop.receiveRDP(.state(failure))
            guard desktop.phase == .rdpLogin, desktop.credentialError == "NLA", desktop.pendingLogin == nil else { throw WorkbenchError.message("NLA 失败没有重新要求凭据") }
            print("PASS · 双标签、钥匙串读写删除与隔离、C ABI 回环拒连、模拟 NLA 失败")
        }
        RemoteDesktopWindows.shared.show(desktop)
        try await wait("弹窗") { desktop.view.window != nil && desktop.view.window !== window }
        if remote == nil, let popped = desktop.view.window {
            RemoteDesktopWindows.shared.toggleFullScreen(desktop)
            try await wait("原生全屏") { popped.styleMask.contains(.fullScreen) }
            try await Task.sleep(for: .seconds(1))
            RemoteDesktopWindows.shared.toggleFullScreen(desktop)
            try await wait("退出全屏") { !popped.styleMask.contains(.fullScreen) }
            try await Task.sleep(for: .seconds(1))
            print("PASS · 独立窗口进入与退出原生全屏")
        }
        RemoteDesktopWindows.shared.dock(desktop)
        try await wait("收回") { desktop.view.window === window }
        desktop.close()
        guard workspace.desktops.isEmpty else { throw WorkbenchError.message("桌面未关闭") }
        print("PASS · 独立窗口、收回与关闭")
    }

    /// 不需要靶机的检查：状态栏拼字、第一跳解析、系统客户端 .rdp 内容。
    private static func offlineChecks(_ desktop: RemoteDesktopSession) throws {
        desktop.lastRDPStatus = RDPStatusLine(fps: 30, latency: -1, link: -1, received: 12_345, sent: 80, live: false)
        desktop.latencySample = nil; desktop.renderMetrics()
        let dash = desktop.metrics
        desktop.latencySample = RDPLatencySample(milliseconds: 13, source: .icmp, toSSHHost: true); desktop.renderMetrics()
        let live = desktop.metrics
        desktop.latencySample = RDPLatencySample(milliseconds: 15, source: .tcpConnect, toSSHHost: true); desktop.renderMetrics()
        let once = desktop.metrics
        desktop.lastRDPStatus = RDPStatusLine(fps: 1, latency: 4, link: -1, received: -1, sent: -1, live: true); desktop.renderMetrics()
        let server = desktop.metrics
        desktop.stopLatencyProbe(); desktop.metrics = ""
        func line(_ delay: String, _ speed: String) -> String { L10n.text("延迟 \(delay)  ·  带宽 \(speed)") }
        guard dash.hasSuffix(line("—", "↓12.3 Mbps ↑80 kbps")), live.hasSuffix(line("13 ms" + L10n.text("（到 SSH 主机）"), "↓12.3 Mbps ↑80 kbps")),
              once.hasSuffix(line("15 ms" + L10n.text("（连接时，到 SSH 主机）"), "↓12.3 Mbps ↑80 kbps")), server.hasSuffix(line("4 ms", "—")) else {
            throw WorkbenchError.message("状态栏文字不符：\(dash) | \(live) | \(once) | \(server)")
        }
        let bracketed = RDPLatencyProbe.parseJump("ywr@[2001:db8::1]:2222")
        guard bracketed?.0 == "2001:db8::1", bracketed?.1 == 2222, RDPLatencyProbe.parseJump("bastion")?.0 == "bastion", RDPLatencyProbe.parseJump("a@b:22")?.1 == 22, RDPLatencyProbe.parseJump("-oProxyCommand=x") == nil else {
            throw WorkbenchError.message("跳板写法解析不符")
        }
        var jump = HostProfile(name: "J", address: "10.9.8.7"); jump.protocol = "rdp"; jump.desktopRoute = "jump"; jump.jumpHost = "ywr@[2001:db8::1]:2222,inner"
        let jumpEndpoint = try ScreenSharingEndpoint(host: "10.9.8.7", port: 3389)
        let arguments = try desktop.transport.rdpArguments(for: jump, endpoint: jumpEndpoint)
        let hop = RDPLatencyProbe.firstHop(arguments: arguments, endpoint: jumpEndpoint)
        let direct = RDPLatencyProbe.firstHop(arguments: [], endpoint: jumpEndpoint)
        guard hop == RDPLatencyProbe.Hop(host: "2001:db8::1", port: 2222, viaSSH: true), direct == RDPLatencyProbe.Hop(host: "10.9.8.7", port: 3389, viaSSH: false) else {
            throw WorkbenchError.message("第一跳解析不符：\(String(describing: hop)) · \(String(describing: direct))")
        }
        let file = ScreenSharingSession.rdpFile(target: "127.0.0.1:50000", username: ScreenSharingSession.rdpUsername(" alice\n", domain: "CORP"))
        guard file == "full address:s:127.0.0.1:50000\r\nprompt for credentials:i:1\r\nusername:s:CORP\\alice\r\n", !file.lowercased().contains("password"),
              ScreenSharingSession.rdpUsername("bob@corp.example", domain: "CORP") == "bob@corp.example", ScreenSharingSession.rdpUsername("", domain: "CORP").isEmpty else {
            throw WorkbenchError.message(".rdp 内容不符：\(file)")
        }
        guard desktop.view.inputContext == nil else { throw WorkbenchError.message("桌面视图不应接入本机输入法") }
        print("PASS · 状态栏延迟与带宽文字、跳板第一跳解析（ssh -G）、.rdp 只含地址与登录名、桌面视图不接本机输入法")
    }

    /// 把窗口内容存成 PNG，供人工核对界面文字（画面本身在 IOSurface 图层里，不一定画得出来）。
    static func capture(_ window: NSWindow, _ name: String) {
        guard let output = ProcessInfo.processInfo.environment["SWB_QA_OUTPUT"], let content = window.contentView,
              let rep = content.bitmapImageRepForCachingDisplay(in: content.bounds) else { return }
        content.cacheDisplay(in: content.bounds, to: rep)
        try? rep.representation(using: .png, properties: [:])?.write(to: URL(fileURLWithPath: output).deletingLastPathComponent().appendingPathComponent(name))
    }

    private static func exerciseInput(_ desktop: RemoteDesktopSession, window: NSWindow) async throws {
        let view = desktop.view
        desktop.readOnly = true; try await Task.sleep(for: .milliseconds(300)); capture(window, "ui-connected.png"); desktop.readOnly = false
        let pixel = 128 * 1024 + 64
        guard desktop.size == CGSize(width: 1024, height: 768), view.displayedSnapshot()?[pixel] == 0xFFF08010 else {
            throw WorkbenchError.message("靶机 BGRA 初始颜色不符")
        }
        desktop.actualSize = true
        try await Task.sleep(for: .milliseconds(400))
        guard view.window === window, abs(view.displayScale * window.backingScaleFactor - 1) < 0.01 else { throw WorkbenchError.message("非逐像素显示") }
        desktop.actualSize = false
        try await Task.sleep(for: .milliseconds(400))
        guard window.makeFirstResponder(view) else { throw WorkbenchError.message("键盘焦点未进入桌面") }
        func keyboard(_ type: NSEvent.EventType, code: UInt16, flags: NSEvent.ModifierFlags) {
            let event = NSEvent.keyEvent(with: type, location: .zero, modifierFlags: flags, timestamp: ProcessInfo.processInfo.systemUptime,
                                         windowNumber: window.windowNumber, context: nil, characters: "c", charactersIgnoringModifiers: "c", isARepeat: false, keyCode: code)!
            if type == .flagsChanged { view.flagsChanged(with: event) }
            else if type == .keyDown { _ = view.performKeyEquivalent(with: event) } else { view.keyUp(with: event) }
        }
        func click(_ point: CGPoint) {
            for type in [NSEvent.EventType.leftMouseDown, .leftMouseUp] {
                let event = NSEvent.mouseEvent(with: type, location: point, modifierFlags: [], timestamp: ProcessInfo.processInfo.systemUptime,
                                               windowNumber: window.windowNumber, context: nil, eventNumber: 1, clickCount: 1, pressure: 1)!
                if type == .leftMouseDown { view.mouseDown(with: event) } else { view.mouseUp(with: event) }
            }
        }
        // 只读：键盘、点击、滚轮、特殊键菜单都不应到达靶机（靶机按顺序核对，漏出去的 B 键或点击会让它断言失败）。
        desktop.readOnly = true
        keyboard(.keyDown, code: 11, flags: []); keyboard(.keyUp, code: 11, flags: [])
        click(view.convert(CGPoint(x: view.fitRect.minX + 5, y: view.fitRect.minY + 5), to: nil))
        desktop.sendShortcut(RDPSpecialKey.altTab.scans)
        guard window.firstResponder === view, desktop.notice != nil else { throw WorkbenchError.message("只读模式没有拦下特殊键") }
        try await Task.sleep(for: .milliseconds(300))
        desktop.readOnly = false
        print("PASS · 只读模式拦截键盘、点击与特殊键")
        guard let shot = desktop.screenshotImage(), shot.width == 1024, shot.height == 768, let png = RemoteDesktopSession.pngData(shot),
              let decoded = NSBitmapImageRep(data: png), let color = decoded.colorAt(x: 64, y: 128),
              Int((color.redComponent * 255).rounded()) == 0xF0, Int((color.greenComponent * 255).rounded()) == 0x80, Int((color.blueComponent * 255).rounded()) == 0x10 else {
            let image = desktop.screenshotImage()
            let color = image.flatMap(RemoteDesktopSession.pngData).flatMap(NSBitmapImageRep.init(data:))?.colorAt(x: 64, y: 128)
            throw WorkbenchError.message("截图尺寸或像素不符：\(image?.width ?? 0)×\(image?.height ?? 0) · \(String(describing: color))")
        }
        print("PASS · 截图 PNG 逐像素 1024×768，颜色与靶机一致")
        keyboard(.flagsChanged, code: 55, flags: .command); keyboard(.keyDown, code: 8, flags: .command)
        keyboard(.keyUp, code: 8, flags: .command); keyboard(.flagsChanged, code: 55, flags: [])
        keyboard(.flagsChanged, code: 54, flags: .command)
        keyboard(.keyDown, code: 53, flags: [.control, .option])
        guard window.firstResponder !== view else { throw WorkbenchError.message("⌃⌥Esc 没有释放桌面焦点") }
        click(view.convert(CGPoint(x: view.fitRect.midX + 0.1, y: view.fitRect.midY + 0.1), to: nil))
        if let wheel = CGEvent(scrollWheelEvent2Source: nil, units: .line, wheelCount: 1, wheel1: -1, wheel2: 0, wheel3: 0), let event = NSEvent(cgEvent: wheel) { view.scrollWheel(with: event) }
        desktop.sendShortcut(RDPSpecialKey.taskManager.scans)
        try await Task.sleep(for: .milliseconds(300))
        if ProcessInfo.processInfo.environment["SWB_QA_RDP_LOCAL_IME"] != nil {
            // 本机输入法：先在 ABC 下对照，再切到简体拼音；靶机按顺序核对两轮 n i h a o 空格 回车 的扫描码。
            let plain = try await RDPLiveChecks.localInputMethod(desktop, window: window, source: "com.apple.keylayout.ABC")
            let pinyin = try await RDPLiveChecks.localInputMethod(desktop, window: window)
            guard plain == 7, pinyin == 7 else { throw WorkbenchError.message("本机输入法下按键没有全部以扫描码转发：ABC \(plain)、拼音 \(pinyin)") }
            print("PASS · 本机 ABC 与简体拼音下按键都以扫描码转发，本机输入法没有组字")
        }
        guard desktop.latencySample?.live == true, desktop.metrics.contains(" ms"), !desktop.metrics.contains(L10n.text("（连接时）")) else {
            throw WorkbenchError.message("直连回环的 ICMP 延迟没有进状态栏：\(desktop.metrics) · \(String(describing: desktop.latencySample))")
        }
        print("PASS · 直连回环 ICMP 实时延迟：\(desktop.metrics)")
        var retries = Set<Int>(), keptFrame = false
        for _ in 0..<150 {
            if case .retry(let number, let delay) = desktop.phase, (number == 1 && delay == 1) || (number == 2 && delay == 2) { retries.insert(number) }
            if desktop.keepsLastFrame, view.layer?.contents != nil, !desktop.retryReason.isEmpty, desktop.retryUntil != nil {
                if !keptFrame, case .retry = desktop.phase { try await Task.sleep(for: .milliseconds(150)); capture(window, "ui-retry.png") }
                keptFrame = true
            }
            if desktop.phase == .connected, view.displayedSnapshot()?[pixel] == 0xFF0000FF { break }
            try await Task.sleep(for: .milliseconds(80))
        }
        guard retries.isSuperset(of: [1, 2]), view.displayedSnapshot()?[pixel] == 0xFF0000FF else {
            throw WorkbenchError.message("靶机断开后未按 1、2 秒退避重连：\(retries) · \(desktop.phase)")
        }
        guard keptFrame, desktop.reconnectAttempt == 0, desktop.retryUntil == nil else { throw WorkbenchError.message("重连期间没有保留最后一帧和原因，或恢复后状态没清") }
        print("PASS · 重连期间保留最后一帧、显示原因与倒计时，恢复后清除")
        desktop.sendShortcut([0x1E])
        try await Task.sleep(for: .milliseconds(200))

        print("PASS · 1:1、等比坐标、自动重连 1/2 秒退避、恢复后的 BGRA 像素")
    }
}
