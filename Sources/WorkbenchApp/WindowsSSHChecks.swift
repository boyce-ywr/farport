import AppKit
import WorkbenchCore
import OpenSSHBackend

@MainActor
enum WindowsSSHChecks {
    static func run(workspace: Workspace, output: URL) async throws {
        guard workspace.store.isTestWorkspace, ProcessInfo.processInfo.environment["SWB_QA_WINDOWS_READONLY"] == "1", workspace.store.hosts.count == 1, let host = workspace.host else { throw WorkbenchError.message("Windows 检查需要独立主机配置与只读标记") }
        let transport = workspace.store.transport
        let detected = try await Task.detached { try HostMonitorService(transport: transport, host: host).detect(cancellation: CancellationFlag()) }.value
        guard detected == .windows else { throw WorkbenchError.message("目标不是 Windows，已停止") }
        let connection = try await Task.detached { try transport.testConnection(host) }.value
        guard connection.sftpAvailable else { throw WorkbenchError.message("Windows SFTP 未通过") }
        let failure = try await Task.detached { try transport.run(host, command: "true") }.value
        guard failure.status != 0, !failure.error.contains("�"), failure.error.contains("true") else { throw WorkbenchError.message("Windows 原始错误仍未正确解码") }
        let model = TmuxModel(host: host, store: workspace.store)
        await model.refresh()
        func unsupported(_ tool: String) -> String { L10n.text("当前 SSH 使用 Windows 原生 Shell，不能直接管理 \(tool)。请打开普通终端；如需 \(tool)，请连接已配置的 Linux 或 WSL SSH 服务。") }
        guard model.errorMessage == unsupported("tmux") else { throw WorkbenchError.message("Windows tmux 未显示明确的能力说明") }
        let zellij = await Task.detached { () -> String? in
            do { _ = try MultiplexerService(kind: .zellij, transport: transport, host: host).availability(); return nil } catch { return error.localizedDescription }
        }.value
        guard zellij == unsupported("Zellij") else { throw WorkbenchError.message("Windows Zellij 提示未写明 Zellij：\(zellij ?? "无错误")") }
        // herdr 支持 Windows：经 PowerShell 检测，结果应为已安装或未安装，而不是 POSIX Shell 提示。
        let herdrService = MultiplexerService(kind: .herdr, transport: transport, host: host)
        let herdr = try await Task.detached { try herdrService.availability() }.value
        var herdrRunning: MultiplexerSession?, herdrWorkspace = ""
        if case .available = herdr {
            let sessions = try await Task.detached { try herdrService.sessions() }.value
            herdrRunning = sessions.first(where: \.running)
            if let running = herdrRunning {
                let panes = try await Task.detached { try herdrService.panes(of: [running]) }.value
                guard let pane = panes.first else { throw WorkbenchError.message("Windows herdr 运行中会话未读到窗格") }
                herdrWorkspace = pane.group.components(separatedBy: " · ").first ?? ""
                _ = try await Task.detached { try herdrService.herdrFocusedPane(session: running.name) }.value
            }
        }
        workspace.connect(host)
        guard let session = workspace.selectedTerminal else { throw WorkbenchError.message("Windows 终端未创建") }
        defer { workspace.close(session) }
        try await wait { session.connected && session.terminal.process.running }
        let marker = "FARPORT_WINDOWS_" + UUID().uuidString.replacingOccurrences(of: "-", with: "")
        session.terminal.send(txt: "echo \(marker)\r")
        try await wait { hasLine(marker, session: session) }
        session.terminal.send(txt: "echo 中文输入输出验证\r")
        try await wait { hasLine("中文输入输出验证", session: session) }
        // herdr 已有运行中会话时：只附着进入，关闭标签只断开客户端，会话继续运行；不新建、不停止。
        if let running = herdrRunning {
            workspace.attachMultiplexer(host, attachment: MultiplexerAttachment(kind: .herdr, session: running.name))
            guard let herdrTerminal = workspace.selectedTerminal, herdrTerminal.multiplexer?.kind == .herdr else { throw WorkbenchError.message("Windows herdr 标签未创建") }
            try await wait { herdrTerminal.connected && herdrTerminal.terminal.process.running }
            // herdr 界面绘出后，侧栏会显示该会话的工作区名称。
            try await wait { nonEmptyLines(herdrTerminal) >= 3 && (herdrWorkspace.isEmpty || screenText(herdrTerminal).contains(herdrWorkspace)) }
            try await Task.sleep(for: .seconds(2))
            guard herdrTerminal.terminal.process.running else { throw WorkbenchError.message("Windows herdr 附着后进程已退出") }
            if let content = herdrTerminal.terminal.window?.contentView, let bitmap = content.bitmapImageRepForCachingDisplay(in: content.bounds) {
                content.cacheDisplay(in: content.bounds, to: bitmap)
                try FileManager.default.createDirectory(at: output.deletingLastPathComponent(), withIntermediateDirectories: true)
                try bitmap.representation(using: .png, properties: [:])?.write(to: output.deletingPathExtension().appendingPathExtension("herdr.png"))
            }
            workspace.close(herdrTerminal)
            try await Task.sleep(for: .seconds(2))
            guard try await Task.detached(operation: { try herdrService.sessions() }).value.contains(where: { $0.name == running.name && $0.running }) else { throw WorkbenchError.message("Windows herdr 关闭标签后会话不在运行") }
            print("PASS · Windows 真机 herdr：PowerShell 读取会话、窗格与聚焦窗格，终端经 PowerShell 进入会话，关闭标签后会话继续运行")
        }
        print("PASS · Windows 真机：连接探测、SFTP、原生终端实际命令与中文输入输出、CP936 错误、tmux/Zellij 能力说明、herdr 经 PowerShell 检测；未改远端配置")
        if let content = session.terminal.window?.contentView, let bitmap = content.bitmapImageRepForCachingDisplay(in: content.bounds) {
            content.cacheDisplay(in: content.bounds, to: bitmap)
            try FileManager.default.createDirectory(at: output.deletingLastPathComponent(), withIntermediateDirectories: true)
            try bitmap.representation(using: .png, properties: [:])?.write(to: output)
        }
        workspace.page = .tmux
        try await Task.sleep(for: .seconds(herdrRunning == nil ? 1 : 8))
        if let content = NSApp.windows.first(where: { $0.isVisible && $0.contentView != nil })?.contentView,
           let bitmap = content.bitmapImageRepForCachingDisplay(in: content.bounds) {
            content.cacheDisplay(in: content.bounds, to: bitmap)
            try bitmap.representation(using: .png, properties: [:])?.write(to: output.deletingPathExtension().appendingPathExtension("tmux.png"))
        }
    }
    private static func screenText(_ session: TerminalSession) -> String {
        let screen = session.terminal.getTerminal()
        return (0..<screen.rows).compactMap { screen.getLine(row: $0)?.translateToString(trimRight: true, skipNullCellsFollowingWide: true) }.joined(separator: "\n")
    }
    private static func nonEmptyLines(_ session: TerminalSession) -> Int {
        let screen = session.terminal.getTerminal()
        return (0..<screen.rows).filter { !(screen.getLine(row: $0)?.translateToString(trimRight: true, skipNullCellsFollowingWide: true).trimmingCharacters(in: .whitespaces).isEmpty ?? true) }.count
    }
    private static func hasLine(_ value: String, session: TerminalSession) -> Bool {
        let screen = session.terminal.getTerminal()
        return (0..<screen.rows).contains { screen.getLine(row: $0)?.translateToString(trimRight: true, skipNullCellsFollowingWide: true).trimmingCharacters(in: .whitespacesAndNewlines) == value }
    }
    private static func wait(line: UInt = #line, _ condition: () -> Bool) async throws {
        let deadline = Date().addingTimeInterval(30)
        while !condition() { guard Date() < deadline else { throw WorkbenchError.message("Windows 终端回归超时：\(line)") }; try await Task.sleep(for: .milliseconds(100)) }
    }
}
