import SwiftUI
import AppKit
import WorkbenchCore
import OpenSSHBackend

@MainActor
final class HostConnectionTest: ObservableObject {
    @Published var running = false
    @Published var result: ConnectionTestResult?
    @Published var failure: String?
    private var cancellation = CancellationFlag()
    func start(profile: HostProfile, transport: SSHTransport) {
        reset(); running = true
        let flag = cancellation
        Task {
            do {
                let checked = try await Task.detached { try transport.testConnection(profile, cancellation: flag) }.value
                guard !flag.isCancelled else { return }
                result = checked; running = false
            } catch {
                guard !flag.isCancelled else { return }
                failure = error.localizedDescription; running = false
            }
        }
    }
    func reset() {
        cancellation.cancel(); cancellation = CancellationFlag()
        running = false; result = nil; failure = nil
    }
}

struct HostEditor: View {
    static let newGroupTag = "\u{0}farport-new-group"
    @ViewState var profile: HostProfile
    @ObservedObject var store: AppStore
    let saved: (HostProfile) -> Void
    @ViewState private var errorMessage = ""
    @StateObject private var connectionTest = HostConnectionTest()
    @Environment(\.dismiss) private var dismiss
    init(profile: HostProfile, store: AppStore, saved: @escaping (HostProfile) -> Void) { _profile = State(initialValue: profile); self.store = store; self.saved = saved }
    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 14) {
                Image(systemName: "server.rack").font(.system(size: 23)).foregroundStyle(profile.markColor)
                    .frame(width: 48, height: 48).background(profile.markColor.opacity(0.12), in: RoundedRectangle(cornerRadius: 12))
                VStack(alignment: .leading, spacing: 5) {
                    Text(L10n.text("配置 SSH 主机")).font(.system(size: 21, weight: .semibold))
                    Text(L10n.text("连接远方，从一个可靠的入口开始。")).font(.system(size: 12)).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
            }.padding(24)
            Divider()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    section(L10n.text("连接信息"), symbol: "network") {
                        HStack(alignment: .top, spacing: 16) {
                            field(L10n.text("显示名称")) { TextField(L10n.text("例如：开发服务器"), text: $profile.name).accessibilityIdentifier("host.name") }
                            field(L10n.text("分组")) {
                                Picker("", selection: Binding(get: { profile.group }, set: { value in
                                    if value == HostEditor.newGroupTag {
                                        if let name = promptText(L10n.text("新建分组"), initial: ""), let group = store.createHostGroup(name) { profile.group = group.name }
                                    } else { profile.group = value }
                                })) {
                                    Text(L10n.text("未分组")).tag("")
                                    ForEach(store.hostGroups.groups) { Text($0.name).tag($0.name) }
                                    if !profile.group.isEmpty && !store.hostGroups.groups.contains(where: { $0.name == profile.group }) { Text(profile.group).tag(profile.group) }
                                    Divider()
                                    Text(L10n.text("新建分组…")).tag(HostEditor.newGroupTag)
                                }.labelsHidden().accessibilityIdentifier("host.group")
                            }
                        }
                        Picker(L10n.text("主协议"), selection: Binding(get: { profile.hasSSH }, set: { ssh in
                            profile.protocol = ssh ? nil : "rdp"
                            if !ssh && profile.desktopRoute == "ssh" { profile.desktopRoute = nil }
                        })) {
                            Text("SSH").tag(true); Text(L10n.text("只有远程桌面（未配置 SSH）")).tag(false)
                        }.pickerStyle(.segmented)
                        field(L10n.text("地址 / SSH 别名")) { TextField(L10n.text("hostname 或 192.168.1.10"), text: $profile.address).accessibilityIdentifier("host.address") }
                        HStack(alignment: .top, spacing: 16) {
                            field(L10n.text("用户名")) { TextField(L10n.text("留空使用 SSH 默认用户"), text: $profile.username).accessibilityIdentifier("host.username") }
                            field(L10n.text("端口")) { TextField("22", value: $profile.port, format: .number.grouping(.never)).accessibilityIdentifier("host.port") }.frame(width: 110)
                        }.disabled(!profile.hasSSH)
                    }
                    section(L10n.text("认证与跳转"), symbol: "key") {
                        field(L10n.text("私钥文件")) {
                            HStack(spacing: 8) {
                                TextField(L10n.text("留空使用 SSH Agent 或默认密钥"), text: $profile.identityFile)
                                Button(L10n.text("选择…")) { let panel = NSOpenPanel(); panel.showsHiddenFiles = true; panel.directoryURL = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent(".ssh"); if panel.runModal() == .OK { profile.identityFile = panel.url?.path ?? "" } }
                            }
                        }
                        field(L10n.text("跳板机 / ProxyJump")) { TextField(L10n.text("可选，例如 user@jump:22"), text: $profile.jumpHost) }
                        Label(L10n.text("密码与私钥口令在连接时输入，不写入主机配置。"), systemImage: "lock.shield").font(.system(size: 11)).foregroundStyle(.secondary)
                        if let config = profile.configFile { Text(L10n.text("SSH 配置：\(config)")).font(.caption).foregroundStyle(.secondary).lineLimit(2).truncationMode(.middle).help(config) }
                    }
                    section("Windows · RDP", symbol: "desktopcomputer") {
                        RDPSettings(profile: $profile)
                        Button(L10n.text("清除已保存的桌面密码")) {
                            if confirm(L10n.text("清除已保存的桌面密码"), L10n.text("将清除此主机所有 RDP 和 VNC 密码。")) { RemoteDesktopCredentialStore.deleteAll(host: profile.id) }
                        }
                    }
                    section(L10n.text("工作区偏好"), symbol: "rectangle.3.group") {
                        Picker(L10n.text("连接时进入"), selection: $profile.entryMultiplexer) {
                            Text(L10n.text("普通终端")).tag(MultiplexerKind?.none)
                            ForEach(MultiplexerKind.allCases, id: \.self) { kind in Text(kind.title).tag(MultiplexerKind?.some(kind)) }
                        }.font(.system(size: 12))
                        Picker(L10n.text("附件插入"), selection: Binding(get: { profile.attachmentInsertion ?? .inherit }, set: { profile.attachmentInsertion = $0 == .inherit ? nil : $0 })) {
                            ForEach(AttachmentInsertionPolicy.allCases, id: \.self) { policy in Text(policy.title).tag(policy) }
                        }.font(.system(size: 12))
                        HostColorPicker(selection: $profile.color)
                    }
                }.padding(24).frame(maxWidth: .infinity, alignment: .leading)
            }.textFieldStyle(.roundedBorder).controlSize(.regular)
            Divider()
            VStack(alignment: .leading, spacing: 10) {
                if !errorMessage.isEmpty { Text(errorMessage).font(.caption).foregroundStyle(.red).fixedSize(horizontal: false, vertical: true) }
                if let result = connectionTest.result {
                    Label(L10n.text("\(result.detail) 用时 \(String(format: "%.1f", result.elapsed)) 秒。"), systemImage: result.sftpAvailable ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
                        .font(.caption).foregroundStyle(result.sftpAvailable ? Color.teal : .orange).textSelection(.enabled).fixedSize(horizontal: false, vertical: true)
                }
                if let failure = connectionTest.failure { Text(L10n.text("连接失败：\(failure)")).font(.caption).foregroundStyle(.red).textSelection(.enabled).lineLimit(3).help(failure) }
            HStack {
                if connectionTest.running {
                    ProgressView().controlSize(.small)
                    Text(L10n.text("正在验证 SSH / SFTP…")).font(.caption).foregroundStyle(.secondary)
                    Button(L10n.text("停止测试")) { connectionTest.reset() }
                } else {
                    Button { connectionTest.start(profile: profile, transport: store.transport) } label: { Label(L10n.text("测试连接"), systemImage: "network") }
                        .accessibilityIdentifier("host.testConnection").disabled(!profile.hasSSH)
                }
                Spacer()
                Button(L10n.text("取消")) { connectionTest.reset(); dismiss() }.keyboardShortcut(.cancelAction)
                Button(L10n.text("保存主机")) { do { try store.saveHost(profile); saved(profile) } catch { errorMessage = error.localizedDescription } }
                    .keyboardShortcut(.defaultAction).buttonStyle(.borderedProminent).disabled(connectionTest.running)
            }
            }.padding(.horizontal, 24).padding(.vertical, 18)
        }.frame(width: 600, height: min(840, max(520, (NSScreen.main?.visibleFrame.height ?? 900) - 80))).tint(.teal)
            .onChange(of: profile.connectionKey) { _, _ in connectionTest.reset() }
            .onDisappear { connectionTest.reset() }
            .task {
                if store.isTestWorkspace && ProcessInfo.processInfo.environment["SWB_QA_SCREEN"] == "host-editor" {
                    connectionTest.start(profile: profile, transport: store.transport)
                    for _ in 0..<100 { if !connectionTest.running { break }; try? await Task.sleep(for: .milliseconds(100)) }
                    guard connectionTest.result?.sftpAvailable == true else { fputs("FAIL · 主机弹窗测试连接未通过：\(connectionTest.failure ?? connectionTest.result?.detail ?? L10n.text("测试尚未完成"))\n", stderr); exit(1) }
                    print("PASS · 主机弹窗显示 SSH / SFTP 测试连接成功")
                }
            }
    }
    private func field<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 7) { Text(title).font(.system(size: 11, weight: .medium)).foregroundStyle(.secondary); content().labelsHidden().accessibilityLabel(title) }
            .frame(maxWidth: .infinity, alignment: .leading)
    }
    private func section<Content: View>(_ title: String, symbol: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Label(title, systemImage: symbol).font(.system(size: 12, weight: .semibold)).foregroundStyle(.secondary)
            content()
        }.padding(16).frame(maxWidth: .infinity, alignment: .leading)
            .background(Color.primary.opacity(0.035), in: RoundedRectangle(cornerRadius: 12))
            .overlay { RoundedRectangle(cornerRadius: 12).strokeBorder(Color.primary.opacity(0.06)) }
    }
}
