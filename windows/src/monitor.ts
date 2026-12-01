import { Channel, invoke } from "@tauri-apps/api/core";
import { failure, t } from "./i18n";
import { host, state } from "./state";
import { clear, formatSize, h } from "./ui";

interface Process { pid: number; user: string; name: string; identity: string; rss?: number; cpuSeconds?: number; elapsed?: number; cpu?: number }
interface Network { name: string; received: number; sent: number; receiveRate?: number; sendRate?: number }
interface Disk { mount: string; total: number; used: number; free: number }
interface Port { transport: string; local: string; remote: string; state: string; pid?: number }
interface Snapshot {
  time: number; info: Record<string, string>; warnings: string[]; memoryTotal?: number; memoryUsed?: number; uptime?: number;
  cpuTotal?: number; cpuIdle?: number; cpuPercent?: number; processes: Process[]; networks: Network[]; disks: Disk[]; ports: Port[];
}
type MonitorEvent = { kind: "platform"; platform: string } | { kind: "sample"; text: string; time: number } | { kind: "error"; message: string };
type Tab = "overview" | "processes" | "network" | "system";
type SortKey = "pid" | "user" | "name" | "cpu" | "rss" | "elapsed";

const number = (text: string): number | undefined => { const value = Number(text); return text !== "" && Number.isFinite(value) && value >= 0 ? value : undefined; };

/** Linux /proc/net 的十六进制地址（小端按 32 位分组）转为可读形式。 */
function linuxAddress(value: string): string | null {
  const [address, portText] = value.split(":");
  if (!portText || ![8, 32].includes(address.length)) return null;
  const bytes: number[] = [];
  for (let offset = 0; offset < address.length; offset += 8) {
    const word = [0, 2, 4, 6].map((index) => parseInt(address.slice(offset + index, offset + index + 2), 16));
    if (word.some(Number.isNaN)) return null;
    bytes.push(...word.reverse());
  }
  const port = parseInt(portText, 16);
  if (bytes.length === 4) return `${bytes.join(".")}:${port}`;
  const groups = Array.from({ length: 8 }, (_, index) => ((bytes[index * 2] << 8) | bytes[index * 2 + 1]).toString(16));
  return `[${groups.join(":")}]:${port}`;
}

/** 解析采集脚本的制表符分隔输出；格式与 Mac 版 MonitorSnapshot.parse 一致。 */
export function parse(text: string, time: number): Snapshot | null {
  const lines = text.split(/\r?\n/);
  const marker = lines.findIndex((line) => line.replace("﻿", "").trim() === "FARPORT_MONITOR_V1");
  if (marker < 0) return null;
  const snapshot: Snapshot = { time, info: {}, warnings: [], processes: [], networks: [], disks: [], ports: [] };
  for (const line of lines.slice(marker + 1)) {
    const parts = line.split("\t");
    if (parts[0] === "info" && parts.length === 3) snapshot.info[parts[1]] = parts[2].slice(0, 1000);
    else if (parts[0] === "warning" && parts.length === 2) snapshot.warnings.push(parts[1]);
    else if (parts[0] === "memory" && parts.length === 3) {
      snapshot.memoryTotal = number(parts[1]); snapshot.memoryUsed = number(parts[2]);
      if (snapshot.memoryTotal !== undefined && snapshot.memoryUsed !== undefined && snapshot.memoryUsed > snapshot.memoryTotal) snapshot.memoryUsed = undefined;
    } else if (parts[0] === "uptime" && parts.length === 2) snapshot.uptime = number(parts[1]);
    else if (parts[0] === "cpu" && parts.length === 3) { snapshot.cpuTotal = number(parts[1]); snapshot.cpuIdle = number(parts[2]); }
    else if (parts[0] === "cpuPercent" && parts.length === 2) { const value = number(parts[1]); if (value !== undefined && value <= 100) snapshot.cpuPercent = value; }
    else if (parts[0] === "process" && parts.length === 8) {
      const pid = Number(parts[1]);
      if (Number.isInteger(pid) && pid > 0 && snapshot.processes.length < 2000) snapshot.processes.push({ pid, user: parts[2], name: parts[6], identity: parts[7], rss: number(parts[3]), cpuSeconds: number(parts[4]), elapsed: number(parts[5]) });
    } else if (parts[0] === "network" && parts.length === 4) {
      const received = number(parts[2]), sent = number(parts[3]);
      if (received !== undefined && sent !== undefined && !snapshot.networks.some((item) => item.name === parts[1])) snapshot.networks.push({ name: parts[1], received, sent });
    } else if (parts[0] === "disk" && parts.length === 5) {
      const total = number(parts[2]), used = number(parts[3]), free = number(parts[4]);
      if (total && used !== undefined && free !== undefined && used <= total) snapshot.disks.push({ mount: parts[1], total, used, free });
    } else if ((parts[0] === "port" || parts[0] === "portHex") && parts.length === 6 && snapshot.ports.length < 4000) {
      const local = parts[0] === "port" ? parts[2] : linuxAddress(parts[2]), remote = parts[0] === "port" ? parts[3] : linuxAddress(parts[3]);
      const pid = Number(parts[5]);
      if (local !== null && remote !== null) snapshot.ports.push({ transport: parts[1], local, remote, state: parts[4], pid: parts[5] !== "" && Number.isInteger(pid) ? pid : undefined });
    }
  }
  const seen = new Set<string>();
  snapshot.ports = snapshot.ports.filter((port) => { const key = [port.transport, port.local, port.remote, port.state, port.pid ?? ""].join("|"); return !seen.has(key) && seen.add(key); }).sort((a, b) => a.local.localeCompare(b.local));
  snapshot.networks.sort((a, b) => a.name.localeCompare(b.name));
  return snapshot;
}

/** 用上一次采样计算 CPU 占用和网卡速率。 */
export function measure(snapshot: Snapshot, previous: Snapshot | null) {
  if (!previous) return;
  const elapsed = (snapshot.time - previous.time) / 1000;
  if (elapsed <= 0 || elapsed >= 60 || (snapshot.uptime !== undefined && previous.uptime !== undefined && snapshot.uptime < previous.uptime)) return;
  const { cpuTotal: total, cpuIdle: idle } = snapshot, { cpuTotal: oldTotal, cpuIdle: oldIdle } = previous;
  if (total !== undefined && idle !== undefined && oldTotal !== undefined && oldIdle !== undefined && total > oldTotal && idle >= oldIdle && idle - oldIdle <= total - oldTotal) snapshot.cpuPercent = (1 - (idle - oldIdle) / (total - oldTotal)) * 100;
  const old = new Map(previous.processes.map((process) => [process.pid, process]));
  for (const process of snapshot.processes) {
    const before = old.get(process.pid);
    if (before && process.identity !== "" && process.identity === before.identity && process.cpuSeconds !== undefined && before.cpuSeconds !== undefined && process.cpuSeconds >= before.cpuSeconds) process.cpu = ((process.cpuSeconds - before.cpuSeconds) / elapsed) * 100;
  }
  const oldNetworks = new Map(previous.networks.map((network) => [network.name, network]));
  for (const network of snapshot.networks) {
    const before = oldNetworks.get(network.name);
    if (before && network.received >= before.received && network.sent >= before.sent) { network.receiveRate = (network.received - before.received) / elapsed; network.sendRate = (network.sent - before.sent) / elapsed; }
  }
}

let root: HTMLElement, content: HTMLElement, toolbar: HTMLElement, status: HTMLElement;
let session: number | null = null, generation = 0;
let target: string | null | undefined;
let platform = "", latest: Snapshot | null = null, info: Record<string, string> = {}, error = "", paused = false, seconds = 2;
let history: { time: number; cpu?: number; memory?: number }[] = [];
let tab: Tab = "overview", processQuery = "", portQuery = "";
let sort: { key: SortKey; ascending: boolean } | null = null;

const dash = "—";
const size = (value?: number) => (value === undefined ? dash : formatSize(value));
const percent = (value?: number) => (value === undefined ? dash : `${value.toFixed(1)}%`);
function duration(value?: number): string {
  if (value === undefined) return dash;
  const total = Math.floor(value), days = Math.floor(total / 86400), hours = Math.floor((total % 86400) / 3600), minutes = Math.floor((total % 3600) / 60);
  return days > 0 ? t("{0} 天 {1} 小时", days, hours) : hours > 0 ? t("{0} 小时 {1} 分", hours, minutes) : t("{0} 分 {1} 秒", minutes, total % 60);
}

function stop() {
  generation += 1;
  if (session !== null) { void invoke("monitor_stop", { id: session }); session = null; }
}

async function start() {
  stop();
  const token = generation;
  error = "";
  const output = new Channel<MonitorEvent>();
  output.onmessage = (event) => {
    if (token !== generation) return;
    if (event.kind === "platform") platform = event.platform;
    else if (event.kind === "error") { error = failure(event.message); session = null; }
    else {
      const snapshot = parse(event.text, event.time);
      if (!snapshot) error = t("监控响应无法识别；未展示推测数据。");
      else {
        measure(snapshot, latest);
        if (Object.keys(snapshot.info).length > 0) info = snapshot.info;
        latest = snapshot; error = "";
        history.push({ time: snapshot.time, cpu: snapshot.cpuPercent, memory: snapshot.memoryTotal && snapshot.memoryUsed !== undefined ? (snapshot.memoryUsed / snapshot.memoryTotal) * 100 : undefined });
        history = history.filter((point) => point.time >= snapshot.time - 15 * 60 * 1000);
      }
    }
    draw();
  };
  session = await invoke<number>("monitor_start", { hostId: target ?? null, seconds, output });
  if (token !== generation) { void invoke("monitor_stop", { id: session }); session = null; }
}

function chart(key: "cpu" | "memory"): SVGElement {
  const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
  svg.setAttribute("viewBox", "0 0 300 60"); svg.setAttribute("preserveAspectRatio", "none"); svg.classList.add("chart");
  const points = history.filter((point) => point[key] !== undefined);
  if (points.length > 1) {
    const first = points[0].time, span = Math.max(1, points[points.length - 1].time - first);
    const line = document.createElementNS("http://www.w3.org/2000/svg", "polyline");
    line.setAttribute("points", points.map((point) => `${(((point.time - first) / span) * 300).toFixed(1)},${(58 - (Math.min(100, point[key]!) / 100) * 56).toFixed(1)}`).join(" "));
    svg.append(line);
  }
  return svg;
}

function table(headers: (string | HTMLElement)[], rows: (string | HTMLElement)[][], numeric: number[] = []): HTMLElement {
  return h("table", { class: "grid" }, h("thead", null, h("tr", null, ...headers.map((header, index) => h("th", { class: numeric.includes(index) ? "num" : "" }, header)))),
    h("tbody", null, ...rows.map((row) => h("tr", null, ...row.map((cell, index) => h("td", { class: numeric.includes(index) ? "num" : "" }, cell))))));
}

function sortedProcesses(snapshot: Snapshot): Process[] {
  const needle = processQuery.trim().toLowerCase();
  const list = snapshot.processes.filter((process) => !needle || process.name.toLowerCase().includes(needle) || String(process.pid).includes(needle) || process.user.toLowerCase().includes(needle));
  // 默认 CPU 降序；缺失值始终在末尾，同值按 PID 升序。
  const { key, ascending } = sort ?? { key: "cpu" as SortKey, ascending: false };
  return list.sort((a, b) => {
    const x = a[key], y = b[key];
    if (x === undefined || y === undefined) return x === y ? a.pid - b.pid : x === undefined ? 1 : -1;
    const order = typeof x === "string" ? x.localeCompare(y as string) : (x as number) - (y as number);
    return order === 0 ? a.pid - b.pid : ascending ? order : -order;
  });
}

function drawToolbar() {
  clear(toolbar);
  if (tab === "processes") toolbar.append(h("input", { type: "search", id: "process-search", placeholder: t("搜索进程名、PID 或用户"), value: processQuery, oninput: (event: Event) => { processQuery = (event.target as HTMLInputElement).value; draw(); } }));
  if (tab === "network") toolbar.append(h("input", { type: "search", id: "port-search", placeholder: t("搜索端口、地址或 PID"), value: portQuery, oninput: (event: Event) => { portQuery = (event.target as HTMLInputElement).value; draw(); } }));
}

function draw() {
  if (!root || state.view !== "monitor") return;
  status.className = error ? "error" : "muted";
  status.textContent = error || (paused && latest ? t("当前显示上次成功采样，不是实时数据。") : latest ? "" : t("正在识别系统并采集…"));
  clear(content);
  const snapshot = latest;
  if (!snapshot) return;
  if (tab === "overview") {
    const card = (title: string, value: string, note: string, graph?: SVGElement) => h("div", { class: "card stat" }, h("div", { class: "muted" }, title), h("div", { class: "stat-value" }, value), h("div", { class: "muted" }, note), graph);
    content.append(
      h("div", { class: "cards" },
        card("CPU", percent(snapshot.cpuPercent), t("整机 0–100%；首次采样可能无数据"), chart("cpu")),
        card(t("内存"), size(snapshot.memoryUsed), t("总计 {0}", size(snapshot.memoryTotal)), chart("memory")),
        card(t("运行时间"), duration(snapshot.uptime), info.os ?? platform)),
      h("p", { class: "muted" }, t("最近 15 分钟 · 仅保留本次连接内存记录")),
      h("h2", null, t("磁盘与挂载点")),
      table([t("挂载点"), t("已用 / 总量"), t("可用空间"), t("使用率")], snapshot.disks.map((disk) => [h("span", { class: "mono" }, disk.mount), `${formatSize(disk.used)} / ${formatSize(disk.total)}`, formatSize(disk.free),
        h("span", { class: "usage" }, h("span", { class: "bar" }, h("span", { style: `width:${((disk.used / disk.total) * 100).toFixed(0)}%` })), `${((disk.used / disk.total) * 100).toFixed(0)}%`)]), [1, 2, 3]));
  } else if (tab === "processes") {
    const header = (key: SortKey, label: string) => h("button", { class: "sort", dataset: { sort: key }, onclick: () => {
      // 升序 → 降序 → 默认
      sort = sort?.key !== key ? { key, ascending: true } : sort.ascending ? { key, ascending: false } : null;
      draw();
    } }, label + (sort?.key === key ? (sort.ascending ? " ▲" : " ▼") : ""));
    const list = sortedProcesses(snapshot);
    content.append(
      h("p", { class: "muted" }, t("可见进程 {0} 个。只读查看，不提供结束进程操作。", snapshot.processes.length) + (list.length > 300 ? ` ${t("仅显示前 {0} 行，可用搜索缩小范围。", 300)}` : "")),
      table([header("pid", "PID"), header("user", t("用户")), header("name", t("名称")), header("cpu", "CPU"), header("rss", t("内存")), header("elapsed", t("运行时间"))],
        list.slice(0, 300).map((process) => [String(process.pid), process.user, process.name, percent(process.cpu), size(process.rss), duration(process.elapsed)]), [0, 3, 4, 5]),
      h("p", { class: "muted" }, t("进程 CPU 按单核 100% 计算，可超过 100%；首个采样显示 —。内存为 RSS / Working Set，不读取命令行参数。")));
  } else if (tab === "network") {
    const needle = portQuery.trim().toLowerCase();
    const ports = snapshot.ports.filter((port) => !needle || [port.transport, port.local, port.remote, port.state, String(port.pid ?? "")].some((value) => value.toLowerCase().includes(needle)));
    const rate = (value?: number) => (value === undefined ? dash : `${formatSize(value)}/s`);
    content.append(
      table([t("网卡"), t("下行"), t("上行"), t("累计接收"), t("累计发送")], snapshot.networks.map((network) => [network.name, rate(network.receiveRate), rate(network.sendRate), formatSize(network.received), formatSize(network.sent)]), [1, 2, 3, 4]),
      h("p", { class: "muted" }, t("网卡流量：接收为下行，发送为上行。虚拟网卡可能重复计数，因此不合并为整机总速率。")),
      h("h2", null, t("TCP 监听 / UDP 绑定端口")),
      ports.length === 0 ? h("p", { class: "muted" }, t("没有可见端口；权限或工具限制见下方说明。")) : table([t("协议"), t("监听地址"), t("状态"), "PID"], ports.slice(0, 500).map((port) => [port.transport, h("span", { class: "mono" }, port.local), port.state, port.pid === undefined ? dash : String(port.pid)]), [3]));
  } else {
    const group = (title: string, rows: [string, string][]) => h("div", { class: "card" }, h("strong", null, title), ...rows.filter(([, key]) => info[key]).map(([label, key]) => h("div", { class: "kv" }, h("span", { class: "muted" }, label), h("span", { class: "selectable" }, info[key]))));
    content.append(h("div", { class: "cards" },
      group(t("操作系统"), [[t("操作系统"), "os"], [t("内核版本"), "kernel"], [t("架构"), "architecture"], [t("主机名"), "hostname"]]),
      group(t("硬件"), [[t("硬件型号"), "model"], [t("CPU 型号"), "cpuModel"], [t("逻辑核心"), "logicalCPUs"], [t("物理核心"), "physicalCPUs"]]),
      group(t("当前登录用户"), [[t("当前登录用户"), "username"], [t("用户标识"), "uid"], [t("主目录"), "home"], [t("Shell / 采集环境"), "shell"], [t("用户组"), "groups"]])),
      h("p", { class: "muted" }, t("仅显示当前连接用户，不读取密码、密钥、环境变量或硬件序列号。")));
  }
  const notes = [...new Set(snapshot.warnings)].sort();
  content.append(h("p", { class: "muted foot" }, t("— 表示不可用或尚无差分采样，不代表零。内存口径由各系统提供，不宜直接跨系统对比。") + (notes.length > 0 ? ` ${t("不可用的指标：{0}", notes.join("、"))}` : "")
    + (platform === "termux" ? ` ${t("Termux 只能显示 Android 允许当前应用访问的资源；没有 root 时通常看不到全机进程和端口。")}` : "")));
}

function build() {
  clear(root);
  const tabs: [Tab, string][] = [["overview", "概览"], ["processes", "进程"], ["network", "网络与端口"], ["system", "系统与用户"]];
  const name = target ? host(target)?.name ?? t("未知主机") : t("此电脑");
  status = h("p", { id: "monitor-status" });
  toolbar = h("div", { class: "row" });
  content = h("div", { id: "monitor-content" });
  root.append(
    h("div", { class: "view-head" },
      h("div", null, h("h1", null, `${t("主机监控")} · ${name}`), h("p", { class: "muted" }, t("只读 · 不安装组件 · 不自动提权 · 离开页面停止采集"))),
      h("div", { class: "actions" },
        h("label", { class: "inline muted" }, t("刷新间隔"), h("select", { id: "monitor-interval", onchange: (event: Event) => { seconds = Number((event.target as HTMLSelectElement).value); if (!paused) void start(); } },
          ...[2, 5, 10, 30].map((value) => h("option", { value: String(value), selected: value === seconds }, t("{0} 秒", value))))),
        h("button", { id: "monitor-pause", onclick: () => { paused = !paused; if (paused) stop(); else void start(); build(); draw(); } }, paused ? t("继续采集") : t("暂停采集")))),
    h("div", { class: "row between" },
      h("div", { class: "segmented" }, ...tabs.map(([id, title]) => h("button", { class: tab === id ? "active" : "", dataset: { tab: id }, onclick: () => { tab = id; build(); draw(); } }, t(title)))),
      toolbar),
    status, content);
  drawToolbar();
}

export function mountMonitor(container: HTMLElement) { root = container; }
/** 进入监控页或切换主机时调用。 */
export function showMonitor() {
  if (target !== state.selected) { target = state.selected; latest = null; info = {}; history = []; platform = ""; paused = false; processQuery = ""; portQuery = ""; }
  build(); draw();
  if (!paused) void start();
}
/** 离开监控页时停止采集。 */
export function hideMonitor() { stop(); }
