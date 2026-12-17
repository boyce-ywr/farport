import { invoke } from "@tauri-apps/api/core";
import { failure, t } from "./i18n";
import { settings } from "./settings";
import { hasSSH, host, hooks, state, type Attachment, type Host, type Target } from "./state";
import { dialog, h, toast } from "./ui";

type Kind = "tmux" | "zellij" | "herdr";
interface Session { id: string; name: string; running: boolean; windows?: number; attached?: number }
interface Tool { kind: Kind; state: string; sessions: Session[] }
const titles: Record<Kind, string> = { tmux: "tmux", zellij: "Zellij", herdr: "herdr" };

/** 主机“连接时进入”的工具；兼容 Mac 版旧字段 prefersTmux。 */
export function entryMultiplexer(item: Host): Kind | null {
  const preferred = item.preferredMultiplexer;
  return preferred === "tmux" || preferred === "zellij" || preferred === "herdr" ? preferred : item.prefersTmux ? "tmux" : null;
}

const plain = (hostId: string | null): Target => (hostId === null ? { kind: "local", shell: state.shell } : { kind: "ssh", hostId });
function attached(hostId: string | null, attach: Attachment): Target { return hostId === null ? { kind: "local", shell: state.shell, attach } : { kind: "ssh", hostId, attach }; }
export function openPlain(hostId: string | null) { hooks.openTerminal(plain(hostId)); }

let generation = 0;
const sessionOrderOf = (hostId: string | null, kind: string): string[] => { try { return (JSON.parse(localStorage.getItem("farport.sessionOrder") ?? "{}") as Record<string, string[]>)[`${hostId ?? "local"}:${kind}`] ?? []; } catch { return []; } };

/** 按偏好连接：设置了 tmux / Zellij / herdr 时，没有会话先询问新建，只有一个直接进入，多个让用户选；否则开普通终端。
 *  检测期间显示进度并可取消；期间切换了主机或又发起一次连接，旧请求作废，不再打开终端。工具不可用或检测失败时说明原因，不悄悄退回普通终端。 */
export async function connectPreferred(hostId: string | null) {
  // 没有配置 SSH 的主机（只有远程桌面）：双击、“+”都打开桌面。
  if (hostId !== null && !hasSSH(host(hostId))) { hooks.openDesktop(hostId); return; }
  const kind: Kind | null = hostId === null ? (settings.localEntryMultiplexer || null) : entryMultiplexer(host(hostId)!);
  if (!kind) { openPlain(hostId); return; }
  const title = titles[kind], token = ++generation;
  const stale = () => token !== generation || (state.selected !== hostId && state.selected !== null && hostId !== null);
  const progress = h("div", { class: "toast sticky", id: "preferred-progress" }, h("span", null, t("正在检测 {0} 会话…", title)), h("button", { onclick: () => { generation += 1; progress.remove(); } }, t("取消")));
  document.getElementById("toasts")!.append(progress);
  const detect = async (): Promise<Session[] | string> => {
    try {
      const tool = (await invoke<Tool[]>("mux_overview", { hostId })).find((item) => item.kind === kind);
      if (!tool || tool.state === "missing") return t("没有找到 {0}。", title);
      if (tool.state !== "available") return t("{0} 版本过低，已停用相关操作。", title);
      const order = sessionOrderOf(hostId, kind);
      return tool.sessions.filter((session) => session.running).sort((a, b) => { const x = order.indexOf(a.name), y = order.indexOf(b.name); return (x < 0 ? 1e9 : x) - (y < 0 ? 1e9 : y); });
    } catch (error) { return failure(error); }
  };
  let sessions = await detect();
  progress.remove();
  if (stale()) return;
  const target = (session: Session): Attachment => ({ kind, session: kind === "tmux" ? session.id : session.name, create: false, label: session.name });
  while (true) {
    if (typeof sessions === "string") {
      const choice = await dialog(t("打开 {0} 工作区", title), [h("p", { class: "error" }, sessions)],
        [{ label: t("取消"), value: "cancel" }, { label: t("打开普通终端"), value: "plain" }, { label: t("刷新"), value: "refresh", kind: "primary" }]);
      if (choice === "plain") openPlain(hostId);
      if (choice !== "refresh") return;
      sessions = await detect();
      continue;
    }
    if (sessions.length === 1) { hooks.openTerminal(attached(hostId, target(sessions[0]))); return; }
    if (sessions.length === 0) {
      const name = h("input", { type: "text", spellcheck: "false", value: "main", id: "preferred-name" });
      const choice = await dialog(t("打开 {0} 工作区", title), [h("p", null, t("目标主机没有正在运行的 {0} 会话。是否新建并进入？", title)), h("label", null, t("会话名称"), name)],
        [{ label: t("取消"), value: "cancel" }, { label: t("打开普通终端"), value: "plain" }, { label: t("新建并进入"), value: "create", kind: "primary" }], () => { name.focus(); name.select(); });
      if (choice === "plain") openPlain(hostId);
      if (choice === "create" && name.value.trim()) hooks.openTerminal(attached(hostId, { kind, session: name.value.trim(), create: true }));
      return;
    }
    let chosen: Session | null = null;
    const list: Session[] = sessions;
    const choice = await dialog(t("打开 {0} 工作区", title), [h("p", null, t("请选择要进入的 {0} 会话。", title)),
      h("div", { class: "choices" }, ...list.map((session) => h("button", { dataset: { session: session.name }, onclick: (event: MouseEvent) => { chosen = session; (event.currentTarget as HTMLElement).closest(".dialog")!.querySelector<HTMLElement>("[data-value=enter]")!.click(); } },
        h("strong", null, session.name), kind === "tmux" && h("span", { class: "muted" }, `  ${t("{0} 个窗口 · {1} 个客户端", session.windows ?? 0, session.attached ?? 0)}`))))],
      [{ label: t("取消"), value: "cancel" }, { label: t("打开普通终端"), value: "plain" }, { label: t("刷新"), value: "refresh" }, { label: t("进入会话"), value: "enter" }]);
    if (choice === "plain") { openPlain(hostId); return; }
    if (choice === "refresh") { sessions = await detect(); continue; }
    if (choice !== "enter" || !chosen) return;
    // 选择期间会话可能已结束：进入前复查。
    const picked: Session = chosen, current = await detect();
    if (typeof current !== "string" && current.some((session) => session.name === picked.name)) { hooks.openTerminal(attached(hostId, target(picked))); return; }
    toast(t("会话“{0}”已不存在，请重新选择。", picked.name), "error");
    sessions = current;
  }
}
