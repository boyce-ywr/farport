import AppKit
import WorkbenchCore

/// 侧栏主机分组：旧数据迁移、建组/改名/删除、组排序、跨组移动、折叠（真实点击组标题）与重启后保留、搜索展开。
/// 只使用隔离测试工作区里的假主机，不建立连接、不向任何终端发送输入。
@MainActor
enum HostGroupUIChecks {
    static func run(workspace: Workspace, output: URL, frame: (String) -> CGRect?) async throws {
        let store = workspace.store
        guard store.isTestWorkspace else { throw WorkbenchError.message("主机分组检查只允许在隔离测试工作区运行") }
        func names(_ group: String) -> [String] { store.hosts.filter { $0.group == group }.map(\.name) }
        func groupNames() -> [String] { store.hostGroups.groups.map(\.name) }
        func saved() throws -> HostGroupState { try store.paths.load(HostGroupState.self, from: store.hostGroupsURL) }
        func id(_ name: String) -> UUID { store.hosts.first { $0.name == name }!.id }
        func gid(_ name: String) -> UUID { store.hostGroups.groups.first { $0.name == name }!.id }

        // 1. 迁移：启动前写入的旧 hosts.json（生产 2 台、开发 1 台、空组名 1 台）。
        guard groupNames() == ["开发", "生产"].sorted(), try saved().groups.map(\.name) == groupNames(),
              names("生产") == ["prod-a", "prod-b"], names("") == ["loose"] else {
            throw WorkbenchError.message("旧数据迁移不正确：\(groupNames()) / \(store.hosts.map { "\($0.name)@\($0.group)" })")
        }
        let legacy = try JSONSerialization.jsonObject(with: Data(contentsOf: store.paths.hosts)) as? [[String: Any]]
        guard legacy?.first(where: { $0["name"] as? String == "prod-a" })?["group"] as? String == "生产" else { throw WorkbenchError.message("hosts.json 中的旧组名字段丢失") }
        print("PASS · 旧 hosts.json 迁移：按组名建组，空组名为未分组，旧组名字段保留")

        // 2. 建组、名称规则、改名同步主机、组排序。
        guard let test = store.createHostGroup("测试") else { throw WorkbenchError.message("新建分组失败") }
        guard store.createHostGroup("测试") == nil, store.createHostGroup("未分组") == nil else { throw WorkbenchError.message("重名或保留名未被拒绝") }
        store.errorMessage = nil
        guard store.renameHostGroup(gid("生产"), to: "线上"), names("线上") == ["prod-a", "prod-b"], names("生产").isEmpty else { throw WorkbenchError.message("改名未同步主机") }
        store.moveHostGroup(test.id, .top)
        guard groupNames().first == "测试" else { throw WorkbenchError.message("组移到最前失败：\(groupNames())") }
        store.moveHostGroup(gid("线上"), to: test.id)
        guard groupNames().first == "线上", try saved().groups.map(\.name) == groupNames() else { throw WorkbenchError.message("组拖动排序失败或未保存：\(groupNames())") }
        print("PASS · 新建分组、重名与保留名拒绝、改名同步组内主机、组排序并保存")

        // 3. 跨组移动、编辑器改组、导入的组名自动登记。
        store.moveHost(id("loose"), toGroup: "测试")
        store.moveHost(id("dev-a"), toGroup: "线上", before: id("prod-b"))
        guard names("测试") == ["loose"], names("线上") == ["prod-a", "dev-a", "prod-b"], names("开发").isEmpty else { throw WorkbenchError.message("跨组移动失败：\(store.hosts.map { "\($0.name)@\($0.group)" })") }
        var edited = store.hosts.first { $0.name == "prod-b" }!; edited.group = ""
        try store.saveHost(edited)
        try store.saveHost(HostProfile(name: "imported", address: "192.0.2.50", group: "SSH 配置"))
        guard names("") == ["prod-b"], groupNames().last == "SSH 配置" else { throw WorkbenchError.message("编辑器改组或新组登记失败：\(groupNames())") }
        print("PASS · 主机跨组拖放、插入指定位置、编辑器改为未分组、新组名自动登记")

        // 4. 删除非空组：主机移到未分组，不删除主机。
        store.deleteHostGroup(gid("测试"))
        guard !groupNames().contains("测试"), names("").contains("loose"), store.hosts.count == 5 else { throw WorkbenchError.message("删除分组未把主机移到未分组") }
        print("PASS · 删除分组：主机移到未分组，主机本身保留")

        // 5. 真实点击组标题折叠/展开，状态写入 host-groups.json。
        workspace.page = .terminal
        try await Task.sleep(for: .seconds(1))
        guard let window = NSApp.windows.first(where: { $0.isVisible && $0.contentView != nil }) else { throw WorkbenchError.message("没有窗口") }
        let online = gid("线上")
        guard let header = frame("host.group.\(online.uuidString)") else { throw WorkbenchError.message("找不到组标题位置") }
        await clickInterface(header, window: window, xFraction: 0.3)
        try await wait("点击组标题未折叠") { store.hostGroups.groups.first { $0.id == online }?.collapsed == true }
        guard try saved().groups.first(where: { $0.id == online })?.collapsed == true else { throw WorkbenchError.message("折叠状态未保存") }
        try snapshot(window, output.deletingPathExtension().appendingPathExtension("collapsed.png"))
        // 搜索时自动展开有匹配的组；清空后恢复折叠。
        workspace.hostSearch = "prod"
        try await Task.sleep(for: .milliseconds(500))
        try snapshot(window, output.deletingPathExtension().appendingPathExtension("search.png"))
        guard store.hostGroups.groups.first(where: { $0.id == online })?.collapsed == true else { throw WorkbenchError.message("搜索改变了保存的折叠状态") }
        workspace.hostSearch = ""
        try await Task.sleep(for: .milliseconds(300))
        guard let headerAgain = frame("host.group.\(online.uuidString)") else { throw WorkbenchError.message("找不到组标题位置") }
        await clickInterface(headerAgain, window: window, xFraction: 0.3)
        try await wait("再次点击未展开") { store.hostGroups.groups.first { $0.id == online }?.collapsed == false }
        store.setAllHostGroupsCollapsed(true)
        guard store.hostGroups.groups.allSatisfy(\.collapsed), store.hostGroups.ungroupedCollapsed else { throw WorkbenchError.message("全部折叠失败") }
        store.setAllHostGroupsCollapsed(false)
        print("PASS · 真实点击组标题折叠与展开并保存；搜索时展开匹配组且不改动保存的折叠状态；全部折叠/展开")

        _ = store.createHostGroup("空分组")
        try await Task.sleep(for: .milliseconds(500))
        try snapshot(window, output)
    }
    /// 第二次启动同一工作区：分组顺序、折叠状态、空组都保留。
    static func runReload(workspace: Workspace) throws {
        let store = workspace.store
        let saved = try store.paths.load(HostGroupState.self, from: store.hostGroupsURL)
        guard store.hostGroups == saved, store.hostGroups.groups.first?.name == "线上", store.hostGroups.groups.contains(where: { $0.name == "空分组" }),
              store.hosts.filter({ $0.group == "线上" }).map(\.name) == ["prod-a", "dev-a"] else {
            throw WorkbenchError.message("重启后分组未保留：\(store.hostGroups.groups.map(\.name))")
        }
        print("PASS · 重启后分组顺序、空分组与组内主机顺序保留")
    }
    private static func snapshot(_ window: NSWindow, _ url: URL) throws {
        guard let content = window.contentView, let bitmap = content.bitmapImageRepForCachingDisplay(in: content.bounds) else { return }
        content.cacheDisplay(in: content.bounds, to: bitmap)
        try bitmap.representation(using: .png, properties: [:])?.write(to: url)
    }
    private static func wait(_ message: String, _ condition: () -> Bool) async throws {
        let deadline = Date().addingTimeInterval(5)
        while !condition() { guard Date() < deadline else { throw WorkbenchError.message(message) }; try await Task.sleep(for: .milliseconds(100)) }
    }
}
