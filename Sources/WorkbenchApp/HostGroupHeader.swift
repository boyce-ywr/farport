import AppKit
import SwiftUI
import WorkbenchCore

/// 侧栏主机分组的组标题：折叠箭头、组名、主机数；点击折叠/展开，双击或右键改名；拖动排序；接收拖入的主机。
/// `group` 为 nil 表示“未分组”：可折叠，不能改名、删除或排序。
struct HostGroupHeader: View {
    @ObservedObject var store: AppStore
    let group: HostGroup?
    let count: Int
    let collapsed: Bool
    /// 折叠时组内有已连接主机。
    let hasConnection: Bool
    /// 当前选中的主机在折叠的组里。
    let containsSelection: Bool
    let searching: Bool
    @Binding var renaming: UUID?
    let addHost: () -> Void
    @ViewState private var hovering = false
    @ViewState private var targeted = false
    @ViewState private var draftName = ""
    @FocusState private var nameFocused: Bool

    private var title: String { group?.name ?? L10n.text("未分组") }
    private var isRenaming: Bool { group != nil && renaming == group?.id }
    var body: some View {
        HStack(spacing: 5) {
            Image(systemName: "chevron.right").font(.system(size: 8, weight: .bold)).foregroundStyle(.tertiary)
                .rotationEffect(.degrees(collapsed && !searching ? 0 : 90)).frame(width: 10)
            if isRenaming {
                TextField("", text: $draftName).textFieldStyle(.plain).font(.system(size: 11, weight: .semibold))
                    .focused($nameFocused)
                    .onSubmit { commitRename() }
                    .onExitCommand { renaming = nil }
                    .onAppear { draftName = group?.name ?? ""; DispatchQueue.main.async { nameFocused = true } }
                    .onChange(of: nameFocused) { _, focused in if !focused, isRenaming { commitRename() } }
            } else {
                Text(title).font(.system(size: 11, weight: .semibold)).foregroundStyle(containsSelection && collapsed && !searching ? Color.teal : (group == nil ? Color.secondary.opacity(0.8) : Color.secondary)).lineLimit(1)
                Text("\(count)").font(.system(size: 10).monospacedDigit()).foregroundStyle(.tertiary)
                if collapsed && hasConnection && !searching { Circle().fill(Color.teal).frame(width: 5, height: 5).help(L10n.text("组内有已连接的主机")) }
            }
            Spacer(minLength: 0)
            if hovering && !isRenaming {
                if group != nil {
                    Button(action: addHost) { Image(systemName: "plus").font(.system(size: 10)) }.buttonStyle(.plain).foregroundStyle(.secondary).help(L10n.text("在此分组添加主机"))
                }
                Menu { menuItems } label: { Image(systemName: "ellipsis").font(.system(size: 11)) }
                    .menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize().foregroundStyle(.secondary)
            }
        }
        .padding(.horizontal, 8).frame(height: 24)
        .background(RoundedRectangle(cornerRadius: 6).fill(targeted ? Color.teal.opacity(0.14) : (hovering ? Color.primary.opacity(0.05) : .clear)))
        .overlay(RoundedRectangle(cornerRadius: 6).strokeBorder(Color.teal.opacity(targeted ? 0.7 : 0), lineWidth: 1.5))
        .contentShape(Rectangle())
        .onHover { hovering = $0 }
        .onTapGesture(count: 2) { if let group { renaming = group.id } }
        .onTapGesture { if !isRenaming, !searching { store.setHostGroupCollapsed(group?.id, !collapsed) } }
        .contextMenu { menuItems }
        .modifier(GroupDragging(store: store, group: group, targeted: $targeted))
        .padding(.top, 8)
        .help(searching ? "" : (collapsed ? L10n.text("点击展开") : L10n.text("点击折叠")))
        .interactionFrame("host.group.\(group?.id.uuidString ?? "ungrouped")")
    }
    @ViewBuilder private var menuItems: some View {
        if let group {
            Button(L10n.text("在此分组添加主机")) { addHost() }
            Button(L10n.text("重命名")) { renaming = group.id }
            Divider()
            let index = store.hostGroups.groups.firstIndex(where: { $0.id == group.id }) ?? 0
            Button(L10n.text("上移")) { store.moveHostGroup(group.id, .up) }.disabled(index == 0)
            Button(L10n.text("下移")) { store.moveHostGroup(group.id, .down) }.disabled(index + 1 >= store.hostGroups.groups.count)
            Button(L10n.text("移到最前")) { store.moveHostGroup(group.id, .top) }.disabled(index == 0)
            Divider()
        }
        Button(L10n.text("全部折叠")) { store.setAllHostGroupsCollapsed(true) }
        Button(L10n.text("全部展开")) { store.setAllHostGroupsCollapsed(false) }
        if let group {
            Divider()
            Button(L10n.text("删除分组…"), role: .destructive) {
                if count == 0 || confirm(L10n.text("删除分组“\(group.name)”？"), L10n.text("组内 \(count) 台主机会移到“未分组”，不会删除主机。")) { store.deleteHostGroup(group.id) }
            }
        }
    }
    private func commitRename() {
        guard let group, renaming == group.id else { return }
        renaming = nil
        let name = draftName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard name != group.name else { return }
        store.renameHostGroup(group.id, to: name)
    }
}

/// 组标题的拖放：拖动组标题排序；主机拖到组标题上放到该组末尾。
private struct GroupDragging: ViewModifier {
    @ObservedObject var store: AppStore
    let group: HostGroup?
    @Binding var targeted: Bool
    func body(content: Content) -> some View {
        let dropped = content.dropDestination(for: String.self) { items, _ in
            guard let payload = items.first else { return false }
            if payload.hasPrefix("farport-host|"), let id = UUID(uuidString: String(payload.dropFirst("farport-host|".count))) {
                store.moveHost(id, toGroup: group?.name ?? ""); return true
            }
            if let group, payload.hasPrefix("farport-group|"), let id = UUID(uuidString: String(payload.dropFirst("farport-group|".count))), id != group.id {
                store.moveHostGroup(id, to: group.id); return true
            }
            return false
        } isTargeted: { targeted = $0 }
        if let group { dropped.draggable("farport-group|" + group.id.uuidString) } else { dropped }
    }
}
