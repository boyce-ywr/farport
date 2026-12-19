// 内嵌远程桌面（RDP）的界面：登录框、证书确认、WebGL2 画面、键鼠转发、工具栏与状态。
// 会话本身在 Rust 一侧（src-tauri/src/rdp.rs → rdp-core）；这里和它之间：帧与光标是二进制包，键鼠与帧回执是二进制调用，状态与统计是 JSON。
import { Channel, invoke } from "@tauri-apps/api/core";
import { getCurrentWindow } from "@tauri-apps/api/window";
import { ackRecord, buttonRecord, committedText, encodeBatch, formatFingerprint, formatRate, keyRecord, keySequences, moveRecord, parseFrame, parsePointer, place, releaseAllRecord, remoteSize, routeKey, sequenceRecords, toRemote, Wheel, type FramePacket, type InputRecord, type LocalAction, type Placement } from "./desktop-core";
import { settings } from "./settings";
import { failure, t } from "./i18n";
import { host, saveHosts, state, type Host } from "./state";
import { ask, dialog, h, menu, toast } from "./ui";

interface Certificate { sha256: string; subject: string; issuer: string; notBefore: number; notAfter: number }
interface Profile { address: string; port: number; username: string; domain: string; route: string; via: string; dynamicResolution: boolean; hasSavedPassword: boolean; knownCertificate: { sha256: string; subject: string; addedAt: number } | null }
interface Failure { kind: string; code: number | null; detail: string }
interface StateMessage {
  type: "state"; state: "connecting" | "connected" | "reconnecting" | "failed" | "closed";
  attempt?: number; width?: number; height?: number; nla?: boolean; retry?: number; delayMs?: number; failure?: Failure; certificate?: Certificate | null;
  messageTemplate?: string; target?: string; asksForCredentials?: boolean;
}
interface StatusMessage { type: "status"; fps: number; updates: number; rttMs: number | null; rttLive: boolean; linkKbps: number | null; receivedKbps: number | null; sentKbps: number | null; width: number; height: number }
type Message = StateMessage | StatusMessage | { type: "resizeRolledBack"; width: number; height: number } | { type: "clipboard"; token: number; inbound: boolean } | { type: "shortcutUnavailable" };
interface Login { username: string; domain: string; password: string | null; save: boolean }

const channelDefaults = () => ({ clipboard: settings.desktopClipboard, audio: settings.desktopAudio, latencyMs: Number(settings.desktopLatency) });

export async function systemClient(hostId: string) {
  const target = host(hostId);
  if (!target) return;
  const notes = [];
  if (target.desktopRoute === "jump" || target.desktopRoute === "ssh") notes.push(t("系统客户端连接本机转发端口，可能提示证书名称与 127.0.0.1 不符。请核对目标证书，并保持 Farport 运行。"));
  if ((target.desktopClipboard ?? settings.desktopClipboard) === "ask") notes.push(t("系统客户端不能逐次询问，本次将关闭剪贴板。"));
  if (notes.length && !await ask(t("用系统远程桌面打开"), notes.join(" "), t("打开"))) return;
  try { await invoke("rdp_system_client", { hostId, defaults: channelDefaults() }); } catch (error) { toast(failure(error), "error"); }
}

export interface DesktopCallbacks {
  /** 标题或状态变了，重画标签栏与状态栏。 */
  changed: () => void;
  /** 用户要关闭这个标签（Ctrl+Alt+W）。 */
  close: () => void;
  /** 会话已经交给独立窗口：从标签栏拿掉这个标签，不要关闭会话。 */
  detached: () => void;
}

const formatDate = (seconds: number) => { const date = new Date(seconds * 1000); return seconds > 0 ? `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, "0")}-${String(date.getDate()).padStart(2, "0")}` : "—"; };
/** 后端的失败提示以中文模板为词条的键，`{0}` 处是“地址:端口”。 */
const failureText = (message: StateMessage) => t(message.messageTemplate ?? "远程桌面连接出错。", message.target ?? "");

const vertexShader = `#version 300 es
in vec2 corner; out vec2 uv;
void main() { uv = vec2(corner.x, 1.0 - corner.y); gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0); }`;
// 帧缓冲里每像素是 B、G、R、0（核心交出的 0x00RRGGBB 的小端字节序），按 RGBA 纹理上传后在这里换回来。
const fragmentShader = `#version 300 es
precision mediump float; uniform sampler2D frame; in vec2 uv; out vec4 color;
void main() { color = vec4(texture(frame, uv).bgr, 1.0); }`;

/** 画面：一张与远端桌面同尺寸的纹理，每帧只把脏矩形 `texSubImage2D` 上去；等比缩放交给视口和纹理过滤。 */
class Screen {
  readonly canvas = h("canvas", { class: "desktop-canvas" });
  private gl: WebGL2RenderingContext | null;
  private texture: WebGLTexture | null = null;
  private reader: WebGLFramebuffer | null = null;
  width = 0; height = 0;
  /** 已上屏的帧数、其中的整帧数、脏矩形数（验收与诊断用）。 */
  stats = { frames: 0, full: 0, rects: 0, bytes: 0, lost: 0 };

  constructor(private onLost: () => void) {
    this.gl = this.canvas.getContext("webgl2", { alpha: false, antialias: false, depth: false, stencil: false, desynchronized: true, powerPreference: "high-performance" });
    this.canvas.addEventListener("webglcontextlost", (event) => { event.preventDefault(); this.texture = null; this.reader = null; this.stats.lost += 1; });
    // 上下文恢复后纹理没了：重建，并向后端要一次整帧。
    this.canvas.addEventListener("webglcontextrestored", () => { this.setup(); this.width = 0; this.height = 0; this.onLost(); });
    this.setup();
  }
  get available() { return this.gl !== null; }

  private setup() {
    const gl = this.gl;
    if (!gl) return;
    const compile = (type: number, source: string) => { const shader = gl.createShader(type)!; gl.shaderSource(shader, source); gl.compileShader(shader); return shader; };
    const program = gl.createProgram()!;
    gl.attachShader(program, compile(gl.VERTEX_SHADER, vertexShader)); gl.attachShader(program, compile(gl.FRAGMENT_SHADER, fragmentShader));
    gl.bindAttribLocation(program, 0, "corner");
    gl.linkProgram(program); gl.useProgram(program);
    gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer());
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([0, 0, 1, 0, 0, 1, 1, 1]), gl.STATIC_DRAW);
    gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
    gl.pixelStorei(gl.UNPACK_ALIGNMENT, 4);
    gl.clearColor(0, 0, 0, 1);
  }

  /** 把一帧的脏矩形传进纹理。尺寸变了（或还没有纹理）时只有整帧能用，其余的丢掉等整帧。返回是否用上了。 */
  upload(packet: FramePacket, bytes: Uint8Array): boolean {
    const gl = this.gl;
    if (!gl || gl.isContextLost()) return false;
    if (!this.texture || packet.width !== this.width || packet.height !== this.height) {
      if (!packet.full) return false;
      if (this.texture) gl.deleteTexture(this.texture);
      this.texture = gl.createTexture();
      gl.bindTexture(gl.TEXTURE_2D, this.texture);
      gl.texStorage2D(gl.TEXTURE_2D, 1, gl.RGBA8, packet.width, packet.height);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
      this.width = packet.width; this.height = packet.height; this.reader = null;
    }
    gl.bindTexture(gl.TEXTURE_2D, this.texture);
    for (const rect of packet.rects) {
      gl.texSubImage2D(gl.TEXTURE_2D, 0, rect.x, rect.y, rect.width, rect.height, gl.RGBA, gl.UNSIGNED_BYTE, bytes, rect.offset);
      this.stats.bytes += rect.width * rect.height * 4;
    }
    this.stats.frames += 1; this.stats.rects += packet.rects.length; if (packet.full) this.stats.full += 1;
    return true;
  }

  /** 按给定位置（设备像素）把纹理画到画布上；四周留黑。1:1 时用最近邻，缩放时用线性过滤。 */
  draw(placement: Placement) {
    const gl = this.gl;
    if (!gl || gl.isContextLost()) return;
    gl.viewport(0, 0, this.canvas.width, this.canvas.height);
    gl.clear(gl.COLOR_BUFFER_BIT);
    if (!this.texture || placement.width <= 0) return;
    const filter = placement.width === this.width && placement.height === this.height ? gl.NEAREST : gl.LINEAR;
    gl.bindTexture(gl.TEXTURE_2D, this.texture);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, filter); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, filter);
    // WebGL 的视口原点在左下角。
    gl.viewport(placement.x, this.canvas.height - placement.y - placement.height, placement.width, placement.height);
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
  }

  /** 从纹理里读一块像素（远端坐标，RGB）。验收脚本用它核对上屏的内容，不经过画布。 */
  read(x: number, y: number, width = 1, height = 1): number[] {
    const gl = this.gl;
    if (!gl || !this.texture || x < 0 || y < 0 || x + width > this.width || y + height > this.height) return [];
    this.reader ??= gl.createFramebuffer();
    gl.bindFramebuffer(gl.FRAMEBUFFER, this.reader);
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, this.texture, 0);
    const data = new Uint8Array(width * height * 4);
    gl.readPixels(x, y, width, height, gl.RGBA, gl.UNSIGNED_BYTE, data);
    gl.bindFramebuffer(gl.FRAMEBUFFER, null);
    const rgb: number[] = [];
    for (let index = 0; index < data.length; index += 4) rgb.push(data[index + 2], data[index + 1], data[index]);
    return rgb;
  }
}

/** Farport 自己的登录框。密码只交给后端：连上后可存进 Windows 凭据管理器，不进 hosts.json。 */
async function loginDialog(target: Host, profile: Profile, initial: Login, notice: string): Promise<Login | null> {
  const username = h("input", { type: "text", spellcheck: "false", autocomplete: "off", value: initial.username, id: "rdp-username", placeholder: t("例如 Administrator 或 user@corp.example") });
  const domain = h("input", { type: "text", spellcheck: "false", autocomplete: "off", value: initial.domain, id: "rdp-domain", placeholder: t("本地账户留空") });
  const password = h("input", { type: "password", autocomplete: "off", id: "rdp-password", placeholder: profile.hasSavedPassword && notice === "" ? t("留空使用已保存的密码") : "" });
  const save = h("input", { type: "checkbox", id: "rdp-save", checked: initial.save });
  while (true) {
    const choice = await dialog(t("登录远程桌面 · {0}", target.name), [
      h("p", { class: "muted mono" }, `${profile.address}:${profile.port}` + (profile.via ? ` · ${t("经 {0} 的 SSH 通道", profile.via)}` : ` · ${t("直连")}`)),
      notice !== "" && h("p", { class: "error", id: "rdp-login-notice" }, notice),
      h("div", { class: "row top" }, h("label", { class: "grow" }, t("用户名"), username), h("label", { class: "grow" }, t("域"), domain)),
      h("label", null, t("密码"), password),
      h("label", { class: "check" }, save, t("保存到 Windows 凭据管理器")),
      h("p", { class: "muted" }, t("密码只用于这次登录；勾选保存后存入 Windows 凭据管理器，不写入主机配置。")),
    ], [{ label: t("取消"), value: "cancel" }, { label: t("连接"), value: "ok", kind: "primary" }], () => (username.value === "" ? username : password).focus());
    if (choice !== "ok") return null;
    // “域\用户”的写法拆开；“用户@域”原样交给服务器。
    let name = username.value.trim(), realm = domain.value.trim();
    const slash = name.indexOf("\\");
    if (slash > 0) { realm = realm || name.slice(0, slash); name = name.slice(slash + 1); }
    if (name === "") { notice = t("请输入桌面登录名。"); continue; }
    if (password.value === "" && !(profile.hasSavedPassword && notice === "")) { notice = t("需要输入密码。"); continue; }
    return { username: name, domain: realm, password: password.value === "" ? null : password.value, save: save.checked };
  }
}

/** 服务器证书过不了系统信任链：首次连接时显示指纹让用户确认；和上次记录的不一样时明确警告，默认按钮是取消。 */
async function confirmCertificate(target: Host, profile: Profile, certificate: Certificate, changed: boolean): Promise<boolean> {
  const rows = [
    h("p", null, changed ? t("这台主机的证书变了。如果你没有重装系统或更换证书，可能有人在冒充它。") : t("首次连接这台主机的远程桌面。它的证书不是由受信任的机构签发的（自签证书很常见）。请核对指纹；信任后会记下它，之后证书变化会警告。")),
    h("p", { class: "muted mono" }, `${profile.address}:${profile.port}`),
    h("label", null, t("SHA-256 指纹"), h("pre", { class: "mono fingerprint", id: "rdp-fingerprint" }, formatFingerprint(certificate.sha256))),
    changed && profile.knownCertificate && h("label", null, t("上次记录的指纹"), h("pre", { class: "mono fingerprint muted", id: "rdp-fingerprint-old" }, formatFingerprint(profile.knownCertificate.sha256))),
    h("p", { class: "muted" }, t("主题：{0}", certificate.subject || "—")),
    h("p", { class: "muted" }, t("有效期：{0} 至 {1}", formatDate(certificate.notBefore), formatDate(certificate.notAfter))),
    h("p", { class: "muted" }, t("密码在你确认之前不会发出。")),
  ];
  const buttons = changed ? [{ label: t("仍然信任新证书"), value: "trust", kind: "danger" as const }, { label: t("取消"), value: "cancel", kind: "primary" as const }]
    : [{ label: t("取消"), value: "cancel" }, { label: t("信任并继续"), value: "trust", kind: "primary" as const }];
  const choice = await dialog(changed ? t("证书已变化 · {0}", target.name) : t("确认服务器证书 · {0}", target.name), rows, buttons, (panel) => (panel.querySelector(changed ? "[data-value=cancel]" : "[data-value=trust]") as HTMLElement).focus());
  if (choice !== "trust") return false;
  await invoke("rdp_trust", { hostId: target.id, certificate });
  return true;
}

export class Desktop {
  readonly element: HTMLElement;
  private screen: Screen;
  private stage: HTMLElement;
  private overlay: HTMLElement;
  private toolbar: HTMLElement;
  private session: number | null = null;
  private profile: Profile | null = null;
  private login: Login | null = null;
  private nla = true;
  private visible = false;
  private disposed = false;
  private mode: "fit" | "actual" = "fit";
  private get placement(): Placement {
    const { canvas, width, height } = this.screen;
    return place(canvas.width, canvas.height, width, height, this.mode);
  }
  private queue: InputRecord[] = [];
  private wheel = new Wheel();
  private capture = false;
  private windowFocus = () => { if (this.shown()) this.syncFocus(); };
  private windowBlur = () => { if (this.visible) { this.syncFocus(false); this.releaseKeys(); } };
  private prompt = h("div", { class: "desktop-consent" });
  private flushing = false;
  private scheduled = false;
  private pendingAck: number | null = null;
  private drawRequested = false;
  private lastPointer = "";
  private requested = "";
  private generation = 0;
  private observer: ResizeObserver;
  private countdown: number | null = null;
  /** 最近的状态与统计，标签栏和状态栏读它。 */
  phase: StateMessage["state"] | "idle" = "idle";
  status: StatusMessage | null = null;
  resolutionStuck = false;

  constructor(readonly hostId: string, private callbacks: DesktopCallbacks, private popout = false) {
    this.screen = new Screen(() => { if (this.session !== null) void invoke("rdp_pause", { id: this.session, paused: false }).then(() => this.reattachOutput()); });
    this.overlay = h("div", { class: "desktop-overlay" });
    this.stage = h("div", { class: "desktop-stage", tabindex: "0", inputmode: "none" }, this.screen.canvas, this.overlay, this.prompt);
    this.toolbar = h("div", { class: "desktop-toolbar" });
    this.element = h("div", { class: "desktop", dataset: { host: hostId } }, this.toolbar, this.stage);
    this.bind();
    this.observer = new ResizeObserver(() => this.layout());
    this.observer.observe(this.stage);
    // 验收脚本经调试端口读它：上屏统计、纹理里的像素、当前会话号。
    (this.element as unknown as { probe: unknown }).probe = {
      stats: () => ({ ...this.screen.stats, width: this.screen.width, height: this.screen.height, session: this.session, phase: this.phase, placement: this.placement, canvas: [this.screen.canvas.width, this.screen.canvas.height], status: this.status }),
      read: (x: number, y: number, width = 1, height = 1) => this.screen.read(x, y, width, height),
      send: (records: InputRecord[]) => { this.queue.push(...records); this.flush(); },
    };
    this.renderToolbar();
  }

  get title(): string { return `${host(this.hostId)?.name ?? t("未知主机")} · ${t("桌面")}`; }
  get hasKeyboard(): boolean { return document.activeElement === this.stage && !document.querySelector(".overlay"); }
  get connected(): boolean { return this.phase === "connected"; }
  focus() { if (!document.querySelector(".overlay")) this.stage.focus({ preventScroll: true }); }

  // ---------- 连接 ----------

  /** 打开：读桌面设置，问登录信息（有保存的密码就直接连），再开始会话。 */
  async open(notice = "") {
    const target = host(this.hostId);
    if (!target) { this.fail(t("主机不存在，请刷新后重试。")); return; }
    const generation = ++this.generation;
    try { this.profile = await invoke<Profile>("rdp_profile", { hostId: this.hostId }); }
    catch (error) { this.fail(failure(error)); return; }
    if (generation !== this.generation || this.disposed) return;
    const profile = this.profile;
    const remembered: Login = this.login ?? { username: profile.username, domain: profile.domain, password: null, save: false };
    if (notice !== "" || remembered.username === "" || (!profile.hasSavedPassword && remembered.password === null)) {
      this.message(t("等待登录信息…"));
      const answer = await loginDialog(target, profile, { ...remembered, password: null }, notice);
      if (generation !== this.generation || this.disposed) return;
      if (!answer) { this.fail(t("已取消连接。")); return; }
      this.login = answer;
    } else this.login = remembered;
    await this.start();
  }

  /** 用现有的登录信息开始一个会话（证书确认、同意不做 NLA 之后也走这里）。 */
  private async start() {
    const login = this.login;
    if (!login || this.disposed) return;
    await this.closeSession();
    if (this.disposed) return;
    const generation = this.generation;
    const [width, height] = this.wanted();
    this.phase = "connecting"; this.status = null; this.resolutionStuck = false; this.requested = `${width}x${height}`;
    this.message(t("正在连接…"));
    this.callbacks.changed();
    try {
      const id = await invoke<number>("rdp_open", { request: { hostId: this.hostId, defaults: channelDefaults(), username: login.username, domain: login.domain, password: login.password, save: login.save, width, height, scale: this.scale(), nla: this.nla }, output: this.channel() });
      if (generation !== this.generation) { await invoke("rdp_close", { id }); return; }
      this.session = id;
      this.syncFocus();
      void invoke("rdp_pause", { id, paused: !this.shown() });
    } catch (error) { if (generation === this.generation) this.fail(failure(error)); }
  }

  /** 接手一个已有的会话（弹出到独立窗口，或从独立窗口收回）。 */
  async adopt(session: number) {
    this.session = session;
    this.message(t("正在连接…"));
    try {
      this.profile = await invoke<Profile>("rdp_profile", { hostId: this.hostId });
      if (this.session === session) await this.reattachOutput();
    } catch (error) { this.fail(failure(error)); }
  }
  private async reattachOutput() {
    if (this.session === null) return;
    await invoke("rdp_attach", { id: this.session, output: this.channel() });
    await invoke("rdp_pause", { id: this.session, paused: !this.shown() });
  }

  private channel(): Channel<ArrayBuffer | Message> {
    const channel = new Channel<ArrayBuffer | Message>();
    const generation = this.generation;
    channel.onmessage = (message) => {
      if (generation !== this.generation || this.disposed) return;
      if (message instanceof ArrayBuffer) this.packet(new Uint8Array(message)); else this.control(message);
    };
    return channel;
  }

  private packet(bytes: Uint8Array) {
    if (bytes[0] === 2) { this.pointer(bytes); return; }
    const frame = parseFrame(bytes);
    if (!frame) return;
    // 没用上的帧（纹理还没建、上下文丢了）也回执，否则后端会一直等。
    this.screen.upload(frame, bytes);
    this.pendingAck = frame.sequence;
    if (this.overlay.dataset.kind === "progress") this.message("");
    this.requestDraw();
  }

  private requestDraw() {
    if (this.drawRequested) return;
    this.drawRequested = true;
    requestAnimationFrame(() => {
      this.drawRequested = false;
      if (this.disposed) return;
      this.screen.draw(this.placement);
      // 画上去之后才回执：后端据此限流，界面跟不上时在它那边合帧。
      if (this.pendingAck !== null) { this.queue.push(ackRecord(this.pendingAck)); this.pendingAck = null; this.flush(); }
    });
  }

  private control(message: Message) {
    if (message.type === "shortcutUnavailable") {
      this.capture = false; this.renderToolbar(); toast(t("无法捕获系统快捷键，请用工具栏发送。"), "error"); return;
    }
    if (message.type === "clipboard") {
      const id = this.session;
      if (!this.hasKeyboard || !this.shown() || id === null) return;
      const answer = (allow: boolean) => {
        this.prompt.replaceChildren();
        void invoke("rdp_clipboard_answer", { id, token: message.token, allow }).catch(() => {});
      };
      this.prompt.replaceChildren(h("span", null, message.inbound ? t("允许远端替换本机剪贴板？") : t("允许远端读取这次复制的内容？")),
        h("button", { onclick: () => answer(false) }, t("拒绝")), h("button", { class: "primary", onclick: () => answer(true) }, t("仅允许这次")));
      return;
    }
    if (message.type === "status") { this.status = message; this.callbacks.changed(); return; }
    if (message.type === "resizeRolledBack") {
      // 远端没有按窗口改分辨率：保持它现在的尺寸，画面照常等比缩放。
      this.resolutionStuck = true;
      toast(t("远端没有改用新的分辨率，画面按 {0}×{1} 等比缩放显示。", message.width, message.height));
      this.callbacks.changed();
      return;
    }
    this.phase = message.state;
    this.syncFocus();
    if (this.countdown !== null) { clearInterval(this.countdown); this.countdown = null; }
    if (message.state === "connecting") this.message((message.attempt ?? 1) > 1 ? t("正在重新连接（第 {0} 次）…", (message.attempt ?? 2) - 1) : t("正在连接…"));
    else if (message.state === "connected") {
      this.message(this.screen.stats.frames > 0 ? "" : t("已登录，等待画面…"));
      void this.rememberLogin();
      this.layout();
    } else if (message.state === "reconnecting") {
      const until = Date.now() + (message.delayMs ?? 0), text = failureText(message);
      const show = () => this.message(`${text} ${t("{0} 秒后重新连接（第 {1} 次）。", Math.max(0, Math.ceil((until - Date.now()) / 1000)), message.retry ?? 1)}`, "error",
        [h("button", { class: "primary", dataset: { action: "reconnect-now" }, onclick: () => { if (this.session !== null) void invoke("rdp_reconnect", { id: this.session }); } }, t("立即重连"))]);
      show(); this.countdown = window.setInterval(show, 1000);
    } else if (message.state === "failed") void this.failed(message);
    else if (message.state === "closed" && this.overlay.dataset.kind !== "error") this.message(t("远程桌面已断开"), "error", [this.retryButton()]);
    this.callbacks.changed();
  }

  /** 会话以失败结束：按失败的种类决定下一步。认证类的重新问密码，证书类的问用户，其余显示原因并给出能做的动作。 */
  private async failed(message: StateMessage) {
    const target = host(this.hostId), profile = this.profile, kind = message.failure?.kind ?? "";
    await this.closeSession();
    if (this.disposed) return;
    if (!target || !profile) { this.fail(failureText(message), message.failure?.detail); return; }
    if ((kind === "certificateUnknown" || kind === "certificateChanged") && message.certificate) {
      this.message(t("等待确认服务器证书…"));
      let trusted = false;
      try { trusted = await confirmCertificate(target, profile, message.certificate, kind === "certificateChanged"); } catch (error) { this.fail(failure(error)); return; }
      if (this.disposed) return;
      if (!trusted) { this.fail(t("已取消连接。")); return; }
      profile.knownCertificate = { sha256: message.certificate.sha256, subject: message.certificate.subject, addedAt: 0 };
      await this.start();
    } else if (kind === "nlaNotEnabled") {
      this.message(t("等待确认…"));
      if (!await ask(t("未启用网络级别身份验证"), failureText(message), t("仍然连接"))) { this.fail(t("已取消连接。")); return; }
      this.nla = false;
      await this.start();
    } else if (message.asksForCredentials) {
      // 不带着同一个密码再试：清掉它，重新问。域里连续错几次会锁账户。
      if (this.login) this.login = { ...this.login, password: null, save: false };
      await this.open(failureText(message));
    } else this.fail(failureText(message), message.failure?.detail);
  }

  /** 第一次连上后把用过的登录名和域记进主机配置（不含密码）；Windows 版只有 RDP，顺带写明桌面协议。 */
  private async rememberLogin() {
    const target = host(this.hostId), login = this.login;
    if (!target || !login) return;
    const next: Host = { ...target, desktopProtocol: "rdp" };
    if (login.username) next.desktopUsername = login.username; else delete next.desktopUsername;
    if (login.domain) next.domain = login.domain; else delete next.domain;
    if (next.desktopProtocol === target.desktopProtocol && next.desktopUsername === target.desktopUsername && next.domain === target.domain) return;
    try { await saveHosts(state.hosts.map((item) => (item.id === next.id ? next : item))); } catch { /* 记不下来不影响这次连接 */ }
  }

  private retryButton() { return h("button", { class: "primary", dataset: { action: "retry" }, onclick: () => void this.open() }, t("重新连接")); }
  private fail(text: string, detail?: string) {
    this.phase = "failed";
    const buttons: HTMLElement[] = [this.retryButton()];
    if (this.profile) buttons.push(h("button", { dataset: { action: "system" }, onclick: () => void systemClient(this.hostId) }, t("用系统远程桌面打开")));
    this.message(text, "error", buttons, detail);
    this.callbacks.changed();
  }

  /** 画面上的提示层。`text` 为空即隐藏。 */
  private message(text: string, kind: "progress" | "error" = "progress", buttons: HTMLElement[] = [], detail?: string) {
    this.overlay.dataset.kind = text === "" ? "" : kind;
    this.overlay.style.display = text === "" ? "none" : "";
    if (text === "") { this.overlay.replaceChildren(); return; }
    this.overlay.replaceChildren(h("div", { class: `desktop-notice ${kind}` }, h("p", { class: "desktop-message" }, text),
      buttons.length > 0 && h("div", { class: "actions" }, ...buttons),
      detail !== undefined && detail !== "" && h("details", null, h("summary", null, t("详情")), h("pre", { class: "mono" }, detail))));
  }

  private async closeSession() {
    this.syncFocus(false);
    this.queue = [];
    const id = this.session;
    this.session = null;
    this.generation += 1;
    if (id !== null) await invoke("rdp_close", { id }).catch(() => {});
  }

  // ---------- 画面与尺寸 ----------

  private scale(): number { return Math.round((window.devicePixelRatio || 1) * 100); }
  /** 想让远端用的分辨率：画面区域的设备像素数，这样本地每个像素对远端一个像素，文字不发虚。 */
  private wanted(): [number, number] {
    const rect = this.stage.getBoundingClientRect(), ratio = window.devicePixelRatio || 1;
    return rect.width < 50 || rect.height < 50 ? [1280, 800] : remoteSize(rect.width * ratio, rect.height * ratio);
  }
  private shown(): boolean { return this.visible && !document.hidden; }

  private layout() {
    const rect = this.stage.getBoundingClientRect(), ratio = window.devicePixelRatio || 1;
    if (rect.width < 2 || rect.height < 2) return;
    const [width, height] = [Math.round(rect.width * ratio), Math.round(rect.height * ratio)];
    if (this.screen.canvas.width !== width || this.screen.canvas.height !== height) { this.screen.canvas.width = width; this.screen.canvas.height = height; }
    this.screen.draw(this.placement);
    // 窗口大小变了：请远端跟着改分辨率。防抖和失败回滚在后端。
    if (this.session !== null && this.connected && this.profile?.dynamicResolution && this.shown()) {
      const [wantedWidth, wantedHeight] = this.wanted(), key = `${wantedWidth}x${wantedHeight}`;
      if (key !== this.requested) { this.requested = key; this.resolutionStuck = false; void invoke("rdp_resize", { id: this.session, width: wantedWidth, height: wantedHeight, scale: this.scale() }); }
    }
  }

  /** 标签切到前台或后台。后台时后端不再发帧（更新照常收进它的帧缓冲），回到前台先来一次整帧。 */
  setVisible(visible: boolean) {
    if (this.visible === visible) return;
    this.visible = visible;
    this.syncFocus();
    this.applyVisibility();
    if (visible) requestAnimationFrame(() => this.layout()); else this.releaseKeys();
  }
  private applyVisibility() { if (this.session !== null) void invoke("rdp_pause", { id: this.session, paused: !this.shown() }).catch(() => {}); }

  private pointer(bytes: Uint8Array) {
    const pointer = parsePointer(bytes);
    if (!pointer) return;
    let cursor = "default";
    if (pointer.kind === "hidden") cursor = "none";
    else if (pointer.kind === "bitmap") {
      // 服务器会反复发同一个光标（动画光标更是每帧一个）：内容没变就不重做。
      let hash = 2166136261;
      for (let index = 0; index < pointer.rgba.length; index += 1) hash = Math.imul(hash ^ pointer.rgba[index], 16777619);
      const key = `${pointer.width}x${pointer.height}:${pointer.hotspotX},${pointer.hotspotY}:${hash}`;
      if (key === this.lastPointer) return;
      this.lastPointer = key;
      // 浏览器不接受超过 128×128 的光标图。
      if (pointer.width > 128 || pointer.height > 128) cursor = "default";
      else {
        const canvas = document.createElement("canvas");
        canvas.width = pointer.width; canvas.height = pointer.height;
        const pixels = new ImageData(pointer.width, pointer.height);
        pixels.data.set(pointer.rgba);
        canvas.getContext("2d")!.putImageData(pixels, 0, 0);
        cursor = `url(${canvas.toDataURL()}) ${Math.min(pointer.hotspotX, pointer.width - 1)} ${Math.min(pointer.hotspotY, pointer.height - 1)}, default`;
      }
      this.screen.canvas.style.cursor = cursor;
      return;
    }
    this.lastPointer = cursor;
    this.screen.canvas.style.cursor = cursor;
  }

  // ---------- 输入 ----------

  private send(record: InputRecord, immediate: boolean) {
    if (this.session === null || !this.connected) return;
    // 连续的鼠标移动只留最后一个。
    const last = this.queue[this.queue.length - 1];
    if (record[0] === 2 && last?.[0] === 2) this.queue[this.queue.length - 1] = record; else this.queue.push(record);
    if (immediate) this.flush();
    else if (!this.scheduled) { this.scheduled = true; requestAnimationFrame(() => { this.scheduled = false; this.flush(); }); }
  }
  /** 把攒着的记录作为一次二进制调用发出去；上一次还没返回时先攒着，保证顺序。 */
  private flush() {
    if (this.flushing || this.queue.length === 0 || this.session === null) return;
    const records = this.queue.splice(0, this.queue.length);
    this.flushing = true;
    void invoke("rdp_input", encodeBatch(this.session, records)).catch(() => {}).finally(() => { this.flushing = false; this.flush(); });
  }
  private releaseKeys() { if (this.session !== null && this.connected) { this.queue.push(releaseAllRecord()); this.flush(); } }
  private syncFocus(focused = this.hasKeyboard && this.shown() && this.connected && document.hasFocus()) {
    if (!focused) this.prompt.replaceChildren();
    if (this.session !== null) void invoke("rdp_focus", { id: this.session, focused, capture: this.capture }).catch(() => {});
  }
  /** 向远端发一个组合键（工具栏“发送按键”）。 */
  sendKeys(name: keyof typeof keySequences) { if (this.session !== null && this.connected) { this.queue.push(...sequenceRecords(keySequences[name])); this.flush(); this.focus(); } }

  /** 桌面有键盘焦点时处理一个按键。返回 true 表示这个键已经处理（发给了远端或执行了本地动作），别的快捷键处理不要再碰它。 */
  key(event: KeyboardEvent): boolean {
    if (!this.hasKeyboard) return false;
    const route = routeKey({ code: event.code, ctrl: event.ctrlKey, alt: event.altKey, altGraph: event.getModifierState("AltGraph"), meta: event.metaKey });
    if (route.to === "local") return false;
    event.preventDefault(); event.stopImmediatePropagation();
    if (route.to === "action") { if (event.type === "keydown" && !event.repeat) this.act(route.action); return true; }
    this.send(keyRecord(route.scancode, route.extended, event.type === "keydown"), true);
    return true;
  }

  private act(action: LocalAction) {
    if (action === "fullscreen") void this.toggleFullscreen();
    else if (action === "release") { this.releaseKeys(); this.stage.blur(); toast(t("键盘已释放。点击画面继续操作远端。")); }
    else if (action === "close") { this.releaseKeys(); this.callbacks.close(); }
    else if (action === "ctrlAltDel") {
      // 这时本地的 Ctrl、Alt 还按着，远端也认为它们按着：先全部松开，再发完整的组合。
      this.queue.push(releaseAllRecord());
      this.sendKeys("ctrlAltDel");
    }
  }

  private position(event: MouseEvent): [number, number] {
    const rect = this.screen.canvas.getBoundingClientRect(), ratio = window.devicePixelRatio || 1;
    return toRemote((event.clientX - rect.left) * ratio, (event.clientY - rect.top) * ratio, this.placement, this.screen.width, this.screen.height);
  }

  private bind() {
    const canvas = this.screen.canvas;
    window.addEventListener("focus", this.windowFocus);
    window.addEventListener("blur", this.windowBlur);
    canvas.addEventListener("pointerdown", (event) => {
      this.focus();
      if (event.button > 4) return;
      event.preventDefault();
      canvas.setPointerCapture(event.pointerId);
      this.send(moveRecord(...this.position(event)), false);
      this.send(buttonRecord(event.button, true), true);
    });
    canvas.addEventListener("pointerup", (event) => {
      if (event.button > 4) return;
      event.preventDefault();
      this.send(moveRecord(...this.position(event)), false);
      this.send(buttonRecord(event.button, false), true);
    });
    canvas.addEventListener("pointermove", (event) => this.send(moveRecord(...this.position(event)), false));
    canvas.addEventListener("wheel", (event) => {
      event.preventDefault(); event.stopPropagation();
      this.send(moveRecord(...this.position(event)), false);
      for (const record of this.wheel.records(event.deltaX, event.deltaY, event.deltaMode, event.shiftKey)) this.send(record, false);
    }, { passive: false });
    // 鼠标的后退、前进键不要让 WebView 自己去翻页。
    canvas.addEventListener("auxclick", (event) => event.preventDefault());
    canvas.addEventListener("contextmenu", (event) => { event.preventDefault(); event.stopPropagation(); });
    // 失去焦点时松开远端还按着的键，免得修饰键卡住。
    this.prompt.addEventListener("mousedown", (event) => event.preventDefault());
    this.stage.addEventListener("focus", () => { this.element.classList.add("keyboard"); this.syncFocus(); });
    this.stage.addEventListener("blur", () => { this.releaseKeys(); this.syncFocus(false); this.element.classList.remove("keyboard"); });
  }

  // ---------- 工具栏 ----------

  private renderToolbar() {
    const sendMenu = (event: MouseEvent) => menu(event, [
      { label: "Ctrl+Alt+Del", action: () => this.sendKeys("ctrlAltDel") }, { label: t("Win 键"), action: () => this.sendKeys("win") }, { label: "Alt+Tab", action: () => this.sendKeys("altTab") },
      { label: "Ctrl+Shift+Esc", action: () => this.sendKeys("ctrlShiftEsc") }, { label: "Alt+F4", action: () => this.sendKeys("altF4") }, { label: "Win+R", action: () => this.sendKeys("winR") },
      { label: t("切换远端输入法（Win+空格）"), action: () => this.sendKeys("winSpace") },
      { label: t("用本机输入法发送文字…"), action: () => void this.localText() },
      { label: this.capture ? t("停止捕获系统快捷键") : t("捕获系统快捷键（实验）"), action: () => { this.capture = !this.capture; this.renderToolbar(); if (this.hasKeyboard) this.syncFocus(); else this.focus(); } },
    ]);
    this.toolbar.replaceChildren(
      h("button", { dataset: { action: "send-keys" }, class: this.capture ? "primary" : "", title: t("这些组合键会被本机系统截走，从这里发给远端"), onclick: sendMenu }, this.capture ? t("发送按键 · 尝试捕获") : t("发送按键")),
      h("button", { dataset: { action: "ctrl-alt-del" }, title: "Ctrl+Alt+End", onclick: () => this.sendKeys("ctrlAltDel") }, "Ctrl+Alt+Del"),
      h("button", { dataset: { action: "scale" }, title: t("等比缩放到窗口，或按 1:1 显示"), onclick: () => { this.mode = this.mode === "fit" ? "actual" : "fit"; this.renderToolbar(); this.layout(); this.focus(); } }, this.mode === "fit" ? t("适应窗口") : "1:1"),
      h("button", { dataset: { action: "fullscreen" }, title: "Ctrl+Alt+F", onclick: () => void this.toggleFullscreen() }, t("全屏")),
      this.popout ? h("button", { dataset: { action: "dock" }, onclick: () => void getCurrentWindow().close() }, t("收回标签"))
        : h("button", { dataset: { action: "popout" }, onclick: () => void this.popOut() }, t("弹出窗口")),
      h("div", { class: "spacer" }),
      h("span", { class: "muted desktop-hint" }, t("Ctrl+Alt+Esc 释放键盘 · Ctrl+Alt+W 关闭")),
      h("button", { dataset: { action: "reconnect" }, onclick: () => void this.open() }, t("重新连接")),
      h("button", { dataset: { action: "diagnostics" }, onclick: () => void this.copyDiagnostics() }, t("复制连接诊断")));
  }

  private async toggleFullscreen() {
    const current = getCurrentWindow(), on = !await current.isFullscreen();
    await current.setFullscreen(on);
    document.getElementById("app")!.classList.toggle("desktop-fullscreen", on);
    if (on) toast(t("按 Ctrl+Alt+F 退出全屏。"));
    requestAnimationFrame(() => { this.layout(); this.focus(); });
  }

  async popOut() {
    if (this.session === null) { toast(t("连上之后才能弹出到独立窗口。"), "error"); return; }
    const id = this.session;
    this.syncFocus(false);
    try { await invoke("rdp_popout", { id, title: this.title }); } catch (error) { toast(failure(error), "error"); return; }
    // 会话交给新窗口：这边不再收它的帧，也不关闭它。
    this.session = null; this.generation += 1;
    this.callbacks.detached();
  }

  private async localText() {
    const id = this.session;
    if (id === null || !this.connected) return;
    const input = h("input", { type: "text", maxlength: "64", autocomplete: "off" });
    const result = await dialog(t("用本机输入法发送文字…"), [input], [{ label: t("取消"), value: "cancel" }, { label: t("发送文字"), value: "send", kind: "primary" }], () => input.focus());
    if (id !== this.session || !this.connected) return;
    if (result === "send") { this.queue.push(...committedText(input.value)); this.flush(); }
    this.focus();
  }

  async copyDiagnostics() {
    try {
      const base = await invoke<string>("diagnostics", { hostId: this.hostId });
      const log = this.session === null ? [] : await invoke<{ atMs: number; phase: string; detail: string }[]>("rdp_lifecycle", { id: this.session });
      const lines = log.map((entry) => `${new Date(entry.atMs).toISOString()}  ${entry.phase}  ${entry.detail}`);
      const stats = this.screen.stats;
      await navigator.clipboard.writeText(`${base}\n\ndesktop session lifecycle:\n${lines.join("\n") || "(none)"}\n\nrenderer: frames=${stats.frames} full=${stats.full} rects=${stats.rects} texture=${this.screen.width}x${this.screen.height} context-lost=${stats.lost}`);
      toast(t("已复制连接诊断（不含密码与密钥内容）。"));
    } catch (error) { toast(failure(error), "error"); }
  }

  /** 状态栏上的几项：协议与路径、分辨率、延迟、帧率、带宽。拿不到的显示“—”，不编数字。 */
  statusItems(): string[] {
    const profile = this.profile, status = this.status, items = ["RDP"];
    if (profile) items.push(profile.via ? t("经 {0} 的 SSH 通道", profile.via) : t("直连"));
    if (this.phase !== "connected" || !status) { items.push(this.phase === "connecting" ? t("正在连接…") : this.phase === "reconnecting" ? t("正在重新连接…") : this.phase === "connected" ? t("已连接") : t("未连接")); return items; }
    items.push(`${status.width}×${status.height}${this.resolutionStuck ? ` · ${t("未跟随窗口")}` : ""}`);
    items.push(status.rttMs === null ? t("延迟 —") : status.rttLive ? t("延迟 {0} ms", status.rttMs) : t("延迟 {0} ms（连接时）", status.rttMs));
    items.push(t("{0} 帧/秒", status.fps));
    if (status.receivedKbps !== null && status.sentKbps !== null) items.push(`↓ ${formatRate(status.receivedKbps)} · ↑ ${formatRate(status.sentKbps)}`);
    else if (status.linkKbps !== null) items.push(t("链路 {0}", formatRate(status.linkKbps)));
    else items.push(t("带宽 —"));
    if (!this.hasKeyboard) items.push(t("键盘在本地"));
    return items;
  }

  /** 关闭标签：断开会话。返回后后端已经关掉回环端口。 */
  async dispose() {
    this.disposed = true;
    window.removeEventListener("focus", this.windowFocus);
    window.removeEventListener("blur", this.windowBlur);
    this.observer.disconnect();
    if (this.countdown !== null) clearInterval(this.countdown);
    if (document.getElementById("app")!.classList.contains("desktop-fullscreen")) { document.getElementById("app")!.classList.remove("desktop-fullscreen"); void getCurrentWindow().setFullscreen(false); }
    await this.closeSession();
    this.element.remove();
  }
  /** 窗口最小化或被遮住时也暂停出帧。 */
  visibilityChanged() { this.applyVisibility(); if (this.shown()) requestAnimationFrame(() => this.layout()); else this.releaseKeys(); }
}

/** 弹出窗口里只有一个桌面：整页就是它。 */
export async function mountDesktopWindow(root: HTMLElement, session: number) {
  root.classList.add("desktop-window");
  let desktop: Desktop | null = null;
  let hostId: string;
  try { hostId = await invoke<string>("rdp_attach", { id: session, output: new Channel() }); }
  catch (error) { root.append(h("p", { class: "error pad" }, failure(error))); return; }
  const bar = h("div", { class: "statusbar" });
  const paint = () => bar.replaceChildren(...(desktop?.statusItems() ?? []).map((item, index) => h("span", { class: index === 0 ? "" : "muted" }, item)));
  desktop = new Desktop(hostId, { changed: paint, close: () => void getCurrentWindow().close(), detached: () => {} }, true);
  root.append(h("main", null, h("div", { class: "view view-terminal" }, h("div", { class: "stage" }, h("div", { class: "tab-root" }, desktop.element))), bar));
  void getCurrentWindow().setTitle(`${desktop.title} · 栖远 Farport`);
  desktop.setVisible(true);
  await desktop.adopt(session);
  desktop.focus();
  const view = desktop;
  window.addEventListener("keydown", (event) => { view.key(event); }, true);
  window.addEventListener("keyup", (event) => { view.key(event); }, true);
  window.addEventListener("blur", () => view.visibilityChanged());
  document.addEventListener("visibilitychange", () => view.visibilityChanged());
  window.addEventListener("contextmenu", (event) => event.preventDefault());
  setInterval(paint, 1000);
}
