// `npm test`：Node 自带的测试运行器直接跑 TypeScript（Node 22.18 以上）。不需要 Windows。
import assert from "node:assert/strict";
import { test } from "node:test";
import { averageMs, committedText, lifecycleReport, ReconnectProgress, reviseDesktopLatency, screenshotName, Wheel, type ReconnectView } from "../src/desktop-core.ts";
import { ackRecord, buttonRecord, encodeBatch, formatFingerprint, formatRate, keyRecord, keySequences, moveRecord, parseFrame, parsePointer, place, releaseAllRecord, remoteSize, routeKey, scancodes, sequenceRecords, toRemote, wheelRecord, wheelUnits } from "../src/desktop-core.ts";

const key = (code: string, modifiers: Partial<{ ctrl: boolean; alt: boolean; altGraph: boolean; meta: boolean }> = {}) => routeKey({ code, ctrl: false, alt: false, altGraph: false, meta: false, ...modifiers });

test("键位表：字母、数字、功能键、方向键、小键盘各自对到 Set 1 扫描码", () => {
  const expected: Record<string, [number, boolean]> = {
    KeyA: [0x1e, false], KeyQ: [0x10, false], KeyZ: [0x2c, false], KeyM: [0x32, false], KeyP: [0x19, false], KeyL: [0x26, false],
    Digit1: [0x02, false], Digit9: [0x0a, false], Digit0: [0x0b, false], F1: [0x3b, false], F10: [0x44, false], F11: [0x57, false], F12: [0x58, false],
    Enter: [0x1c, false], NumpadEnter: [0x1c, true], ControlLeft: [0x1d, false], ControlRight: [0x1d, true], AltLeft: [0x38, false], AltRight: [0x38, true],
    ArrowUp: [0x48, true], Numpad8: [0x48, false], Delete: [0x53, true], NumpadDecimal: [0x53, false], Slash: [0x35, false], NumpadDivide: [0x35, true],
    Home: [0x47, true], End: [0x4f, true], PageUp: [0x49, true], PageDown: [0x51, true], Insert: [0x52, true], MetaLeft: [0x5b, true], ContextMenu: [0x5d, true],
    Space: [0x39, false], Tab: [0x0f, false], Escape: [0x01, false], Backspace: [0x0e, false], CapsLock: [0x3a, false], ShiftLeft: [0x2a, false], ShiftRight: [0x36, false],
  };
  for (const [code, value] of Object.entries(expected)) assert.deepEqual([...scancodes[code]], value, code);
  // 26 个字母、10 个数字、12 个功能键都在，而且非扩展键之间没有两个键共用一个扫描码。
  for (const letter of "ABCDEFGHIJKLMNOPQRSTUVWXYZ") assert.ok(scancodes[`Key${letter}`], letter);
  for (let index = 1; index <= 12; index += 1) assert.ok(scancodes[`F${index}`]);
  const seen = new Map<string, string>();
  for (const [code, [value, extended]] of Object.entries(scancodes)) {
    const id = `${extended}:${value}`;
    assert.equal(seen.get(id), undefined, `${code} 与 ${seen.get(id)} 共用扫描码`);
    seen.set(id, code);
  }
});

test("键盘策略：普通键与组合键发远端，前缀组合键留本地，Win 与 PrintScreen 留本地", () => {
  assert.deepEqual(key("KeyC", { ctrl: true }), { to: "remote", scancode: 0x2e, extended: false });
  assert.deepEqual(key("F4", { alt: true }), { to: "remote", scancode: 0x3e, extended: false });
  assert.deepEqual(key("Escape", { ctrl: true }), { to: "remote", scancode: 0x01, extended: false }, "Ctrl+Shift+Esc 发给远端");
  assert.deepEqual(key("KeyW", { ctrl: true }), { to: "remote", scancode: 0x11, extended: false }, "Ctrl+W 发给远端，不关本地标签");
  assert.deepEqual(key("KeyF", { ctrl: true, alt: true }), { to: "action", action: "fullscreen" });
  assert.deepEqual(key("Escape", { ctrl: true, alt: true }), { to: "action", action: "release" });
  assert.deepEqual(key("KeyW", { ctrl: true, alt: true }), { to: "action", action: "close" });
  assert.deepEqual(key("End", { ctrl: true, alt: true }), { to: "action", action: "ctrlAltDel" });
  for (const code of ["KeyS", "KeyJ", "ArrowLeft", "ArrowRight", "Digit3"]) assert.deepEqual(key(code, { ctrl: true, alt: true }), { to: "local" }, code);
  assert.deepEqual(key("KeyT", { ctrl: true, alt: true }), { to: "remote", scancode: 0x14, extended: false }, "没有占用的 Ctrl+Alt 组合照常发给远端");
  assert.deepEqual(key("MetaLeft"), { to: "local" });
  assert.deepEqual(key("KeyR", { meta: true }), { to: "local" }, "Win+R 默认留在本地");
  assert.deepEqual(key("PrintScreen"), { to: "local" });
  assert.deepEqual(key("BrowserBack"), { to: "local" }, "不认识的键位不发");
});

test("键盘策略：AltGr（表现为 Ctrl+Alt）不当成前缀组合键", () => {
  // 德语布局 AltGr+Q 是 @，AltGr+E 是 €；AltGr+F、AltGr+W 也不能触发全屏或关闭。
  for (const code of ["KeyQ", "KeyE", "KeyF", "KeyW", "Digit2"]) {
    const routed = key(code, { ctrl: true, alt: true, altGraph: true });
    assert.equal(routed.to, "remote", code);
  }
  assert.deepEqual(key("AltRight", { ctrl: true, alt: true, altGraph: true }), { to: "remote", scancode: 0x38, extended: true });
});

test("输入法：远端只发物理键，本地只发已提交的 Unicode 标量", () => {
  assert.deepEqual(key("KeyN"), { to: "remote", scancode: 0x31, extended: false });
  assert.deepEqual(sequenceRecords(keySequences.winSpace), [[1, 3, 91, 0], [1, 1, 57, 0], [1, 0, 57, 0], [1, 2, 91, 0]]);
  assert.deepEqual(committedText("中😀\ud800"), [[6, 1, 0x4e2d, 0], [6, 0, 0x4e2d, 0], [6, 1, 0xf600, 1], [6, 0, 0xf600, 1]]);
  assert.deepEqual(key("Tab", { alt: true }), { to: "local" });
  assert.deepEqual(key("Delete", { ctrl: true, alt: true }), { to: "local" });
});

test("滚轮：小数累积、横向和 Shift 滚动向右、一次多格不被协议截断", () => {
  const wheel = new Wheel();
  assert.deepEqual(wheel.records(0, 0.5, 0, false), []);
  assert.deepEqual(wheel.records(0, 0.5, 0, false), [wheelRecord(false, -1)]);
  assert.deepEqual(wheel.records(3, 0, 1, false), [wheelRecord(true, 120)]);
  assert.deepEqual(wheel.records(0, 3, 1, true), [wheelRecord(true, 120)]);
  assert.deepEqual(wheel.records(0, 5, 2, false), [wheelRecord(false, -240), wheelRecord(false, -240), wheelRecord(false, -120)]);
});

test("输入记录：8 字节一条，小端，前面是会话号", () => {
  const bytes = encodeBatch(0x01020304, [keyRecord(0x1d, true, true), moveRecord(1919, 1079), buttonRecord(2, false), wheelRecord(false, -120), releaseAllRecord(), ackRecord(0x00012345)]);
  assert.equal(bytes.length, 4 + 6 * 8);
  assert.deepEqual([...bytes.subarray(0, 4)], [4, 3, 2, 1]);
  assert.deepEqual([...bytes.subarray(4, 12)], [1, 3, 0x1d, 0, 0, 0, 0, 0], "键盘：按下且带 E0");
  assert.deepEqual([...bytes.subarray(12, 20)], [2, 0, 0x7f, 0x07, 0x37, 0x04, 0, 0], "鼠标移动 1919,1079");
  assert.deepEqual([...bytes.subarray(20, 28)], [3, 0, 2, 0, 0, 0, 0, 0], "右键松开");
  assert.deepEqual([...bytes.subarray(28, 36)], [4, 0, 0x88, 0xff, 0, 0, 0, 0], "滚轮 -120 的补码");
  assert.deepEqual([...bytes.subarray(36, 44)], [5, 0, 0, 0, 0, 0, 0, 0]);
  assert.deepEqual([...bytes.subarray(44, 52)], [7, 0, 0x45, 0x23, 0x01, 0x00, 0, 0], "帧回执 0x12345");
  assert.deepEqual(wheelRecord(true, 99999), [4, 1, 32767, 0], "滚动量夹在 16 位范围内");
});

test("发送按键：依次按下、逆序松开", () => {
  assert.deepEqual(sequenceRecords(keySequences.ctrlAltDel), [keyRecord(0x1d, false, true), keyRecord(0x38, false, true), keyRecord(0x53, true, true), keyRecord(0x53, true, false), keyRecord(0x38, false, false), keyRecord(0x1d, false, false)]);
  assert.deepEqual(sequenceRecords(keySequences.win), [keyRecord(0x5b, true, true), keyRecord(0x5b, true, false)]);
  for (const [name, codes] of Object.entries(keySequences)) assert.equal(sequenceRecords(codes).length, codes.length * 2, name);
});

test("滚轮：一格是 120，方向与浏览器相反", () => {
  assert.equal(wheelUnits(100, 0), -120, "向下滚一格（像素模式）");
  assert.equal(wheelUnits(-100, 0), 120);
  assert.equal(wheelUnits(3, 1), -120, "行模式一格 3 行");
  assert.equal(wheelUnits(1, 2), -120);
});

/** 按 rdp-core/src/frame.rs 的格式拼一个帧包。 */
function framePacket(sequence: number, full: boolean, width: number, height: number, rects: [number, number, number, number][], padTo = 0): Uint8Array {
  const pixels = rects.reduce((sum, rect) => sum + rect[2] * rect[3] * 4, 0);
  const bytes = new Uint8Array(Math.max(padTo, 16 + rects.length * 8 + pixels)), view = new DataView(bytes.buffer);
  bytes[0] = 1; bytes[1] = full ? 1 : 0;
  view.setUint16(2, rects.length, true); view.setUint32(4, sequence, true); view.setUint16(8, width, true); view.setUint16(10, height, true);
  rects.forEach((rect, index) => rect.forEach((value, part) => view.setUint16(16 + index * 8 + part * 2, value, true)));
  return bytes;
}

test("帧包：解析包头与矩形表，像素偏移按矩形顺序累加，尾部填充忽略", () => {
  const packet = parseFrame(framePacket(7, false, 1920, 1080, [[10, 20, 2, 3], [100, 200, 4, 1]], 1024));
  assert.deepEqual(packet, { sequence: 7, full: false, width: 1920, height: 1080, rects: [{ x: 10, y: 20, width: 2, height: 3, offset: 32 }, { x: 100, y: 200, width: 4, height: 1, offset: 32 + 24 }] });
  const full = parseFrame(framePacket(1, true, 64, 32, [[0, 0, 64, 32]]));
  assert.equal(full?.full, true);
  assert.equal(full?.rects[0].offset, 24);
  // 序号是无符号 32 位。
  assert.equal(parseFrame(framePacket(0xfffffffe, false, 8, 8, [[0, 0, 1, 1]]))?.sequence, 0xfffffffe);
});

test("帧包：越界、截断、类型不对的包被拒绝", () => {
  assert.equal(parseFrame(new Uint8Array(8)), null);
  assert.equal(parseFrame(framePacket(1, false, 64, 32, [[60, 0, 8, 8]])), null, "矩形超出帧缓冲");
  assert.equal(parseFrame(framePacket(1, false, 64, 32, [[0, 0, 0, 8]])), null, "空矩形");
  assert.equal(parseFrame(framePacket(1, false, 64, 32, [[0, 0, 8, 8]]).subarray(0, 100)), null, "像素数据被截断");
  const wrong = framePacket(1, false, 64, 32, [[0, 0, 1, 1]]); wrong[0] = 2;
  assert.equal(parseFrame(wrong), null);
  assert.equal(parseFrame(framePacket(1, false, 0, 32, [])), null);
});

test("光标包：默认、隐藏、位图", () => {
  assert.deepEqual(parsePointer(new Uint8Array([2, 0, 0, 0])), { kind: "default" });
  assert.deepEqual(parsePointer(new Uint8Array([2, 1, 0, 0])), { kind: "hidden" });
  const bytes = new Uint8Array(1024), view = new DataView(bytes.buffer);
  bytes[0] = 2; bytes[1] = 2; view.setUint16(4, 2, true); view.setUint16(6, 2, true); view.setUint16(8, 1, true); view.setUint16(10, 0, true);
  bytes.set([255, 0, 0, 255, 0, 255, 0, 128, 0, 0, 255, 0, 1, 2, 3, 4], 12);
  const pointer = parsePointer(bytes);
  assert.equal(pointer?.kind, "bitmap");
  if (pointer?.kind === "bitmap") {
    assert.deepEqual([pointer.width, pointer.height, pointer.hotspotX, pointer.hotspotY], [2, 2, 1, 0]);
    assert.deepEqual([...pointer.rgba], [255, 0, 0, 255, 0, 255, 0, 128, 0, 0, 255, 0, 1, 2, 3, 4], "只取 宽×高×4 字节，不带尾部填充");
  }
  assert.equal(parsePointer(new Uint8Array([2, 2, 0, 0, 2, 0, 2, 0, 0, 0, 0, 0, 1, 2, 3])), null, "位图被截断");
  assert.equal(parsePointer(new Uint8Array([1, 0, 0, 0])), null);
});

test("等比缩放：不变形、居中，指针坐标换回远端像素", () => {
  // 1920×1080 的桌面放进 1000×800 的窗口：按宽缩，上下留黑边。
  const fit = place(1000, 800, 1920, 1080, "fit");
  assert.deepEqual(fit, { x: 0, y: 118, width: 1000, height: 563 });
  assert.ok(Math.abs(fit.width / fit.height - 1920 / 1080) < 0.002, "宽高比不变");
  assert.deepEqual(toRemote(0, 118, fit, 1920, 1080), [0, 0]);
  assert.deepEqual(toRemote(500, 118 + 281.5, fit, 1920, 1080), [960, 540], "画面中心对到远端中心");
  assert.deepEqual(toRemote(999.9, 680.9, fit, 1920, 1080), [1919, 1079]);
  assert.deepEqual(toRemote(500, 10, fit, 1920, 1080), [960, 0], "黑边上的点贴到最近的边");
  assert.deepEqual(toRemote(5000, 5000, fit, 1920, 1080), [1919, 1079]);
  // 窗口比桌面大：放大并居中。
  assert.deepEqual(place(2000, 1000, 800, 600, "fit"), { x: 333, y: 0, width: 1333, height: 1000 });
  // 尺寸正好相同（动态分辨率跟上之后）：1:1，没有缩放。
  assert.deepEqual(place(1600, 900, 1600, 900, "fit"), { x: 0, y: 0, width: 1600, height: 900 });
  // 1:1 模式：不缩放，居中；放不下时四周被裁掉，坐标仍然对得上。
  const actual = place(1000, 800, 1920, 1080, "actual");
  assert.deepEqual(actual, { x: -460, y: -140, width: 1920, height: 1080 });
  assert.deepEqual(toRemote(0, 0, actual, 1920, 1080), [460, 140]);
  assert.deepEqual(place(0, 0, 1920, 1080, "fit"), { x: 0, y: 0, width: 0, height: 0 }, "标签不可见时没有尺寸");
  assert.deepEqual(toRemote(10, 10, { x: 0, y: 0, width: 0, height: 0 }, 1920, 1080), [0, 0]);
});

test("请求的分辨率：200–8192，宽为偶数", () => {
  assert.deepEqual(remoteSize(1281.4, 800.6), [1280, 801]);
  assert.deepEqual(remoteSize(50, 50), [200, 200]);
  assert.deepEqual(remoteSize(20000, 9000), [8192, 8192]);
});

test("显示：速率与指纹", () => {
  assert.equal(formatRate(185), "185 kbps");
  assert.equal(formatRate(2630), "2.6 Mbps");
  assert.equal(formatRate(28747), "29 Mbps");
  const text = formatFingerprint("80d5ac4e66b2c82e855263128335c7a52aea348e5d6b8b1cc5d42592a4009ecb");
  assert.equal(text, "80:D5:AC:4E:66:B2:C8:2E:85:52:63:12:83:35:C7:A5\n2A:EA:34:8E:5D:6B:8B:1C:C5:D4:25:92:A4:00:9E:CB");
});

test("工具栏的特殊键菜单：每一组都能换成扫描码，按下顺序与松开顺序相反", () => {
  assert.deepEqual(sequenceRecords(keySequences.altShiftTab), [keyRecord(0x38, false, true), keyRecord(0x2a, false, true), keyRecord(0x0f, false, true), keyRecord(0x0f, false, false), keyRecord(0x2a, false, false), keyRecord(0x38, false, false)]);
  assert.deepEqual(sequenceRecords(keySequences.ctrlEsc), [keyRecord(0x1d, false, true), keyRecord(0x01, false, true), keyRecord(0x01, false, false), keyRecord(0x1d, false, false)]);
  assert.deepEqual(sequenceRecords(keySequences.winL), [keyRecord(0x5b, true, true), keyRecord(0x26, false, true), keyRecord(0x26, false, false), keyRecord(0x5b, true, false)]);
  assert.deepEqual(sequenceRecords(keySequences.printScreen), [keyRecord(0x37, true, true), keyRecord(0x37, true, false)]);
  assert.deepEqual(sequenceRecords(keySequences.winShiftS).map((record) => record[2]), [0x5b, 0x2a, 0x1f, 0x1f, 0x2a, 0x5b]);
  for (const name of ["ctrlAltDel", "ctrlShiftEsc", "altTab", "altShiftTab", "altEsc", "altF4", "win", "ctrlEsc", "winR", "winD", "winE", "winL", "winTab", "winX", "winShiftS", "printScreen", "winSpace"]) assert.ok(name in keySequences, name);
});

test("截图文件名：带主机名与时间，去掉 Windows 不允许的字符", () => {
  const at = new Date(2026, 11, 20, 9, 5, 7);
  assert.equal(screenshotName("sh-win", at), "Farport-sh-win-20261220-090507.png");
  assert.equal(screenshotName("a/b:c*?\"<>|", at), "Farport-a_b_c______-20261220-090507.png");
  assert.equal(screenshotName("trailing. ", at), "Farport-trailing-20261220-090507.png");
  assert.equal(screenshotName("", at), "Farport-desktop-20261220-090507.png");
  assert.equal(screenshotName("服务器 甲", at), "Farport-服务器 甲-20261220-090507.png");
});

test("状态栏的上屏耗时：两次统计之间的平均值，没有新帧时为空", () => {
  assert.equal(averageMs(30, 10, { totalMs: 0, frames: 0 }), 3);
  assert.equal(averageMs(31.27, 12, { totalMs: 30, frames: 10 }), 0.6);
  assert.equal(averageMs(30, 10, { totalMs: 30, frames: 10 }), null);
});

test("播放缓冲：旧版存下的默认 100 ms 换成新默认，用户改过的值和改过之后再选的 100 不动", () => {
  assert.deepEqual(reviseDesktopLatency({ desktopLatency: "100", fontSize: 15 }, "60"), { desktopLatency: "60", fontSize: 15, desktopLatencyRevised: true });
  assert.deepEqual(reviseDesktopLatency({ desktopLatency: "240" }, "60"), { desktopLatency: "240", desktopLatencyRevised: true });
  assert.deepEqual(reviseDesktopLatency({}, "60"), { desktopLatencyRevised: true });
  assert.deepEqual(reviseDesktopLatency({ desktopLatency: "100", desktopLatencyRevised: true }, "60"), { desktopLatency: "100", desktopLatencyRevised: true });
});

/** 假时钟：手动拨时间，到点的定时器才触发。 */
function fakeClock() {
  let now = 1_000_000, next = 1;
  const timers = new Map<number, { callback: () => void; ms: number; due: number }>();
  return {
    clock: {
      now: () => now,
      every: (callback: () => void, ms: number) => { const id = next++; timers.set(id, { callback, ms, due: now + ms }); return id; },
      cancel: (handle: unknown) => { timers.delete(handle as number); },
    },
    advance(ms: number) {
      const end = now + ms;
      for (;;) {
        const due = [...timers.entries()].filter(([, timer]) => timer.due <= end).sort((a, b) => a[1].due - b[1].due)[0];
        if (!due) break;
        now = due[1].due; due[1].due += due[1].ms; due[1].callback();
      }
      now = end;
    },
    get pending() { return timers.size; },
  };
}

test("断线重连：等待中倒数，停止后倒数不再刷新提示层", () => {
  // 2026-12-23 实测的问题：点“停止重连”后，下一秒倒数又把“N 秒后重新连接”盖回提示层。
  const time = fakeClock(), views: ReconnectView[] = [];
  const progress = new ReconnectProgress(time.clock, (view) => views.push(view));
  progress.waiting(4, 6, 8000);
  assert.deepEqual(views, [{ kind: "waiting", retry: 4, limit: 6, seconds: 8 }]);
  time.advance(1000);
  assert.deepEqual(views.at(-1), { kind: "waiting", retry: 4, limit: 6, seconds: 7 });
  assert.deepEqual(progress.finish(), { retry: 4, limit: 6 });
  const shown = views.length;
  time.advance(10_000);
  assert.equal(views.length, shown, "停止之后不应再刷新");
  assert.equal(time.pending, 0);
  assert.equal(progress.current, null);
  assert.equal(progress.attempting(), false, "这一轮结束后的连接不算重连");
});

test("断线重连：换别的提示时 halt 停掉倒数，这一轮还在", () => {
  const time = fakeClock(), views: ReconnectView[] = [];
  const progress = new ReconnectProgress(time.clock, (view) => views.push(view));
  progress.waiting(2, 6, 2000);
  progress.halt();
  time.advance(5000);
  assert.equal(views.length, 1);
  assert.deepEqual(progress.current, { retry: 2, limit: 6 });
});

test("断线重连：正在连的那一次显示已等几秒，可以停止", () => {
  // 对端不回应时一次尝试要等到超时（约 20 秒），期间提示层要有进度和“停止重连”。
  const time = fakeClock(), views: ReconnectView[] = [];
  const progress = new ReconnectProgress(time.clock, (view) => views.push(view));
  assert.equal(progress.attempting(), false, "第一次连接不显示重连进度");
  assert.deepEqual(views, []);
  progress.waiting(5, 6, 16_000);
  time.advance(16_000);
  assert.deepEqual(views.at(-1), { kind: "waiting", retry: 5, limit: 6, seconds: 0 });
  assert.equal(progress.attempting(), true);
  assert.deepEqual(views.at(-1), { kind: "attempting", retry: 5, limit: 6, seconds: 0 });
  time.advance(12_500);
  assert.deepEqual(views.at(-1), { kind: "attempting", retry: 5, limit: 6, seconds: 12 });
  assert.equal(time.pending, 1, "倒数和计时共用一个定时器");
  progress.finish();
  const shown = views.length;
  time.advance(10_000);
  assert.equal(views.length, shown);
  assert.equal(time.pending, 0);
});

test("连接诊断：会话关掉以后仍带上它的断线与重试记录", () => {
  // 2026-12-23 实测的问题：重试用完后会话已关，诊断里只有“(none)”。
  const ended = [
    { atMs: Date.UTC(2026, 11, 23, 8, 0, 0), phase: "ended", detail: "kind=NetworkLost code=- detail=connection reset" },
    { atMs: Date.UTC(2026, 11, 23, 8, 0, 0, 5), phase: "retry-wait", detail: "retry=6 delay=30000ms" },
    { atMs: Date.UTC(2026, 11, 23, 8, 0, 31), phase: "failed", detail: "" },
  ];
  const text = lifecycleReport(null, ended);
  assert.match(text, /^desktop session lifecycle: \(no session\)\n\nlast ended desktop session lifecycle:\n/);
  assert.ok(text.includes("2026-12-23T08:00:00.005Z  retry-wait  retry=6 delay=30000ms"), text);
  assert.ok(text.includes("kind=NetworkLost"), text);
  // 重新连上以后两段都在：当前会话在前。
  const both = lifecycleReport([{ atMs: Date.UTC(2026, 11, 23, 8, 1, 0), phase: "connected", detail: "size=1280x800" }], ended);
  assert.ok(both.indexOf("connected") < both.indexOf("retry-wait"), both);
  assert.equal(lifecycleReport([], null), "desktop session lifecycle:\n(none)");
  assert.equal(lifecycleReport(null, []), "desktop session lifecycle: (no session)");
});
