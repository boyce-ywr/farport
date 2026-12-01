import { invoke } from "@tauri-apps/api/core";
import { failure, t } from "./i18n";
import { entryMultiplexer } from "./connect";
import { host, hooks, state } from "./state";
import { focusAgentTab } from "./terminal";
import { ask, clear, h, menu, promptText, toast } from "./ui";

type Tool = "claude" | "codex" | "pi";
interface AgentRecord { tool: Tool; sessionID: string; directory: string; file: string; dataRoot: string; modified: number; lastActive?: number | null; activitySource?: string | null; title: string }
interface Live { tool: Tool; pid: number; sessionID?: string | null; directory?: string | null; status?: string | null; elapsed?: number | null }
const duration = (seconds: number) => (seconds >= 3600 ? t("{0} 小时 {1} 分", Math.floor(seconds / 3600), Math.floor((seconds % 3600) / 60)) : t("{0} 分 {1} 秒", Math.floor(seconds / 60), Math.floor(seconds % 60)));
interface Listing { home: string; tools: { tool: Tool; executable: string | null }[]; sessions: AgentRecord[]; notices: string[]; truncated: boolean; live?: Live[]; total?: number }

const titles: Record<Tool, string> = { claude: "Claude Code", codex: "Codex", pi: "Pi" };
let root: HTMLElement;
let tool: Tool = (localStorage.getItem("farport.agent") as Tool) || "claude";
let listing: Listing | null = null, error = "", loading = false, query = "", generation = 0, shownHost: string | null | undefined;

const short = (path: string) => { const parts = path.split("/").filter(Boolean); return parts.length <= 2 ? path : `…/${parts.slice(-2).join("/")}`; };
function ago(seconds: number): string {
  const delta = Date.now() / 1000 - seconds;
  if (delta < 90) return t("刚刚");
  if (delta < 3600) return t("{0} 分钟前", Math.floor(delta / 60));
  if (delta < 86400) return t("{0} 小时前", Math.floor(delta / 3600));
  if (delta < 86400 * 30) return t("{0} 天前", Math.floor(delta / 86400));
  return new Date(seconds * 1000).toLocaleDateString();
}

/** 全部工具一起看；默认每个工具只解析最近 50 个会话文件，“读取更早的对话”才全量。 */
let all = localStorage.getItem("farport.agentAll") === "1", full = false, shownRows = 20;

async function load() {
  const current = host(state.selected);
  if (!current) return;
  const token = ++generation;
  loading = true; error = ""; render();
  try { const result = await invoke<Listing>("agent_listing", { hostId: current.id, tool: all ? "" : tool, recent: full ? 0 : 50 }); if (token !== generation) return; listing = result; }
  catch (reason) { if (token !== generation) return; listing = null; error = failure(reason); }
  loading = false; render();
}

/** 恢复会话。对话正在运行时：本窗口已打开过它就切回去；否则说明进程情况并二次确认，避免两个进程同时写同一个会话文件。 */
async function resume(record: AgentRecord, process?: Live, inferred = false) {
  if (focusAgentTab(record.sessionID)) return;
  if (process) {
    const detail = [`PID ${process.pid}`, process.directory ?? "", process.elapsed != null ? t("已运行 {0}", duration(process.elapsed)) : "", inferred ? t("按工作目录推断，工具没有登记这个进程对应的会话。") : ""].filter(Boolean).join(" · ");
    if (!await ask(t("这个对话正在运行"), t("目标主机上有进程正在使用它（{0}），但不在本窗口的终端里。再恢复一次会让两个进程同时写同一个会话。请先确认没有其他客户端在使用。", detail), t("仍然恢复"), true)) return;
  }
  launch("resume", record.directory, record);
}

function launch(action: "new" | "picker" | "resume" | "shell", directory: string, record?: AgentRecord) {
  const use = record?.tool ?? tool;
  const executable = listing?.tools.find((item) => item.tool === use)?.executable ?? "";
  if (action !== "shell" && !executable) { toast(t("这台主机上没有找到 {0}。", titles[use]), "error"); return; }
  const label = action === "shell" ? short(directory) : `${titles[use]} · ${record?.title || short(directory)}`;
  // 主机“连接时进入”为 tmux 时，Agent 放进独立的 tmux 会话：断线后重连只附着，不重跑命令（与 Mac 版一致）。
  const current = host(state.selected);
  const tmux = action !== "shell" && current && entryMultiplexer(current) === "tmux" ? `farport-agent-${crypto.randomUUID()}` : undefined;
  hooks.openTerminal({ kind: "ssh", hostId: state.selected!, agent: { tool: use, directory, executable, action, record, tmux }, label });
}

async function chooseDirectory(action: "new" | "picker" | "shell") {
  const directory = await promptText(action === "shell" ? t("在此目录新建终端") : action === "new" ? t("在此目录新建会话") : t("打开工具原生会话选择器"), t("工作目录（目标主机上的绝对路径）"), preset || (listing?.home ?? ""));
  if (directory) launch(action, directory);
}

function render() {
  if (!root || state.view !== "agents") return;
  const current = host(state.selected);
  clear(root);
  if (!current) { root.append(h("div", { class: "empty" }, h("p", null, t("请在左侧选择一台主机，查看它上面的 Agent 会话。")), h("p", { class: "muted" }, t("此版本只读取 SSH 主机上的会话。")))); return; }
  const has = (name: Tool) => Boolean(listing?.tools.find((item) => item.tool === name)?.executable);
  const installed = has(tool);
  // 与 Mac 版一致：工具登记了会话 ID 的进程精确对应；没有登记的归到同目录下最近活跃且未被占用的会话（标为推断），启动越晚的进程先挑。
  const records = (listing?.sessions ?? []).filter((record) => all || record.tool === tool);
  const processes = (listing?.live ?? []).filter((item) => all || item.tool === tool);
  const live = new Map<string, Live>(), inferred = new Set<string>();
  for (const process of processes.filter((item) => item.sessionID)) {
    const record = records.find((item) => item.tool === process.tool && item.sessionID.toLowerCase() === process.sessionID!.toLowerCase());
    if (record && !live.has(record.sessionID)) live.set(record.sessionID, process);
  }
  for (const process of processes.filter((item) => !item.sessionID).sort((a, b) => (a.elapsed ?? 0) - (b.elapsed ?? 0) || a.pid - b.pid)) {
    const candidate = records.filter((item) => item.tool === process.tool && item.directory === process.directory && !live.has(item.sessionID)).sort((a, b) => (b.lastActive ?? b.modified) - (a.lastActive ?? a.modified))[0];
    if (candidate) { live.set(candidate.sessionID, process); inferred.add(candidate.sessionID); }
  }
  const needle = query.trim().toLowerCase();
  const rank = (record: AgentRecord) => { const process = live.get(record.sessionID); return process ? (process.status === "busy" ? 0 : 1) : 2; };
  const rows = records.filter((record) => (!needle || [record.title, record.directory, record.sessionID].some((value) => value.toLowerCase().includes(needle))))
    .sort((a, b) => rank(a) - rank(b) || (b.lastActive ?? b.modified) - (a.lastActive ?? a.modified));
  const notes = (listing?.notices ?? []).filter((note) => note !== "python3-unavailable");
  root.append(
    h("div", { class: "view-head" },
      h("div", null, h("h1", null, t("Agent 会话")), h("p", { class: "muted" }, t("{0} 上 Claude Code、Codex、Pi 的会话记录。只读取名称、目录、ID 和时间，不读取聊天正文，不改写历史。", current.name))),
      h("div", { class: "actions" },
        h("button", { id: "agents-refresh", onclick: () => void load() }, t("刷新")),
        h("button", { id: "agents-shell", disabled: !listing, onclick: () => void chooseDirectory("shell") }, t("在此目录新建终端")),
        h("button", { id: "agents-picker", disabled: !installed, onclick: () => void chooseDirectory("picker") }, t("原生会话选择器")),
        h("button", { class: "primary", id: "agents-new", disabled: !installed, onclick: () => void chooseDirectory("new") }, t("新建会话")))),
    h("div", { class: "row between" },
      h("div", { class: "segmented" }, h("button", { class: all ? "active" : "", dataset: { tool: "all" }, onclick: () => { all = true; localStorage.setItem("farport.agentAll", "1"); listing = null; query = ""; void load(); } }, t("全部")),
        ...(Object.keys(titles) as Tool[]).map((item) => h("button", { class: !all && tool === item ? "active" : "", dataset: { tool: item }, onclick: () => { tool = item; all = false; localStorage.setItem("farport.agent", item); localStorage.setItem("farport.agentAll", "0"); listing = null; query = ""; void load(); } }, titles[item]))),
      h("input", { type: "search", id: "agents-search", placeholder: t("搜索会话名称、路径或完整 ID"), value: query, oninput: (event: Event) => { query = (event.target as HTMLInputElement).value; render(); const input = document.getElementById("agents-search") as HTMLInputElement; input.focus(); input.setSelectionRange(query.length, query.length); } })));
  if (loading) { root.append(h("p", { class: "muted", id: "agents-status" }, t("正在读取会话…"))); return; }
  if (error) { root.append(h("p", { class: "error", id: "agents-status" }, error)); return; }
  if (!listing) return;
  if (listing.notices.includes("python3-unavailable")) { root.append(h("p", { class: "error", id: "agents-status" }, t("目标主机没有 python3，无法读取会话记录。仍可使用“在此目录新建终端”。"))); return; }
  const status = [!all && !installed ? t("这台主机上没有找到 {0}。", titles[tool]) : "", !full ? t("每个工具只读取了最近 50 个会话文件") : "", t("{0} 条会话", rows.length), listing.truncated ? t("列表不完整：扫描达到时间或大小上限。") : "", notes.length > 0 ? t("提示：{0}", notes.join("、")) : ""].filter(Boolean).join(" · ");
  root.append(h("p", { class: listing.truncated || (!all && !installed) ? "error" : "muted", id: "agents-status" }, status,
    !full && h("button", { id: "agents-older", class: "link", onclick: () => { full = true; void load(); } }, t("读取更早的对话"))));
  for (const record of rows.slice(0, needle ? 500 : shownRows)) {
    const process = live.get(record.sessionID);
    const active = record.lastActive ?? record.modified;
    root.append(h("div", { class: "job agent-row", dataset: { session: record.sessionID } }, h("div", { class: "job-head" },
      h("div", { class: "agent-text" },
        all && h("span", { class: "badge first" }, titles[record.tool]), h("strong", null, record.title || t("未命名会话")), process && h("span", { class: "badge", title: inferred.has(record.sessionID) ? t("按工作目录推断，工具没有登记这个进程对应的会话。") : "" }, (process.status === "busy" ? t("工作中") : t("已打开")) + (inferred.has(record.sessionID) ? ` · ${t("推断")}` : "")),
        h("div", { class: "muted mono", title: record.directory }, `${short(record.directory)} · ${record.sessionID}`),
        // 来源：Windows 版只读取所选主机登录用户自己的会话记录（不含容器内的）。
        h("div", { class: "muted", dataset: { source: "host" } }, t("来源：{0} · 主机用户", host(state.selected)?.name ?? ""))),
      h("div", { class: "actions" },
        h("span", { class: "muted" }, ago(active) + (record.lastActive == null ? ` ${t("（文件时间）")}` : "")),
        h("button", { dataset: { action: "resume" }, disabled: !has(record.tool), onclick: () => void resume(record, process, inferred.has(record.sessionID)) }, process ? t("打开") : t("在新标签恢复"))))));
    const row = root.lastElementChild as HTMLElement;
    row.addEventListener("dblclick", () => { if (has(record.tool)) void resume(record, process, inferred.has(record.sessionID)); });
    row.addEventListener("contextmenu", (event) => menu(event, [
      { label: t("在新标签恢复"), disabled: !has(record.tool), action: () => void resume(record, process, inferred.has(record.sessionID)) },
      { label: t("在该目录打开终端"), action: () => launch("shell", record.directory) },
      null,
      { label: t("复制会话 ID"), action: () => void navigator.clipboard.writeText(record.sessionID).then(() => toast(t("已复制。"))) },
      { label: t("复制恢复命令"), action: () => void navigator.clipboard.writeText(record.tool === "claude" ? `claude --resume ${record.sessionID}` : record.tool === "codex" ? `codex resume ${record.sessionID}` : `pi --session '${record.file}'`).then(() => toast(t("已复制。"))) },
      { label: t("复制工作目录"), action: () => void navigator.clipboard.writeText(record.directory).then(() => toast(t("已复制。"))) },
    ]));
  }
  // 默认只显示前 20 条，可展开；搜索时不受此限制。
  if (!needle && rows.length > shownRows) root.append(h("p", { class: "muted" }, h("button", { id: "agents-more", class: "link", onclick: () => { shownRows = 500; render(); } }, t("显示其余 {0} 条", Math.min(rows.length, 500) - shownRows))));
  if (rows.length > 500) root.append(h("p", { class: "muted" }, t("仅显示前 {0} 行，可用搜索缩小范围。", 500)));
  if (rows.length === 0) root.append(h("div", { class: "empty" }, h("p", null, needle ? t("没有匹配的会话。") : all ? t("没有找到会话记录。") : t("没有找到 {0} 的会话记录。", titles[tool]))));
}

export function mountAgents(container: HTMLElement) {
  root = container;
  // 页面可见时每 10 秒只刷新运行状态，不重新扫描历史。
  setInterval(() => {
    const current = host(state.selected);
    if (state.view !== "agents" || !current || !listing || loading || document.hidden || document.querySelector(".overlay") || document.querySelector(".menu")) return;
    const token = generation, hostId = current.id;
    void invoke<Live[]>("agent_live", { hostId }).then((live) => { if (token === generation && listing && state.selected === hostId && Array.isArray(live)) { listing.live = live; const scroll = root.scrollTop; render(); root.scrollTop = scroll; } }, () => {});
  }, 10000);
}
/** 从终端打开（Ctrl+Alt+J）时带入该终端的当前目录，作为“新建会话 / 新建终端”的默认目录。 */
let preset = "";
export function presetAgentDirectory(directory: string) { preset = directory; }

export function showAgents() {
  if (shownHost !== state.selected) { shownHost = state.selected; listing = null; error = ""; query = ""; full = false; if (host(state.selected)) { void load(); return; } }
  render();
}
