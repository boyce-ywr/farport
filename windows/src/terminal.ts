import { Channel, invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { getCurrentWebviewWindow } from "@tauri-apps/api/webviewWindow";
import { open as pickFiles } from "@tauri-apps/plugin-dialog";
import { createComposer, type Composer } from "./composer";
import { FitAddon } from "@xterm/addon-fit";
import { SearchAddon } from "@xterm/addon-search";
import { Terminal, type IMarker } from "@xterm/xterm";
import "@xterm/xterm/css/xterm.css";
import { connectPreferred, openPlain } from "./connect";
import { Desktop } from "./desktop";
import { followDirectory, openPath } from "./files";
import { failure, t } from "./i18n";
import { hostColor, isLight, notifyLongTask, onSettings, saveSettings, settings } from "./settings";
import { host, hooks, state, type Target } from "./state";
import { ask, clear, dialog, formatSize, h, menu, promptText, toast } from "./ui";

interface Destination { kind: "local" | "host" | "container"; label: string; container: string; user: string; docker: string; [key: string]: unknown }
interface AttachmentItem { path?: string; name: string; data?: string }
interface Pane {
  target: Target; terminal: Terminal; fit: FitAddon; search: SearchAddon; element: HTMLElement; session: number | null; exited: boolean;
  /** 本次连接建立的时间、连续自动重连次数、待执行的重连计时器。 */
  started: number; retries: number; timer: number | null;
  /** 待执行的自动重连的时刻（毫秒时间戳）；连接事件记录（时间、事件、退出状态），用于诊断。 */
  retryAt: number; events: string[];
  /** 上一条已结束命令的缓冲区标记（Shell 报告 OSC 133 时才有）。 */
  lastCommand?: { command?: IMarker; column?: number; output?: IMarker; end?: IMarker };
  /** Shell 经 OSC 7 报告的当前目录；没有报告时为空。 */
  cwd: string;
  /** 首次目录报告里的主机名；之后主机名不同的报告（嵌套 SSH、容器）不采信。 */
  cwdHost: string | null;
  /** 用户输入世代：每次真实输入加一，用于判断上传期间是否有新输入。 */
  inputs: number;
  /** 用户已确认的容器去向（JSON），未变化时不再询问。 */
  confirmed: string;
  /** 终端程序写剪贴板（OSC 52）：ask 为每次询问。 */
  clipboard: "ask" | "allow";
  /** 最近一次没有写入剪贴板的程序请求（终端在后台，或被拒绝）。 */
  heldClipboard?: string;
  /** 窗格底部的可视化输入框。 */
  composer?: Composer;
}
/** 终端标签有若干分栏；远程桌面标签没有分栏（`panes` 为空、`focused` 不可用），整页是一个桌面。 */
interface Tab { id: number; root: HTMLElement; panes: Pane[]; focused: Pane; desktop?: Desktop }

const tabs: Tab[] = [];
/** 当前标签是终端标签时返回它；桌面标签或没有标签时为 null。只对终端有意义的操作都先过这里。 */
const term = (): Tab | null => (active && !active.desktop ? active : null);
const terminalTabs = () => tabs.filter((tab) => !tab.desktop);
const fontFamily = () => `"${settings.fontName}", "Cascadia Mono", Consolas, "Microsoft YaHei Mono", monospace`;

/** 调整全部终端的字号；delta 为 0 时恢复默认。 */
function zoom(delta: number) { saveSettings({ fontSize: delta === 0 ? 14 : Math.min(32, Math.max(8, settings.fontSize + delta)) }); }

/** 设置变化后应用到已打开的终端。 */
function applySettings() {
  for (const tab of tabs) for (const pane of tab.panes) {
    pane.terminal.options.fontSize = settings.fontSize; pane.terminal.options.fontFamily = fontFamily(); pane.terminal.options.theme = currentTheme();
    fitPane(pane);
  }
}

const posixPath = /(?:~\/|\/)[^\s"'`<>|;:()[\]{}，。、]*[^\s"'`<>|;:()[\]{}，。、.,]/g, windowsPath = /[A-Za-z]:\\[^\s"'<>|]*[^\s"'<>|.,]/g;

/** 终端输出里的绝对路径可按住 Ctrl 点击打开。 */
function pathLinks(pane: Pane) {
  pane.terminal.registerLinkProvider({
    provideLinks(y, callback) {
      const line = pane.terminal.buffer.active.getLine(y - 1);
      if (!line) { callback(undefined); return; }
      // 字符串下标 → 列号（宽字符占两列）。
      let text = "";
      const columns: number[] = [];
      for (let column = 0; column < line.length; column++) {
        const cell = line.getCell(column);
        if (!cell || cell.getWidth() === 0) continue;
        const chars = cell.getChars() || " ";
        for (let index = 0; index < chars.length; index++) columns.push(column);
        text += chars;
      }
      const local = pane.target.kind === "local";
      const links = [...text.matchAll(local ? windowsPath : posixPath)].filter((match) => match[0].length >= 3 && !match[0].startsWith("//")).map((match) => ({
        text: match[0],
        range: { start: { x: columns[match.index] + 1, y }, end: { x: columns[match.index + match[0].length - 1] + 1, y } },
        decorations: { pointerCursor: true, underline: true },
        activate: (event: MouseEvent, path: string) => {
          if (!event.ctrlKey) return;
          void openPath(pane.target.kind === "ssh" ? pane.target.hostId : null, path, pane.target.kind === "ssh" && pane.target.attach !== undefined);
        },
      }));
      callback(links.length > 0 ? links : undefined);
    },
  });
}

/** 输出里的 http/https 链接：点击后确认，再用默认浏览器打开。 */
function urlLinks(pane: Pane) {
  pane.terminal.registerLinkProvider({
    provideLinks(y, callback) {
      const line = pane.terminal.buffer.active.getLine(y - 1);
      if (!line) { callback(undefined); return; }
      let text = "";
      const columns: number[] = [];
      for (let column = 0; column < line.length; column++) {
        const cell = line.getCell(column);
        if (!cell || cell.getWidth() === 0) continue;
        const chars = cell.getChars() || " ";
        for (let index = 0; index < chars.length; index++) columns.push(column);
        text += chars;
      }
      const links = [...text.matchAll(/https?:\/\/[^\s"'<>`，。、）)\]]+[^\s"'<>`，。、）)\].,;:!?]/g)].map((match) => ({
        text: match[0],
        range: { start: { x: columns[match.index] + 1, y }, end: { x: columns[match.index + match[0].length - 1] + 1, y } },
        decorations: { pointerCursor: true, underline: true },
        activate: async (_event: MouseEvent, url: string) => {
          if (await ask(t("在浏览器中打开链接？"), url, t("打开"))) void invoke("open_url", { url }).catch((error) => toast(failure(error), "error"));
          pane.terminal.focus();
        },
      }));
      callback(links.length > 0 ? links : undefined);
    },
  });
}

/** 终端里的程序（tmux、herdr、Zellij、vim 等）通过 OSC 52 请求写入剪贴板。只在该窗格有焦点时处理；读取请求一律忽略。 */
const clipboardReads = new WeakMap<Pane, number>();
function programClipboard(tab: Tab, pane: Pane) {
  pane.terminal.parser.registerOscHandler(52, (data) => {
    const payload = data.slice(data.indexOf(";") + 1);
    const foreground = document.hasFocus() && active === tab && tab.focused === pane && !document.querySelector(".overlay");
    // 读取请求：仅在设置中允许、且该终端在前台有焦点时，回传文本剪贴板。
    if (payload === "?") {
      // 限频：同一终端每秒最多回应一次读取请求，超出的忽略。
      const now = Date.now(), last = clipboardReads.get(pane) ?? 0;
      if (settings.terminalClipboardReadAllowed && foreground && pane.session !== null && now - last >= 1000) {
        clipboardReads.set(pane, now);
        const session = pane.session, selection = data.slice(0, data.indexOf(";")) || "c";
        void invoke<string>("clipboard_text").then((text) => {
          const bytes = new TextEncoder().encode(text);
          let binary = ""; for (let index = 0; index < bytes.length; index += 0x8000) binary += String.fromCharCode(...bytes.subarray(index, index + 0x8000));
          void invoke("term_write", { id: session, data: `\x1b]52;${selection};${btoa(binary)}\x07` });
        });
      }
      return true;
    }
    if (payload.length > 1400000) return true;
    let text: string;
    try { text = new TextDecoder("utf-8", { fatal: true }).decode(Uint8Array.from(atob(payload), (char) => char.charCodeAt(0))); } catch { return true; }
    if (text === "") return true;
    // 终端不在前台时不写剪贴板：暂存最近一次请求，用户可在该终端的右键菜单里“允许并复制刚才的内容”。
    if (!document.hasFocus() || active !== tab || tab.focused !== pane || document.querySelector(".overlay")) { pane.heldClipboard = text; renderBar(); return true; }
    void (async () => {
      if (settings.terminalClipboardWritePolicy === "deny") { pane.heldClipboard = text; toast(t("终端程序请求写入剪贴板，已按设置禁止。可在终端右键菜单里复制刚才的内容。")); return; }
      if (settings.terminalClipboardWritePolicy === "ask" && pane.clipboard === "ask") {
        const choice = await dialog(t("允许终端程序写入剪贴板？"), [h("p", null, t("“{0}”中的程序请求把 {1} 个字符写入 Windows 剪贴板。", title(pane.target), text.length))],
          [{ label: t("拒绝"), value: "deny" }, { label: t("仅这一次"), value: "once" }, { label: t("此终端始终允许"), value: "allow", kind: "primary" }]);
        if (choice === "allow") pane.clipboard = "allow";
        if (choice !== "allow" && choice !== "once") { pane.heldClipboard = text; pane.terminal.focus(); return; }
      }
      pane.heldClipboard = undefined;
      await navigator.clipboard.writeText(text).catch(() => {});
      toast(t("已复制 {0} 个字符（来自终端程序）。", text.length));
      pane.terminal.focus();
    })();
    return true;
  });
}
let active: Tab | null = null;
let nextTab = 0;
let bar: HTMLElement, stage: HTMLElement, empty: HTMLElement;

const lightTheme = {
  background: "#ffffff", foreground: "#1f2328", cursor: "#0a8f8f", selectionBackground: "#b6e3e3",
  black: "#24292f", red: "#cf222e", green: "#116329", yellow: "#7d4e00", blue: "#0969da", magenta: "#8250df", cyan: "#1b7c83", white: "#6e7781",
  brightBlack: "#57606a", brightRed: "#a40e26", brightGreen: "#1a7f37", brightYellow: "#633c01", brightBlue: "#218bff", brightMagenta: "#a475f9", brightCyan: "#3192aa", brightWhite: "#8c959f",
};
const currentTheme = () => (isLight() ? lightTheme : theme);
const theme = {
  background: "#17181a", foreground: "#e6e6e6", cursor: "#35d6d6", selectionBackground: "#2b5f66",
  black: "#1d1f21", red: "#f2777a", green: "#99cc99", yellow: "#ffcc66", blue: "#6699cc", magenta: "#cc99cc", cyan: "#66cccc", white: "#d3d0c8",
  brightBlack: "#747369", brightRed: "#f2777a", brightGreen: "#99cc99", brightYellow: "#ffcc66", brightBlue: "#6699cc", brightMagenta: "#cc99cc", brightCyan: "#66cccc", brightWhite: "#f2f0ec",
};

function title(target: Target): string {
  if (target.kind === "local" && target.attach) return `${t("此电脑")} · ${target.attach.label ?? target.attach.session}`;
  if (target.kind === "local") return state.shells.find((shell) => shell.id === target.shell)?.title ?? target.shell;
  const name = host(target.hostId)?.name ?? t("未知主机");
  if (target.label) return `${name} · ${target.label}`;
  return target.attach ? `${name} · ${target.attach.label ?? target.attach.session}` : name;
}

/** 记录连接事件，最多保留 40 条。 */
function record(pane: Pane, event: string) {
  const now = new Date(), pad = (value: number) => String(value).padStart(2, "0");
  pane.events.push(`${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())} ${pad(now.getHours())}:${pad(now.getMinutes())}:${pad(now.getSeconds())}  ${event}`);
  if (pane.events.length > 40) pane.events.shift();
}

async function spawn(pane: Pane, automatic = false) {
  pane.exited = false;
  record(pane, automatic ? "auto-reconnect" : pane.events.length === 0 ? "connect" : "reconnect");
  if (pane.timer !== null) { clearTimeout(pane.timer); pane.timer = null; }
  if (!automatic) pane.retries = 0;
  pane.started = Date.now();
  const output = new Channel<ArrayBuffer | number[] | string>();
  output.onmessage = (message) => {
    if (!(message instanceof ArrayBuffer)) {
      const code = typeof message === "object" && message !== null ? Number((message as unknown as { exit: number }).exit) : -1;
      pane.exited = true; pane.session = null;
      record(pane, `exit status=${code === 4294967295 ? "255 (0xFFFFFFFF)" : code}`);
      // 自动重连：只在 ssh 报告连接层面的失败（退出码 255；Windows 版 OpenSSH 为 0xFFFFFFFF）、且这次连接已稳定超过 30 秒时进行；刚连上就断开多半是认证问题，不重试。
      const stable = Date.now() - pane.started > 30000;
      if (stable) pane.retries = 0;
      const agentTab = pane.target.kind === "ssh" && pane.target.agent !== undefined && pane.target.agent.action !== "shell" && !pane.target.attach;
      if (pane.target.kind === "ssh" && !agentTab && (code === 255 || code === 4294967295) && settings.automaticallyReconnectSSH && stable && pane.retries < 4) {
        const seconds = [2, 5, 10, 30][pane.retries];
        pane.retries += 1;
        pane.terminal.write(`\r\n\x1b[90m[${t("连接已断开，{0} 秒后自动重连（第 {1} 次）；按 Enter 立即重连，按 Esc 暂停自动重连", seconds, pane.retries)}]\x1b[0m\r\n`);
        pane.retryAt = Date.now() + seconds * 1000;
        pane.timer = window.setTimeout(() => { pane.timer = null; if (pane.exited) void spawn(pane, true); }, seconds * 1000);
        statusChanged();
      } else pane.terminal.write(`\r\n\x1b[90m[${agentTab ? t("Agent 已结束。按 Enter 在同一目录打开普通终端（不会重新执行启动或恢复命令）") : t("连接已结束，按 Enter 重新连接")}]\x1b[0m\r\n`);
      renderBar(); statusChanged();
    } else pane.terminal.write(new Uint8Array(message as ArrayBuffer));
  };
  try {
    pane.session = await invoke<number>("term_spawn", { target: pane.target, cols: pane.terminal.cols, rows: pane.terminal.rows, output });
    // Agent 已放进独立的 tmux 会话：之后的重连只附着该会话，不重跑启动或恢复命令。
    const target = pane.target;
    if (target.kind === "ssh" && target.agent?.tmux && !target.attach) pane.target = { ...target, attach: { kind: "tmux", session: target.agent.tmux, create: false, label: target.label }, agent: { ...target.agent, tmux: undefined } };
  } catch (error) {
    pane.exited = true;
    record(pane, "spawn failed");
    pane.terminal.write(`\r\n\x1b[31m${failure(error)}\x1b[0m\r\n\x1b[90m[${t("按 Enter 重试")}]\x1b[0m\r\n`);
  }
}

function fitPane(pane: Pane) { if (pane.element.offsetWidth > 0 && pane.element.offsetHeight > 0) pane.fit.fit(); }

function focus(tab: Tab, pane: Pane) {
  tab.focused = pane;
  for (const item of tab.panes) item.element.classList.toggle("focused", item === pane);
  pane.terminal.focus();
}

function createPane(tab: Tab, target: Target): Pane {
  const terminal = new Terminal({ fontFamily: fontFamily(), fontSize: settings.fontSize, cursorBlink: true, scrollback: 10000, theme: currentTheme(), allowProposedApi: true });
  const fit = new FitAddon(), search = new SearchAddon();
  terminal.loadAddon(fit); terminal.loadAddon(search);
  const body = h("div", { class: "pane-body" });
  // 分栏标题栏（只有一个分栏时隐藏）：来源、最大化、关闭。
  const caption = h("span", { class: "pane-title" });
  const element = h("div", { class: "pane" }, h("div", { class: "pane-head" }, caption, h("div", { class: "spacer" }),
    h("button", { class: "icon", dataset: { action: "copy" }, title: t("复制"), onclick: () => { focus(tab, pane); copySelection(pane); } }, "⧉"),
    h("button", { class: "icon", dataset: { action: "paste" }, title: t("粘贴"), onclick: () => { focus(tab, pane); void invoke<string>("clipboard_text").then((text) => { if (text !== "") void pasteText(pane, text); else toast(t("剪贴板里没有文本。"), "error"); }); } }, "⎘"),
    h("button", { class: "icon", dataset: { action: "composer" }, title: `${t("展开 / 收起可视化输入框")} (Ctrl+Shift+I)`, onclick: () => { focus(tab, pane); pane.composer?.toggle(); } }, "✎"),
    h("button", { class: "icon", dataset: { action: "files" }, title: t("查看此会话的文件"), onclick: () => { state.selected = pane.target.kind === "ssh" ? pane.target.hostId : null; hooks.render(); hooks.show("files"); } }, "▤"),
    h("button", { class: "icon", title: t("最大化 / 还原当前分栏"), onclick: () => { focus(tab, pane); toggleMaximize(); } }, "⤢"),
    h("button", { class: "icon", title: t("关闭"), onclick: () => { focus(tab, pane); void closePane(); } }, "×")), body);
  const pane: Pane = { target, terminal, fit, search, element, session: null, exited: false, confirmed: "", clipboard: "ask", started: 0, retries: 0, timer: null, retryAt: 0, events: [], cwd: "", cwdHost: null, inputs: 0 };
  terminal.open(body);
  pane.composer = createComposer({
    key: () => { const target = pane.target; return target.kind === "ssh" ? `ssh:${target.hostId}:${target.attach ? `${target.attach.kind}:${target.attach.label ?? target.attach.session}` : ""}` : `local:${target.shell}:${target.attach?.session ?? ""}`; },
    connected: () => pane.session !== null && !pane.exited,
    send: (items, compose, enter) => attach(pane, items, pane.inputs, { compose, enter }),
    refit: () => requestAnimationFrame(() => fitPane(pane)),
    focusTerminal: () => terminal.focus(),
  });
  element.append(pane.composer.element);
  caption.textContent = `${target.kind === "ssh" ? "SSH" : "LOCAL"} · ${title(target)}`;
  terminal.onData((data) => {
    // 光标位置、设备属性等协议自动回包不算用户输入。
    if (!/^\x1b\[[\d;?>]*[Rcn]$/.test(data) && !/^\x1b\](1[01]|4);/.test(data)) pane.inputs += 1;
    if (pane.session !== null) void invoke("term_write", { id: pane.session, data });
    else if (pane.exited && data === "\r") {
      // Agent 标签结束后不重跑启动或恢复命令：改为在同一目录开普通 Shell。
      if (pane.target.kind === "ssh" && pane.target.agent && pane.target.agent.action !== "shell" && !pane.target.attach) pane.target = { kind: "ssh", hostId: pane.target.hostId, agent: { ...pane.target.agent, action: "shell", record: undefined }, label: pane.target.label };
      if (pane.timer === null) terminal.reset(); void spawn(pane);
    }
    else if (pane.exited && data === "\x1b" && pane.timer !== null) { clearTimeout(pane.timer); pane.timer = null; record(pane, "auto-reconnect paused"); terminal.write(`\x1b[90m[${t("已暂停自动重连，按 Enter 重新连接")}]\x1b[0m\r\n`); }
  });
  terminal.onBinary((data) => { if (pane.session !== null) void invoke("term_write_bytes", { id: pane.session, data: Array.from(data, (char) => char.charCodeAt(0)) }); });
  terminal.onResize(({ cols, rows }) => { if (pane.session !== null) void invoke("term_resize", { id: pane.session, cols, rows }); });
  terminal.attachCustomKeyEventHandler((event) => {
    if (event.type === "keydown" && event.ctrlKey && event.altKey && (["j", "arrowleft", "arrowright"].includes(event.key.toLowerCase()) || /^[1-9]$/.test(event.key))) return false;
    if (event.type !== "keydown" || !event.ctrlKey || event.altKey) return true;
    const key = event.key.toLowerCase();
    // Ctrl+V / Ctrl+Shift+V 交给浏览器产生 paste 事件，由下方统一处理文本、图片与文件。
    if (key === "v") return false;
    if (key === "c" && (event.shiftKey || terminal.hasSelection())) {
      copySelection(pane);
      event.preventDefault();
      return false;
    }
    if (event.shiftKey && ["t", "w", "d", "e", "f", "r", "p", "o", "n", "enter"].includes(key)) return false;
    if (!event.shiftKey && ["[", "]"].includes(key)) return false;
    if (!event.shiftKey && /^[1-7]$/.test(key)) return false;
    if (["=", "+", "-", "0"].includes(key)) return false;
    return true;
  });
  body.addEventListener("paste", (event) => {
    const files = [...(event.clipboardData?.files ?? [])];
    if (files.length === 0) {
      // 多行文本：粘贴前确认，避免其中的命令被立即执行。
      const text = event.clipboardData?.getData("text") ?? "";
      if (!settings.confirmMultilinePaste || !/[\r\n]/.test(text.replace(/[\r\n]+$/, ""))) return;
      event.preventDefault(); event.stopPropagation();
      void pasteText(pane, text);
      return;
    }
    event.preventDefault(); event.stopPropagation();
    // 输入世代在按下粘贴的那一刻记录：之后读剪贴板、编码图片期间的输入也算“上传期间有新输入”。
    const inputsAt = pane.inputs;
    void (async () => {
      const paths = await invoke<string[]>("clipboard_files");
      if (paths.length > 0) return attach(pane, paths.map((path) => ({ path, name: path.split(/[\\/]/).pop() ?? "file" })), inputsAt);
      const items = await Promise.all(files.map(async (file, index) => ({ name: file.name && file.name !== "image.png" ? file.name : `clipboard-${Date.now()}-${index + 1}.png`, data: await base64(file) })));
      return attach(pane, items, inputsAt);
    })();
  }, true);
  element.addEventListener("mousedown", (event) => {
    // 点在输入框里：只标记聚焦的分栏，不把键盘焦点交给终端。
    if (pane.composer?.element.contains(event.target as Node)) { tab.focused = pane; for (const item of tab.panes) item.element.classList.toggle("focused", item === pane); return; }
    focus(tab, pane);
  });
  // tmux 原生菜单：把右键的按下、拖动、松开原样作为 Meta+右键鼠标事件发给 tmux（对应 M-MouseDown3Pane），由 tmux 画菜单并处理选择。
  // Shift+右键回到普通菜单。tmux 没开 mouse 时收不到事件：征得同意后只为这个会话开启。
  let forwardedRightClick = false, suppressMenu = false;
  const cell = (event: MouseEvent) => {
    const screen = element.querySelector(".xterm-screen")!.getBoundingClientRect();
    return `${Math.max(1, Math.min(terminal.cols, Math.floor((event.clientX - screen.left) / (screen.width / terminal.cols)) + 1))};${Math.max(1, Math.min(terminal.rows, Math.floor((event.clientY - screen.top) / (screen.height / terminal.rows)) + 1))}`;
  };
  body.addEventListener("mousedown", (event) => {
    if (event.button !== 2 || !settings.useTmuxContextMenu || event.shiftKey || pane.target.attach?.kind !== "tmux" || pane.session === null || terminal.hasSelection()) return;
    event.preventDefault(); event.stopPropagation();
    if (terminal.modes.mouseTrackingMode !== "none") { forwardedRightClick = true; void invoke("term_write", { id: pane.session, data: `\x1b[<10;${cell(event)}M` }); return; }
    suppressMenu = true;
    const target = pane.target;
    void ask(t("为此会话启用 tmux mouse？"), t("tmux 原生菜单需要该会话开启 mouse。只修改这个会话，但共享该会话的其他客户端也会受到影响。"), t("启用")).then(async (yes) => {
      if (!yes || target.kind !== "ssh") return;
      try { await invoke("mux_action", { hostId: target.hostId, kind: "tmux", action: "mouse", session: target.attach!.session, pane: "", name: "" }); toast(t("已为此会话启用 tmux mouse，再次右键即可打开 tmux 菜单。")); } catch (error) { toast(failure(error), "error"); }
      terminal.focus();
    });
  }, true);
  body.addEventListener("mousemove", (event) => { if (forwardedRightClick && pane.session !== null) void invoke("term_write", { id: pane.session, data: `\x1b[<42;${cell(event)}M` }); }, true);
  window.addEventListener("mouseup", (event) => {
    if (!forwardedRightClick || event.button !== 2) return;
    if (pane.session !== null) void invoke("term_write", { id: pane.session, data: `\x1b[<10;${cell(event)}m` });
    // contextmenu 事件在 mouseup 之后才到：留到那时再清标记。
    setTimeout(() => { forwardedRightClick = false; }, 50);
  });
  // 右键菜单：复制、粘贴、全选、清除选择。
  body.addEventListener("contextmenu", (event) => {
    event.preventDefault();
    // tmux 原生菜单已由下方的按下 / 拖动 / 松开转发处理。
    if (forwardedRightClick || suppressMenu) { suppressMenu = false; return; }
    menu(event, [
      { label: t("复制"), disabled: !terminal.hasSelection() && pane.target.attach?.kind !== "tmux", action: () => copySelection(pane) },
      { label: t("粘贴"), action: () => void invoke<string>("clipboard_text").then((text) => { if (text !== "") void pasteText(pane, text); else toast(t("剪贴板里没有文本。")); }) },
      null,
      // 此终端的剪贴板：程序写入的许可，以及被暂存的请求。
      pane.heldClipboard !== undefined && { label: t("允许并复制刚才的内容（{0} 个字符）", pane.heldClipboard.length), action: () => {
        const held = pane.heldClipboard!; pane.heldClipboard = undefined;
        void navigator.clipboard.writeText(held).then(() => toast(t("已复制 {0} 个字符（来自终端程序）。", held.length)), () => toast(t("复制未生效，请重试。"), "error"));
      } },
      pane.heldClipboard !== undefined && { label: t("丢弃刚才的剪贴板请求"), action: () => { pane.heldClipboard = undefined; } },
      settings.terminalClipboardWritePolicy === "ask" && { label: pane.clipboard === "allow" ? t("此终端的程序写剪贴板：改回每次询问") : t("此终端的程序写剪贴板：始终允许"), action: () => { pane.clipboard = pane.clipboard === "allow" ? "ask" : "allow"; } },
      { label: t("复制上一条命令"), disabled: !pane.lastCommand?.command, action: () => copyCommand(pane, "command") },
      { label: t("复制上一条命令的输出"), disabled: !pane.lastCommand, action: () => copyCommand(pane, "output") },
      null,
      { label: t("全选"), action: () => terminal.selectAll() },
      { label: t("清除选择"), disabled: !terminal.hasSelection(), action: () => terminal.clearSelection() },
      null,
      { label: t("查找终端内容"), action: () => { focus(tab, pane); toggleSearch(); } },
      { label: t("最大化 / 还原当前分栏"), disabled: tab.panes.length < 2, action: () => { focus(tab, pane); toggleMaximize(); } },
    ]);
  });
  pathLinks(pane);
  urlLinks(pane);
  programClipboard(tab, pane);
  // Ctrl+滚轮缩放字号。
  body.addEventListener("wheel", (event) => { if (event.ctrlKey) { event.preventDefault(); event.stopPropagation(); zoom(event.deltaY < 0 ? 1 : -1); } }, { capture: true, passive: false });
  // OSC 133：Shell 明确报告命令开始（C）与结束（D）。超过 30 秒且用户没在看这个终端时提醒；不根据“停止输出”猜测完成。
  let commandStarted = 0;
  // 同时记下命令与输出在缓冲区里的位置（B：提示符结束、命令开始；C：输出开始；D：命令结束），用于“复制上一条命令 / 输出”。
  let current: { command?: IMarker; column?: number; output?: IMarker } = {};
  terminal.parser.registerOscHandler(133, (data) => {
    if (data.startsWith("B")) current = { command: terminal.registerMarker(0), column: terminal.buffer.active.cursorX };
    else if (data.startsWith("C")) current.output = terminal.registerMarker(0);
    else if (data.startsWith("D") && current.output) { pane.lastCommand = { ...current, end: terminal.registerMarker(0) }; current = {}; }
    if (data.startsWith("C")) commandStarted = Date.now();
    else if (data.startsWith("D") && commandStarted > 0) {
      const seconds = (Date.now() - commandStarted) / 1000;
      commandStarted = 0;
      if (seconds >= 30 && !(document.hasFocus() && state.view === "terminal" && active === tab)) void notifyLongTask(t("命令已结束"), `${title(pane.target)} · ${t("用时 {0} 秒", Math.round(seconds))}`);
    }
    return true;
  });
  // OSC 7：Shell 报告当前目录（file://主机/路径）。只接受绝对路径。
  terminal.parser.registerOscHandler(7, (data) => {
    try {
      const url = new URL(data);
      if (url.username !== "" || url.port !== "" || url.search !== "") return true;
      if (pane.cwdHost === null) pane.cwdHost = url.hostname; else if (url.hostname !== pane.cwdHost) return true;
      const path = decodeURIComponent(url.pathname);
      const value = pane.target.kind === "local" ? path.replace(/^\/([A-Za-z]:)/, "$1").replace(/\//g, "\\") : path;
      if (value !== pane.cwd && (value.startsWith("/") || /^[A-Za-z]:\\/.test(value))) {
        pane.cwd = value;
        if (settings.followTerminalDirectory && active === tab && tab.focused === pane) followDirectory(pane.target.kind === "ssh" ? pane.target.hostId : null, value);
      }
    } catch { /* 不是合法的目录报告 */ }
    return true;
  });
  new ResizeObserver(() => fitPane(pane)).observe(element);
  tab.panes.push(pane);
  return pane;
}

async function base64(file: File): Promise<string> {
  const bytes = new Uint8Array(await file.arrayBuffer());
  let text = "";
  for (let index = 0; index < bytes.length; index += 0x8000) text += String.fromCharCode(...bytes.subarray(index, index + 0x8000));
  return btoa(text);
}

/** 把附件送到终端所在机器或容器，并插入对端路径；不自动回车。 */
/** 复制本地选区，回读核对后给出回执。 */
function copySelection(pane: Pane) {
  const text = pane.terminal.getSelection();
  if (text === "") {
    // 没有本地选区：附着的是 tmux 时，读取 tmux 复制模式里的选区（不清除选区，不改 tmux 的剪贴板设置）。
    const target = pane.target;
    if (target.kind === "ssh" && target.attach?.kind === "tmux") {
      void invoke<string | null>("tmux_selection", { hostId: target.hostId, session: target.attach.session }).then(async (selection) => {
        if (!selection) {
          // 窗格里是容器或嵌套会话、而 tmux 没有开启 set-clipboard：程序发出的复制请求被 tmux 拦下了。经确认后为当前 tmux 服务开启。
          const [nested, accepted] = await invoke<[boolean, boolean]>("tmux_clipboard_relay", { hostId: target.hostId, session: target.attach!.session }).catch(() => [false, true] as [boolean, boolean]);
          if (nested && !accepted) {
            if (!await ask(t("允许 tmux 接收容器或嵌套会话中的复制？"), t("窗格程序运行在容器或嵌套会话中，它发出的复制请求（OSC 52）被 tmux 的 set-clipboard 设置拦截了。开启后只对当前运行的 tmux 服务生效，不修改配置文件；写入 Windows 剪贴板仍按“终端程序写剪贴板”的设置处理。"), t("开启"))) { pane.terminal.focus(); return; }
            try { await invoke("mux_action", { hostId: target.hostId, kind: "tmux", action: "clipboard", session: target.attach!.session, pane: "", name: "" }); toast(t("已开启；请在程序中重新选择文本后复制。")); }
            catch (error) { toast(`${t("无法修改 tmux 的 set-clipboard 设置：")}${failure(error)}`, "error"); }
            pane.terminal.focus();
            return;
          }
          toast(t("tmux 里没有选区。在 tmux 复制模式中选好内容后再复制，或按住 Shift 拖选使用本地选区。")); return;
        }
        await navigator.clipboard.writeText(selection);
        toast(t("已复制 tmux 选区（{0} 个字符）。", selection.length));
      }, (error) => toast(failure(error), "error"));
    } else toast(t("没有选中的内容。按住鼠标拖选后再复制；程序开启了鼠标模式时按住 Shift 拖选。"));
    return;
  }
  void navigator.clipboard.writeText(text).then(() => invoke<string>("clipboard_text")).then((saved) => {
    if (saved.replace(/\r\n/g, "\n") === text.replace(/\r\n/g, "\n")) { toast(t("已复制到 Windows 剪贴板。")); pane.terminal.clearSelection(); } else toast(t("复制未生效，请重试。"), "error");
  }, () => toast(t("复制未生效，请重试。"), "error"));
}

/** 命令级复制：依据 Shell 的 OSC 133 标记取上一条命令或它的输出；标记所在的行已滚出缓冲区时说明原因。 */
function copyCommand(pane: Pane, part: "command" | "output") {
  const last = pane.lastCommand, buffer = pane.terminal.buffer.active;
  const from = part === "command" ? last?.command : last?.output, to = part === "command" ? last?.output : last?.end;
  if (!from || !to || from.isDisposed || to.isDisposed || from.line < 0 || to.line < from.line) { toast(t("上一条命令的内容已不在终端缓冲区里。"), "error"); return; }
  const lines: string[] = [];
  for (let index = from.line; index < to.line || (part === "command" && index === to.line && index === from.line); index += 1) {
    const line = buffer.getLine(index);
    if (!line) break;
    const text = line.translateToString(true, part === "command" && index === from.line ? last!.column ?? 0 : 0);
    if (line.isWrapped && lines.length > 0) lines[lines.length - 1] += text; else lines.push(text);
  }
  const text = lines.join("\n").replace(/\s+$/, "");
  if (text === "") { toast(part === "command" ? t("上一条命令是空的。") : t("上一条命令没有输出。")); return; }
  if (text.length > 1024 * 1024) { toast(t("内容超过 1 MiB，未写入剪贴板。"), "error"); return; }
  void navigator.clipboard.writeText(text).then(() => toast(t("已复制 {0} 行。", lines.length)), () => toast(t("复制未生效，请重试。"), "error"));
}

/** 粘贴文本；多行内容按设置先确认。使用触发时的内容快照，确认期间剪贴板变化不影响。 */
async function pasteText(pane: Pane, text: string) {
  if (pane.session === null) return;
  const lines = text.replace(/[\r\n]+$/, "").split(/\r\n|\r|\n/);
  if (settings.confirmMultilinePaste && lines.length > 1) {
    const preview = lines.slice(0, 12).join("\n") + (lines.length > 12 ? `\n… ${t("另有 {0} 行", lines.length - 12)}` : "");
    const choice = await dialog(t("粘贴 {0} 行文本？", lines.length), [h("p", { class: "muted" }, t("多行内容粘贴后，其中的命令可能立即执行。")), h("pre", { class: "paste-preview mono" }, preview)],
      [{ label: t("取消"), value: "cancel" }, { label: t("粘贴"), value: "paste", kind: "primary" }]);
    if (choice !== "paste") { pane.terminal.focus(); return; }
  }
  pane.terminal.paste(text);
  pane.terminal.focus();
}

/** 主机级覆盖优先，否则跟随全局设置。 */
function autoInsert(pane: Pane): boolean {
  const policy = pane.target.kind === "ssh" ? host(pane.target.hostId)?.attachmentInsertion : undefined;
  return policy === "automatic" ? true : policy === "manual" ? false : settings.automaticallyInsertAttachments;
}

/** `composed`：由可视化输入框发起。附件上传后不直接插入路径，而是把 `compose(各项路径)` 的结果整段写入终端；这是用户明确点的发送，不做自动插入的输入保护。返回是否已写入终端。 */
export async function attach(pane: Pane, items: AttachmentItem[], inputsAt = pane.inputs, composed?: { compose: (paths: string[]) => string; enter: boolean }): Promise<boolean> {
  if (pane.session === null) { toast(t("终端已关闭。"), "error"); return false; }
  const session = pane.session;
  /** 把输入框的整段文本作为一次粘贴写入：tmux 窗格定向粘贴并核对指纹，其余经终端的粘贴通道（遵守括号粘贴模式），不弹多行确认。 */
  const deliver = async (text: string, destination?: Destination) => {
    const done = destination ? await invoke<boolean>("attach_insert", { id: session, destination, text }) : false;
    if (!done) pane.terminal.paste(text);
    if (composed?.enter) await invoke("term_write", { id: session, data: "\r" });
  };
  if (composed && items.length === 0) {
    try { await deliver(composed.compose([])); return true; }
    catch (error) { toast(failure(error), "error"); return false; }
  }
  // 保护：记录发起时的输入世代与所在标签；到上传完成为止有任何变化都不自动插入。
  const before = { inputs: inputsAt, tab: active };
  try {
    const destination = await invoke<Destination>("attach_destination", { id: session });
    const key = JSON.stringify(destination);
    if (destination.kind === "container" && pane.confirmed !== key) {
      const user = destination.user || t("容器默认用户");
      // 写明 Docker 连接、原窗格与接收用户，确认的是“这个窗格前台的这个容器”。
      const detail = [t("容器：{0}", destination.container), t("接收用户：{0}", user), t("主机：{0}", destination.label),
        destination.docker ? t("Docker 命令：{0}", [destination.docker, ...((destination.dockerArguments as string[] | undefined) ?? [])].join(" ")) : "",
        destination.pane ? t("原窗格：{0}", String(destination.pane).split("\t").slice(0, 3).join(" · ")) : ""].filter(Boolean).join("\n");
      if (!await ask(t("确认目标容器"), t("附件将写入窗格前台 Docker 进程所在容器的 /tmp 私有目录，并把容器内路径插入终端。") + `\n\n${detail}`, t("发送到容器"))) return false;
      pane.confirmed = key;
    }
    // 上传状态条：进度、取消；失败后可重试；完成后可清理本批附件。
    const batch = crypto.randomUUID(), where = destination.kind === "container" ? destination.container : destination.label;
    const label = h("span", null, t("正在发送 {0} 个附件到 {1}…", items.length, where)), fill = h("div"), buttons = h("div", { class: "actions" });
    const strip = h("div", { class: "toast sticky upload", dataset: { batch } }, h("div", { class: "grow" }, label, h("div", { class: "progress" }, fill)), buttons);
    const setButtons = (...list: HTMLElement[]) => buttons.replaceChildren(...list);
    setButtons(h("button", { dataset: { action: "cancel" }, onclick: () => { label.textContent = t("正在取消…"); void invoke("attach_cancel", { batch }); } }, t("取消")));
    document.getElementById("toasts")!.append(strip);
    const stop = await listen<{ batch: string; done: number; total: number }>("attach-progress", (event) => {
      if (event.payload.batch !== batch) return;
      fill.style.width = `${event.payload.total > 0 ? Math.min(100, (event.payload.done / event.payload.total) * 100).toFixed(1) : 100}%`;
      label.textContent = `${t("正在发送 {0} 个附件到 {1}…", items.length, where)} ${formatSize(event.payload.done)} / ${formatSize(event.payload.total)}`;
    });
    let sent: { text: string; inserted: boolean; directory: string; paths: string[] };
    try { sent = await invoke("attach_send", { id: session, destination, items, insert: false, batch }); }
    catch (error) {
      stop();
      strip.classList.add("error"); fill.style.width = "0";
      label.textContent = failure(error);
      // 输入框发起的上传失败：草稿和附件都还在输入框里，回那里再发；普通附件可直接重试。
      setButtons(...(composed ? [] : [h("button", { class: "primary", dataset: { action: "retry" }, onclick: () => { strip.remove(); void attach(pane, items); } }, t("重试"))]), h("button", { onclick: () => strip.remove() }, t("关闭")));
      return false;
    }
    stop();
    fill.style.width = "100%";
    // 清理本批附件：删除这次上传的专用目录（本机原路径直接插入时没有可清理的内容）。
    const cleanButton = () => sent.directory !== "" && h("button", { dataset: { action: "clean" }, title: sent.directory, onclick: async () => {
      if (!await ask(t("清理本批附件？"), t("将删除这次上传的附件目录。已经插入终端的路径会失效，Agent 之后读不到这些文件。") + `\n\n${sent.directory}`, t("清理"), true)) return;
      try { await invoke("attach_cleanup", { id: pane.session ?? session, destination, directory: sent.directory }); strip.remove(); toast(t("已清理本批附件。")); }
      catch (error) { toast(failure(error), "error"); }
    } }, t("清理本批附件"));
    const closeButton = () => h("button", { onclick: () => strip.remove() }, t("关闭"));
    if (composed) {
      const finish = (message: string) => { label.textContent = message; setButtons(...[cleanButton(), closeButton()].filter((item): item is HTMLButtonElement => item !== false)); };
      if (pane.session !== session) { strip.classList.add("error"); finish(t("终端在上传期间已重新连接，没有发送。草稿已保留。")); return false; }
      try { await deliver(composed.compose(sent.paths), destination); }
      catch (error) { strip.classList.add("error"); finish(failure(error)); return false; }
      finish(composed.enter ? t("已发送到终端并回车。") : t("已发送到终端，未自动回车。"));
      setTimeout(() => { if (!strip.matches(":hover")) strip.remove(); }, 8000);
      return true;
    }
    const owner = tabs.find((tab) => tab.panes.includes(pane));
    const reason = !autoInsert(pane) ? "" : pane.inputs !== before.inputs ? t("上传期间有新的输入")
      : (!owner || active !== owner || owner.focused !== pane || before.tab !== owner || state.view !== "terminal") ? t("已切换到别的终端或页面")
      : !document.hasFocus() ? t("窗口不在前台") : document.querySelector(".overlay") ? t("有对话框打开") : null;
    if (reason === null && pane.session === session) {
      const done = await invoke<boolean>("attach_insert", { id: session, destination, text: sent.text });
      if (!done) await invoke("term_write", { id: session, data: sent.text });
      label.textContent = t("附件已校验并插入路径，未自动回车。");
      setButtons(...[cleanButton(), closeButton()].filter((item): item is HTMLButtonElement => item !== false));
      // 没有需要处理的事时，状态条稍后自动收起。
      setTimeout(() => { if (!strip.matches(":hover")) strip.remove(); }, 8000);
      pane.terminal.focus();
      return true;
    }
    {
      // 手动插入：只上传并校验，等用户点“插入原终端”；插入前再次核对去向没有变化。
      const why = pane.session !== session ? t("终端在上传期间已重新连接") : reason ?? "";
      strip.id = "attachment-pending";
      label.textContent = (why !== "" ? `${t("未自动插入：{0}。", why)} ` : "") + t("附件已上传并校验：{0}", sent.text.trim());
      setButtons(...[
        h("button", { class: "primary", onclick: async () => {
          try {
            if (pane.session !== session) {
              // 连接已重建：附件仍在原位置。重新确认去向没有变化，再由用户确认插入。
              if (pane.session === null || !tabs.some((tab) => tab.panes.includes(pane))) throw new Error(t("原终端已关闭，未插入。附件仍保留在目标位置。"));
              const again = await invoke<Destination>("attach_destination", { id: pane.session });
              if (again.kind !== destination.kind || again.container !== destination.container || again.label !== destination.label) throw new Error(t("重新连接后终端的去向已变化，未插入。"));
              if (!await ask(t("终端已重新连接"), t("附件是在上一次连接时上传的，文件仍在原位置。确认把路径插入重新连接后的终端？") + `\n\n${sent.text.trim()}`, t("插入"))) return;
              await invoke("term_write", { id: pane.session, data: sent.text });
              strip.remove();
              pane.terminal.focus();
              return;
            }
            const done = await invoke<boolean>("attach_insert", { id: session, destination, text: sent.text });
            if (!done) await invoke("term_write", { id: session, data: sent.text });
            strip.remove();
            pane.terminal.focus();
          } catch (error) { toast(failure(error), "error"); }
        } }, t("插入原终端")), cleanButton(), closeButton()].filter((item): item is HTMLButtonElement => item !== false));
    }
  } catch (error) { toast(failure(error), "error"); }
  return false;
}

function renderBar() {
  clear(bar);
  for (const tab of tabs) {
    if (tab.desktop) { bar.append(desktopTabElement(tab, tab.desktop)); continue; }
    const position = tabs.indexOf(tab), target = tab.focused.target;
    const tabMenu = (event: MouseEvent) => menu(event, [
      { label: t("重新连接"), action: () => void reconnect(tab.focused) },
      { label: t("定位终端当前目录"), action: () => { select(tab); void revealDirectory(); } },
      { label: t("复制连接诊断"), action: () => void invoke<string>("diagnostics", { hostId: target.kind === "ssh" ? target.hostId : null }).then((text) => navigator.clipboard.writeText(`${text}\n\nconnection events (this terminal):\n${tab.focused.events.join("\n") || "(none)"}`)).then(() => toast(t("已复制连接诊断（不含密码与密钥内容）。")), (error) => toast(failure(error), "error")) },
      { label: t("查看此会话的文件"), action: () => { state.selected = target.kind === "ssh" ? target.hostId : null; hooks.render(); hooks.show("files"); } },
      null,
      { label: t("移到最前"), disabled: position === 0, action: () => { tabs.splice(position, 1); tabs.unshift(tab); renderBar(); } },
      { label: t("移到最后"), disabled: position === tabs.length - 1, action: () => { tabs.splice(position, 1); tabs.push(tab); renderBar(); } },
      null,
      { label: t("关闭标签"), action: () => void closeTab(tab) },
      { label: t("关闭其他标签"), disabled: tabs.length < 2, action: async () => { const others = tabs.filter((other) => other !== tab); if (await confirmClose(others.flatMap((other) => other.panes))) for (const other of others) await closeTab(other, true); } },
    ]);
    bar.append(h("div", { class: `tab ${tab === active ? "active" : ""}`, oncontextmenu: tabMenu, style: `--mark:${target.kind === "ssh" ? hostColor(host(target.hostId)?.color) : "var(--muted)"}`,
      dataset: { tab: String(tab.id) },
      onmousedown: (event: MouseEvent) => { if (event.button === 1) { event.preventDefault(); void closeTab(tab); } else if (event.button === 0) { select(tab); tabDrag = { tab, x: event.clientX, active: false }; } } },
      h("span", { class: "host-mark" }),
      h("span", { class: "tab-title" }, title(tab.focused.target) + (tab.panes.length > 1 ? ` (${tab.panes.length})` : "")),
      h("button", { class: "tab-close", title: t("关闭标签"), onmousedown: (event: MouseEvent) => event.stopPropagation(), onclick: () => void closeTab(tab) }, "×")));
  }
  const selected = host(state.selected);
  bar.append(
    h("button", { class: "icon", id: "new-tab", title: `${t("新建标签")} (Ctrl+Shift+T)`, onclick: () => void connectPreferred(state.selected), oncontextmenu: (event: MouseEvent) => menu(event, [
      selected ? { label: t("新建当前主机终端"), action: () => void connectPreferred(selected.id) } : false,
      selected ? { label: t("连接普通终端"), action: () => openPlain(selected.id) } : false,
      { label: t("新建本机终端"), action: () => void connectPreferred(null) },
      settings.localEntryMultiplexer !== "" && { label: t("新建本机普通终端"), action: () => openPlain(null) },
      selected && null,
      selected && { label: t("打开远程桌面…"), action: () => openDesktop(selected.id) },
    ]) }, "+"),
    h("button", { class: "icon", id: "all-tabs", disabled: tabs.length === 0, title: t("全部标签"), onclick: () => void allTabsDialog() }, "▾"),
    h("div", { class: "spacer" }),
    h("span", { class: "muted" }, selected ? selected.name : t("本机终端")),
    h("button", { id: "split-right", disabled: !term(), title: "Ctrl+Shift+D", onclick: () => void split("row"), oncontextmenu: (event: MouseEvent) => splitMenu(event, "row") }, t("左右分屏")),
    h("button", { id: "split-down", disabled: !term(), title: "Ctrl+Shift+E", onclick: () => void split("column"), oncontextmenu: (event: MouseEvent) => splitMenu(event, "column") }, t("上下分屏")),
    h("button", { id: "workspaces", onclick: (event: MouseEvent) => workspaceMenu(event) }, t("工作区")),
    h("button", { id: "reveal-directory", disabled: !term(), onclick: () => void revealDirectory() }, t("定位目录")),
    h("button", { id: "find-in-terminal", disabled: !term(), title: "Ctrl+Shift+F", onclick: () => toggleSearch() }, t("查找")),
    h("button", { id: "snippets", disabled: !term(), onclick: () => void snippetsDialog() }, t("常用命令…")),
    h("button", { id: "send-attachment", disabled: !term(), title: t("右键可选择发送文件夹"), onclick: () => void chooseAttachments(), oncontextmenu: (event: MouseEvent) => menu(event, [{ label: t("发送附件"), action: () => void chooseAttachments() }, { label: t("发送文件夹"), action: () => void chooseAttachments(true) }]) }, t("发送附件")));
  empty.style.display = tabs.length === 0 ? "" : "none";
}

/** 手动重连。普通 Shell 仍在运行时先确认：重连会结束其中正在运行的程序；tmux 等会话只是重新附着。 */
async function reconnect(pane: Pane) {
  if (pane.session !== null && !pane.target.attach && !await ask(t("重新连接这个终端？"), t("当前 Shell 和其中正在运行的程序会结束，然后重新建立连接。"), t("重新连接"), true)) { pane.terminal.focus(); return; }
  if (pane.session !== null) { void invoke("term_kill", { id: pane.session }); pane.session = null; }
  pane.terminal.reset();
  void spawn(pane);
}

/** 终端内容查找栏：Enter 下一个，Shift+Enter 上一个，Esc 关闭。 */
function toggleSearch() {
  const current = term();
  if (!current) return;
  const pane = current.focused, existing = pane.element.querySelector(".search-bar");
  if (existing) { existing.remove(); pane.search.clearDecorations(); pane.terminal.focus(); return; }
  const options = { decorations: { matchOverviewRuler: "#888888", activeMatchColorOverviewRuler: "#35d6d6", matchBackground: "#5a5a2a", activeMatchBackground: "#1f7a7a" } };
  const input = h("input", { type: "search", placeholder: t("搜索终端内容"), id: "terminal-search", onkeydown: (event: KeyboardEvent) => {
    event.stopPropagation();
    if (event.key === "Escape") toggleSearch();
    else if (event.key === "Enter") { if (event.shiftKey) pane.search.findPrevious(input.value, options); else pane.search.findNext(input.value, options); }
  }, oninput: () => pane.search.findNext(input.value, { ...options, incremental: true }) });
  pane.element.append(h("div", { class: "search-bar" }, input,
    h("button", { class: "icon", title: "Shift+Enter", onclick: () => pane.search.findPrevious(input.value, options) }, "↑"),
    h("button", { class: "icon", title: "Enter", onclick: () => pane.search.findNext(input.value, options) }, "↓"),
    h("button", { class: "icon", onclick: () => toggleSearch() }, "×")));
  input.focus();
}

interface Snippet { id: string; name: string; command: string; tags: string; hostId: string }
/** “全部标签”面板：搜索、切换、关闭。 */
async function allTabsDialog() {
  const list = h("div", { class: "snippets" });
  const filter = h("input", { type: "search", placeholder: t("搜索标签"), id: "all-tabs-search", oninput: () => draw() });
  let close: (value: string | null) => void = () => {};
  const draw = () => {
    const needle = filter.value.trim().toLowerCase();
    const shown = tabs.filter((tab) => !needle || tabTitle(tab).toLowerCase().includes(needle) || tab.panes.some((pane) => title(pane.target).toLowerCase().includes(needle)));
    list.replaceChildren(...shown.map((tab) => h("div", { class: "snippet", dataset: { tab: tabTitle(tab) } },
      h("div", { class: "agent-text" }, h("strong", null, tabTitle(tab)), tab === active && h("span", { class: "badge" }, t("当前")),
        h("div", { class: "muted" }, tab.desktop ? `RDP · ${tab.desktop.statusItems().slice(1, 3).join(" · ")}` : `${tab.focused.target.kind === "ssh" ? "SSH" : "LOCAL"} · ${t("{0} 个分栏", tab.panes.length)}${tab.panes.some((pane) => pane.exited) ? ` · ${t("连接已结束")}` : ""}`)),
      h("button", { class: "primary", dataset: { action: "switch" }, onclick: () => { close("switch"); select(tab); } }, t("切换")),
      h("button", { class: "danger-text", dataset: { action: "close" }, onclick: async () => { await closeTab(tab); if (tabs.length === 0) close("empty"); else draw(); } }, t("关闭")))),
      shown.length === 0 ? h("p", { class: "muted" }, t("没有匹配的标签。")) : "");
  };
  draw();
  await dialog(t("全部标签"), [filter, list], [{ label: t("关闭"), value: "close" }], (panel, closer) => { panel.classList.add("wide"); close = closer; filter.focus(); });
  if (active) focusTab(active);
}

/** 常用命令：只保存手动添加的单行命令，插入终端后不回车。 */
async function snippetsDialog() {
  const current = term();
  if (!current) return;
  const pane = current.focused, hostId = pane.target.kind === "ssh" ? pane.target.hostId : "local";
  let snippets: Snippet[] = (() => { try { return JSON.parse(localStorage.getItem("farport.snippets") ?? "[]"); } catch { return []; } })();
  const save = () => localStorage.setItem("farport.snippets", JSON.stringify(snippets));
  const list = h("div", { class: "snippets" });
  const filter = h("input", { type: "search", placeholder: t("搜索名称、标签或命令"), id: "snippet-search", oninput: () => draw() });
  let insert: string | null = null, close: (value: string | null) => void = () => {};
  const draw = () => {
    const needle = filter.value.trim().toLowerCase();
    const shown = snippets.filter((item) => (item.hostId === "" || item.hostId === hostId) && (!needle || [item.name, item.tags, item.command].some((value) => value.toLowerCase().includes(needle))));
    list.replaceChildren(...shown.map((item) => h("div", { class: "snippet", dataset: { name: item.name } },
      h("div", { class: "agent-text" }, h("strong", null, item.name), item.tags !== "" && h("span", { class: "badge" }, item.tags), h("div", { class: "muted mono" }, item.command)),
      h("button", { class: "primary", onclick: () => { insert = item.command; close("insert"); } }, t("插入终端，不回车")),
      h("button", { dataset: { action: "edit" }, onclick: () => { editing = item.id; name.value = item.name; command.value = item.command; tags.value = item.tags; scope.value = item.hostId; saveButton.textContent = t("保存修改"); name.focus(); } }, t("编辑")),
      h("button", { class: "danger-text", onclick: () => { snippets = snippets.filter((other) => other.id !== item.id); save(); draw(); } }, t("删除")))),
      shown.length === 0 ? h("p", { class: "muted" }, t("还没有保存的命令。")) : "");
  };
  const name = h("input", { type: "text", placeholder: t("名称"), id: "snippet-name" }), command = h("input", { type: "text", class: "mono", placeholder: t("单行命令"), spellcheck: "false", id: "snippet-command" }), tags = h("input", { type: "text", placeholder: t("标签") });
  const scope = h("select", null, h("option", { value: "" }, t("全部主机与本机")), h("option", { value: hostId }, title(pane.target)));
  let editing: string | null = null;
  const saveButton = h("button", { id: "snippet-save", onclick: () => {
        if (!name.value.trim() || !command.value.trim() || /[\r\n]/.test(command.value)) { toast(t("请填写名称和单行命令。"), "error"); return; }
        const next = { id: editing ?? crypto.randomUUID(), name: name.value.trim(), command: command.value.trim(), tags: tags.value.trim(), hostId: scope.value };
        snippets = editing ? snippets.map((item) => (item.id === editing ? next : item)) : [...snippets, next]; save();
        editing = null; saveButton.textContent = t("保存");
        name.value = ""; command.value = ""; tags.value = ""; draw();
      } }, t("保存"));
  draw();
  await dialog(t("常用命令"), [filter, list,
    h("div", { class: "section" }, h("div", { class: "section-title" }, t("新建或编辑命令")), h("div", { class: "row" }, name, tags, scope), h("div", { class: "row" }, command, saveButton)),
    h("p", { class: "muted" }, t("只保存手动添加的单行命令，不记录终端输入。请勿保存密码。插入后需自行回车。"))],
    [{ label: t("关闭"), value: "close" }], (panel, closer) => { panel.classList.add("wide"); close = closer; filter.focus(); });
  // 插入前复查：原终端仍然连接着，且仍是打开对话框时的那个分栏。
  if (insert !== null) {
    if (pane.session === null || pane.exited) toast(t("终端未连接，没有插入命令。"), "error");
    else if (active?.focused !== pane) toast(t("当前分栏已变化，没有插入命令。"), "error");
    else await invoke("term_write", { id: pane.session, data: insert });
  }
  pane.terminal.focus();
}

/** 分栏布局：叶子是该标签分栏列表里的下标；分支记录方向、第一栏占比（未调整过为 null）和两个子节点。 */
type LayoutNode = number | { direction: "row" | "column"; ratio: number | null; children: [LayoutNode, LayoutNode] };
interface Snapshot { title: string; updated: number; tabs: Target[][]; layouts?: (LayoutNode | null)[] }

/** 读出一个标签当前的分栏布局。 */
function tabLayout(tab: Tab): LayoutNode | null {
  const walk = (element: Element | null): LayoutNode | null => {
    if (!element) return null;
    if (element.classList.contains("pane")) { const index = tab.panes.findIndex((pane) => pane.element === element); return index < 0 ? null : index; }
    if (!element.classList.contains("split")) return null;
    const [first, , second] = [...element.children] as HTMLElement[];
    const a = walk(first), b = walk(second);
    if (a === null || b === null) return null;
    const match = /^0 0 ([\d.]+)%/.exec(first.style.flex);
    return { direction: element.classList.contains("column") ? "column" : "row", ratio: match ? Number(match[1]) / 100 : null, children: [a, b] };
  };
  return walk(tab.root.firstElementChild);
}
const leftmost = (node: LayoutNode): number => (typeof node === "number" ? node : leftmost(node.children[0]));
const leaves = (node: LayoutNode): number[] => (typeof node === "number" ? [node] : node.children.flatMap(leaves));

/** 按保存的布局恢复一个标签：方向、比例与原来一致。布局缺失或与目标数量对不上时，退回依次左右分屏。 */
async function restoreTab(targets: Target[], layout: LayoutNode | null | undefined) {
  const valid = targets.filter((target) => target.kind === "local" || host(target.hostId));
  if (valid.length === 0) return;
  const pause = () => new Promise((resolve) => setTimeout(resolve, 150));
  const usable = layout !== null && layout !== undefined && valid.length === targets.length && [...leaves(layout)].sort((a, b) => a - b).join() === targets.map((_, index) => index).join();
  if (!usable) {
    openTerminal(valid[0]);
    for (const target of valid.slice(1)) { await pause(); await split("row", target); }
    return;
  }
  openTerminal(targets[leftmost(layout)]);
  const tab = active!;
  const build = async (node: LayoutNode, pane: Pane) => {
    if (typeof node === "number") return;
    await pause();
    if (!tab.panes.includes(pane)) return;
    select(tab); focus(tab, pane);
    const added = await split(node.direction, targets[leftmost(node.children[1])]);
    if (!added) return;
    const container = pane.element.parentElement as HTMLElement, [first, , second] = [...container.children] as HTMLElement[];
    if (node.ratio !== null && first && second) { first.style.flex = `0 0 ${(node.ratio * 100).toFixed(2)}%`; second.style.flex = "1 1 0"; }
    await build(node.children[0], pane);
    await build(node.children[1], added);
  };
  await build(layout, tab.focused);
  requestAnimationFrame(() => tab.panes.forEach(fitPane));
}
const loadSnapshots = (): Snapshot[] => { try { return JSON.parse(localStorage.getItem("farport.workspaces") ?? "[]"); } catch { return []; } };

/** 工作区：保存当前标签与分栏的连接目标，之后在空窗口恢复。只恢复连接，不重放命令；Agent 启动项恢复为普通终端。 */
function workspaceMenu(event: MouseEvent) {
  const snapshots = loadSnapshots();
  // 自动保存的上一次工作区排在最前。
  try { const last = JSON.parse(localStorage.getItem("farport.lastWorkspace") ?? "null") as Snapshot | null; if (last && last.tabs.length > 0) snapshots.unshift({ ...last, title: t("上次的工作区") }); } catch { /* 忽略损坏的记录 */ }
  const store = (next: Snapshot[]) => localStorage.setItem("farport.workspaces", JSON.stringify(next));
  const strip = (target: Target): Target => (target.kind === "ssh" ? { kind: "ssh", hostId: target.hostId, attach: target.attach ? { ...target.attach, create: false } : undefined } : { kind: "local", shell: target.shell, attach: target.attach ? { ...target.attach, create: false } : undefined });
  menu(event, [
    { label: t("保存当前工作区…"), disabled: terminalTabs().length === 0, action: async () => {
      const name = await promptText(t("保存当前工作区…"), t("名称"), new Date().toLocaleString());
      if (!name) return;
      store([{ title: name, updated: Date.now(), tabs: terminalTabs().map((tab) => tab.panes.map((pane) => strip(pane.target))), layouts: terminalTabs().map(tabLayout) }, ...loadSnapshots().filter((item) => item.title !== name)].slice(0, 20));
      toast(t("已保存工作区“{0}”。", name));
    } },
    null,
    ...(snapshots.length === 0 ? [{ label: t("还没有保存的工作区") }] : snapshots.map((snapshot) => ({ label: `${snapshot.title} · ${snapshot.tabs.reduce((count, panes) => count + panes.length, 0)}`, action: async () => {
      if (tabs.length > 0) { toast(t("请先关闭现有终端，再在空窗口恢复布局。"), "error"); return; }
      for (const [index, panes] of snapshot.tabs.entries()) await restoreTab(panes, snapshot.layouts?.[index]);
    } }))),
    snapshots.length > 0 && null,
    snapshots.length > 0 && { label: t("清除保存的工作区"), danger: true, action: () => { store([]); localStorage.removeItem("farport.lastWorkspace"); } },
  ]);
}

/** 侧栏“添加本机分屏”：在当前标签旁分出一个本机 Shell；没有标签时新开一个。 */
export function splitLocal() {
  hooks.show("terminal");
  if (!term()) { openTerminal({ kind: "local", shell: state.shell }); return; }
  void split("row", { kind: "local", shell: state.shell });
}

function select(tab: Tab) {
  active = tab;
  for (const item of tabs) item.root.style.display = item === tab ? "" : "none";
  // 桌面标签在后台时不收帧，切回前台先来一次整帧。
  for (const item of tabs) item.desktop?.setVisible(item === tab && state.view === "terminal");
  renderBar();
  statusListener();
  requestAnimationFrame(() => { tab.panes.forEach(fitPane); focusTab(tab); });
}

function focusTab(tab: Tab) { if (tab.desktop) tab.desktop.focus(); else focus(tab, tab.focused); }
function tabTitle(tab: Tab): string { return tab.desktop ? tab.desktop.title : title(tab.focused.target) + (tab.panes.length > 1 ? ` (${tab.panes.length})` : ""); }

/** 标签栏上的桌面标签：标题前的小圆点表示连接状态。 */
function desktopTabElement(tab: Tab, desktop: Desktop): HTMLElement {
  const position = tabs.indexOf(tab);
  const tabMenu = (event: MouseEvent) => menu(event, [
    { label: t("重新连接"), action: () => void desktop.open() },
    { label: t("弹出窗口"), disabled: !desktop.connected, action: () => void desktop.popOut() },
    { label: t("复制连接诊断"), action: () => void desktop.copyDiagnostics() },
    null,
    { label: t("移到最前"), disabled: position === 0, action: () => { tabs.splice(position, 1); tabs.unshift(tab); renderBar(); } },
    { label: t("移到最后"), disabled: position === tabs.length - 1, action: () => { tabs.splice(position, 1); tabs.push(tab); renderBar(); } },
    null,
    { label: t("关闭标签"), action: () => void closeTab(tab) },
  ]);
  return h("div", { class: `tab desktop-tab ${tab === active ? "active" : ""}`, oncontextmenu: tabMenu, style: `--mark:${hostColor(host(desktop.hostId)?.color)}`, dataset: { tab: String(tab.id), phase: desktop.phase },
    onmousedown: (event: MouseEvent) => { if (event.button === 1) { event.preventDefault(); void closeTab(tab); } else if (event.button === 0) { select(tab); tabDrag = { tab, x: event.clientX, active: false }; } } },
    h("span", { class: "host-mark" }),
    h("span", { class: "desktop-phase", title: desktop.statusItems().slice(1).join(" · ") }),
    h("span", { class: "tab-title" }, desktop.title),
    h("button", { class: "tab-close", title: t("关闭标签"), onmousedown: (event: MouseEvent) => event.stopPropagation(), onclick: () => void closeTab(tab) }, "×"));
}

/** 在终端页打开一个远程桌面标签。`session` 不为空时接手一个已有的会话（从独立窗口收回），否则问登录信息后新建。同一台主机可以同时开多个。 */
export function openDesktop(hostId: string, session?: number) {
  if (!host(hostId)) { toast(t("主机不存在，请刷新后重试。"), "error"); return; }
  const root = h("div", { class: "tab-root" });
  const tab: Tab = { id: ++nextTab, root, panes: [], focused: null as unknown as Pane };
  const desktop = new Desktop(hostId, {
    changed: () => { if (tabs.includes(tab)) { renderBar(); statusListener(); } },
    close: () => void closeTab(tab),
    // 会话已经交给独立窗口：只拿掉标签，不关会话。
    detached: () => { void desktop.dispose(); removeTab(tab); },
  });
  tab.desktop = desktop;
  root.append(desktop.element);
  stage.append(root);
  tabs.push(tab);
  hooks.show("terminal");
  select(tab);
  statusChanged();
  requestAnimationFrame(() => void (session === undefined ? desktop.open() : desktop.adopt(session)));
}

function removeTab(tab: Tab) {
  if (!tabs.includes(tab)) return;
  tab.root.remove();
  tabs.splice(tabs.indexOf(tab), 1);
  if (active === tab) active = null;
  if (tabs.length > 0 && !active) select(tabs[tabs.length - 1]); else renderBar();
  statusChanged();
}

/** 终端页显示或隐藏（切到别的页、窗口最小化）：桌面标签跟着暂停或恢复出帧。 */
export function terminalVisibilityChanged() {
  for (const tab of tabs) {
    if (!tab.desktop) continue;
    tab.desktop.setVisible(tab === active && state.view === "terminal");
    tab.desktop.visibilityChanged();
  }
}

/** 当前标签是桌面时，状态栏显示它的几项（协议与路径、分辨率、延迟、帧率、带宽）。 */
export function desktopStatusItems(): string[] | null { return active?.desktop ? active.desktop.statusItems() : null; }

export function openTerminal(target: Target) {
  const root = h("div", { class: "tab-root" });
  const tab = { id: ++nextTab, root, panes: [] as Pane[], focused: null as unknown as Pane };
  const pane = createPane(tab, target);
  tab.focused = pane;
  root.append(pane.element);
  stage.append(root);
  tabs.push(tab);
  hooks.show("terminal");
  select(tab);
  statusChanged();
  requestAnimationFrame(() => { fitPane(pane); void spawn(pane); });
}

/** 窗格的当前目录：tmux 读取窗格目录，其余用 Shell 的 OSC 7 报告；未知时返回空，不猜测。 */
async function paneDirectory(pane: Pane): Promise<string> {
  const target = pane.target;
  if (target.kind === "ssh" && target.attach?.kind === "tmux") return invoke<string>("tmux_directory", { hostId: target.hostId, session: target.attach.session }).catch(() => "");
  if (target.attach) return "";
  // 本机 PowerShell / cmd 默认不报告目录：直接读 Shell 进程的当前目录。
  if (target.kind === "local" && pane.cwd === "" && pane.session !== null && !target.shell.startsWith("wsl:")) return (await invoke<string | null>("term_directory", { id: pane.session }).catch(() => null)) ?? "";
  return pane.cwd;
}

/** 在文件页打开聚焦终端的当前目录。 */
async function revealDirectory() {
  const current = term();
  if (!current) return;
  const pane = current.focused, directory = await paneDirectory(pane);
  if (directory === "") { toast(t("这个终端没有报告当前目录（需要 Shell 发出 OSC 7，或从会话页进入 tmux）。"), "error"); return; }
  void openPath(pane.target.kind === "ssh" ? pane.target.hostId : null, directory, false);
}

/** 分屏按钮的右键菜单：在当前标签里分出本机或另一台主机的终端。 */
function splitMenu(event: MouseEvent, direction: "row" | "column") {
  if (!term()) return;
  menu(event, [
    { label: t("此电脑"), action: () => void split(direction, { kind: "local", shell: state.shell }) },
    null,
    ...state.hosts.map((item) => ({ label: item.name, action: () => void split(direction, { kind: "ssh", hostId: item.id }) })),
  ]);
}

async function split(direction: "row" | "column", override?: Target): Promise<Pane | undefined> {
  const tab = term();
  if (!tab) return;
  const current = tab.focused;
  // 新分栏与当前窗格连接同一目标；附着会话的窗格分出普通终端，避免两个窗格镜像同一会话。
  let target: Target = override ?? (current.target.kind === "ssh" ? { kind: "ssh", hostId: current.target.hostId } : { kind: "local", shell: current.target.shell });
  // SSH 分屏继承原窗格的当前目录：目录交给新 Shell 的启动命令，不向原终端输入 cd。
  if (!override && target.kind === "ssh") {
    const directory = await paneDirectory(current);
    if (directory.startsWith("/")) target = { kind: "ssh", hostId: target.hostId, agent: { tool: "claude", directory, executable: "", action: "shell" } };
    if (active !== tab || !tab.panes.includes(current)) return;
  }
  // 本机分屏同样继承原窗格的目录。
  if (!override && target.kind === "local") {
    const directory = await paneDirectory(current);
    if (directory !== "") target = { ...target, cwd: directory };
    if (active !== tab || !tab.panes.includes(current)) return;
  }
  const pane = createPane(tab, target);
  const container = h("div", { class: `split ${direction}` });
  current.element.replaceWith(container);
  container.append(current.element, divider(tab, container, direction), pane.element);
  renderBar();
  requestAnimationFrame(() => { tab.panes.forEach(fitPane); void spawn(pane); focus(tab, pane); statusChanged(); });
  return pane;
}

function disposePane(pane: Pane) {
  if (pane.timer !== null) clearTimeout(pane.timer);
  if (pane.session !== null) void invoke("term_kill", { id: pane.session });
  pane.terminal.dispose();
}

/** 分栏之间的分隔线：拖动调整两侧比例，双击恢复平分。 */
function divider(tab: Tab, container: HTMLElement, direction: "row" | "column"): HTMLElement {
  const bar = h("div", { class: `divider ${direction}` });
  const apply = (ratio: number | null) => {
    const [first, , second] = [...container.children] as HTMLElement[];
    if (!first || !second) return;
    first.style.flex = ratio === null ? "" : `0 0 ${(ratio * 100).toFixed(2)}%`;
    second.style.flex = ratio === null ? "" : "1 1 0";
    tab.panes.forEach(fitPane);
  };
  bar.addEventListener("mousedown", (event) => {
    event.preventDefault();
    const rect = container.getBoundingClientRect();
    const move = (moved: MouseEvent) => apply(Math.max(0.1, Math.min(0.9, direction === "row" ? (moved.clientX - rect.left) / rect.width : (moved.clientY - rect.top) / rect.height)));
    const up = () => { window.removeEventListener("mousemove", move); window.removeEventListener("mouseup", up); document.body.classList.remove("resizing"); saveLast(); };
    document.body.classList.add("resizing");
    window.addEventListener("mousemove", move); window.addEventListener("mouseup", up);
  });
  bar.addEventListener("dblclick", () => apply(null));
  return bar;
}

/** 关闭前确认：仍在运行的普通 Shell 会随连接结束；附着的 tmux / Zellij / herdr 只是分离。 */
async function confirmClose(panes: Pane[]): Promise<boolean> {
  // 输入框里有草稿：先问是否丢弃。草稿按来源保存，同一来源还有别的终端开着时不问。
  const drafts = panes.filter((pane) => pane.composer?.hasDraft() && !tabs.flatMap((tab) => tab.panes).some((other) => !panes.includes(other) && JSON.stringify([other.target.kind, (other.target as { hostId?: string }).hostId, other.target.attach?.session]) === JSON.stringify([pane.target.kind, (pane.target as { hostId?: string }).hostId, pane.target.attach?.session])));
  if (drafts.length > 0) {
    const choice = await dialog(t("输入框里有草稿"), [h("p", null, t("关闭的终端里有 {0} 份还没发送的草稿。保留的草稿在下次打开同一来源的终端时还在。", drafts.length))],
      [{ label: t("取消"), value: "cancel" }, { label: t("保留草稿并关闭"), value: "keep" }, { label: t("丢弃草稿并关闭"), value: "discard", kind: "danger" }]);
    if (choice !== "keep" && choice !== "discard") return false;
    if (choice === "discard") drafts.forEach((pane) => pane.composer!.discard());
  }
  const live = panes.filter((pane) => pane.session !== null && !pane.exited);
  const plain = live.filter((pane) => !pane.target.attach);
  if (plain.length === 0) { if (live.length > 0) toast(t("已分离，会话仍在主机上运行。")); return true; }
  return ask(plain.length === 1 ? t("关闭终端？") : t("关闭 {0} 个终端？", plain.length), t("当前 Shell 和前台任务可能随连接关闭。需要让任务继续运行时，请先放进 tmux、Zellij 或 herdr 会话。"), t("关闭"), true);
}

/** 拖动标签调整顺序：越过另一个标签的中线即换位。 */
let tabDrag: { tab: Tab; x: number; active: boolean } | null = null;
window.addEventListener("mousemove", (event) => {
  if (!tabDrag) return;
  if (!tabDrag.active && Math.abs(event.clientX - tabDrag.x) < 8) return;
  tabDrag.active = true;
  const over = document.elementFromPoint(event.clientX, event.clientY)?.closest(".tab[data-tab]") as HTMLElement | null;
  const other = tabs.find((tab) => String(tab.id) === over?.dataset.tab);
  if (!over || !other || other === tabDrag.tab) return;
  const rect = over.getBoundingClientRect(), from = tabs.indexOf(tabDrag.tab), to = tabs.indexOf(other);
  if ((from < to && event.clientX > rect.left + rect.width / 2) || (from > to && event.clientX < rect.left + rect.width / 2)) { tabs.splice(from, 1); tabs.splice(to, 0, tabDrag.tab); renderBar(); }
});
window.addEventListener("mouseup", () => { if (tabDrag?.active) saveLast(); tabDrag = null; });

/** 最大化 / 还原聚焦的分栏。 */
function toggleMaximize() {
  if (!active || active.panes.length < 2) return;
  const on = !active.root.classList.contains("maximized");
  active.root.classList.toggle("maximized", on);
  for (const pane of active.panes) pane.element.classList.toggle("max", on && pane === active.focused);
  const tab = active;
  requestAnimationFrame(() => { tab.panes.forEach(fitPane); focus(tab, tab.focused); });
}

/** 切到上一个 / 下一个分栏。 */
function cyclePane(delta: number) {
  if (!active || active.panes.length < 2 || active.root.classList.contains("maximized")) return;
  const index = active.panes.indexOf(active.focused);
  focus(active, active.panes[(index + delta + active.panes.length) % active.panes.length]);
}

async function closePane() {
  if (!active) return;
  if (active.desktop) { await closeTab(active); return; }
  const tab = active, pane = tab.focused;
  if (tab.panes.length === 1) { await closeTab(tab); return; }
  if (!await confirmClose([pane])) { pane.terminal.focus(); return; }
  if (!tab.panes.includes(pane)) return;
  tab.root.classList.remove("maximized"); tab.panes.forEach((item) => item.element.classList.remove("max"));
  const parent = pane.element.parentElement!;
  const sibling = [...parent.children].find((child) => child !== pane.element && !child.classList.contains("divider"))! as HTMLElement;
  sibling.style.flex = "";
  parent.replaceWith(sibling);
  disposePane(pane);
  tab.panes.splice(tab.panes.indexOf(pane), 1);
  renderBar();
  requestAnimationFrame(() => { tab.panes.forEach(fitPane); focus(tab, tab.panes[tab.panes.length - 1]); });
}

async function closeTab(tab: Tab, confirmed = false) {
  if (tab.desktop) {
    // 关掉桌面标签只是断开：远端会话留在服务器上，下次登录接回去。不用确认。
    const desktop = tab.desktop;
    removeTab(tab);
    await desktop.dispose();
    return;
  }
  if (!confirmed && !await confirmClose(tab.panes)) { if (active === tab) tab.focused.terminal.focus(); return; }
  if (!tabs.includes(tab)) return;
  tab.panes.forEach(disposePane);
  tab.root.remove();
  tabs.splice(tabs.indexOf(tab), 1);
  if (active === tab) active = null;
  if (tabs.length > 0 && !active) select(tabs[tabs.length - 1]); else renderBar();
  statusChanged();
}

async function chooseAttachments(folder = false) {
  const current = term();
  if (!current) return;
  const pane = current.focused;
  const chosen = await pickFiles({ multiple: true, directory: folder, title: folder ? t("发送文件夹") : t("发送附件") });
  const paths = chosen === null ? [] : Array.isArray(chosen) ? chosen : [chosen];
  if (paths.length > 0) await attach(pane, paths.map((path) => ({ path, name: path.split(/[\\/]/).pop() ?? "file" })));
}

/** 拖入窗口的文件：发送到指针所在的终端窗格。 */
export function dropFiles(paths: string[], x: number, y: number): boolean {
  const current = term();
  if (!current) return false;
  const element = document.elementFromPoint(x, y)?.closest(".pane");
  const pane = current.panes.find((item) => item.element === element) ?? current.focused;
  focus(current, pane);
  const items = paths.map((path) => ({ path, name: path.split(/[\\/]/).pop() ?? "file" }));
  // 输入框展开时，拖入的文件成为输入框里的附件，发送时才上传。
  if (pane.composer?.expanded()) void pane.composer.add(items); else void attach(pane, items);
  return true;
}

export function mountTerminal(container: HTMLElement) {
  bar = h("div", { class: "tabbar" });
  stage = h("div", { class: "stage" });
  empty = h("div", { class: "empty" }, h("p", null, t("没有打开的终端")), h("button", { class: "primary", id: "open-first", onclick: () => void connectPreferred(state.selected) }, t("打开终端")));
  stage.append(empty);
  container.append(bar, stage);
  renderBar();
  // 桌面有键盘焦点时先过它：普通组合键全部发给远端，只有前缀组合键和 Farport 已有的 Ctrl+Alt 组合键留在本地。
  // 必须在其他快捷键监听之前注册：发给远端的键用 stopImmediatePropagation 拦住后面的监听。
  const desktopKey = (event: KeyboardEvent) => { if (state.view === "terminal") active?.desktop?.key(event); };
  window.addEventListener("keydown", desktopKey, true);
  window.addEventListener("keyup", desktopKey, true);
  window.addEventListener("blur", () => terminalVisibilityChanged());
  document.addEventListener("visibilitychange", () => terminalVisibilityChanged());
  // 独立窗口关掉了：它显示的桌面会话回到这个窗口，重新开成标签。
  void getCurrentWebviewWindow().listen<{ id: number; hostId: string }>("rdp-returned", (event) => openDesktop(event.payload.hostId, event.payload.id));
  window.addEventListener("keydown", (event) => {
    if (state.view !== "terminal" || !event.ctrlKey || document.querySelector(".overlay")) return;
    const key = event.key.toLowerCase();
    if (event.shiftKey && key === "t") void connectPreferred(state.selected);
    else if (event.shiftKey && key === "f") toggleSearch();
    else if (event.shiftKey && key === "n") void connectPreferred(null);
    else if (event.shiftKey && key === "p") void snippetsDialog();
    else if (event.shiftKey && key === "o") void revealDirectory();
    else if (event.shiftKey && key === "enter") toggleMaximize();
    else if (!event.shiftKey && !event.altKey && key === "[") cyclePane(-1);
    else if (!event.shiftKey && !event.altKey && key === "]") cyclePane(1);
    else if (event.altKey && (key === "arrowleft" || key === "arrowright") && tabs.length > 1 && active) select(tabs[(tabs.indexOf(active) + (key === "arrowleft" ? tabs.length - 1 : 1)) % tabs.length]);
    else if (event.altKey && /^[1-9]$/.test(key)) { const tab = tabs[Number(key) - 1]; if (tab) select(tab); }
    else if (event.shiftKey && key === "r") { if (active?.desktop) void active.desktop.open(); else if (term()) void reconnect(term()!.focused); }
    else if (event.shiftKey && key === "w") void closePane();
    else if (event.shiftKey && key === "d") void split("row");
    else if (event.shiftKey && key === "e") void split("column");
    else if (event.shiftKey && key === "i") term()?.focused.composer?.toggle();
    else if (event.altKey && key === "j") {
      // Agent 会话：带入聚焦终端所在的主机与当前目录。
      const pane = term()?.focused;
      if (pane) void paneDirectory(pane).then((directory) => { hooks.presetAgentDirectory(directory); state.selected = pane.target.kind === "ssh" ? pane.target.hostId : null; hooks.render(); hooks.show("agents"); });
    }
    else if (key === "=" || key === "+") zoom(1);
    else if (key === "-") zoom(-1);
    else if (key === "0") zoom(0);
    else if (key === "tab" && tabs.length > 1 && active) select(tabs[(tabs.indexOf(active) + (event.shiftKey ? tabs.length - 1 : 1)) % tabs.length]);
    else return;
    event.preventDefault();
  }, true);
}

onSettings(applySettings);

/** 本窗口里是否已有标签在运行这个 Agent 会话；有则切过去。 */
export function focusAgentTab(sessionID: string): boolean {
  for (const tab of tabs) for (const pane of tab.panes) {
    const record = pane.target.kind === "ssh" ? (pane.target.agent?.record as { sessionID?: string } | undefined) : undefined;
    if (record?.sessionID === sessionID && pane.target.kind === "ssh" && pane.target.agent?.action === "resume" && !pane.exited) { hooks.show("terminal"); select(tab); focus(tab, pane); return true; }
  }
  return false;
}

let statusListener = () => {};
/** 终端数量或重连状态变化时通知状态栏。 */
export function onTerminalStatus(listener: () => void) { statusListener = listener; }
function statusChanged() { statusListener(); saveLast(); }
/** 自动保存当前标签与分栏的连接目标，供下次在空窗口恢复。没有标签时保留上一次的记录。 */
function saveLast() {
  if (terminalTabs().length === 0) return;
  const strip = (target: Target): Target => (target.kind === "ssh" ? { kind: "ssh", hostId: target.hostId, attach: target.attach ? { ...target.attach, create: false } : undefined } : { kind: "local", shell: target.shell, attach: target.attach ? { ...target.attach, create: false } : undefined });
  localStorage.setItem("farport.lastWorkspace", JSON.stringify({ title: "", updated: Date.now(), tabs: terminalTabs().map((tab) => tab.panes.map((pane) => strip(pane.target))), layouts: terminalTabs().map(tabLayout) }));
}
/** 状态栏入口：立即重连全部等待中的终端，或暂停它们的自动重连。 */
export function resolveReconnects(now: boolean) {
  for (const pane of tabs.flatMap((tab) => tab.panes)) {
    if (pane.timer === null) continue;
    clearTimeout(pane.timer); pane.timer = null;
    if (now) { pane.terminal.reset(); void spawn(pane); }
    else { record(pane, "auto-reconnect paused"); pane.terminal.write(`\x1b[90m[${t("已暂停自动重连，按 Enter 重新连接")}]\x1b[0m\r\n`); }
  }
  statusChanged();
}
/** 已打开的终端会话（按来源去重），供文件页的来源列表使用。 */
export function openSessions(): { hostId: string | null; title: string }[] {
  const seen = new Map<string, { hostId: string | null; title: string }>();
  for (const pane of tabs.flatMap((tab) => tab.panes)) {
    const hostId = pane.target.kind === "ssh" ? pane.target.hostId : null;
    if (!seen.has(hostId ?? "")) seen.set(hostId ?? "", { hostId, title: title(pane.target) });
  }
  return [...seen.values()];
}
/** 回到某个来源已打开的终端；没有则返回 false。 */
export function focusSourceTerminal(hostId: string | null): boolean {
  for (const tab of tabs) {
    const pane = tab.panes.find((item) => (item.target.kind === "ssh" ? item.target.hostId : null) === hostId);
    if (pane) { hooks.show("terminal"); select(tab); focus(tab, pane); return true; }
  }
  return false;
}
export function terminalStatus() {
  const panes = tabs.flatMap((tab) => tab.panes);
  const waiting = panes.filter((pane) => pane.timer !== null);
  return { terminals: panes.length, reconnecting: waiting.length, seconds: waiting.length > 0 ? Math.max(0, Math.ceil((Math.min(...waiting.map((pane) => pane.retryAt)) - Date.now()) / 1000)) : 0, ended: panes.filter((pane) => pane.exited && pane.timer === null).length,
    kind: active ? (active.desktop ? "RDP" : active.focused.target.kind === "ssh" ? "SSH" : "LOCAL") : "" };
}
/** 语言切换后重建带文字的固定元素。 */
export function refreshTerminalTexts() {
  empty.replaceChildren(h("p", null, t("没有打开的终端")), h("button", { class: "primary", id: "open-first", onclick: () => void connectPreferred(state.selected) }, t("打开终端")));
  renderBar();
}

export function showTerminal() { renderBar(); if (active) select(active); }
/** 主机被删除时关闭它的终端。 */
export function closeHostTerminals(hostId: string) {
  for (const tab of [...tabs]) if (tab.desktop?.hostId === hostId || tab.panes.some((pane) => pane.target.kind === "ssh" && pane.target.hostId === hostId)) void closeTab(tab, true);
}
