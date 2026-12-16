import AppKit
import SwiftUI
import UniformTypeIdentifiers
import QuickLookUI
import WorkbenchCore
import OpenSSHBackend

/// 把一段文本写入终端输入行（不回车）：tmux 经 paste-buffer 写入核对过的窗格；Docker 容器先复核前台进程；
/// 其余（本机、SSH、Zellij、herdr、Windows）作为一次括号粘贴写入本终端。
enum TerminalTextDelivery {
    @MainActor static func write(_ text: String, session: TerminalSession, transport: SSHTransport, tmuxTarget: TmuxTarget?, docker: LocalDockerTerminal?) async throws {
        if let docker, let tmuxID = session.tmuxID {
            let service = TmuxService(transport: transport, host: docker.host)
            try await Task.detached { try service.pasteDocker(text, session: tmuxID, expected: docker) }.value
        } else if let tmuxID = session.tmuxID {
            let service = TmuxService(transport: transport, host: session.host)
            let target: TmuxTarget
            if let tmuxTarget { target = tmuxTarget } else { target = try await Task.detached { try service.target(session: tmuxID) }.value }
            try await Task.detached { try service.paste(text, session: tmuxID, expected: target) }.value
        } else {
            if let docker {
                let shellPID = session.host == nil && !session.inMultiplexer ? session.terminal.process.shellPid : nil
                let herdr = session.multiplexer?.kind == .herdr ? session.multiplexer?.session : nil
                let current = try await Task.detached { () -> LocalDockerTerminal? in
                    if let herdr { return try MultiplexerService(kind: .herdr, transport: transport, host: docker.host).herdrDockerTerminal(session: herdr) }
                    return try shellPID.flatMap { try LocalDockerTerminal.local(shellPID: $0) }
                }.value
                guard current == docker else { throw WorkbenchError.message(L10n.text("Docker 进程已变化，请重新确认容器。")) }
            }
            guard session.terminal.process.running else { throw WorkbenchError.message(L10n.text("终端进程已结束，未发送。")) }
            session.terminal.sendAttachmentReference(text)
        }
    }
    /// 发送回车（仅“发送并回车”）。tmux 经 send-keys 发到原窗格，其他直接写入。
    @MainActor static func enter(session: TerminalSession, transport: SSHTransport) async throws {
        if let tmuxID = session.tmuxID {
            let service = TmuxService(transport: transport, host: session.host)
            _ = try await Task.detached { try service.execute("send-keys -t \(RemotePath.quote(tmuxID)) Enter", cancellation: CancellationFlag(), timeout: 10) }.value.checked()
        } else {
            session.terminal.process.send(data: [13][...])
        }
    }
}

/// 一个终端窗格的可视化输入框。草稿实时写回 AppStore（按终端 ID 保存，重启后保留）。
@MainActor
final class TerminalComposer: ObservableObject {
    @Published var expanded = false
    @Published var draft: ComposerDraft { didSet { if draft != oldValue { store?.updateComposerDraft(sessionID, draft) } } }
    @Published private(set) var sending = false
    @Published private(set) var stage = ""
    @Published var failure: String?
    /// 编辑区高度占窗格的比例（0.15–0.7）。
    @Published var heightRatio: CGFloat = 0.26
    /// 发送时上传附件所用的任务；容器选择沿用其选择面板。
    @Published var upload: TerminalAttachmentDraft?
    /// 编辑器请求：插入附件标签、聚焦。
    let editor = ComposerEditorBridge()
    let sessionID: UUID
    private weak var store: AppStore?
    private weak var workspace: Workspace?
    private var sendTask: Task<Void, Never>?
    /// 本次编辑中被删掉的附件；撤销（⌘Z）恢复标签时一并恢复。
    private var removedAttachments: [Int: ComposerDraft.Attachment] = [:]
    init(session: TerminalSession, store: AppStore, workspace: Workspace) {
        sessionID = session.id; self.store = store; self.workspace = workspace
        draft = store.composerDraft(session.id)
    }
    var stagingRoot: URL? { store.map { $0.paths.root.appendingPathComponent("composer-staging") } }

    func toggle() { expanded ? collapse() : expand() }
    func expand() { expanded = true; DispatchQueue.main.async { [editor] in editor.focus() } }
    func collapse() {
        expanded = false
        guard let workspace, let session = workspace.sessions.first(where: { $0.id == sessionID }) else { return }
        DispatchQueue.main.async { session.terminal.window?.makeFirstResponder(session.terminal) }
    }

    // MARK: 附件
    /// 添加本机文件：每个文件在光标处插入一个标签。剪贴板图片先保存到暂存目录。
    func add(files: [URL]) {
        let usable = files.filter { $0.isFileURL }
        guard !usable.isEmpty else { return }
        guard draft.attachments.count + usable.count <= ComposerDraft.attachmentLimit else { failure = L10n.text("附件不能超过 100 个。"); return }
        var tokens = ""
        for url in usable {
            let values = try? url.resourceValues(forKeys: [.isDirectoryKey, .fileSizeKey, .contentTypeKey])
            let directory = values?.isDirectory == true
            let image = !directory && (values?.contentType?.conforms(to: .image) == true)
            let id = max(draft.nextAttachmentID, (removedAttachments.keys.max() ?? 0) + 1)
            draft.attachments.append(.init(id: id, path: url.standardizedFileURL.path, name: url.lastPathComponent, isImage: image, isDirectory: directory, size: UInt64(values?.fileSize ?? 0)))
            tokens += ComposerDraft.token(id) + " "
        }
        failure = nil
        editor.insert(tokens)
    }
    func add(image data: Data) {
        guard let root = stagingRoot else { return }
        do {
            let payload = try TerminalAttachmentIntake.materialize(.png(data), stagingRoot: root)
            add(files: payload.files)
        } catch { failure = error.localizedDescription }
    }
    /// 从剪贴板读取图片或 Finder 文件；没有时返回 false，交给文本粘贴。
    func paste(from pasteboard: NSPasteboard) -> Bool {
        do {
            guard let source = try TerminalAttachmentIntake.capture(pasteboard) ?? Self.otherImage(pasteboard) else { return false }
            switch source {
            case .files(let files): add(files: files)
            case .png(let data), .raster(let data):
                guard let root = stagingRoot else { return true }
                let payload = try TerminalAttachmentIntake.materialize(source, stagingRoot: root)
                _ = data; add(files: payload.files)
            }
        } catch { failure = error.localizedDescription }
        return true
    }
    /// 其他图片格式（如部分截图工具只放 JPEG）：用系统解码后按 TIFF 交给附件流程转成 PNG。
    private static func otherImage(_ pasteboard: NSPasteboard) -> TerminalAttachmentIntake.Source? {
        guard pasteboard.availableType(from: NSImage.imageTypes.map { NSPasteboard.PasteboardType($0) }) != nil,
              let image = NSImage(pasteboard: pasteboard), let tiff = image.tiffRepresentation else { return nil }
        return .raster(tiff)
    }
    func chooseFiles() {
        let panel = NSOpenPanel(); panel.allowsMultipleSelection = true; panel.canChooseDirectories = true; panel.prompt = L10n.text("添加到输入框")
        if panel.runModal() == .OK { add(files: panel.urls) }
    }
    func remove(_ id: Int) {
        draft.remove(id); editor.reload(draft.text)
    }
    func missing(_ attachment: ComposerDraft.Attachment) -> Bool { !FileManager.default.fileExists(atPath: attachment.path) }
    func preview(_ attachment: ComposerDraft.Attachment) { ComposerQuickLook.shared.show(URL(fileURLWithPath: attachment.path)) }
    /// 文本编辑后同步：被删掉标签的附件一起移除；撤销恢复标签时附件也恢复。
    func textChanged(_ text: String) {
        var next = draft; next.text = text
        let referenced = Set(ComposerDraft.referencedIDs(in: text))
        for id in referenced where !next.attachments.contains(where: { $0.id == id }) {
            if let restored = removedAttachments.removeValue(forKey: id) { next.attachments.append(restored) }
        }
        next.attachments.sort { $0.id < $1.id }
        let before = next.attachments
        next.reconcile()
        for attachment in before where !next.attachments.contains(attachment) { removedAttachments[attachment.id] = attachment }
        draft = next
    }
    func restore(_ entry: ComposerHistoryEntry) {
        guard draft.isEmpty || confirm(L10n.text("用最近发送的内容替换当前草稿？"), L10n.text("当前草稿会被替换。")) else { return }
        draft = entry.draft; failure = nil; editor.reload(draft.text)
    }
    func discard() {
        draft = ComposerDraft(); removedAttachments = [:]; editor.reload("")
    }

    // MARK: 发送
    func send(pressEnter: Bool = false) {
        guard !sending, let workspace, let store, let session = workspace.sessions.first(where: { $0.id == sessionID }) else { return }
        do {
            try draft.validate()
            guard session.connected else { throw WorkbenchError.message(L10n.text("终端未连接，草稿已保留。")) }
            if let missing = draft.attachments.first(where: missing) { throw WorkbenchError.message(L10n.text("附件“\(missing.name)”已不存在，请移除后重新添加。")) }
            guard workspace.attachmentDraft?.busy != true else { throw WorkbenchError.message(L10n.text("已有附件任务进行中，请先完成。")) }
        } catch { failure = error.localizedDescription; return }
        let snapshot = draft, connection = session.connectionID
        failure = nil; sending = true
        sendTask = Task { [weak self] in
            guard let self else { return }
            defer { sending = false; stage = ""; upload = nil }
            do {
                var paths: [Int: String] = [:]
                var style = AttachmentPathStyle.posix
                var uploader: TerminalAttachmentDraft?
                if !snapshot.attachments.isEmpty {
                    stage = L10n.text("上传附件…")
                    let uploaded = try await uploadAttachments(snapshot, session: session, workspace: workspace)
                    uploader = uploaded.1
                    style = uploaded.0.style
                    for (attachment, path) in zip(snapshot.attachments, uploaded.0.paths) { paths[attachment.id] = try AttachmentReference.displayPath(path, style: style) }
                }
                guard draft == snapshot else { throw WorkbenchError.message(L10n.text("发送期间草稿被修改，未发送；请检查后重新发送。")) }
                let text = try snapshot.rendered(paths: paths) { AttachmentReference.quote($0, style: style) }
                stage = L10n.text("写入终端…")
                if let uploader { try await uploader.deliver(text, expectedConnection: connection) }
                else {
                    guard session.connected, session.connectionID == connection else { throw WorkbenchError.message(L10n.text("连接已变化，未发送；草稿已保留。")) }
                    try await TerminalTextDelivery.write(text, session: session, transport: store.transport, tmuxTarget: nil, docker: nil)
                }
                if pressEnter { try await TerminalTextDelivery.enter(session: session, transport: store.transport) }
                // 发送成功：清空草稿；暂存图片随“最近发送”保留，超出历史后由 AppStore 清理。
                draft = ComposerDraft(); removedAttachments = [:]; editor.reload("")
                store.recordComposerSend(snapshot)
                collapse()
            } catch is CancellationError {
                failure = L10n.text("已取消发送，草稿已保留。")
            } catch {
                failure = error.localizedDescription
            }
        }
    }
    func cancelSend() { upload?.cancel(); sendTask?.cancel() }
    /// 复用附件流程的目标确认（含 Docker 容器）与上传、回读校验；不自动插入。
    private func uploadAttachments(_ snapshot: ComposerDraft, session: TerminalSession, workspace: Workspace) async throws -> (UploadedAttachments, TerminalAttachmentDraft) {
        let files = snapshot.attachments.map { URL(fileURLWithPath: $0.path) }
        guard Set(files.map(\.lastPathComponent)).count == files.count else {
            throw WorkbenchError.message(L10n.text("附件中有同名文件，请改名或分开发送。"))
        }
        return try await withCheckedThrowingContinuation { continuation in
            var resumed = false
            let draft = TerminalAttachmentDraft(session: session, payload: TerminalAttachmentPayload(files: files, temporaryDirectory: nil), workspace: workspace) { uploaded, owner in
                guard !resumed else { return }; resumed = true
                continuation.resume(returning: (uploaded, owner))
            }
            upload = draft
            // 失败或取消：观察状态，结束等待。
            Task { @MainActor [weak self] in
                while !resumed {
                    if Task.isCancelled || self?.sendTask?.isCancelled == true { draft.cancel() }
                    if let failure = draft.failure, !draft.busy {
                        resumed = true; continuation.resume(throwing: WorkbenchError.message(failure)); return
                    }
                    try? await Task.sleep(for: .milliseconds(100))
                }
            }
        }
    }
}

/// 让 SwiftUI 模型驱动 NSTextView：插入标签、整体替换、聚焦。
@MainActor
final class ComposerEditorBridge {
    weak var textView: ComposerTextView?
    func insert(_ text: String) { textView?.insertToken(text) }
    func reload(_ text: String) { textView?.reload(text) }
    func focus() { if let textView { textView.window?.makeFirstResponder(textView) } }
}

@MainActor
final class ComposerQuickLook: NSObject, QLPreviewPanelDataSource {
    static let shared = ComposerQuickLook()
    private var url: URL?
    func show(_ url: URL) {
        self.url = url
        guard let panel = QLPreviewPanel.shared() else { NSWorkspace.shared.open(url); return }
        panel.dataSource = self; panel.reloadData(); panel.makeKeyAndOrderFront(nil)
    }
    nonisolated func numberOfPreviewItems(in panel: QLPreviewPanel!) -> Int { 1 }
    nonisolated func previewPanel(_ panel: QLPreviewPanel!, previewItemAt index: Int) -> (any QLPreviewItem)! {
        MainActor.assumeIsolated { url as NSURL? }
    }
}
