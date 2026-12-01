import { invoke } from "@tauri-apps/api/core";
import { failure, t } from "./i18n";
import { highlight } from "./highlight";
import { settings } from "./settings";
import { ask, clear, dialog, formatSize, formatTime, h, toast } from "./ui";

export interface PreviewTarget { hostId: string | null; path: string; name: string; size: number; modified: number; isLink: boolean; label: string }

const PAGE = 512 * 1024, IMAGE_LIMIT = 8 * 1024 * 1024, PDF_LIMIT = 32 * 1024 * 1024, MEDIA_LIMIT = 32 * 1024 * 1024 * 1024;
const images: Record<string, string> = { png: "image/png", jpg: "image/jpeg", jpeg: "image/jpeg", gif: "image/gif", webp: "image/webp", bmp: "image/bmp", ico: "image/x-icon", svg: "image/svg+xml" };
const media: Record<string, string> = { mp4: "video/mp4", webm: "video/webm", mov: "video/quicktime", m4v: "video/mp4", mp3: "audio/mpeg", wav: "audio/wav", ogg: "audio/ogg", m4a: "audio/mp4", flac: "audio/flac" };

const escape = (text: string) => text.replace(/[&<>"]/g, (char) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[char]!);

/** 小型 Markdown 渲染：标题、列表、引用、代码块、粗斜体、行内代码、链接文字。先整体转义，不执行嵌入的 HTML，不加载图片。 */
export function markdown(source: string): string {
  const inline = (text: string) => escape(text)
    .replace(/`([^`]+)`/g, "<code>$1</code>")
    .replace(/!\[([^\]]*)\]\(([^)\s]+)[^)]*\)/g, "<span class=\"muted\">[$1]</span>")
    .replace(/\[([^\]]+)\]\((https?:\/\/[^)\s]+)[^)]*\)/g, "<a class=\"md-link\" data-url=\"$2\" title=\"$2\">$1</a>")
    .replace(/\[([^\]]+)\]\(([^)\s]+)[^)]*\)/g, "<u title=\"$2\">$1</u>")
    .replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>").replace(/(^|[^*])\*([^*\s][^*]*)\*/g, "$1<em>$2</em>");
  const output: string[] = [];
  let list: "ul" | "ol" | null = null, code: string[] | null = null, paragraph: string[] = [];
  const flush = () => { if (paragraph.length > 0) { output.push(`<p>${paragraph.map(inline).join("<br>")}</p>`); paragraph = []; } if (list) { output.push(`</${list}>`); list = null; } };
  const lines = source.split(/\r?\n/);
  const cells = (row: string) => row.trim().replace(/^\||\|$/g, "").split("|").map((cell) => cell.trim());
  for (let number = 0; number < lines.length; number++) {
    const line = lines[number];
    // 表格：表头行、分隔行（---|---），之后连续的含 | 的行。
    if (!code && line.includes("|") && /^\s*\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?\s*$/.test(lines[number + 1] ?? "")) {
      flush();
      const rows: string[] = [];
      let next = number + 2;
      while (next < lines.length && lines[next].includes("|") && lines[next].trim() !== "") { rows.push(`<tr>${cells(lines[next]).map((cell) => `<td>${inline(cell)}</td>`).join("")}</tr>`); next += 1; }
      output.push(`<table><thead><tr>${cells(line).map((cell) => `<th>${inline(cell)}</th>`).join("")}</tr></thead><tbody>${rows.join("")}</tbody></table>`);
      number = next - 1;
      continue;
    }
    if (code) { if (/^\s*```/.test(line)) { output.push(`<pre>${escape(code.join("\n"))}</pre>`); code = null; } else code.push(line); continue; }
    if (/^\s*```/.test(line)) { flush(); code = []; continue; }
    const heading = /^(#{1,6})\s+(.*)$/.exec(line), item = /^\s*([-*+]|\d+[.)])\s+(.*)$/.exec(line);
    if (heading) { flush(); output.push(`<h${heading[1].length}>${inline(heading[2])}</h${heading[1].length}>`); }
    else if (/^\s*([-*_])\s*(\1\s*){2,}$/.test(line)) { flush(); output.push("<hr>"); }
    else if (item) {
      const kind = /\d/.test(item[1]) ? "ol" : "ul";
      if (paragraph.length > 0 || (list && list !== kind)) flush();
      if (!list) { list = kind; output.push(`<${kind}>`); }
      output.push(`<li>${inline(item[2])}</li>`);
    } else if (/^\s*>/.test(line)) { flush(); output.push(`<blockquote>${inline(line.replace(/^\s*>\s?/, ""))}</blockquote>`); }
    else if (line.trim() === "") flush();
    else { if (list) flush(); paragraph.push(line); }
  }
  if (code) output.push(`<pre>${escape(code.join("\n"))}</pre>`);
  flush();
  return output.join("\n");
}

async function sha256(bytes: Uint8Array): Promise<string> {
  return [...new Uint8Array(await crypto.subtle.digest("SHA-256", bytes as BufferSource))].map((byte) => byte.toString(16).padStart(2, "0")).join("");
}
const read = async (target: PreviewTarget, offset: number, length: number) => new Uint8Array(await invoke<ArrayBuffer>("files_read", { hostId: target.hostId, path: target.path, offset, length }));

let closeCurrent: (() => Promise<boolean>) | null = null;
/** 有预览面板打开时返回 true（文件页的快捷键据此让路）。 */
export function previewOpen(): boolean { return closeCurrent !== null; }
/** 预览是否占满整页（侧栏预览时文件列表仍可操作）。 */
let fullPage = false;
export function previewFull(): boolean { return closeCurrent !== null && fullPage; }
const DOCK_DEFAULT = 440;

/** 在 `container` 上方打开预览面板。`changed` 在保存成功后调用。 */
/** 行级差异：去掉相同的开头和结尾后，对中间部分做最长公共子序列；中间过大时只按整段替换显示。 */
function lineDiff(before: string, after: string): { kind: " " | "-" | "+"; text: string }[] {
  const a = before.split("\n"), b = after.split("\n");
  let head = 0; while (head < a.length && head < b.length && a[head] === b[head]) head += 1;
  let tail = 0; while (tail < a.length - head && tail < b.length - head && a[a.length - 1 - tail] === b[b.length - 1 - tail]) tail += 1;
  const x = a.slice(head, a.length - tail), y = b.slice(head, b.length - tail);
  const result: { kind: " " | "-" | "+"; text: string }[] = a.slice(Math.max(0, head - 3), head).map((text) => ({ kind: " " as const, text }));
  if (x.length * y.length > 4_000_000) { for (const text of x) result.push({ kind: "-", text }); for (const text of y) result.push({ kind: "+", text }); }
  else {
    const width = y.length + 1, table = new Uint32Array((x.length + 1) * width);
    for (let i = x.length - 1; i >= 0; i -= 1) for (let j = y.length - 1; j >= 0; j -= 1) table[i * width + j] = x[i] === y[j] ? table[(i + 1) * width + j + 1] + 1 : Math.max(table[(i + 1) * width + j], table[i * width + j + 1]);
    let i = 0, j = 0;
    while (i < x.length && j < y.length) {
      if (x[i] === y[j]) { result.push({ kind: " ", text: x[i] }); i += 1; j += 1; }
      else if (table[(i + 1) * width + j] >= table[i * width + j + 1]) { result.push({ kind: "-", text: x[i] }); i += 1; }
      else { result.push({ kind: "+", text: y[j] }); j += 1; }
    }
    for (; i < x.length; i += 1) result.push({ kind: "-", text: x[i] });
    for (; j < y.length; j += 1) result.push({ kind: "+", text: y[j] });
  }
  for (const text of a.slice(a.length - tail, a.length - tail + 3)) result.push({ kind: " ", text });
  return result;
}

async function confirmDiff(name: string, before: string, after: string): Promise<boolean> {
  const lines = lineDiff(before, after), added = lines.filter((line) => line.kind === "+").length, removed = lines.filter((line) => line.kind === "-").length;
  // 只保留改动行及其前后 3 行。
  const keep = lines.map((_, index) => lines.slice(Math.max(0, index - 3), index + 4).some((line) => line.kind !== " "));
  const rows: HTMLElement[] = [];
  lines.forEach((line, index) => {
    if (!keep[index]) { if (index > 0 && keep[index - 1]) rows.push(h("div", { class: "diff-gap" }, "⋯")); return; }
    if (rows.length < 2000) rows.push(h("div", { class: line.kind === "+" ? "diff-add" : line.kind === "-" ? "diff-del" : "" }, `${line.kind} ${line.text}`));
  });
  const choice = await dialog(t("保存前确认改动"), [h("p", { class: "muted", id: "diff-summary" }, t("{0}：新增 {1} 行，删除 {2} 行。", name, added, removed)), h("div", { class: "diff mono" }, ...rows)],
    [{ label: t("继续编辑"), value: "cancel" }, { label: t("保存"), value: "save", kind: "primary" }], (panel) => panel.classList.add("wide"));
  return choice === "save";
}

export async function openPreview(container: HTMLElement, target: PreviewTarget, changed: () => void, startEditing = false, siblings: PreviewTarget[] = [], docked = false) {
  if (closeCurrent && !await closeCurrent()) return;
  const extension = target.name.includes(".") ? target.name.split(".").pop()!.toLowerCase() : "";
  const body = h("div", { class: "preview-body" }), actions = h("div", { class: "actions" }), note = h("span", { class: "muted", id: "preview-note" });
  const panel = h("div", { class: "preview", dataset: { name: target.name } },
    h("div", { class: "preview-head" }, h("div", { class: "preview-title" }, h("strong", null, target.name), h("div", { class: "muted mono" }, `${target.label} · ${target.path}`)), note, actions), body);
  const position = siblings.findIndex((item) => item.path === target.path && item.hostId === target.hostId);
  let urls: string[] = [], dirty = false, saving = false;
  const cleanup: (() => void)[] = [];
  let base = { size: target.size, modified: target.modified, hash: "" };
  const close = async (): Promise<boolean> => {
    if (dirty && !await ask(t("放弃未保存的修改？"), t("“{0}”有未保存的修改，关闭后无法恢复。", target.name), t("放弃修改"), true)) return false;
    urls.forEach((url) => URL.revokeObjectURL(url));
    cleanup.forEach((action) => action());
    window.removeEventListener("keydown", onKey, true);
    panel.remove(); closeCurrent = null; fullPage = false;
    container.classList.remove("with-preview", "preview-single");
    return true;
  };
  let save: (() => Promise<void>) | null = null;
  const onKey = (event: KeyboardEvent) => {
    if (document.querySelector(".overlay") || !panel.isConnected || panel.offsetParent === null) return;
    if (event.key === "Escape") { event.preventDefault(); event.stopPropagation(); void close(); }
    else if (event.ctrlKey && event.key.toLowerCase() === "s") { event.preventDefault(); event.stopPropagation(); if (save) void save(); }
    else if (fullPage && (event.key === "ArrowLeft" || event.key === "ArrowRight") && position >= 0 && !(event.target instanceof HTMLTextAreaElement) && !(event.target instanceof HTMLInputElement) && !(event.target instanceof HTMLMediaElement)) {
      // ← → 切换同目录的其他文件。
      const next = siblings[position + (event.key === "ArrowRight" ? 1 : -1)];
      if (next) { event.preventDefault(); event.stopPropagation(); void openPreview(container, next, changed, false, siblings); }
    }
  };
  window.addEventListener("keydown", onKey, true);
  closeCurrent = close;
  const button = (id: string, label: string, onclick: () => void, kind = "") => h("button", { id, class: kind, onclick }, label);
  const closeButton = button("preview-close", t("关闭"), () => void close());
  // 侧栏预览：停靠在文件页右侧，左边缘可拖动调整宽度（双击恢复默认），可展开为整页。
  // 剩余宽度放不下两个文件分栏时，预览期间只保留当前分栏。
  const setWidth = (width: number) => { container.style.setProperty("--preview-width", `${width}px`); container.classList.toggle("preview-single", container.clientWidth - width < 900); };
  const dock = (on: boolean) => {
    fullPage = !on;
    panel.classList.toggle("docked", on); container.classList.toggle("with-preview", on);
    if (on) setWidth(Math.min(Math.max(280, Number(localStorage.getItem("farport.previewWidth")) || DOCK_DEFAULT), Math.max(280, container.clientWidth - 360)));
    else container.classList.remove("preview-single");
    expandButton.textContent = on ? t("展开") : t("收起到侧栏");
  };
  const expandButton = button("preview-expand", "", () => dock(fullPage));
  const grip = h("div", { class: "preview-grip", title: t("拖动调整预览宽度，双击恢复默认") });
  grip.addEventListener("mousedown", (down) => {
    down.preventDefault();
    const move = (event: MouseEvent) => { const width = Math.min(Math.max(280, container.getBoundingClientRect().right - event.clientX), Math.max(280, container.clientWidth - 360)); setWidth(width); localStorage.setItem("farport.previewWidth", String(Math.round(width))); };
    const up = () => { window.removeEventListener("mousemove", move); window.removeEventListener("mouseup", up); document.body.classList.remove("resizing"); };
    window.addEventListener("mousemove", move); window.addEventListener("mouseup", up); document.body.classList.add("resizing");
  });
  grip.addEventListener("dblclick", () => { localStorage.removeItem("farport.previewWidth"); dock(true); });
  panel.prepend(grip);
  actions.append(expandButton, closeButton);
  dock(docked && !startEditing);
  container.append(panel);
  const blob = async (type: string) => { const url = URL.createObjectURL(new Blob([(await read(target, 0, target.size)) as BlobPart], { type })); urls.push(url); return url; };
  const tooLarge = (limit: number) => body.append(h("div", { class: "empty" }, h("p", null, t("文件为 {0}，超过此类预览的上限 {1}。可传输到本机后查看。", formatSize(target.size), formatSize(limit)))));
  body.append(h("p", { class: "muted pad" }, t("正在读取…")));
  try {
    if (images[extension]) {
      clear(body);
      if (target.size > IMAGE_LIMIT) tooLarge(IMAGE_LIMIT); else body.append(h("img", { class: "preview-image", src: await blob(images[extension]) }));
      note.textContent = formatSize(target.size);
    } else if (extension === "pdf") {
      clear(body);
      if (target.size > PDF_LIMIT) tooLarge(PDF_LIMIT); else body.append(h("iframe", { class: "preview-frame", src: await blob("application/pdf") }));
      note.textContent = formatSize(target.size);
    } else if (media[extension]) {
      clear(body);
      if (target.size > MEDIA_LIMIT) tooLarge(MEDIA_LIMIT);
      else {
        // 音视频按需分段读取，不整个下载；只登记这一个文件，关闭预览即撤销。
        const token = await invoke<string>("media_open", { hostId: target.hostId, path: target.path, mime: media[extension] });
        cleanup.push(() => void invoke("media_close", { token }));
        body.append(h(media[extension].startsWith("video") ? "video" : "audio", { class: "preview-media", controls: true, preload: "metadata", src: `http://fpmedia.localhost/${token}` }));
      }
      note.textContent = formatSize(target.size);
    } else await text();
  } catch (error) { clear(body); body.append(h("p", { class: "error pad" }, failure(error))); }

  async function text() {
    let offset = 0;
    const pages = Math.max(1, Math.ceil(target.size / PAGE));
    const first = await read(target, 0, Math.min(PAGE, target.size) + (target.size <= PAGE ? 1 : 0));
    if (first.subarray(0, 8192).includes(0)) { clear(body); body.append(h("div", { class: "empty" }, h("p", null, t("这是二进制文件（{0}），不提供文本预览。", formatSize(target.size))))); return; }
    let utf8 = true, content = "";
    const decode = (bytes: Uint8Array) => { try { return new TextDecoder("utf-8", { fatal: true }).decode(bytes); } catch { utf8 = false; return new TextDecoder("utf-8").decode(bytes); } };
    content = decode(first);
    // 分页边界可能截断多字节字符，只有单页文件才能据此判断编码。
    if (pages > 1) utf8 = true;
    if (target.size <= PAGE) base.hash = await sha256(first);
    const editable = target.size <= PAGE && utf8 && !target.isLink;
    const renderable = extension === "md" || extension === "markdown" ? "markdown" : extension === "html" || extension === "htm" ? "html" : null;
    // Markdown 与 HTML 默认显示渲染结果（与 Mac 版一致），可切换到源码。
    let mode: "source" | "rendered" | "edit" = renderable ? "rendered" : "source";
    if (startEditing && editable) mode = "edit";
    const draftKey = `farport.draft:${target.hostId ?? "local"}:${target.path}`;
    let editor: HTMLTextAreaElement | null = null;
    let scripts = settings.allowHTMLScriptsByDefault;
    let follow: number | null = null;
    const stopFollow = () => { if (follow !== null) { clearInterval(follow); follow = null; } };
    cleanup.push(stopFollow);
    // 跟随末尾：每 2 秒检查文件，有变化时重读最后 512 KiB 并滚到底部。
    const tail = async (force: boolean) => {
      const entry = await invoke<{ size: number; modified: number } | null>("files_stat", { hostId: target.hostId, path: target.path });
      if (!entry) { stopFollow(); note.textContent = t("文件已不存在。"); return; }
      if (!force && entry.size === target.size && entry.modified === target.modified) return;
      target.size = entry.size; target.modified = entry.modified;
      const start = Math.max(0, entry.size - PAGE);
      const text = new TextDecoder("utf-8").decode(await read(target, start, PAGE));
      const view = body.querySelector(".preview-text");
      if (view) { view.textContent = text; body.scrollTop = body.scrollHeight; }
      note.textContent = [formatSize(target.size), formatTime(target.modified), t("跟随末尾，每 2 秒刷新")].join(" · ");
    };
    save = async () => {
      if (mode !== "edit" || !editor || saving || !dirty) return;
      // 保存前显示差异，确认后才写入。
      if (!await confirmDiff(target.name, content, editor.value)) { editor.focus(); return; }
      saving = true; editor.disabled = true; note.textContent = t("正在保存…");
      try {
        const saved = await invoke<{ size: number; modified: number; hash: string }>("files_save", { hostId: target.hostId, path: target.path, text: editor.value, baseSize: base.size, baseModified: base.modified, baseHash: base.hash });
        base = saved; content = editor.value; dirty = false; target.size = saved.size; target.modified = saved.modified;
        note.textContent = t("已保存"); setTimeout(() => { if (!dirty && note.textContent === t("已保存")) describe(); }, 2000);
        changed();
        localStorage.removeItem(draftKey);
      } catch (error) {
        // 保存失败：把草稿留在本机，关闭后再打开这个文件可以恢复。
        try { localStorage.setItem(draftKey, JSON.stringify({ text: editor.value, time: Date.now() })); } catch { /* 本机存储已满时放弃 */ }
        toast(`${failure(error)} ${t("草稿已保存在本机，重新打开这个文件时可恢复。")}`, "error"); describe();
      }
      finally { saving = false; editor.disabled = false; editor.focus(); }
    };
    const describe = () => {
      note.textContent = [position >= 0 && siblings.length > 1 ? `${position + 1}/${siblings.length}` : "", formatSize(target.size), formatTime(target.modified), pages > 1 ? t("第 {0} / {1} 页", offset / PAGE + 1, pages) : "", !utf8 ? t("非 UTF-8 文本，只读") : "", target.isLink ? t("符号链接，只读") : "", dirty ? t("未保存") : ""].filter(Boolean).join(" · ");
    };
    let site: string | null = null;
    const draw = async () => {
      clear(body); clear(actions); editor = null; stopFollow();
      if (mode === "edit") {
        editor = h("textarea", { class: "preview-editor mono", id: "preview-editor", spellcheck: "false" });
        editor.value = content;
        // 上次保存失败留下的草稿：询问是否恢复。
        const saved = (() => { try { return JSON.parse(localStorage.getItem(draftKey) ?? "null") as { text: string; time: number } | null; } catch { return null; } })();
        if (saved && saved.text !== content) {
          const area = editor;
          void ask(t("恢复未保存的草稿？"), t("“{0}”在 {1} 有一份保存失败时留下的草稿。恢复后仍需保存才会写入文件。", target.name, formatTime(Math.floor(saved.time / 1000))), t("恢复草稿")).then((yes) => {
            if (yes && editor === area) { area.value = saved.text; area.dispatchEvent(new Event("input")); } else if (!yes) localStorage.removeItem(draftKey);
          });
        }
        // Markdown 编辑时右侧实时渲染。
        const live = renderable === "markdown" ? h("div", { class: "preview-markdown" }) : null;
        if (live) live.innerHTML = markdown(content);
        editor.addEventListener("input", () => { dirty = editor!.value !== content; if (live) live.innerHTML = markdown(editor!.value); describe(); });
        // Tab 输入制表符而不是移走焦点。
        editor.addEventListener("keydown", (event) => { if (event.key === "Tab" && !event.ctrlKey) { event.preventDefault(); document.execCommand("insertText", false, "\t"); } });
        body.append(live ? h("div", { class: "preview-split" }, editor, live) : editor);
        // 编辑工具栏：撤销、重做、剪切、复制、粘贴、全选。
        const command = (id: string, label: string, name: string) => button(id, label, () => { editor!.focus(); document.execCommand(name); });
        actions.append(command("edit-undo", t("撤销"), "undo"), command("edit-redo", t("重做"), "redo"), command("edit-cut", t("剪切"), "cut"), command("edit-copy", t("复制"), "copy"),
          button("edit-paste", t("粘贴"), () => void invoke<string>("clipboard_text").then((text) => { editor!.focus(); document.execCommand("insertText", false, text); })),
          button("edit-all", t("全选"), () => { editor!.focus(); editor!.select(); }));
        actions.append(button("preview-save", `${t("保存")} (Ctrl+S)`, () => void save!(), "primary"),
          button("preview-done", t("结束编辑"), async () => { if (dirty && !await ask(t("放弃未保存的修改？"), t("“{0}”有未保存的修改，关闭后无法恢复。", target.name), t("放弃修改"), true)) return; dirty = false; mode = renderable === "markdown" ? "rendered" : "source"; void draw(); }));
        requestAnimationFrame(() => editor?.focus());
      } else {
        if (mode === "rendered" && renderable === "markdown") {
          const view = h("div", { class: "preview-markdown" });
          view.innerHTML = markdown(content);
          // 链接：确认后用默认浏览器打开。
          view.addEventListener("click", async (event) => { const url = (event.target as HTMLElement).closest<HTMLElement>(".md-link")?.dataset.url; if (url && await ask(t("在浏览器中打开链接？"), url, t("打开"))) void invoke("open_url", { url }).catch((error) => toast(failure(error), "error")); });
          body.append(view);
        }
        // HTML 预览放在无权限的沙箱里：不运行脚本，不能访问应用。
        // 网页预览：经只开放该 HTML 所在目录的本机地址加载，样式、图片等同目录资源可用；外部网络请求被响应头里的内容安全策略阻止。
        // 沙箱不给同源权限，默认不运行脚本。
        else if (mode === "rendered" && renderable === "html") {
          if (site === null) {
            const cut = Math.max(target.path.lastIndexOf("/"), target.path.lastIndexOf("\\"));
            const token = site = await invoke<string>("site_open", { hostId: target.hostId, directory: target.path.slice(0, cut) || "/" });
            cleanup.push(() => void invoke("site_close", { token }));
          }
          body.append(h("iframe", { class: "preview-frame light", sandbox: scripts ? "allow-scripts" : "", src: `http://fpsite.localhost/${site}/${encodeURIComponent(target.name)}?v=${base.modified}-${base.size}` }));
          note.title = t("仅本机可访问 · 范围：当前 HTML 所在目录");
        }
        else {
          const view = h("pre", { class: "preview-text mono" });
          const colored = highlight(content, target.name);
          if (colored === null) view.textContent = content; else view.innerHTML = colored;
          body.append(view);
        }
        if (renderable) actions.append(button("preview-toggle", mode === "rendered" ? t("源码") : t("预览"), () => { mode = mode === "rendered" ? "source" : "rendered"; void draw(); }));
        if (renderable === "html" && mode === "rendered") actions.append(button("preview-scripts", scripts ? t("禁用脚本") : t("允许脚本"), () => { scripts = !scripts; void draw(); }));
        if (renderable === "html" && mode === "rendered" && site !== null) actions.append(button("preview-browser", t("在浏览器打开"), () => void invoke<string>("site_browse", { token: site, name: encodeURIComponent(target.name), scripts })
          .then((url) => { note.dataset.url = url; toast(scripts ? t("已在浏览器打开（允许脚本）。地址仅本机可访问，关闭预览后失效。") : t("已在浏览器打开（脚本已禁用）。地址仅本机可访问，关闭预览后失效。")); }, (error) => toast(failure(error), "error"))));
        if (pages > 1) actions.append(
          button("preview-prev", t("上一页"), () => void page(offset - PAGE)), button("preview-next", t("下一页"), () => void page(offset + PAGE)), button("preview-last", t("末尾"), () => void page((pages - 1) * PAGE)));
        if (mode === "source") actions.append(button("preview-follow", t("跟随末尾"), async () => {
          if (follow !== null) { stopFollow(); void draw(); return; }
          document.getElementById("preview-follow")?.classList.add("primary");
          try { await tail(true); follow = window.setInterval(() => void tail(false).catch(() => stopFollow()), 2000); } catch (error) { toast(failure(error), "error"); }
        }));
        if (editable) actions.append(button("preview-edit", t("编辑"), () => { dock(false); mode = "edit"; void draw(); }));
        else if (target.size > PAGE) actions.append(h("span", { class: "muted" }, t("超过 512 KiB，只读")));
      }
      actions.append(expandButton, closeButton);
      describe();
    };
    const page = async (next: number) => {
      if (next < 0 || next >= target.size || next === offset) return;
      try { content = new TextDecoder("utf-8").decode(await read(target, next, PAGE)); offset = next; void draw(); body.scrollTop = 0; }
      catch (error) { toast(failure(error), "error"); }
    };
    void draw();
  }
}

/** 切换主机或离开文件页前调用；有未保存修改且用户不放弃时返回 false。 */
export async function closePreview(): Promise<boolean> { return closeCurrent ? closeCurrent() : true; }
