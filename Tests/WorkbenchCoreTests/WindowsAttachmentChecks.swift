import Foundation
import WorkbenchCore
import OpenSSHBackend

/// Windows OpenSSH 主机的附件：临时目录命令的选择、路径换算、终端里的引号、文件名规则。不需要真实主机。
func checkWindowsAttachments() throws {
    // 路径换算：PowerShell 给 `C:\…\`，SFTP 用 `/C:/…`，终端里再换回 `C:\…`。
    try expect(WindowsAttachmentPath.sftp("C:\\Users\\Administrator\\AppData\\Local\\Temp\\") == "/C:/Users/Administrator/AppData/Local/Temp", "Windows 临时目录转为 SFTP 路径")
    try expect(WindowsAttachmentPath.sftp("d:/数据/临时") == "/d:/数据/临时" && WindowsAttachmentPath.sftp("C:\\") == "/C:/", "正斜杠、中文目录与盘符根")
    for invalid in ["\\\\server\\share\\temp", "/tmp", "C:", "C:relative", "C:\\a\\..\\b", "C:\\a:stream", "C:\\a\nb", ""] {
        try expect(WindowsAttachmentPath.sftp(invalid) == nil, "拒绝非盘符绝对路径：\(invalid.debugDescription)")
    }
    try expect(WindowsAttachmentPath.native("/C:/Users/a/.farport-attachments-1/图 1.png") == "C:\\Users\\a\\.farport-attachments-1\\图 1.png", "SFTP 路径换回 Windows 写法")
    try expect(WindowsAttachmentPath.native("/C:/") == "C:\\" && WindowsAttachmentPath.native("/C:/Users/") == "C:\\Users", "盘符根与末尾斜杠")
    for invalid in ["/tmp/a.png", "C:/Users/a", "/C:", "/C:/a\\b", "/C://a", "/C:/a/../b", "relative"] {
        try expect(WindowsAttachmentPath.native(invalid) == nil, "拒绝不是 Windows SFTP 写法的路径：\(invalid)")
    }

    // 终端里的写法。这些用例在 Windows Server 2025 的 PowerShell 5.1 参数位置和 cmd 的 type 命令上实测过。
    let directory = "C:\\Users\\Administrator\\AppData\\Local\\Temp\\.farport-attachments-3f2c1a\\"
    let words: [(name: String, expected: String)] = [
        ("clipboard-1.png", directory + "clipboard-1.png"),
        ("截图 1.png", "\"" + directory + "截图 1.png\""),
        ("it's.txt", "\"" + directory + "it's.txt\""),
        ("a&b;(c)^!.txt", "\"" + directory + "a&b;(c)^!.txt\""),
        ("a$HOME b.txt", "'" + directory + "a$HOME b.txt'"),
        ("q'$x.txt", "'" + directory + "q''$x.txt'"),
        ("tick`n.txt", "'" + directory + "tick`n.txt'"),
        ("pct%TEMP%.txt", "'" + directory + "pct%TEMP%.txt'"),
        ("\u{201C}弯\u{201D}.txt", "'" + directory + "\u{201C}弯\u{201D}.txt'"),
        ("\u{2018}弯\u{2019}$.txt", "'" + directory + "\u{2018}\u{2018}弯\u{2019}\u{2019}$.txt'"),
        ("\u{2018}弯\u{2019}.txt", "\"" + directory + "\u{2018}弯\u{2019}.txt\"")
    ]
    for word in words { try expect(WindowsAttachmentPath.word(directory + word.name) == word.expected, "PowerShell 路径写法：\(word.name)") }
    try expect(WindowsAttachmentPath.word("C:\\Users\\ADMINI~1\\AppData\\Local\\Temp\\a.png") == "C:\\Users\\ADMINI~1\\AppData\\Local\\Temp\\a.png", "短文件名路径不加引号")
    try expect(WindowsAttachmentPath.powershellLiteral("O'Brien \u{2019}s") == "'O''Brien \u{2019}\u{2019}s'", "PowerShell 单引号字面量")

    let uploaded = ["/C:/Users/a/Temp/.farport-attachments-1/a.png", "/C:/Users/a/Temp/.farport-attachments-1/带 空格 $1.txt"]
    try expect(try AttachmentReference.text(paths: uploaded, style: .windows) == "C:\\Users\\a\\Temp\\.farport-attachments-1\\a.png 'C:\\Users\\a\\Temp\\.farport-attachments-1\\带 空格 $1.txt' ", "Windows 附件引用：反斜杠路径、末尾空格、不回车")
    try expect(try !AttachmentReference.text(paths: uploaded, style: .windows).contains("\n"), "Windows 附件引用不含换行")
    try rejects("Windows 主机拒绝 POSIX 路径") { _ = try AttachmentReference.text(paths: ["/tmp/a.png"], style: .windows) }
    try rejects("Windows 附件路径拒绝控制字符") { _ = try AttachmentReference.text(paths: ["/C:/a\nb"], style: .windows) }
    try expect(try AttachmentReference.text(paths: ["/tmp/图 ' 片.png"]) == "'/tmp/图 '\"'\"' 片.png' ", "POSIX 附件引用保持原写法")
    try expect(try AttachmentReference.displayPath("/tmp/a.png") == "/tmp/a.png", "POSIX 路径原样显示")

    // 可视化输入框：标签换成 Windows 写法的路径。
    let draft = ComposerDraft(text: "看 \(ComposerDraft.token(1))和\(ComposerDraft.token(2))", attachments: [
        .init(id: 1, path: "/local/a.png", name: "a.png", isImage: true), .init(id: 2, path: "/local/b c.log", name: "b c.log", isImage: false)])
    let composed = try draft.rendered(paths: [1: try AttachmentReference.displayPath(uploaded[0], style: .windows), 2: try AttachmentReference.displayPath(uploaded[1], style: .windows)]) { AttachmentReference.quote($0, style: .windows) }
    try expect(composed == "看 C:\\Users\\a\\Temp\\.farport-attachments-1\\a.png 和 'C:\\Users\\a\\Temp\\.farport-attachments-1\\带 空格 $1.txt'", "输入框在 Windows 主机上使用 Windows 路径写法")

    // 文件名规则。
    for name in ["a.png", "截图 2026-12-16.png", ".hidden", "it's $1.txt", "CONSOLE.txt", "com10"] { try expect(WindowsAttachmentPath.validName(name), "Windows 可用文件名：\(name)") }
    for name in ["a:b.png", "what?.png", "a*b", "\"q\".txt", "a<b>", "a|b", "a\\b", "tail.", "tail ", "CON", "nul.txt", "COM1.log", "lpt9", "a\tb", "..", ""] {
        try expect(!WindowsAttachmentPath.validName(name), "Windows 不可用文件名：\(name.debugDescription)")
    }

    // 新增的两条提示有英文词条。
    try expect(L10n.render("Windows 不接受文件名“\("a:b.txt")”：不能含 \\ / : * ? \" < > |，不能以空格或句点结尾，也不能是 CON、NUL 等设备名。请改名后重试，未上传附件。", language: .english)
               .hasPrefix("Windows does not accept the file name “a:b.txt”: it cannot contain \\ / : * ? \" < > |"), "Windows 文件名提示的英文词条")
    try expect(L10n.render("无法在目标机器创建仅当前用户可访问的附件目录，未上传附件。\("拒绝访问。")", language: .english)
               == "Could not create an attachment folder restricted to the current user on the target machine. No attachments were uploaded. 拒绝访问。", "建目录失败提示的英文词条")

    // 命令路径：Windows OpenSSH 默认 Shell 为 PowerShell 的主机上，POSIX 命令报错后改用 PowerShell 读取临时目录。
    let powershellFailure = "printf : 无法将“printf”项识别为 cmdlet、函数、脚本文件或可运行程序的名称。请检查名称的拼写，如果包括路径，请确保路径正确，然后再试一次。"
    func result(_ text: String, error: String = "", status: Int32 = 0) -> CommandResult { CommandResult(output: Data(text.utf8), error: error, status: status) }
    func temporaryAnswer(_ path: String) -> String { "\u{FEFF}FARPORT_TEMP:" + Data(path.utf8).base64EncodedString() + ":END\r\n" }
    let windowsCommand = HostMonitorService.powershell(AttachmentUploader.windowsTemporaryScript)
    try expect(AttachmentUploader.posixTemporaryCommand == "printf '%s' \"${TMPDIR:-/tmp}\"", "POSIX 主机读取 TMPDIR 的命令不变")
    try expect(windowsCommand.hasPrefix("powershell.exe -NoLogo -NoProfile -NonInteractive -EncodedCommand ") && !windowsCommand.contains("printf") && !windowsCommand.contains("'"),
               "Windows 临时目录命令经 EncodedCommand 传递，cmd 与 PowerShell 都能原样执行")
    var commands: [String] = []
    var probes = 0
    let windows = try AttachmentUploader.temporaryLocation(knownWindows: false, run: { command in
        commands.append(command)
        return command == AttachmentUploader.posixTemporaryCommand ? result("", error: powershellFailure, status: 1) : result(temporaryAnswer("C:\\Users\\张三\\AppData\\Local\\Temp\\"))
    }, isWindows: { probes += 1; return true })
    try expect(windows.location == "/C:/Users/张三/AppData/Local/Temp" && windows.style == .windows, "PowerShell 主机得到 SFTP 写法的临时目录")
    try expect(commands == [AttachmentUploader.posixTemporaryCommand, windowsCommand] && probes == 1, "PowerShell 主机：POSIX 命令失败后探测一次并改用 PowerShell")

    commands = []; probes = 0
    let known = try AttachmentUploader.temporaryLocation(knownWindows: true, run: { command in commands.append(command); return result(temporaryAnswer("C:\\Temp")) }, isWindows: { probes += 1; return true })
    try expect(known.location == "/C:/Temp" && known.style == .windows && commands == [windowsCommand] && probes == 0, "已知是 Windows 的主机不再执行 POSIX 命令")

    commands = []; probes = 0
    let posix = try AttachmentUploader.temporaryLocation(knownWindows: false, run: { command in commands.append(command); return result("/data/data/com.termux/files/usr/tmp") }, isWindows: { probes += 1; return false })
    try expect(posix.location == "/data/data/com.termux/files/usr/tmp" && posix.style == .posix, "POSIX 主机沿用 TMPDIR")
    try expect(commands == [AttachmentUploader.posixTemporaryCommand] && probes == 0, "POSIX 主机只执行原来的一条命令，不增加探测")

    // 不是 Windows 的主机上命令失败：原样报出远端错误，不执行 PowerShell。
    commands = []
    do {
        _ = try AttachmentUploader.temporaryLocation(knownWindows: false, run: { command in commands.append(command); return result("", error: "sh: printf: not found", status: 127) }, isWindows: { false })
        throw WorkbenchError.message("断言失败：非 Windows 主机命令失败时应报错")
    } catch let error as WorkbenchError where error.localizedDescription == "sh: printf: not found" { checks += 1 }
    try expect(commands == [AttachmentUploader.posixTemporaryCommand], "非 Windows 主机失败后不执行 PowerShell")
    // 连接失败（255）不做 Shell 探测。
    probes = 0
    try rejects("SSH 连接失败时报错") { _ = try AttachmentUploader.temporaryLocation(knownWindows: false, run: { _ in result("", error: "ssh: connect to host", status: 255) }, isWindows: { probes += 1; return true }) }
    try expect(probes == 0, "连接失败时不探测 Shell")
    // PowerShell 的回答不可用：UNC 临时目录、没有标记、不是 Base64。
    for answer in [temporaryAnswer("\\\\server\\profiles\\temp"), "C:\\Temp", "FARPORT_TEMP:***:END"] {
        try rejects("拒绝不可用的 Windows 临时目录") { _ = try AttachmentUploader.temporaryLocation(knownWindows: true, run: { _ in result(answer) }, isWindows: { true }) }
    }
    try expect(AttachmentUploader.windowsOutput("#< CLIXML\r\nFARPORT_DIRECTORY:" + Data("C:\\T\\.farport-attachments-1".utf8).base64EncodedString() + ":END<Objs/>", marker: "FARPORT_DIRECTORY") == "C:\\T\\.farport-attachments-1", "从带杂项的输出中取出目录")

    // 建目录脚本：路径作为单引号字面量写入，不会被展开；ACL 关闭继承，只授予当前用户。
    let script = AttachmentUploader.windowsDirectoryScript("C:\\Users\\O'Brien\\Temp\\.farport-attachments-$1")
    try expect(script.contains("$farport_path = 'C:\\Users\\O''Brien\\Temp\\.farport-attachments-$1'"), "建目录脚本中的路径是 PowerShell 字面量")
    try expect(script.contains("SetAccessRuleProtection($true, $false)") && script.contains("WindowsIdentity]::GetCurrent().User, 'FullControl', 'ContainerInherit,ObjectInherit'"), "附件目录只授予当前用户并由子项继承")
    try expect(HostMonitorService.powershell(script).count < 8000, "建目录命令不超过 cmd 的命令行长度上限")
}
