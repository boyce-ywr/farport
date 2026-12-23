// 远程桌面里不碰界面的那部分：键位表与按键去向、二进制包的解析与编码、等比缩放的换算。
// 只用标准的 JS 值类型，不引用 DOM 和 Tauri，`npm test` 直接在 Node 里跑它的测试。

/** `KeyboardEvent.code`（物理键位）→ 扫描码（Set 1）。第二项为真表示带 E0 前缀。只发键位，字符由远端的键盘布局和输入法决定。 */
export const scancodes: Record<string, readonly [number, boolean]> = (() => {
  const table: Record<string, readonly [number, boolean]> = {};
  const plain: [string, number][] = [
    ["Escape", 0x01], ["Minus", 0x0c], ["Equal", 0x0d], ["Backspace", 0x0e], ["Tab", 0x0f], ["BracketLeft", 0x1a], ["BracketRight", 0x1b], ["Enter", 0x1c], ["ControlLeft", 0x1d],
    ["Semicolon", 0x27], ["Quote", 0x28], ["Backquote", 0x29], ["ShiftLeft", 0x2a], ["Backslash", 0x2b], ["Comma", 0x33], ["Period", 0x34], ["Slash", 0x35], ["ShiftRight", 0x36],
    ["NumpadMultiply", 0x37], ["AltLeft", 0x38], ["Space", 0x39], ["CapsLock", 0x3a], ["NumLock", 0x45], ["ScrollLock", 0x46],
    ["Numpad7", 0x47], ["Numpad8", 0x48], ["Numpad9", 0x49], ["NumpadSubtract", 0x4a], ["Numpad4", 0x4b], ["Numpad5", 0x4c], ["Numpad6", 0x4d], ["NumpadAdd", 0x4e],
    ["Numpad1", 0x4f], ["Numpad2", 0x50], ["Numpad3", 0x51], ["Numpad0", 0x52], ["NumpadDecimal", 0x53], ["IntlBackslash", 0x56], ["F11", 0x57], ["F12", 0x58],
    ["KanaMode", 0x70], ["IntlRo", 0x73], ["Convert", 0x79], ["NonConvert", 0x7b], ["IntlYen", 0x7d],
  ];
  for (const [code, value] of plain) table[code] = [value, false];
  // 数字行 1–9、0；三排字母；F1–F10：扫描码各自连续。
  "1234567890".split("").forEach((digit, index) => { table[`Digit${digit}`] = [0x02 + index, false]; });
  "QWERTYUIOP".split("").forEach((letter, index) => { table[`Key${letter}`] = [0x10 + index, false]; });
  "ASDFGHJKL".split("").forEach((letter, index) => { table[`Key${letter}`] = [0x1e + index, false]; });
  "ZXCVBNM".split("").forEach((letter, index) => { table[`Key${letter}`] = [0x2c + index, false]; });
  for (let index = 0; index < 10; index += 1) table[`F${index + 1}`] = [0x3b + index, false];
  const extended: [string, number][] = [
    ["NumpadEnter", 0x1c], ["ControlRight", 0x1d], ["NumpadDivide", 0x35], ["PrintScreen", 0x37], ["AltRight", 0x38], ["Home", 0x47], ["ArrowUp", 0x48], ["PageUp", 0x49],
    ["ArrowLeft", 0x4b], ["ArrowRight", 0x4d], ["End", 0x4f], ["ArrowDown", 0x50], ["PageDown", 0x51], ["Insert", 0x52], ["Delete", 0x53], ["MetaLeft", 0x5b], ["MetaRight", 0x5c], ["ContextMenu", 0x5d],
  ];
  for (const [code, value] of extended) table[code] = [value, true];
  return table;
})();

/**
 * 0.1.13 以前播放缓冲默认 100 ms，而设置是整份保存的，存下来的 "100" 分不出是不是用户自己选的。
 * 实测 100 ms 时声音比画面多晚约 40 ms，所以没有改过标记的旧设置把 "100" 换成新默认；之后用户再选 100 会连同标记一起保存，不再改动。
 */
export function reviseDesktopLatency(stored: Record<string, unknown>, fallback: string): Record<string, unknown> {
  if (stored.desktopLatencyRevised === true) return stored;
  return { ...stored, ...(stored.desktopLatency === "100" ? { desktopLatency: fallback } : {}), desktopLatencyRevised: true };
}

/** 桌面有焦点时由 Farport 自己处理的前缀组合键（Ctrl+Alt 加一个键）。 */
export type LocalAction = "fullscreen" | "release" | "close" | "ctrlAltDel";
const prefixActions: Record<string, LocalAction> = { KeyF: "fullscreen", Escape: "release", KeyW: "close", End: "ctrlAltDel" };
/** Windows 版已有的 Ctrl+Alt 组合键（折叠侧栏、Agent、切换标签），桌面有焦点时照常留在本地。 */
const appShortcuts = new Set(["KeyS", "KeyJ", "ArrowLeft", "ArrowRight", "Digit1", "Digit2", "Digit3", "Digit4", "Digit5", "Digit6", "Digit7", "Digit8", "Digit9"]);

export interface KeyInput { code: string; ctrl: boolean; alt: boolean; /** AltGr：欧洲键盘布局里它表现为 Ctrl+Alt，不能当成前缀组合键。 */ altGraph: boolean; meta: boolean }
export type KeyRoute = { to: "remote"; scancode: number; extended: boolean } | { to: "action"; action: LocalAction } | { to: "local" };

/**
 * 桌面有焦点时一个按键去哪里：
 *
 * | 按键 | 去向 |
 * | --- | --- |
 * | 普通键，以及带 Ctrl、Alt、Shift 的组合 | 远端，只发扫描码 |
 * | Ctrl+Alt+F / Esc / W | 本地：全屏 / 释放键盘 / 关闭 |
 * | Ctrl+Alt+End | 本地动作：向远端发 Ctrl+Alt+Del（真正的 Ctrl+Alt+Del 被本机系统截走，到不了这里） |
 * | Ctrl+Alt+S、J、←、→、1–9 | 本地：Farport 已有的快捷键 |
 * | Win、Alt+Tab、Alt+Esc | 默认本地，主动捕获时由原生层转发 |
 * | Ctrl+Alt+Del | 始终本地；工具栏或 Ctrl+Alt+End 发给远端 |
 * | PrintScreen | 本地 |
 * | AltGr 组合 | 远端（左 Ctrl 加右 Alt 原样发过去，不当成前缀） |
 */
export function routeKey(key: KeyInput): KeyRoute {
  const prefix = key.ctrl && key.alt && !key.altGraph;
  if (prefix && prefixActions[key.code]) return { to: "action", action: prefixActions[key.code] };
  if (prefix && appShortcuts.has(key.code)) return { to: "local" };
  if ((prefix && key.code === "Delete") || (key.alt && !key.ctrl && ["Tab", "Escape"].includes(key.code))) return { to: "local" };
  if (key.meta || key.code === "MetaLeft" || key.code === "MetaRight" || key.code === "PrintScreen") return { to: "local" };
  const entry = scancodes[key.code];
  return entry ? { to: "remote", scancode: entry[0], extended: entry[1] } : { to: "local" };
}

/** 工具栏“发送按键”里的组合：按顺序按下，再逆序松开。 */
export const keySequences = {
  ctrlAltDel: ["ControlLeft", "AltLeft", "Delete"], ctrlShiftEsc: ["ControlLeft", "ShiftLeft", "Escape"],
  altTab: ["AltLeft", "Tab"], altShiftTab: ["AltLeft", "ShiftLeft", "Tab"], altEsc: ["AltLeft", "Escape"], altF4: ["AltLeft", "F4"],
  win: ["MetaLeft"], ctrlEsc: ["ControlLeft", "Escape"], winR: ["MetaLeft", "KeyR"], winD: ["MetaLeft", "KeyD"], winE: ["MetaLeft", "KeyE"], winL: ["MetaLeft", "KeyL"],
  winTab: ["MetaLeft", "Tab"], winX: ["MetaLeft", "KeyX"], winShiftS: ["MetaLeft", "ShiftLeft", "KeyS"], printScreen: ["PrintScreen"], winSpace: ["MetaLeft", "Space"],
} satisfies Record<string, string[]>;
export type KeySequence = keyof typeof keySequences;

// ---- 发往后端的输入：每条记录 8 字节，前面是 4 字节会话号（格式见 rdp-core/src/wire.rs） ----

export type InputRecord = [kind: number, flags: number, a: number, b: number];
export const keyRecord = (scancode: number, extended: boolean, pressed: boolean): InputRecord => [1, (pressed ? 1 : 0) | (extended ? 2 : 0), scancode, 0];
export const moveRecord = (x: number, y: number): InputRecord => [2, 0, x, y];
/** `button` 与 `MouseEvent.button` 一致：0 左、1 中、2 右、3 后退、4 前进。 */
export const buttonRecord = (button: number, pressed: boolean): InputRecord => [3, pressed ? 1 : 0, button, 0];
/** `delta` 以 120 为一格，正数向上或向右。 */
export const wheelRecord = (horizontal: boolean, delta: number): InputRecord => [4, horizontal ? 1 : 0, Math.max(-32768, Math.min(32767, Math.round(delta))) & 0xffff, 0];
export const releaseAllRecord = (): InputRecord => [5, 0, 0, 0];
export const ackRecord = (sequence: number): InputRecord => [7, 0, sequence & 0xffff, (sequence >>> 16) & 0xffff];
export function committedText(text: string): InputRecord[] {
  const result: InputRecord[] = [];
  for (const character of text) {
    const value = character.codePointAt(0)!;
    if (value >= 0xd800 && value <= 0xdfff) continue;
    result.push([6, 1, value & 0xffff, value >>> 16], [6, 0, value & 0xffff, value >>> 16]);
  }
  return result;
}
/** 一个组合键的记录：依次按下，逆序松开。不认识的键位忽略。 */
export function sequenceRecords(codes: string[]): InputRecord[] {
  const keys = codes.map((code) => scancodes[code]).filter((entry): entry is readonly [number, boolean] => entry !== undefined);
  return [...keys.map(([scancode, extended]) => keyRecord(scancode, extended, true)), ...[...keys].reverse().map(([scancode, extended]) => keyRecord(scancode, extended, false))];
}

export function encodeBatch(session: number, records: InputRecord[]): Uint8Array {
  const bytes = new Uint8Array(4 + records.length * 8), view = new DataView(bytes.buffer);
  view.setUint32(0, session, true);
  records.forEach(([kind, flags, a, b], index) => {
    const at = 4 + index * 8;
    view.setUint8(at, kind); view.setUint8(at + 1, flags); view.setUint16(at + 2, a & 0xffff, true); view.setUint16(at + 4, b & 0xffff, true);
  });
  return bytes;
}

/** 浏览器的滚轮增量换成 RDP 的滚动量（120 为一格）。`mode` 是 `WheelEvent.deltaMode`：0 像素（一格 100）、1 行（一格 3 行）、2 页。向下滚的增量为正，RDP 里向上为正。 */
export function wheelUnits(delta: number, mode: number): number { return -delta * (mode === 1 ? 40 : mode === 2 ? 120 : 1.2); }

export class Wheel {
  private remainder = [0, 0];
  records(x: number, y: number, mode: number, shift: boolean): InputRecord[] {
    const result: InputRecord[] = [];
    const sideways = shift && x === 0;
    const deltas = [sideways ? 0 : wheelUnits(y, mode), -wheelUnits(sideways ? y : x, mode)];
    deltas.forEach((delta, axis) => {
      const total = this.remainder[axis] + delta;
      let units = Math.max(-32768, Math.min(32767, Math.trunc(total)));
      this.remainder[axis] = total - Math.trunc(total);
      while (units !== 0) {
        const part = Math.max(-240, Math.min(240, units));
        result.push(wheelRecord(axis === 1, part));
        units -= part;
      }
    });
    return result;
  }
}

// ---- 后端发来的二进制包（格式见 rdp-core/src/frame.rs） ----

export interface FrameRect { x: number; y: number; width: number; height: number; /** 这个矩形的像素在包里的起始位置；每像素 4 字节，B、G、R、0。 */ offset: number }
export interface FramePacket { sequence: number; full: boolean; width: number; height: number; rects: FrameRect[] }

/** 解析帧包头与矩形表，并核对每个矩形都在帧缓冲内、像素数据没有超出包长。包尾允许有多余的填充。不合法时返回 null。 */
export function parseFrame(bytes: Uint8Array): FramePacket | null {
  if (bytes.length < 16 || bytes[0] !== 1) return null;
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const count = view.getUint16(2, true), width = view.getUint16(8, true), height = view.getUint16(10, true);
  if (width === 0 || height === 0 || bytes.length < 16 + count * 8) return null;
  const rects: FrameRect[] = [];
  let offset = 16 + count * 8;
  for (let index = 0; index < count; index += 1) {
    const at = 16 + index * 8;
    const rect = { x: view.getUint16(at, true), y: view.getUint16(at + 2, true), width: view.getUint16(at + 4, true), height: view.getUint16(at + 6, true), offset };
    if (rect.width === 0 || rect.height === 0 || rect.x + rect.width > width || rect.y + rect.height > height) return null;
    offset += rect.width * rect.height * 4;
    if (offset > bytes.length) return null;
    rects.push(rect);
  }
  return { sequence: view.getUint32(4, true), full: (bytes[1] & 1) === 1, width, height, rects };
}

export type PointerPacket = { kind: "default" } | { kind: "hidden" } | { kind: "bitmap"; width: number; height: number; hotspotX: number; hotspotY: number; /** 未预乘的 RGBA。 */ rgba: Uint8Array };
export function parsePointer(bytes: Uint8Array): PointerPacket | null {
  if (bytes.length < 4 || bytes[0] !== 2) return null;
  if (bytes[1] === 0) return { kind: "default" };
  if (bytes[1] === 1) return { kind: "hidden" };
  if (bytes[1] !== 2 || bytes.length < 12) return null;
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const width = view.getUint16(4, true), height = view.getUint16(6, true);
  if (width === 0 || height === 0 || width > 384 || height > 384 || bytes.length < 12 + width * height * 4) return null;
  return { kind: "bitmap", width, height, hotspotX: view.getUint16(8, true), hotspotY: view.getUint16(10, true), rgba: bytes.subarray(12, 12 + width * height * 4) };
}

// ---- 等比缩放 ----

export interface Placement { x: number; y: number; width: number; height: number }
/** 远端画面在容器里的位置（同一种像素单位）。`fit`：等比缩放到正好放下并居中；`actual`：1:1 居中，放不下时裁掉四周。 */
export function place(containerWidth: number, containerHeight: number, remoteWidth: number, remoteHeight: number, mode: "fit" | "actual"): Placement {
  if (remoteWidth <= 0 || remoteHeight <= 0 || containerWidth <= 0 || containerHeight <= 0) return { x: 0, y: 0, width: 0, height: 0 };
  const scale = mode === "actual" ? 1 : Math.min(containerWidth / remoteWidth, containerHeight / remoteHeight);
  const width = Math.round(remoteWidth * scale), height = Math.round(remoteHeight * scale);
  return { x: Math.floor((containerWidth - width) / 2), y: Math.floor((containerHeight - height) / 2), width, height };
}
/** 容器里的一个点换成远端桌面的像素坐标；落在画面外的贴到最近的边上。 */
export function toRemote(x: number, y: number, placement: Placement, remoteWidth: number, remoteHeight: number): [number, number] {
  if (placement.width <= 0 || placement.height <= 0) return [0, 0];
  const clamp = (value: number, limit: number) => Math.max(0, Math.min(limit - 1, Math.floor(value)));
  return [clamp(((x - placement.x) * remoteWidth) / placement.width, remoteWidth), clamp(((y - placement.y) * remoteHeight) / placement.height, remoteHeight)];
}
/** 请求远端用的分辨率：和后端同一套规整（200–8192，宽为偶数）。 */
export function remoteSize(width: number, height: number): [number, number] {
  const clamp = (value: number) => Math.max(200, Math.min(8192, Math.round(value)));
  return [clamp(width) & ~1, clamp(height)];
}

// ---- 显示 ----

/** 截图的默认文件名：`Farport-主机名-年月日-时分秒.png`，去掉 Windows 文件名里不能用的字符。 */
export function screenshotName(hostName: string, at: Date): string {
  const safe = hostName.replace(/[\\/:*?"<>|\u0000-\u001f]/g, "_").replace(/[. ]+$/, "").slice(0, 60) || "desktop";
  const pad = (value: number) => String(value).padStart(2, "0");
  return `Farport-${safe}-${at.getFullYear()}${pad(at.getMonth() + 1)}${pad(at.getDate())}-${pad(at.getHours())}${pad(at.getMinutes())}${pad(at.getSeconds())}.png`;
}

/** 两次统计之间每帧的平均上屏耗时（毫秒，一位小数）。这段时间没有新帧时为 null。 */
export function averageMs(totalMs: number, frames: number, previous: { totalMs: number; frames: number }): number | null {
  const count = frames - previous.frames;
  return count > 0 ? Math.round(((totalMs - previous.totalMs) / count) * 10) / 10 : null;
}

export function formatRate(kbps: number): string { return kbps >= 1000 ? `${(kbps / 1000).toFixed(kbps >= 10000 ? 0 : 1)} Mbps` : `${Math.round(kbps)} kbps`; }
/** 指纹两位一组，大写，冒号隔开，每 16 组换一行，方便核对。 */
export function formatFingerprint(sha256: string): string {
  const pairs = sha256.toUpperCase().match(/.{1,2}/g) ?? [];
  const lines: string[] = [];
  for (let index = 0; index < pairs.length; index += 16) lines.push(pairs.slice(index, index + 16).join(":"));
  return lines.join("\n");
}

// ---- 断线重连与连接记录 ----

/** 定时器的来源。界面用 `Date.now` 和 `window.setInterval`，测试用假时钟。 */
export interface Clock { now(): number; every(callback: () => void, ms: number): unknown; cancel(handle: unknown): void }
/** 提示层上重连的两种画面：等下一次（倒数）、正在连（已等几秒）。 */
export interface ReconnectView { kind: "waiting" | "attempting"; retry: number; limit: number; seconds: number }

/**
 * 一轮断线重连：现在是第几次、最多几次，以及提示层上每秒刷新一次的秒数。
 * 只有一个定时器。提示层换成别的内容之前要先 `halt()`，否则下一秒它又把重连画面盖回去。
 */
export class ReconnectProgress {
  private timer: unknown = null;
  /** 第几次、最多几次。不在重连时为 null。 */
  current: { retry: number; limit: number } | null = null;
  private clock: Clock;
  private render: (view: ReconnectView) => void;
  constructor(clock: Clock, render: (view: ReconnectView) => void) { this.clock = clock; this.render = render; }

  /** 断线了，`delayMs` 后做第 `retry` 次：马上显示一次，之后每秒倒数。 */
  waiting(retry: number, limit: number, delayMs: number) {
    this.halt();
    const current = { retry, limit: Math.max(retry, limit) }, until = this.clock.now() + delayMs;
    this.current = current;
    this.tick(() => ({ kind: "waiting", ...current, seconds: Math.max(0, Math.ceil((until - this.clock.now()) / 1000)) }));
  }

  /** 开始连接。在一轮重连里时显示“正在第 k 次，已等几秒”并返回 true；普通的连接返回 false，什么都不显示。 */
  attempting(): boolean {
    this.halt();
    const current = this.current;
    if (!current) return false;
    const started = this.clock.now();
    this.tick(() => ({ kind: "attempting", ...current, seconds: Math.max(0, Math.floor((this.clock.now() - started) / 1000)) }));
    return true;
  }

  /** 这一轮结束（连上、失败、用户停止、会话关闭）：停掉定时器，返回刚才是第几次；不在重连时返回 null。 */
  finish(): { retry: number; limit: number } | null {
    this.halt();
    const current = this.current;
    this.current = null;
    return current;
  }

  /** 只停定时器，这一轮还算数。 */
  halt() {
    if (this.timer === null) return;
    this.clock.cancel(this.timer);
    this.timer = null;
  }

  private tick(view: () => ReconnectView) {
    const show = () => this.render(view());
    show();
    this.timer = this.clock.every(show, 1000);
  }
}

/** 会话的连接记录一条（见核心的 `LifecycleEntry`）。 */
export interface LifecycleEntry { atMs: number; phase: string; detail: string }

/**
 * “复制连接诊断”里的连接记录。`current` 是正在用的会话（没有会话时为 null），`ended` 是最近关掉的那个会话关掉前的记录。
 * 自动重连用完、用户停止重连之后会话已经关了，这时断线和重试的经过只在 `ended` 里。
 */
export function lifecycleReport(current: LifecycleEntry[] | null, ended: LifecycleEntry[] | null): string {
  const lines = (log: LifecycleEntry[]) => log.map((entry) => `${new Date(entry.atMs).toISOString()}  ${entry.phase}  ${entry.detail}`).join("\n") || "(none)";
  const parts = [current === null ? "desktop session lifecycle: (no session)" : `desktop session lifecycle:\n${lines(current)}`];
  if (ended !== null && ended.length > 0) parts.push(`last ended desktop session lifecycle:\n${lines(ended)}`);
  return parts.join("\n\n");
}
