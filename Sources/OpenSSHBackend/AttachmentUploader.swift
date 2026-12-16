import Foundation
import CryptoKit
import WorkbenchCore

public struct UploadedAttachments: Sendable {
    public let directory: String
    public let paths: [String]
    public let fileCount: Int
    /// 目标机器的路径写法。Windows 主机上 `directory` 与 `paths` 是 SFTP 写法（`/C:/…`），显示或插入终端前经 `AttachmentReference` 转换。
    public let style: AttachmentPathStyle
    public init(directory: String, paths: [String], fileCount: Int, style: AttachmentPathStyle = .posix) {
        self.directory = directory; self.paths = paths; self.fileCount = fileCount; self.style = style
    }
}

/// 目标机器上存放附件的临时目录（SFTP 路径）及其路径写法。
public struct AttachmentTemporaryRoot: Equatable, Sendable {
    public let directory: String
    public let style: AttachmentPathStyle
}

public final class AttachmentUploader: @unchecked Sendable {
    public let transport: SSHTransport
    public init(transport: SSHTransport) { self.transport = transport }
    private static let cacheLock = NSLock()
    private static var temporaryRoots: [String: AttachmentTemporaryRoot] = [:]
    private static func cacheKey(_ host: HostProfile?) -> String { host?.id.uuidString ?? "local" }
    public static func forgetTemporaryDirectory(for host: HostProfile?) {
        let key = cacheKey(host)
        cacheLock.withLock { _ = temporaryRoots.removeValue(forKey: key) }
    }
    /// 远端执行的是登录 Shell：这条命令只在 POSIX Shell 里成立，Windows OpenSSH 的 cmd 与 PowerShell 都没有 printf。
    public static let posixTemporaryCommand = "printf '%s' \"${TMPDIR:-/tmp}\""
    /// Windows 主机用 PowerShell 读取当前用户的临时目录。结果以 Base64 输出，不受控制台代码页影响。
    public static let windowsTemporaryScript = """
    $ProgressPreference = 'SilentlyContinue'
    [Console]::Out.Write('FARPORT_TEMP:' + [Convert]::ToBase64String([System.Text.Encoding]::UTF8.GetBytes([System.IO.Path]::GetTempPath())) + ':END')
    """
    /// 新建只有当前用户可访问的目录：关闭继承，只留一条当前用户的完全控制，子项继承它。相当于 POSIX 的 700 目录、600 文件。
    public static func windowsDirectoryScript(_ native: String) -> String {
        """
        $ProgressPreference = 'SilentlyContinue'
        try {
            $farport_path = \(WindowsAttachmentPath.powershellLiteral(native))
            if (Test-Path -LiteralPath $farport_path) { throw 'exists' }
            $farport_acl = New-Object System.Security.AccessControl.DirectorySecurity
            $farport_acl.SetAccessRuleProtection($true, $false)
            $farport_acl.AddAccessRule((New-Object System.Security.AccessControl.FileSystemAccessRule([System.Security.Principal.WindowsIdentity]::GetCurrent().User, 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow')))
            $farport_created = [System.IO.Directory]::CreateDirectory($farport_path, $farport_acl)
            [Console]::Out.Write('FARPORT_DIRECTORY:' + [Convert]::ToBase64String([System.Text.Encoding]::UTF8.GetBytes($farport_created.FullName)) + ':END')
        } catch { [Console]::Out.Write('FARPORT_ERROR:' + [Convert]::ToBase64String([System.Text.Encoding]::UTF8.GetBytes($_.Exception.Message)) + ':END'); exit 1 }
        """
    }
    /// 取出 `标记:Base64:END` 中的内容；输出前后可能有 BOM、换行或其他杂项。
    public static func windowsOutput(_ text: String, marker: String) -> String? {
        guard let start = text.range(of: marker + ":"), let end = text.range(of: ":END", range: start.upperBound..<text.endIndex),
              let data = Data(base64Encoded: String(text[start.upperBound..<end.lowerBound])) else { return nil }
        return String(data: data, encoding: .utf8)
    }
    public func temporaryDirectory(host: HostProfile?, cancellation: CancellationFlag = CancellationFlag()) throws -> String {
        try temporaryRoot(host: host, cancellation: cancellation).directory
    }
    public func temporaryRoot(host: HostProfile?, cancellation: CancellationFlag = CancellationFlag()) throws -> AttachmentTemporaryRoot {
        let key = Self.cacheKey(host)
        if let cached = Self.cacheLock.withLock({ Self.temporaryRoots[key] }) { return cached }
        var location = FileManager.default.temporaryDirectory.path; var style = AttachmentPathStyle.posix
        if let host {
            (location, style) = try Self.temporaryLocation(knownWindows: transport.usesWindowsShell(host),
                run: { try self.transport.run(host, command: $0, cancellation: cancellation) },
                isWindows: { try !self.transport.supportsPosixShell(host, cancellation: cancellation) && self.transport.usesWindowsShell(host) })
        }
        guard location.hasPrefix("/"), location.rangeOfCharacter(from: .controlCharacters) == nil else { throw WorkbenchError.message(L10n.text("无法确定目标机器的临时目录，未上传附件。")) }
        let client = try transport.files(host, cancellation: cancellation); defer { client.close() }
        let resolved = try client.realpath(location)
        guard style == .posix || WindowsAttachmentPath.native(resolved) != nil else { throw WorkbenchError.message(L10n.text("无法确定目标机器的临时目录，未上传附件。")) }
        let root = AttachmentTemporaryRoot(directory: resolved, style: style)
        Self.cacheLock.withLock { Self.temporaryRoots[key] = root }
        return root
    }
    /// 先按 POSIX 读 `$TMPDIR`，与以往一致；命令失败且 `isWindows` 探测到 Windows 原生 Shell 时改用 PowerShell。`knownWindows` 为 true 时直接走 PowerShell。
    /// `run` 在目标主机的登录 Shell 中执行一条命令。
    public static func temporaryLocation(knownWindows: Bool, run: (String) throws -> CommandResult, isWindows: () throws -> Bool) throws -> (location: String, style: AttachmentPathStyle) {
        if !knownWindows {
            let result = try run(posixTemporaryCommand)
            if result.status == 0, result.text.hasPrefix("/") { return (result.text, .posix) }
            guard result.status != 255, try isWindows() else { return (try result.checked().text, .posix) }
        }
        let result = try run(HostMonitorService.powershell(windowsTemporaryScript)).checked()
        guard let native = windowsOutput(result.text, marker: "FARPORT_TEMP"), let location = WindowsAttachmentPath.sftp(native) else {
            throw WorkbenchError.message(L10n.text("无法确定目标机器的临时目录，未上传附件。"))
        }
        return (location, .windows)
    }
    /// 文件夹里的条目一并检查：不合规的名称在 Windows 上要么写不进去，要么（含冒号时）被写成备用数据流。
    private func requireWindowsNames(_ path: String, local: LocalFileClient, depth: Int) throws {
        let name = (path as NSString).lastPathComponent
        guard WindowsAttachmentPath.validName(name) else {
            throw WorkbenchError.message(L10n.text("Windows 不接受文件名“\(name)”：不能含 \\ / : * ? \" < > |，不能以空格或句点结尾，也不能是 CON、NUL 等设备名。请改名后重试，未上传附件。"))
        }
        guard depth < 128, try local.stat(path).isDirectory else { return }
        for child in try local.list(path) { try requireWindowsNames(child.path, local: local, depth: depth + 1) }
    }
    private func createWindowsDirectory(_ directory: String, host: HostProfile, target: any FileClient, cancellation: CancellationFlag) throws {
        guard let native = WindowsAttachmentPath.native(directory) else { throw WorkbenchError.message(L10n.text("请选择 1–100 个附件及目标机器上的绝对目录。")) }
        let result = try transport.run(host, command: HostMonitorService.powershell(Self.windowsDirectoryScript(native)), cancellation: cancellation)
        guard result.status == 0, Self.windowsOutput(result.text, marker: "FARPORT_DIRECTORY") != nil, try target.stat(directory).isDirectory else {
            // PowerShell 的 stderr 在 -EncodedCommand 下夹带 CLIXML，失败原因改从标准输出的标记里取。
            let detail = Self.windowsOutput(result.text, marker: "FARPORT_ERROR") ?? result.error
            throw WorkbenchError.message(L10n.text("无法在目标机器创建仅当前用户可访问的附件目录，未上传附件。\(detail)"))
        }
    }
    /// `style` 为 `.windows` 时 `directory` 是 SFTP 写法的盘符路径，专用目录改由 PowerShell 创建并限制为仅当前用户可访问。
    public func upload(_ files: [URL], host: HostProfile?, directory: String, style: AttachmentPathStyle = .posix, cancellation: CancellationFlag,
                       progress: @escaping (String, Double) -> Void) throws -> UploadedAttachments {
        try cancellation.check()
        guard !files.isEmpty, files.count <= 100, directory.hasPrefix("/"), directory.rangeOfCharacter(from: .controlCharacters) == nil,
              style == .posix || host != nil else {
            throw WorkbenchError.message(L10n.text("请选择 1–100 个附件及目标机器上的绝对目录。"))
        }
        let local = LocalFileClient(cancellation: cancellation)
        if style == .windows { for file in files { try requireWindowsNames(file.standardizedFileURL.path, local: local, depth: 0) } }
        let target = try transport.files(host, cancellation: cancellation); defer { target.close() }
        let canonical: String
        do { canonical = try target.realpath(directory) }
        catch { Self.forgetTemporaryDirectory(for: host); throw error }
        let batchDirectory = RemotePath.join(canonical, ".farport-attachments-" + UUID().uuidString.lowercased())
        do {
            if style == .windows, let host { try createWindowsDirectory(batchDirectory, host: host, target: target, cancellation: cancellation) }
            else { try target.mkdir(batchDirectory, permissions: 0o700) }
        } catch { Self.forgetTemporaryDirectory(for: host); throw error }
        let sources = files.map { FileEndpoint(path: $0.standardizedFileURL.path) }
        let jobs = try TransferBatch.jobs(sources: sources, destinationDirectory: FileEndpoint(hostID: host?.id, path: batchDirectory))
        let profiles = host.map { [$0] } ?? []
        var fileCount = 0
        for (index, job) in jobs.enumerated() {
            try cancellation.check()
            let result = TransferEngine(transport: transport).execute(job, hosts: profiles, cancellation: cancellation) { value in
                progress(L10n.text("上传 \(index + 1)/\(jobs.count)：\(job.name)"), (Double(index) + value.fraction * 0.8) / Double(jobs.count))
            }
            try cancellation.check()
            guard result.status == .completed else { throw WorkbenchError.message(L10n.text("附件上传未完成，未插入任何路径。\(result.message)\n目标暂存目录：\(batchDirectory)")) }
            progress(L10n.text("回读校验 \(index + 1)/\(jobs.count)：\(job.name)"), (Double(index) + 0.8) / Double(jobs.count))
            fileCount += try verify(source: job.source.path, destination: job.destination.path, local: local, target: target, cancellation: cancellation, depth: 0)
        }
        try cancellation.check()
        progress(L10n.text("目标机器回读校验通过"), 1)
        return UploadedAttachments(directory: batchDirectory, paths: jobs.map { $0.destination.path }, fileCount: fileCount, style: style)
    }
    private func verify(source: String, destination: String, local: LocalFileClient, target: any FileClient,
                        cancellation: CancellationFlag, depth: Int) throws -> Int {
        try cancellation.check()
        guard depth < 128 else { throw WorkbenchError.message(L10n.text("附件目录层级过深")) }
        let sourceAttributes = try local.stat(source); let destinationAttributes = try target.stat(destination)
        guard !sourceAttributes.isSymbolicLink, !destinationAttributes.isSymbolicLink else { throw WorkbenchError.message(L10n.text("附件不允许符号链接")) }
        if sourceAttributes.isDirectory {
            guard destinationAttributes.isDirectory else { throw WorkbenchError.message(L10n.text("附件目录校验失败")) }
            try target.chmod(destination, permissions: 0o700)
            let children = try local.list(source)
            guard Set(children.map(\.name)) == Set(try target.list(destination).map(\.name)) else { throw WorkbenchError.message(L10n.text("附件目录在上传期间发生变化")) }
            var count = 0
            for child in children { count += try verify(source: child.path, destination: RemotePath.join(destination, child.name), local: local, target: target, cancellation: cancellation, depth: depth + 1) }
            return count
        }
        guard sourceAttributes.isRegularFile, destinationAttributes.isRegularFile, sourceAttributes.size == destinationAttributes.size else {
            throw WorkbenchError.message(L10n.text("目标机器附件大小或类型校验失败，未插入路径。"))
        }
        try target.chmod(destination, permissions: 0o600)
        let handle = try FileHandle(forReadingFrom: URL(fileURLWithPath: source)); defer { try? handle.close() }
        var sourceHash = SHA256(); var targetHash = SHA256(); var offset: UInt64 = 0
        while offset < sourceAttributes.size {
            try cancellation.check()
            let length = Int(min(UInt64(2 * 1024 * 1024), sourceAttributes.size - offset))
            let sourceData = try handle.read(upToCount: length) ?? Data()
            let targetData = try target.preview(destination, offset: offset, limit: length)
            guard sourceData.count == length, targetData.count == length else { throw WorkbenchError.message(L10n.text("附件回读长度不一致")) }
            sourceHash.update(data: sourceData); targetHash.update(data: targetData); offset += UInt64(length)
        }
        if sourceAttributes.size == 0 { _ = try target.preview(destination, offset: 0, limit: 1) }
        let sourceAfter = try local.stat(source); let targetAfter = try target.stat(destination)
        guard sourceHash.finalize() == targetHash.finalize(), sourceAfter.size == sourceAttributes.size, sourceAfter.modified == sourceAttributes.modified,
              targetAfter.size == destinationAttributes.size, targetAfter.modified == destinationAttributes.modified else {
            throw WorkbenchError.message(L10n.text("附件内容校验失败，未插入路径。"))
        }
        return 1
    }
}
