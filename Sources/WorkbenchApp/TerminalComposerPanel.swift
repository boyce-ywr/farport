import AppKit
import SwiftUI
import WorkbenchCore

/// 终端窗格底部的可视化输入框：收起时为一条细条，展开后为附件卡片 + 编辑区 + 操作栏。
struct TerminalComposerPanel: View {
    @ObservedObject var composer: TerminalComposer
    @ObservedObject var session: TerminalSession
    @ObservedObject var store: AppStore
    let paneHeight: CGFloat
    @ViewState private var dragStart: CGFloat?
    @ViewState private var showHistory = false

    private var editorHeight: CGFloat {
        let available = max(120, paneHeight - 30)
        return min(available * 0.7, max(120, available * composer.heightRatio))
    }
    var body: some View {
        VStack(spacing: 0) {
            if composer.expanded { expandedBody.transition(.move(edge: .bottom).combined(with: .opacity)) }
            else { collapsedBar.transition(.opacity) }
        }
        .animation(.easeOut(duration: 0.18), value: composer.expanded)
        .sheet(item: Binding(get: { composer.upload?.showContainerPicker == true ? composer.upload : nil }, set: { if $0 == nil { composer.upload?.showContainerPicker = false } })) { upload in
            if let selection = upload.containerSelection { ContainerAttachmentPicker(draft: upload, selection: selection) }
        }
    }

    // MARK: 收起
    private var collapsedBar: some View {
        Button { composer.expand() } label: {
            HStack(spacing: 7) {
                Image(systemName: "square.and.pencil").font(.system(size: 11, weight: .medium)).foregroundStyle(.teal)
                if composer.draft.isEmpty {
                    Text(L10n.text("编辑输入…")).foregroundStyle(.secondary)
                } else {
                    Text(L10n.text("草稿")).foregroundStyle(.teal)
                    Text(summary).foregroundStyle(.secondary).monospacedDigit()
                    Text(preview).foregroundStyle(.tertiary).lineLimit(1).truncationMode(.tail)
                }
                Spacer(minLength: 8)
                Text("⌘⇧E").font(.system(size: 10, design: .monospaced)).foregroundStyle(.tertiary)
                Image(systemName: "chevron.up").font(.system(size: 9, weight: .semibold)).foregroundStyle(.tertiary)
            }.font(.system(size: 11)).padding(.horizontal, 12).frame(height: 28).contentShape(Rectangle())
        }.buttonStyle(.plain)
            .background(Color.primary.opacity(0.03))
            .overlay(alignment: .top) { Rectangle().fill(Color.primary.opacity(0.08)).frame(height: 1) }
            .help(L10n.text("展开可视化输入框，编辑长文本和附件后再发送到终端"))
            .interactionFrame("composer.bar.\(session.id.uuidString)")
    }
    private var summary: String {
        let count = composer.draft.visibleCount, files = composer.draft.attachments.count
        return files == 0 ? L10n.text("\(count) 字") : L10n.text("\(count) 字 · \(files) 个附件")
    }
    private var preview: String {
        composer.draft.textForPreview.replacingOccurrences(of: "\n", with: " ")
    }

    // MARK: 展开
    private var expandedBody: some View {
        VStack(spacing: 0) {
            resizeHandle
            if !composer.draft.attachments.isEmpty { attachmentStrip; Divider().opacity(0.5) }
            ComposerEditor(composer: composer)
                .frame(height: editorHeight)
                .overlay(alignment: .topLeading) {
                    if composer.draft.text.isEmpty {
                        Text(L10n.text("输入要发送到终端的内容。可拖入或粘贴图片、文件作为附件；⌘↩ 发送，Esc 收起。"))
                            .font(.system(size: 13)).foregroundStyle(.tertiary).padding(.horizontal, 15).padding(.vertical, 8).allowsHitTesting(false)
                    }
                }
            if let failure = composer.failure {
                HStack(spacing: 6) {
                    Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange)
                    Text(failure).foregroundStyle(.primary).lineLimit(2).textSelection(.enabled)
                    Spacer()
                    Button { composer.failure = nil } label: { Image(systemName: "xmark") }.buttonStyle(.borderless)
                }.font(.system(size: 11)).padding(.horizontal, 12).padding(.vertical, 6).background(Color.orange.opacity(0.08))
            }
            toolbar
        }
        .background(Color(nsColor: .textBackgroundColor).opacity(0.55))
        .overlay(alignment: .top) { Rectangle().fill(Color.teal.opacity(0.35)).frame(height: 1) }
    }
    private var resizeHandle: some View {
        ZStack {
            Color.clear.frame(height: 8)
            Capsule().fill(Color.primary.opacity(0.18)).frame(width: 34, height: 3)
        }.contentShape(Rectangle())
            .onHover { inside in if inside { NSCursor.resizeUpDown.set() } else { NSCursor.arrow.set() } }
            .gesture(DragGesture(minimumDistance: 1).onChanged { value in
                let start = dragStart ?? composer.heightRatio
                if dragStart == nil { dragStart = start }
                let available = max(1, paneHeight - 30)
                composer.heightRatio = min(0.7, max(0.15, start - value.translation.height / available))
            }.onEnded { _ in dragStart = nil })
            .help(L10n.text("拖动调整输入框高度"))
    }
    private var attachmentStrip: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(composer.draft.attachments) { attachment in
                    ComposerAttachmentCard(attachment: attachment, missing: composer.missing(attachment),
                                           open: { composer.preview(attachment) }, remove: { composer.remove(attachment.id) })
                }
            }.padding(.horizontal, 12).padding(.vertical, 8)
        }
    }
    private var toolbar: some View {
        HStack(spacing: 10) {
            Button { composer.chooseFiles() } label: { Label(L10n.text("添加附件"), systemImage: "paperclip") }
                .help(L10n.text("选择文件或文件夹；也可以直接拖入或粘贴"))
            Button { showHistory.toggle() } label: { Label(L10n.text("最近发送"), systemImage: "clock.arrow.circlepath") }
                .disabled(store.composer.history.isEmpty)
                .popover(isPresented: $showHistory, arrowEdge: .bottom) { historyList }
            if !composer.draft.isEmpty {
                Button(role: .destructive) {
                    if confirm(L10n.text("清空输入框？"), L10n.text("文本和附件列表会被清空；原文件不受影响。")) { composer.discard() }
                } label: { Label(L10n.text("清空"), systemImage: "trash") }
            }
            Spacer(minLength: 8)
            if composer.sending {
                ProgressView().controlSize(.small)
                Text(composer.upload.map { $0.status } ?? composer.stage).foregroundStyle(.secondary).lineLimit(1).frame(maxWidth: 220, alignment: .trailing)
                Button(L10n.text("取消")) { composer.cancelSend() }
            } else {
                Text(summary).foregroundStyle(.tertiary).monospacedDigit().padding(.trailing, 4)
                Button(L10n.text("收起")) { composer.collapse() }.buttonStyle(.bordered).controlSize(.small).help("Esc")
                Button(L10n.text("发送并回车")) { composer.send(pressEnter: true) }.buttonStyle(.bordered).controlSize(.small)
                    .disabled(composer.draft.isEmpty || !session.connected).help("⌘⇧↩")
                Button { composer.send() } label: { Label(L10n.text("发送到终端"), systemImage: "paperplane.fill") }
                    .buttonStyle(.borderedProminent).tint(.teal).controlSize(.small)
                    .disabled(composer.draft.isEmpty || !session.connected)
                    .help(L10n.text("⌘↩ · 上传附件后把整段内容写入终端输入行，不自动回车"))
            }
        }.font(.system(size: 11)).buttonStyle(.borderless).padding(.horizontal, 12).frame(height: 36)
            .background(Color.primary.opacity(0.03))
    }
    private var historyList: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(L10n.text("最近发送")).font(.headline).padding(12)
            Divider()
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    ForEach(store.composer.history) { entry in
                        Button { showHistory = false; composer.restore(entry) } label: {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(entry.draft.textForPreview).lineLimit(2).frame(maxWidth: .infinity, alignment: .leading)
                                Text(entry.sent.formatted(date: .abbreviated, time: .shortened) + (entry.draft.attachments.isEmpty ? "" : " · " + L10n.text("\(entry.draft.attachments.count) 个附件")))
                                    .font(.caption).foregroundStyle(.tertiary)
                            }.padding(.horizontal, 12).padding(.vertical, 8).contentShape(Rectangle())
                        }.buttonStyle(.plain)
                        Divider()
                    }
                }
            }.frame(maxHeight: 360)
        }.frame(width: 380)
    }
}

/// 附件卡片：图片缩略图或文件图标、名称、大小；悬停显示移除按钮，点击预览。
struct ComposerAttachmentCard: View {
    let attachment: ComposerDraft.Attachment
    let missing: Bool
    let open: () -> Void
    let remove: () -> Void
    @ViewState private var hovering = false
    var body: some View {
        HStack(spacing: 8) {
            thumbnail.frame(width: 34, height: 34).clipShape(RoundedRectangle(cornerRadius: 6))
            VStack(alignment: .leading, spacing: 2) {
                Text(attachment.label).font(.system(size: 10, weight: .semibold)).foregroundStyle(missing ? .orange : .teal)
                Text(attachment.name).font(.system(size: 11)).lineLimit(1).truncationMode(.middle)
                Text(missing ? L10n.text("文件已不存在") : detail).font(.system(size: 10)).foregroundStyle(missing ? .orange : .secondary)
            }.frame(maxWidth: 150, alignment: .leading)
        }
        .padding(6).padding(.trailing, 4)
        .background(RoundedRectangle(cornerRadius: 8).fill(Color.primary.opacity(hovering ? 0.08 : 0.05)))
        .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(missing ? Color.orange.opacity(0.5) : Color.primary.opacity(0.08)))
        .overlay(alignment: .topTrailing) {
            if hovering {
                Button(action: remove) {
                    Image(systemName: "xmark.circle.fill").font(.system(size: 14)).symbolRenderingMode(.palette).foregroundStyle(.white, Color.secondary)
                }.buttonStyle(.plain).offset(x: 5, y: -5).help(L10n.text("移除附件"))
            }
        }
        .contentShape(Rectangle())
        .onTapGesture { if !missing { open() } }
        .onHover { hovering = $0 }
        .help(attachment.path)
        .animation(.easeOut(duration: 0.12), value: hovering)
    }
    private var detail: String {
        attachment.isDirectory ? L10n.text("文件夹") : ByteCountFormatter.string(fromByteCount: Int64(attachment.size), countStyle: .file)
    }
    @ViewBuilder private var thumbnail: some View {
        if attachment.isImage, !missing, let image = NSImage(contentsOfFile: attachment.path) {
            // 底色 + 图标兜底：透明或极小的图片不会显示成一块空白。
            ZStack {
                Color.primary.opacity(0.06)
                Image(systemName: "photo").font(.system(size: 14)).foregroundStyle(.tertiary)
                Image(nsImage: image).resizable().aspectRatio(contentMode: .fill)
            }
        } else {
            ZStack {
                Color.primary.opacity(0.06)
                Image(nsImage: NSWorkspace.shared.icon(forFile: attachment.path)).resizable().frame(width: 26, height: 26).opacity(missing ? 0.4 : 1)
            }
        }
    }
}

extension ComposerDraft {
    /// 列表与收起条中的预览：标签显示为 [图片1] 等。
    var textForPreview: String {
        let labels = Dictionary(uniqueKeysWithValues: attachments.map { ($0.id, $0.label) })
        return ComposerDraft.previewText(text) { labels[$0].map { "[\($0)]" } ?? "" }
    }
}
