import { invoke } from "@tauri-apps/api/core";
import { openPlain } from "./connect";
import { failure, t } from "./i18n";
import { host, hooks, state, type Attachment, type Target } from "./state";
import { ask, clear, dialog, h, menu, promptText, toast } from "./ui";

interface Pane { id: string; group: string; command: string; directory: string; active: boolean; agent: string | null; agentStatus: string | null }
interface Session { id: string; name: string; running: boolean; windows: number; attached: number; created: number; renamable: boolean; panes: Pane[] }
interface Tool { kind: "tmux" | "zellij" | "herdr"; state: "missing" | "outdated" | "available"; version: string; sessions: Session[] }

const titles = { tmux: "tmux", zellij: "Zellij", herdr: "herdr" };
const containerCommands = ["docker", "podman"];
let root: HTMLElement;
let generation = 0;

export function mountSessions(container: HTMLElement) { root = container; }

export async function showSessions() {
  const current = host(state.selected), token = ++generation, local = state.selected === null;
  clear(root);
  const body = h("div", { class: "session-body" }, h("p", { class: "muted" }, t("正在读取会话…")));
  root.append(
    h("div", { class: "view-head" },
      h("div", null, h("h1", null, t("会话")), h("p", { class: "muted" }, local ? t("此电脑上的 herdr 会话。Windows 原生没有 tmux 与 Zellij；WSL 里的会话请把 WSL 作为 SSH 主机连接。") : t("{0} 上的 tmux、Zellij 与 herdr 会话；会话与终端连接各自独立。", current!.name))),
      h("div", { class: "actions" },
        h("button", { id: "sessions-refresh", onclick: () => void showSessions() }, t("刷新")),
        h("button", { id: "sessions-plain", onclick: () => openPlain(state.selected) }, t("打开普通终端")),
        h("button", { class: "primary", id: "sessions-new", onclick: () => void create() }, t("新建会话")))),
    body,
    h("p", { class: "muted foot" }, t("关闭终端标签只会断开连接。“结束会话”才会终止会话中的任务。")));
  let tools: Tool[];
  try { tools = await invoke<Tool[]>("mux_overview", { hostId: state.selected }); }
  catch (error) { if (token === generation) { clear(body); body.append(h("p", { class: "error" }, failure(error))); } return; }
  if (token !== generation) return;
  clear(body);
  // 顶部指标：持久会话、终端窗格、已附着客户端、运行中的 Agent。
  const sessions = tools.flatMap((tool) => tool.sessions.filter((session) => session.running)), panes = sessions.flatMap((session) => session.panes);
  const metric = (label: string, value: number) => h("div", { class: "card stat metric" }, h("div", { class: "muted" }, label), h("div", { class: "stat-value" }, String(value)));
  if (tools.some((tool) => tool.state === "available")) body.append(h("div", { class: "cards metrics" }, metric(t("持久会话"), sessions.length), metric(t("终端窗格"), panes.length),
    metric(t("已附着客户端"), sessions.reduce((count, session) => count + session.attached, 0)), metric(t("Agent 运行中"), panes.filter((pane) => pane.agent && pane.agentStatus && pane.agentStatus !== "idle").length)));
  root.dataset.tools = tools.filter((tool) => tool.state === "available").map((tool) => tool.kind).join(",");
  for (const tool of tools.filter((tool) => tool.state !== "missing")) {
    // 会话顺序：按用户调整过的顺序排列，新会话排在后面。
    const order = sessionOrder(tool.kind);
    tool.sessions.sort((a, b) => { const x = order.indexOf(a.name), y = order.indexOf(b.name); return (x < 0 ? 1e9 : x) - (y < 0 ? 1e9 : y); });
    body.append(h("h2", { class: "tool-title" }, titles[tool.kind], h("span", { class: "muted" }, ` ${tool.version}`)));
    if (tool.state === "outdated") { body.append(h("p", { class: "error" }, t("{0} 版本过低，已停用相关操作。", titles[tool.kind]))); continue; }
    if (tool.sessions.length === 0) body.append(h("p", { class: "muted" }, t("还没有会话。")));
    // 运行中的会话在前；已停止 / 已退出的单独分组，不参与排序。
    const running = tool.sessions.filter((session) => session.running), stopped = tool.sessions.filter((session) => !session.running);
    body.append(h("div", { class: "cards" }, ...running.map((session) => card(tool, session))));
    if (stopped.length > 0) {
      body.append(h("p", { class: "muted group-note" }, tool.kind === "zellij" ? t("已退出（只能删除）") : t("已停止")),
        tool.kind === "zellij" ? h("p", { class: "muted" }, t("Farport 不提供“恢复”：{0} 恢复已退出会话会重新运行记录的命令，而不是继续原来的进程。", titles[tool.kind])) : "",
        h("div", { class: "cards" }, ...stopped.map((session) => card(tool, session))));
    }
  }
  const missing = tools.filter((tool) => tool.state === "missing").map((tool) => titles[tool.kind]);
  if (missing.length === tools.length) body.append(h("div", { class: "empty" }, h("p", null, local ? t("此电脑上没有找到 herdr（已检查 PATH 与 %LOCALAPPDATA%\\Programs\\Herdr\\bin）。") : t("这台主机上没有找到 tmux、Zellij 或 herdr。"))));
  else if (missing.length > 0) body.append(h("p", { class: "muted" }, t("未安装：{0}", missing.join("、"))));
}

/** 附着会话的终端目标：本机直接运行 herdr，SSH 主机经 ssh 执行附着命令。 */
function attachTarget(hostId: string | null, attach: Attachment): Target {
  return hostId === null ? { kind: "local", shell: state.shell, attach } : { kind: "ssh", hostId, attach };
}

const orderKey = (kind: string) => `${state.selected ?? "local"}:${kind}`;
function sessionOrder(kind: string): string[] { try { return (JSON.parse(localStorage.getItem("farport.sessionOrder") ?? "{}") as Record<string, string[]>)[orderKey(kind)] ?? []; } catch { return []; } }
function saveOrder(tool: Tool, names: string[]) {
  let all: Record<string, string[]> = {};
  try { all = JSON.parse(localStorage.getItem("farport.sessionOrder") ?? "{}"); } catch { /* 重新开始 */ }
  all[orderKey(tool.kind)] = names;
  localStorage.setItem("farport.sessionOrder", JSON.stringify(all));
  void showSessions();
}
function moveSession(tool: Tool, session: Session, where: "up" | "down" | "top") {
  const names = tool.sessions.map((item) => item.name), index = names.indexOf(session.name);
  names.splice(index, 1);
  names.splice(where === "top" ? 0 : where === "up" ? Math.max(0, index - 1) : index + 1, 0, session.name);
  saveOrder(tool, names);
}
/** 拖动中的卡片：只能在同一工具内调整顺序。 */
let dragged: { kind: string; name: string } | null = null;
function dropSession(tool: Tool, target: Session, after: boolean) {
  if (!dragged || dragged.kind !== tool.kind || dragged.name === target.name) return;
  const names = tool.sessions.map((item) => item.name).filter((name) => name !== dragged!.name);
  names.splice(names.indexOf(target.name) + (after ? 1 : 0), 0, dragged.name);
  dragged = null;
  saveOrder(tool, names);
}

function card(tool: Tool, session: Session): HTMLElement {
  const hostId = state.selected;
  const enter = () => hooks.openTerminal(attachTarget(hostId, { kind: tool.kind, session: tool.kind === "tmux" ? session.id : session.name, create: false, label: session.name }));
  const run = async (action: string, pane = "", name = "") => {
    try { await invoke("mux_action", { hostId, kind: tool.kind, action, session: session.id, pane, name }); }
    catch (error) { toast(failure(error), "error"); }
    await showSessions();
  };
  const summary = tool.kind === "tmux" ? t("{0} 个窗口 · {1} 个客户端", session.windows, session.attached) : session.running ? t("运行中") : t("已停止");
  const position = tool.sessions.indexOf(session);
  const orderMenu = (event: MouseEvent) => menu(event, [
    { label: t("上移"), disabled: position <= 0, action: () => moveSession(tool, session, "up") },
    { label: t("下移"), disabled: position >= tool.sessions.length - 1, action: () => moveSession(tool, session, "down") },
    { label: t("移到最前"), disabled: position <= 0, action: () => moveSession(tool, session, "top") },
  ]);
  // 运行中的会话可拖动排序：拖到另一张卡片的左半边放在它前面，右半边放在它后面。
  const sortable = session.running && tool.sessions.filter((item) => item.running).length > 1;
  return h("div", { class: "card", dataset: { session: session.name, kind: tool.kind }, oncontextmenu: orderMenu, draggable: sortable ? "true" : "false",
      ondragstart: (event: DragEvent) => { dragged = { kind: tool.kind, name: session.name }; event.dataTransfer?.setData("text/plain", session.name); if (event.dataTransfer) event.dataTransfer.effectAllowed = "move"; },
      ondragend: () => { dragged = null; },
      ondragover: (event: DragEvent) => { if (dragged && dragged.kind === tool.kind && dragged.name !== session.name && session.running) event.preventDefault(); },
      ondrop: (event: DragEvent) => { event.preventDefault(); const box = (event.currentTarget as HTMLElement).getBoundingClientRect(); dropSession(tool, session, event.clientX > box.left + box.width / 2); } },
    h("div", { class: "card-head" }, h("div", null, h("strong", null, session.name), h("div", { class: "muted" }, summary)),
      h("div", { class: "actions" },
        session.running && h("button", { class: "icon", title: t("排序"), dataset: { action: "more" }, onclick: (event: MouseEvent) => { event.stopPropagation(); orderMenu(event); } }, "…"),
        tool.kind === "tmux" && h("button", { title: t("新建窗口"), onclick: () => void run("window") }, "+"),
        session.renamable && h("button", { onclick: async () => { const name = await promptText(t("重命名"), t("名称"), session.name); if (name && name !== session.name) await run("rename", "", name); } }, t("重命名")),
        tool.kind === "herdr" && session.running && h("button", { dataset: { action: "stop" }, onclick: async () => { if (await ask(t("停止会话"), t("停止 herdr 会话“{0}”会结束其中全部进程，布局记录保留，之后可恢复为新的 Shell。", session.name), t("停止会话…").replace("…", ""), true)) await run("stop"); } }, t("停止会话…")),
        h("button", { class: "danger-text", dataset: { action: "kill" }, onclick: async () => { if (await ask(t("结束会话"), t("结束会话“{0}”会终止其中全部进程，无法恢复。", session.name), t("结束会话"), true)) await run("kill"); } }, t("结束会话")))),
    ...session.panes.map((pane) => h("div", { class: `pane-row ${pane.active ? "active" : ""}`, title: t("进入并切换到此窗格"), onclick: async () => { if (tool.kind === "tmux") await invoke("mux_action", { hostId, kind: "tmux", action: "select", session: session.id, pane: pane.id, name: "" }).catch(() => {}); enter(); } },
      h("div", null, h("strong", null, pane.group || pane.id), h("span", { class: "muted" }, ` ${pane.id} · ${pane.command}`),
        containerCommands.includes(pane.command) && h("span", { class: "badge" }, t("容器")),
        pane.agent && h("span", { class: "badge" }, pane.agentStatus ? `${pane.agent} · ${pane.agentStatus}` : pane.agent)),
      h("div", { class: "row between" }, h("span", { class: "muted mono" }, pane.directory),
        tool.kind === "tmux" && h("button", { class: "icon", title: t("横向分割窗格"), dataset: { action: "split" }, onclick: (event: MouseEvent) => { event.stopPropagation(); void run("split", pane.id); } }, "⫿")))),
    h("div", { class: "card-foot" }, h("span", { class: "muted" }, session.created ? new Date(session.created * 1000).toLocaleDateString() : ""),
      // Zellij 已退出的会话不提供恢复（会重跑记录的命令）；herdr 已停止的会话恢复前确认。
      session.running ? h("button", { class: "primary", dataset: { action: "enter" }, onclick: enter }, t("进入会话"))
        : tool.kind === "herdr" ? h("button", { dataset: { action: "enter" }, onclick: async () => { if (await ask(t("恢复…").replace("…", ""), t("恢复 herdr 会话“{0}”会按保存的布局重新打开窗格并启动新的 Shell，原来的进程不会回来。", session.name), t("恢复…").replace("…", ""))) enter(); } }, t("恢复…"))
        : null));
}

async function create() {
  const hostId = state.selected;
  const available = (root.dataset.tools ?? "").split(",").filter(Boolean) as Tool["kind"][];
  if (available.length === 0) { toast(hostId === null ? t("此电脑上没有找到 herdr（已检查 PATH 与 %LOCALAPPDATA%\\Programs\\Herdr\\bin）。") : t("这台主机上没有找到 tmux、Zellij 或 herdr。"), "error"); return; }
  const kind = h("select", null, ...available.map((item) => h("option", { value: item }, titles[item])));
  const name = h("input", { type: "text", spellcheck: "false", placeholder: "main" });
  const result = await dialog(t("新建会话"), [h("label", null, t("工具"), kind), h("label", null, t("名称"), name)],
    [{ label: t("取消"), value: "cancel" }, { label: t("新建会话"), value: "ok", kind: "primary" }], () => name.focus());
  if (result !== "ok" || !name.value.trim()) return;
  const tool = kind.value as Tool["kind"], session = name.value.trim();
  if ([...root.querySelectorAll<HTMLElement>(`.card[data-kind=${tool}]`)].some((item) => item.dataset.session === session)) { toast(t("已存在同名会话，请换一个名称。"), "error"); return; }
  // herdr 没有可靠的后台创建方式，由终端标签创建并进入。
  if (tool === "herdr") { hooks.openTerminal(attachTarget(hostId, { kind: tool, session, create: true })); return; }
  try { await invoke("mux_action", { hostId, kind: tool, action: "create", session: "", pane: "", name: session }); }
  catch (error) { toast(failure(error), "error"); }
  await showSessions();
}
