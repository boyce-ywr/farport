import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { failure, t } from "./i18n";
import { host, state } from "./state";
import { clear, h, toast } from "./ui";

interface Tunnel { id: string; hostId: string; kind: "local" | "remote" | "dynamic"; port: number; target: string; targetPort: number; running: boolean; message: string; label: string }
interface Service { id: string; hostID: string; connectionKey: string; name: string; target: string; port: number; scheme: string; path: string }

const titles = { local: "本地转发", remote: "远程转发", dynamic: "SOCKS5" };
let root: HTMLElement;
let tunnels: Tunnel[] = [];
const form = { kind: "local" as Tunnel["kind"], port: "8080", target: "127.0.0.1", targetPort: "80" };
let services: Service[] = [];
const draft = { name: "", scheme: "http", target: "127.0.0.1", port: "8080", path: "/" };
const opening = new Set<string>();

async function saveServices(next: Service[]) {
  try { await invoke("services_save", { services: next }); services = await invoke<Service[]>("services_load"); return true; }
  catch (error) { toast(failure(error), "error"); return false; }
}

function serviceSection(hostId: string): HTMLElement[] {
  const input = (key: "name" | "target" | "port" | "path", label: string, narrow: boolean, placeholder = "") => h("label", { class: narrow ? "narrow-field" : "grow" }, label,
    h("input", { type: "text", spellcheck: "false", placeholder, value: draft[key], dataset: { service: key }, oninput: (event: Event) => { draft[key] = (event.target as HTMLInputElement).value; } }));
  const add = async () => {
    const service: Service = { id: crypto.randomUUID().toUpperCase(), hostID: hostId, connectionKey: "", name: draft.name.trim(), target: draft.target.trim(), port: Number(draft.port) || 0, scheme: draft.scheme, path: draft.path.trim() };
    if (await saveServices([...services, service])) { draft.name = ""; toast(t("服务模板已保存到本机。")); render(); }
  };
  const open = async (service: Service) => {
    opening.add(service.id); render();
    try { await invoke<string>("service_open", { service }); toast(t("已打开本机入口；网页是否可用请以浏览器结果为准。")); }
    catch (error) { toast(failure(error), "error"); }
    opening.delete(service.id); render();
  };
  return [
    h("h2", { class: "tool-title" }, t("远端网页与服务模板")),
    h("div", { class: "panel" },
      h("div", { class: "row end" }, input("name", t("服务名称"), false),
        h("label", { class: "narrow-field" }, t("协议"), h("select", { dataset: { service: "scheme" }, onchange: (event: Event) => { draft.scheme = (event.target as HTMLSelectElement).value; } },
          h("option", { value: "http", selected: draft.scheme === "http" }, "http"), h("option", { value: "https", selected: draft.scheme === "https" }, "https"))),
        input("target", t("SSH 主机可访问的目标地址"), false), input("port", t("远端端口"), true), input("path", t("路径，例如 /lab"), true),
        h("button", { id: "service-save", onclick: () => void add() }, t("保存模板"))),
      h("p", { class: "muted" }, t("仅监听本机回环地址，保留服务自身登录与 HTTPS 证书校验；不要在模板中保存令牌。页面外链不保证经过 SSH。"))),
    ...services.filter((service) => service.hostID === hostId).map((service) => h("div", { class: "job", dataset: { service: service.name } }, h("div", { class: "job-head" },
      h("div", null, h("strong", null, service.name), h("div", { class: "muted mono" }, `${service.scheme}://${service.target}:${service.port}${service.path}`)),
      h("div", { class: "actions" },
        h("button", { class: "primary", dataset: { action: "open" }, disabled: opening.has(service.id), onclick: () => void open(service) }, opening.has(service.id) ? t("正在验证 SSH 连接…") : t("连接并打开")),
        h("button", { class: "danger-text", dataset: { action: "delete" }, onclick: async () => { if (await saveServices(services.filter((item) => item.id !== service.id))) render(); } }, t("删除模板")))))),
    h("p", { class: "muted" }, t("关闭面板或终端不会关闭服务通道；退出 Farport 会停止通道。")),
  ];
}

function render() {
  if (!root || state.view !== "tunnels") return;
  const current = host(state.selected);
  clear(root);
  if (!current) { root.append(h("div", { class: "empty" }, h("p", null, t("请在左侧选择一台主机，再为它建立隧道。")))); return; }
  const field = (key: "port" | "target" | "targetPort", label: string, narrow: boolean) => h("label", { class: narrow ? "narrow-field" : "grow" }, label,
    h("input", { type: "text", spellcheck: "false", value: form[key], dataset: { field: key }, oninput: (event: Event) => { form[key] = (event.target as HTMLInputElement).value; } }));
  const start = async () => {
    try { await invoke("tunnel_start", { hostId: current.id, kind: form.kind, port: Number(form.port) || 0, target: form.target.trim(), targetPort: Number(form.targetPort) || 0 }); }
    catch (error) { toast(failure(error), "error"); }
  };
  const mine = tunnels.filter((tunnel) => tunnel.hostId === current.id);
  root.append(
    h("div", { class: "view-head" }, h("div", null, h("h1", null, t("把服务安全地带到身边")), h("p", { class: "muted" }, t("通过 SSH 加密通道访问服务；与终端会话相互独立。")))),
    h("div", { class: "panel" },
      h("div", { class: "segmented" }, ...(Object.keys(titles) as Tunnel["kind"][]).map((kind) => h("button", { class: form.kind === kind ? "active" : "", dataset: { kind }, onclick: () => { form.kind = kind; render(); } }, kind === "dynamic" ? "SOCKS5" : t(titles[kind])))),
      h("div", { class: "row end" },
        field("port", form.kind === "remote" ? t("远端监听端口") : t("本机监听端口"), true),
        form.kind !== "dynamic" && h("span", { class: "arrow" }, "→"),
        form.kind !== "dynamic" && field("target", form.kind === "remote" ? t("本机可访问的目标") : t("远端可访问的目标"), false),
        form.kind !== "dynamic" && field("targetPort", t("目标端口"), true),
        form.kind === "dynamic" && h("div", { class: "grow" }),
        h("button", { class: "primary", id: "tunnel-start", onclick: () => void start() }, t("启动隧道"))),
      h("p", { class: "muted" }, t("请求绑定 127.0.0.1，不主动向局域网开放端口。切换工作区不会停止隧道；退出应用时停止。"))),
    h("div", { class: "row between" }, h("h2", null, t("运行记录")),
      h("button", { id: "tunnels-clear", disabled: !mine.some((tunnel) => !tunnel.running), onclick: () => void invoke("tunnel_action", { id: "", action: "clear" }) }, t("清除已停止的记录"))),
    ...mine.slice().reverse().map((tunnel) => h("div", { class: "job", dataset: { port: String(tunnel.port), running: String(tunnel.running) } }, h("div", { class: "job-head" },
      h("div", null, tunnel.label !== "" && h("span", { class: "badge first" }, tunnel.label), h("strong", { class: "mono" }, `${tunnel.kind === "dynamic" ? "SOCKS5" : t(titles[tunnel.kind])} · 127.0.0.1:${tunnel.port} → ${tunnel.kind === "dynamic" ? t("动态代理") : `${tunnel.target}:${tunnel.targetPort}`}`),
        h("div", { class: tunnel.running ? "muted" : "status awaitingConfirmation" }, t(tunnel.message))),
      tunnel.running && h("button", { dataset: { action: "stop" }, onclick: () => void invoke("tunnel_action", { id: tunnel.id, action: "stop" }) }, t("停止"))))),
    ...serviceSection(current.id));
}

export async function mountTunnels(container: HTMLElement) {
  root = container;
  await listen<Tunnel[]>("tunnels", (event) => { tunnels = event.payload; render(); });
  tunnels = await invoke<Tunnel[]>("tunnels_list");
  services = await invoke<Service[]>("services_load").catch(() => []);
}
export function showTunnels() { render(); }
