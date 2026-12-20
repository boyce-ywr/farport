import SwiftUI
import RemoteDesktop
import WorkbenchCore

struct RDPSettings: View {
    @Binding var profile: HostProfile
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Picker(L10n.text("连接方式"), selection: Binding(get: { profile.rdpRoute }, set: { profile.desktopRoute = $0 == "direct" ? nil : $0 })) {
                Text(L10n.text("直连")).tag("direct")
                Text(L10n.text("经 SSH 通道")).tag("ssh").disabled(!profile.hasSSH)
                Text(L10n.text("经跳板机")).tag("jump")
            }.pickerStyle(.segmented)
            HStack {
                Text(L10n.text("桌面地址"))
                TextField(profile.address, text: Binding(get: { profile.desktopAddress ?? "" }, set: { profile.desktopAddress = $0.isEmpty ? nil : $0 }))
                Text(L10n.text("桌面端口"))
                TextField("3389", value: Binding(get: { profile.rdpPort }, set: { profile.desktopPort = $0 == 3389 ? nil : $0 }), format: .number.grouping(.never)).frame(width: 82)
            }
            HStack {
                TextField(L10n.text("桌面用户名"), text: Binding(get: { profile.desktopUsername ?? "" }, set: { profile.desktopUsername = $0.isEmpty ? nil : $0 }))
                TextField(L10n.text("域（本地账户留空）"), text: Binding(get: { profile.domain ?? "" }, set: { profile.domain = $0.isEmpty ? nil : $0 }))
            }
            Toggle(L10n.text("远端分辨率跟随窗口"), isOn: Binding(get: { profile.desktopDynamicResolution ?? true }, set: { profile.desktopDynamicResolution = $0 ? nil : false }))
            Text(L10n.text("使用 SSH 别名时，请填写实际桌面地址。直连不会自动改走 SSH。")).font(.caption).foregroundStyle(.secondary)
        }.textFieldStyle(.roundedBorder)
    }
}

/// 工具栏“特殊键”菜单：本机会截走或不便按出的组合键。按下后依次松开，键位都是 Set 1 扫描码。
enum RDPSpecialKey: CaseIterable {
    case ctrlAltDelete, taskManager, altTab, altF4, windows, run, explorer, desktop, lock, inputMethod, printScreen
    var scans: [UInt16] {
        switch self {
        case .ctrlAltDelete: [0x1D, 0x38, 0xE053]
        case .taskManager: [0x1D, 0x2A, 0x01]
        case .altTab: [0x38, 0x0F]
        case .altF4: [0x38, 0x3E]
        case .windows: [0xE05B]
        case .run: [0xE05B, 0x13]
        case .explorer: [0xE05B, 0x12]
        case .desktop: [0xE05B, 0x20]
        case .lock: [0xE05B, 0x26]
        case .inputMethod: [0xE05B, 0x39]
        case .printScreen: [0xE037]
        }
    }
    var title: String {
        switch self {
        case .ctrlAltDelete: L10n.text("发送 Ctrl+Alt+Del")
        case .taskManager: L10n.text("Ctrl+Shift+Esc（任务管理器）")
        case .altTab: "Alt+Tab"
        case .altF4: L10n.text("Alt+F4（关闭窗口）")
        case .windows: "Win"
        case .run: L10n.text("Win+R（运行）")
        case .explorer: L10n.text("Win+E（文件资源管理器）")
        case .desktop: L10n.text("Win+D（显示桌面）")
        case .lock: L10n.text("Win+L（锁定）")
        case .inputMethod: L10n.text("Win+空格（切换输入法）")
        case .printScreen: "Print Screen"
        }
    }
}

struct RDPControls: View {
    @ObservedObject var session: RemoteDesktopSession
    var body: some View {
        Picker(L10n.text("缩放"), selection: $session.actualSize) {
            Text(L10n.text("适应窗口")).tag(false)
            Text("1:1").tag(true)
        }.labelsHidden().pickerStyle(.segmented).controlSize(.small).frame(width: 125).disabled(session.phase != .connected)
        Toggle(isOn: $session.readOnly) { Image(systemName: session.readOnly ? "eye" : "hand.point.up.left") }.toggleStyle(.button)
            .help(session.readOnly ? L10n.text("只读：开（不发送键盘和鼠标）") : L10n.text("只读：关"))
        Menu {
            Button(L10n.text("拷贝截图")) { session.copyScreenshot() }
            Button(L10n.text("保存截图…")) { session.saveScreenshot() }
        } label: { Image(systemName: "camera") }.menuStyle(.borderlessButton).frame(width: 26).help(L10n.text("截图"))
            .disabled(session.phase != .connected)
        Menu {
            ForEach(Array(RDPSpecialKey.allCases.enumerated()), id: \.offset) { index, key in
                if index == 4 || index == 10 { Divider() }
                Button(key.title) { session.sendShortcut(key.scans) }.disabled(session.readOnly || session.phase != .connected)
            }
            Divider()
            Toggle(L10n.text("左 ⌘ 映射为 Win（默认 Ctrl）"), isOn: $session.commandAsWin)
            Text(L10n.text("右 ⌘ 为 Win，中文请切换远端输入法。"))
            Text(L10n.text("Farport 快捷键：⌃⌥F 全屏 · ⌃⌥Esc 释放键盘 · ⌃⌥W 关闭桌面 · ⌃⌥⌫ Ctrl+Alt+Del"))
        } label: { Image(systemName: "keyboard") }.menuStyle(.borderlessButton).frame(width: 26).help(L10n.text("特殊键"))
            .onChange(of: session.commandAsWin) { _, value in
                session.view.releaseInput(); UserDefaults.standard.set(value, forKey: "rdp.commandWin." + session.host.id.uuidString)
            }
        Button { session.systemFallback?(session) } label: { Image(systemName: "arrow.up.forward.app") }
            .help(L10n.text("用系统远程桌面打开"))
    }
}

struct RDPLogin: View {
    @ObservedObject var session: RemoteDesktopSession
    @ViewState private var username = ""
    @ViewState private var domain = ""
    @ViewState private var password = ""
    @ViewState private var save = false
    @FocusState private var focus: Field?
    private enum Field { case user, password }
    private var user: String { username.trimmingCharacters(in: .whitespacesAndNewlines) }
    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Label(L10n.text("登录 Windows 远程桌面"), systemImage: "desktopcomputer").font(.headline)
            Text(session.endpoint.forwardingTarget).font(.caption.monospaced()).foregroundStyle(.secondary)
            if let error = session.credentialError {
                Text(error).font(.caption).foregroundStyle(.red).fixedSize(horizontal: false, vertical: true)
                if !session.detail.isEmpty { DisclosureGroup(L10n.text("详情")) { Text(session.detail).font(.caption).textSelection(.enabled).lineLimit(5) } }
            }
            TextField(L10n.text("用户名"), text: $username).focused($focus, equals: .user)
            TextField(L10n.text("域（本地账户留空）"), text: $domain)
            SecureField(L10n.text("密码"), text: $password).focused($focus, equals: .password)
            Toggle(L10n.text("保存到钥匙串（仅 Farport 使用）"), isOn: $save).font(.caption)
            HStack {
                Button(L10n.text("取消")) { session.close() }.keyboardShortcut(.cancelAction)
                Spacer()
                Button(L10n.text("使用已存密码")) { submit(saved: true) }.disabled(user.isEmpty || !password.isEmpty || session.credentialError != nil)
                Button(L10n.text("连接")) { submit(saved: false) }.keyboardShortcut(.defaultAction).buttonStyle(.borderedProminent)
                    .disabled(user.isEmpty || password.isEmpty)
            }
        }.textFieldStyle(.roundedBorder).padding(20).frame(width: 370).background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
            .onAppear { username = session.savedUsername; domain = session.domain; focus = user.isEmpty ? .user : .password }
    }
    private func submit(saved: Bool) {
        session.login(username: user, domain: domain.trimmingCharacters(in: .whitespacesAndNewlines), password: saved ? nil : password, save: save)
        password = ""
    }
}

struct RDPCertificatePrompt: View {
    @ObservedObject var session: RemoteDesktopSession
    let certificate: RDPCertificate
    let message: String
    private func date(_ value: TimeInterval) -> String { value > 0 ? Date(timeIntervalSince1970: value).formatted() : "—" }
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Label(session.endpoint.forwardingTarget, systemImage: "exclamationmark.shield").font(.headline)
            Text(message).foregroundStyle(session.lastPin == nil ? Color.orange : Color.red).fixedSize(horizontal: false, vertical: true)
            Text(L10n.text("主题：\(certificate.subject) · 签发者：\(certificate.issuer)"))
            Text(L10n.text("有效期：\(date(certificate.notBefore)) 至 \(date(certificate.notAfter))"))
            if let last = session.lastPin {
                Text(L10n.text("原 SHA-256")); Text(last).font(.caption.monospaced()).textSelection(.enabled)
            }
            Text("SHA-256"); Text(certificate.sha256).font(.caption.monospaced()).textSelection(.enabled)
            HStack {
                Button(L10n.text("取消")) { session.close() }.keyboardShortcut(.defaultAction)
                Spacer()
                Button(L10n.text("已核对指纹，信任并继续")) { session.confirmCertificate(certificate) }
            }
        }.font(.callout).padding(20).frame(maxWidth: 460).background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
    }
}
