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
            guard let fixture = workspace.store.hosts.first, fixture.desktopUsername == "farport-probe", !fixture.hasSSH else {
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

    private static func exerciseInput(_ desktop: RemoteDesktopSession, window: NSWindow) async throws {
        let view = desktop.view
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
        keyboard(.flagsChanged, code: 55, flags: .command); keyboard(.keyDown, code: 8, flags: .command)
        keyboard(.keyUp, code: 8, flags: .command); keyboard(.flagsChanged, code: 55, flags: [])
        keyboard(.flagsChanged, code: 54, flags: .command)
        keyboard(.keyDown, code: 53, flags: [.control, .option])
        guard window.firstResponder !== view else { throw WorkbenchError.message("⌃⌥Esc 没有释放桌面焦点") }
        let point = view.convert(CGPoint(x: view.fitRect.midX + 0.1, y: view.fitRect.midY + 0.1), to: nil)
        for type in [NSEvent.EventType.leftMouseDown, .leftMouseUp] {
            let event = NSEvent.mouseEvent(with: type, location: point, modifierFlags: [], timestamp: ProcessInfo.processInfo.systemUptime,
                                           windowNumber: window.windowNumber, context: nil, eventNumber: 1, clickCount: 1, pressure: 1)!
            if type == .leftMouseDown { view.mouseDown(with: event) } else { view.mouseUp(with: event) }
        }
        if let wheel = CGEvent(scrollWheelEvent2Source: nil, units: .line, wheelCount: 1, wheel1: -1, wheel2: 0, wheel3: 0), let event = NSEvent(cgEvent: wheel) { view.scrollWheel(with: event) }
        var retries = Set<Int>()
        for _ in 0..<150 {
            if case .retry(let number, let delay) = desktop.phase, (number == 1 && delay == 1) || (number == 2 && delay == 2) { retries.insert(number) }
            if desktop.phase == .connected, view.displayedSnapshot()?[pixel] == 0xFF0000FF { break }
            try await Task.sleep(for: .milliseconds(80))
        }
        guard retries.isSuperset(of: [1, 2]), view.displayedSnapshot()?[pixel] == 0xFF0000FF else {
            throw WorkbenchError.message("靶机断开后未按 1、2 秒退避重连：\(retries) · \(desktop.phase)")
        }
        desktop.sendShortcut([0x1E])
        try await Task.sleep(for: .milliseconds(200))
        print("PASS · 1:1、等比坐标、自动重连 1/2 秒退避、恢复后的 BGRA 像素")
    }
}
