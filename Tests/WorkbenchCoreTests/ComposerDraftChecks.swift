import Foundation
import WorkbenchCore

/// 可视化输入框草稿：附件标签与文本同步、渲染路径、上限与历史。
func checkComposerDraft() throws {
    let t1 = ComposerDraft.token(1), t2 = ComposerDraft.token(2)
    var draft = ComposerDraft(text: "看 \(t1) 和 \(t2) 的差异\n第二行  ", attachments: [
        .init(id: 1, path: "/tmp/a.png", name: "a.png", isImage: true),
        .init(id: 2, path: "/tmp/b c.log", name: "b c.log", isImage: false)])
    try expect(ComposerDraft.referencedIDs(in: draft.text) == [1, 2], "按出现顺序解析附件标签")
    try draft.validate()
    let rendered = try draft.rendered(paths: [1: "/r/a.png", 2: "/r/it's b.log"])
    try expect(rendered == "看 '/r/a.png' 和 '/r/it'\"'\"'s b.log' 的差异\n第二行", "标签替换为带引号路径，去掉末尾空白、保留换行")
    try rejects("缺少附件路径") { _ = try draft.rendered(paths: [1: "/r/a.png"]) }
    try rejects("路径含控制字符") { _ = try draft.rendered(paths: [1: "/r/a\n.png", 2: "/r/b"]) }

    // 标签紧贴文字时自动补空格，已有空白不重复。
    let tight = ComposerDraft(text: "看\(t1)和\(t2)\n结束", attachments: draft.attachments)
    try expect(try tight.rendered(paths: [1: "/r/a", 2: "/r/b"]) == "看 '/r/a' 和 '/r/b'\n结束", "标签紧贴文字时补空格，换行前不补")
    // 用户手打的方括号文字不是附件。
    let plain = ComposerDraft(text: "[图片1] 只是文字", attachments: [])
    try expect(try plain.rendered(paths: [:]) == "[图片1] 只是文字", "手打的 [图片1] 原样发送")

    // 编辑删掉标签后，附件随之移除；残留或损坏的定界字符被清理。
    var edited = draft
    edited.text = "只剩 \(t2)\u{E000}x\u{E001} 尾\u{E001}"
    edited.reconcile()
    try expect(edited.attachments.map(\.id) == [2] && edited.text == "只剩 \(t2)x 尾", "删除标签同步移除附件并清理残留定界")
    var removed = draft
    removed.remove(1)
    try expect(removed.attachments.map(\.id) == [2] && !removed.text.contains(t1), "移除附件同步删除文本中的标签")
    try expect(draft.nextAttachmentID == 3 && draft.visibleCount == "看 · 和 · 的差异\n第二行  ".count, "下一个编号与可见字数")

    // 同一附件引用两次：都替换。
    let twice = ComposerDraft(text: "\(t1) / \(t1)", attachments: [.init(id: 1, path: "/tmp/a", name: "a", isImage: false)])
    try expect(try twice.rendered(paths: [1: "/r/a"]) == "'/r/a' / '/r/a'", "同一附件多处引用都替换")

    // 校验：空、超长、未引用的附件、重复编号。
    try rejects("空草稿") { try ComposerDraft(text: " \n ").validate() }
    try rejects("超过 256 KB") { try ComposerDraft(text: String(repeating: "a", count: ComposerDraft.textLimit + 1)).validate() }
    try ComposerDraft(text: String(repeating: "a", count: ComposerDraft.textLimit)).validate()
    try rejects("附件未被引用") { try ComposerDraft(text: "x", attachments: [.init(id: 1, path: "/a", name: "a", isImage: false)]).validate() }
    try rejects("附件编号重复") { try ComposerDraft(text: t1, attachments: [.init(id: 1, path: "/a", name: "a", isImage: false), .init(id: 1, path: "/b", name: "b", isImage: false)]).validate() }
    try expect(ComposerDraft(text: "", attachments: [.init(id: 1, path: "/a", name: "a", isImage: true)]).isEmpty == false && ComposerDraft(text: "  ").isEmpty, "只有附件不算空")

    // 历史：最多 20 条，相同内容去重并移到最前。
    var state = ComposerState()
    for index in 0..<25 { state.record(ComposerDraft(text: "第 \(index) 条")) }
    try expect(state.history.count == 20 && state.history.first?.draft.text == "第 24 条", "最近发送最多保留 20 条")
    state.record(ComposerDraft(text: "第 10 条"))
    try expect(state.history.count == 20 && state.history.first?.draft.text == "第 10 条" && state.history.filter { $0.draft.text == "第 10 条" }.count == 1, "重复内容去重并移到最前")
    let id = UUID(); state.drafts[id] = draft
    let decoded = try JSONDecoder().decode(ComposerState.self, from: JSONEncoder().encode(state))
    try expect(decoded == state, "草稿与历史可编码保存")
    if L10n.language != .english { try expect(draft.attachments.map(\.label) == ["图片1", "文件2"] && ComposerDraft.Attachment(id: 3, path: "/d", name: "d", isImage: false, isDirectory: true).label == "文件夹3", "中文附件标签名") }
    print("PASS · 可视化输入框草稿：标签同步、路径渲染、上限与历史")
}
