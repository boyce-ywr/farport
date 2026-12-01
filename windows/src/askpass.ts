import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { t } from "./i18n";
import { dialog, h } from "./ui";

interface Prompt { id: number; kind: "confirm" | "secret"; text: string; label: string; canSave: boolean }

const closers = new Map<number, (value: string | null) => void>();

/** 后台 SSH 连接需要确认主机密钥或输入密码时，由主窗口显示提示。 */
async function show(prompt: Prompt) {
  let value: string | null = null, save = false;
  if (prompt.kind === "confirm") {
    const choice = await dialog(t("确认主机密钥 · {0}", prompt.label),
      [h("p", { class: "mono" }, prompt.text), h("p", { class: "muted" }, t("首次连接这台主机。请核对指纹；信任后会记录到 Farport 的 known_hosts，之后指纹变化会拒绝连接。"))],
      [{ label: t("取消"), value: "no" }, { label: t("信任并继续"), value: "yes", kind: "primary" }],
      (_root, close) => { closers.set(prompt.id, close); });
    value = choice === "yes" ? "yes" : null;
  } else {
    const input = h("input", { type: "password", id: "askpass-secret", autocomplete: "off" });
    const remember = h("input", { type: "checkbox", id: "askpass-save" });
    const choice = await dialog(t("需要认证 · {0}", prompt.label),
      [h("p", { class: "mono" }, prompt.text), h("label", null, t("密码或口令"), input),
       prompt.canSave && h("label", { class: "check" }, remember, t("保存到 Windows 凭据管理器"))],
      [{ label: t("取消"), value: "cancel" }, { label: t("确认"), value: "ok", kind: "primary" }],
      (_root, close) => { closers.set(prompt.id, close); input.focus(); });
    value = choice === "ok" ? input.value : null;
    save = remember.checked;
  }
  closers.delete(prompt.id);
  await invoke("askpass_answer", { id: prompt.id, value, save });
}

export async function mountAskpass() {
  await listen<Prompt>("askpass", (event) => void show(event.payload));
  // 后端超时或连接已结束：关闭仍开着的提示。
  await listen<number>("askpass-closed", (event) => closers.get(event.payload)?.(null));
}
