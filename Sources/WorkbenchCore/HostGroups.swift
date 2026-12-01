import Foundation

/// 侧栏主机分组。主机所属组由 `HostProfile.group`（组名）决定，空字符串为未分组；
/// 这里只保存组的顺序、折叠状态和空组。改名时同步更新组内主机，旧版 App 读取的组名始终一致。
public struct HostGroup: Codable, Hashable, Identifiable, Sendable {
    public var id: UUID
    public var name: String
    public var collapsed: Bool
    public init(id: UUID = UUID(), name: String, collapsed: Bool = false) { self.id = id; self.name = name; self.collapsed = collapsed }
}

public struct HostGroupState: Codable, Equatable, Sendable {
    public var groups: [HostGroup]
    public var ungroupedCollapsed: Bool
    public init(groups: [HostGroup] = [], ungroupedCollapsed: Bool = false) { self.groups = groups; self.ungroupedCollapsed = ungroupedCollapsed }
}

/// 分组操作：纯函数，便于离线断言。
public enum HostGrouping {
    public static let nameLimit = 40

    /// 补齐主机引用但尚未登记的组（迁移、导入、旧版 App 写入）：没有记录文件时按组名字母序建组，其余追加到末尾。
    /// 已登记的空组保留。
    public static func reconcile(_ state: HostGroupState?, hosts: [HostProfile]) -> HostGroupState {
        var result = state ?? HostGroupState()
        let known = Set(result.groups.map(\.name))
        var missing: [String] = []
        for name in hosts.map(\.group) where !name.isEmpty && !known.contains(name) && !missing.contains(name) { missing.append(name) }
        if state == nil { missing.sort() }
        result.groups += missing.map { HostGroup(name: $0) }
        return result
    }

    /// 校验组名：去掉首尾空白后 1–40 个字符，不能与其他组重名（不区分大小写），不能叫“未分组”。
    public static func validName(_ raw: String, in state: HostGroupState, excluding: UUID? = nil) throws -> String {
        let name = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, name.count <= nameLimit, name.rangeOfCharacter(from: .controlCharacters) == nil else {
            throw WorkbenchError.message(L10n.text("分组名称需为 1–40 个字符。"))
        }
        let reserved = [L10n.text("未分组"), "未分组", "Ungrouped"].map { $0.lowercased() }
        guard !reserved.contains(name.lowercased()) else { throw WorkbenchError.message(L10n.text("“未分组”是保留名称，请换一个。")) }
        guard !state.groups.contains(where: { $0.id != excluding && $0.name.lowercased() == name.lowercased() }) else {
            throw WorkbenchError.message(L10n.text("已有同名分组，请换一个名称。"))
        }
        return name
    }

    /// 新建分组，排在最后。
    public static func create(_ raw: String, in state: HostGroupState) throws -> (HostGroupState, HostGroup) {
        let group = HostGroup(name: try validName(raw, in: state))
        var result = state; result.groups.append(group)
        return (result, group)
    }
    /// 改名：同步更新组内主机的组名。
    public static func rename(_ id: UUID, to raw: String, state: HostGroupState, hosts: [HostProfile]) throws -> (HostGroupState, [HostProfile]) {
        guard let index = state.groups.firstIndex(where: { $0.id == id }) else { return (state, hosts) }
        let name = try validName(raw, in: state, excluding: id)
        let old = state.groups[index].name
        var result = state; result.groups[index].name = name
        return (result, hosts.map { host in var host = host; if host.group == old { host.group = name }; return host })
    }
    /// 删除分组：组内主机移到未分组（排在未分组末尾），不删除主机。
    public static func delete(_ id: UUID, state: HostGroupState, hosts: [HostProfile]) -> (HostGroupState, [HostProfile]) {
        guard let group = state.groups.first(where: { $0.id == id }) else { return (state, hosts) }
        var result = state; result.groups.removeAll { $0.id == id }
        let moving = hosts.filter { $0.group == group.name }.map { host -> HostProfile in var host = host; host.group = ""; return host }
        return (result, hosts.filter { $0.group != group.name } + moving)
    }
    /// 组排序：把 id 放到 target 的位置（向下放到其后，向上放到其前）。
    public static func moveGroup(_ id: UUID, to target: UUID, in state: HostGroupState) -> HostGroupState {
        guard id != target, let from = state.groups.firstIndex(where: { $0.id == id }), let to = state.groups.firstIndex(where: { $0.id == target }) else { return state }
        var result = state
        let moving = result.groups.remove(at: from)
        result.groups.insert(moving, at: to)
        return result
    }
    public static func moveGroup(_ id: UUID, _ step: SessionOrder.Step, in state: HostGroupState) -> HostGroupState {
        guard let index = state.groups.firstIndex(where: { $0.id == id }) else { return state }
        switch step {
        case .up: return index > 0 ? moveGroup(id, to: state.groups[index - 1].id, in: state) : state
        case .down: return index + 1 < state.groups.count ? moveGroup(id, to: state.groups[index + 1].id, in: state) : state
        case .top: return index > 0 ? moveGroup(id, to: state.groups[0].id, in: state) : state
        }
    }
    /// 把主机移到另一组（`group` 为空字符串即未分组）：有 `before` 时插在该主机之前，否则放到该组末尾。
    public static func moveHost(_ id: UUID, toGroup group: String, before target: UUID? = nil, in hosts: [HostProfile]) -> [HostProfile] {
        guard let from = hosts.firstIndex(where: { $0.id == id }), id != target else { return hosts }
        var result = hosts
        var moving = result.remove(at: from)
        moving.group = group
        if let target, let index = result.firstIndex(where: { $0.id == target }), result[index].group == group {
            result.insert(moving, at: index)
        } else if let last = result.lastIndex(where: { $0.group == group }) {
            result.insert(moving, at: last + 1)
        } else { result.append(moving) }
        return result
    }
    /// 侧栏显示顺序：各组按登记顺序，未分组在最后。
    public static func sections(_ state: HostGroupState, hosts: [HostProfile]) -> [(group: HostGroup?, hosts: [HostProfile])] {
        state.groups.map { group in (group, hosts.filter { $0.group == group.name }) } + [(nil, hosts.filter { $0.group.isEmpty })]
    }
}
