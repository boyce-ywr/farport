import AppKit
import SwiftUI
import Security
import WorkbenchCore
import OpenSSHBackend

@MainActor
final class AppStore: ObservableObject {
    static let shared: AppStore = {
        do { return try AppStore() }
        catch { let alert = NSAlert(); alert.messageText = L10n.text("无法打开工作区"); alert.informativeText = error.localizedDescription; alert.runModal(); exit(1) }
    }()
    @Published var hosts: [HostProfile] = []
    @Published var transfers: [TransferJob] = []
    @Published var errorMessage: String?
    @Published var tunnels: [TunnelSession] = []
    @Published var screenSharingSessions: [ScreenSharingSession] = []
    @Published var webServices: [WebServiceSession] = []
    let connectionRecoveryEvents = ConnectionRecoveryEvents()
    @Published var automaticallyReconnectSSH = UserDefaults.standard.object(forKey: "automaticallyReconnectSSH") as? Bool ?? true {
        didSet { UserDefaults.standard.set(automaticallyReconnectSSH, forKey: "automaticallyReconnectSSH") }
    }
    @Published var taskNotice: String?
    @Published var notifyLongTasks = UserDefaults.standard.bool(forKey: "notifyLongTasks") {
        didSet { UserDefaults.standard.set(notifyLongTasks, forKey: "notifyLongTasks") }
    }
    private var transferStarted: [UUID: Date] = [:]
    @Published var copiedFiles: FileEndpointSnapshot?
    var copiedFilesChangeCount = -1
    var draggedFiles: FileEndpointSnapshot?
    @Published var workspaceTools = WorkspaceToolsState()
    /// 侧栏主机分组（顺序、折叠、空组），保存在数据目录 host-groups.json。
    @Published private(set) var hostGroups = HostGroupState()
    /// 可视化输入框：各终端草稿与最近发送记录，保存在数据目录 composer.json。
    @Published private(set) var composer = ComposerState()
    private var composerSave: Task<Void, Never>?
    private var toolsSave: Task<Void, Never>?
    private var toolsWritable = true
    @Published var automaticallyInsertAttachments = UserDefaults.standard.object(forKey: "automaticallyInsertAttachments") as? Bool ?? true {
        didSet { UserDefaults.standard.set(automaticallyInsertAttachments, forKey: "automaticallyInsertAttachments") }
    }
    @Published var useTmuxContextMenu = UserDefaults.standard.bool(forKey: "useTmuxContextMenu") {
        didSet { UserDefaults.standard.set(useTmuxContextMenu, forKey: "useTmuxContextMenu") }
    }
    /// 新建本机终端时进入的多路复用器；nil 为普通登录 Shell。
    @Published var localEntryMultiplexer = UserDefaults.standard.string(forKey: "localEntryMultiplexer").flatMap(MultiplexerKind.init(rawValue:)) {
        didSet { UserDefaults.standard.set(localEntryMultiplexer?.rawValue, forKey: "localEntryMultiplexer") }
    }
    /// 会话页手动排序：键为 SessionOrder.key（主机 × 工具），值为会话名顺序。
    @Published private(set) var sessionOrder = (UserDefaults.standard.dictionary(forKey: "sessionOrder") as? [String: [String]]) ?? [:] {
        didSet { UserDefaults.standard.set(sessionOrder, forKey: "sessionOrder") }
    }
    func sessionOrder(hostID: UUID?, kind: MultiplexerKind) -> [String] { sessionOrder[SessionOrder.key(hostID: hostID, kind: kind)] ?? [] }
    func setSessionOrder(_ names: [String], hostID: UUID?, kind: MultiplexerKind) {
        let key = SessionOrder.key(hostID: hostID, kind: kind)
        sessionOrder[key] = names.isEmpty ? nil : names
    }
    func renameInSessionOrder(_ old: String, to new: String, hostID: UUID?, kind: MultiplexerKind) {
        let saved = sessionOrder(hostID: hostID, kind: kind)
        if saved.contains(old) { setSessionOrder(SessionOrder.rename(old, to: new, in: saved), hostID: hostID, kind: kind) }
    }
    @Published var terminalClipboardWritePolicy = TerminalClipboardWritePolicy(stored: UserDefaults.standard.string(forKey: "terminalClipboardWritePolicy")) {
        didSet { UserDefaults.standard.set(terminalClipboardWritePolicy.rawValue, forKey: "terminalClipboardWritePolicy") }
    }
    @Published var terminalClipboardReadAllowed = UserDefaults.standard.bool(forKey: "terminalClipboardReadAllowed") {
        didSet { UserDefaults.standard.set(terminalClipboardReadAllowed, forKey: "terminalClipboardReadAllowed") }
    }
    /// HTML 预览默认允许脚本：开启后打开 HTML 直接启用脚本，“允许脚本”也不再逐次确认；默认关闭。
    @Published var allowHTMLScriptsByDefault = UserDefaults.standard.bool(forKey: "allowHTMLScriptsByDefault") {
        didSet { UserDefaults.standard.set(allowHTMLScriptsByDefault, forKey: "allowHTMLScriptsByDefault") }
    }
    @Published var confirmMultilinePaste = UserDefaults.standard.object(forKey: "confirmMultilinePaste") as? Bool ?? true {
        didSet { UserDefaults.standard.set(confirmMultilinePaste, forKey: "confirmMultilinePaste") }
    }
    func automaticallyInsertAttachments(for host: HostProfile?) -> Bool {
        let current = host.flatMap { item in hosts.first(where: { $0.id == item.id }) ?? item }
        return (current?.attachmentInsertion ?? .inherit).automatic(defaultValue: automaticallyInsertAttachments)
    }
    @Published var fontSize: Double = UserDefaults.standard.double(forKey: "fontSize") == 0 ? 13 : UserDefaults.standard.double(forKey: "fontSize")
    @Published var fontName: String = UserDefaults.standard.string(forKey: "fontName") ?? "SF Mono"
    @Published var appearance: String = UserDefaults.standard.string(forKey: "appearance") ?? "system"
    @Published var languagePreference = L10n.preferenceDefaults.string(forKey: "farport.language") ?? "system" {
        didSet { L10n.preferenceDefaults.set(languagePreference, forKey: "farport.language"); L10n.setPreference(languagePreference) }
    }
    let paths: ApplicationPaths
    let transport: SSHTransport
    let isTestWorkspace: Bool
    private var active: [UUID: CancellationFlag] = [:]
    private let persistence = DispatchQueue(label: "local.sshworkbench.persistence")
    private var lastPersistence = Date.distantPast
    private var previewServers: [FilePreviewServer] = []
    func retainPreviewServer(_ server: FilePreviewServer) {
        previewServers.removeAll { !$0.isRunning }
        while previewServers.count >= 8 { previewServers.removeFirst().stop() }
        previewServers.append(server)
    }

    init() throws {
        let custom = ProcessInfo.processInfo.environment["SWB_HOME"]
        let preview = Bundle.main.bundleIdentifier == "local.sshworkbench.preview"
        isTestWorkspace = custom != nil || preview
        let root = custom.map { URL(fileURLWithPath: $0) } ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent(preview ? "Farport Preview" : "SSH Workbench")
        paths = try ApplicationPaths(root: root)
        let bundled = Bundle.main.bundleURL.appendingPathComponent("Contents/MacOS/workbench-askpass").path
        let sibling = URL(fileURLWithPath: CommandLine.arguments[0]).deletingLastPathComponent().appendingPathComponent("workbench-askpass").path
        transport = SSHTransport(paths: paths, askpass: FileManager.default.isExecutableFile(atPath: bundled) ? bundled : sibling)
        let toolsURL = paths.root.appendingPathComponent("workspace-tools.json")
        if FileManager.default.fileExists(atPath: toolsURL.path) {
            do { workspaceTools = try paths.load(WorkspaceToolsState.self, from: toolsURL) }
            catch { toolsWritable = false; errorMessage = L10n.text("无法读取工作工具记录；原文件未修改，请先检查数据目录。") }
        }
        loadComposer()
        if FileManager.default.fileExists(atPath: paths.hosts.path) { hosts = try paths.load([HostProfile].self, from: paths.hosts) }
        loadHostGroups()
        if FileManager.default.fileExists(atPath: paths.transfers.path) {
            transfers = try paths.load([TransferJob].self, from: paths.transfers).map { original in
                var job = original
                if job.status == .running || job.status == .queued { job.status = .paused; job.message = L10n.text("上次运行已结束；点击继续以校验断点。") }
                return job
            }
        }
    }
    var activeCount: Int { transfers.filter { $0.status == .running || $0.status == .queued }.count }
    var colorScheme: ColorScheme? { appearance == "dark" ? .dark : (appearance == "light" ? .light : nil) }
    func saveHost(_ profile: HostProfile) throws {
        try profile.validate()
        if let current = hosts.first(where: { $0.id == profile.id }), current.connectionKey != profile.connectionKey,
           transfers.contains(where: { ($0.source.hostID == profile.id || $0.destination.hostID == profile.id) && ![.completed, .cancelled].contains($0.status) }) {
            throw WorkbenchError.message(L10n.text("该主机关联未完成的传输任务。请先完成或取消任务，再修改连接地址、端口、用户、密钥或跳板机。"))
        }
        var profile = profile
        profile.group = profile.group.trimmingCharacters(in: .whitespacesAndNewlines)
        if let index = hosts.firstIndex(where: { $0.id == profile.id }) {
            if hosts[index].group == profile.group { hosts[index] = profile }
            else { hosts = HostGrouping.moveHost(profile.id, toGroup: profile.group, in: hosts); if let moved = hosts.firstIndex(where: { $0.id == profile.id }) { hosts[moved] = profile } }
        } else { hosts.append(profile) }
        try paths.save(hosts, to: paths.hosts)
        updateHostGroups(HostGrouping.reconcile(hostGroups, hosts: hosts))
    }
    func removeHost(_ profile: HostProfile) {
        guard !transfers.contains(where: { ($0.source.hostID == profile.id || $0.destination.hostID == profile.id) && [.running, .queued, .paused, .awaitingConfirmation, .failed].contains($0.status) }) else {
            errorMessage = L10n.text("该主机关联未完成的传输任务，请先完成或取消任务。"); return
        }
        hosts.removeAll { $0.id == profile.id }
        do { try paths.save(hosts, to: paths.hosts) } catch { errorMessage = error.localizedDescription }
        forgetCredentials(profile)
        RemoteDesktopCredentialStore.deleteAll(host: profile.id)
    }
    func rememberSession(_ host: HostProfile, session: String) {
        guard let index = hosts.firstIndex(where: { $0.id == host.id }) else { return }
        hosts[index].lastSession = session
        do { try paths.save(hosts, to: paths.hosts) } catch { errorMessage = error.localizedDescription }
    }
    // MARK: 主机分组
    var hostGroupsURL: URL { paths.root.appendingPathComponent("host-groups.json") }
    private func loadHostGroups() {
        let saved = (try? Data(contentsOf: hostGroupsURL)).flatMap { try? JSONDecoder().decode(HostGroupState.self, from: $0) }
        let reconciled = HostGrouping.reconcile(saved, hosts: hosts)
        hostGroups = reconciled
        if saved != reconciled { try? paths.save(reconciled, to: hostGroupsURL) }
    }
    private func updateHostGroups(_ state: HostGroupState) {
        guard state != hostGroups else { return }
        do { try paths.save(state, to: hostGroupsURL); hostGroups = state } catch { errorMessage = error.localizedDescription }
    }
    private func saveHostsAndGroups(_ newHosts: [HostProfile], _ state: HostGroupState) {
        do {
            if newHosts != hosts { try paths.save(newHosts, to: paths.hosts) }
            if state != hostGroups { try paths.save(state, to: hostGroupsURL) }
            hosts = newHosts; hostGroups = state
        } catch { errorMessage = error.localizedDescription }
    }
    @discardableResult func createHostGroup(_ name: String) -> HostGroup? {
        do { let (state, group) = try HostGrouping.create(name, in: hostGroups); updateHostGroups(state); return group }
        catch { errorMessage = error.localizedDescription; return nil }
    }
    @discardableResult func renameHostGroup(_ id: UUID, to name: String) -> Bool {
        do { let (state, renamed) = try HostGrouping.rename(id, to: name, state: hostGroups, hosts: hosts); saveHostsAndGroups(renamed, state); return true }
        catch { errorMessage = error.localizedDescription; return false }
    }
    func deleteHostGroup(_ id: UUID) {
        let (state, moved) = HostGrouping.delete(id, state: hostGroups, hosts: hosts)
        saveHostsAndGroups(moved, state)
    }
    func moveHostGroup(_ id: UUID, to target: UUID) { updateHostGroups(HostGrouping.moveGroup(id, to: target, in: hostGroups)) }
    func moveHostGroup(_ id: UUID, _ step: SessionOrder.Step) { updateHostGroups(HostGrouping.moveGroup(id, step, in: hostGroups)) }
    /// 折叠或展开一个组；`nil` 表示未分组。
    func setHostGroupCollapsed(_ id: UUID?, _ collapsed: Bool) {
        var state = hostGroups
        if let id, let index = state.groups.firstIndex(where: { $0.id == id }) { state.groups[index].collapsed = collapsed }
        else if id == nil { state.ungroupedCollapsed = collapsed }
        updateHostGroups(state)
    }
    func setAllHostGroupsCollapsed(_ collapsed: Bool) {
        var state = hostGroups
        for index in state.groups.indices { state.groups[index].collapsed = collapsed }
        state.ungroupedCollapsed = collapsed
        updateHostGroups(state)
    }
    /// 把主机移到另一组（空字符串为未分组），可插在某台主机之前。
    func moveHost(_ id: UUID, toGroup group: String, before target: UUID? = nil) {
        let moved = HostGrouping.moveHost(id, toGroup: group, before: target, in: hosts)
        saveHostsAndGroups(moved, HostGrouping.reconcile(hostGroups, hosts: moved))
    }
    /// 侧栏主机手动排序：只在同一分组内调整，顺序即 hosts.json 中的数组顺序。
    func moveHost(_ id: UUID, to target: UUID) { reorderHosts { HostOrder.move(id, to: target, in: $0) } }
    func moveHost(_ id: UUID, _ step: SessionOrder.Step) { reorderHosts { HostOrder.move(id, step, in: $0) } }
    private func reorderHosts(_ change: ([HostProfile]) -> [HostProfile]) {
        let reordered = change(hosts)
        guard reordered.map(\.id) != hosts.map(\.id) else { return }
        do { try paths.save(reordered, to: paths.hosts); hosts = reordered } catch { errorMessage = error.localizedDescription }
    }
    func forgetCredentials(_ profile: HostProfile) {
        let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: "local.sshworkbench.credentials", kSecReturnAttributes as String: true, kSecMatchLimit as String: kSecMatchLimitAll]
        var results: CFTypeRef?
        if SecItemCopyMatching(query as CFDictionary, &results) == errSecSuccess, let records = results as? [[String: Any]] {
            for record in records {
                if let account = record[kSecAttrAccount as String] as? String, account.hasPrefix(profile.id.uuidString + ":") {
                    SecItemDelete([kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: "local.sshworkbench.credentials", kSecAttrAccount as String: account] as CFDictionary)
                }
            }
        }
    }
    func queue(_ job: TransferJob) {
        transfers.insert(job, at: 0); persistTransfers(force: true); startNext()
    }
    func queueFiles(_ sources: [FileEndpoint], to directory: FileEndpoint, overwrite: Bool = false, operation: FileTransferOperation = .copy) throws {
        let batch = try TransferBatch.jobs(sources: sources, destinationDirectory: directory, overwrite: overwrite, operation: operation)
        if operation == .move, batch.contains(where: { candidate in
            transfers.contains { existing in
                existing.isMove && [.running, .queued, .paused, .awaitingConfirmation, .failed].contains(existing.status)
                    && existing.source.isSameMachine(as: candidate.source, hosts: hosts)
                    && (existing.source.path == candidate.source.path || existing.source.path.hasPrefix(candidate.source.path + "/") || candidate.source.path.hasPrefix(existing.source.path + "/"))
            }
        }) { throw WorkbenchError.message(L10n.text("所选文件已有未结束的移动任务，请在传输队列中继续原任务。")) }
        transfers.insert(contentsOf: batch, at: 0); persistTransfers(force: true); startNext()
    }
    func pause(_ job: TransferJob) {
        active[job.id]?.cancel()
        if let index = transfers.firstIndex(where: { $0.id == job.id }), active[job.id] == nil,
           [.queued, .awaitingConfirmation, .failed].contains(transfers[index].status) { transfers[index].status = .paused }
        persistTransfers(force: true)
    }
    func resume(_ job: TransferJob) {
        guard active[job.id] == nil, job.status != .awaitingConfirmation, let index = transfers.firstIndex(where: { $0.id == job.id }) else { return }
        transfers[index].status = .queued; persistTransfers(force: true); startNext()
    }
    var pendingConflict: TransferJob? { transfers.first { $0.status == .awaitingConfirmation && active[$0.id] == nil } }
    func approveOverwrite(_ job: TransferJob) {
        guard active[job.id] == nil, let index = transfers.firstIndex(where: { $0.id == job.id }), transfers[index].status == .awaitingConfirmation,
              let conflicts = transfers[index].conflicts, !conflicts.isEmpty, conflicts.allSatisfy(\.canReplace) else { return }
        let paths = Set(conflicts.map(\.path))
        transfers[index].approvedConflicts = (transfers[index].approvedConflicts ?? []).filter { !paths.contains($0.path) } + conflicts
        transfers[index].conflicts = nil; transfers[index].status = .queued
        persistTransfers(force: true); startNext()
    }
    func clearTransferRecords(abnormalOnly: Bool = false, identifier: UUID? = nil) {
        transfers.removeAll { job in
            active[job.id] == nil && job.status.canClearRecord && (!abnormalOnly || job.status != .completed) && (identifier == nil || identifier == job.id)
        }
        persistTransfers(force: true)
    }
    func cancel(_ job: TransferJob) {
        if job.isMove { pause(job); return }
        active[job.id]?.cancel()
        if let index = transfers.firstIndex(where: { $0.id == job.id }) {
            transfers[index].status = .cancelled; transfers[index].message = L10n.text("已取消。目标目录的 .swb-* 暂存条目保留，确认不需要后可删除。")
        }
        persistTransfers(force: true)
    }
    private func startNext() {
        while active.count < 2, let job = transfers.first(where: { $0.status == .queued && active[$0.id] == nil }) {
            let flag = CancellationFlag(); active[job.id] = flag
            transferStarted[job.id] = Date()
            let profiles = hosts; let engine = TransferEngine(transport: transport)
            Task.detached(priority: .utility) { [weak self] in
                _ = engine.execute(job, hosts: profiles, cancellation: flag) { updated in
                    DispatchQueue.main.async { self?.receive(updated) }
                }
                DispatchQueue.main.async {
                    self?.active.removeValue(forKey: job.id); self?.transferStarted.removeValue(forKey: job.id); self?.objectWillChange.send(); self?.startNext()
                }
            }
        }
    }
    private func receive(_ job: TransferJob) {
        guard let index = transfers.firstIndex(where: { $0.id == job.id }) else { return }
        let previous = transfers[index].status
        if transfers[index].status != .cancelled { transfers[index] = job }
        if previous != .cancelled, previous != job.status, [.completed, .failed, .paused, .cancelled, .awaitingConfirmation].contains(job.status), let started = transferStarted.removeValue(forKey: job.id) {
            if [.completed, .failed].contains(job.status) { notifyTaskCompletion(title: L10n.text("传输任务"), detail: job.status.title, elapsed: Date().timeIntervalSince(started), background: true) }
        }
        persistTransfers(force: job.status != .running || job.isMove)
    }
    func notifyTaskCompletion(title: String, detail: String, elapsed: TimeInterval, background: Bool) {
        guard notifyLongTasks, background, elapsed.isFinite, elapsed >= 30 else { return }
        taskNotice = title + " · " + detail
        if !NSApp.isActive && !isTestWorkspace { NSApp.requestUserAttention(.informationalRequest) }
    }
    func persistTransfers(force: Bool = false) {
        guard force || Date().timeIntervalSince(lastPersistence) > 0.6 else { return }; lastPersistence = Date()
        let snapshot = transfers; let paths = paths
        persistence.async { [weak self] in
            do { try paths.save(snapshot, to: paths.transfers) }
            catch { DispatchQueue.main.async { self?.errorMessage = L10n.text("保存传输断点失败：\(error.localizedDescription)") } }
        }
    }
    func prepareToQuit() {
        flushWorkspaceTools(); flushComposer()
        previewServers.forEach { $0.stop() }; previewServers.removeAll()
        tunnels.forEach { $0.stop() }
        screenSharingSessions.forEach { $0.stop() }
        webServices.forEach { $0.stop() }
        active.values.forEach { $0.cancel() }
        for index in transfers.indices where transfers[index].status == .running || transfers[index].status == .queued { transfers[index].status = .paused }
        persistTransfers(force: true); persistence.sync {}
    }
    func saveWorkspaceTools() {
        toolsSave?.cancel()
        toolsSave = Task { [weak self] in
            do { try await Task.sleep(for: .milliseconds(300)) } catch { return }
            self?.flushWorkspaceTools()
        }
    }
    @discardableResult func flushWorkspaceTools() -> Bool {
        toolsSave?.cancel(); toolsSave = nil
        guard toolsWritable else { errorMessage = L10n.text("无法读取工作工具记录；原文件未修改，请先检查数据目录。"); return false }
        do { try paths.save(workspaceTools, to: paths.root.appendingPathComponent("workspace-tools.json")); return true }
        catch { errorMessage = error.localizedDescription; return false }
    }
    var composerURL: URL { paths.root.appendingPathComponent("composer.json") }
    func composerDraft(_ terminal: UUID) -> ComposerDraft { composer.drafts[terminal] ?? ComposerDraft() }
    func updateComposerDraft(_ terminal: UUID, _ draft: ComposerDraft?) {
        let value = draft.flatMap { $0.isEmpty ? nil : $0 }
        guard composer.drafts[terminal] != value else { return }
        composer.drafts[terminal] = value; saveComposer()
    }
    func recordComposerSend(_ draft: ComposerDraft) { composer.record(draft); saveComposer(); pruneComposerStaging() }
    /// 删除输入框暂存目录中不再被任何草稿或最近发送引用的剪贴板图片；不动用户原文件。
    func pruneComposerStaging() {
        let root = paths.root.appendingPathComponent("composer-staging").standardizedFileURL
        let referenced = Set((composer.drafts.values.flatMap(\.attachments) + composer.history.flatMap(\.draft.attachments)).map { URL(fileURLWithPath: $0.path).deletingLastPathComponent().standardizedFileURL.path })
        guard let entries = try? FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: nil) else { return }
        for entry in entries where !referenced.contains(entry.standardizedFileURL.path) { try? FileManager.default.removeItem(at: entry) }
    }
    func loadComposer() {
        guard let data = try? Data(contentsOf: composerURL), let state = try? JSONDecoder().decode(ComposerState.self, from: data) else { return }
        composer = state
        pruneComposerStaging()
    }
    private func saveComposer() {
        composerSave?.cancel()
        composerSave = Task { [weak self] in
            do { try await Task.sleep(for: .milliseconds(400)) } catch { return }
            self?.flushComposer()
        }
    }
    func flushComposer() {
        composerSave?.cancel(); composerSave = nil
        do { try paths.save(composer, to: composerURL); try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: composerURL.path) }
        catch { errorMessage = L10n.text("保存输入框草稿失败：\(error.localizedDescription)") }
    }
    func savePreferences() {
        UserDefaults.standard.set(fontSize, forKey: "fontSize"); UserDefaults.standard.set(fontName, forKey: "fontName"); UserDefaults.standard.set(appearance, forKey: "appearance")
    }
    func importSSHConfig(_ url: URL) {
        let alert = NSAlert(); alert.messageText = L10n.text("仅导入可信的 SSH 配置"); alert.informativeText = L10n.text("SSH 配置中的 ProxyCommand / Match exec 可以执行本地命令。导入后连接将使用所选配置文件；不会复制私钥。"); alert.addButton(withTitle: L10n.text("信任并导入")); alert.addButton(withTitle: L10n.text("取消"))
        guard alert.runModal() == .alertFirstButtonReturn else { return }
        Task {
            do {
                let profiles = try await Task.detached { () -> [HostProfile] in
                    let text = try String(contentsOf: url, encoding: .utf8)
                    let aliases = text.split(separator: "\n").flatMap { line -> [String] in
                        let content = line.split(separator: "#", maxSplits: 1, omittingEmptySubsequences: false).first ?? ""
                        let parts = content.split(whereSeparator: { $0.isWhitespace }).map { String($0).trimmingCharacters(in: CharacterSet(charactersIn: "\"'")) }
                        guard parts.first?.lowercased() == "host" else { return [] }
                        return parts.dropFirst().filter { !$0.contains("*") && !$0.contains("?") && !$0.hasPrefix("!") && !$0.hasPrefix("#") }
                    }
                    var imported: [HostProfile] = []
                    for alias in Array(Set(aliases)).sorted() {
                        var profile = HostProfile(name: alias, address: alias, group: L10n.text("SSH 配置"))
                        try profile.validate()
                        let result = try ProcessRunner.run(executable: "/usr/bin/ssh", arguments: ["-F", url.path, "-G", alias], timeout: 10).checked()
                        var values: [String: String] = [:]
                        for line in result.text.split(separator: "\n") {
                            let parts = line.split(separator: " ", maxSplits: 1).map(String.init)
                            if parts.count == 2 && values[parts[0]] == nil { values[parts[0]] = parts[1] }
                        }
                        profile.port = Int(values["port"] ?? "22") ?? 22; profile.username = values["user"] ?? ""; profile.configFile = url.path
                        imported.append(profile)
                    }
                    return imported
                }.value
                for profile in profiles where !hosts.contains(where: { $0.address == profile.address && $0.configFile == profile.configFile }) { try saveHost(profile) }
                if profiles.isEmpty { errorMessage = L10n.text("该文件未包含可导入的具体 Host 别名；通配符不会转换为主机。") }
            } catch { errorMessage = error.localizedDescription }
        }
    }
}
