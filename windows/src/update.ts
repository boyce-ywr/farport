import { invoke } from "@tauri-apps/api/core";
import { relaunch } from "@tauri-apps/plugin-process";
import { check } from "@tauri-apps/plugin-updater";
import { failure, t } from "./i18n";
import { ask, progressToast, toast } from "./ui";

let busy = false;

/** 检查并安装更新。安装包由内置公钥校验签名；安装器运行时应用会退出，完成后自动重新打开。`manual` 为 false 时（启动检查）没有更新或出错都不打扰。 */
export async function checkForUpdates(manual: boolean) {
  if (busy) return;
  busy = true;
  // 启动时的自动检查失败不打扰；用户确认安装之后的失败一律提示。
  let confirmed = false;
  try {
    const proxy = await invoke<string | null>("update_proxy").catch(() => null);
    const update = await check({ timeout: 30000, ...(proxy ? { proxy } : {}) });
    if (!update) { if (manual) toast(t("已是最新版本。")); return; }
    const notes = update.body?.trim() ? `\n\n${update.body.trim()}` : "";
    if (!await ask(t("发现新版本 {0}", update.version), t("当前版本 {0}。下载并校验签名后会关闭 Farport 进行安装，正在运行的终端会断开。", update.currentVersion) + notes, t("下载并安装"))) return;
    confirmed = true;
    let total = 0, done = 0;
    const progress = progressToast();
    progress.set(t("正在下载更新… {0}%", 0));
    try {
      await update.downloadAndInstall((event) => {
        if (event.event === "Started") total = event.data.contentLength ?? 0;
        if (event.event === "Progress") { done += event.data.chunkLength; progress.set(t("正在下载更新… {0}%", total > 0 ? Math.floor((done / total) * 100) : 0)); }
        if (event.event === "Finished") progress.set(t("下载完成，正在校验并安装…"));
      });
    } finally { progress.close(); }
    await relaunch();
  } catch (error) {
    if (manual || confirmed) toast(t("检查或安装更新失败：{0}", failure(error)), "error");
  } finally { busy = false; }
}
