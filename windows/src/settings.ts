import { reviseDesktopLatency } from "./desktop-core";
/** 界面偏好，保存在本机 WebView 存储里；键名与 Mac 版 UserDefaults 一致，便于对照。 */
const defaults = {
  appearance: "system" as "system" | "dark" | "light",
  fontName: "Cascadia Mono",
  fontSize: 14,
  /** 本机终端打开方式："" 为普通终端，Windows 上只有 herdr。 */
  localEntryMultiplexer: "" as "" | "herdr",
  automaticallyInsertAttachments: true,
  automaticallyReconnectSSH: true,
  confirmMultilinePaste: true,
  terminalClipboardWritePolicy: "ask" as "ask" | "allow" | "deny",
  terminalClipboardReadAllowed: false,
  desktopClipboard: "auto" as "auto" | "ask" | "off",
  desktopAudio: "local" as "local" | "remote" | "off",
  /** 本机播放缓冲（毫秒）。0.1.14 起默认 60，见 desktop-core.ts 的 reviseDesktopLatency。 */
  desktopLatency: "60",
  desktopLatencyRevised: true,
  /** 远程桌面连上之后意外断开时自动重连。 */
  desktopReconnect: true,
  showHiddenFiles: false,
  /** 文件区（右侧分栏）跟随聚焦终端报告的当前目录（需要 Shell 发出 OSC 7）。 */
  followTerminalDirectory: false,
  allowHTMLScriptsByDefault: false,
  /** 超过 30 秒的传输或 Shell 命令结束时发系统通知。 */
  notifyLongTasks: false,
  checkUpdatesOnLaunch: true,
  sidebarCollapsed: false,
  /** 在应用附着的 tmux 里，右键改发给 tmux（显示 tmux 自己的菜单）；Shift+右键仍是普通菜单。 */
  useTmuxContextMenu: false,
};
export type Settings = typeof defaults;

function load(): Settings {
  try { return { ...defaults, ...reviseDesktopLatency(JSON.parse(localStorage.getItem("farport.settings") ?? "{}"), defaults.desktopLatency) }; } catch { return { ...defaults }; }
}
export const settings: Settings = load();
// 旧版本单独保存的字号。
const legacy = Number(localStorage.getItem("farport.fontSize"));
if (legacy >= 8 && legacy <= 32 && !localStorage.getItem("farport.settings")) settings.fontSize = legacy;

const listeners: (() => void)[] = [];
export function onSettings(listener: () => void) { listeners.push(listener); }
export function saveSettings(change: Partial<Settings> = {}) {
  Object.assign(settings, change);
  localStorage.setItem("farport.settings", JSON.stringify(settings));
  applyAppearance();
  listeners.forEach((listener) => listener());
}

export function isLight(): boolean {
  return settings.appearance === "light" || (settings.appearance === "system" && window.matchMedia("(prefers-color-scheme: light)").matches);
}
export function applyAppearance() { document.documentElement.dataset.theme = isLight() ? "light" : "dark"; }
window.matchMedia("(prefers-color-scheme: light)").addEventListener("change", () => { applyAppearance(); listeners.forEach((listener) => listener()); });

/** 长任务提醒：窗口在前台且正看着它时不打扰。首次使用时请求系统通知权限。 */
export async function notifyLongTask(title: string, body: string) {
  if (!settings.notifyLongTasks) return;
  try {
    const { isPermissionGranted, requestPermission, sendNotification } = await import("@tauri-apps/plugin-notification");
    if (!(await isPermissionGranted()) && (await requestPermission()) !== "granted") return;
    sendNotification({ title, body });
  } catch { /* 通知不可用时忽略 */ }
}

export const hostColors: Record<string, [string, string]> = {
  mint: ["青绿", "#35d6d6"], blue: ["蓝色", "#4a9eff"], green: ["绿色", "#5fcf70"], orange: ["橙色", "#ff9f43"], yellow: ["黄色", "#f5cf3d"],
  red: ["红色", "#ff6b6b"], pink: ["粉色", "#ff7eb6"], purple: ["紫色", "#b384f5"], indigo: ["靛蓝", "#7582f5"], gray: ["灰色", "#9aa0a8"],
};
export const hostColor = (name: unknown) => (hostColors[String(name)] ?? hostColors.mint)[1];
