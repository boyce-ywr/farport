import Foundation

public struct AttachmentDeliveryIdentity: Equatable, Sendable {
    public let sessionID: UUID
    public let connectionID: UUID
    public let focusGeneration: UInt64
    public let inputGeneration: UInt64
    public let windowNumber: Int?
    public let applicationActive: Bool
    public init(sessionID: UUID, connectionID: UUID, focusGeneration: UInt64, inputGeneration: UInt64, windowNumber: Int? = nil, applicationActive: Bool = true) {
        self.sessionID = sessionID; self.connectionID = connectionID; self.focusGeneration = focusGeneration; self.inputGeneration = inputGeneration
        self.windowNumber = windowNumber; self.applicationActive = applicationActive
    }
    public func allowsAutomaticInsertion(from original: Self) -> Bool {
        applicationActive && windowNumber != nil && windowNumber == original.windowNumber
            && sessionID == original.sessionID && connectionID == original.connectionID
            && inputGeneration == original.inputGeneration
    }
    public func preservesAutomaticTarget(from original: Self) -> Bool {
        original.windowNumber != nil && (windowNumber == nil || windowNumber == original.windowNumber)
            && sessionID == original.sessionID && connectionID == original.connectionID
            && inputGeneration == original.inputGeneration
    }
}

/// 附件所在机器的路径写法。`posix` 为 `/tmp/…`；`windows` 指 Windows OpenSSH：SFTP 里是 `/C:/Users/…`，终端里要写成 `C:\Users\…`。
public enum AttachmentPathStyle: Equatable, Sendable { case posix, windows }

public enum WindowsAttachmentPath {
    private static let bare = Set("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789\\:._-~".unicodeScalars)
    /// PowerShell 把这些字符都当作单引号，单引号字符串里要成对出现。
    private static let singleQuotes = Set("'\u{2018}\u{2019}\u{201A}\u{201B}".unicodeScalars)
    /// 双引号字符串里 PowerShell 会展开 `$`、反引号，并把弯双引号当作结束符；cmd 会展开 `%名称%`。
    private static let unsafeInDoubleQuotes = Set("$`%\"\u{201C}\u{201D}\u{201E}".unicodeScalars)
    private static let reservedNames: Set<String> = Set(["CON", "PRN", "AUX", "NUL"] + (1...9).flatMap { ["COM\($0)", "LPT\($0)"] })

    /// PowerShell 给出的盘符路径（`C:\Users\a\Temp\`）转为 SFTP 路径（`/C:/Users/a/Temp`）。不是盘符路径（如 UNC）时返回 nil。
    public static func sftp(_ native: String) -> String? {
        let scalars = Array(native.unicodeScalars)
        guard scalars.count >= 3, scalars[0].isASCII, scalars[0].properties.isAlphabetic, scalars[1] == ":", scalars[2] == "\\" || scalars[2] == "/",
              native.rangeOfCharacter(from: .controlCharacters) == nil else { return nil }
        let parts = native.dropFirst(2).split(whereSeparator: { $0 == "\\" || $0 == "/" })
        guard !parts.contains(where: { $0 == "." || $0 == ".." || $0.contains(":") }) else { return nil }
        return "/" + native.prefix(2) + (parts.isEmpty ? "/" : parts.map { "/" + $0 }.joined())
    }
    /// SFTP 路径（`/C:/Users/a/x.png`）转为 Windows 写法（`C:\Users\a\x.png`）。
    public static func native(_ sftp: String) -> String? {
        guard sftp.hasPrefix("/"), !sftp.contains("\\"), let converted = Self.sftp(String(sftp.dropFirst())), converted == sftp || converted + "/" == sftp else { return nil }
        return converted.dropFirst().replacingOccurrences(of: "/", with: "\\")
    }
    /// 终端里的一个参数。只含字母、数字和 `\ : . _ - ~` 时原样给出；其余优先用 cmd 与 PowerShell 都认的双引号，
    /// 含 `$`、反引号、`%` 或弯双引号时改用 PowerShell 单引号字面量（单引号成对）。
    public static func word(_ path: String) -> String {
        let scalars = path.unicodeScalars
        if !path.isEmpty, scalars.allSatisfy(bare.contains) { return path }
        return scalars.contains(where: unsafeInDoubleQuotes.contains) ? powershellLiteral(path) : "\"" + path + "\""
    }
    /// PowerShell 单引号字面量：内容不做任何展开，单引号（含弯引号）成对。
    public static func powershellLiteral(_ value: String) -> String {
        var quoted = String.UnicodeScalarView()
        for scalar in value.unicodeScalars { quoted.append(scalar); if singleQuotes.contains(scalar) { quoted.append(scalar) } }
        return "'" + String(quoted) + "'"
    }
    /// Windows 文件名规则：不含 `\ / : * ? " < > |` 和控制字符，不以空格或句点结尾，不是 CON、NUL 等设备名。
    public static func validName(_ name: String) -> Bool {
        guard RemotePath.validName(name), name.rangeOfCharacter(from: CharacterSet(charactersIn: "\\/:*?\"<>|").union(.controlCharacters)) == nil,
              let last = name.last, last != " ", last != "." else { return false }
        let stem = name.prefix { $0 != "." }.trimmingCharacters(in: .whitespaces).uppercased()
        return !reservedNames.contains(stem)
    }
}

public enum AttachmentReference {
    /// 终端和界面上显示的路径：POSIX 原样，Windows 由 SFTP 写法换成 `C:\…`。
    public static func displayPath(_ path: String, style: AttachmentPathStyle = .posix) throws -> String {
        let display = style == .windows ? WindowsAttachmentPath.native(path) : path
        guard let display, path.hasPrefix("/"), path.rangeOfCharacter(from: .controlCharacters) == nil else {
            throw WorkbenchError.message(L10n.text("附件路径无效，未向终端插入。"))
        }
        return display
    }
    /// 把 `displayPath` 的结果按目标 Shell 加引号。
    public static func quote(_ display: String, style: AttachmentPathStyle = .posix) -> String {
        style == .windows ? WindowsAttachmentPath.word(display) : RemotePath.quote(display)
    }
    public static func text(paths: [String], style: AttachmentPathStyle = .posix) throws -> String {
        guard !paths.isEmpty else { throw WorkbenchError.message(L10n.text("附件路径无效，未向终端插入。")) }
        return try paths.map { quote(try displayPath($0, style: style), style: style) }.joined(separator: " ") + " "
    }
}
