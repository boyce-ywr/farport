import AppKit
import CryptoKit
import WorkbenchCore
import OpenSSHBackend

/// Windows OpenSSH 真机附件检查：上传、回读校验、目录权限、路径插入不回车，并在真实终端里由 cmd 与 PowerShell 读取插入的路径。
/// 会在目标机器当前用户的临时目录创建并删除 `.farport-attachments-<UUID>`，需要独立的单主机配置和 `SWB_QA_WINDOWS_ATTACHMENTS=1`。
@MainActor
enum WindowsAttachmentChecks {
    static func run(workspace: Workspace, output: URL) async throws {
        let store = workspace.store
        guard store.isTestWorkspace, ProcessInfo.processInfo.environment["SWB_QA_WINDOWS_ATTACHMENTS"] == "1", store.hosts.count == 1, let host = workspace.host else {
            throw WorkbenchError.message("Windows 附件检查需要独立主机配置与 SWB_QA_WINDOWS_ATTACHMENTS=1")
        }
        let transport = store.transport
        guard try await Task.detached(operation: { try HostMonitorService(transport: transport, host: host).detect(cancellation: CancellationFlag()) }).value == .windows else {
            throw WorkbenchError.message("目标不是 Windows，已停止")
        }
        let original = store.automaticallyInsertAttachments
        let fixtures = store.paths.root.appendingPathComponent("windows-attachments-" + UUID().uuidString.lowercased())
        defer {
            store.automaticallyInsertAttachments = original
            workspace.attachmentDraft?.dispose(); workspace.attachmentDraft = nil
            try? FileManager.default.removeItem(at: fixtures)
        }
        // 手动插入：不依赖应用处于前台，也不占用系统剪贴板。
        store.automaticallyInsertAttachments = false
        try FileManager.default.createDirectory(at: fixtures, withIntermediateDirectories: true)
        func fixture(_ name: String, _ data: Data) throws -> URL { let url = fixtures.appendingPathComponent(name); try data.write(to: url); return url }
        func marker() -> String { "FARPORT_CONTENT_" + UUID().uuidString.replacingOccurrences(of: "-", with: "") }
        func digest(_ url: URL) throws -> String { SHA256.hash(data: try Data(contentsOf: url)).map { String(format: "%02X", $0) }.joined() }
        let image = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: 32, pixelsHigh: 32, bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
        let markers = [marker(), marker(), marker()]
        let plain = try fixture("plain-1.txt", Data(markers[0].utf8))
        let spaced = try fixture("带 空格 中文.txt", Data(markers[1].utf8))
        let apostrophe = try fixture("it's.txt", Data(markers[2].utf8))
        let picture = try fixture("clipboard-" + UUID().uuidString.lowercased().prefix(8) + ".png", image.representation(using: .png, properties: [:])!)
        let special = try fixture("it's $HOME `x` %OS%.txt", Data("special".utf8))
        let folder = fixtures.appendingPathComponent("目录 a")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try Data("nested".utf8).write(to: folder.appendingPathComponent("nested 文件.txt"))

        // 文件名不合 Windows 规则时在上传前拒绝，目标机器上不留目录。
        let colon = try fixture("a:b.txt", Data("x".utf8))
        workspace.connect(host)
        guard let session = workspace.selectedTerminal else { throw WorkbenchError.message("Windows 终端未创建") }
        defer { workspace.close(session) }
        try await wait { session.connected && session.terminal.process.running }
        let rejected = try await upload([colon], session: session, workspace: workspace, expectFailure: true)
        guard rejected.failure?.contains("a:b.txt") == true, rejected.result == nil else { throw WorkbenchError.message("含冒号的文件名没有在上传前被拒绝：\(rejected.failure ?? "无错误")") }
        rejected.dispose(); workspace.attachmentDraft = nil
        print("PASS · Windows 真机：不合规文件名在上传前拒绝")

        // 默认 Shell：cmd 会展开 %OS%，PowerShell 原样输出。
        session.terminal.send(txt: "echo FARPORT_%OS%\r")
        try await wait { hasLine("FARPORT_Windows_NT", session: session) || hasLine("FARPORT_%OS%", session: session) }
        let startsInCommandPrompt = hasLine("FARPORT_Windows_NT", session: session)
        if startsInCommandPrompt {
            // cmd：双引号与不加引号的写法可直接使用。
            session.terminal.send(txt: "type ")
            let draft = try await upload([plain, spaced, apostrophe], session: session, workspace: workspace)
            guard let result = draft.result, result.style == .windows, draft.timingSummary()?.contains(L10n.text("确认目标")) == true else { throw WorkbenchError.message("Windows 主机没有按 Windows 路径写法上传") }
            let reference = try AttachmentReference.text(paths: result.paths, style: result.style)
            guard reference.contains("\\plain-1.txt \"") && reference.contains("\\带 空格 中文.txt\" \"") && reference.contains("\\it's.txt\" ") && !reference.contains("/") else { throw WorkbenchError.message("cmd 路径写法不符合预期：\(reference)") }
            await draft.insert()
            try await wait { draft.inserted || draft.failure != nil }
            guard draft.inserted else { throw WorkbenchError.message(draft.failure ?? "附件未插入") }
            try await wait { compact(session).contains(squeeze("type " + reference)) }
            try await Task.sleep(for: .milliseconds(600))
            guard !markers.contains(where: { compact(session).contains($0) }) else { throw WorkbenchError.message("插入路径后不应自动回车") }
            session.terminal.send(txt: "\r")
            try await wait { markers.allSatisfy { compact(session).contains($0) } }
            try await snapshot(session, to: output.deletingPathExtension().appendingPathExtension("cmd.png"))
            try await verifyPrivate(result, host: host, transport: transport)
            try await clean(draft, result: result, host: host, transport: transport, workspace: workspace)
            print("PASS · Windows 真机 cmd：上传回读、目录仅当前用户可访问、插入不回车，回车后 type 读到三个文件（含空格、中文、单引号）")
            session.terminal.send(txt: "powershell -NoLogo -NoProfile\r")
            try await wait { lines(session).contains { $0.hasPrefix("PS ") && $0.hasSuffix(">") } }
            session.terminal.send(txt: "echo FARPORT_%OS%_PS\r")
            try await wait { hasLine("FARPORT_%OS%_PS", session: session) }
        }
        // PowerShell：路径含空格、中文、单引号、$、反引号、% 以及文件夹。
        session.terminal.send(txt: "function fp { foreach ($p in $args) { if (Test-Path -LiteralPath $p -PathType Container) { 'FARPORT_DIR_' + @(Get-ChildItem -LiteralPath $p -Name).Count } else { 'FARPORT_SHA_' + (Get-FileHash -Algorithm SHA256 -LiteralPath $p).Hash } } }\r")
        try await Task.sleep(for: .seconds(1))
        session.terminal.send(txt: "clear\r")
        try await Task.sleep(for: .seconds(1))
        session.terminal.send(txt: "fp ")
        let files = [picture, spaced, apostrophe, special, folder]
        let draft = try await upload(files, session: session, workspace: workspace)
        guard let result = draft.result, result.style == .windows, result.fileCount == 5 else { throw WorkbenchError.message("Windows 主机上传结果不完整") }
        let reference = try AttachmentReference.text(paths: result.paths, style: result.style)
        let expected = try [picture, spaced, apostrophe, special].map { "FARPORT_SHA_" + (try digest($0)) } + ["FARPORT_DIR_1"]
        guard reference.contains("'") && reference.contains("it''s $HOME `x` %OS%.txt'") && reference.contains("\\目录 a\" ") && !reference.contains("\n") else { throw WorkbenchError.message("PowerShell 路径写法不符合预期：\(reference)") }
        guard draft.displayedLocation.contains(":\\") && !draft.displayedLocation.contains("/") else { throw WorkbenchError.message("详情中的路径不是 Windows 写法：\(draft.displayedLocation)") }
        await draft.insert()
        try await wait { draft.inserted || draft.failure != nil }
        guard draft.inserted else { throw WorkbenchError.message(draft.failure ?? "附件未插入") }
        try await wait { compact(session).contains(squeeze("fp " + reference)) }
        try await Task.sleep(for: .milliseconds(600))
        guard !expected.contains(where: { compact(session).contains($0) }) else { throw WorkbenchError.message("插入路径后不应自动回车") }
        try await snapshot(session, to: output.deletingPathExtension().appendingPathExtension("inserted.png"))
        session.terminal.send(txt: "\r")
        try await wait { expected.allSatisfy { compact(session).contains($0) } }
        try await snapshot(session, to: output)
        try await verifyPrivate(result, host: host, transport: transport)
        print("REFERENCE · " + reference)
        print("TIMING · " + (draft.timingSummary() ?? ""))
        try await clean(draft, result: result, host: host, transport: transport, workspace: workspace)
        print("PASS · Windows 真机 PowerShell：图片、文件与文件夹上传并回读校验，插入不回车；回车后 PowerShell 按插入的路径读到相同 SHA-256（含空格、中文、单引号、$、反引号、%）")
        // 可视化输入框：标签换成 Windows 写法的路径，整段一次写入且不回车。
        let note = try fixture("composer note.txt", Data(marker().utf8))
        session.terminal.send(txt: "clear\r")
        try await Task.sleep(for: .seconds(1))
        let composer = workspace.composer(for: session)
        workspace.toggleComposer()
        try await wait { composer.expanded && composer.editor.textView?.window != nil }
        composer.editor.textView?.insertText("fp ", replacementRange: NSRange(location: NSNotFound, length: 0))
        composer.add(files: [note]); composer.add(files: [special])
        try await Task.sleep(for: .milliseconds(300))
        composer.send()
        var composerUpload: TerminalAttachmentDraft?
        try await wait(seconds: 120) { composerUpload = composer.upload ?? composerUpload; return !composer.sending }
        guard composer.failure == nil, composer.draft.isEmpty, let sent = composerUpload?.result, sent.style == .windows else { throw WorkbenchError.message("输入框发送失败：\(composer.failure ?? "没有上传结果")") }
        let composed = "fp " + (try AttachmentReference.text(paths: sent.paths, style: sent.style))
        let composedHashes = try [note, special].map { "FARPORT_SHA_" + (try digest($0)) }
        try await wait { compact(session).contains(squeeze(composed)) }
        try await Task.sleep(for: .milliseconds(600))
        guard !compact(session).contains(composedHashes[0]) else { throw WorkbenchError.message("输入框发送后不应自动回车") }
        session.terminal.send(txt: "\r")
        try await wait { composedHashes.allSatisfy { compact(session).contains($0) } }
        try await snapshot(session, to: output.deletingPathExtension().appendingPathExtension("composer.png"))
        let remaining = try await Task.detached { () -> FileAttributes? in
            let client = try transport.sftp(host); defer { client.close() }
            try client.removeRecursively(sent.directory)
            return try client.statIfExists(sent.directory)
        }.value
        guard remaining == nil else { throw WorkbenchError.message("清理后目标机器仍有输入框上传的附件目录") }
        print("PASS · Windows 真机输入框：附件标签换成 Windows 路径，整段写入 PowerShell 且不回车；回车后读到相同 SHA-256")
        print("PASS · Windows 真机附件：默认 Shell 为 \(startsInCommandPrompt ? "cmd" : "PowerShell")；清理后目标机器不留附件目录")
        if ProcessInfo.processInfo.environment["SWB_QA_WINDOWS_HERDR"] == "1" {
            workspace.close(session)
            try await checkHerdr(workspace: workspace, host: host, files: [picture, spaced, special, folder], output: output.deletingPathExtension().appendingPathExtension("herdr.png"))
        }
    }
    /// Windows 主机上的 herdr 会话：附件写到 Windows 主机，路径经 herdr 送进聚焦窗格。只新建并删除随机 farport-test-* 会话。
    private static func checkHerdr(workspace: Workspace, host: HostProfile, files: [URL], output: URL) async throws {
        let transport = workspace.store.transport
        let service = MultiplexerService(kind: .herdr, transport: transport, host: host)
        guard case .available = try await Task.detached(operation: { try service.availability() }).value else { throw WorkbenchError.message("目标机器没有可用的 herdr") }
        let name = "farport-test-" + UUID().uuidString.prefix(8).lowercased()
        func running() async -> Bool { ((try? await Task.detached { try service.sessions() }.value) ?? []).contains { $0.name == name && $0.running } }
        workspace.attachMultiplexer(host, attachment: MultiplexerAttachment(kind: .herdr, session: name, create: true))
        guard let session = workspace.selectedTerminal, session.multiplexer?.session == name else { throw WorkbenchError.message("Windows herdr 标签未创建") }
        do {
            var ready = false
            for _ in 0..<120 where !ready { ready = session.connected && session.terminal.process.running; if ready { ready = await running() }; if !ready { try await Task.sleep(for: .milliseconds(500)) } }
            guard ready else { throw WorkbenchError.message("Windows herdr 会话未就绪") }
            try await Task.sleep(for: .seconds(2))
            session.terminal.send(txt: "echo FARPORT_%OS%\r")
            try await wait { lines(session).contains { $0.contains("FARPORT_Windows_NT") || ($0.contains("FARPORT_%OS%") && !$0.contains("echo")) } }
            if lines(session).contains(where: { $0.contains("FARPORT_Windows_NT") }) {
                session.terminal.send(txt: "powershell -NoLogo -NoProfile\r")
                try await wait { lines(session).contains { $0.contains("PS C:\\") } }
            }
            session.terminal.send(txt: "function fq { foreach ($p in $args) { if (Test-Path -LiteralPath $p -PathType Container) { 'D_' + @(Get-ChildItem -LiteralPath $p -Name).Count } else { 'S_' + (Get-FileHash -Algorithm SHA256 -LiteralPath $p).Hash.Substring(0, 24) } } }\r")
            try await Task.sleep(for: .seconds(1))
            session.terminal.send(txt: "clear\r")
            try await Task.sleep(for: .seconds(1))
            session.terminal.send(txt: "fq ")
            let draft = try await upload(files, session: session, workspace: workspace)
            guard let result = draft.result, result.style == .windows, draft.dockerBinding == nil else { throw WorkbenchError.message("Windows herdr 窗格的附件没有写到 Windows 主机") }
            let expected = try files.dropLast().map { "S_" + SHA256.hash(data: try Data(contentsOf: $0)).map { String(format: "%02X", $0) }.joined().prefix(24) } + ["D_1"]
            await draft.insert()
            try await wait { draft.inserted || draft.failure != nil }
            guard draft.inserted else { throw WorkbenchError.message(draft.failure ?? "附件未插入 herdr 窗格") }
            try await wait { lines(session).contains { $0.contains(".farport-attachments-") } }
            try await Task.sleep(for: .milliseconds(800))
            guard !expected.dropLast().contains(where: { value in lines(session).contains { $0.contains(value) } }) else { throw WorkbenchError.message("插入 herdr 窗格后不应自动回车") }
            session.terminal.send(txt: "\r")
            try await wait { expected.allSatisfy { value in lines(session).contains { $0.contains(value) } } }
            try await snapshot(session, to: output)
            print("TIMING · herdr " + (draft.timingSummary() ?? ""))
            try await clean(draft, result: result, host: host, transport: transport, workspace: workspace)
        } catch {
            workspace.close(session)
            _ = try? await Task.detached { try service.kill(session: MultiplexerSession(kind: .herdr, name: name, running: true)) }.value
            throw error
        }
        workspace.close(session)
        try await Task.detached { try service.kill(session: MultiplexerSession(kind: .herdr, name: name, running: true)) }.value
        guard await !running() else { throw WorkbenchError.message("测试用 herdr 会话未删除") }
        print("PASS · Windows 真机 herdr 窗格：附件写到 Windows 主机，路径经 herdr 送进聚焦窗格且不回车；回车后 PowerShell 读到相同 SHA-256；测试会话已删除")
    }
    private static func upload(_ files: [URL], session: TerminalSession, workspace: Workspace, expectFailure: Bool = false) async throws -> TerminalAttachmentDraft {
        workspace.requestAttachments(session: session, payload: TerminalAttachmentPayload(files: files, temporaryDirectory: nil))
        guard let draft = workspace.attachmentDraft else { throw WorkbenchError.message("没有创建附件任务") }
        try await wait(seconds: 120) { (!draft.busy && draft.result != nil) || draft.failure != nil }
        guard expectFailure || (draft.failure == nil && !draft.inserted) else { throw WorkbenchError.message(draft.failure ?? "手动策略未保持") }
        return draft
    }
    /// 专用目录关闭了继承且只有当前用户一条规则；其中的文件继承这一条。
    private static func verifyPrivate(_ result: UploadedAttachments, host: HostProfile, transport: SSHTransport) async throws {
        let directory = try AttachmentReference.displayPath(result.directory, style: result.style)
        let file = try AttachmentReference.displayPath(result.paths[0], style: result.style)
        let script = """
        $ProgressPreference = 'SilentlyContinue'
        $me = [System.Security.Principal.WindowsIdentity]::GetCurrent().User
        $out = foreach ($path in \(WindowsAttachmentPath.powershellLiteral(directory)), \(WindowsAttachmentPath.powershellLiteral(file))) {
            $acl = Get-Acl -LiteralPath $path
            $rules = @($acl.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier]))
            '' + $acl.AreAccessRulesProtected + '/' + $rules.Count + '/' + @($rules | Where-Object { $_.IdentityReference -ne $me -or $_.AccessControlType -ne 'Allow' }).Count
        }
        [Console]::Out.Write('FARPORT_ACL:' + ($out -join ',') + ':END')
        """
        let text = try await Task.detached { try transport.run(host, command: HostMonitorService.powershell(script)).checked().text }.value
        guard text.contains("FARPORT_ACL:True/1/0,False/1/0:END") else { throw WorkbenchError.message("附件目录不是仅当前用户可访问：\(text)") }
    }
    private static func clean(_ draft: TerminalAttachmentDraft, result: UploadedAttachments, host: HostProfile, transport: SSHTransport, workspace: Workspace) async throws {
        await draft.deleteUploaded()
        guard draft.result == nil, draft.failure == nil else { throw WorkbenchError.message(draft.failure ?? "附件未清理") }
        let remaining = try await Task.detached { let client = try transport.sftp(host); defer { client.close() }; return try client.statIfExists(result.directory) }.value
        guard remaining == nil else { throw WorkbenchError.message("清理后目标机器仍有附件目录") }
        draft.dispose(); workspace.attachmentDraft = nil
    }
    /// 终端由 Metal 绘制，视图缓存截不到内容：优先按窗口编号调用 screencapture，并另存一份终端文字。
    private static func snapshot(_ session: TerminalSession, to url: URL) async throws {
        try await Task.sleep(for: .milliseconds(400))
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try lines(session).joined(separator: "\n").trimmingCharacters(in: .newlines).write(to: url.deletingPathExtension().appendingPathExtension("txt"), atomically: true, encoding: .utf8)
        guard let window = session.terminal.window else { return }
        let capture = try? ProcessRunner.run(executable: "/usr/sbin/screencapture", arguments: ["-x", "-o", "-l", String(window.windowNumber), url.path], timeout: 10)
        if capture?.status == 0, FileManager.default.fileExists(atPath: url.path) { return }
        guard let content = window.contentView, let bitmap = content.bitmapImageRepForCachingDisplay(in: content.bounds) else { return }
        content.cacheDisplay(in: content.bounds, to: bitmap)
        try bitmap.representation(using: .png, properties: [:])?.write(to: url)
    }
    private static func squeeze(_ text: String) -> String { text.filter { !$0.isWhitespace } }
    /// 屏幕文字去掉全部空白后的内容；长路径折行不影响比较。
    private static func compact(_ session: TerminalSession) -> String {
        let screen = session.terminal.getTerminal()
        return squeeze((0..<screen.rows).compactMap { screen.getLine(row: $0)?.translateToString(trimRight: true, skipNullCellsFollowingWide: true) }.joined())
    }
    private static func lines(_ session: TerminalSession) -> [String] {
        let screen = session.terminal.getTerminal()
        return (0..<screen.rows).compactMap { screen.getLine(row: $0)?.translateToString(trimRight: true, skipNullCellsFollowingWide: true).trimmingCharacters(in: .whitespacesAndNewlines) }
    }
    private static func hasLine(_ value: String, session: TerminalSession) -> Bool { lines(session).contains(value) }
    private static func wait(seconds: TimeInterval = 40, line: UInt = #line, _ condition: () -> Bool) async throws {
        let deadline = Date().addingTimeInterval(seconds)
        while !condition() { guard Date() < deadline else { throw WorkbenchError.message("Windows 附件检查超时：\(line)") }; try await Task.sleep(for: .milliseconds(100)) }
    }
}
