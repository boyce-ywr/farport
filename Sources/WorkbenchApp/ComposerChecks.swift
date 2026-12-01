import AppKit
import WorkbenchCore
import OpenSSHBackend

/// 可视化输入框：真实 App 内展开/收起、标签胶囊、附件卡片，发送到本机/回环 SSH 普通终端与 tmux，
/// 终端程序逐字节收到“文本 + 带引号远端路径”且没有回车；发送失败保留草稿；草稿写入 composer.json。
/// 只使用随机 fp-composer-* tmux 会话。
@MainActor
enum ComposerChecks {
    static func run(workspace: Workspace, output: URL) async throws {
        let store = workspace.store
        // 本机终端必须是隔离的普通 Shell：带 SSH 环境时登录配置可能自动接入用户的 tmux/herdr，测试输入会落到用户会话里。
        let environment = ProcessInfo.processInfo.environment
        guard environment["SSH_CONNECTION"] == nil, environment["TMUX"] == nil, !environment.keys.contains(where: { $0.hasPrefix("HERDR_") || $0.hasPrefix("ZELLIJ") }) else {
            throw WorkbenchError.message("请经 scripts/check-composer.sh 运行：当前环境带 SSH/tmux/herdr 变量，本机终端可能接入用户会话")
        }
        defer { workspace.sessions.forEach { workspace.close($0) } }
        let image = store.paths.root.appendingPathComponent("输入框 图片.png")
        guard let bitmap = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: 12, pixelsHigh: 12, bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0),
              let png = bitmap.representation(using: .png, properties: [:]) else { throw WorkbenchError.message("无法创建图片夹具") }
        try png.write(to: image)
        let log = store.paths.root.appendingPathComponent("it's notes.log")
        try Data("日志内容\n".utf8).write(to: log)

        var targets: [(HostProfile?, Bool)] = [(nil, false), (nil, true)]
        // 回环 SSH 只测 tmux：直接附着本测试新建的会话。SSH 普通终端会执行远端登录 Shell，用户配置（如 SSH 下自动进 tmux）
        // 可能把它接入用户正在使用的会话；其写入方式与本机普通终端相同，上传路径由 SSH tmux 覆盖。
        if let loopback = store.hosts.first(where: { $0.address == "127.0.0.1" }) { targets.append((loopback, true)) }
        for (index, (host, tmux)) in targets.enumerated() {
            let place = (host == nil ? "本机" : "回环SSH") + (tmux ? " tmux" : "")
            var tmuxName: String?
            if tmux {
                let name = "fp-composer-\(index)-" + String(UUID().uuidString.prefix(6)).lowercased()
                let service = TmuxService(transport: store.transport, host: host)
                let created = try await Task.detached { try service.createSession(name: name) }.value
                tmuxName = name
                if let host { workspace.connect(host, tmux: created.id) } else { workspace.connectLocal(tmux: created.id) }
            } else if let host { workspace.connect(host) } else { workspace.connectLocal() }
            defer { if let tmuxName { let service = TmuxService(transport: store.transport, host: host); try? service.kill(session: tmuxName) } }
            guard let session = workspace.selectedTerminal, session.host?.id == host?.id, (session.tmuxID != nil) == tmux, session.multiplexer == nil else {
                throw WorkbenchError.message("\(place) 终端未按目标创建，已停止")
            }
            try await wait("\(place) 终端未连接") { session.connected && session.terminal.process.running }
            try await Task.sleep(for: .seconds(1))

            // 写入任何测试命令前，确认终端就在预期位置：普通终端不在任何多路复用器中；tmux 终端就在本测试创建的会话里。
            // 登录配置（例如 SSH 下自动 exec tmux）可能把终端接入用户自己的会话，此时立即停止，不再发送任何输入。
            let probe = "FPENV" + String(index)
            session.terminal.send(txt: "printf '%s_%s_%s\\n' \(probe)A \"${TMUX:+tmux:$(tmux display-message -p '#S' 2>/dev/null)}${HERDR_SOCKET_PATH:+herdr}${ZELLIJ:+zellij}\" END\r")
            try await wait("\(place) 无法确认终端环境，已停止") { screenText(session).contains(probe + "A_") && screenText(session).contains("_END\n") }
            let expected = tmuxName.map { probe + "A_tmux:" + $0 + "_END" } ?? (probe + "A__END")
            guard screenText(session).contains(expected) else { throw WorkbenchError.message("\(place) 终端不在预期会话中，已停止以免写入用户会话") }
            // 接收程序：原始模式逐字节读到 Ctrl-D（0x04）为止，统计回车（0x0d）个数，再把内容按 | 连接打印。
            // 标记拼接生成（命令行里只有 A/B 两半），避免回显的命令行提前匹配。
            let marker = "FPCOMPOSER" + String(index)
            let receiver = "m=\(marker)A; m=${m%A}; f=$(mktemp); stty raw -echo; printf '%s_READY\\r\\n' \"$m\"; while IFS= read -r -n1 -d '' c; do [ \"$c\" = $'\\x04' ] && break; printf '%s' \"$c\" >> \"$f\"; done; stty sane; printf '\\n%s_CR=%s\\n' \"$m\" \"$(tr -cd '\\r' < \"$f\" | wc -c | tr -d ' ')\"; printf '%s_GOT[' \"$m\"; tr '\\n' '|' < \"$f\"; printf ']END\\n'; rm -f \"$f\""
            session.terminal.send(txt: "bash -c " + RemotePath.quote(receiver) + "\r")
            try await wait({ "\(place) 接收程序未就绪：\(screenText(session).trimmingCharacters(in: .whitespacesAndNewlines).suffix(400).debugDescription)" }) { screenText(session).contains(marker + "_READY\n") || screenText(session).contains(marker + "_READY\r") }
            let composer = workspace.composer(for: session)
            workspace.toggleComposer()
            try await wait("\(place) 输入框未展开") { composer.expanded && composer.editor.textView?.window != nil }
            guard workspace.composer(for: session) === composer else { throw WorkbenchError.message("\(place) 输入框不唯一") }
            if index == 0 { try await checkClickAndScreenshotPaste(session: session, composer: composer, workspace: workspace) }
            composer.editor.textView?.insertText("第一行：看", replacementRange: NSRange(location: NSNotFound, length: 0))
            composer.add(files: [image])
            composer.editor.textView?.insertText("和", replacementRange: NSRange(location: NSNotFound, length: 0))
            composer.add(files: [log])
            composer.editor.textView?.insertText("\n第二行 ", replacementRange: NSRange(location: NSNotFound, length: 0))
            try await Task.sleep(for: .milliseconds(200))
            guard composer.draft.attachments.map(\.name) == ["输入框 图片.png", "it's notes.log"],
                  ComposerDraft.referencedIDs(in: composer.draft.text) == [1, 2] else {
                throw WorkbenchError.message("\(place) 附件或标签不一致：\(composer.draft.text.debugDescription)")
            }
            guard store.composerDraft(session.id) == composer.draft else { throw WorkbenchError.message("\(place) 草稿未同步到存储") }
            if index == 0 { try snapshot(session.terminal.window, output.deletingPathExtension().appendingPathExtension("expanded.png")) }

            // 删除胶囊再撤销：附件随之移除并恢复。
            if let view = composer.editor.textView {
                let storage = view.textStorage!
                var range: NSRange?
                storage.enumerateAttribute(.attachment, in: NSRange(location: 0, length: storage.length)) { value, found, stop in
                    if (value as? ComposerTokenAttachment)?.id == 2 { range = found; stop.pointee = true }
                }
                guard let range else { throw WorkbenchError.message("\(place) 找不到附件胶囊") }
                view.breakUndoCoalescing()
                // 真实按键产生的编辑在事件循环结束时各自成组；脚本里先结束已打开的组，再把删除单独成组。
                while (view.undoManager?.groupingLevel ?? 0) > 0 { view.undoManager?.endUndoGrouping() }
                view.undoManager?.beginUndoGrouping()
                view.setSelectedRange(NSRange(location: range.location + 1, length: 0)); view.deleteBackward(nil)
                view.undoManager?.endUndoGrouping()
                guard composer.draft.attachments.map(\.id) == [1] else { throw WorkbenchError.message("\(place) 删除胶囊未移除附件") }
                view.undoManager?.undo()
                guard composer.draft.attachments.map(\.id) == [1, 2] else { throw WorkbenchError.message("\(place) 撤销未恢复附件：\(composer.draft.attachments.map(\.id)) 文本=\(composer.draft.text.debugDescription) 显示=\(view.draftText.debugDescription)") }
            }

            composer.send()
            try await wait("\(place) 发送未完成", timeout: 60) { !composer.sending && (composer.failure != nil || composer.draft.isEmpty) }
            if let failure = composer.failure { throw WorkbenchError.message("\(place) 发送失败：\(failure)") }
            guard !composer.expanded, store.composer.history.first?.draft.attachments.count == 2, store.composerDraft(session.id).isEmpty else {
                throw WorkbenchError.message("\(place) 发送后未清空、收起或记录历史")
            }
            // 结束接收：Ctrl-D 让接收程序退出；收到的内容中不能有回车，换行按 | 显示。
            session.terminal.send(txt: "\u{04}")
            try await wait("\(place) 接收程序未输出") { screenText(session).contains("]END") && screenText(session).contains(marker + "_CR=") }
            let screen = screenText(session)
            guard screen.contains(marker + "_CR=0") else { throw WorkbenchError.message("\(place) 终端收到了回车") }
            guard let start = screen.range(of: marker + "_GOT[", options: .backwards), let end = screen[start.upperBound...].range(of: "]END") else {
                throw WorkbenchError.message("\(place) 无法读取接收结果")
            }
            // 终端缓冲区：全角字符后有 \0 占位单元，长行被自动折行，读出时都去掉。
            let received = String(screen[start.upperBound..<end.lowerBound]).replacingOccurrences(of: "\n", with: "").replacingOccurrences(of: "\0", with: "")
            guard received.hasPrefix("第一行：看 '/"), received.contains("输入框 图片.png' 和 '/"), received.contains("it'\"'\"'s notes.log'"),
                  received.hasSuffix("|第二行") else { throw WorkbenchError.message("\(place) 终端收到的内容不正确：\(received.debugDescription)") }
            let paths = received.components(separatedBy: "'").filter { $0.hasPrefix("/") }
            guard paths.allSatisfy({ $0.contains(".farport-attachments-") }) else { throw WorkbenchError.message("\(place) 路径不在附件目录：\(received)") }
            print("PASS · \(place)：输入框标签/附件、删除撤销、上传后整段写入终端且不回车，发送后清空收起并记录历史")
        }

        // 失败保留草稿：断开的终端不能发送。
        workspace.connectLocal()
        guard let offline = workspace.selectedTerminal, offline.isLocal else { throw WorkbenchError.message("离线终端未创建") }
        try await wait("终端未连接") { offline.connected }
        let composer = workspace.composer(for: offline)
        composer.expand()
        try await wait("输入框未展开") { composer.editor.textView?.window != nil }
        composer.editor.textView?.insertText("断线后保留", replacementRange: NSRange(location: NSNotFound, length: 0))
        composer.collapse()
        try await Task.sleep(for: .milliseconds(300))
        try snapshot(offline.terminal.window, output.deletingPathExtension().appendingPathExtension("collapsed.png"))
        offline.close()
        try await wait("终端未断开") { !offline.connected }
        composer.send()
        guard composer.failure != nil, composer.draft.text == "断线后保留" else { throw WorkbenchError.message("断开后发送未拒绝或丢失草稿") }
        store.flushComposer()
        let saved = try JSONDecoder().decode(ComposerState.self, from: Data(contentsOf: store.composerURL))
        // 各终端发送的内容相同（附件路径也相同），最近发送去重后只有一条。
        guard saved.drafts[offline.id]?.text == "断线后保留", saved.history.count == 1 else {
            throw WorkbenchError.message("composer.json 未保存草稿或历史：草稿=\(saved.drafts[offline.id]?.text.debugDescription ?? "无") 历史=\(saved.history.count)/\(targets.count)")
        }
        print("PASS · 断线时拒绝发送且保留草稿；草稿与最近发送写入 composer.json")
    }

    /// 用真实鼠标事件点击空输入框下方的空白处，焦点应进入编辑器；再经菜单动作 ⌘V 粘贴系统截图格式（PNG + TIFF）的剪贴板，
    /// 应成为图片附件而不是进入终端。测试前保存剪贴板，结束后原样恢复。
    private static func checkClickAndScreenshotPaste(session: TerminalSession, composer: TerminalComposer, workspace: Workspace) async throws {
        guard let view = composer.editor.textView, let scroll = view.enclosingScrollView, let window = view.window else { throw WorkbenchError.message("找不到输入框编辑器") }
        window.makeFirstResponder(session.terminal)
        try await Task.sleep(for: .milliseconds(200))
        let target = scroll.convert(NSPoint(x: scroll.bounds.midX, y: scroll.isFlipped ? scroll.bounds.maxY - 12 : scroll.bounds.minY + 12), to: nil)
        for type in [NSEvent.EventType.leftMouseDown, .leftMouseUp] {
            if let event = NSEvent.mouseEvent(with: type, location: target, modifierFlags: [], timestamp: ProcessInfo.processInfo.systemUptime, windowNumber: window.windowNumber, context: nil, eventNumber: 0, clickCount: 1, pressure: type == .leftMouseDown ? 1 : 0) {
                window.sendEvent(event)
            }
        }
        try await Task.sleep(for: .milliseconds(200))
        guard window.firstResponder === view else {
            throw WorkbenchError.message("点击输入框空白处后焦点没有进入编辑器（当前：\(String(describing: window.firstResponder.map { type(of: $0) }))，编辑器高度 \(Int(view.frame.height))/\(Int(scroll.contentSize.height))）")
        }
        let clipboard = NSPasteboard.general
        let previous = clipboard.pasteboardItems?.map { item in item.types.compactMap { type in item.data(forType: type).map { (type, $0) } } }
        defer {
            clipboard.clearContents()
            if let previous { clipboard.writeObjects(previous.map { values in let item = NSPasteboardItem(); for (type, data) in values { item.setData(data, forType: type) }; return item }) }
        }
        guard let bitmap = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: 40, pixelsHigh: 24, bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0),
              let png = bitmap.representation(using: .png, properties: [:]), let tiff = bitmap.tiffRepresentation,
              let jpeg = bitmap.representation(using: .jpeg, properties: [:]) else { throw WorkbenchError.message("无法创建截图夹具") }
        // 各类截图工具常见的剪贴板格式；JPEG-only 与只带 TIFF 的情况曾被当成纯文本粘贴。
        let variants: [(String, [(NSPasteboard.PasteboardType, Data)])] = [
            ("系统截图 PNG+TIFF", [(.png, png), (.tiff, tiff)]),
            ("仅 TIFF", [(.tiff, tiff)]),
            ("仅 JPEG", [(NSPasteboard.PasteboardType("public.jpeg"), jpeg)]),
            ("图片 + 占位文本", [(.tiff, tiff), (.string, Data("\u{FFFC}".utf8))]),
        ]
        for (name, values) in variants {
            clipboard.clearContents()
            let item = NSPasteboardItem(); for (type, data) in values { item.setData(data, forType: type) }
            clipboard.writeObjects([item])
            let draftBefore = workspace.attachmentDraft, countBefore = composer.draft.attachments.count
            // 真实 ⌘V 按键：经主菜单分派到第一响应者。
            guard let key = NSEvent.keyEvent(with: .keyDown, location: .zero, modifierFlags: .command, timestamp: ProcessInfo.processInfo.systemUptime, windowNumber: window.windowNumber, context: nil, characters: "v", charactersIgnoringModifiers: "v", isARepeat: false, keyCode: 9) else { throw WorkbenchError.message("无法构造按键") }
            NSApp.sendEvent(key)
            try await Task.sleep(for: .milliseconds(500))
            guard workspace.attachmentDraft === draftBefore else { throw WorkbenchError.message("\(name)：截图被粘贴到了终端，而不是输入框") }
            guard composer.draft.attachments.count == countBefore + 1, let pasted = composer.draft.attachments.last, pasted.isImage,
                  ComposerDraft.referencedIDs(in: composer.draft.text).last == pasted.id else {
                throw WorkbenchError.message("\(name)：没有成为输入框图片附件：\(composer.draft.text.debugDescription) \(composer.failure ?? "")")
            }
            guard ComposerDraft.previewText(composer.draft.text, { _ in "" }).trimmingCharacters(in: .whitespaces).isEmpty else {
                throw WorkbenchError.message("\(name)：除图片标签外还插入了文本：\(composer.draft.text.debugDescription)")
            }
        }
        // Finder 复制的图片文件：成为图片附件，引用原文件。
        let finderFile = workspace.store.paths.root.appendingPathComponent("finder 截图.png")
        try png.write(to: finderFile)
        clipboard.clearContents(); clipboard.writeObjects([finderFile as NSURL])
        let beforeFinder = composer.draft.attachments.count
        if let key = NSEvent.keyEvent(with: .keyDown, location: .zero, modifierFlags: .command, timestamp: ProcessInfo.processInfo.systemUptime, windowNumber: window.windowNumber, context: nil, characters: "v", charactersIgnoringModifiers: "v", isARepeat: false, keyCode: 9) { NSApp.sendEvent(key) }
        try await Task.sleep(for: .milliseconds(400))
        guard composer.draft.attachments.count == beforeFinder + 1, composer.draft.attachments.last?.path == finderFile.standardizedFileURL.path else {
            throw WorkbenchError.message("Finder 复制的文件没有成为附件")
        }
        composer.discard()
        // 普通文字仍按纯文本粘贴。
        clipboard.clearContents(); clipboard.setString("普通文字 abc", forType: .string)
        if let key = NSEvent.keyEvent(with: .keyDown, location: .zero, modifierFlags: .command, timestamp: ProcessInfo.processInfo.systemUptime, windowNumber: window.windowNumber, context: nil, characters: "v", charactersIgnoringModifiers: "v", isARepeat: false, keyCode: 9) { NSApp.sendEvent(key) }
        try await Task.sleep(for: .milliseconds(400))
        guard composer.draft.text == "普通文字 abc", composer.draft.attachments.isEmpty else { throw WorkbenchError.message("普通文字粘贴异常：\(composer.draft.text.debugDescription)") }
        composer.discard()
        print("PASS · 点击输入框空白处获得焦点；真实 ⌘V 粘贴 PNG+TIFF、仅 TIFF、仅 JPEG、图片加占位文本与 Finder 文件都成为附件，普通文字仍按文本粘贴")
    }
    private static func screenText(_ session: TerminalSession) -> String {
        String(decoding: session.terminal.getTerminal().getBufferAsData(), as: UTF8.self)
    }
    private static func snapshot(_ window: NSWindow?, _ url: URL) throws {
        guard let content = window?.contentView, let bitmap = content.bitmapImageRepForCachingDisplay(in: content.bounds) else { return }
        content.cacheDisplay(in: content.bounds, to: bitmap)
        try bitmap.representation(using: .png, properties: [:])?.write(to: url)
    }
    private static func wait(_ message: String, timeout: TimeInterval = 30, _ condition: () async -> Bool) async throws {
        try await wait({ message }, timeout: timeout, condition)
    }
    private static func wait(_ message: () -> String, timeout: TimeInterval = 30, _ condition: () async -> Bool) async throws {
        let deadline = Date().addingTimeInterval(timeout)
        while !(await condition()) {
            guard Date() < deadline else { throw WorkbenchError.message(message()) }
            try await Task.sleep(for: .milliseconds(100))
        }
    }
}
