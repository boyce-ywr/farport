import { invoke } from "@tauri-apps/api/core";
import { getCurrentWebview } from "@tauri-apps/api/webview";
import { getCurrentWindow } from "@tauri-apps/api/window";
import { mountAgents, presetAgentDirectory, showAgents } from "./agents";
import { mountAskpass } from "./askpass";
import { dropIntoFiles, mountFiles, redrawFiles, showFiles } from "./files";
import { mountSidebar, renderSidebar } from "./hosts";
import { failure, language, t } from "./i18n";
import { hideMonitor, mountMonitor, showMonitor } from "./monitor";
import { mountSessions, showSessions } from "./sessions";
import { applyAppearance, onSettings, saveSettings, settings } from "./settings";
import { hooks, loadHosts, state, type LocalShell, type View } from "./state";
import "./style.css";
import { mountDesktopWindow } from "./desktop";
import { desktopStatusItems, dropFiles, mountTerminal, onTerminalStatus, openDesktop, openTerminal, refreshTerminalTexts, resolveReconnects, showTerminal, terminalStatus, terminalVisibilityChanged } from "./terminal";
import { conflictBanner, mountTransfers, pending, showTransfers } from "./transfers";
import { mountTunnels, showTunnels } from "./tunnels";
import { ask, h, toast } from "./ui";
import { checkForUpdates } from "./update";

const views: { id: View; title: string }[] = [{ id: "terminal", title: "终端" }, { id: "sessions", title: "会话" }, { id: "agents", title: "Agent" }, { id: "files", title: "文件" }, { id: "transfers", title: "传输" }, { id: "tunnels", title: "隧道" }, { id: "monitor", title: "监控" }];
const containers = {} as Record<View, HTMLElement>;
const nav = h("div", { class: "nav" });
let shownHost: string | null | undefined;

const banner = h("div", { class: "banner-slot" }), statusBar = h("div", { class: "statusbar" });

/** 底部状态栏：聚焦终端的连接类型、重连状态、“N 台主机 · M 个终端”、本机时间。 */
function renderStatus() {
  const status = terminalStatus(), now = new Date(), pad = (value: number) => String(value).padStart(2, "0");
  // 当前标签是远程桌面且在终端页：左边换成桌面的几项（协议与路径、分辨率、延迟、帧率、带宽）。
  const desktop = state.view === "terminal" ? desktopStatusItems() : null;
  const head = desktop ? desktop.map((item, index) => h("span", { class: index === 0 ? "" : "muted", dataset: { desktopStatus: String(index) } }, item))
    : [h("span", null, status.kind === "SSH" ? "OpenSSH" : status.kind === "LOCAL" ? t("本机终端") : "OpenSSH"), h("span", { class: "muted" }, "UTF-8")];
  statusBar.replaceChildren(...([
    ...head,
    status.reconnecting > 0 && h("span", { class: "status awaitingConfirmation", id: "status-reconnect" }, t("{0} 个终端等待自动重连 · {1} 秒后重试", status.reconnecting, status.seconds)),
    status.reconnecting > 0 && h("button", { class: "link", id: "status-reconnect-now", onclick: () => resolveReconnects(true) }, t("立即重连")),
    status.reconnecting > 0 && h("button", { class: "link", id: "status-reconnect-pause", onclick: () => resolveReconnects(false) }, t("暂停")),
    status.ended > 0 && h("span", { class: "muted" }, t("{0} 个终端已结束", status.ended)),
    h("div", { class: "spacer" }),
    h("span", { class: "muted", id: "status-clock" }, `${pad(now.getHours())}:${pad(now.getMinutes())}`),
    h("span", { class: "muted", id: "status-count" }, t("{0} 台主机 · {1} 个终端", state.hosts.length, status.terminals))] as (Node | false)[]).filter((item): item is Node => item !== false));
}

function toggleSidebar() { saveSettings({ sidebarCollapsed: !settings.sidebarCollapsed }); }

function renderNav() {
  document.getElementById("app")!.classList.toggle("sidebar-collapsed", settings.sidebarCollapsed);
  nav.replaceChildren(h("button", { class: "icon", id: "toggle-sidebar", title: `${t("展开 / 折叠主机侧栏")} (Ctrl+Alt+S)`, onclick: toggleSidebar }, "☰"), ...views.map((view) => h("button", { class: `nav-item ${state.view === view.id ? "active" : ""}`, dataset: { view: view.id }, onclick: () => show(view.id) },
    t(view.title), view.id === "transfers" && pending > 0 && h("span", { class: "badge" }, String(pending)))));
}

function show(view: View) {
  state.view = view;
  for (const item of views) containers[item.id].style.display = item.id === view ? "" : "none";
  renderNav();
  if (view === "terminal") showTerminal();
  terminalVisibilityChanged();
  renderStatus();
  if (view === "sessions") void showSessions();
  if (view === "files") showFiles();
  if (view === "transfers") showTransfers();
  if (view === "agents") showAgents();
  if (view === "tunnels") showTunnels();
  // 离开监控页即停止采集。
  if (view === "monitor") showMonitor(); else hideMonitor();
  shownHost = state.selected;
}

/** 主机列表或选中项变化后重绘。 */
function render() {
  renderSidebar();
  // 侧栏选择主机不改动文件页已有分栏；“浏览文件”才把右侧分栏切到该主机。
  if (shownHost !== state.selected) show(state.view); else if (state.view === "terminal") showTerminal();
  renderStatus();
}

/** 语言切换：重绘所有界面文字，终端、文件页状态和未保存的编辑都保留。 */
function rerender() {
  document.documentElement.lang = language() === "zh" ? "zh-CN" : "en";
  renderSidebar(); refreshTerminalTexts(); redrawFiles(); conflictBanner(banner); renderStatus();
  show(state.view);
}

async function start() {
  document.documentElement.lang = language() === "zh" ? "zh-CN" : "en";
  applyAppearance();
  // 弹出的远程桌面窗口：整页只有那一个桌面。
  const desktopSession = new URLSearchParams(location.search).get("desktop");
  if (desktopSession !== null) {
    try { await loadHosts(); } catch (error) { toast(failure(error), "error"); }
    await mountDesktopWindow(document.getElementById("app")!, Number(desktopSession));
    return;
  }
  onSettings(() => { redrawFiles(); renderSidebar(); renderNav(); });
  const sidebar = h("aside", { class: "sidebar" });
  const main = h("main", null, nav, banner);
  for (const view of views) { containers[view.id] = h("section", { class: `view view-${view.id}` }); main.append(containers[view.id]); }
  main.append(statusBar);
  document.getElementById("app")!.append(sidebar, main);
  hooks.render = render; hooks.show = show; hooks.openTerminal = openTerminal; hooks.openDesktop = openDesktop; hooks.rerender = rerender; hooks.presetAgentDirectory = presetAgentDirectory;
  onTerminalStatus(renderStatus);
  setInterval(renderStatus, 20000);
  // 有终端等待自动重连时，每秒刷新倒计时。
  setInterval(() => { if (terminalStatus().reconnecting > 0) renderStatus(); }, 1000);
  mountSidebar(sidebar); mountTerminal(containers.terminal); mountSessions(containers.sessions); mountFiles(containers.files);
  await mountTransfers(containers.transfers, () => { renderNav(); conflictBanner(banner); });
  await mountAskpass();
  mountMonitor(containers.monitor);
  mountAgents(containers.agents);
  await mountTunnels(containers.tunnels);
  try { await loadHosts(); } catch (error) { toast(failure(error), "error"); }
  state.shells = await invoke<LocalShell[]>("local_shells").catch(() => state.shells);
  if (!state.shells.some((shell) => shell.id === state.shell)) state.shell = "powershell";
  renderSidebar();
  show("terminal");
  // 拖入窗口的文件：终端页发送为附件，文件页上传到指针所在分栏。
  await getCurrentWebview().onDragDropEvent((event) => {
    if (event.payload.type !== "drop" || event.payload.paths.length === 0 || document.querySelector(".overlay")) return;
    const scale = window.devicePixelRatio || 1, x = event.payload.position.x / scale, y = event.payload.position.y / scale;
    if (state.view === "terminal") dropFiles(event.payload.paths, x, y);
    else if (state.view === "files") dropIntoFiles(event.payload.paths, x, y);
  });
  window.addEventListener("keydown", (event) => {
    if (event.ctrlKey && event.altKey && event.key.toLowerCase() === "s") { event.preventDefault(); event.stopPropagation(); toggleSidebar(); return; }
    // Ctrl+N：新建窗口（输入框里也生效；有对话框时不处理）。
    if (event.ctrlKey && !event.shiftKey && !event.altKey && event.key.toLowerCase() === "n" && !document.querySelector(".overlay")) { event.preventDefault(); event.stopPropagation(); void invoke("window_new").catch((error) => toast(failure(error), "error")); return; }
    const index = Number(event.key) - 1;
    if (event.ctrlKey && !event.shiftKey && !event.altKey && views[index] && !document.querySelector(".overlay")) { event.preventDefault(); event.stopPropagation(); show(views[index].id); }
  }, true);
  window.addEventListener("contextmenu", (event) => { if (!(event.target instanceof HTMLInputElement)) event.preventDefault(); });
  renderStatus();
  // 有进行中的传输或隧道时，退出前确认。
  await getCurrentWindow().onCloseRequested(async (event) => {
    const [jobs, tunnels] = await Promise.all([invoke<{ status: string }[]>("transfers_list").catch(() => []), invoke<{ running: boolean }[]>("tunnels_list").catch(() => [])]);
    const transfers = jobs.filter((job) => ["queued", "running"].includes(job.status)).length, channels = tunnels.filter((tunnel) => tunnel.running).length;
    // 只有关闭最后一个窗口才是退出；其余窗口直接关，后台的传输和隧道不受影响。
    if (transfers + channels === 0 || await invoke<number>("window_count").catch(() => 1) > 1) return;
    event.preventDefault();
    if (await ask(t("退出 Farport？"), t("还有 {0} 个传输和 {1} 条隧道在运行。退出会中断它们；传输记录会保留，下次可重试并从断点继续。", transfers, channels), t("退出"), true)) await getCurrentWindow().destroy();
  });
  // 启动时检查更新：可在设置里关闭，每天最多一次。
  const lastCheck = Number(localStorage.getItem("farport.updateChecked") ?? 0);
  if (settings.checkUpdatesOnLaunch && Date.now() - lastCheck > 24 * 3600 * 1000) { localStorage.setItem("farport.updateChecked", String(Date.now())); void checkForUpdates(false); }
}

void start();
