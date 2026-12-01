// 终端可视化输入框：在窗格底部编辑长文本、整理附件，确认后一次写入终端输入行（默认不回车）。
// 草稿按终端保存，重启后保留；附件在发送时才上传。
import { invoke } from "@tauri-apps/api/core";
import { open as pickFiles } from "@tauri-apps/plugin-dialog";
import { failure, t } from "./i18n";
import { dialog, h, menu, toast } from "./ui";

export interface ComposerItem { path: string; name: string }
interface Attachment extends ComposerItem { tag: string; image: boolean; staged: boolean }
interface Draft { text: string; attachments: Attachment[]; counter: number; height: number }
interface Sent { text: string; attachments: Attachment[]; time: number }
interface Saved { drafts: Record<string, Draft>; recent: Sent[] }

export interface ComposerHost {
  /** 草稿的归属：同一来源的终端共用一份草稿。 */
  key(): string;
  connected(): boolean;
  /** 上传附件（如有）并把 `compose(各附件带引号的路径)` 的结果写入终端；成功返回 true。 */
  send(items: ComposerItem[], compose: (paths: string[]) => string, enter: boolean): Promise<boolean>;
  refit(): void;
  focusTerminal(): void;
}
export interface Composer {
  element: HTMLElement;
  toggle(open?: boolean): void;
  expanded(): boolean;
  add(items: { path?: string; data?: string; name: string }[]): Promise<void>;
  hasDraft(): boolean;
  discard(): void;
}

const LIMIT = 256 * 1024, RECENT = 20;
const imageName = /\.(png|jpe?g|gif|webp|bmp|tiff?)$/i;

function load(): Saved {
  try { const saved = JSON.parse(localStorage.getItem("farport.composer") ?? "{}") as Partial<Saved>; return { drafts: saved.drafts ?? {}, recent: saved.recent ?? [] }; }
  catch { return { drafts: {}, recent: [] }; }
}
function store(saved: Saved) {
  localStorage.setItem("farport.composer", JSON.stringify(saved));
  // 暂存目录里不再被草稿或“最近发送”引用的剪贴板图片随即删除；用户自己的文件不动。
  const keep = [...Object.values(saved.drafts), ...saved.recent].flatMap((item) => item.attachments).filter((item) => item.staged).map((item) => item.path);
  void invoke("composer_sweep", { keep }).catch(() => {});
}
const bytes = (text: string) => new TextEncoder().encode(text).length;

export function createComposer(host: ComposerHost): Composer {
  const saved = load().drafts[host.key()];
  const draft: Draft = saved ?? { text: "", attachments: [], counter: 0, height: 150 };
  /** 标签被删掉的附件：撤销删除后标签重新出现时恢复。 */
  let removed: Attachment[] = [];
  let open = false, sending = false;

  const editor = h("textarea", { class: "composer-editor", spellcheck: "false", placeholder: t("在这里编辑要发送到终端的内容。Enter 换行，Ctrl+Enter 发送，Ctrl+Shift+Enter 发送并回车。") });
  const cards = h("div", { class: "composer-cards" });
  const note = h("span", { class: "muted composer-note" });
  const strip = h("button", { class: "composer-strip", onclick: () => toggle(true) });
  const grip = h("div", { class: "composer-grip", title: t("拖动调整高度") });
  const sendButton = h("button", { class: "primary", dataset: { action: "send" }, title: "Ctrl+Enter", onclick: () => void send(false) }, t("发送到终端"));
  const sendEnterButton = h("button", { dataset: { action: "send-enter" }, title: "Ctrl+Shift+Enter", onclick: () => void send(true) }, t("发送并回车"));
  const panel = h("div", { class: "composer-panel" }, grip, cards, editor,
    h("div", { class: "composer-actions" },
      h("button", { dataset: { action: "add" }, onclick: () => void choose() }, t("添加附件")),
      h("button", { dataset: { action: "recent" }, onclick: (event: MouseEvent) => recentMenu(event) }, t("最近发送")),
      note, h("div", { class: "spacer" }),
      h("button", { dataset: { action: "collapse" }, onclick: () => toggle(false) }, t("收起")), sendEnterButton, sendButton));
  const element = h("div", { class: "composer" }, strip, panel);
  editor.value = draft.text;

  const persist = () => {
    const all = load();
    if (draft.text === "" && draft.attachments.length === 0) delete all.drafts[host.key()]; else all.drafts[host.key()] = draft;
    store(all);
  };
  const render = () => {
    element.classList.toggle("open", open);
    panel.style.height = `${draft.height}px`;
    const has = draft.text !== "" || draft.attachments.length > 0;
    strip.textContent = has ? t("编辑输入…（有草稿）") : t("编辑输入…");
    strip.classList.toggle("has-draft", has);
    cards.replaceChildren(...draft.attachments.map((item) => h("div", { class: "composer-card", dataset: { tag: item.tag }, title: item.path, onclick: () => void preview(item) },
      h("span", { class: "badge first" }, item.tag), h("span", { class: "composer-card-name" }, item.name),
      h("button", { class: "icon", title: t("移除"), onclick: (event: MouseEvent) => { event.stopPropagation(); remove(item); } }, "×"))));
    cards.style.display = draft.attachments.length > 0 ? "" : "none";
    const size = bytes(draft.text);
    note.textContent = size > LIMIT ? t("超过 256 KB 上限，无法发送") : draft.attachments.length > 0 ? t("{0} 个附件，发送时才上传", draft.attachments.length) : "";
    note.classList.toggle("error", size > LIMIT);
    sendButton.disabled = sendEnterButton.disabled = sending || !has || size > LIMIT;
  };
  /** 文本变化后同步附件：标签不在了就移除附件，标签回来了（撤销）就恢复。 */
  const sync = () => {
    draft.text = editor.value;
    const gone = draft.attachments.filter((item) => !draft.text.includes(item.tag));
    const back = removed.filter((item) => draft.text.includes(item.tag));
    if (gone.length > 0 || back.length > 0) {
      draft.attachments = [...draft.attachments.filter((item) => !gone.includes(item)), ...back];
      removed = [...removed.filter((item) => !back.includes(item)), ...gone];
    }
    persist(); render();
  };
  const remove = (item: Attachment) => {
    // 经编辑器删除标签，这样 Ctrl+Z 能把标签和附件一起恢复。
    const index = editor.value.indexOf(item.tag);
    if (index >= 0) { editor.focus(); editor.setSelectionRange(index, index + item.tag.length); document.execCommand("delete"); }
    sync();
  };
  async function preview(item: Attachment) {
    if (!item.image) { toast(item.path); return; }
    try {
      const data = await invoke<ArrayBuffer>("files_read", { hostId: null, path: item.path, offset: 0, length: 32 * 1024 * 1024 });
      const url = URL.createObjectURL(new Blob([data]));
      await dialog(`${item.tag} · ${item.name}`, [h("img", { class: "composer-preview", src: url })], [{ label: t("关闭"), value: "close" }], (root) => root.classList.add("wide"));
      URL.revokeObjectURL(url);
    } catch (error) { toast(failure(error), "error"); }
  }
  async function add(items: { path?: string; data?: string; name: string }[]) {
    const fresh: Attachment[] = [];
    for (const item of items) {
      let path = item.path, staged = false;
      try { if (path === undefined) { path = await invoke<string>("composer_stage", { name: item.name, data: item.data ?? "" }); staged = true; } }
      catch (error) { toast(failure(error), "error"); continue; }
      const image = imageName.test(item.name);
      draft.counter += 1;
      fresh.push({ path, name: item.name, tag: image ? t("图片{0}", draft.counter) : t("文件{0}", draft.counter), image, staged });
    }
    if (fresh.length === 0) return;
    toggle(true);
    draft.attachments.push(...fresh);
    // 在光标处插入标签（经 execCommand，可撤销）。
    editor.focus();
    document.execCommand("insertText", false, fresh.map((item) => item.tag).join(" ") + " ");
    sync();
  }
  async function choose() {
    const picked = await pickFiles({ multiple: true });
    const paths = picked === null ? [] : Array.isArray(picked) ? picked : [picked];
    await add(paths.map((path) => ({ path, name: path.split(/[\\/]/).pop() ?? "file" })));
  }
  function recentMenu(event: MouseEvent) {
    const recent = load().recent;
    menu(event, recent.length === 0 ? [{ label: t("还没有发送记录"), disabled: true }] : recent.map((item) => ({
      label: `${new Date(item.time).toLocaleString()} · ${item.text.replace(/\s+/g, " ").slice(0, 40)}`,
      // 找回后可再改再发：放回编辑器，替换当前草稿。
      action: () => { draft.text = item.text; draft.attachments = item.attachments.map((attachment) => ({ ...attachment })); removed = []; editor.value = draft.text; persist(); render(); editor.focus(); },
    })));
  }
  async function send(enter: boolean) {
    if (sending) return;
    if (!host.connected()) { toast(t("终端未连接，没有发送。草稿已保留。"), "error"); return; }
    if (bytes(draft.text) > LIMIT) { toast(t("超过 256 KB 上限，无法发送"), "error"); return; }
    const text = draft.text, attachments = draft.attachments.map((item) => ({ ...item }));
    // 发送时把每个标签换成对应附件带引号的目标路径；标签较长的先换，避免“图片1”误伤“图片10”。
    const compose = (paths: string[]) => attachments.map((item, index) => ({ tag: item.tag, path: paths[index] ?? "" })).sort((a, b) => b.tag.length - a.tag.length)
      .reduce((result, item) => result.split(item.tag).join(item.path), text);
    sending = true; render();
    let done = false;
    try { done = await host.send(attachments.map((item) => ({ path: item.path, name: item.name })), compose, enter); }
    catch (error) { toast(failure(error), "error"); }
    sending = false;
    if (!done) { render(); return; }
    // 成功：进入“最近发送”，清空并收起。
    const all = load();
    all.recent = [{ text, attachments, time: Date.now() }, ...all.recent].slice(0, RECENT);
    delete all.drafts[host.key()];
    draft.text = ""; draft.attachments = []; removed = []; editor.value = "";
    store(all);
    toggle(false);
  }
  function toggle(next = !open) {
    open = next;
    render(); host.refit();
    if (open) editor.focus(); else host.focusTerminal();
  }

  editor.addEventListener("input", sync);
  editor.addEventListener("keydown", (event) => {
    event.stopPropagation();
    if (event.key === "Escape") { event.preventDefault(); toggle(false); }
    else if (event.key === "Enter" && event.ctrlKey) { event.preventDefault(); void send(event.shiftKey); }
  });
  for (const type of ["keyup", "keypress", "mousedown", "contextmenu", "wheel"]) panel.addEventListener(type, (event) => event.stopPropagation());
  editor.addEventListener("paste", (event) => {
    event.stopPropagation();
    const files = [...(event.clipboardData?.files ?? [])];
    if (files.length === 0) return;
    event.preventDefault();
    void (async () => {
      // 资源管理器复制的文件用原路径；剪贴板里的图片先暂存到本机。
      const paths = await invoke<string[]>("clipboard_files").catch(() => [] as string[]);
      if (paths.length > 0) return add(paths.map((path) => ({ path, name: path.split(/[\\/]/).pop() ?? "file" })));
      const items = await Promise.all(files.map(async (file, index) => ({ name: file.name && file.name !== "image.png" ? file.name : `clipboard-${Date.now()}-${index + 1}.png`, data: await base64(file) })));
      return add(items);
    })();
  });
  grip.addEventListener("mousedown", (down) => {
    down.preventDefault(); down.stopPropagation();
    const start = down.clientY, initial = draft.height;
    const move = (event: MouseEvent) => { draft.height = Math.min(Math.max(90, initial + start - event.clientY), Math.max(90, (element.parentElement?.clientHeight ?? 400) - 80)); panel.style.height = `${draft.height}px`; host.refit(); };
    const up = () => { window.removeEventListener("mousemove", move); window.removeEventListener("mouseup", up); document.body.classList.remove("resizing"); persist(); };
    window.addEventListener("mousemove", move); window.addEventListener("mouseup", up); document.body.classList.add("resizing");
  });
  render();
  return {
    element, toggle, add,
    expanded: () => open,
    hasDraft: () => draft.text !== "" || draft.attachments.length > 0,
    discard: () => { draft.text = ""; draft.attachments = []; removed = []; editor.value = ""; persist(); render(); },
  };
}

function base64(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result).split(",")[1] ?? "");
    reader.onerror = () => reject(reader.error);
    reader.readAsDataURL(file);
  });
}
