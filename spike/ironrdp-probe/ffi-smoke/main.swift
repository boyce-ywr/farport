// Swift 壳的最小形状：经 C ABI 连上进程内靶机，把脏矩形拷进 IOSurface，发一个按键。
// 回答的问题只有一个：Rust 核心编成静态库后，Swift 这一侧接不接得上。
import Foundation
import IOSurface

func fail(_ message: String) -> Never {
    FileHandle.standardError.write(Data(("FAIL · " + message + "\n").utf8))
    exit(1)
}

/// 壳侧状态。回调都在 Rust 的会话线程上进来，这里用一把锁保护。
final class Shell {
    let lock = NSCondition()
    var state: UInt32 = 0
    var detail = ""
    var certificates: [String] = []
    var surface: IOSurface?
    var updates = 0
    var copiedPixels = 0
    var framebufferPixels = 0

    /// 把一块脏矩形拷进 IOSurface（BGRA）。0x00RRGGBB 在小端机器上的字节序正好是 B、G、R、0。
    func blit(width: Int, height: Int, x: Int, y: Int, w: Int, h: Int, pixels: UnsafePointer<UInt32>) {
        lock.lock(); defer { lock.broadcast(); lock.unlock() }
        if surface == nil || surface!.width != width || surface!.height != height {
            surface = IOSurface(properties: [.width: width, .height: height, .bytesPerElement: 4, .pixelFormat: UInt32(0x42475241)])
        }
        guard let surface else { return }
        surface.lock(options: [], seed: nil)
        let base = surface.baseAddress
        let stride = surface.bytesPerRow
        for row in 0..<h {
            memcpy(base + (y + row) * stride + x * 4, pixels + row * w, w * 4)
        }
        surface.unlock(options: [], seed: nil)
        updates += 1
        copiedPixels += w * h
        framebufferPixels = width * height
    }

    /// 读 IOSurface 上一个像素，返回 (r, g, b)。
    func pixel(_ x: Int, _ y: Int) -> (UInt8, UInt8, UInt8)? {
        lock.lock(); defer { lock.unlock() }
        guard let surface, x < surface.width, y < surface.height else { return nil }
        surface.lock(options: .readOnly, seed: nil); defer { surface.unlock(options: .readOnly, seed: nil) }
        let p = (surface.baseAddress + y * surface.bytesPerRow + x * 4).assumingMemoryBound(to: UInt8.self)
        return (p[2], p[1], p[0])
    }

    func wait(_ what: String, seconds: TimeInterval = 20, until done: () -> Bool) {
        let deadline = Date().addingTimeInterval(seconds)
        lock.lock(); defer { lock.unlock() }
        while !done() {
            if !lock.wait(until: deadline) { fail("等待超时：\(what)（state=\(state) detail=\(detail)）") }
        }
    }
}

func near(_ have: (UInt8, UInt8, UInt8)?, _ want: (UInt8, UInt8, UInt8)) -> Bool {
    guard let have else { return false }
    // RemoteFX 有损，每通道允许差几级。
    return abs(Int(have.0) - Int(want.0)) <= 8 && abs(Int(have.1) - Int(want.1)) <= 8 && abs(Int(have.2) - Int(want.2)) <= 8
}

guard farport_rdp_abi_version() == FARPORT_RDP_ABI_VERSION else { fail("头文件与静态库的 ABI 版本不一致") }

guard let target = farport_rdp_test_target_start() else { fail("靶机没起来") }
let port = farport_rdp_test_target_port(target)

let shell = Shell()
let callbacks = FarportRdpCallbacks(
    context: Unmanaged.passUnretained(shell).toOpaque(),
    on_state: { context, state, detail in
        let shell = Unmanaged<Shell>.fromOpaque(context!).takeUnretainedValue()
        shell.lock.lock()
        shell.state = state
        shell.detail = detail.map { String(cString: $0) } ?? ""
        shell.lock.broadcast(); shell.lock.unlock()
    },
    on_certificate: { context, der, length, fingerprint in
        let shell = Unmanaged<Shell>.fromOpaque(context!).takeUnretainedValue()
        shell.lock.lock()
        shell.certificates.append(fingerprint.map { String(cString: $0) } ?? "")
        shell.lock.unlock()
        return der != nil && length > 0 // 产品里这里弹指纹确认框
    },
    on_frame: { context, fbWidth, fbHeight, x, y, width, height, pixels in
        let shell = Unmanaged<Shell>.fromOpaque(context!).takeUnretainedValue()
        guard let pixels else { return }
        shell.blit(width: Int(fbWidth), height: Int(fbHeight), x: Int(x), y: Int(y), w: Int(width), h: Int(height), pixels: pixels)
    })

guard let session = farport_rdp_connect("127.0.0.1", port, farport_rdp_test_target_username(), farport_rdp_test_target_domain(),
                                        farport_rdp_test_target_password(), 1024, 768, callbacks) else { fail("connect 返回空") }

shell.wait("连接") { shell.state != 0 }
guard shell.state == FARPORT_RDP_STATE_CONNECTED else { fail("没连上：\(shell.detail)") }
guard shell.certificates.count == 1, shell.certificates[0].count == 64 else { fail("证书回调应被问一次并带 SHA-256 指纹：\(shell.certificates)") }
print("PASS · Swift 经 C ABI 连上（TLS + NLA），证书回调拿到指纹 \(shell.certificates[0].prefix(16))…")

// 第一块：高层客户端的第一次更新是整帧。
guard farport_rdp_test_target_fill(target, 100, 200, 300, 50, 0xf0, 0x80, 0x10) else { fail("靶机画图失败") }
shell.wait("第一块画面") { shell.updates > 0 }
// RemoteFX 有损，色块边角会偏十几级，所以取色块内部的点。
let deadline = Date().addingTimeInterval(20)
while !near(shell.pixel(120, 210), (0xf0, 0x80, 0x10)) || !near(shell.pixel(380, 240), (0xf0, 0x80, 0x10)) {
    if Date() > deadline { fail("IOSurface 上没有出现橙色块：\(String(describing: shell.pixel(120, 210)))") }
    usleep(20_000)
}
let afterFirst = shell.copiedPixels

// 第二块：只应拷贝脏区域。
guard farport_rdp_test_target_fill(target, 500, 600, 64, 32, 0x00, 0x00, 0xff) else { fail("靶机画图失败") }
let deadline2 = Date().addingTimeInterval(20)
while !near(shell.pixel(510, 608), (0x00, 0x00, 0xff)) || !near(shell.pixel(555, 624), (0x00, 0x00, 0xff)) {
    if Date() > deadline2 { fail("IOSurface 上没有出现蓝色块") }
    usleep(20_000)
}
let second = shell.copiedPixels - afterFirst
guard second * 50 < shell.framebufferPixels else { fail("第二次更新拷了 \(second) 像素，不是脏矩形") }
guard near(shell.pixel(120, 210), (0xf0, 0x80, 0x10)) else { fail("先前的橙色块被冲掉了") }
print("PASS · 脏矩形写进 IOSurface：整帧 \(shell.framebufferPixels) 像素，第二次更新只拷 \(second) 像素")

// 键盘：扫描码 0x1E（A 键位置）按下再松开，靶机应原样收到。
guard farport_rdp_send_scancode(session, 0x1E, false, true), farport_rdp_send_scancode(session, 0x1E, false, false) else { fail("发按键失败") }
let pressed = farport_rdp_test_target_next_key(target, 10_000)
let released = farport_rdp_test_target_next_key(target, 10_000)
guard pressed == 0x11E, released == 0x01E else { fail("靶机收到的按键不对：\(pressed) \(released)") }
print("PASS · 扫描码经 C ABI 送达靶机")

farport_rdp_close(session)
guard shell.state == FARPORT_RDP_STATE_CLOSED else { fail("关闭后状态应为 closed，实际 \(shell.state) \(shell.detail)") }
let updatesAtClose = shell.updates
usleep(200_000)
guard shell.updates == updatesAtClose else { fail("close 返回后还有回调") }
print("PASS · close 等会话线程结束，之后没有回调")
farport_rdp_test_target_free(target)
