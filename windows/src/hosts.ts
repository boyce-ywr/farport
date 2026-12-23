import { invoke } from "@tauri-apps/api/core";
import { open as pickFile, save as pickSave } from "@tauri-apps/plugin-dialog";
import { connectPreferred, entryMultiplexer, openPlain } from "./connect";
import { systemClient } from "./desktop";
import { browse } from "./files";
import { failure, setLanguage, t } from "./i18n";
import { hostColor, hostColors, saveSettings, settings, type Settings } from "./settings";
import { hasSSH, host, hooks, loadHosts, saveHosts, state, type Host } from "./state";
import { closeHostTerminals, splitLocal } from "./terminal";
import { ask, clear, dialog, h, menu, toast } from "./ui";
import { checkForUpdates } from "./update";

let root: HTMLElement;
let query = "";

const clipboardOptions = (): [string, string][] => [["auto", t("自动同步")], ["ask", t("每次询问")], ["off", t("关闭")]];
const audioOptions = (): [string, string][] => [["local", t("本机播放")], ["remote", t("远端播放")], ["off", t("关闭")]];

function select(id: string | null) { state.selected = id; hooks.render(); }
function go(id: string | null, view: "sessions" | "files" | "monitor" | "transfers") {
  state.selected = id; hooks.render();
  if (view === "files") browse(id);
  hooks.show(view);
}

/** 新建或编辑主机。字段与 Mac 版主机窗口一致：连接信息、认证与跳转、工作区偏好。 */
export async function edit(existing?: Host) {
  const draft: Host = existing ? { ...existing } : { id: crypto.randomUUID().toUpperCase(), name: "", address: "", port: 22, username: "", group: "我的主机", identityFile: "", jumpHost: "", prefersTmux: false, lastSession: "", color: "mint" };
  const field = (key: keyof Host, placeholder = "") => h("input", { type: "text", spellcheck: "false", placeholder, value: String(draft[key] ?? ""), dataset: { field: String(key) } });
  const inputs = { name: field("name", t("例如：开发服务器")), address: field("address", t("hostname 或 192.168.1.10")), port: field("port", "22"), username: field("username", t("留空使用 SSH 默认用户")),
    group: field("group", t("我的主机")), identityFile: field("identityFile", t("留空使用 SSH Agent 或默认密钥")), jumpHost: field("jumpHost", t("可选，例如 user@jump:22")) };
  const option = (value: string, label: string, current: string) => h("option", { value, selected: value === current }, label);
  const entry = entryMultiplexer(draft) ?? "";
  const multiplexer = h("select", { dataset: { field: "entryMultiplexer" } }, option("", t("普通终端"), entry), option("tmux", "tmux", entry), option("zellij", "Zellij", entry), option("herdr", "herdr", entry));
  const insertion = String(draft.attachmentInsertion ?? "inherit");
  const attachment = h("select", { dataset: { field: "attachmentInsertion" } }, option("inherit", t("跟随全局设置"), insertion), option("automatic", t("上传后自动插入"), insertion), option("manual", t("上传后手动插入"), insertion));
  let color = hostColors[String(draft.color)] ? String(draft.color) : "mint";
  const colorLabel = h("span", { class: "muted" });
  const swatches = h("div", { class: "swatches" });
  const paint = () => {
    colorLabel.textContent = t("标记颜色 · {0}", t(hostColors[color][0]));
    swatches.replaceChildren(...Object.entries(hostColors).map(([name, [title, value]]) => h("button", { class: `swatch ${name === color ? "selected" : ""}`, title: t(title), dataset: { color: name }, style: `--swatch:${value}`, onclick: () => { color = name; paint(); } })));
  };
  paint();
  // 远程桌面（RDP）：字段与 Mac 版 hosts.json 同名；取默认值的不写进文件（省略优先）。
  const text = (key: string) => (typeof draft[key] === "string" ? String(draft[key]) : "");
  const desktopInput = (key: string, placeholder: string, value = text(key)) => h("input", { type: "text", spellcheck: "false", autocomplete: "off", placeholder, value, dataset: { field: key } });
  const desktop = {
    address: desktopInput("desktopAddress", t("留空则与上面的地址相同")),
    port: desktopInput("desktopPort", "3389", typeof draft.desktopPort === "number" ? String(draft.desktopPort) : ""),
    username: desktopInput("desktopUsername", t("留空则连接时询问")),
    domain: desktopInput("domain", t("本地账户留空")),
  };
  const protocol = h("select", { dataset: { field: "protocol" } }, option("ssh", "SSH", text("protocol") === "rdp" ? "rdp" : "ssh"), option("rdp", t("只有远程桌面（未配置 SSH）"), text("protocol") === "rdp" ? "rdp" : "ssh"));
  const routeValue = ["ssh", "jump"].includes(text("desktopRoute")) ? text("desktopRoute") : "direct";
  const route = h("select", { dataset: { field: "desktopRoute" } }, option("direct", t("直连"), routeValue), option("ssh", t("经这台主机的 SSH 通道"), routeValue), option("jump", t("经跳板机"), routeValue));
  const dynamic = h("input", { type: "checkbox", dataset: { field: "desktopDynamicResolution" }, checked: draft.desktopDynamicResolution !== false });
  const policy = (field: string, choices: [string, string][]) => h("select", { dataset: { field } }, option("", t("跟随全局设置"), text(field)), ...choices.map(([key, label]) => option(key, label, text(field))));
  const clipboard = policy("desktopClipboard", clipboardOptions()), audio = policy("desktopAudio", audioOptions());
  const original = [clipboard.value, audio.value];
  const result = h("p", { class: "muted", id: "test-result" });
  const read = (): Host => {
    const next: Host = { ...draft, name: inputs.name.value.trim() || inputs.address.value.trim(), address: inputs.address.value.trim(), port: Number(inputs.port.value) || 0,
      username: inputs.username.value.trim(), group: inputs.group.value.trim() || "我的主机", identityFile: inputs.identityFile.value.trim(), jumpHost: inputs.jumpHost.value.trim(), color };
    // 与 Mac 版一致：新字段 preferredMultiplexer，旧字段 prefersTmux 同步保留。
    if (multiplexer.value) next.preferredMultiplexer = multiplexer.value; else delete next.preferredMultiplexer;
    next.prefersTmux = multiplexer.value === "tmux";
    if (attachment.value === "inherit") delete next.attachmentInsertion; else next.attachmentInsertion = attachment.value;
    // 远程桌面字段：默认值不写；不认识的原值（例如 Mac 版将来写的新路径方式）用户没改时原样保留。
    const keep = (key: string, value: string | number | boolean | undefined) => { if (value === undefined) delete next[key]; else next[key] = value; };
    keep("protocol", protocol.value === "rdp" ? "rdp" : text("protocol") !== "" && text("protocol") !== "rdp" && text("protocol") !== "ssh" ? text("protocol") : undefined);
    keep("desktopAddress", desktop.address.value.trim() || undefined);
    const port = Number(desktop.port.value.trim());
    keep("desktopPort", desktop.port.value.trim() === "" || port === 3389 ? undefined : Number.isInteger(port) ? port : desktop.port.value.trim() as unknown as number);
    keep("desktopUsername", desktop.username.value.trim() || undefined);
    keep("domain", desktop.domain.value.trim() || undefined);
    keep("desktopRoute", route.value !== routeValue ? (route.value === "direct" ? undefined : route.value) : draft.desktopRoute as string | undefined);
    keep("desktopDynamicResolution", dynamic.checked ? undefined : false);
    if (clipboard.value !== original[0]) keep("desktopClipboard", clipboard.value || undefined);
    if (audio.value !== original[1]) keep("desktopAudio", audio.value || undefined);
    return next;
  };
  let testing = 0;
  // 改了连接参数后，旧的测试结果不再有效。
  for (const input of Object.values(inputs)) input.addEventListener("input", () => { testing += 1; result.textContent = ""; test.textContent = t("测试连接"); });
  const test = h("button", { id: "host-test", onclick: async () => {
    // 测试进行中再点即停止：结果作废，不再显示。
    if (test.textContent === t("停止测试")) { testing += 1; result.textContent = ""; test.textContent = t("测试连接"); return; }
    const token = ++testing;
    test.textContent = t("停止测试");
    result.className = "muted"; result.textContent = t("正在验证 SSH / SFTP…");
    try {
      const outcome = await invoke<{ millis: number; sftp: boolean; detail: string }>("host_test", { host: read() });
      if (token !== testing) return;
      result.className = outcome.sftp ? "ok" : "error";
      result.textContent = t("{0} 用时 {1} 秒。", t(outcome.detail), (outcome.millis / 1000).toFixed(1));
    } catch (error) { if (token === testing) { result.className = "error"; result.textContent = t("连接失败：{0}", failure(error)); } }
    if (token === testing) test.textContent = t("测试连接");
  } }, t("测试连接"));
  const browse = h("button", { onclick: async () => { const chosen = await pickFile({ multiple: false, title: t("私钥文件") }); if (typeof chosen === "string") inputs.identityFile.value = chosen; } }, t("选择…"));
  const section = (title: string, ...children: (Node | false | null | undefined)[]) => h("div", { class: "section" }, h("div", { class: "section-title" }, title), ...children);
  const config = typeof draft.configFile === "string" ? draft.configFile : "";
  while (true) {
    const choice = await dialog(t("配置 SSH 主机"), [
      h("p", { class: "muted" }, t("连接远方，从一个可靠的入口开始。")),
      section(t("连接信息"),
        h("div", { class: "row top" }, h("label", { class: "grow" }, t("显示名称"), inputs.name), h("label", { class: "grow" }, t("分组"), inputs.group)),
        h("label", null, t("地址 / SSH 别名"), inputs.address),
        h("div", { class: "row top" }, h("label", { class: "grow" }, t("用户名"), inputs.username), h("label", { class: "narrow" }, t("端口"), inputs.port))),
      section(t("认证与跳转"),
        h("label", null, t("私钥文件"), h("div", { class: "row" }, inputs.identityFile, browse)),
        h("label", null, t("跳板机 / ProxyJump"), inputs.jumpHost),
        h("p", { class: "muted" }, t("密码与私钥口令在连接时输入，不写入主机配置。")),
        config !== "" && h("p", { class: "muted mono" }, t("SSH 配置：{0}", config))),
      section(t("远程桌面"),
        h("div", { class: "row top" }, h("label", { class: "grow" }, t("主协议"), protocol), h("label", { class: "grow" }, t("桌面连接路径"), route)),
        h("div", { class: "row top" }, h("label", { class: "grow" }, t("桌面地址"), desktop.address), h("label", { class: "narrow" }, t("桌面端口"), desktop.port)),
        h("div", { class: "row top" }, h("label", { class: "grow" }, t("桌面登录名"), desktop.username), h("label", { class: "grow" }, t("域"), desktop.domain)),
        h("div", { class: "row top" }, h("label", { class: "grow" }, t("桌面剪贴板"), clipboard), h("label", { class: "grow" }, t("桌面音频"), audio)),
        h("label", { class: "check" }, dynamic, t("远端分辨率跟随窗口大小")),
        h("p", { class: "muted" }, t("桌面密码在连接时输入，可保存到 Windows 凭据管理器，不写入主机配置。经 SSH 通道时，Farport 在本机 127.0.0.1 上临时开一个端口转给 ssh，会话结束即关闭。"))),
      section(t("工作区偏好"),
        h("div", { class: "row top" }, h("label", { class: "grow" }, t("连接时进入"), multiplexer), h("label", { class: "grow" }, t("附件插入"), attachment)),
        colorLabel, swatches),
      result,
    ], [{ label: t("取消"), value: "cancel" }, { label: t("保存主机"), value: "save", kind: "primary" }], (panel) => {
      panel.classList.add("wide");
      panel.querySelector(".dialog-buttons")!.prepend(test, h("div", { class: "spacer" }));
      inputs[existing ? "name" : "address"].focus();
    });
    testing += 1;
    if (choice !== "save") return;
    const next = read();
    try {
      await saveHosts(existing ? state.hosts.map((item) => (item.id === next.id ? next : item)) : [...state.hosts, next]);
      select(next.id);
      return;
    } catch (error) { toast(failure(error), "error"); }
  }
}

async function remove(target: Host) {
  if (!await ask(t("移除主机"), t("删除“{0}”的配置及其保存的密码，并关闭它的终端。远端主机上的内容不受影响。", target.name), t("移除主机"), true)) return;
  try {
    await saveHosts(state.hosts.filter((item) => item.id !== target.id));
    closeHostTerminals(target.id);
    if (state.selected === target.id) state.selected = null;
    hooks.render();
  } catch (error) { toast(failure(error), "error"); }
}

/** 在同一分组内调整顺序；顺序保存在主机配置中。 */
async function move(target: Host, where: "up" | "down" | "top") {
  const peers = state.hosts.filter((item) => item.group === target.group), position = peers.findIndex((item) => item.id === target.id);
  const swap = where === "up" ? peers[position - 1] : where === "down" ? peers[position + 1] : peers[0];
  if (!swap || swap.id === target.id) return;
  const list = state.hosts.filter((item) => item.id !== target.id);
  const anchor = list.findIndex((item) => item.id === swap.id);
  list.splice(where === "down" ? anchor + 1 : anchor, 0, target);
  try { await saveHosts(list); hooks.render(); } catch (error) { toast(failure(error), "error"); }
}

async function importSSHConfig() {
  const fallback = await invoke<string>("default_ssh_config");
  const chosen = await pickFile({ multiple: false, title: t("导入 SSH 配置"), defaultPath: fallback });
  if (typeof chosen !== "string") return;
  // SSH 配置里的 ProxyCommand、Match exec 等可以在本机执行命令：只导入来源可信的文件。
  if (!await ask(t("仅导入可信的 SSH 配置"), t("将读取 {0} 并为其中的主机别名建立条目；连接这些主机时 ssh 会按该文件执行，其中的 ProxyCommand、Match exec 等指令可在本机运行命令。只导入你自己编写或来源可信的配置。", chosen), t("导入"))) return;
  try { const count = await invoke<number>("hosts_import_ssh_config", { path: chosen }); await loadHosts(); hooks.render(); toast(count > 0 ? t("已从 SSH 配置导入 {0} 台主机。", count) : t("没有可导入的新主机（通配符条目和已导入的别名会跳过）。")); }
  catch (error) { toast(failure(error), "error"); }
}

async function settingsDialog() {
  const version = await invoke<string>("app_version");
  const select = <K extends keyof Settings>(key: K, options: [string, string][], id = `setting-${key}`) => h("select", { id, onchange: (event: Event) => saveSettings({ [key]: (event.target as HTMLSelectElement).value } as Partial<Settings>) },
    ...options.map(([value, label]) => h("option", { value, selected: String(settings[key]) === value }, label)));
  const toggle = (key: keyof Settings, label: string, detail: string) => h("div", { class: "setting" }, h("label", { class: "check" },
    h("input", { type: "checkbox", id: `setting-${key}`, checked: Boolean(settings[key]), onchange: (event: Event) => saveSettings({ [key]: (event.target as HTMLInputElement).checked } as Partial<Settings>) }), label), h("p", { class: "muted" }, detail));
  const saved = localStorage.getItem("farport.language") ?? "system";
  const lang = h("select", { id: "language" }, ...[["system", t("跟随系统")], ["zh", "简体中文"], ["en", "English"]].map(([value, label]) => h("option", { value, selected: saved === value }, label)));
  const shell = h("select", { id: "shell", onchange: (event: Event) => { state.shell = (event.target as HTMLSelectElement).value; localStorage.setItem("farport.shell", state.shell); hooks.render(); } }, ...state.shells.map((item) => h("option", { value: item.id, selected: item.id === state.shell }, item.title)));
  const size = h("span", { class: "muted", id: "font-size" }, t("字号 {0}", settings.fontSize));
  const step = (delta: number) => { saveSettings({ fontSize: Math.min(32, Math.max(8, settings.fontSize + delta)) }); size.textContent = t("字号 {0}", settings.fontSize); };
  const section = (title: string, ...children: (Node | false)[]) => h("div", { class: "section" }, h("div", { class: "section-title" }, title), ...children);
  await dialog(t("设置"), [
    section(t("外观"),
      h("div", { class: "row top" }, h("label", { class: "grow" }, t("配色"), select("appearance", [["system", t("跟随系统")], ["dark", t("深色")], ["light", t("浅色")]])),
        h("label", { class: "grow" }, t("终端字体"), select("fontName", [["Cascadia Mono", "Cascadia Mono"], ["Consolas", "Consolas"], ["Courier New", "Courier New"], ["monospace", t("系统等宽字体")]]))),
      h("div", { class: "row" }, size, h("button", { class: "icon", id: "font-smaller", title: t("减小字体"), onclick: () => step(-1) }, "−"), h("button", { class: "icon", id: "font-larger", title: t("增大字体"), onclick: () => step(1) }, "+"))),
    section(t("语言 / Language"), h("label", null, t("界面语言"), lang)),
    section(t("远程桌面"),
      h("div", { class: "row top" }, h("label", { class: "grow" }, t("桌面剪贴板"), select("desktopClipboard", clipboardOptions())), h("label", { class: "grow" }, t("桌面音频"), select("desktopAudio", audioOptions())),
        h("label", { class: "grow" }, t("播放缓冲"), select("desktopLatency", ["40", "60", "100", "160", "240", "300"].map((ms) => [ms, `${ms} ms`])))),
      h("p", { class: "muted" }, t("新连接生效。自动同步会共享文本、图片和文件；不信任的主机请选择每次询问或关闭。缓冲越小，声音越贴近画面；声音断续时再加大。")),
      toggle("desktopReconnect", t("远程桌面断线后自动重连"), t("只在连上之后意外断开时重试，按 1、2、4、8、16、30 秒间隔最多 6 次，可随时停止；认证失败、证书问题不重试。新连接生效。"))),
    section(t("本机终端"),
      h("div", { class: "row top" }, h("label", { class: "grow" }, "Shell", shell), h("label", { class: "grow" }, t("本机终端打开方式"), select("localEntryMultiplexer", [["", t("普通终端")], ["herdr", "herdr"]]))),
      h("p", { class: "muted" }, t("用于侧栏“本机终端”、Ctrl+Shift+T 和“新建本机终端”。选择 herdr 时：没有会话先询问新建，一个直接进入，多个让你选择。分屏和“打开普通终端”仍是普通 Shell。"))),
    section(t("终端"),
      toggle("automaticallyReconnectSSH", t("SSH 断开后自动重连"), t("只在连接已稳定建立后意外断开时重试，按 2、5、10、30 秒退避；刚连上就断开（多半是认证问题）时不重试，不重放命令。")),
      toggle("confirmMultilinePaste", t("粘贴多行文本前确认"), t("关闭后，多行文本直接粘贴，可能立即执行其中的命令；图片和文件的附件确认不受影响。")),
      toggle("automaticallyInsertAttachments", t("附件上传后自动插入路径"), t("主机可单独覆盖。仅影响新上传；目标变化时仍需确认，永不自动回车。")),
      h("label", null, t("终端写入剪贴板"), select("terminalClipboardWritePolicy", [["ask", t("每次连接首次询问")], ["allow", t("始终允许写入，不再询问")], ["deny", t("始终拒绝")]])),
      toggle("useTmuxContextMenu", t("tmux 中右键显示 tmux 原生菜单"), t("仅对从会话页或按偏好进入的 tmux 生效；Shift+右键临时回到普通菜单，不修改远端按键绑定。")),
      toggle("notifyLongTasks", t("长任务结束时提醒"), t("超过 30 秒的传输或明确报告开始/结束的 Shell 命令才提醒；不根据停止输出猜完成，提醒不包含路径。")),
      toggle("terminalClipboardReadAllowed", t("允许当前终端读取 Windows 文本剪贴板"), t("开启读取后，当前有焦点的本机、SSH 或 tmux 程序可取得剪贴板文本（可能包含密码），不会逐次询问。仅对可信终端开启。图片/文件仍走附件流程。"))),
    section(t("文件"), toggle("followTerminalDirectory", t("文件区跟随终端目录"), t("需要可信 OSC 7 目录报告；不修改远端 Shell。")),
      toggle("allowHTMLScriptsByDefault", t("HTML 预览默认允许脚本"), t("开启后打开 HTML 预览时直接运行脚本；脚本不能访问应用和其他文件，外部网络请求仍被阻止。单个预览仍可禁用脚本。")),
      toggle("showHiddenFiles", t("显示隐藏文件"), t("以 . 开头的文件和文件夹；也可在文件页工具栏随时切换。"))),
    section(t("主机配置"),
      h("div", { class: "row" },
        h("button", { id: "hosts-import", onclick: async () => {
          const chosen = await pickFile({ multiple: false, title: t("导入主机配置"), filters: [{ name: "JSON", extensions: ["json"] }] });
          if (typeof chosen !== "string") return;
          try { const count = await invoke<number>("hosts_import", { path: chosen }); await loadHosts(); hooks.render(); toast(t("已导入 {0} 台主机。", count)); } catch (error) { toast(failure(error), "error"); }
        } }, t("导入主机配置")),
        h("button", { id: "hosts-export", onclick: async () => {
          const chosen = await pickSave({ title: t("导出主机配置"), defaultPath: "farport-hosts.json", filters: [{ name: "JSON", extensions: ["json"] }] });
          if (!chosen) return;
          try { const count = await invoke<number>("hosts_export", { path: chosen }); toast(t("已导出 {0} 台主机。", count)); } catch (error) { toast(failure(error), "error"); }
        } }, t("导出主机配置")),
        h("button", { id: "ssh-config-import", onclick: () => void importSSHConfig() }, t("导入 SSH 配置")),
        h("button", { id: "open-data", onclick: () => void invoke("open_data_dir").catch((error) => toast(failure(error), "error")) }, t("打开数据目录"))),
      h("p", { class: "muted" }, t("主机配置与 Mac 版 Farport 的 hosts.json 格式相同，可互相导入；不包含密码和私钥。凭据保存在 Windows 凭据管理器。"))),
    section(t("软件更新"), toggle("checkUpdatesOnLaunch", t("启动时检查更新"), t("每天最多检查一次；也可随时手动检查。")), h("div", { class: "row" }, h("span", { id: "version" }, `Farport ${version}`), h("button", { id: "check-update", onclick: () => void checkForUpdates(true) }, t("检查更新…")))),
    section(t("关于栖远 Farport"), h("p", { class: "muted" }, `Farport for Windows ${version} · ${t("栖远 · 连接远方，安放工作")}`),
      h("div", { class: "row" }, h("button", { onclick: () => void invoke("open_url", { url: "https://github.com/boyce-ywr/farport" }) }, "GitHub"),
        h("button", { onclick: () => void invoke("open_url", { url: "https://github.com/boyce-ywr/farport/releases" }) }, t("版本说明")))),
  ], [{ label: t("关闭"), value: "close", kind: "primary" }], (panel) => panel.classList.add("wide"));
  // 语言立即切换：重绘界面文字，不重载页面，终端和未保存的编辑都保留。
  if (lang.value !== saved) { if (lang.value === "system") localStorage.removeItem("farport.language"); else setLanguage(lang.value as "zh" | "en"); hooks.rerender(); }
}

export function renderSidebar() {
  clear(root);
  const needle = query.trim().toLowerCase();
  const visible = state.hosts.filter((item) => !needle || [item.name, item.address, item.username, item.group].some((value) => String(value).toLowerCase().includes(needle)));
  const groups = [...new Set(visible.map((item) => item.group))];
  const search = h("input", { type: "search", id: "host-search", placeholder: t("搜索主机"), value: query, oninput: (event: Event) => {
    query = (event.target as HTMLInputElement).value; renderSidebar();
    const input = document.getElementById("host-search") as HTMLInputElement; input.focus(); input.setSelectionRange(query.length, query.length);
  } });
  const shellTitle = state.shells.find((item) => item.id === state.shell)?.title ?? "PowerShell";
  const localMenu = (event: MouseEvent) => menu(event, [
    { label: t("新建本机终端"), action: () => { select(null); void connectPreferred(null); } },
    settings.localEntryMultiplexer !== "" && { label: t("新建本机普通终端"), action: () => { select(null); openPlain(null); } },
    { label: t("添加本机分屏"), action: () => splitLocal() },
    null,
    { label: t("管理会话"), action: () => go(null, "sessions") },
    { label: t("此电脑的文件"), action: () => go(null, "files") },
    { label: t("主机监控"), action: () => go(null, "monitor") },
  ]);
  root.append(
    h("div", { class: "brand" }, h("strong", null, "Farport"), h("span", { class: "muted" }, t("栖远 · 连接远方，安放工作"))),
    search,
    h("div", { class: `host local ${state.selected === null ? "selected" : ""}`, id: "host-local", onclick: () => select(null), ondblclick: () => void connectPreferred(null), oncontextmenu: localMenu },
      h("div", null, h("strong", null, t("本机终端")), h("div", { class: "muted" }, t("此电脑 · {0}", settings.localEntryMultiplexer ? `${shellTitle} · herdr` : shellTitle)))),
    h("div", { class: "group-head" }, h("span", null, t("我的主机")), h("button", { class: "icon", id: "host-add", title: t("添加主机"), onclick: () => void edit() }, "+")));
  const list = h("div", { class: "host-list", oncontextmenu: (event: MouseEvent) => { if (event.target === list) menu(event, [{ label: t("添加 SSH 主机…"), action: () => void edit() }, { label: t("导入 SSH 配置"), action: () => void importSSHConfig() }]); } });
  for (const group of groups) {
    list.append(h("div", { class: "group-name muted" }, group === "我的主机" ? t("我的主机") : group === "SSH 配置" ? t("SSH 配置") : group));
    const peers = state.hosts.filter((candidate) => candidate.group === group);
    for (const item of visible.filter((candidate) => candidate.group === group)) {
      const position = peers.findIndex((candidate) => candidate.id === item.id), entry = entryMultiplexer(item);
      const ssh = hasSSH(item);
      const hostMenu = (event: MouseEvent) => menu(event, [
        ssh && entry !== null && { label: t("连接并进入 {0}", entry === "zellij" ? "Zellij" : entry), action: () => { select(item.id); void connectPreferred(item.id); } },
        ssh && { label: t("连接普通终端"), action: () => { select(item.id); openPlain(item.id); } },
        { label: t("打开远程桌面…"), action: () => { select(item.id); hooks.openDesktop(item.id); } },
        { label: t("用系统远程桌面打开"), action: () => void systemClient(item.id) },
        null,
        { label: t("管理会话"), action: () => go(item.id, "sessions") },
        { label: t("浏览文件"), action: () => go(item.id, "files") },
        { label: t("主机监控"), action: () => go(item.id, "monitor") },
        null,
        { label: t("上移"), disabled: position <= 0, action: () => void move(item, "up") },
        { label: t("下移"), disabled: position + 1 >= peers.length, action: () => void move(item, "down") },
        { label: t("移到最前"), disabled: position <= 0, action: () => void move(item, "top") },
        null,
        { label: t("编辑主机"), action: () => void edit(host(item.id)) },
        { label: t("清除此主机保存的凭据"), action: async () => { await invoke("host_forget", { hostId: item.id }); toast(t("已清除这台主机保存的密码。")); } },
        { label: t("移除主机"), danger: true, action: () => void remove(item) },
      ]);
      list.append(h("div", { class: `host ${state.selected === item.id ? "selected" : ""}`, dataset: { host: item.name, id: item.id }, style: `--mark:${hostColor(item.color)}`,
        onmousedown: (event: MouseEvent) => { if (event.button === 0 && !needle && !(event.target as HTMLElement).closest("button")) dragging = { id: item.id, x: event.clientX, y: event.clientY, active: false, ghost: null }; },
        onclick: () => { if (!justDragged) select(item.id); }, ondblclick: () => void connectPreferred(item.id), oncontextmenu: hostMenu },
        h("span", { class: "host-mark" }),
        h("div", { class: "host-text" }, h("strong", null, item.name), h("div", { class: "muted mono" }, ssh ? `${item.username ? `${item.username}@` : ""}${item.address}:${item.port}${entry ? ` · ${entry}` : ""}` : `RDP · ${typeof item.desktopAddress === "string" && item.desktopAddress ? item.desktopAddress : item.address}:${typeof item.desktopPort === "number" ? item.desktopPort : 3389}`)),
        h("div", { class: "host-actions", onclick: (event: MouseEvent) => event.stopPropagation(), ondblclick: (event: MouseEvent) => event.stopPropagation() },
          h("button", { class: "icon", title: t("编辑主机"), dataset: { action: "edit" }, onclick: () => void edit(host(item.id)) }, "✎"),
          h("button", { class: "icon", title: t("更多操作"), dataset: { action: "more" }, onclick: hostMenu }, "⋯"))));
    }
  }
  if (state.hosts.length === 0) list.append(h("p", { class: "muted pad" }, t("还没有主机。点右上角 + 添加，或导入 SSH 配置、Mac 版的主机配置。")));
  else if (visible.length === 0) list.append(h("p", { class: "muted pad" }, t("没有匹配的主机。")));
  root.append(list, h("div", { class: "sidebar-foot" },
    h("button", { class: "foot-link", id: "local-files", onclick: () => go(null, "files") }, t("此电脑的文件")),
    h("button", { class: "foot-link", id: "transfer-center", onclick: () => hooks.show("transfers") }, t("传输中心")),
    h("button", { class: "foot-link", id: "new-window", title: "Ctrl+N", onclick: () => void invoke("window_new").catch((error) => toast(failure(error), "error")) }, t("新建窗口")),
    h("button", { class: "foot-link", id: "import-ssh-config", onclick: () => void importSSHConfig() }, t("导入 SSH 配置")),
    h("button", { class: "foot-link", id: "settings", onclick: () => void settingsDialog() }, t("设置"))));
}

/** 拖动主机排序：放到同组另一台主机上即占用其位置。 */
let dragging: { id: string; x: number; y: number; active: boolean; ghost: HTMLElement | null } | null = null;
let justDragged = false;
function dragTarget(event: MouseEvent): Host | null {
  const element = document.elementFromPoint(event.clientX, event.clientY)?.closest(".host[data-id]") as HTMLElement | null;
  const source = host(dragging?.id ?? null), target = host(element?.dataset.id ?? null);
  return source && target && target.id !== source.id && target.group === source.group ? target : null;
}
export function mountSidebar(container: HTMLElement) {
  root = container;
  window.addEventListener("mousemove", (event) => {
    if (!dragging) return;
    if (!dragging.active) {
      if (Math.hypot(event.clientX - dragging.x, event.clientY - dragging.y) < 6) return;
      dragging.active = true;
      dragging.ghost = h("div", { class: "drag-ghost" }, host(dragging.id)?.name ?? "");
      document.body.append(dragging.ghost);
    }
    dragging.ghost!.style.left = `${event.clientX + 14}px`; dragging.ghost!.style.top = `${event.clientY + 12}px`;
    root.querySelectorAll(".drop-target").forEach((element) => element.classList.remove("drop-target"));
    const target = dragTarget(event);
    if (target) root.querySelector(`.host[data-id="${target.id}"]`)?.classList.add("drop-target");
  });
  window.addEventListener("mouseup", (event) => {
    const current = dragging;
    if (!current?.active) { dragging = null; return; }
    const target = dragTarget(event);
    dragging = null;
    current.ghost?.remove();
    root.querySelectorAll(".drop-target").forEach((element) => element.classList.remove("drop-target"));
    justDragged = true; setTimeout(() => { justDragged = false; }, 0);
    const source = host(current.id);
    if (!source || !target) return;
    // 往下拖放到目标之后，往上拖放到目标之前。
    const before = state.hosts.findIndex((item) => item.id === source.id) > state.hosts.findIndex((item) => item.id === target.id);
    const list = state.hosts.filter((item) => item.id !== source.id);
    list.splice(list.findIndex((item) => item.id === target.id) + (before ? 0 : 1), 0, source);
    void saveHosts(list).then(() => hooks.render(), (error) => toast(failure(error), "error"));
  });
}
