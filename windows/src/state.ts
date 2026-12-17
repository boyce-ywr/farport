import { invoke } from "@tauri-apps/api/core";

/** 与 Mac 版 HostProfile 字段一致；未列出的字段原样保留。 */
export interface Host {
  id: string; name: string; address: string; port: number; username: string; group: string;
  identityFile: string; jumpHost: string; prefersTmux: boolean; lastSession: string; color: string;
  [key: string]: unknown;
}
export interface Attachment { kind: "tmux" | "zellij" | "herdr"; session: string; create: boolean; /** 标签标题用的会话名称（tmux 的 session 是 `$N`）。 */ label?: string }
export interface AgentLaunch { tool: string; directory: string; executable: string; action: "new" | "picker" | "resume" | "shell"; record?: unknown; /** 放进这个名字的新 tmux 会话里启动。 */ tmux?: string }
export type Target = { kind: "local"; shell: string; attach?: Attachment; /** 起始目录（分屏继承）。 */ cwd?: string } | { kind: "ssh"; hostId: string; attach?: Attachment; agent?: AgentLaunch; /** 标签标题。 */ label?: string };
export type View = "terminal" | "sessions" | "files" | "transfers" | "agents" | "tunnels" | "monitor";
export interface LocalShell { id: string; title: string }

export const state = {
  hosts: [] as Host[],
  /** 选中的主机 ID；null 表示本机。 */
  selected: null as string | null,
  view: "terminal" as View,
  shells: [{ id: "powershell", title: "PowerShell" }] as LocalShell[],
  shell: localStorage.getItem("farport.shell") ?? "powershell",
};

/** 由 main.ts 填充，避免模块间循环引用。 */
export const hooks = {
  render: () => {},
  show: (_view: View) => {},
  openTerminal: (_target: Target) => {},
  /** 在终端页打开这台主机的远程桌面标签。 */
  openDesktop: (_hostId: string) => {},
  /** 语言切换后重绘全部界面文字，不重载页面。 */
  rerender: () => {},
  presetAgentDirectory: (_directory: string) => {},
};

export function host(id: string | null): Host | undefined { return state.hosts.find((item) => item.id === id); }
export async function loadHosts() { state.hosts = await invoke<Host[]>("hosts_load"); }
export async function saveHosts(hosts: Host[]) { await invoke("hosts_save", { hosts }); state.hosts = hosts; }
/** 这台主机有没有配置 SSH（`protocol` 为 `rdp` 时没有；不认识的取值按有处理）。 */
export function hasSSH(item: Host | undefined): boolean { return item?.protocol !== "rdp"; }
