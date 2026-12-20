import AppKit
import SwiftUI
import WorkbenchCore
import OpenSSHBackend

@MainActor
final class ScreenSharingSession: ObservableObject, Identifiable {
    let id = UUID()
    let hostID: UUID
    let destination: String
    @Published private(set) var running = false
    @Published private(set) var state = ""
    @Published private(set) var localPort: Int?
    private var relay: ScreenSharingRelay?
    private var stopped = false
    private let isRDP: Bool
    /// 写进 .rdp 的登录名提示（不含密码）。
    private let rdpUsername: String
    init(host: HostProfile, endpoint: ScreenSharingEndpoint, throughSSH: Bool, transport: SSHTransport, isRDP: Bool = false, username: String? = nil, domain: String? = nil) throws {
        self.isRDP = isRDP
        rdpUsername = Self.rdpUsername(username ?? host.desktopUsername ?? "", domain: domain ?? host.domain ?? "")
        hostID = host.id; destination = endpoint.forwardingTarget
        let bundle = isRDP ? "com.microsoft.rdc.macos" : "com.apple.ScreenSharing"
        guard let application = NSWorkspace.shared.urlForApplication(withBundleIdentifier: bundle) else {
            throw WorkbenchError.message(isRDP ? L10n.text("请先安装 Microsoft Windows App。") : L10n.text("找不到 macOS 屏幕共享应用。"))
        }
        if throughSSH {
            if isRDP, !confirm(L10n.text("经 SSH 打开系统远程桌面？"), L10n.text("系统客户端将连接 127.0.0.1，可能提示证书名称不符。请核对真实目标 \(endpoint.forwardingTarget) 的证书。")) { throw WorkbenchError.cancelled }
            let arguments = try isRDP ? transport.rdpArguments(for: host, endpoint: endpoint) : transport.screenSharingArguments(for: host, endpoint: endpoint)
            let environment = transport.environment(for: host)
            state = L10n.text("正在建立本机桌面入口…"); running = true
            relay = try ScreenSharingRelay(makeProcess: {
                let process = Process(); process.executableURL = URL(fileURLWithPath: "/usr/bin/ssh")
                process.arguments = arguments; process.environment = environment; return process
            }, ready: { [weak self] port in
                DispatchQueue.main.async {
                    guard let self, !self.stopped else { return }
                    self.localPort = port
                    do { try self.open(ScreenSharingEndpoint(host: "127.0.0.1", port: port), application: application) }
                    catch { self.stop(); self.state = error.localizedDescription }
                }
            }, failure: { [weak self] message in
                DispatchQueue.main.async {
                    guard let self, !self.stopped else { return }
                    self.stop(); self.state = message
                }
            })
        } else {
            try open(endpoint, application: application)
        }
    }
    private func open(_ endpoint: ScreenSharingEndpoint, application: URL) throws {
        let url: URL
        if isRDP {
            url = FileManager.default.temporaryDirectory.appendingPathComponent("Farport-\(id).rdp")
            try Data(Self.rdpFile(target: endpoint.forwardingTarget, username: rdpUsername).utf8).write(to: url, options: .withoutOverwriting)
            DispatchQueue.main.asyncAfter(deadline: .now() + 60) { try? FileManager.default.removeItem(at: url) }
            state = L10n.text("正在打开系统远程桌面…")
        } else {
            guard let target = endpoint.url else { throw WorkbenchError.message(L10n.text("桌面地址无效。")) }
            url = target; state = L10n.text("正在打开系统屏幕共享…")
        }
        NSWorkspace.shared.open([url], withApplicationAt: application, configuration: NSWorkspace.OpenConfiguration()) { [weak self] _, error in
            DispatchQueue.main.async {
                guard let self, !self.stopped else { return }
                if let error { self.stop(); self.state = error.localizedDescription }
                else { self.state = L10n.text("已打开系统客户端；登录与桌面状态请以系统窗口为准。") }
            }
        }
    }
    /// `.rdp` 文件内容：地址、登录名提示和“询问凭据”，不含密码。字段里不能有换行。
    nonisolated static func rdpFile(target: String, username: String) -> String {
        var lines = ["full address:s:\(target)", "prompt for credentials:i:1"]
        if !username.isEmpty { lines.append("username:s:\(username)") }
        return lines.joined(separator: "\r\n") + "\r\n"
    }
    nonisolated static func rdpUsername(_ username: String, domain: String) -> String {
        let clean = { (text: String) in text.trimmingCharacters(in: .whitespacesAndNewlines).filter { !$0.isNewline && $0 != "\0" } }
        let user = clean(username), realm = clean(domain)
        guard !user.isEmpty else { return "" }
        return realm.isEmpty || user.contains("\\") || user.contains("@") ? user : realm + "\\" + user
    }
    func stop() { stopped = true; relay?.stop(); relay = nil; running = false; state = L10n.text("桌面通道已停止") }
    deinit { relay?.stop() }
}

struct ScreenSharingView: View {
    let host: HostProfile
    @ObservedObject var store: AppStore
    let workspace: Workspace
    @Environment(\.dismiss) private var dismiss
    @ViewState private var throughSSH = true
    @ViewState private var target = "127.0.0.1"
    @ViewState private var port = 5900
    @ViewState private var errorMessage: String?
    @ViewState private var rdp: HostProfile
    @ViewState private var savedHost: HostProfile
    @ViewState private var useRDP: Bool
    init(host: HostProfile, store: AppStore, workspace: Workspace) {
        self.host = host; self.store = store; self.workspace = workspace
        _rdp = State(initialValue: host)
        _savedHost = State(initialValue: host)
        _useRDP = State(initialValue: !host.hasSSH || host.desktopProtocol == "rdp")
    }
    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack { Text(L10n.text("远程桌面")).font(.title2); Spacer(); Button(L10n.text("关闭")) { dismiss() }.keyboardShortcut(.cancelAction) }
            Text("\(host.name) · \(host.subtitle)").font(.caption).foregroundStyle(.secondary)
            Picker(L10n.text("桌面协议"), selection: $useRDP) {
                Text("Windows · RDP").tag(true)
                Text("Mac / Linux · VNC").tag(false)
            }.pickerStyle(.segmented).onChange(of: useRDP) { _, _ in errorMessage = nil }
            if useRDP {
                RDPSettings(profile: $rdp)
                HStack {
                    if let errorMessage { Text(errorMessage).font(.caption).foregroundStyle(.red) }
                    Spacer()
                    Button(L10n.text("用系统远程桌面打开")) { openRDP(system: true) }
                    Button(L10n.text("在 Farport 中打开")) { openRDP(system: false) }.buttonStyle(.borderedProminent).keyboardShortcut(.defaultAction)
                }
            } else { vncSettings }
            Divider()
            Text(L10n.text("桌面通道与终端独立；关闭此面板不会断开。退出 Farport 会关闭 SSH 桌面通道，直连窗口由系统客户端管理。"))
                .font(.caption).foregroundStyle(.secondary)
            ScrollView {
                VStack(spacing: 10) { ForEach(store.screenSharingSessions.filter { $0.hostID == host.id }) { session in ScreenSharingRow(session: session) } }
            }.frame(height: 110)
        }.padding(24).frame(width: 660)
            .onAppear {
                if let saved = RemoteDesktopPreferences.load(host.id) { throughSSH = saved.throughSSH; target = saved.target; port = saved.port }
                if !host.hasSSH { throughSSH = false; target = host.address }
            }
    }
    private func openRDP(system: Bool) {
        do {
            guard store.hosts.contains(savedHost) else { throw WorkbenchError.message(L10n.text("主机配置已变化，请关闭后重新打开桌面入口。")) }
            let endpoint = try ScreenSharingEndpoint(host: rdp.rdpAddress, port: rdp.rdpPort)
            _ = try store.transport.rdpArguments(for: rdp, endpoint: endpoint)
            rdp.desktopProtocol = "rdp"
            if savedHost != rdp { try store.saveHost(rdp); savedHost = rdp }
            let tunnel = rdp.rdpRoute != "direct"
            if system {
                store.screenSharingSessions.removeAll { !$0.running }
                guard store.screenSharingSessions.count < 8 else { throw WorkbenchError.message(L10n.text("请先断开不再使用的桌面通道。")) }
                store.screenSharingSessions.append(try ScreenSharingSession(host: rdp, endpoint: endpoint, throughSSH: tunnel, transport: store.transport, isRDP: true))
                errorMessage = nil
            } else {
                workspace.openDesktop(host: rdp, endpoint: endpoint, throughSSH: tunnel, isRDP: true); dismiss()
            }
        } catch { errorMessage = error.localizedDescription }
    }
    @ViewBuilder private var vncSettings: some View {
            Picker(L10n.text("连接方式"), selection: $throughSSH) {
                Text(L10n.text("经 SSH 安全连接")).tag(true).disabled(!host.hasSSH)
                Text(L10n.text("可信局域网 / VPN 直连")).tag(false)
            }.pickerStyle(.segmented)
                .onChange(of: throughSSH) { _, useSSH in target = useSSH ? "127.0.0.1" : host.address }
            HStack {
                VStack(alignment: .leading) { Text(throughSSH ? L10n.text("SSH 主机可访问的 Mac 地址") : L10n.text("目标 Mac 地址")); TextField(L10n.text("IP 或域名"), text: $target) }
                VStack(alignment: .leading) { Text(L10n.text("桌面端口")); TextField("5900", value: $port, format: .number.grouping(.never)) }.frame(width: 95)
            }.font(.caption).textFieldStyle(.roundedBorder)
            Text(throughSSH ? L10n.text("SSH 主机就是目标 Mac 时使用 127.0.0.1；若它只是跳板，请填写跳板可达的 Mac 地址。仅建立标准屏幕共享通道，不承诺高性能模式。") : L10n.text("仅在可信网络中直连；不会自动改走 SSH。请勿将 VNC 端口暴露到公网。"))
                .font(.caption).foregroundStyle(.secondary)
            Text(L10n.text("在 Farport 中打开：由 Farport 询问目标 Mac 的系统用户名和密码（不是 Apple 账户），或 Linux/Windows VNC 服务的口令，可选保存到 Farport 自己的钥匙串条目。用系统屏幕共享打开：账号由系统窗口处理。Farport 不修改远端服务。"))
                .font(.caption).foregroundStyle(.secondary)
            Text(L10n.text("SSH 模式下系统窗口显示本机转发地址，请核对此处的真实目标。此功能仍需目标 Mac 的系统账户、锁屏和多主机凭据隔离真机验收。"))
                .font(.caption).foregroundStyle(.orange)
            HStack {
                if let errorMessage { Text(errorMessage).font(.caption).foregroundStyle(.red) }
                Spacer()
                Button(L10n.text("用系统屏幕共享打开")) { connect() }
                Button(L10n.text("在 Farport 中打开")) { openEmbedded() }.buttonStyle(.borderedProminent).keyboardShortcut(.defaultAction)
            }
    }
    private func openEmbedded() {
        do {
            guard store.hosts.contains(where: { $0.id == host.id && $0.connectionKey == host.connectionKey }) else {
                throw WorkbenchError.message(L10n.text("主机配置已变化，请关闭后重新打开桌面入口。"))
            }
            let endpoint = try ScreenSharingEndpoint(host: target, port: port)
            if savedHost.desktopProtocol == "rdp", savedHost.hasSSH, store.hosts.contains(savedHost) {
                var vnc = savedHost; vnc.desktopProtocol = "vnc"; try store.saveHost(vnc)
            }
            workspace.openDesktop(host: host, endpoint: endpoint, throughSSH: throughSSH)
            dismiss()
        } catch { errorMessage = error.localizedDescription }
    }
    private func connect() {
        do {
            guard store.hosts.contains(where: { $0.id == host.id && $0.connectionKey == host.connectionKey }) else {
                throw WorkbenchError.message(L10n.text("主机配置已变化，请关闭后重新打开桌面入口。"))
            }
            let endpoint = try ScreenSharingEndpoint(host: target, port: port)
            store.screenSharingSessions.removeAll { !$0.running }
            guard store.screenSharingSessions.count < 8 else { throw WorkbenchError.message(L10n.text("请先断开不再使用的桌面通道。")) }
            let session = try ScreenSharingSession(host: host, endpoint: endpoint, throughSSH: throughSSH, transport: store.transport)
            store.screenSharingSessions.append(session); errorMessage = nil
        } catch { errorMessage = error.localizedDescription }
    }
}

private struct ScreenSharingRow: View {
    @ObservedObject var session: ScreenSharingSession
    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 4) {
                Text(session.localPort.map { "127.0.0.1:\($0) → \(session.destination)" } ?? session.destination).font(.caption.monospaced())
                Text(session.state).font(.caption).foregroundStyle(.secondary).textSelection(.enabled)
            }
            Spacer()
            if session.running { Button(L10n.text("断开通道")) { session.stop() } }
        }.padding(8).background(.quaternary.opacity(0.2), in: RoundedRectangle(cornerRadius: 6))
    }
}
