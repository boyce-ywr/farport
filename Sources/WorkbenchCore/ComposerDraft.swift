import Foundation

/// 可视化输入框的草稿：纯文本加附件。文本中的附件标签由私有区字符定界（`\u{E000}<编号>\u{E001}`），
/// 用户手打的 `[图片1]` 不会被当成附件；发送时把标签替换为目标机器上的路径。
public struct ComposerDraft: Codable, Equatable, Sendable {
    public struct Attachment: Codable, Equatable, Sendable, Identifiable {
        /// 草稿内唯一的编号，也是标签里的数字。
        public var id: Int
        /// 本机暂存或原始文件的绝对路径。
        public var path: String
        public var name: String
        public var isImage: Bool
        public var isDirectory: Bool
        public var size: UInt64
        public init(id: Int, path: String, name: String, isImage: Bool, isDirectory: Bool = false, size: UInt64 = 0) {
            self.id = id; self.path = path; self.name = name; self.isImage = isImage; self.isDirectory = isDirectory; self.size = size
        }
        /// 界面显示用的标签名，例如“图片1”“文件2”。
        public var label: String {
            let prefix = L10n.text(isImage ? "附件标签·图片" : (isDirectory ? "附件标签·文件夹" : "附件标签·文件"))
            // 中文键本身带“附件标签·”前缀，仅用于区分翻译；中文界面显示时去掉。
            return (prefix.hasPrefix("附件标签·") ? String(prefix.dropFirst(5)) : prefix) + (L10n.language == .english ? " " : "") + String(id)
        }
    }
    public static let open: Character = "\u{E000}"
    public static let close: Character = "\u{E001}"
    /// 文本上限（UTF-8 字节），超过时拒绝发送。
    public static let textLimit = 256 * 1024
    public static let attachmentLimit = 100

    public var text: String
    public var attachments: [Attachment]
    public var updated: Date
    public init(text: String = "", attachments: [Attachment] = [], updated: Date = Date()) {
        self.text = text; self.attachments = attachments; self.updated = updated
    }

    public static func token(_ id: Int) -> String { String(open) + String(id) + String(close) }
    public var isEmpty: Bool { text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && attachments.isEmpty }
    public var nextAttachmentID: Int { (attachments.map(\.id).max() ?? 0) + 1 }

    /// 文本中按出现顺序引用的附件编号（同一编号可出现多次）。
    public static func referencedIDs(in text: String) -> [Int] {
        var result: [Int] = []
        _ = replacingTokens(in: text) { result.append($0); return "" }
        return result
    }
    /// 去掉文本里已不存在的附件，以及没有附件对应的残留标签；用于编辑后同步。
    public mutating func reconcile() {
        let referenced = Set(Self.referencedIDs(in: text))
        attachments.removeAll { !referenced.contains($0.id) }
        let known = Set(attachments.map(\.id))
        text = Self.replacingTokens(in: text) { known.contains($0) ? Self.token($0) : "" }
    }
    /// 移除一个附件及其在文本中的全部标签。
    public mutating func remove(_ id: Int) {
        attachments.removeAll { $0.id == id }
        text = Self.replacingTokens(in: text) { $0 == id ? "" : Self.token($0) }
    }
    /// 把标签替换成任意显示文字（界面预览用）。
    public static func previewText(_ text: String, _ label: (Int) -> String) -> String { replacingTokens(in: text, label) }
    /// 文本中可见字符数（每个附件标签计 1）。
    public var visibleCount: Int { Self.replacingTokens(in: text) { _ in "·" }.count }

    /// 有效标签在文本中的范围与编号，按出现顺序。
    static func tokenRanges(in text: String) -> [(Range<String.Index>, Int)] {
        var result: [(Range<String.Index>, Int)] = []
        var index = text.startIndex
        while let start = text[index...].firstIndex(of: open) {
            let next = text.index(after: start)
            if let end = text[next...].firstIndex(where: { $0 == open || $0 == close }), text[end] == close, let id = Int(text[next..<end]) {
                result.append((start..<text.index(after: end), id)); index = text.index(after: end)
            } else { index = next }
        }
        return result
    }
    static func replacingTokens(in text: String, _ transform: (Int) -> String) -> String {
        var output = ""
        var index = text.startIndex
        while let start = text[index...].firstIndex(where: { $0 == open || $0 == close }) {
            output += text[index..<start]
            let next = text.index(after: start)
            // 只认“开定界 + 数字 + 闭定界”，中间不能再有开定界；其余定界字符一律丢弃，保留其他文本。
            if text[start] == open, let end = text[next...].firstIndex(where: { $0 == open || $0 == close }), text[end] == close,
               let id = Int(text[next..<end]) {
                output += transform(id); index = text.index(after: end)
            } else { index = next }
        }
        output += text[index...]
        return output
    }

    /// 发送前校验：文本长度、附件数量，以及每个附件至少被引用一次。
    public func validate() throws {
        guard !isEmpty else { throw WorkbenchError.message(L10n.text("输入框为空，没有可发送的内容。")) }
        guard Self.replacingTokens(in: text, { _ in "" }).utf8.count <= Self.textLimit else {
            throw WorkbenchError.message(L10n.text("文本超过 256 KB，请缩短，或改为上传文件。"))
        }
        guard attachments.count <= Self.attachmentLimit else { throw WorkbenchError.message(L10n.text("附件不能超过 100 个。")) }
        guard Set(attachments.map(\.id)).count == attachments.count else { throw WorkbenchError.message(L10n.text("附件编号重复，请移除后重新添加。")) }
        let referenced = Set(Self.referencedIDs(in: text))
        guard attachments.allSatisfy({ referenced.contains($0.id) }) else { throw WorkbenchError.message(L10n.text("有附件不在文本中，请重新添加。")) }
    }

    /// 发送的最终文本：标签替换为目标路径（默认按 POSIX Shell 规则加引号，Windows 主机由调用方传入 `quote`；前后各留空格分隔），去掉末尾多余空白但保留开头。
    /// `paths` 以附件编号为键；文本中引用了却没有路径的附件会报错。
    public func rendered(paths: [Int: String], quote: (String) -> String = RemotePath.quote) throws -> String {
        var missing = false
        // 路径与前后文字之间各保证一个空格（已有空白时不重复），否则 Shell 和 Agent 会把路径与相邻文字连在一起。
        var body = ""
        var index = text.startIndex
        let tokens = Self.tokenRanges(in: text)
        for (range, id) in tokens {
            body += Self.replacingTokens(in: String(text[index..<range.lowerBound])) { _ in "" }
            guard let path = paths[id] else { missing = true; index = range.upperBound; continue }
            if let last = body.last, !last.isWhitespace { body += " " }
            body += quote(path)
            if range.upperBound < text.endIndex, !text[range.upperBound].isWhitespace { body += " " }
            index = range.upperBound
        }
        body += Self.replacingTokens(in: String(text[index...])) { _ in "" }
        guard !missing else { throw WorkbenchError.message(L10n.text("附件路径缺失，未向终端发送。")) }
        guard paths.values.allSatisfy({ $0.rangeOfCharacter(from: .controlCharacters) == nil }) else {
            throw WorkbenchError.message(L10n.text("附件路径无效，未向终端插入。"))
        }
        return Self.normalizedSpacing(body)
    }
    /// 去掉末尾空白，统一换行为 `\n`。不改动其他空白，用户写的格式原样保留。
    static func normalizedSpacing(_ text: String) -> String {
        var result = text.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
        while let last = result.last, last.isWhitespace { result.removeLast() }
        return result
    }
}

/// 最近发送的记录；只存本机。
public struct ComposerHistoryEntry: Codable, Equatable, Sendable, Identifiable {
    public var id: UUID
    public var draft: ComposerDraft
    public var sent: Date
    public init(id: UUID = UUID(), draft: ComposerDraft, sent: Date = Date()) { self.id = id; self.draft = draft; self.sent = sent }
}

/// 按终端（会话 ID）保存的草稿与全局最近发送记录。
public struct ComposerState: Codable, Equatable, Sendable {
    public static let historyLimit = 20
    public var drafts: [UUID: ComposerDraft]
    public var history: [ComposerHistoryEntry]
    public init(drafts: [UUID: ComposerDraft] = [:], history: [ComposerHistoryEntry] = []) { self.drafts = drafts; self.history = history }
    public mutating func record(_ draft: ComposerDraft, at date: Date = Date()) {
        history.removeAll { $0.draft.text == draft.text && $0.draft.attachments.map(\.path) == draft.attachments.map(\.path) }
        history.insert(ComposerHistoryEntry(draft: draft, sent: date), at: 0)
        if history.count > Self.historyLimit { history.removeLast(history.count - Self.historyLimit) }
    }
}
