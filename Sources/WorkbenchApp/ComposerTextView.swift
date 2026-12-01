import AppKit
import SwiftUI
import WorkbenchCore

/// 附件标签在编辑区中的胶囊：一个不可拆分的字符，删除即移除附件。
final class ComposerTokenAttachment: NSTextAttachment {
    let id: Int
    init(id: Int, label: String, image: Bool, missing: Bool, font: NSFont) {
        self.id = id
        super.init(data: nil, ofType: nil)
        let cell = ComposerTokenCell(label: label, symbol: image ? "photo" : "doc", missing: missing, font: font)
        attachmentCell = cell
    }
    required init?(coder: NSCoder) { nil }
}

private final class ComposerTokenCell: NSTextAttachmentCell {
    let label: String, symbol: String, missing: Bool, labelFont: NSFont
    init(label: String, symbol: String, missing: Bool, font: NSFont) {
        self.label = label; self.symbol = symbol; self.missing = missing
        labelFont = NSFont.systemFont(ofSize: font.pointSize - 1, weight: .medium)
        super.init()
    }
    required init(coder: NSCoder) { fatalError() }
    private var textSize: NSSize { (label as NSString).size(withAttributes: [.font: labelFont]) }
    override func cellSize() -> NSSize { NSSize(width: ceil(textSize.width) + 30, height: ceil(labelFont.ascender - labelFont.descender) + 4) }
    override func cellBaselineOffset() -> NSPoint { NSPoint(x: 0, y: labelFont.descender - 2) }
    override func draw(withFrame frame: NSRect, in controlView: NSView?) {
        let rect = frame.insetBy(dx: 1, dy: 0.5)
        let tint = missing ? NSColor.systemOrange : NSColor.systemTeal
        tint.withAlphaComponent(0.16).setFill()
        let path = NSBezierPath(roundedRect: rect, xRadius: rect.height / 2, yRadius: rect.height / 2); path.fill()
        tint.withAlphaComponent(0.45).setStroke(); path.lineWidth = 0.8; path.stroke()
        let configuration = NSImage.SymbolConfiguration(pointSize: labelFont.pointSize - 1, weight: .medium).applying(.init(paletteColors: [tint]))
        if let image = NSImage(systemSymbolName: missing ? "exclamationmark.triangle" : symbol, accessibilityDescription: nil)?.withSymbolConfiguration(configuration) {
            image.draw(in: NSRect(origin: NSPoint(x: rect.minX + 7, y: rect.midY - image.size.height / 2), size: image.size), from: .zero, operation: .sourceOver, fraction: 1, respectFlipped: true, hints: nil)
        }
        let attributes: [NSAttributedString.Key: Any] = [.font: labelFont, .foregroundColor: NSColor.labelColor]
        (label as NSString).draw(at: NSPoint(x: rect.minX + 22, y: rect.midY - textSize.height / 2), withAttributes: attributes)
    }
}

/// 纯文本编辑器：附件标签显示为胶囊；⌘↩ 发送，⌘⇧↩ 发送并回车，Esc 收起；粘贴与拖入图片/文件转为附件。
final class ComposerTextView: NSTextView {
    var onChange: ((String) -> Void)?
    var onSend: ((Bool) -> Void)?
    var onEscape: (() -> Void)?
    var onPasteAttachments: ((NSPasteboard) -> Bool)?
    var onDropFiles: (([URL]) -> Void)?
    var tokenInfo: ((Int) -> (label: String, image: Bool, missing: Bool)?)?
    private var applying = false
    var editorFont: NSFont { NSFont.systemFont(ofSize: 13) }

    func configure() {
        isRichText = false; importsGraphics = false; allowsUndo = true; usesFindBar = true; isIncrementalSearchingEnabled = true
        isAutomaticQuoteSubstitutionEnabled = false; isAutomaticDashSubstitutionEnabled = false; isAutomaticTextReplacementEnabled = false
        isAutomaticSpellingCorrectionEnabled = false; isContinuousSpellCheckingEnabled = false; smartInsertDeleteEnabled = false
        font = editorFont; textColor = .labelColor; drawsBackground = false
        textContainerInset = NSSize(width: 10, height: 8)
        typingAttributes = [.font: editorFont, .foregroundColor: NSColor.labelColor]
        registerForDraggedTypes(Self.attachmentTypes)
    }
    /// 草稿文本 → 显示：标签替换为胶囊附件字符。
    func reload(_ text: String) {
        applying = true; defer { applying = false }
        let output = NSMutableAttributedString()
        var plain = ""
        func flush() { if !plain.isEmpty { output.append(NSAttributedString(string: plain, attributes: typingAttributes)); plain = "" } }
        var index = text.startIndex
        while index < text.endIndex {
            let character = text[index]
            if character == ComposerDraft.open, let end = text[text.index(after: index)...].firstIndex(of: ComposerDraft.close),
               let id = Int(text[text.index(after: index)..<end]) {
                flush(); output.append(token(id)); index = text.index(after: end); continue
            }
            plain.append(character); index = text.index(after: index)
        }
        flush()
        textStorage?.setAttributedString(output)
        undoManager?.removeAllActions()
    }
    private func token(_ id: Int) -> NSAttributedString {
        let info = tokenInfo?(id) ?? (label: "#\(id)", image: false, missing: true)
        let attachment = ComposerTokenAttachment(id: id, label: info.label, image: info.image, missing: info.missing, font: editorFont)
        let string = NSMutableAttributedString(attachment: attachment)
        string.addAttributes(typingAttributes, range: NSRange(location: 0, length: string.length))
        return string
    }
    /// 显示 → 草稿文本。
    var draftText: String {
        guard let storage = textStorage else { return string }
        var result = ""
        storage.enumerateAttributes(in: NSRange(location: 0, length: storage.length)) { attributes, range, _ in
            if let attachment = attributes[.attachment] as? ComposerTokenAttachment { result += ComposerDraft.token(attachment.id) }
            else {
                // 去掉用户粘贴进来的定界字符，防止伪造标签。
                let piece = (storage.string as NSString).substring(with: range).replacingOccurrences(of: "\u{FFFC}", with: "")
                result += piece.filter { $0 != ComposerDraft.open && $0 != ComposerDraft.close }
            }
        }
        return result
    }
    /// 在光标处插入包含标签的文本（例如新添加附件）。
    func insertToken(_ text: String) {
        window?.makeFirstResponder(self)
        let fragment = NSMutableAttributedString()
        var plain = ""
        var index = text.startIndex
        while index < text.endIndex {
            if text[index] == ComposerDraft.open, let end = text[text.index(after: index)...].firstIndex(of: ComposerDraft.close), let id = Int(text[text.index(after: index)..<end]) {
                if !plain.isEmpty { fragment.append(NSAttributedString(string: plain, attributes: typingAttributes)); plain = "" }
                fragment.append(token(id)); index = text.index(after: end); continue
            }
            plain.append(text[index]); index = text.index(after: index)
        }
        if !plain.isEmpty { fragment.append(NSAttributedString(string: plain, attributes: typingAttributes)) }
        breakUndoCoalescing()
        let range = selectedRange()
        guard shouldChangeText(in: range, replacementString: fragment.string) else { return }
        textStorage?.replaceCharacters(in: range, with: fragment)
        didChangeText()
        setSelectedRange(NSRange(location: range.location + fragment.length, length: 0))
        breakUndoCoalescing()
    }
    /// 附件状态（如已失效）变化时重绘胶囊。
    func refreshTokens() { let selection = selectedRanges; reload(draftText); selectedRanges = selection }
    override func didChangeText() {
        super.didChangeText()
        typingAttributes = [.font: editorFont, .foregroundColor: NSColor.labelColor]
        if !applying { onChange?(draftText) }
    }
    override func keyDown(with event: NSEvent) {
        let flags = event.modifierFlags.intersection(.deviceIndependentFlagsMask)
        if event.keyCode == 36 || event.keyCode == 76, flags.contains(.command) { onSend?(flags.contains(.shift)); return }
        if event.keyCode == 53, !hasMarkedText() { onEscape?(); return }
        super.keyDown(with: event)
    }
    /// 纯文本 NSTextView 默认只声明文本类型；剪贴板只有截图或文件时，“粘贴”菜单会被判为不可用，⌘V 直接被忽略。
    /// 这里补上文件与图片类型，让粘贴能到达下面的附件处理。
    static let attachmentTypes: [NSPasteboard.PasteboardType] = [.fileURL, .png, .tiff] + NSImage.imageTypes.map { NSPasteboard.PasteboardType($0) }
    override var readablePasteboardTypes: [NSPasteboard.PasteboardType] {
        super.readablePasteboardTypes + Self.attachmentTypes.filter { !super.readablePasteboardTypes.contains($0) }
    }
    override func validateUserInterfaceItem(_ item: any NSValidatedUserInterfaceItem) -> Bool {
        if item.action == #selector(paste(_:)), isEditable, NSPasteboard.general.availableType(from: Self.attachmentTypes) != nil { return true }
        return super.validateUserInterfaceItem(item)
    }
    override func paste(_ sender: Any?) {
        if onPasteAttachments?(NSPasteboard.general) == true { return }
        pasteAsPlainText(sender)
    }
    override func readSelection(from pboard: NSPasteboard, type: NSPasteboard.PasteboardType) -> Bool {
        if let text = pboard.string(forType: .string) { insertText(text, replacementRange: selectedRange()); return true }
        return super.readSelection(from: pboard, type: type)
    }
    override func draggingEntered(_ sender: NSDraggingInfo) -> NSDragOperation {
        if sender.draggingPasteboard.availableType(from: Self.attachmentTypes) != nil { return .copy }
        return super.draggingEntered(sender)
    }
    override func performDragOperation(_ sender: NSDraggingInfo) -> Bool {
        let pasteboard = sender.draggingPasteboard
        if pasteboard.availableType(from: Self.attachmentTypes) != nil {
            let point = convert(sender.draggingLocation, from: nil)
            setSelectedRange(NSRange(location: characterIndexForInsertion(at: point), length: 0))
            return onPasteAttachments?(pasteboard) ?? false
        }
        return super.performDragOperation(sender)
    }
}

/// SwiftUI 包装：滚动容器 + 编辑器。
struct ComposerEditor: NSViewRepresentable {
    @ObservedObject var composer: TerminalComposer
    func makeNSView(context: Context) -> NSScrollView {
        let scroll = ComposerTextView.scrollableTextView()
        scroll.drawsBackground = false; scroll.hasVerticalScroller = true; scroll.autohidesScrollers = true; scroll.borderType = .noBorder
        // 用自定义子类替换默认文本视图。
        let old = scroll.documentView as! NSTextView
        let view = ComposerTextView(frame: old.frame, textContainer: old.textContainer)
        view.autoresizingMask = old.autoresizingMask; view.minSize = old.minSize; view.maxSize = old.maxSize
        view.isVerticallyResizable = true; view.isHorizontallyResizable = false
        view.textContainer?.widthTracksTextView = true
        scroll.documentView = view
        view.configure()
        bind(view)
        view.reload(composer.draft.text)
        composer.editor.textView = view
        return scroll
    }
    func updateNSView(_ scroll: NSScrollView, context: Context) {
        guard let view = scroll.documentView as? ComposerTextView else { return }
        bind(view)
        if composer.editor.textView !== view { composer.editor.textView = view }
    }
    private func bind(_ view: ComposerTextView) {
        let composer = composer
        view.onChange = { [weak composer] text in composer?.textChanged(text) }
        view.onSend = { [weak composer] enter in composer?.send(pressEnter: enter) }
        view.onEscape = { [weak composer] in composer?.collapse() }
        view.onPasteAttachments = { [weak composer] pasteboard in composer?.paste(from: pasteboard) ?? false }
        view.tokenInfo = { [weak composer] id in
            guard let composer, let attachment = composer.draft.attachments.first(where: { $0.id == id }) else { return nil }
            return (attachment.label, attachment.isImage, composer.missing(attachment))
        }
    }
}
