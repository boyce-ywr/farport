import Foundation
import WorkbenchCore

/// 侧栏主机分组：迁移、组名规则、改名同步、删除移到未分组、组排序、跨组移动与显示分段。
func checkHostGroups() throws {
    let a = HostProfile(name: "a", group: "生产"), b = HostProfile(name: "b", group: "开发"), c = HostProfile(name: "c", group: "生产"), d = HostProfile(name: "d", group: "")
    let hosts = [a, b, c, d]
    // 迁移：没有记录文件时按组名字母序建组；空组名为未分组，不建组。
    let migrated = HostGrouping.reconcile(nil, hosts: hosts)
    try expect(migrated.groups.map(\.name) == ["生产", "开发"].sorted(), "迁移按组名字母序建组")
    // 已有记录：保留顺序与空组，新出现的组名追加到末尾（导入或旧版 App 写入）。
    var state = HostGroupState(groups: [HostGroup(name: "开发"), HostGroup(name: "空组", collapsed: true)])
    state = HostGrouping.reconcile(state, hosts: hosts + [HostProfile(name: "e", group: "SSH 配置")])
    try expect(state.groups.map(\.name) == ["开发", "空组", "生产", "SSH 配置"] && state.groups[1].collapsed, "已有记录保留顺序、空组与折叠，新组追加")

    // 组名规则。
    try rejects("空组名") { _ = try HostGrouping.validName("  ", in: state) }
    try rejects("超过 40 个字符") { _ = try HostGrouping.validName(String(repeating: "组", count: 41), in: state) }
    try rejects("重名（不区分大小写）") { _ = try HostGrouping.validName("ssh 配置", in: state) }
    try rejects("保留名“未分组”") { _ = try HostGrouping.validName("未分组", in: state) }
    try expect(try HostGrouping.validName("  测试 ", in: state) == "测试", "组名去掉首尾空白")
    let renamedSame = state.groups[0]
    try expect(try HostGrouping.validName("开发", in: state, excluding: renamedSame.id) == "开发", "改名时与自己同名不算重名")

    // 新建排在最后；改名同步主机组名。
    let (created, newGroup) = try HostGrouping.create("测试", in: state)
    try expect(created.groups.last?.name == "测试" && newGroup.name == "测试", "新建分组排在最后")
    let production = state.groups.first { $0.name == "生产" }!
    let (renamedState, renamedHosts) = try HostGrouping.rename(production.id, to: "线上", state: state, hosts: hosts)
    try expect(renamedState.groups.contains { $0.id == production.id && $0.name == "线上" } && renamedHosts.filter { $0.group == "线上" }.map(\.name) == ["a", "c"] && renamedHosts.map(\.id) == hosts.map(\.id), "改名同步组内主机且不改变顺序")
    try rejects("改成已有组名") { _ = try HostGrouping.rename(production.id, to: "开发", state: state, hosts: hosts) }

    // 删除：主机移到未分组末尾，不删除主机。
    let (deletedState, deletedHosts) = HostGrouping.delete(production.id, state: state, hosts: hosts)
    try expect(!deletedState.groups.contains { $0.id == production.id } && deletedHosts.count == 4 && deletedHosts.map(\.name) == ["b", "d", "a", "c"] && deletedHosts.filter { $0.group.isEmpty }.map(\.name) == ["d", "a", "c"], "删除分组后主机移到未分组末尾")

    // 组排序。
    let ids = state.groups.map(\.id)
    try expect(HostGrouping.moveGroup(ids[3], to: ids[0], in: state).groups.map(\.name) == ["SSH 配置", "开发", "空组", "生产"], "组拖动向上放到目标之前")
    try expect(HostGrouping.moveGroup(ids[0], to: ids[2], in: state).groups.map(\.name) == ["空组", "生产", "开发", "SSH 配置"], "组拖动向下放到目标之后")
    try expect(HostGrouping.moveGroup(ids[2], .top, in: state).groups.first?.name == "生产" && HostGrouping.moveGroup(ids[0], .up, in: state) == state && HostGrouping.moveGroup(ids[3], .down, in: state) == state, "组菜单：移到最前；已在最前/最后不变")

    // 跨组移动主机：插在目标主机之前，或放到该组末尾；可移到未分组。
    let toDev = HostGrouping.moveHost(a.id, toGroup: "开发", before: b.id, in: hosts)
    try expect(toDev.map(\.name) == ["a", "b", "c", "d"] && toDev[0].group == "开发", "主机移到另一组并插在目标之前")
    let toEnd = HostGrouping.moveHost(d.id, toGroup: "生产", in: hosts)
    try expect(toEnd.map(\.name) == ["a", "b", "c", "d"] && toEnd[3].group == "生产", "主机放到组末尾")
    let toUngrouped = HostGrouping.moveHost(a.id, toGroup: "", in: hosts)
    try expect(toUngrouped.map(\.name) == ["b", "c", "d", "a"] && toUngrouped[3].group.isEmpty, "主机移到未分组末尾")
    let toEmpty = HostGrouping.moveHost(b.id, toGroup: "空组", in: hosts)
    try expect(toEmpty.map(\.name) == ["a", "c", "d", "b"] && toEmpty[3].group == "空组", "主机移到空组")
    // 组内排序沿用 HostOrder（同组判断看组名）。
    try expect(HostOrder.move(c.id, to: a.id, in: hosts).map(\.name) == ["c", "a", "b", "d"], "组内拖动仍可用")

    // 显示分段：按登记顺序，未分组最后。
    let sections = HostGrouping.sections(state, hosts: hosts)
    try expect(sections.map { $0.group?.name ?? "-" } == ["开发", "空组", "生产", "SSH 配置", "-"] && sections[2].hosts.map(\.name) == ["a", "c"] && sections[4].hosts.map(\.name) == ["d"], "侧栏分段顺序")
    let decoded = try JSONDecoder().decode(HostGroupState.self, from: JSONEncoder().encode(state))
    try expect(decoded == state, "分组记录可编码保存")
    print("PASS · 侧栏主机分组：迁移、组名规则、改名、删除、组排序、跨组移动与分段")
}
