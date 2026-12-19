import Foundation
import WorkbenchCore

extension SSHTransport {
    public func rdpArguments(for host: HostProfile, endpoint: ScreenSharingEndpoint) throws -> [String] {
        guard host.rdpRoute != "direct" else { return [] }
        if host.rdpRoute == "ssh" {
            guard host.hasSSH else { throw WorkbenchError.message(L10n.text("此主机未配置 SSH。")) }
            return try screenSharingArguments(for: host, endpoint: endpoint)
        }
        var hops = host.jumpHost.split(separator: ",").map(String.init)
        guard let last = hops.popLast(), !last.hasPrefix("-"), !last.contains("/"), !last.contains("%") else {
            throw WorkbenchError.message(L10n.text("请在主机设置中填写有效的跳板机。"))
        }
        var jump = host
        jump.protocol = nil; jump.username = ""; jump.identityFile = ""; jump.jumpHost = hops.joined(separator: ",")
        var arguments = try options(for: jump, reuseConnection: false)
        if let portIndex = arguments.firstIndex(of: "-p") { arguments.removeSubrange(portIndex...portIndex + 1) }
        return arguments + ["-T", "-o", "ClearAllForwardings=yes", "-W", endpoint.forwardingTarget, "ssh://" + last]
    }
    public func rdpTunnel(for host: HostProfile, endpoint: ScreenSharingEndpoint) throws -> [String] {
        let arguments = try rdpArguments(for: host, endpoint: endpoint)
        guard !arguments.isEmpty else { return [] }
        let environment = environment(for: host)
        let names = ["SSH_ASKPASS", "SSH_ASKPASS_REQUIRE", "DISPLAY", "SWB_CREDENTIAL_ACCOUNT", "SWB_HOST_LABEL", "SWB_SILENT_AUTH", "FARPORT_LANGUAGE"]
        let variables = names.compactMap { name in environment[name].map { name + "=" + $0 } }
        return ["/usr/bin/env"] + variables + ["/usr/bin/ssh"] + arguments
    }
}

public struct RDPPins {
    public struct Record: Codable {
        public let sha256, subject: String
        public let notAfter, addedAt: Int
        public init(sha256: String, subject: String, notAfter: Int) {
            self.sha256 = sha256; self.subject = subject; self.notAfter = notAfter; addedAt = Int(Date().timeIntervalSince1970)
        }
    }
    private let paths: ApplicationPaths
    private var url: URL { paths.root.appendingPathComponent("rdp_known_hosts.json") }
    private let key: String
    public init(paths: ApplicationPaths, endpoint: ScreenSharingEndpoint) {
        self.paths = paths; key = "\(endpoint.host.lowercased()):\(endpoint.port)"
    }
    private func records() throws -> [String: Record] {
        guard FileManager.default.fileExists(atPath: url.path) else { return [:] }
        return try paths.load([String: Record].self, from: url)
    }
    public func lookup() throws -> String? { try records()[key]?.sha256 }
    public func save(_ record: Record, replacing previous: String?) throws {
        var all = try records()
        guard all[key]?.sha256 == previous || all[key]?.sha256 == record.sha256 else {
            throw WorkbenchError.message(L10n.text("证书记录已变化，请重新连接并核对指纹。"))
        }
        all[key] = record; try paths.save(all, to: url)
    }
}
