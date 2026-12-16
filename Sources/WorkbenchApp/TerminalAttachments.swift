import AppKit
import SwiftUI
import ImageIO
import UniformTypeIdentifiers
import WorkbenchCore
import OpenSSHBackend

struct TerminalAttachmentPayload {
    let files: [URL]
    let temporaryDirectory: URL?
}

enum TerminalAttachmentIntake {
    enum Source: Sendable { case files([URL]); case png(Data); case raster(Data) }
    @MainActor static func capture(_ pasteboard: NSPasteboard) throws -> Source? {
        if let files = pasteboard.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL], !files.isEmpty {
            return .files(files)
        }
        if let data = pasteboard.data(forType: .png) { try validate(data); return .png(data) }
        if let data = pasteboard.data(forType: .tiff) { try validate(data); return .raster(data) }
        return nil
    }
    private static func validate(_ data: Data) throws {
        guard data.count <= 128 * 1024 * 1024, let source = CGImageSourceCreateWithData(data as CFData, nil),
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = properties[kCGImagePropertyPixelWidth] as? Int, let height = properties[kCGImagePropertyPixelHeight] as? Int,
              width > 0, height > 0, width <= 16384, height <= 16384, Int64(width) * Int64(height) <= 64_000_000 else {
            throw WorkbenchError.message(L10n.text("剪贴板图像无效或过大，请通过文件上传。"))
        }
    }
    static func materialize(_ source: Source, stagingRoot: URL) throws -> TerminalAttachmentPayload {
        switch source {
        case .files(let files): return TerminalAttachmentPayload(files: files, temporaryDirectory: nil)
        case .png(let data):
            let directory = stagingRoot.appendingPathComponent(UUID().uuidString)
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
            let file = directory.appendingPathComponent("clipboard-" + UUID().uuidString.lowercased() + ".png")
            do {
                try data.write(to: file, options: .atomic)
                try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: file.path)
            } catch { try? FileManager.default.removeItem(at: directory); throw error }
            return TerminalAttachmentPayload(files: [file], temporaryDirectory: directory)
        case .raster(let data):
            guard let imageSource = CGImageSourceCreateWithData(data as CFData, nil),
                  let image = CGImageSourceCreateImageAtIndex(imageSource, 0, nil) else {
                throw WorkbenchError.message(L10n.text("剪贴板图像无效或过大，请通过文件上传。"))
            }
            let directory = stagingRoot.appendingPathComponent(UUID().uuidString)
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
            let file = directory.appendingPathComponent("clipboard-" + UUID().uuidString.lowercased() + ".png")
            guard let output = CGImageDestinationCreateWithURL(file as CFURL, UTType.png.identifier as CFString, 1, nil) else {
                try? FileManager.default.removeItem(at: directory); throw WorkbenchError.message(L10n.text("无法保存剪贴板图片。"))
            }
            CGImageDestinationAddImage(output, image, nil)
            guard CGImageDestinationFinalize(output) else { try? FileManager.default.removeItem(at: directory); throw WorkbenchError.message(L10n.text("剪贴板图片编码失败。")) }
            try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: file.path)
            return TerminalAttachmentPayload(files: [file], temporaryDirectory: directory)
        }
    }
}

/// 发送前复核的 Docker 终端：tmux 窗格按原主机读取，herdr 按聚焦窗格读取，普通本机终端按 Shell 前台进程读取。
private func currentDockerTerminal(_ terminal: LocalDockerTerminal, tmux: String?, herdr: String? = nil, shellPID: Int32?, transport: SSHTransport, cancellation: CancellationFlag) throws -> LocalDockerTerminal? {
    if let tmux { return try TmuxService(transport: transport, host: terminal.host).dockerTerminal(session: tmux, cancellation: cancellation) }
    if let herdr { return try MultiplexerService(kind: .herdr, transport: transport, host: terminal.host).herdrDockerTerminal(session: herdr, cancellation: cancellation) }
    return try shellPID.flatMap { try LocalDockerTerminal.local(shellPID: $0) }
}

/// 附件发送的一个阶段及其耗时。
struct AttachmentStageTiming {
    let name: String
    let started: Date
    var seconds: TimeInterval = 0
    static func format(_ seconds: TimeInterval) -> String {
        if seconds < 10 { return String(format: "%.1fs", seconds) }
        if seconds < 60 { return String(format: "%.0fs", seconds) }
        return String(format: "%dm%02ds", Int(seconds) / 60, Int(seconds) % 60)
    }
}

@MainActor
final class TerminalAttachmentDraft: ObservableObject, Identifiable {
    let id = UUID()
    let session: TerminalSession
    let payload: TerminalAttachmentPayload
    let identity: AttachmentDeliveryIdentity
    let automaticallyInsert: Bool
    private weak var workspace: Workspace?
    @Published var directory = ""
    /// 目标机器的路径写法；Windows 主机上 `directory` 与上传结果是 SFTP 写法，显示和插入前转换。
    private var pathStyle = AttachmentPathStyle.posix
    @Published var preparing = true
    @Published var running = false
    @Published var inserting = false
    @Published var settlingFocus = false
    @Published var progress: Double = 0
    @Published var status = L10n.text("正在确认目标…")
    @Published var failure: String?
    @Published var result: UploadedAttachments?
    @Published var inserted = false
    @Published var target: TmuxTarget?
    @Published var containerSelection: DockerAttachmentSelection?
    @Published var showContainerPicker = false
    @Published private(set) var dockerBinding: DockerAttachmentBinding?
    /// 各阶段耗时，按发生顺序；用于提示条展示实际时间花在哪里。
    @Published private(set) var timings: [AttachmentStageTiming] = []
    @Published private(set) var currentStage: AttachmentStageTiming?
    private var dockerResult: DockerUploadedAttachments?
    private var cancellation = CancellationFlag()
    private var disposed = false
    private let transport: SSHTransport
    var targetDescription: String { dockerBinding.map { session.displayName + " → Docker · " + $0.container.displayName + " · " + $0.user } ?? session.displayName }
    /// 普通本机终端（非 tmux）的 Shell PID，用于识别其中前台运行的 docker。
    private var localShellPID: Int32? { session.host == nil && !session.inMultiplexer ? session.terminal.process.shellPid : nil }
    /// 附着的 herdr 会话名；附件按其聚焦窗格识别容器。
    private var herdrSession: String? { session.multiplexer?.kind == .herdr ? session.multiplexer?.session : nil }
    /// 可视化输入框使用：上传并回读校验后交给回调（路径按上传顺序与 payload.files 对应），不插入终端、不删除源文件。
    private let onUploaded: ((UploadedAttachments, TerminalAttachmentDraft) -> Void)?
    init(session: TerminalSession, payload: TerminalAttachmentPayload, workspace: Workspace, onUploaded: ((UploadedAttachments, TerminalAttachmentDraft) -> Void)? = nil) {
        self.session = session; self.payload = payload; self.workspace = workspace; transport = workspace.store.transport
        self.onUploaded = onUploaded
        identity = workspace.attachmentIdentity(session)
        automaticallyInsert = onUploaded == nil && workspace.store.automaticallyInsertAttachments(for: session.host)
        prepare()
    }
    private func prepare() {
        let host = session.host; let tmux = session.tmuxID; let transport = transport; let flag = cancellation
        let remembered = session.dockerAttachmentBinding; let shellPID = localShellPID
        let herdr = herdrSession
        begin(L10n.text("确认目标"))
        Task {
            do {
                let context = try await Task.detached { () -> (AttachmentTemporaryRoot?, TmuxTarget?, DockerAttachmentSelection?, DockerAttachmentBinding?) in
                    var docker: LocalDockerTerminal?
                    if let tmux {
                        let service = TmuxService(transport: transport, host: host)
                        if try service.attachmentTarget(session: tmux).command == "docker" { docker = try service.dockerTerminal(session: tmux, cancellation: flag) }
                    } else if let herdr {
                        docker = try MultiplexerService(kind: .herdr, transport: transport, host: host).herdrDockerTerminal(session: herdr, cancellation: flag)
                    } else if let shellPID { docker = try LocalDockerTerminal.local(shellPID: shellPID) }
                    if let terminal = docker {
                        let pane = tmux == nil ? nil : terminal.target
                        if let remembered, remembered.terminal == terminal, (try? remembered.daemon.validate(remembered, cancellation: flag)) != nil {
                            return (nil, pane, nil, remembered)
                        }
                        let selection = try DockerAttachmentDaemon.discover(terminal: terminal, transport: transport, cancellation: flag)
                        // 已从原窗格 docker 命令核对出容器时直接使用，不再要求手动选择。
                        if selection.containers.contains(where: { $0.id == selection.detectedContainerID }) {
                            return (nil, pane, nil, try selection.daemon.confirm(selection.detectedContainerID, terminal: terminal, revalidate: false, cancellation: flag))
                        }
                        return (nil, pane, selection, nil)
                    }
                    let pane = try tmux.map { try TmuxService(transport: transport, host: host).target(session: $0) }
                    let temporary = try AttachmentUploader(transport: transport).temporaryRoot(host: host, cancellation: flag)
                    return (temporary, pane, nil, nil)
                }.value
                guard !disposed, !flag.isCancelled else { preparing = false; return }
                target = context.1
                directory = context.0?.directory ?? ""; pathStyle = context.0?.style ?? .posix
                dockerBinding = context.3
                if let binding = context.3 { session.dockerAttachmentBinding = binding }
                if let selection = context.2 {
                    session.dockerAttachmentBinding = nil
                    containerSelection = selection; preparing = false
                    status = L10n.text("请选择并确认原窗格的目标容器，确认前不会复制附件。")
                    finishStage(); showContainerPicker = true; return
                }
                preparing = false; status = L10n.text("目标：\(session.displayName)\(target.map { L10n.text(" · 窗格 ") + $0.paneID } ?? "")")
                upload()
            } catch { guard !disposed else { return }; preparing = false; finishStage(); failure = error.localizedDescription }
        }
    }
    func chooseContainer(_ identifier: String) async {
        guard let selection = containerSelection, !preparing, !disposed else { return }
        preparing = true; failure = nil; begin(L10n.text("确认容器"))
        let transport = transport; let flag = cancellation; let tmux = session.tmuxID; let shellPID = localShellPID; let herdr = herdrSession
        do {
            let binding = try await Task.detached {
                let current = try currentDockerTerminal(selection.terminal, tmux: tmux, herdr: herdr, shellPID: shellPID, transport: transport, cancellation: flag)
                guard let current, current == selection.terminal else { throw WorkbenchError.message(L10n.text("Docker 进程或原 tmux 窗格已变化，请重新确认容器。")) }
                return try selection.daemon.confirm(identifier, terminal: current, cancellation: flag)
            }.value
            guard !disposed, !flag.isCancelled, session.connectionID == identity.connectionID,
                  workspace?.selectedTerminalID == session.id, session.inputGeneration == identity.inputGeneration else {
                throw WorkbenchError.message(L10n.text("插入前目标发生变化，附件未发送。"))
            }
            dockerBinding = binding; session.dockerAttachmentBinding = binding
            containerSelection = nil; showContainerPicker = false; preparing = false
            for _ in 0..<20 {
                guard !disposed, !flag.isCancelled, NSApp.isActive, workspace?.selectedTerminalID == session.id,
                      workspace?.page == .terminal, session.inputGeneration == identity.inputGeneration,
                      let window = session.terminal.window else { break }
                if window.isKeyWindow, window.attachedSheet == nil, NSApp.modalWindow == nil {
                    if !(window.firstResponder is NSTextView), !(window.firstResponder is NSTextField) { window.makeFirstResponder(session.terminal) }
                    break
                }
                try await Task.sleep(for: .milliseconds(50))
            }
            upload()
        } catch { preparing = false; finishStage(); failure = error.localizedDescription }
    }
    func upload() {
        guard !running, !preparing, !disposed, session.connected, session.connectionID == identity.connectionID else { return }
        running = true; failure = nil; result = nil; cancellation = CancellationFlag(); begin(L10n.text("上传并回读校验"))
        let flag = cancellation; let host = session.host; let files = payload.files; let destination = directory; let style = pathStyle; let transport = transport
        let binding = dockerBinding; let tmux = session.tmuxID; let shellPID = localShellPID; let herdr = herdrSession
        Task {
            do {
                let outcome = try await Task.detached { () -> (UploadedAttachments, DockerUploadedAttachments?) in
                    let progress: (String, Double) -> Void = { [weak owner = self] message, value in
                        DispatchQueue.main.async { guard owner?.disposed == false, owner?.running == true, !flag.isCancelled else { return }; owner?.status = message; owner?.progress = value }
                    }
                    if let binding {
                        guard try currentDockerTerminal(binding.terminal, tmux: tmux, herdr: herdr, shellPID: shellPID, transport: transport, cancellation: flag) == binding.terminal else { throw WorkbenchError.message(L10n.text("Docker 进程或原 tmux 窗格已变化，请重新确认容器。")) }
                        let uploaded = try DockerAttachmentUploader(binding: binding).upload(files, transport: transport, cancellation: flag, progress: progress)
                        return (uploaded.uploaded, uploaded)
                    }
                    return (try AttachmentUploader(transport: transport).upload(files, host: host, directory: destination, style: style, cancellation: flag, progress: progress), nil)
                }.value
                guard !disposed else { return }
                let uploaded = outcome.0; dockerResult = outcome.1
                directory = uploaded.directory
                finishStage(); running = false; result = uploaded; status = L10n.text("目标机器的 \(uploaded.fileCount) 个文件回读校验通过")
                if let onUploaded { onUploaded(uploaded, self); return }
                if !automaticallyInsert { status += L10n.text("；已按设置等待手动插入。") }
                else if await waitForAutomaticTarget() { await insert(requireOriginalFocus: true) }
            } catch { guard !disposed else { return }; running = false; finishStage(); failure = error.localizedDescription }
        }
    }
    private func waitForAutomaticTarget() async -> Bool {
        guard let workspace else { return false }
        settlingFocus = true; begin(L10n.text("等待终端焦点")); defer { settlingFocus = false; finishStage() }
        var stable = 0
        for _ in 0..<120 {
            guard !disposed, !cancellation.isCancelled, !inserted else { return false }
            if let reason = workspace.automaticInsertionBlocker(self) { status = L10n.text("附件已上传：") + reason; return false }
            workspace.restoreTransientAttachmentFocus(self)
            if workspace.canAutomaticallyInsert(self) { stable += 1; if stable >= 2 { return true } }
            else { stable = 0; status = L10n.text("附件已上传，正在等待原终端焦点稳定…") }
            do { try await Task.sleep(for: .milliseconds(50)) } catch { return false }
        }
        status = L10n.text("附件已上传，但原终端尚未恢复输入焦点；请确认后手动插入。")
        return false
    }
    func insert(requireOriginalFocus: Bool = false) async {
        guard let result, let workspace, !disposed, !inserting, !inserted else { return }
        if !requireOriginalFocus, session.connectionID != identity.connectionID {
            guard session.connected, session.connectionConfigurationValid(), confirm(L10n.text("连接已重建，确认插入已上传的附件？"), L10n.text("只会向当前选中的原主机终端发送路径；仍会重新检查文件和 tmux 窗格，不会自动回车。")) else { return }
        }
        let expectedConnection = requireOriginalFocus ? identity.connectionID : session.connectionID
        guard workspace.selectedTerminalID == session.id, workspace.page == .terminal, session.connected,
              session.connectionID == expectedConnection,
              (!requireOriginalFocus || workspace.canAutomaticallyInsert(self)) else {
            failure = L10n.text("接收终端或连接已变化。请回到原连接，确认输入位置后重试；未插入路径。"); return
        }
        inserting = true; defer { inserting = false }
        begin(L10n.text("插入前复核"))
        do {
            let transport = transport; let host = session.host
            let binding = dockerBinding; let dockerResult = dockerResult; let flag = cancellation
            try await Task.detached {
                if let binding, let dockerResult {
                    try DockerAttachmentUploader(binding: binding).verify(dockerResult, cancellation: flag); return
                }
                let client = try transport.files(host); defer { client.close() }
                for path in result.paths {
                    let attributes = try client.stat(path)
                    if attributes.isDirectory { _ = try client.list(path) }
                    else { _ = try client.preview(path, offset: 0, limit: 1) }
                }
            }.value
            if requireOriginalFocus, !(await waitForAutomaticTarget()) { return }
            guard !disposed, workspace.selectedTerminalID == session.id, workspace.page == .terminal,
                  session.connected, session.connectionID == expectedConnection,
                  (!requireOriginalFocus || workspace.canAutomaticallyInsert(self)) else {
                throw WorkbenchError.message(L10n.text("插入前目标发生变化，附件未发送。"))
            }
            begin(L10n.text("粘贴到终端"))
            let text = try AttachmentReference.text(paths: result.paths, style: result.style)
            if let binding, let tmuxID = session.tmuxID {
                let service = TmuxService(transport: transport, host: binding.terminal.host)
                try await Task.detached { try service.pasteDocker(text, session: tmuxID, expected: binding.terminal) }.value
            } else if let binding {
                // 普通本机终端与 herdr：写入前复核前台（herdr 为聚焦窗格）仍是同一 docker 进程，再经本终端输入，由 herdr 转发给聚焦窗格。
                let shellPID = localShellPID; let flag = cancellation; let herdr = herdrSession
                guard try await Task.detached(operation: { try currentDockerTerminal(binding.terminal, tmux: nil, herdr: herdr, shellPID: shellPID, transport: transport, cancellation: flag) }).value == binding.terminal else {
                    throw WorkbenchError.message(L10n.text("Docker 进程已变化，请重新确认容器。"))
                }
                session.terminal.sendAttachmentReference(text)
            } else if let tmuxID = session.tmuxID, let target {
                let service = TmuxService(transport: transport, host: session.host)
                try await Task.detached { try service.paste(text, session: tmuxID, expected: target) }.value
            } else {
                session.terminal.sendAttachmentReference(text)
            }
            finishStage(); inserted = true; status = L10n.text("已插入目标机器路径引用，未自动回车。Agent 读取/图片识别状态以 Agent 提示为准。"); failure = nil
        } catch { finishStage(); failure = error.localizedDescription }
    }
    /// 可视化输入框：复核文件与目标后，把整段文本写入终端（容器、tmux 窗格按上传时确认的目标核对），不回车。
    func deliver(_ text: String, expectedConnection: UUID) async throws {
        guard let result, !disposed else { throw WorkbenchError.message(L10n.text("附件尚未上传完成。")) }
        guard session.connected, session.connectionID == expectedConnection else { throw WorkbenchError.message(L10n.text("插入前目标发生变化，附件未发送。")) }
        inserting = true; defer { inserting = false }
        begin(L10n.text("插入前复核"))
        defer { finishStage() }
        let transport = transport; let host = session.host
        let binding = dockerBinding; let dockerResult = dockerResult; let flag = cancellation
        try await Task.detached {
            if let binding, let dockerResult { try DockerAttachmentUploader(binding: binding).verify(dockerResult, cancellation: flag); return }
            let client = try transport.files(host); defer { client.close() }
            for path in result.paths {
                let attributes = try client.stat(path)
                if attributes.isDirectory { _ = try client.list(path) } else { _ = try client.preview(path, offset: 0, limit: 1) }
            }
        }.value
        guard !disposed, session.connected, session.connectionID == expectedConnection else { throw WorkbenchError.message(L10n.text("插入前目标发生变化，附件未发送。")) }
        begin(L10n.text("粘贴到终端"))
        try await TerminalTextDelivery.write(text, session: session, transport: transport, tmuxTarget: target, docker: binding?.terminal)
        inserted = true
    }
    func deleteUploaded() async {
        guard let result, !running, !inserting else { return }
        let transport = transport; let host = session.host; let binding = dockerBinding
        do {
            try await Task.detached {
                if let binding { try DockerAttachmentUploader(binding: binding).cleanup(result.directory, cancellation: CancellationFlag()); return }
                let client = try transport.files(host); defer { client.close() }
                guard (result.directory as NSString).lastPathComponent.hasPrefix(".farport-attachments-") else { throw WorkbenchError.message(L10n.text("拒绝清理非附件目录")) }
                try client.removeRecursively(result.directory)
            }.value
            self.result = nil; status = L10n.text("附件已清理，之前插入的路径将不再可读。")
        } catch { failure = error.localizedDescription }
    }
    func cancel() {
        cancellation.cancel()
        if containerSelection != nil { failure = L10n.text("已取消容器选择，未发送附件。") }
        containerSelection = nil; showContainerPicker = false
    }
    func retry() {
        guard !busy, !disposed else { return }
        failure = nil; containerSelection = nil; dockerBinding = nil; dockerResult = nil
        timings = []; currentStage = nil
        preparing = true; cancellation = CancellationFlag(); prepare()
    }
    var busy: Bool { preparing || running || inserting || settlingFocus || containerSelection != nil }
    /// 详情里显示的位置：上传后是各附件在目标机器上的路径，之前是临时目录。Windows 主机显示 `C:\…` 写法。
    var displayedLocation: String {
        func display(_ path: String, _ style: AttachmentPathStyle) -> String { (try? AttachmentReference.displayPath(path, style: style)) ?? path }
        if let result { return result.paths.map { display($0, result.style) }.joined(separator: "\n") }
        return display(directory, pathStyle)
    }
    private func begin(_ stage: String) { finishStage(); currentStage = AttachmentStageTiming(name: stage, started: Date()) }
    private func finishStage() {
        guard var stage = currentStage else { return }
        stage.seconds = Date().timeIntervalSince(stage.started); timings.append(stage); currentStage = nil
    }
    /// 例如“确认目标 0.8s · 上传并回读校验 2.3s · 插入前复核 1.4s… · 共 4.5s”；进行中的阶段按 now 实时计算。总计只累加各阶段，不含等待用户操作的时间。
    func timingSummary(now: Date = Date()) -> String? {
        var parts = timings.map { $0.name + " " + AttachmentStageTiming.format($0.seconds) }
        var total = timings.reduce(0) { $0 + $1.seconds }
        if let currentStage {
            let elapsed = now.timeIntervalSince(currentStage.started); total += elapsed
            parts.append(currentStage.name + " " + AttachmentStageTiming.format(elapsed) + "…")
        }
        guard !parts.isEmpty else { return nil }
        return L10n.text("耗时") + (L10n.language == .english ? ": " : "：") + parts.joined(separator: " · ") + " · " + L10n.text("共") + " " + AttachmentStageTiming.format(total)
    }
    var totalSeconds: TimeInterval { timings.reduce(0) { $0 + $1.seconds } }
    func dispose() {
        disposed = true; cancellation.cancel()
        showContainerPicker = false; containerSelection = nil
        if let directory = payload.temporaryDirectory { try? FileManager.default.removeItem(at: directory) }
    }
}

struct TerminalAttachmentBanner: View {
    @ObservedObject var draft: TerminalAttachmentDraft
    let dismiss: () -> Void
    @ViewState private var showDetails = false
    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: draft.inserted ? "checkmark.circle.fill" : (draft.failure == nil ? "paperclip" : "exclamationmark.triangle"))
                .foregroundStyle(draft.failure == nil ? Color.teal : .orange)
            VStack(alignment: .leading, spacing: 4) {
                Text(L10n.text("\(draft.payload.files.count) 个附件 → \(draft.targetDescription)")).font(.system(size: 11, weight: .semibold))
                Text(draft.failure ?? draft.status).font(.system(size: 10)).foregroundStyle(.secondary).lineLimit(2)
                if draft.currentStage != nil {
                    TimelineView(.periodic(from: .now, by: 0.2)) { context in timingText(draft.timingSummary(now: context.date)) }
                } else { timingText(draft.timingSummary()) }
            }
            if draft.running { ProgressView(value: draft.progress).frame(width: 90) }
            else if draft.preparing || draft.inserting { ProgressView().controlSize(.small) }
            Spacer(minLength: 4)
            if draft.containerSelection != nil { Button(L10n.text("选择目标容器…")) { draft.showContainerPicker = true } }
            if draft.preparing || draft.running { Button(L10n.text("取消")) { draft.cancel() } }
            if !draft.busy, draft.result != nil, !draft.inserted { Button(L10n.text("插入原终端")) { Task { await draft.insert() } } }
            if !draft.busy, draft.result == nil, draft.failure != nil { Button(L10n.text("重试")) { draft.retry() } }
            Button(L10n.text("详情")) { showDetails.toggle() }.popover(isPresented: $showDetails) {
                VStack(alignment: .leading, spacing: 12) {
                    Text(L10n.text("附件目标 · \(draft.targetDescription)")).font(.headline)
                    Text(draft.session.subtitle).font(.caption).textSelection(.enabled)
                    Text(draft.displayedLocation).font(.system(size: 10, design: .monospaced)).textSelection(.enabled)
                    Text(draft.dockerBinding == nil
                         ? L10n.text("已按当前连接机器上传到私有临时目录，不自动回车。若终端内又 SSH 到其他主机、进入容器或切换用户，此路径不一定可读，请改用实际目标连接。临时文件可能被系统清理，需要长期保留时请移动到工作目录。")
                         : L10n.text("附件位于已确认容器的私有目录，使用已核对用户读回验证。绑定仅在当前 Docker 进程与容器未变化时复用；容器内再 SSH 或切换用户不会自动穿透。"))
                        .font(.caption).foregroundStyle(.secondary)
                    if draft.result != nil {
                        Button(L10n.text("清理本批附件…"), role: .destructive) {
                            if confirm(L10n.text("清理本批附件？"), L10n.text("Agent 之后将无法读取这些路径，源文件不受影响。")) { Task { await draft.deleteUploaded() } }
                        }.disabled(draft.busy)
                    }
                }.padding(18).frame(width: 400)
            }
            Button { draft.dispose(); dismiss() } label: { Image(systemName: "xmark").frame(width: 24, height: 28).contentShape(Rectangle()) }.disabled(draft.inserting).help(L10n.text("关闭附件状态"))
        }.buttonStyle(.borderless).padding(.horizontal, 18).padding(.vertical, 10).background(.teal.opacity(0.06))
            .sheet(isPresented: $draft.showContainerPicker) {
                if let selection = draft.containerSelection { ContainerAttachmentPicker(draft: draft, selection: selection) }
            }
    }
    @ViewBuilder private func timingText(_ summary: String?) -> some View {
        if let summary { Text(summary).font(.system(size: 10).monospacedDigit()).foregroundStyle(.tertiary).lineLimit(2).textSelection(.enabled) }
    }
}
