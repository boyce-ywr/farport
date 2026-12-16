import Foundation
import CryptoKit
import WorkbenchCore
import OpenSSHBackend

/// 任意一台 SSH 主机（Linux、macOS 或 Windows OpenSSH）的附件上传实测，不需要界面：
/// 读取临时目录、上传并回读、核对权限，再让目标机器自己的 Shell 按插入终端的写法读取文件，最后清理。
/// 需要只含一台主机的独立配置；会在目标机器的临时目录创建并删除 `.farport-attachments-<UUID>`。
func checkRemoteHost(root: URL) throws {
    let paths = try ApplicationPaths(root: root)
    let hosts = try paths.load([HostProfile].self, from: paths.hosts)
    guard hosts.count == 1, let host = hosts.first else { throw WorkbenchError.message("需要只含一台主机的独立配置") }
    let transport = SSHTransport(paths: paths, noninteractive: true)
    let fixtures = root.appendingPathComponent("remote-attachments-" + UUID().uuidString.lowercased())
    try FileManager.default.createDirectory(at: fixtures, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
    defer { try? FileManager.default.removeItem(at: fixtures) }
    func fixture(_ name: String, _ data: Data) throws -> URL { let url = fixtures.appendingPathComponent(name); try data.write(to: url); return url }
    func digest(_ url: URL) throws -> String { SHA256.hash(data: try Data(contentsOf: url)).map { String(format: "%02x", $0) }.joined() }
    let picture = try fixture("clipboard-" + UUID().uuidString.lowercased().prefix(8) + ".png", Data((0..<4096).map { _ in UInt8.random(in: 0...255) }))
    let spaced = try fixture("带 空格 中文.txt", Data("Farport 附件\n".utf8))
    let special = try fixture("it's $HOME `x` %OS%.txt", Data("special\n".utf8))
    let empty = try fixture("empty.bin", Data())
    let folder = fixtures.appendingPathComponent("目录 a")
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    try Data("nested\n".utf8).write(to: folder.appendingPathComponent("nested 文件.txt"))
    let files = [picture, spaced, special, empty, folder]

    // 修复前在“确认目标”阶段直接执行的命令；记录它在这台主机上的结果。
    let legacy = try transport.run(host, command: AttachmentUploader.posixTemporaryCommand)
    print("INFO · 旧命令 \(AttachmentUploader.posixTemporaryCommand) → 退出码 \(legacy.status)" + (legacy.error.isEmpty ? "" : "，\(legacy.error.split(separator: "\n").first.map(String.init) ?? "")"))

    let uploader = AttachmentUploader(transport: transport)
    let temporary = try uploader.temporaryRoot(host: host)
    let windows = temporary.style == .windows
    try verify(windows == transport.usesWindowsShell(host), "路径写法与探测到的 Shell 不一致")
    try verify(windows == (legacy.status != 0), "旧命令在 POSIX 主机上应成功、在 Windows 主机上应失败")
    let result = try uploader.upload(files, host: host, directory: temporary.directory, style: temporary.style, cancellation: CancellationFlag()) { _, _ in }
    let client = try transport.sftp(host); defer { client.close() }
    var cleaned = false
    defer { if !cleaned { try? client.removeRecursively(result.directory) } }
    try verify(result.style == temporary.style && result.paths.count == 5 && result.fileCount == 5, "上传结果的数量或路径写法不正确")
    try verify(result.directory.hasPrefix(temporary.directory + "/.farport-attachments-"), "未使用目标机器的临时目录")
    for (file, path) in zip(files.dropLast(), result.paths) { try verify(client.preview(path, offset: 0, limit: 8192) == Data(contentsOf: file), "回读内容不一致：\(file.lastPathComponent)") }
    try verify(client.list(result.paths[4]).map(\.name) == ["nested 文件.txt"], "文件夹内容不一致")
    let reference = try AttachmentReference.text(paths: result.paths, style: result.style)
    try verify(reference.hasSuffix(" ") && !reference.contains("\n") && !reference.contains("\r"), "插入文本应以空格结尾且不含回车")
    var expected = try files.dropLast().map(digest)
    expected.append("D_1")
    if windows {
        try verify(!reference.contains("/") && reference.contains(":\\"), "Windows 主机应插入反斜杠路径：\(reference)")
        let directory = WindowsAttachmentPath.powershellLiteral(try AttachmentReference.displayPath(result.directory, style: .windows))
        let first = WindowsAttachmentPath.powershellLiteral(try AttachmentReference.displayPath(result.paths[0], style: .windows))
        // 目标机器的 PowerShell 按插入终端的写法读取；同时读取专用目录和其中一个文件的访问规则。
        let script = """
        $ProgressPreference = 'SilentlyContinue'
        function fp { foreach ($p in $args) { if (Test-Path -LiteralPath $p -PathType Container) { 'D_' + @(Get-ChildItem -LiteralPath $p -Name).Count } else { (Get-FileHash -Algorithm SHA256 -LiteralPath $p).Hash.ToLower() } } }
        $read = fp \(reference)
        $me = [System.Security.Principal.WindowsIdentity]::GetCurrent().User
        $acl = foreach ($path in \(directory), \(first)) {
            $security = Get-Acl -LiteralPath $path
            $rules = @($security.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier]))
            '' + $security.AreAccessRulesProtected + '/' + $rules.Count + '/' + @($rules | Where-Object { $_.IdentityReference -ne $me -or $_.AccessControlType -ne 'Allow' }).Count
        }
        [Console]::Out.Write('FARPORT_READ:' + ($read -join ',') + ':ACL:' + ($acl -join ',') + ':END')
        """
        let output = try transport.run(host, command: HostMonitorService.powershell(script)).checked().text
        try verify(output.contains("FARPORT_READ:" + expected.joined(separator: ",") + ":ACL:"), "PowerShell 按插入的路径读到的内容不一致：\(output)")
        try verify(output.contains(":ACL:True/1/0,False/1/0:END"), "附件目录不是仅当前用户可访问：\(output)")
        print("PASS · Windows 主机：PowerShell 读取临时目录 \(try AttachmentReference.displayPath(temporary.directory, style: .windows))，专用目录关闭继承且只授予当前用户")
    } else {
        try verify(reference == result.paths.map(RemotePath.quote).joined(separator: " ") + " ", "POSIX 主机的插入文本应保持单引号写法")
        try verify(client.stat(result.directory).permissions & 0o777 == 0o700 && client.stat(result.paths[4]).permissions & 0o777 == 0o700, "附件目录不是 700")
        for path in result.paths.dropLast() { try verify(client.stat(path).permissions & 0o777 == 0o600, "附件文件不是 600") }
        // 目标机器的 /bin/sh 按插入终端的写法读取。
        let script = "for p in " + reference + "; do if [ -d \"$p\" ]; then echo \"D_$(ls -A \"$p\" | wc -l | tr -d ' ')\"; elif command -v sha256sum >/dev/null 2>&1; then sha256sum < \"$p\"; else shasum -a 256 < \"$p\"; fi; done"
        let output = try transport.run(host, command: "/bin/sh -c " + RemotePath.quote(script)).checked().text
        try verify(output.split(separator: "\n").map { String($0.split(separator: " ").first ?? "") } == expected, "/bin/sh 按插入的路径读到的内容不一致：\(output)")
        print("PASS · POSIX 主机：沿用 TMPDIR（\(temporary.directory)），目录 700、文件 600，插入文本为单引号写法")
    }
    try client.removeRecursively(result.directory); cleaned = true
    try verify(client.statIfExists(result.directory) == nil, "清理后目标机器仍有附件目录")
    print("REFERENCE · " + reference)
    print("PASS · \(checks) 项断言：\(host.name) 上传、回读校验、目标 Shell 按插入写法读取（含空格、中文、单引号、$、反引号、%、空文件与文件夹）并清理")
}
