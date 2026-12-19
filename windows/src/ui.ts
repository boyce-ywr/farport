import { t } from "./i18n";

export type Child = Node | string | null | undefined | false;
type Props = Record<string, unknown> | null;

/** 创建元素。`on*` 为事件处理函数，`class`、`dataset` 及其他键写为属性。 */
export function h<K extends keyof HTMLElementTagNameMap>(tag: K, props?: Props, ...children: Child[]): HTMLElementTagNameMap[K] {
  const element = document.createElement(tag);
  for (const [key, value] of Object.entries(props ?? {})) {
    if (value === null || value === undefined || value === false) continue;
    if (key.startsWith("on") && typeof value === "function") element.addEventListener(key.slice(2), value as EventListener);
    else if (key === "dataset") Object.assign(element.dataset, value);
    else if (key === "value" || key === "checked" || key === "disabled" || key === "selected") (element as unknown as Record<string, unknown>)[key] = value;
    else element.setAttribute(key, value === true ? "" : String(value));
  }
  element.append(...children.filter((child): child is Node | string => child !== null && child !== undefined && child !== false));
  return element;
}

export function clear(element: HTMLElement) { element.replaceChildren(); }

export function toast(message: string, kind: "info" | "error" = "info") {
  const host = document.getElementById("toasts")!;
  const item = h("div", { class: `toast ${kind}` }, message);
  host.append(item);
  setTimeout(() => item.remove(), kind === "error" ? 8000 : 3500);
}

/** 持续显示、可更新文字的提示（下载进度等）；调用 close 关闭。 */
export function progressToast(): { set: (message: string) => void; close: () => void } {
  const item = h("div", { class: "toast" });
  return { set: (message) => { item.textContent = message; if (!item.isConnected) document.getElementById("toasts")!.append(item); }, close: () => item.remove() };
}

export interface MenuItem { label: string; action?: () => void; disabled?: boolean; danger?: boolean }

/** 在指针位置显示右键菜单；`null` 为分隔线。点击别处、滚动或按 Esc 关闭。 */
export function menu(event: MouseEvent, items: (MenuItem | null | false | undefined)[]) {
  event.preventDefault(); event.stopPropagation();
  document.querySelectorAll(".menu").forEach((element) => element.remove());
  const list = items.filter((item) => item !== false && item !== undefined) as (MenuItem | null)[];
  const close = () => { panel.remove(); window.removeEventListener("mousedown", outside, true); window.removeEventListener("keydown", onKey, true); window.removeEventListener("blur", close); window.removeEventListener("wheel", close, true); };
  const outside = (other: MouseEvent) => { if (!panel.contains(other.target as Node)) close(); };
  const onKey = (key: KeyboardEvent) => { if (key.key === "Escape") { key.stopPropagation(); close(); } };
  const panel = h("div", { class: "menu", role: "menu" }, ...list.map((item, index) => item === null
    ? (index > 0 && list[index - 1] !== null ? h("div", { class: "menu-separator" }) : null)
    : h("button", { class: item.danger ? "danger-text" : "", disabled: item.disabled || !item.action, onclick: () => { close(); item.action?.(); } }, item.label)));
  document.body.append(panel);
  const { width, height } = panel.getBoundingClientRect();
  panel.style.left = `${Math.max(4, Math.min(event.clientX, window.innerWidth - width - 4))}px`;
  panel.style.top = `${Math.max(4, Math.min(event.clientY, window.innerHeight - height - 4))}px`;
  window.addEventListener("mousedown", outside, true); window.addEventListener("keydown", onKey, true); window.addEventListener("blur", close); window.addEventListener("wheel", close, true);
}

interface Button { label: string; value: string; kind?: "primary" | "danger" }

/** 模态对话框；返回被点击按钮的 value，按 Esc 或点遮罩返回 null。`ready` 在挂载后调用，可用于聚焦。 */
export function dialog(title: string, body: Child[], buttons: Button[], ready?: (root: HTMLElement, close: (value: string | null) => void) => void): Promise<string | null> {
  return new Promise((resolve) => {
    const close = (value: string | null) => { overlay.remove(); document.removeEventListener("keydown", onKey, true); resolve(value); };
    const onKey = (event: KeyboardEvent) => {
      // 多个对话框叠加时只有最上层响应按键。
      if (event.isComposing || [...document.querySelectorAll(".overlay")].pop() !== overlay) return;
      if (event.key === "Escape") { event.stopPropagation(); close(null); }
      if (event.key === "Enter" && !(event.target instanceof HTMLTextAreaElement) && !(event.target instanceof HTMLButtonElement)) {
        const primary = buttons.find((button) => button.kind === "primary");
        if (primary) { event.preventDefault(); event.stopPropagation(); close(primary.value); }
      }
    };
    const panel = h("div", { class: "dialog", role: "dialog" },
      h("h2", null, title), h("div", { class: "dialog-body" }, ...body),
      h("div", { class: "dialog-buttons" }, ...buttons.map((button) => h("button", { class: button.kind ?? "", dataset: { value: button.value }, onclick: () => close(button.value) }, button.label))));
    const overlay = h("div", { class: "overlay", onmousedown: (event: MouseEvent) => { if (event.target === overlay) close(null); } }, panel);
    document.body.append(overlay);
    document.addEventListener("keydown", onKey, true);
    if (ready) ready(panel, close); else (panel.querySelector("button.primary") as HTMLElement | null)?.focus();
  });
}

export async function ask(title: string, message: string, confirmLabel: string, danger = false): Promise<boolean> {
  return (await dialog(title, [h("p", null, message)], [{ label: t("取消"), value: "cancel" }, { label: confirmLabel, value: "ok", kind: danger ? "danger" : "primary" }])) === "ok";
}

export async function promptText(title: string, label: string, initial = ""): Promise<string | null> {
  const input = h("input", { type: "text", value: initial, spellcheck: "false" });
  const result = await dialog(title, [h("label", null, label, input)], [{ label: t("取消"), value: "cancel" }, { label: t("确认"), value: "ok", kind: "primary" }],
    () => { input.focus(); input.select(); });
  return result === "ok" ? input.value.trim() : null;
}

export function formatSize(bytes: number): string {
  if (bytes < 1024) return `${Math.round(bytes)} B`;
  const units = ["KB", "MB", "GB", "TB"];
  let value = bytes / 1024, index = 0;
  while (value >= 1024 && index < units.length - 1) { value /= 1024; index += 1; }
  return `${value >= 100 ? value.toFixed(0) : value.toFixed(1)} ${units[index]}`;
}

export function formatTime(seconds: number): string {
  if (!seconds) return "";
  const date = new Date(seconds * 1000), pad = (value: number) => String(value).padStart(2, "0");
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}
