import AppKit
import Carbon.HIToolbox
import RemoteDesktop
import WorkbenchCore

/// 实机验收（只在专用临时账户、隔离工作区、`SWB_QA_RDP_LIVE` 打开时运行）：性能、中文输入、DPI 缩放。
/// 各阶段用 `SWB_QA_RDP_LIVE` 里的词选：perf、ime、dpi，逗号分隔。截图写到输出目录，供人工核对。
@MainActor
enum RDPLiveChecks {
    static func run(_ desktop: RemoteDesktopSession, window: NSWindow, output: URL) async throws {
        let stages = Set((ProcessInfo.processInfo.environment["SWB_QA_RDP_LIVE"] ?? "").split(separator: ",").map(String.init))
        guard let rdp = desktop.rdp else { throw WorkbenchError.message("没有 RDP 会话") }
        window.makeFirstResponder(desktop.view)
        func save(_ name: String) {
            if let image = desktop.screenshotImage(), let png = RemoteDesktopSession.pngData(image) {
                try? png.write(to: output.appendingPathComponent(name)); print("截图 · \(name) · \(image.width)×\(image.height)")
            }
        }
        func tap(_ scans: [UInt16]) async {
            for scan in scans { rdp.key(scan, down: true) }
            for scan in scans.reversed() { rdp.key(scan, down: false) }
            try? await Task.sleep(for: .milliseconds(45))
        }
        func type(_ text: String) async {
            for character in text {
                guard let (scan, shift) = scanCode(character) else { continue }
                await tap(shift ? [0x2A, scan] : [scan])
            }
        }
        // 命令用 Unicode 字符事件输入：远端微软拼音默认是中文模式，按扫描码打命令会进拼音组字。
        func openProgram(_ command: String, wait: Int = 2500) async throws {
            await tap([0xE05B, 0x13]); try await Task.sleep(for: .milliseconds(1500))
            rdp.unicode(command); try await Task.sleep(for: .milliseconds(300))
            await tap([0x1C]); try await Task.sleep(for: .milliseconds(wait))
        }
        // 首次登录要建用户配置，桌面出来前按的键会丢。
        try await Task.sleep(for: .seconds(Int(ProcessInfo.processInfo.environment["SWB_QA_RDP_SETTLE"] ?? "10") ?? 10))
        print("远端尺寸 \(desktop.size) · \(desktop.metrics)")

        if stages.contains("perf") {
            // 先生成一份长文本（system32 的目录清单）再用记事本打开，用来翻页。
            try await openProgram("cmd /c dir /s c:\\windows\\system32 > %TEMP%\\fp-big.txt & notepad %TEMP%\\fp-big.txt", wait: 9000)
            save("perf-open.png")
            await tap([0x1D, 0xE04F]); try await Task.sleep(for: .milliseconds(500))
            _ = rdp.takeFrameCost(); _ = desktop.view.takeSurfaceCost()
            // 输入延迟：每 350 ms 按一次数字键 1，记“按下到下一帧到达 Mac”的时间（含网络往返、远端绘制与编码、核心解码与合帧）。
            for _ in 0..<40 { await tap([0x02]); try await Task.sleep(for: .milliseconds(350)) }
            let echo = rdp.takeFrameCost().inputToFrameMs.sorted()
            if !echo.isEmpty {
                let median = echo[echo.count / 2], p90 = echo[min(echo.count - 1, echo.count * 9 / 10)]
                print(String(format: "PERF · 输入→画面 %d 次：中位 %.1f ms，P90 %.1f ms，最小 %.1f ms，最大 %.1f ms", echo.count, median, p90, echo.first!, echo.last!))
            }
            save("perf-echo.png")
            await tap([0x1D, 0xE047])
            try await measure("办公（记事本翻页、打字、回车）", desktop: desktop, seconds: 20) { tick in
                for _ in 0..<3 { await tap([0xE051]); try? await Task.sleep(for: .milliseconds(120)) }
                await tap([0xE049]); try? await Task.sleep(for: .milliseconds(120))
                rdp.unicode("the quick brown fox jumps over the lazy dog 0123456789 "); await tap([0x1C])
                try? await Task.sleep(for: .milliseconds(200))
            }
            save("perf-notepad.png")
            try await openProgram("cmd /k dir /s c:\\windows")
            try await measure("终端滚屏（cmd 持续输出 dir /s）", desktop: desktop, seconds: 15) { _ in try? await Task.sleep(for: .milliseconds(400)) }
            save("perf-cmd.png")
            await tap([0x1D, 0x2E]); try await Task.sleep(for: .milliseconds(300))
            rdp.unicode("exit"); await tap([0x1C]); try await Task.sleep(for: .milliseconds(800))
        }

        if stages.contains("ime") {
            try await openProgram("notepad", wait: 4000)
            // 远端微软拼音：中文模式下打拼音、空格选第一个词；Shift 切英文再切回；= 翻页后用数字选词。
            await type("nihao "); try await Task.sleep(for: .milliseconds(500))
            await tap([0x2A]); await type("abc "); await tap([0x2A])
            await type("zhongwen "); await type("ma"); await tap([0x0D]); try await Task.sleep(for: .milliseconds(400)); await type("1")
            await tap([0x1C]); try await Task.sleep(for: .milliseconds(800))
            save("ime-remote.png")
            print("IME · 远端输入法：已按扫描码输入 nihao␠ / Shift abc Shift / zhongwen␠ / ma = 1，见 ime-remote.png")
            try await localInputMethod(desktop, window: window)
            save("ime-local.png")
        }

        if stages.contains("dpi") {
            // 模拟换到 200% 的屏：按同样的点数、2 倍像素和 200% 缩放请求，远端应按 2 倍像素出图。
            let points = desktop.view.bounds.size, before = desktop.size
            let request = RDPSize(points: points, backing: 2)
            rdp.resize(request)
            let deadline = Date().addingTimeInterval(20)
            while Int(desktop.size.width) != Int(request.width), Date() < deadline { try await Task.sleep(for: .milliseconds(100)) }
            try await Task.sleep(for: .seconds(2))
            save("dpi-200.png")
            let center = desktop.view.convert(CGPoint(x: desktop.view.fitRect.midX, y: desktop.view.fitRect.midY), to: nil)
            print("DPI · 点数 \(points) · 远端 \(before) → \(desktop.size)（请求 \(request.width)×\(request.height)@\(request.scale)%） · 视图中心 \(center) 映射到远端中心")
            rdp.resize(RDPSize(points: points, backing: 1))
            let back = Date().addingTimeInterval(20)
            while Int(desktop.size.width) == Int(request.width), Date() < back { try await Task.sleep(for: .milliseconds(100)) }
            try await Task.sleep(for: .seconds(2))
            save("dpi-100.png")
            print("DPI · 恢复为 \(desktop.size)")
        }
    }

    /// 跑一段场景，报告 Farport 进程 CPU（核数）、帧率、Mac 侧每帧处理耗时。
    private static func measure(_ label: String, desktop: RemoteDesktopSession, seconds: Int, step: (Int) async -> Void) async throws {
        guard let rdp = desktop.rdp else { return }
        _ = rdp.takeFrameCost(); _ = desktop.view.takeSurfaceCost()
        let start = Date(), cpu = processCPU()
        var tick = 0
        while Date().timeIntervalSince(start) < Double(seconds) { await step(tick); tick += 1 }
        let wall = Date().timeIntervalSince(start), used = processCPU() - cpu
        let frames = rdp.takeFrameCost(), surface = desktop.view.takeSurfaceCost()
        print(String(format: "PERF · %@ · %.0f s · 远端 %d×%d · CPU %.2f 核 · %.1f fps · 拷入帧缓冲 平均 %.2f ms / 最长 %.2f ms · 上屏(IOSurface) %d 次 平均 %.2f ms / 最长 %.2f ms · %@",
                     label, wall, Int(desktop.size.width), Int(desktop.size.height), used / wall, Double(frames.frames) / wall, frames.averageMs, frames.maxMs,
                     surface.count, surface.averageMs, surface.maxMs, desktop.metrics))
    }

    private static func processCPU() -> Double {
        var usage = rusage(); getrusage(RUSAGE_SELF, &usage)
        func seconds(_ time: timeval) -> Double { Double(time.tv_sec) + Double(time.tv_usec) / 1e6 }
        return seconds(usage.ru_utime) + seconds(usage.ru_stime)
    }

    /// 本机切到简体拼音输入法，向本进程的事件队列投递键盘事件，看按键是否仍以扫描码到远端、没有被本机输入法组字。结束后恢复原输入法。
    @discardableResult
    static func localInputMethod(_ desktop: RemoteDesktopSession, window: NSWindow, source: String = "com.apple.inputmethod.SCIM.ITABC") async throws -> Int {
        let filter = [kTISPropertyInputSourceID as String: source] as CFDictionary
        guard let sources = TISCreateInputSourceList(filter, false)?.takeRetainedValue() as? [TISInputSource], let pinyin = sources.first else {
            print("IME · 本机没有启用 \(source)，跳过"); return -1
        }
        let previous = TISCopyCurrentKeyboardInputSource().takeRetainedValue()
        defer { TISSelectInputSource(previous) }
        NSApp.activate(ignoringOtherApps: true); window.makeKeyAndOrderFront(nil); window.makeFirstResponder(desktop.view)
        guard TISSelectInputSource(pinyin) == noErr else { print("IME · 切换本机输入法失败"); return -1 }
        try await Task.sleep(for: .milliseconds(600))
        let current = TISCopyCurrentKeyboardInputSource().takeRetainedValue()
        let identifier = Unmanaged<CFString>.fromOpaque(TISGetInputSourceProperty(current, kTISPropertyInputSourceID)).takeUnretainedValue() as String
        let before = desktop.view.rdpKeyEvents
        // 真实按键要靠 CGEvent 投递，但本机测试进程没有辅助功能权限，投递的事件到不了应用（英文输入法下对照也是 0）。
        // 这里改为把键盘事件放进应用自己的事件队列：从 NSApplication.sendEvent 开始走完整条应用内路径
        // （本地事件监视器、窗口、第一响应者），本机输入法若要介入也只能在这条路径上。
        let codes: [(UInt16, String)] = [(45, "n"), (34, "i"), (4, "h"), (0, "a"), (31, "o"), (49, " "), (36, "\r")]
        for (code, text) in codes {
            for type in [NSEvent.EventType.keyDown, .keyUp] {
                if let event = NSEvent.keyEvent(with: type, location: .zero, modifierFlags: [], timestamp: ProcessInfo.processInfo.systemUptime, windowNumber: window.windowNumber,
                                                context: nil, characters: text, charactersIgnoringModifiers: text, isARepeat: false, keyCode: code) {
                    NSApp.postEvent(event, atStart: false)
                }
            }
            try await Task.sleep(for: .milliseconds(80))
        }
        try await Task.sleep(for: .milliseconds(800))
        let seen = desktop.view.rdpKeyEvents - before
        print("IME · 本机输入法 \(identifier) 下经应用事件队列投递 \(codes.count) 个按键，桌面视图以扫描码转发 \(seen) 个；视图 inputContext=\(desktop.view.inputContext == nil ? "nil" : "有")；key=\(window.isKeyWindow) active=\(NSApp.isActive)")
        return seen
    }

    private static func scanCode(_ character: Character) -> (UInt16, Bool)? {
        let letters: [Character: UInt16] = ["q": 0x10, "w": 0x11, "e": 0x12, "r": 0x13, "t": 0x14, "y": 0x15, "u": 0x16, "i": 0x17, "o": 0x18, "p": 0x19,
                                            "a": 0x1E, "s": 0x1F, "d": 0x20, "f": 0x21, "g": 0x22, "h": 0x23, "j": 0x24, "k": 0x25, "l": 0x26,
                                            "z": 0x2C, "x": 0x2D, "c": 0x2E, "v": 0x2F, "b": 0x30, "n": 0x31, "m": 0x32]
        let others: [Character: (UInt16, Bool)] = ["1": (0x02, false), "2": (0x03, false), "3": (0x04, false), "4": (0x05, false), "5": (0x06, false),
                                                   "6": (0x07, false), "7": (0x08, false), "8": (0x09, false), "9": (0x0A, false), "0": (0x0B, false),
                                                   " ": (0x39, false), "-": (0x0C, false), "=": (0x0D, false), ".": (0x34, false), "/": (0x35, false),
                                                   "\\": (0x2B, false), ":": (0x27, true), ";": (0x27, false)]
        if let lower = character.lowercased().first, let scan = letters[lower] { return (scan, character.isUppercase) }
        return others[character]
    }
}
