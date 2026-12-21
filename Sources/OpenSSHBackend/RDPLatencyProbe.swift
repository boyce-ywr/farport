import Darwin
import Foundation
import WorkbenchCore

/// 远程桌面状态栏的延迟。
///
/// 服务器很少主动测往返时间（实机上从没收到过），核心只有直连时连接前那一次探测；经 SSH 通道时
/// 那一次的耗时里含 SSH 的建立，核心不拿来充数，于是状态栏一直是“—”。这里在 Mac 侧补上：
/// 量本机到“第一跳”（直连是桌面主机，经通道是 SSH 主机或第一台跳板）的网络往返。
/// 优先用不需要权限的 ICMP 回显，每 2 秒一次；对方不回 ICMP 时，经通道的路由退回量一次 TCP 建连（只在连接时一次，
/// 免得在 sshd 日志里刷出大量未认证连接）。直连不回 ICMP 时什么都不补，仍用核心那次探测。
public struct RDPLatencySample: Equatable, Sendable {
    public enum Source: Equatable, Sendable { case icmp, tcpConnect }
    public let milliseconds: Int
    public let source: Source
    /// 量的是 SSH 主机（经通道），不是桌面主机本身。
    public let toSSHHost: Bool
    public var live: Bool { source == .icmp }
    public init(milliseconds: Int, source: Source, toSSHHost: Bool) { self.milliseconds = milliseconds; self.source = source; self.toSSHHost = toSSHHost }
}

public final class RDPLatencyProbe: @unchecked Sendable {
    public struct Hop: Equatable, Sendable {
        public let host: String; public let port: Int; public let viaSSH: Bool
        public init(host: String, port: Int, viaSSH: Bool) { self.host = host; self.port = port; self.viaSSH = viaSSH }
    }
    private let lock = NSLock()
    private var stopped = false
    private let wake = DispatchSemaphore(value: 0)

    public init() {}

    /// 解析第一跳。经通道时用 `ssh -G` 按与通道相同的参数展开配置，再顺着 ProxyJump 找第一台；有 ProxyCommand 时放弃。
    public static func firstHop(arguments: [String], endpoint: ScreenSharingEndpoint) -> Hop? {
        guard !arguments.isEmpty else { return Hop(host: endpoint.host, port: endpoint.port, viaSSH: false) }
        let configFile = arguments.firstIndex(of: "-F").flatMap { arguments.indices.contains($0 + 1) ? arguments[$0 + 1] : nil }
        var resolved = resolve(["-G"] + arguments)
        for _ in 0..<6 {
            guard let current = resolved else { return nil }
            if let command = current["proxycommand"], command != "none" { return nil }
            guard let jump = current["proxyjump"], jump != "none" else {
                guard let host = current["hostname"], let port = current["port"].flatMap(Int.init), !host.isEmpty else { return nil }
                return Hop(host: host, port: port, viaSSH: true)
            }
            guard let first = jump.split(separator: ",").first.map(String.init), let (host, port) = parseJump(first) else { return nil }
            resolved = resolve(["-G"] + (configFile.map { ["-F", $0] } ?? []) + (port.map { ["-p", String($0)] } ?? []) + ["--", host])
        }
        return nil
    }

    /// `[user@]host[:port]`，主机可以带方括号。
    public static func parseJump(_ spec: String) -> (String, Int?)? {
        var rest = Substring(spec)
        if let at = rest.lastIndex(of: "@") { rest = rest[rest.index(after: at)...] }
        if rest.hasPrefix("[") {
            guard let close = rest.firstIndex(of: "]") else { return nil }
            let host = String(rest[rest.index(after: rest.startIndex)..<close])
            let tail = rest[rest.index(after: close)...]
            if tail.isEmpty { return (host, nil) }
            guard tail.hasPrefix(":"), let port = Int(tail.dropFirst()) else { return nil }
            return (host, port)
        }
        let parts = rest.split(separator: ":", omittingEmptySubsequences: false)
        if parts.count == 2, let port = Int(parts[1]) { return (String(parts[0]), port) }
        return parts.count == 1 && !rest.isEmpty && !rest.hasPrefix("-") ? (String(rest), nil) : nil
    }

    private static func resolve(_ arguments: [String]) -> [String: String]? {
        let process = Process(), output = Pipe()
        process.executableURL = URL(fileURLWithPath: "/usr/bin/ssh"); process.arguments = arguments
        process.standardOutput = output; process.standardError = FileHandle.nullDevice; process.standardInput = FileHandle.nullDevice
        guard (try? process.run()) != nil else { return nil }
        let data = output.fileHandleForReading.readDataToEndOfFile()
        process.waitUntilExit()
        guard process.terminationStatus == 0 else { return nil }
        var values: [String: String] = [:]
        for line in String(decoding: data, as: UTF8.self).split(separator: "\n") {
            let pair = line.split(separator: " ", maxSplits: 1)
            if pair.count == 2, values[String(pair[0])] == nil { values[String(pair[0])] = String(pair[1]) }
        }
        return values
    }

    /// 开始测量，直到 `stop`。`update` 在后台线程调用。
    public func start(_ hop: Hop, interval: TimeInterval = 2, update: @escaping @Sendable (RDPLatencySample) -> Void) {
        let thread = Thread { [self] in
            var failures = 0, succeeded = false, triedTCP = false
            while !isStopped {
                if let milliseconds = Self.ping(hop.host, timeout: 1.5) {
                    failures = 0; succeeded = true
                    update(RDPLatencySample(milliseconds: milliseconds, source: .icmp, toSSHHost: hop.viaSSH))
                } else {
                    failures += 1
                    if failures >= 3, !succeeded, !triedTCP, hop.viaSSH {
                        triedTCP = true
                        if let milliseconds = Self.connectTime(hop.host, port: hop.port, timeout: 3) {
                            update(RDPLatencySample(milliseconds: milliseconds, source: .tcpConnect, toSSHHost: true))
                        }
                    }
                    // ICMP 一直不通就放慢，别空转。
                    if failures >= 3, !succeeded { if wake.wait(timeout: .now() + 30) == .success { break }; continue }
                }
                if wake.wait(timeout: .now() + interval) == .success { break }
            }
        }
        thread.name = "farport-rdp-latency"; thread.qualityOfService = .utility
        thread.start()
    }

    public func stop() {
        let first: Bool = lock.withLock { defer { stopped = true }; return !stopped }
        if first { wake.signal() }
    }
    private var isStopped: Bool { lock.withLock { stopped } }
    deinit { stop() }

    private static func address(_ host: String, port: Int = 0) -> (Int32, Data)? {
        var hints = addrinfo(); hints.ai_socktype = SOCK_DGRAM
        var result: UnsafeMutablePointer<addrinfo>?
        guard getaddrinfo(host, String(port), &hints, &result) == 0, let first = result else { return nil }
        defer { freeaddrinfo(result) }
        var cursor: UnsafeMutablePointer<addrinfo>? = first
        while let entry = cursor {
            if entry.pointee.ai_family == AF_INET || entry.pointee.ai_family == AF_INET6, let pointer = entry.pointee.ai_addr {
                return (entry.pointee.ai_family, Data(bytes: pointer, count: Int(entry.pointee.ai_addrlen)))
            }
            cursor = entry.pointee.ai_next
        }
        return nil
    }

    private static let identifier = UInt16(truncatingIfNeeded: getpid())
    private static let sequenceLock = NSLock()
    nonisolated(unsafe) private static var sequence: UInt16 = 0

    /// 一次 ICMP 回显，返回毫秒；超时或不支持时为 nil。用 SOCK_DGRAM 的 ICMP 套接字，不需要 root。
    static func ping(_ host: String, timeout: TimeInterval) -> Int? {
        guard let (family, target) = address(host) else { return nil }
        let v6 = family == AF_INET6
        let descriptor = socket(family, SOCK_DGRAM, v6 ? IPPROTO_ICMPV6 : IPPROTO_ICMP)
        guard descriptor >= 0 else { return nil }
        defer { close(descriptor) }
        let sequence: UInt16 = sequenceLock.withLock { Self.sequence &+= 1; return Self.sequence }
        var packet: [UInt8] = [v6 ? 128 : 8, 0, 0, 0, UInt8(identifier >> 8), UInt8(identifier & 0xFF), UInt8(sequence >> 8), UInt8(sequence & 0xFF)]
        packet += Array("farport-rdp-rtt!".utf8)
        if !v6 {
            var sum: UInt32 = 0
            for index in stride(from: 0, to: packet.count, by: 2) { sum += UInt32(packet[index]) << 8 | UInt32(packet[index + 1]) }
            while sum >> 16 != 0 { sum = (sum & 0xFFFF) + (sum >> 16) }
            let checksum = ~UInt16(sum)
            packet[2] = UInt8(checksum >> 8); packet[3] = UInt8(checksum & 0xFF)
        }
        let started = DispatchTime.now().uptimeNanoseconds
        let sent = target.withUnsafeBytes { address in
            packet.withUnsafeBytes { sendto(descriptor, $0.baseAddress, $0.count, 0, address.bindMemory(to: sockaddr.self).baseAddress, socklen_t(target.count)) }
        }
        guard sent == packet.count else { return nil }
        let deadline = started + UInt64(timeout * 1e9)
        var buffer = [UInt8](repeating: 0, count: 1500)
        while true {
            let now = DispatchTime.now().uptimeNanoseconds
            guard now < deadline else { return nil }
            var descriptorSet = pollfd(fd: descriptor, events: Int16(POLLIN), revents: 0)
            guard poll(&descriptorSet, 1, Int32((deadline - now) / 1_000_000) + 1) > 0 else { return nil }
            let count = recv(descriptor, &buffer, buffer.count, 0)
            guard count > 0 else { return nil }
            // IPv4 的 ICMP 数据报套接字收到的包带 IP 头，IPv6 的不带。
            var offset = 0
            if !v6, buffer[0] >> 4 == 4 { offset = Int(buffer[0] & 0x0F) * 4 }
            guard count >= offset + 8 else { continue }
            let reply: UInt8 = v6 ? 129 : 0
            if buffer[offset] == reply, buffer[offset + 4] == UInt8(identifier >> 8), buffer[offset + 5] == UInt8(identifier & 0xFF),
               buffer[offset + 6] == UInt8(sequence >> 8), buffer[offset + 7] == UInt8(sequence & 0xFF) {
                return max(0, Int(((DispatchTime.now().uptimeNanoseconds - started) + 500_000) / 1_000_000))
            }
        }
    }

    /// 一次 TCP 建连的耗时（约一个往返），建好立刻关闭。
    static func connectTime(_ host: String, port: Int, timeout: TimeInterval) -> Int? {
        guard let (family, target) = address(host, port: port) else { return nil }
        let descriptor = socket(family, SOCK_STREAM, IPPROTO_TCP)
        guard descriptor >= 0 else { return nil }
        defer { close(descriptor) }
        _ = fcntl(descriptor, F_SETFL, fcntl(descriptor, F_GETFL) | O_NONBLOCK)
        let started = DispatchTime.now().uptimeNanoseconds
        let result = target.withUnsafeBytes { connect(descriptor, $0.bindMemory(to: sockaddr.self).baseAddress, socklen_t(target.count)) }
        if result != 0 {
            guard errno == EINPROGRESS else { return nil }
            var descriptorSet = pollfd(fd: descriptor, events: Int16(POLLOUT), revents: 0)
            guard poll(&descriptorSet, 1, Int32(timeout * 1000)) > 0 else { return nil }
            var error: Int32 = 0; var length = socklen_t(MemoryLayout<Int32>.size)
            guard getsockopt(descriptor, SOL_SOCKET, SO_ERROR, &error, &length) == 0, error == 0 else { return nil }
        }
        return Int(((DispatchTime.now().uptimeNanoseconds - started) + 500_000) / 1_000_000)
    }
}
