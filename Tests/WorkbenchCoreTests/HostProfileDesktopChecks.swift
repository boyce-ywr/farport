import Foundation
import WorkbenchCore
import OpenSSHBackend
import RemoteDesktop

/// hosts.json 的远程桌面字段（与 Windows 版同名）：旧文件照常读；Mac 版读到后原样写回；
/// 不认识的取值不让整份文件读不出来；没有这些字段的主机写出的内容和从前一样。
func checkHostProfileDesktopFields() throws {
    let id = UUID().uuidString
    // 旧版本写的文件：没有任何新字段。
    let legacy = #"{"id":"\#(id)","name":"旧主机","address":"legacy.example","port":2222,"username":"u","group":"g","identityFile":"/k","jumpHost":"j","prefersTmux":true,"lastSession":"$1","color":"mint"}"#
    let old = try JSONDecoder().decode(HostProfile.self, from: Data(legacy.utf8))
    try expect(old.protocol == nil && old.desktopProtocol == nil && old.desktopAddress == nil && old.desktopPort == nil && old.desktopUsername == nil && old.domain == nil
               && old.desktopRoute == nil && old.desktopDynamicResolution == nil && old.desktopClipboard == nil && old.desktopAudio == nil, "旧 hosts.json 没有桌面字段时照常解码，字段为空")
    try expect(old.hasSSH && old.port == 2222 && old.entryMultiplexer == .tmux, "旧主机仍是 SSH 主机，原有字段不受影响")

    // 没有桌面字段的主机：写出的键和加字段之前完全一样，旧版本读到的文件没有变化。
    let encoder = JSONEncoder(); encoder.outputFormatting = [.sortedKeys]
    let rewritten = try JSONSerialization.jsonObject(with: encoder.encode(old)) as! [String: Any]
    try expect(Set(rewritten.keys) == ["id", "name", "address", "port", "username", "group", "identityFile", "jumpHost", "prefersTmux", "lastSession", "color"], "未使用桌面字段时不写出任何新键：\(rewritten.keys.sorted())")
    try expect(try JSONDecoder().decode(HostProfile.self, from: encoder.encode(HostProfile(name: "new", address: "a"))).protocol == nil, "Mac 新建的主机不带桌面字段")

    // Windows 版写的文件：十个字段都在，再加一个 Mac 不认识的取值。
    let windows = #"""
    [{"id":"\#(id)","name":"办公机","address":"desk.example","port":22,"username":"","group":"我的主机","identityFile":"","jumpHost":"gate.example","prefersTmux":false,"lastSession":"","color":"blue",
      "protocol":"rdp","desktopProtocol":"rdp","desktopAddress":"10.0.0.5","desktopPort":3390,"desktopUsername":"alice","domain":"CORP","desktopRoute":"jump",
      "desktopDynamicResolution":false,"desktopClipboard":"ask","desktopAudio":"remote"},
     {"id":"\#(UUID().uuidString)","name":"将来的取值","address":"later.example","port":22,"username":"","group":"我的主机","identityFile":"","jumpHost":"","prefersTmux":false,"lastSession":"","color":"mint",
      "protocol":"spice","desktopProtocol":"rdp2","desktopRoute":"gateway","desktopClipboard":"files-only","desktopAudio":"both","preferredMultiplexer":"herdr","configFile":"/c"}]
    """#
    let root = FileManager.default.temporaryDirectory.appendingPathComponent("farport-desktop-fields-\(UUID().uuidString)")
    defer { try? FileManager.default.removeItem(at: root) }
    let paths = try ApplicationPaths(root: root)
    try Data(windows.utf8).write(to: paths.hosts)
    // 和 App 启动时一样读，再和保存主机时一样整份写回。
    var hosts = try paths.load([HostProfile].self, from: paths.hosts)
    try expect(hosts.count == 2, "带桌面字段和未知取值的 hosts.json 能整份读出")
    let desk = hosts[0]
    try expect(desk.protocol == "rdp" && desk.desktopProtocol == "rdp" && desk.desktopAddress == "10.0.0.5" && desk.desktopPort == 3390 && desk.desktopUsername == "alice" && desk.domain == "CORP"
               && desk.desktopRoute == "jump" && desk.desktopDynamicResolution == false && desk.desktopClipboard == "ask" && desk.desktopAudio == "remote", "十个桌面字段逐个读出")
    try expect(!desk.hasSSH && hosts[1].hasSSH, "protocol=rdp 表示没有配置 SSH；不认识的取值按默认处理")
    try desk.validate(); try hosts[1].validate()

    // Mac 上改了别的字段再保存（改名、排序都会整份写回）：桌面字段和未知取值都还在。
    hosts[0].name = "办公机（改名）"; hosts[0].color = "red"; hosts.swapAt(0, 1)
    try paths.save(hosts, to: paths.hosts)
    let written = try JSONSerialization.jsonObject(with: Data(contentsOf: paths.hosts)) as! [[String: Any]]
    let original = try JSONSerialization.jsonObject(with: Data(windows.utf8)) as! [[String: Any]]
    for (index, source) in [(1, original[0]), (0, original[1])] {
        for key in source.keys where !["name", "color"].contains(key) {
            try expect((written[index][key] as? NSObject) == (source[key] as? NSObject), "回写后 \(key) 不变：\(String(describing: written[index][key])) ≠ \(String(describing: source[key]))")
        }
        try expect(Set(written[index].keys) == Set(source.keys), "回写不增不减字段：\(Set(written[index].keys).symmetricDifference(Set(source.keys)).sorted())")
    }
    try expect(written[1]["name"] as? String == "办公机（改名）" && written[1]["desktopPort"] as? Int == 3390 && written[1]["desktopDynamicResolution"] as? Bool == false, "Mac 上的修改生效，数值与布尔字段类型不变")
    try expect(written[0]["protocol"] as? String == "spice" && written[0]["desktopRoute"] as? String == "gateway", "不认识的取值原文写回")

    // 再读一遍，与内存中的一致（往返稳定）。
    try expect(try paths.load([HostProfile].self, from: paths.hosts) == hosts, "写回后再读，内容一致")
    // 桌面字段不参与 SSH 连接键：只改桌面设置不会被当成“连接参数变了”。
    var changed = desk; changed.desktopPort = 3391; changed.domain = "OTHER"
    try expect(changed.connectionKey == desk.connectionKey && changed != desk, "桌面字段不影响 SSH 连接键")
    try expect(old.rdpAddress == old.address && old.rdpPort == 3389 && old.rdpRoute == "direct", "旧主机 RDP 默认直连 3389")
    try expect(desk.rdpAddress == "10.0.0.5" && desk.rdpPort == 3390 && desk.rdpRoute == "jump", "桌面目标独立于 SSH 主机")
    try expect(hosts[0].rdpRoute == "direct" && hosts[0].desktopRoute == "gateway", "未知路径回落直连但原样保留")
    let transport = SSHTransport(paths: paths, noninteractive: true)
    let endpoint = try ScreenSharingEndpoint(host: desk.rdpAddress, port: desk.rdpPort)
    try expect(try transport.rdpTunnel(for: old, endpoint: endpoint).isEmpty, "直连不启动子进程")
    try expect(try transport.rdpArguments(for: desk, endpoint: endpoint).suffix(3) == ["-W", "10.0.0.5:3390", "ssh://gate.example"], "跳板转发目标正确")
    changed.desktopRoute = "ssh"
    try rejects("仅桌面主机不能用 SSH") { _ = try transport.rdpTunnel(for: changed, endpoint: endpoint) }
    changed.protocol = nil
    try expect(try transport.rdpTunnel(for: changed, endpoint: endpoint).suffix(3) == ["-W", "10.0.0.5:3390", "desk.example"], "经主机 SSH 通道")
    changed.desktopPort = 65536
    try rejects("RDP 端口越界") { try changed.validate() }
    let pins = RDPPins(paths: paths, endpoint: endpoint)
    let other = RDPPins(paths: paths, endpoint: try ScreenSharingEndpoint(host: desk.rdpAddress, port: 3389))
    let record = RDPPins.Record(sha256: String(repeating: "a", count: 64), subject: "test", notAfter: 0)
    try pins.save(record, replacing: nil)
    try expect(try pins.lookup() == record.sha256 && other.lookup() == nil, "按目标及端口记忆证书")
    try rejects("旧确认框不覆盖已有证书") { try pins.save(.init(sha256: String(repeating: "b", count: 64), subject: "new", notAfter: 0), replacing: nil) }
    try expect(RDPKeyboard.scan(55) == 0x1D && RDPKeyboard.scan(59) == 0x1D && RDPKeyboard.scan(54) == 0xE05C && RDPKeyboard.scan(55, commandAsWin: true) == 0xE05B, "左 Command 与 Ctrl、左右 Win")
    try expect(RDPKeyboard.scan(8) == 0x2E && RDPKeyboard.scan(9) == 0x2F && RDPKeyboard.scan(0) == 0x1E, "物理位置 C/V/A")
    try expect(RDPKeyboard.scan(61) == 0xE038 && RDPKeyboard.scan(76) == 0xE01C && RDPKeyboard.scan(117) == 0xE053 && RDPKeyboard.scan(255) == nil, "AltGr、小键盘、扩展 Delete 与未知键")
    let retina = RDPSize(points: CGSize(width: 911.5, height: 640), backing: 2)
    try expect(retina.width == 1822 && retina.height == 1280 && retina.scale == 200, "Retina 使用像素尺寸，宽度向下取偶数")
    let retry = try JSONDecoder().decode(RDPState.self, from: Data(#"{"state":"reconnecting","retry":3,"delayMs":4000}"#.utf8))
    try expect(retry.state == .reconnecting && retry.retry == 3 && retry.delayMs == 4000, "退避时间来自核心")
    let failed = try JSONDecoder().decode(RDPState.self, from: Data(#"{"state":"failed","asksForCredentials":true,"failure":{"kind":"credentials","code":3221225581,"detail":"test"}}"#.utf8))
    try expect(failed.state == .failed && failed.asksForCredentials == true && failed.failure?.code == 0xC000006D, "NLA 密码错误不作为网络重连")
}
