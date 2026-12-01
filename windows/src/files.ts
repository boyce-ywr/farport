import { invoke } from "@tauri-apps/api/core";
import { open as pickFiles } from "@tauri-apps/plugin-dialog";
import { failure, t } from "./i18n";
import { openPreview, previewFull } from "./preview";
import { saveSettings, settings } from "./settings";
import { host, hooks, state } from "./state";
import { focusSourceTerminal, openSessions } from "./terminal";
import { ask, clear, dialog, formatSize, formatTime, h, menu, promptText, toast, type MenuItem } from "./ui";

interface Entry { name: string; path: string; size: number; modified: number; mode: number; isDir: boolean; isLink: boolean }
interface Listing { path: string; parent: string | null; entries: Entry[]; skipped: number }
type SortKey = "name" | "type" | "size" | "modified" | "mode";
interface Side {
  /** 列表已渲染的行数（大目录分批渲染）。 */
  drawn?: number;
  /** null 为此电脑。 */
  hostId: string | null; path: string; parent: string | null; entries: Entry[]; selected: Set<string>; anchor: string | null;
  element: HTMLElement; error: string; loading: boolean; token: number; shownPath?: string;
  filter: string; sort: { key: SortKey; descending: boolean } | null; history: string[]; skipped: number;
}
/** 每个来源各自记住目录、筛选、排序和访问历史；切换来源再切回来时恢复。 */
const remembered = new Map<string, { path: string; filter: string; sort: Side["sort"]; history: string[] }>();
const sourceKey = (hostId: string | null) => hostId ?? "local";
function switchSource(side: Side, hostId: string | null) {
  if (side.path !== "") remembered.set(sourceKey(side.hostId), { path: side.path, filter: side.filter, sort: side.sort, history: side.history });
  const saved = remembered.get(sourceKey(hostId));
  side.hostId = hostId; side.history = saved?.history ?? []; side.sort = saved?.sort ?? null;
  void load(side, saved?.path ?? "", true).then(() => { if (saved && side.hostId === hostId) { side.filter = saved.filter; render(side); } });
}
interface Bookmark { hostId: string | null; path: string }

let root: HTMLElement;
const sides: Side[] = [];
let focused = 0;
/** Ctrl+C / Ctrl+X 记下的项目；move 为剪切。 */
/** 文件的复制 / 剪切状态。存在本机浏览器存储里，各窗口共用：在一个窗口复制，可以到另一个窗口粘贴。 */
type FileClipboard = { hostId: string | null; paths: string[]; operation: "copy" | "move" };
const clipboardKey = "farport.fileClipboard";
function readClipboard(): FileClipboard | null { try { return JSON.parse(localStorage.getItem(clipboardKey) ?? "null") as FileClipboard | null; } catch { return null; } }
function writeClipboard(value: FileClipboard | null) { if (value) localStorage.setItem(clipboardKey, JSON.stringify(value)); else localStorage.removeItem(clipboardKey); clipboard = value; }
let clipboard: FileClipboard | null = readClipboard();
window.addEventListener("storage", (event) => { if (event.key === clipboardKey) clipboard = readClipboard(); });
let bookmarks: Bookmark[] = (() => { try { return JSON.parse(localStorage.getItem("farport.bookmarks") ?? "[]"); } catch { return []; } })();

function label(hostId: string | null): string { return hostId === null ? t("此电脑") : host(hostId)?.name ?? t("未知主机"); }
const permission = (entry: Entry) => (entry.mode & 0o777).toString(8).padStart(3, "0");
/** 文件类型列：文件夹、链接，或大写的扩展名。 */
function kind(entry: Entry): string {
  if (entry.isDir) return t("文件夹");
  if (entry.isLink) return t("链接");
  const dot = entry.name.lastIndexOf(".");
  return dot > 0 && dot < entry.name.length - 1 ? entry.name.slice(dot + 1).toUpperCase() : t("文件");
}

/** 当前显示的条目：按“隐藏文件”与筛选过滤，再排序。默认文件夹优先、名称自然排序；点击表头在升序、降序、默认间循环。 */
function visible(side: Side): Entry[] {
  const needle = side.filter.trim().toLowerCase();
  const list = side.entries.filter((entry) => (settings.showHiddenFiles || !entry.name.startsWith(".")) && (!needle || entry.name.toLowerCase().includes(needle)));
  const natural = (a: Entry, b: Entry) => a.name.localeCompare(b.name, undefined, { numeric: true, sensitivity: "base" });
  const { key, descending } = side.sort ?? { key: "name" as SortKey, descending: false };
  return list.sort((a, b) => {
    if (a.isDir !== b.isDir) return a.isDir ? -1 : 1;
    const order = key === "name" ? natural(a, b) : (key === "type" ? kind(a).localeCompare(kind(b)) : key === "mode" ? (a.mode & 0o777) - (b.mode & 0o777) : a[key] - b[key]) || natural(a, b);
    return descending ? -order : order;
  });
}
function chosen(side: Side): Entry[] { return visible(side).filter((entry) => side.selected.has(entry.path)); }

async function load(side: Side, path = side.path, back = false) {
  const token = ++side.token, previous = side.path;
  side.loading = true; side.error = "";
  render(side);
  try {
    const listing = await invoke<Listing>("files_list", { hostId: side.hostId, path });
    if (token !== side.token) return;
    Object.assign(side, { path: listing.path, parent: listing.parent, entries: listing.entries, loading: false, skipped: listing.skipped ?? 0 });
    if (listing.path !== previous) {
      side.selected.clear(); side.anchor = null; side.filter = "";
      if (!back && previous !== "") { side.history.push(previous); if (side.history.length > 100) side.history.shift(); }
    } else {
      // 刷新同一目录：保留仍然存在的选中项。
      const existing = new Set(listing.entries.map((entry) => entry.path));
      side.selected = new Set([...side.selected].filter((item) => existing.has(item)));
    }
  } catch (error) {
    if (token !== side.token) return;
    side.loading = false; side.error = failure(error);
  }
  render(side);
}

async function transfer(from: Side, to: Side, paths = chosen(from).map((entry) => entry.path), sourceHost = from.hostId, directory = to.path, operation: "copy" | "move" = "copy", rename?: string) {
  if (paths.length === 0) { toast(t("请先选择要传输的文件或文件夹。"), "error"); return; }
  try {
    await invoke("transfer_enqueue", { sources: paths.map((path) => ({ hostId: sourceHost, path })), destination: { hostId: to.hostId, path: directory }, operation, rename });
    toast(operation === "move" ? t("已加入移动队列：{0} 项 → {1}", paths.length, label(to.hostId)) : t("已加入传输队列：{0} 项 → {1}", paths.length, label(to.hostId)));
  } catch (error) { toast(failure(error), "error"); }
}

async function act(side: Side, action: "mkdir" | "touch" | "rename" | "delete" | "chmod") {
  const items = chosen(side);
  try {
    if (action === "mkdir" || action === "touch") {
      const name = await promptText(action === "mkdir" ? t("新建文件夹") : t("新建文本文件"), t("名称"), action === "touch" ? "untitled.txt" : "");
      if (!name) return;
      await invoke(action === "mkdir" ? "files_mkdir" : "files_touch", { hostId: side.hostId, parent: side.path, name });
    } else if (action === "rename") {
      if (items.length !== 1) return;
      const name = await promptText(t("重命名"), t("名称"), items[0].name);
      if (!name || name === items[0].name) return;
      await invoke("files_rename", { hostId: side.hostId, path: items[0].path, name });
    } else if (action === "chmod") {
      if (items.length !== 1 || side.hostId === null) return;
      const text = await promptText(t("修改权限"), t("输入三位八进制权限，例如 644 或 755。"), permission(items[0]));
      if (!text) return;
      if (!/^[0-7]{3}$/.test(text)) { toast(t("请输入三位八进制权限，例如 644 或 755。"), "error"); return; }
      await invoke("files_chmod", { hostId: side.hostId, path: items[0].path, mode: parseInt(text, 8) });
    } else {
      if (items.length === 0) return;
      const what = items.length === 1 ? `“${items[0].name}”` : t("{0} 个项目", items.length);
      // 确认框写明主机、目录和文件名，避免删错地方。
      const names = items.slice(0, 12).map((item) => item.name).join("\n") + (items.length > 12 ? `\n… ${t("另有 {0} 项", items.length - 12)}` : "");
      if (!await ask(t("删除"), t("将从 {0} 永久删除 {1}（文件夹会连同内容一起删除），无法恢复。", label(side.hostId), what) + `\n\n${side.path}\n${names}`, t("删除"), true)) return;
      // 逐项删除：一项失败不影响其余，结束后汇总报告失败项。
      const failed: string[] = [];
      for (const entry of items) {
        try { await invoke("files_delete", { hostId: side.hostId, paths: [entry.path] }); }
        catch (error) { failed.push(`${entry.name}：${failure(error)}`); }
      }
      if (failed.length > 0) void dialog(t("{0} 项未能删除", failed.length), [h("p", null, t("已删除 {0} 项。以下项目删除失败：", items.length - failed.length)), h("div", { class: "conflicts mono" }, ...failed.map((line) => h("div", null, line)))], [{ label: t("关闭"), value: "close" }]);
    }
  } catch (error) { toast(failure(error), "error"); }
  await load(side);
}

function copy(side: Side, operation: "copy" | "move") {
  const items = chosen(side);
  if (items.length === 0) return;
  writeClipboard({ hostId: side.hostId, paths: items.map((entry) => entry.path), operation });
  toast(operation === "move" ? t("已剪切 {0} 项，在目标分栏按 Ctrl+V 移动到那里。", items.length) : t("已复制 {0} 项，在目标分栏按 Ctrl+V 粘贴。", items.length));
}
function paste(side: Side, directory = side.path) {
  if (!clipboard) return;
  const pending = clipboard;
  if (pending.operation === "move") writeClipboard(null);
  void transfer(side, side, pending.paths, pending.hostId, directory, pending.operation);
}

function click(side: Side, entry: Entry, event: MouseEvent) {
  if (dragged) return;
  if (event.shiftKey && side.anchor) {
    const paths = visible(side).map((item) => item.path), a = paths.indexOf(side.anchor), b = paths.indexOf(entry.path);
    side.selected = new Set(paths.slice(Math.min(a, b), Math.max(a, b) + 1));
  } else if (event.ctrlKey) {
    if (side.selected.has(entry.path)) side.selected.delete(entry.path); else side.selected.add(entry.path);
    side.anchor = entry.path;
  } else { side.selected = new Set([entry.path]); side.anchor = entry.path; }
  refreshSelection(side);
  // 单击文件即在右侧预览（与 Mac 版一致）；稍作延迟，双击时不重复打开。
  clearTimeout(previewTimer);
  if (!event.shiftKey && !event.ctrlKey && !entry.isDir) previewTimer = window.setTimeout(() => { if (side.selected.size === 1 && side.selected.has(entry.path) && !previewFull()) preview(side, entry, false, true); }, 260);
}
let previewTimer = 0;

/** 选中项变化时只更新行的高亮、按钮和状态栏，不重建列表（重建会丢失滚动位置，也会打断双击）。 */
function refreshSelection(side: Side) {
  const element = side.element, shown = visible(side), count = chosen(side).length;
  const rows = element.querySelectorAll(".file-row");
  shown.forEach((entry, index) => rows[index]?.classList.toggle("selected", side.selected.has(entry.path)));
  const set = (action: string, disabled: boolean) => { const button = element.querySelector(`[data-action=${action}]`) as HTMLButtonElement | null; if (button) button.disabled = disabled; };
  set("rename", count !== 1); set("delete", count === 0); set("transfer", count === 0);
  const status = element.querySelector(".file-status");
  if (status) status.textContent = statusText(side);
}
function statusText(side: Side): string {
  const shown = visible(side).length, count = chosen(side).length, hidden = side.entries.length - shown;
  return (count > 0 ? t("{0} 项 · 已选 {1} 项", shown, count) : t("{0} 项", shown)) + (hidden > 0 ? ` · ${t("另有 {0} 项未显示", hidden)}` : "")
    + (side.skipped > 0 ? ` · ${t("跳过 {0} 个非 UTF-8 或含控制字符的文件名，请在目标主机处理", side.skipped)}` : "");
}

interface Drag { side: Side; entry: Entry; x: number; y: number; active: boolean; ghost: HTMLElement | null }
let drag: Drag | null = null;
/** 拖拽刚结束：忽略随后那次 click，避免改掉选中项。 */
let dragged = false;

/** 指针下的放置目标：文件夹行（放进该文件夹）或分栏（放进分栏当前目录）。放回原处时返回 null。 */
function dropTarget(x: number, y: number): { side: Side; directory: string; element: Element } | null {
  if (!drag) return null;
  const under = document.elementFromPoint(x, y);
  const pane = under?.closest(".file-pane"), side = sides.find((item) => item.element === pane);
  if (!side || !pane || side.loading || side.error) return null;
  const row = under?.closest(".file-row");
  const folder = row ? visible(side)[[...pane.querySelectorAll(".file-row")].indexOf(row)] : undefined;
  const moving = chosen(drag.side).map((entry) => entry.path);
  if (folder?.isDir && !(side === drag.side && moving.includes(folder.path))) return { side, directory: folder.path, element: row! };
  if (side === drag.side) return null;
  return { side, directory: side.path, element: pane.querySelector(".file-list")! };
}

function onDragMove(event: MouseEvent) {
  if (!drag) return;
  if (!drag.active) {
    if (Math.hypot(event.clientX - drag.x, event.clientY - drag.y) < 6) return;
    drag.active = true;
    // 拖的不是已选中的项时，改为只拖这一项。
    if (!drag.side.selected.has(drag.entry.path)) { drag.side.selected = new Set([drag.entry.path]); drag.side.anchor = drag.entry.path; refreshSelection(drag.side); }
    const count = chosen(drag.side).length;
    drag.ghost = h("div", { class: "drag-ghost" }, count === 1 ? drag.entry.name : t("{0} 个项目", count));
    document.body.append(drag.ghost);
    document.body.classList.add("dragging");
  }
  drag.ghost!.style.left = `${event.clientX + 14}px`; drag.ghost!.style.top = `${event.clientY + 12}px`;
  document.querySelectorAll(".drop-target").forEach((element) => element.classList.remove("drop-target"));
  dropTarget(event.clientX, event.clientY)?.element.classList.add("drop-target");
}

function onDragEnd(event: MouseEvent) {
  const current = drag;
  if (!current?.active) { drag = null; return; }
  const target = dropTarget(event.clientX, event.clientY);
  drag = null;
  current.ghost?.remove();
  document.body.classList.remove("dragging");
  document.querySelectorAll(".drop-target").forEach((element) => element.classList.remove("drop-target"));
  dragged = true; setTimeout(() => { dragged = false; }, 0);
  if (target) void transfer(current.side, target.side, chosen(current.side).map((entry) => entry.path), current.side.hostId, target.directory);
}

function saveBookmarks() { localStorage.setItem("farport.bookmarks", JSON.stringify(bookmarks)); }
function bookmarkItems(side: Side): (MenuItem | null)[] {
  const mine = bookmarks.filter((item) => item.hostId === side.hostId), saved = mine.some((item) => item.path === side.path);
  return [
    saved ? { label: t("移除收藏"), action: () => { bookmarks = bookmarks.filter((item) => !(item.hostId === side.hostId && item.path === side.path)); saveBookmarks(); } }
          : { label: t("收藏当前文件目录"), disabled: side.path === "", action: () => { bookmarks.push({ hostId: side.hostId, path: side.path }); saveBookmarks(); toast(t("已收藏 {0}", side.path)); } },
    mine.length > 0 ? null : undefined as unknown as null,
    ...mine.map((item) => ({ label: item.path, action: () => void load(side, item.path) })),
  ].filter((item) => item !== undefined);
}

/** 右键菜单：`entry` 为空时是空白处的菜单。 */
function contextMenu(side: Side, event: MouseEvent, entry?: Entry) {
  const index = sides.indexOf(side), other = sides[1 - index];
  if (focused !== index) { focused = index; sides.forEach((item, position) => item.element.classList.toggle("focused", position === focused)); }
  if (entry && !side.selected.has(entry.path)) { side.selected = new Set([entry.path]); side.anchor = entry.path; refreshSelection(side); }
  const items = entry ? chosen(side) : [], single = items.length === 1 ? items[0] : null, many = items.length > 1;
  const direction = index === 0 ? t("传输到右侧") : t("传输到左侧");
  menu(event, [
    single?.isDir && { label: t("打开"), action: () => void load(side, single.path) },
    single && !single.isDir && { label: t("快速预览"), action: () => preview(side, single) },
    single && !single.isDir && !single.isLink && single.size <= 512 * 1024 && { label: t("编辑"), action: () => preview(side, single, true) },
    items.length > 0 && { label: many ? t("传输 {0} 项到…", items.length).replace("…", ` ${label(other.hostId)}`) : `${direction} · ${label(other.hostId)}`, action: () => void transfer(side, other) },
    items.length > 0 && { label: many ? t("传输 {0} 项到…", items.length) : t("传输到…"), action: () => void transferTo(side) },
    items.length > 0 && null,
    items.length > 0 && { label: many ? t("复制 {0} 项", items.length) : t("复制"), action: () => copy(side, "copy") },
    items.length > 0 && { label: many ? t("剪切 {0} 项", items.length) : t("剪切（移动）"), action: () => copy(side, "move") },
    { label: clipboard ? (clipboard.operation === "move" ? t("粘贴（移动 {0} 项到这里）", clipboard.paths.length) : t("粘贴 {0} 项", clipboard.paths.length)) : t("粘贴"), disabled: !clipboard, action: () => paste(side, single?.isDir ? single.path : side.path) },
    single && { label: t("复制路径"), action: () => void navigator.clipboard.writeText(single.path).then(() => toast(t("已复制路径。"))) },
    !entry && { label: t("复制路径"), action: () => void navigator.clipboard.writeText(side.path).then(() => toast(t("已复制路径。"))) },
    null,
    single && { label: t("重命名"), action: () => void act(side, "rename") },
    single && side.hostId !== null && { label: `${t("修改权限")}（${permission(single)}）`, action: () => void act(side, "chmod") },
    items.length > 0 && { label: many ? t("删除 {0} 项…", items.length) : t("删除…"), danger: true, action: () => void act(side, "delete") },
    null,
    { label: t("新建文件夹"), action: () => void act(side, "mkdir") },
    { label: t("新建文本文件"), action: () => void act(side, "touch") },
    side.hostId !== null && { label: t("上传本地文件…"), action: () => void upload(side) },
    items.length > 0 && side.hostId !== null && { label: t("下载…"), action: () => void download(side) },
    { label: t("在此目录打开终端"), action: () => hooks.openTerminal(side.hostId === null ? { kind: "local", shell: state.shell } : { kind: "ssh", hostId: side.hostId, agent: { tool: "claude", directory: side.path, executable: "", action: "shell" } }) },
    null,
    ...bookmarkItems(side),
    null,
    { label: layout.vertical ? t("左右分栏") : t("上下分栏"), action: () => { layout.vertical = !layout.vertical; applyLayout(); } },
    { label: t("最大化 / 还原当前分栏"), action: () => { layout.maximized = layout.maximized >= 0 ? -1 : index; applyLayout(); } },
    { label: settings.showHiddenFiles ? t("不显示隐藏文件") : t("显示隐藏文件"), action: () => saveSettings({ showHiddenFiles: !settings.showHiddenFiles }) },
    { label: t("刷新"), action: () => void load(side) },
  ]);
}

function render(side: Side) {
  const index = sides.indexOf(side), other = sides[1 - index];
  const element = side.element;
  const scroll = (element.querySelector(".file-list") as HTMLElement | null)?.scrollTop ?? 0;
  const refocus = document.activeElement?.classList.contains("filter") && element.contains(document.activeElement);
  clear(element);
  element.classList.toggle("focused", focused === index);
  const sessions = openSessions();
  const source = h("select", { class: "source", onchange: (event: Event) => { const value = (event.target as HTMLSelectElement).value; switchSource(side, value === "" ? null : value); } },
    h("option", { value: "", selected: side.hostId === null }, t("此电脑")),
    ...state.hosts.map((item) => h("option", { value: item.id, selected: side.hostId === item.id }, item.name)),
    // 已打开的终端会话：选中即浏览该会话所在主机的文件。
    sessions.length > 0 && h("optgroup", { label: t("已打开的会话") }, ...sessions.map((item) => h("option", { value: item.hostId ?? "", dataset: { session: "1" } }, item.title))));
  const path = h("input", { class: "path mono", type: "text", spellcheck: "false", value: side.path, title: t("目录路径"),
    onkeydown: (event: KeyboardEvent) => { if (event.key === "Enter") void load(side, (event.target as HTMLInputElement).value.trim()); event.stopPropagation(); } });
  const shown = visible(side), count = chosen(side).length, remote = side.hostId !== null;
  const filter = h("input", { class: "filter", type: "search", placeholder: t("筛选当前目录"), value: side.filter,
    oninput: (event: Event) => { side.filter = (event.target as HTMLInputElement).value; render(side); },
    onkeydown: (event: KeyboardEvent) => { if (event.key === "Escape" && side.filter !== "") { side.filter = ""; render(side); } event.stopPropagation(); } });
  element.append(
    h("div", { class: "file-bar" }, source,
      h("button", { title: t("返回上次访问的目录"), dataset: { action: "back" }, disabled: side.history.length === 0, onclick: () => { const previous = side.history.pop(); if (previous !== undefined) void load(side, previous, true); } }, "←"),
      h("button", { title: t("主目录"), dataset: { action: "home" }, onclick: () => void load(side, "") }, "⌂"),
      h("button", { title: t("上一级"), dataset: { action: "up" }, disabled: side.parent === null, onclick: () => side.parent !== null && void load(side, side.parent) }, "↑"),
      path,
      sessions.some((item) => item.hostId === side.hostId) && h("button", { title: t("回到这个来源已打开的终端"), dataset: { action: "terminal" }, onclick: () => { focusSourceTerminal(side.hostId); } }, "⌨"),
      h("button", { title: t("目录收藏"), dataset: { action: "bookmarks" }, onclick: (event: MouseEvent) => menu(event, bookmarkItems(side)) }, bookmarks.some((item) => item.hostId === side.hostId && item.path === side.path) ? "★" : "☆"),
      h("button", { title: `${t("刷新")} (F5)`, dataset: { action: "refresh" }, onclick: () => void load(side) }, "⟳"),
      h("button", { title: t("最大化 / 还原当前分栏"), dataset: { action: "maximize" }, onclick: () => { layout.maximized = layout.maximized >= 0 ? -1 : index; applyLayout(); } }, layout.maximized === index ? "⤡" : "⤢")),
    h("div", { class: "file-bar" },
      h("button", { dataset: { action: "mkdir" }, onclick: () => void act(side, "mkdir") }, t("新建文件夹")),
      h("button", { dataset: { action: "rename" }, disabled: count !== 1, onclick: () => void act(side, "rename") }, t("重命名")),
      h("button", { class: "danger-text", dataset: { action: "delete" }, disabled: count === 0, onclick: () => void act(side, "delete") }, t("删除")),
      filter,
      h("label", { class: "check muted" }, h("input", { type: "checkbox", dataset: { action: "hidden" }, checked: settings.showHiddenFiles, onchange: (event: Event) => saveSettings({ showHiddenFiles: (event.target as HTMLInputElement).checked }) }), t("隐藏文件")),
      h("button", { class: "primary", dataset: { action: "transfer" }, disabled: count === 0, onclick: () => void transfer(side, other) }, index === 0 ? t("传输到右侧 →") : t("← 传输到左侧"))));
  const column = (key: SortKey, title: string, cls: string) => h("button", { class: `file-head-cell ${cls}`, dataset: { sort: key }, onclick: () => {
    side.sort = side.sort?.key !== key ? { key, descending: false } : !side.sort.descending ? { key, descending: true } : null;
    render(side);
  } }, title + (side.sort?.key === key ? (side.sort.descending ? " ▼" : " ▲") : ""));
  element.append(h("div", { class: "file-head" }, h("span", { class: "file-icon" }), column("name", t("名称"), "file-name"), column("type", t("文件类型"), "file-kind"), column("size", t("大小"), "file-size"), column("modified", t("修改时间"), "file-time"), remote && column("mode", t("权限"), "file-mode")));
  const list = h("div", { class: "file-list", tabindex: "0", oncontextmenu: (event: MouseEvent) => { if (!(event.target as HTMLElement).closest(".file-row")) contextMenu(side, event); } });
  if (side.loading) list.append(h("p", { class: "muted pad" }, t("正在读取…")));
  else if (side.error) list.append(h("p", { class: "error pad" }, side.error));
  else if (shown.length === 0) list.append(h("p", { class: "muted pad" }, side.entries.length === 0 ? t("空文件夹") : t("没有匹配的项目；可清除筛选或显示隐藏文件。")));
  else {
    // 大目录分批渲染：先画 400 行，滚到接近底部或需要定位更靠后的行时再接着画，避免一次创建上万个节点。
    const BATCH = 400;
    let drawn = 0;
    const more = h("div", { class: "muted pad file-more" });
    const draw = (until: number) => {
      const rows: HTMLElement[] = [];
      for (; drawn < Math.min(until, shown.length); drawn += 1) rows.push(row(shown[drawn]));
      more.before(...rows);
      more.textContent = drawn < shown.length ? t("已显示 {0} / {1} 项，继续滚动加载其余部分", drawn, shown.length) : "";
      more.style.display = drawn < shown.length ? "" : "none";
    };
    const row = (entry: Entry) => h("div", { class: `file-row ${side.selected.has(entry.path) ? "selected" : ""}`, dataset: { name: entry.name },
      onmousedown: (event: MouseEvent) => { if (event.button === 0) drag = { side, entry, x: event.clientX, y: event.clientY, active: false, ghost: null }; },
      onclick: (event: MouseEvent) => click(side, entry, event),
      oncontextmenu: (event: MouseEvent) => contextMenu(side, event, entry),
      ondblclick: () => { if (entry.isDir) void load(side, entry.path); else preview(side, entry); } },
      h("span", { class: "file-icon" }, entry.isDir ? "📁" : entry.isLink ? "🔗" : "📄"),
      h("span", { class: "file-name" }, entry.name),
      h("span", { class: "file-kind muted" }, kind(entry)),
      h("span", { class: "file-size muted" }, entry.isDir ? "" : formatSize(entry.size)),
      h("span", { class: "file-time muted" }, formatTime(entry.modified)),
      remote && h("span", { class: "file-mode muted mono" }, permission(entry)));
    list.append(more);
    // 重绘同一目录时画到上次已显示的位置，保证滚动位置能恢复。
    draw(Math.max(BATCH, side.shownPath === side.path ? side.drawn ?? 0 : 0));
    side.drawn = drawn;
    list.addEventListener("scroll", () => { if (drawn < shown.length && list.scrollTop + list.clientHeight > list.scrollHeight - 600) { draw(drawn + BATCH); side.drawn = drawn; } });
  }
  element.append(list, h("div", { class: "file-status muted" }, statusText(side)));
  // 同一目录重绘（刷新、筛选、排序）时保留滚动位置；进入别的目录回到顶部。
  if (side.shownPath === side.path) list.scrollTop = scroll;
  side.shownPath = side.path;
  if (refocus) { filter.focus(); filter.setSelectionRange(side.filter.length, side.filter.length); }
}

function preview(side: Side, entry: Entry, edit = false, docked = false) {
  clearTimeout(previewTimer);
  // 设备、管道、套接字等特殊文件不读取：读它们可能一直阻塞或产生副作用。
  const kind = entry.mode & 0o170000;
  if (kind !== 0 && kind !== 0o100000 && kind !== 0o120000 && !entry.isDir) { if (!docked) toast(t("设备、管道和套接字等特殊文件不能预览或编辑。"), "error"); return; }
  const describe = (item: Entry) => ({ hostId: side.hostId, path: item.path, name: item.name, size: item.size, modified: item.modified, isLink: item.isLink, label: label(side.hostId) });
  void openPreview(root, describe(entry), () => void load(side), edit, visible(side).filter((item) => !item.isDir).map(describe), docked);
}

/** 选择本机文件上传到当前目录。 */
async function upload(side: Side) {
  const chosen = await pickFiles({ multiple: true, title: t("上传本地文件…") });
  const paths = chosen === null ? [] : Array.isArray(chosen) ? chosen : [chosen];
  if (paths.length > 0) void transfer(side, side, paths, null);
}
/** 选择本机文件夹，把选中项下载到那里。 */
async function download(side: Side) {
  const folder = await pickFiles({ directory: true, multiple: false, title: t("下载…") });
  if (typeof folder !== "string") return;
  void transfer(side, { hostId: null, path: folder } as unknown as Side, chosen(side).map((entry) => entry.path), side.hostId, folder);
}

/** “传输到…”：任选目标主机和目录。 */
async function transferTo(side: Side) {
  const items = chosen(side);
  if (items.length === 0) return;
  const other = sides[1 - sides.indexOf(side)];
  const target = h("select", { id: "transfer-target" }, h("option", { value: "", selected: other.hostId === null }, t("此电脑")), ...state.hosts.map((item) => h("option", { value: item.id, selected: other.hostId === item.id }, item.name)));
  const path = h("input", { type: "text", class: "mono", spellcheck: "false", id: "transfer-path", value: other.path });
  // 换目标主机后，默认目录改为该主机的主目录。
  target.addEventListener("change", () => { const hostId = target.value === "" ? null : target.value; path.value = ""; void invoke<Listing>("files_list", { hostId, path: "" }).then((listing) => { if (path.value === "") path.value = listing.path; }, () => {}); });
  const move = h("input", { type: "checkbox", id: "transfer-move" });
  // 只传一项时可以改保存名称。
  const rename = items.length === 1 ? h("input", { type: "text", id: "transfer-name", spellcheck: "false", value: items[0].name }) : null;
  const choice = await dialog(t("传输文件"), [
    h("p", { class: "muted" }, items.slice(0, 5).map((item) => item.name).join("、") + (items.length > 5 ? ` ${t("另有 {0} 项", items.length - 5)}` : "")),
    h("label", null, t("目标"), target), h("label", null, t("目标文件夹"), path), rename ? h("label", null, t("保存名称"), rename) : "", h("label", { class: "check" }, move, t("移动（完成后删除源）")),
    h("p", { class: "muted" }, t("目标已有同名项目时不会直接覆盖，会在传输页等待你确认。"))],
    [{ label: t("取消"), value: "cancel" }, { label: t("加入传输队列"), value: "ok", kind: "primary" }]);
  if (choice !== "ok" || path.value.trim() === "") return;
  const saveAs = rename ? rename.value.trim() : "";
  if (rename && (saveAs === "" || /[\\/]/.test(saveAs))) { toast(t("保存名称不能为空，也不能包含 / 或 \\。"), "error"); return; }
  const destination = { hostId: target.value === "" ? null : target.value, path: path.value.trim() } as unknown as Side;
  void transfer(side, destination, items.map((item) => item.path), side.hostId, destination.path, move.checked ? "move" : "copy", rename && saveAs !== items[0].name ? saveAs : undefined);
}

const layout = { vertical: localStorage.getItem("farport.fileLayout") === "vertical", maximized: -1 };
function applyLayout() {
  const panes = root.querySelector(".file-panes") as HTMLElement;
  panes.classList.toggle("vertical", layout.vertical);
  panes.classList.toggle("single", layout.maximized >= 0);
  sides.forEach((side, index) => { side.element.style.display = layout.maximized >= 0 && layout.maximized !== index ? "none" : ""; });
  localStorage.setItem("farport.fileLayout", layout.vertical ? "vertical" : "horizontal");
}

function onKey(event: KeyboardEvent) {
  if (state.view !== "files" || previewFull() || document.querySelector(".overlay") || document.querySelector(".menu") || event.target instanceof HTMLInputElement || event.target instanceof HTMLSelectElement) return;
  const side = sides[focused], items = chosen(side);
  const key = event.key.toLowerCase();
  if (event.key === "F5") void load(side);
  else if (event.key === "F2") void act(side, "rename");
  else if (event.key === "Delete") void act(side, "delete");
  else if (event.key === "Backspace" && side.parent !== null) void load(side, side.parent);
  else if (event.altKey && event.key === "ArrowLeft") { const previous = side.history.pop(); if (previous !== undefined) void load(side, previous, true); }
  else if (event.key === "Enter" && items.length === 1 && items[0].isDir) void load(side, items[0].path);
  else if ((event.key === "Enter" || event.key === " ") && items.length === 1) preview(side, items[0]);
  else if (event.key === "ArrowDown" || event.key === "ArrowUp") {
    const shown = visible(side), current = shown.findIndex((entry) => entry.path === side.anchor);
    const next = shown[Math.max(0, Math.min(shown.length - 1, current + (event.key === "ArrowDown" ? 1 : -1)))];
    if (next) { side.selected = new Set([next.path]); side.anchor = next.path; refreshSelection(side); side.element.querySelectorAll(".file-row")[shown.indexOf(next)]?.scrollIntoView({ block: "nearest" }); }
  }
  else if (event.key === "Tab") { focused = 1 - focused; sides.forEach((item, position) => item.element.classList.toggle("focused", position === focused)); }
  else if (event.ctrlKey && key === "a") { side.selected = new Set(visible(side).map((entry) => entry.path)); refreshSelection(side); }
  else if (event.ctrlKey && key === "c" && items.length > 0) copy(side, "copy");
  else if (event.ctrlKey && key === "x" && items.length > 0) copy(side, "move");
  else if (event.ctrlKey && key === "v" && clipboard) paste(side);
  // 应用内没有复制过东西时，粘贴资源管理器里复制的文件：上传到当前目录。
  else if (event.ctrlKey && key === "v") void invoke<string[]>("clipboard_files").then((paths) => { if (paths.length > 0) void transfer(side, side, paths, null); else toast(t("没有可粘贴的文件。")); });
  else if (event.ctrlKey && key === "f") (side.element.querySelector(".filter") as HTMLElement | null)?.focus();
  else return;
  event.preventDefault();
}

export function mountFiles(container: HTMLElement) {
  root = container;
  const panes = h("div", { class: "file-panes" });
  for (const index of [0, 1]) {
    const element = h("div", { class: "file-pane", dataset: { side: index === 0 ? "left" : "right" }, onmousedown: () => { if (focused !== index) { focused = index; sides.forEach((side, position) => side.element.classList.toggle("focused", position === focused)); } } });
    sides.push({ hostId: null, path: "", parent: null, entries: [], selected: new Set(), anchor: null, element, error: "", loading: false, token: 0, filter: "", sort: null, history: [], skipped: 0 });
    panes.append(element);
    // 两个分栏之间的分隔线：拖动调整比例，双击恢复均分。
    if (index === 0) {
      const divider = h("div", { class: "file-divider", title: t("拖动调整分栏比例，双击恢复均分") });
      const apply = (ratio: number) => { sides[0].element.style.flex = `${ratio} 1 0`; sides[1].element.style.flex = `${1 - ratio} 1 0`; };
      divider.addEventListener("mousedown", (down) => {
        down.preventDefault();
        const move = (event: MouseEvent) => {
          const box = panes.getBoundingClientRect();
          const ratio = layout.vertical ? (event.clientY - box.top) / box.height : (event.clientX - box.left) / box.width;
          apply(Math.min(0.8, Math.max(0.2, ratio)));
        };
        const up = () => { window.removeEventListener("mousemove", move); window.removeEventListener("mouseup", up); document.body.classList.remove("resizing"); };
        window.addEventListener("mousemove", move); window.addEventListener("mouseup", up); document.body.classList.add("resizing");
      });
      divider.addEventListener("dblclick", () => apply(0.5));
      panes.append(divider);
    }
  }
  root.append(panes);
  applyLayout();
  window.addEventListener("keydown", onKey);
  window.addEventListener("mousemove", onDragMove);
  window.addEventListener("mouseup", onDragEnd);
}

let shown = false;
export function showFiles() {
  // 首次进入：左侧此电脑，右侧当前选中的主机。之后保留各分栏的位置，只在主机被删除时回退。
  if (!shown) { shown = true; sides[1].hostId = state.selected; sides.forEach((side) => void load(side, "")); return; }
  for (const side of sides) {
    if (side.hostId !== null && !host(side.hostId)) { side.hostId = null; void load(side, ""); } else render(side);
  }
}
/** “隐藏文件”设置变化后重绘。 */
export function redrawFiles() { if (shown) sides.forEach(render); }

/** 打开终端输出里点到的路径：文件进预览，文件夹在右侧分栏打开。`~` 按该主机的默认目录展开。 */
export async function openPath(hostId: string | null, path: string, mayBeNested: boolean) {
  try {
    if (path === "~" || path.startsWith("~/")) path = (await invoke<Listing>("files_list", { hostId, path: "" })).path + path.slice(1);
    const entry = await invoke<Entry | null>("files_stat", { hostId, path });
    if (!entry) { toast(t("在 {0} 上没有找到 {1}。", label(hostId), path) + (mayBeNested ? ` ${t("如果它在容器或嵌套环境里，暂不支持从这里打开。")}` : ""), "error"); return; }
    hooks.show("files");
    if (entry.isDir) { sides[1].hostId = hostId; focused = 1; await load(sides[1], path); return; }
    void openPreview(root, { hostId, path, name: entry.name || path.split(/[\\/]/).pop() || path, size: entry.size, modified: entry.modified, isLink: entry.isLink, label: label(hostId) }, () => {});
  } catch (error) { toast(failure(error), "error"); }
}

/** 侧栏“浏览文件”：把右侧分栏切到这台主机（或此电脑）。 */
export function browse(hostId: string | null) {
  const side = sides[1];
  if (!shown) { shown = true; side.hostId = hostId; sides.forEach((item) => void load(item, "")); return; }
  if (side.hostId === hostId) return;
  focused = 1;
  switchSource(side, hostId);
}

/** “文件区跟随终端目录”：右侧分栏静默切到终端报告的目录，不切换页面。 */
export function followDirectory(hostId: string | null, path: string) {
  const side = sides[1];
  if (!side || (side.hostId === hostId && side.path === path)) return;
  side.hostId = hostId; shown = true;
  void load(side, path);
}

/** 侧栏选择主机时，让右侧分栏跟随。 */
export function followHost(hostId: string | null) {
  if (!shown || sides[1].hostId === hostId) return;
  sides[1].hostId = hostId; sides[1].history = [];
  void load(sides[1], "");
}
/** 传输完成后刷新显示该位置的分栏。 */
export function refreshFiles(hostId: string | null, path: string) {
  if (!shown) return;
  for (const side of sides) if (side.hostId === hostId && side.path === path && !side.loading) void load(side);
}
/** 拖入窗口的本机文件：上传到指针所在分栏的当前目录。 */
export function dropIntoFiles(paths: string[], x: number, y: number): boolean {
  const element = document.elementFromPoint(x, y)?.closest(".file-pane");
  const side = sides.find((item) => item.element === element);
  if (!side) return false;
  void transfer(side, side, paths, null);
  return true;
}
