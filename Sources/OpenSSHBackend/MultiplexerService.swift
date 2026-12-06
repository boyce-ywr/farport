import Foundation
import WorkbenchCore

/// Zellij 与 herdr 的会话层服务（列出、窗格、新建、重命名、结束、进入命令）；tmux 只用其安装检测，会话操作仍走 `TmuxService`。
/// 本机与远端共用同一段 POSIX Shell：先发现可执行文件，再执行命令；找不到时退出码 127。
public struct MultiplexerService: Sendable {
    public enum Availability: Equatable, Sendable {
        case missing
        case outdated(String)
        case available(String)
    }
    public let kind: MultiplexerKind
    public let transport: SSHTransport
    public let host: HostProfile?
    public init(kind: MultiplexerKind, transport: SSHTransport, host: HostProfile?) {
        self.kind = kind; self.transport = transport; self.host = host
    }

    public static let executableReference = "\"$farport_mux_executable\""
    /// 发现可执行文件的 Shell 片段。非登录 exec 通道的 PATH 通常不含 Homebrew、~/.local/bin 与 ~/.cargo/bin，这里追加而不前置，已有 PATH 优先。
    public static func script(_ kind: MultiplexerKind, _ command: String) -> String {
        let name = kind.executableName
        return """
        PATH="${PATH:-/usr/bin:/bin}:/opt/homebrew/bin:/usr/local/bin:/opt/local/bin:$HOME/.local/bin:$HOME/.cargo/bin"; export PATH
        farport_mux_executable=$(command -v \(name) 2>/dev/null || :)
        case "$farport_mux_executable" in /*) ;; *) farport_mux_executable= ;; esac
        if [ -z "$farport_mux_executable" ] || [ ! -x "$farport_mux_executable" ]; then
            printf '%s\\n' 'Farport: 未找到可执行的 \(name)；已检查 PATH、Homebrew、~/.local/bin 与 ~/.cargo/bin。' >&2
            exit 127
        fi
        \(command)
        """
    }
    public static func wrap(_ kind: MultiplexerKind, _ command: String) -> String { "/bin/sh -c " + RemotePath.quote(script(kind, command)) }
    /// 终端标签中执行的附着命令（不含 `/bin/sh -c`）。
    public static func attachScript(_ attachment: MultiplexerAttachment) -> String {
        let name = RemotePath.quote(attachment.session), exe = executableReference
        switch (attachment.kind, attachment.create) {
        case (.zellij, false): return script(.zellij, "exec \(exe) attach \(name)")
        case (.zellij, true): return script(.zellij, "exec \(exe) attach -c \(name)")
        case (.herdr, false): return script(.herdr, "exec \(exe) session attach \(name)")
        case (.herdr, true): return script(.herdr, "exec \(exe) --session \(name)")
        case (.tmux, _): return script(.tmux, "exec \(exe) attach-session -t \(name)")
        }
    }
    public static func localAttachScript(_ attachment: MultiplexerAttachment) -> String {
        guard attachment.kind == .herdr else { return attachScript(attachment) }
        let session = RemotePath.quote(attachment.session)
        return script(.herdr, """
        \(executableReference) --session \(session) remote-client-bridge </dev/null >/dev/null || exit $?
        VSCODE_IPC_HOOK_CLI="${VSCODE_IPC_HOOK_CLI-}" exec \(executableReference) --session \(session) client
        """)
    }
    /// Windows 原生 Shell 上的 herdr（仅 herdr 支持 Windows）：PowerShell 前置段先从 PATH、再从官方安装目录发现 herdr.exe，找不到时退出码 127。
    /// `farport_herdr 参数…` 运行 herdr 并把输出统一以 UTF-8 写出，退出码存入 `$farport_code`。
    static let windowsPrelude = #"""
    $ProgressPreference = 'SilentlyContinue'
    [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
    $farport_mux = Get-Command herdr.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty Source
    if (-not $farport_mux -and $env:LOCALAPPDATA) {
        $farport_candidate = Join-Path $env:LOCALAPPDATA 'Programs\Herdr\bin\herdr.exe'
        if (Test-Path -LiteralPath $farport_candidate -PathType Leaf) { $farport_mux = $farport_candidate }
    }
    if (-not $farport_mux) {
        [Console]::Error.WriteLine('Farport: 未找到可执行的 herdr；已检查 PATH 与 %LOCALAPPDATA%\Programs\Herdr\bin。')
        exit 127
    }
    $global:farport_code = 0
    function farport_herdr {
        $farport_all = @(& $farport_mux @args 2>&1)
        $global:farport_code = $LASTEXITCODE
        $farport_err = @($farport_all | Where-Object { $_ -is [System.Management.Automation.ErrorRecord] } | ForEach-Object { $_.Exception.Message })
        $farport_out = @($farport_all | Where-Object { $_ -isnot [System.Management.Automation.ErrorRecord] })
        if ($farport_out.Count) { [Console]::Out.Write(($farport_out -join "`n") + "`n") }
        if ($farport_err.Count) { [Console]::Error.Write(($farport_err -join "`n") + "`n") }
    }
    """#
    static func windowsScript(_ body: String) -> String { windowsPrelude + "\n" + body }
    /// PowerShell 单引号字面量。
    static func powershellQuote(_ value: String) -> String { "'" + value.replacingOccurrences(of: "'", with: "''") + "'" }
    /// 运行一次 herdr 并以其退出码结束。
    static func windowsInvoke(_ arguments: [String]) -> String { "farport_herdr " + arguments.map(powershellQuote).joined(separator: " ") + "\nexit $global:farport_code" }
    /// Windows 终端标签中执行的 herdr 附着脚本：直接运行 herdr，让其占用 SSH 分配的终端。
    public static func windowsAttachScript(_ attachment: MultiplexerAttachment) -> String {
        let name = powershellQuote(attachment.session)
        return windowsScript((attachment.create ? "& $farport_mux --session \(name)" : "& $farport_mux session attach \(name)") + "\nexit $LASTEXITCODE")
    }
    public static var localHerdrExecutable: String? {
        let directories = (ProcessInfo.processInfo.environment["PATH"] ?? "").split(separator: ":").map(String.init) + ["/opt/homebrew/bin", "/usr/local/bin", "/opt/local/bin", NSHomeDirectory() + "/.local/bin", NSHomeDirectory() + "/.cargo/bin"]
        return directories.filter { $0.hasPrefix("/") }.map { $0 + "/herdr" }.first { FileManager.default.isExecutableFile(atPath: $0) }
    }
    public static func windowsClipboardLaunch(_ attachment: MultiplexerAttachment, host: HostProfile, transport: SSHTransport, localExecutable: String) throws -> TerminalProcessLaunch {
        try MultiplexerKind.herdr.validateSessionName(attachment.session)
        let name = powershellQuote("--session " + attachment.session + " remote-client-bridge")
        let remote = HostMonitorService.powershell(windowsScript("""
        $process = Start-Process -FilePath $farport_mux -ArgumentList \(name) -NoNewWindow -PassThru -ErrorAction Stop
        $null = $process.Handle
        $process.WaitForExit()
        exit $process.ExitCode
        """))
        let packaged = Bundle.main.resourceURL?.appendingPathComponent("SSHWorkbench_OpenSSHBackend.bundle")
        let bundle = packaged.flatMap { Bundle(url: $0) } ?? Bundle.module
        guard let helper = bundle.url(forResource: "herdr-client.pl", withExtension: nil, subdirectory: "Resources") else { throw CocoaError(.fileNoSuchFile) }
        let identity = String(decoding: try JSONEncoder().encode([host.id.uuidString, attachment.session]), as: UTF8.self)
        let arguments = [helper.path, localExecutable, identity] + (try transport.options(for: host)) + ["-T", host.address, remote]
        return TerminalProcessLaunch(executable: "/usr/bin/perl", arguments: arguments, environment: isolatedEnvironment(transport.environment(for: host)))
    }
    /// 本机终端与命令不继承外层多路复用器的环境变量，避免工具误判为嵌套会话。
    public static func isolatedEnvironment(_ environment: [String: String]) -> [String: String] {
        environment.filter { key, _ in !(key == "TMUX" || key == "TMUX_PANE" || key.hasPrefix("ZELLIJ") || key.hasPrefix("HERDR_")) }
    }

    /// `windows` 为 Windows 原生 Shell 上等价的 PowerShell 片段（仅 herdr 提供）；为 nil 时 Windows 主机提示不支持。
    /// Windows 输出的换行统一为 `\n`。
    func run(_ command: String, windows: String? = nil, cancellation: CancellationFlag, timeout: TimeInterval = 20) throws -> CommandResult {
        if let host {
            if let windows, try !transport.supportsPosixShell(host, cancellation: cancellation), transport.usesWindowsShell(host) {
                let result = try transport.run(host, command: HostMonitorService.powershell(Self.windowsScript(windows)), cancellation: cancellation, timeout: timeout)
                let text = result.text.replacingOccurrences(of: "\r\n", with: "\n")
                return CommandResult(output: Data(text.utf8), error: result.error.replacingOccurrences(of: "\r\n", with: "\n").trimmingCharacters(in: .newlines), status: result.status)
            }
            try transport.requirePosixShell(host, tool: kind.title, cancellation: cancellation)
            return try transport.run(host, command: Self.wrap(kind, command), cancellation: cancellation, timeout: timeout)
        }
        let configuration = try LocalShellConfiguration()
        return try ProcessRunner.run(executable: "/bin/sh", arguments: ["-c", Self.script(kind, command)], environment: Self.isolatedEnvironment(configuration.environment),
                                     cancellation: cancellation, timeout: timeout, currentDirectory: URL(fileURLWithPath: NSHomeDirectory()))
    }

    public func availability(cancellation: CancellationFlag = CancellationFlag()) throws -> Availability {
        let result = try run("\(Self.executableReference) " + (kind == .tmux ? "-V" : "--version"), windows: kind == .herdr ? Self.windowsInvoke(["--version"]) : nil, cancellation: cancellation, timeout: 15)
        if result.status == 127 { return .missing }
        let text = try result.checked().text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let version = MultiplexerKind.parseVersion(text) else { return .outdated(text) }
        let label = "\(version.0).\(version.1)"
        return kind.supports(version: version) ? .available(text) : .outdated(label)
    }

    public func sessions(cancellation: CancellationFlag = CancellationFlag()) throws -> [MultiplexerSession] {
        let exe = Self.executableReference
        switch kind {
        case .zellij:
            let result = try run("\(exe) list-sessions -n", cancellation: cancellation)
            if result.status != 0, (result.text + result.error).contains("No active zellij sessions") { return [] }
            return MultiplexerParsing.zellijSessions(try result.checked().text)
        case .herdr:
            return MultiplexerParsing.herdrSessions(try run("\(exe) session list --json", windows: Self.windowsInvoke(["session", "list", "--json"]), cancellation: cancellation).checked().text)
        case .tmux: return []
        }
    }

    /// 一次往返读取所有运行中会话的窗格；单个会话读取失败时该会话无窗格，不影响其他会话。
    public func panes(of sessions: [MultiplexerSession], cancellation: CancellationFlag = CancellationFlag()) throws -> [MultiplexerPane] {
        let running = sessions.filter(\.running)
        guard !running.isEmpty else { return [] }
        let exe = Self.executableReference
        let marker = "__FARPORT_MUX_\(UUID().uuidString)__"
        let commands = running.enumerated().map { index, session -> String in
            let name = RemotePath.quote(session.name)
            switch kind {
            case .zellij: return "printf '\\n%s %s\\n' \(marker) \(index); \(exe) --session \(name) action list-panes --json 2>/dev/null"
            default: return "printf '\\n%s %s\\n' \(marker) \(index); \(exe) --session \(name) workspace list 2>/dev/null; printf '\\n%s-\\n' \(marker); \(exe) --session \(name) pane list 2>/dev/null"
            }
        }.joined(separator: "; ")
        // Windows（仅 herdr）：同样的分隔标记，单个会话失败不影响其他会话。
        let windows = kind != .herdr ? nil : running.enumerated().map { index, session -> String in
            let name = Self.powershellQuote(session.name)
            return "[Console]::Out.Write(\"`n\(marker) \(index)`n\")\nfarport_herdr --session \(name) workspace list\n[Console]::Out.Write(\"`n\(marker)-`n\")\nfarport_herdr --session \(name) pane list"
        }.joined(separator: "\n") + "\nexit 0"
        let output = try run(commands + "; :", windows: windows, cancellation: cancellation, timeout: 30).checked().text
        var result: [MultiplexerPane] = []
        for chunk in output.components(separatedBy: "\n" + marker + " ").dropFirst() {
            guard let newline = chunk.firstIndex(of: "\n"), let index = Int(chunk[..<newline]), running.indices.contains(index) else { continue }
            let body = String(chunk[chunk.index(after: newline)...]), session = running[index].name
            if kind == .zellij { result += MultiplexerParsing.zellijPanes(body, session: session) }
            else {
                let parts = body.components(separatedBy: "\n" + marker + "-\n")
                if parts.count == 2 { result += MultiplexerParsing.herdrPanes(workspaces: parts[0], panes: parts[1], session: session) ?? [] }
            }
        }
        return result
    }

    /// Zellij 可后台创建；herdr 没有可靠的后台创建方式，由终端标签执行 `herdr --session` 创建。
    public var createsInBackground: Bool { kind == .zellij }
    public func createDetached(name: String, cancellation: CancellationFlag = CancellationFlag()) throws -> MultiplexerSession {
        try kind.validateSessionName(name)
        guard createsInBackground else { throw WorkbenchError.message(L10n.text("\(kind.title) 需在终端中创建会话。")) }
        guard try !sessions(cancellation: cancellation).contains(where: { $0.name == name }) else { throw WorkbenchError.message(L10n.text("已存在同名会话，请换一个名称。")) }
        _ = try run("\(Self.executableReference) attach -b \(RemotePath.quote(name))", cancellation: cancellation).checked()
        guard let session = try sessions(cancellation: cancellation).first(where: { $0.name == name && $0.running }) else {
            throw WorkbenchError.message(L10n.text("新建的 \(kind.title) 会话已不可用，请刷新后重试。"))
        }
        return session
    }
    public func rename(session: String, to name: String, cancellation: CancellationFlag = CancellationFlag()) throws {
        try kind.validateSessionName(name)
        let current = try sessions(cancellation: cancellation)
        guard !current.contains(where: { $0.name == name }) else { throw WorkbenchError.message(L10n.text("已存在同名会话，请换一个名称。")) }
        if kind == .herdr { try renameStoppedHerdr(session: session, to: name, sessions: current, cancellation: cancellation); return }
        _ = try run("\(Self.executableReference) --session \(RemotePath.quote(session)) action rename-session \(RemotePath.quote(name))", cancellation: cancellation).checked()
        // rename-session 返回时改名可能尚未完成；等列表出现新名称、旧名称消失后再返回。
        let deadline = Date().addingTimeInterval(5)
        while true {
            let after = try sessions(cancellation: cancellation)
            if after.contains(where: { $0.name == name && $0.running }), !after.contains(where: { $0.name == session }) {
                Thread.sleep(forTimeInterval: 0.3); return
            }
            guard Date() < deadline else { throw WorkbenchError.message(L10n.text("\(kind.title) 会话重命名后列表未更新，请刷新后确认。")) }
            Thread.sleep(forTimeInterval: 0.2)
        }
    }
    /// herdr 没有官方的会话重命名命令。已停止会话的数据只在 sessions/<名称> 目录中（session.json 不含名称），
    /// 移动该目录即可改名；仅在实测过的 0.9.x 上启用，改名后核对列表。
    private func renameStoppedHerdr(session: String, to name: String, sessions current: [MultiplexerSession], cancellation: CancellationFlag) throws {
        guard let source = current.first(where: { $0.name == session }) else { throw WorkbenchError.message(L10n.text("herdr 会话已不存在，请刷新后重试。")) }
        guard !source.running else { throw WorkbenchError.message(L10n.text("herdr 只能重命名已停止的会话，请先停止会话。")) }
        guard source.renamable, let directory = source.directory else { throw WorkbenchError.message(L10n.text("herdr 的 default 会话不能重命名。")) }
        guard case .available(let text) = try availability(cancellation: cancellation), let version = MultiplexerKind.parseVersion(text), version.0 == 0, version.1 == 9 else {
            throw WorkbenchError.message(L10n.text("当前 herdr 版本未验证重命名（仅支持 0.9.x），未改动会话。"))
        }
        let target = RemotePath.join(RemotePath.parent(directory), name)
        let from = RemotePath.quote(directory), to = RemotePath.quote(target)
        let windowsFrom = Self.powershellQuote(directory), newName = Self.powershellQuote(name)
        let windows = """
        $from = \(windowsFrom); $to = Join-Path (Split-Path -Parent $from) \(newName)
        if (-not (Test-Path -LiteralPath $from -PathType Container) -or -not (Test-Path -LiteralPath (Join-Path $from 'session.json') -PathType Leaf) -or (Test-Path -LiteralPath $to)) { exit 3 }
        Move-Item -LiteralPath $from -Destination $to -ErrorAction Stop
        exit 0
        """
        _ = try run("[ -d \(from) ] && [ -f \(from)/session.json ] && [ ! -e \(to) ] && [ ! -L \(to) ] || exit 3; mv \(from) \(to)", windows: windows, cancellation: cancellation).checked()
        let after = try sessions(cancellation: cancellation)
        guard after.contains(where: { $0.name == name && !$0.running }), !after.contains(where: { $0.name == session }) else {
            throw WorkbenchError.message(L10n.text("herdr 会话重命名后列表未更新，请刷新后确认。"))
        }
    }
    /// 停止 herdr 会话：结束其中全部进程，保留布局记录，之后可恢复。
    public func stop(session: String, cancellation: CancellationFlag = CancellationFlag()) throws {
        guard kind == .herdr else { return }
        _ = try run("\(Self.executableReference) session stop \(RemotePath.quote(session)) --json", windows: Self.windowsInvoke(["session", "stop", session, "--json"]), cancellation: cancellation).checked()
        guard try sessions(cancellation: cancellation).contains(where: { $0.name == session && !$0.running }) else {
            throw WorkbenchError.message(L10n.text("herdr 会话仍在运行，请刷新后确认。"))
        }
    }
    /// 结束并删除会话：运行中的会话会终止其中全部进程；已退出的只删除记录。
    public func kill(session: MultiplexerSession, cancellation: CancellationFlag = CancellationFlag()) throws {
        let exe = Self.executableReference, name = RemotePath.quote(session.name)
        switch kind {
        case .zellij:
            _ = try run("\(exe) delete-session --force \(name)", cancellation: cancellation).checked()
        case .herdr:
            if session.running { _ = try run("\(exe) session stop \(name) --json", windows: Self.windowsInvoke(["session", "stop", session.name, "--json"]), cancellation: cancellation).checked() }
            _ = try run("\(exe) session delete \(name) --json", windows: Self.windowsInvoke(["session", "delete", session.name, "--json"]), cancellation: cancellation).checked()
        case .tmux: break
        }
        if try sessions(cancellation: cancellation).contains(where: { $0.name == session.name }) {
            throw WorkbenchError.message(L10n.text("\(kind.title) 会话仍然存在，请刷新后确认。"))
        }
    }
}
