import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { refreshFiles } from "./files";
import { failure, t } from "./i18n";
import { notifyLongTask } from "./settings";
import { state } from "./state";
import { ask, clear, dialog, formatSize, h, toast } from "./ui";

interface Endpoint { hostId: string | null; path: string }
interface Job {
  id: string; name: string; source: Endpoint; destination: Endpoint; sourceLabel: string; destinationLabel: string;
  status: "queued" | "running" | "awaitingConfirmation" | "completed" | "failed" | "cancelled" | "paused";
  total: number; done: number; message: string; conflicts: string[]; operation: "copy" | "move"; conflictKind?: "replace" | "merge" | "";
}

const statusText: Record<Job["status"], string> = { queued: "等待中", running: "传输中", awaitingConfirmation: "等待覆盖确认", completed: "已完成", failed: "传输失败", cancelled: "已取消", paused: "已暂停" };
let root: HTMLElement;
let jobs: Job[] = [];
const finished = new Set<string>();
const started = new Map<string, number>();
/** 侧栏角标：进行中或等待确认的任务数。 */
export let pending = 0;
let onChange = () => {};

const act = (id: string, action: string) => void invoke("transfer_action", { id, action });
/** 后端的“此电脑”是固定中文，其余为主机名称。 */
const place = (label: string) => (label === "此电脑" ? t("此电脑") : label);

async function showConflicts(job: Job) {
  const result = await dialog(t("目标已存在，是否覆盖？"),
    [h("p", { id: "conflict-kind" }, h("span", { class: "badge first" }, job.conflictKind === "merge" ? t("合并文件夹") : t("替换文件")),
       job.conflictKind === "merge"
         ? t("{0} → {1}：目标位置已有同名文件夹“{2}”。继续会把内容合并进去：下面 {3} 个同名文件被替换，文件夹里的其他内容保留。", place(job.sourceLabel), place(job.destinationLabel), job.name, job.conflicts.length)
         : t("{0} → {1}：目标位置已有同名文件，继续会替换它。", place(job.sourceLabel), place(job.destinationLabel))),
     h("p", { class: "muted" }, t(job.message)),
     h("div", { class: "conflicts mono" }, ...job.conflicts.map((path) => h("div", null, path)))],
    [{ label: t("取消此任务"), value: "cancel" }, { label: t("暂不处理"), value: "later" }, { label: job.conflictKind === "merge" ? t("合并并继续") : t("替换并继续"), value: "approve", kind: "danger" }]);
  if (result === "approve") act(job.id, "approve");
  if (result === "cancel") act(job.id, "cancel");
}

function render() {
  if (!root || state.view !== "transfers") return;
  clear(root);
  root.append(h("div", { class: "view-head" },
    h("div", null, h("h1", null, t("传输")), h("p", { class: "muted" }, t("本机上传下载与跨主机传输，共用一个队列，最多 2 路并行。"))),
    h("div", { class: "actions" },
      h("button", { id: "transfers-clear-failed", disabled: !jobs.some((job) => ["failed", "cancelled"].includes(job.status)), onclick: () => act("", "clear-failed") }, t("清除失败 / 已取消")),
      h("button", { id: "transfers-clear", disabled: !jobs.some((job) => ["completed", "failed", "cancelled"].includes(job.status)), onclick: () => act("", "clear") }, t("清除已结束记录")))));
  if (jobs.length === 0) root.append(h("div", { class: "empty" }, h("p", null, t("还没有传输任务。在“文件”页选择项目后传输到另一侧。"))));
  for (const job of [...jobs].reverse()) {
    const fraction = job.total > 0 ? Math.min(1, job.done / job.total) : job.status === "completed" ? 1 : 0;
    root.append(h("div", { class: `job ${job.status}`, dataset: { name: job.name, status: job.status } },
      h("div", { class: "job-head" },
        h("div", null, h("strong", null, job.name), job.operation === "move" && h("span", { class: "badge" }, t("移动")), h("div", { class: "muted", title: `${t("源：{0}", job.source.path)}\n${t("目标：{0}", job.destination.path)}` }, `${place(job.sourceLabel)} → ${place(job.destinationLabel)}`, h("span", { class: "mono" }, `  ${job.destination.path}`))),
        h("div", { class: "actions" },
          h("span", { class: "muted" }, job.status === "completed" ? formatSize(job.total) : `${formatSize(job.done)} / ${formatSize(job.total)}` + (job.status === "running" && speeds.get(job.id) ? ` · ${formatSize(speeds.get(job.id)!)}/s` : "")),
          h("span", { class: `status ${job.status}` }, t(statusText[job.status])),
          job.status === "awaitingConfirmation" && h("button", { class: "primary", dataset: { action: "conflicts" }, onclick: () => void showConflicts(job) }, t("查看冲突")),
          ["queued", "running"].includes(job.status) && h("button", { dataset: { action: "pause" }, title: t("暂停并保留断点"), onclick: () => act(job.id, "pause") }, t("暂停")),
          job.status === "paused" && h("button", { class: "primary", dataset: { action: "retry" }, title: t("校验并继续"), onclick: () => act(job.id, "retry") }, t("继续")),
          job.status === "paused" && h("button", { dataset: { action: "discard" }, onclick: () => act(job.id, "remove") }, t("放弃")),
          ["failed", "cancelled"].includes(job.status) && h("button", { dataset: { action: "retry" }, onclick: () => act(job.id, "retry") }, t("重试")),
          ["queued", "running", "awaitingConfirmation"].includes(job.status) && h("button", { dataset: { action: "cancel" }, onclick: async () => { if (job.status !== "running" || await ask(t("取消传输？"), t("“{0}”正在传输。取消后已传的部分保留为临时文件，重试时会核对后继续。", job.name), t("取消传输"), true)) act(job.id, "cancel"); } }, t("取消")),
          job.status === "completed" && job.destination.hostId === null && h("button", { dataset: { action: "reveal" }, title: t("在资源管理器中显示"), onclick: () => void invoke("reveal_local", { path: `${job.destination.path.replace(/[\\/]$/, "")}\\${job.name}` }).catch((error) => toast(failure(error), "error")) }, t("定位")),
          ["completed", "failed", "cancelled"].includes(job.status) && h("button", { class: "icon", dataset: { action: "remove" }, title: t("清除这条记录"), onclick: () => act(job.id, "remove") }, "×"))),
      h("div", { class: "progress" }, h("div", { style: `width:${(fraction * 100).toFixed(1)}%` })),
      job.message && h("div", { class: job.status === "failed" ? "error" : "muted" }, t(job.message))));
  }
}

/** 各任务的传输速度（字节/秒），由相邻两次进度推算。 */
const speeds = new Map<string, number>(), samples = new Map<string, { done: number; time: number }>();

function update(next: Job[]) {
  const now = performance.now();
  for (const job of next) {
    const last = samples.get(job.id);
    if (job.status !== "running") { speeds.delete(job.id); samples.delete(job.id); continue; }
    if (!last) { samples.set(job.id, { done: job.done, time: now }); continue; }
    if (now - last.time >= 1000) { speeds.set(job.id, Math.max(0, (job.done - last.done) / ((now - last.time) / 1000))); samples.set(job.id, { done: job.done, time: now }); }
  }
  jobs = next;
  pending = jobs.filter((job) => ["queued", "running", "awaitingConfirmation", "paused"].includes(job.status)).length;
  for (const job of jobs) {
    if (job.status === "running" && !started.has(job.id)) started.set(job.id, Date.now());
    if (["completed", "failed"].includes(job.status) && started.has(job.id)) {
      // 长任务提醒：只提醒运行超过 30 秒的传输，内容不含路径。
      const seconds = (Date.now() - started.get(job.id)!) / 1000;
      started.delete(job.id);
      if (seconds >= 30) void notifyLongTask(job.status === "completed" ? t("传输已完成") : t("传输失败"), `${job.name} · ${place(job.sourceLabel)} → ${place(job.destinationLabel)}`);
    }
    if (job.status === "completed" && !finished.has(job.id)) {
      finished.add(job.id); refreshFiles(job.destination.hostId, job.destination.path);
      // 移动完成后，源所在的目录也要刷新。
      if (job.operation === "move") refreshFiles(job.source.hostId, job.source.path.replace(/[\\/][^\\/]+[\\/]?$/, "") || "/");
    }
    if (job.status !== "completed") finished.delete(job.id);
  }
  onChange();
  render();
}

/** 冲突横幅：任何页面都显示等待覆盖确认的任务，确认前不覆盖，其他任务继续。 */
export function conflictBanner(slot: HTMLElement) {
  const waiting = jobs.filter((job) => job.status === "awaitingConfirmation");
  slot.replaceChildren(...waiting.slice(0, 3).map((job) => h("div", { class: "banner", dataset: { job: job.name } },
    h("div", { class: "grow" }, h("strong", null, t("{0}：目标已存在，是否覆盖？", job.name)),
      h("div", { class: "muted" }, t("{0} · {1} 项冲突 · 确认前不覆盖，其他任务继续", place(job.destinationLabel), job.conflicts.length))),
    h("button", { dataset: { action: "view" }, onclick: () => void showConflicts(job) }, t("查看冲突")),
    h("button", { dataset: { action: "cancel" }, onclick: () => act(job.id, "cancel") }, t("取消此任务")),
    h("button", { class: "primary", dataset: { action: "approve" }, onclick: () => act(job.id, "approve") }, t("覆盖 / 合并并继续")))),
    waiting.length > 3 ? h("div", { class: "banner muted" }, t("另有 {0} 个任务等待覆盖确认，见传输页。", waiting.length - 3)) : "");
}

export async function mountTransfers(container: HTMLElement, changed: () => void) {
  root = container; onChange = changed;
  await listen<Job[]>("transfers", (event) => update(event.payload));
  update(await invoke<Job[]>("transfers_list"));
}
export function showTransfers() { render(); }
