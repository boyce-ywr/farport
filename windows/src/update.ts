import { invoke } from "@tauri-apps/api/core";
import { relaunch } from "@tauri-apps/plugin-process";
import { check, type Update } from "@tauri-apps/plugin-updater";
import { failure, t } from "./i18n";
import { ask, progressToast, toast } from "./ui";
import { proxyThenDirect, RouteError } from "./update-route";

let busy = false;

/** 检查并安装更新。安装包由内置公钥校验签名；安装器运行时应用会退出，完成后自动重新打开。`manual` 为 false 时（启动检查）没有更新或出错都不打扰。 */
export async function checkForUpdates(manual: boolean) {
  if (busy) return;
  busy = true;
  // 启动时的自动检查失败不打扰；用户确认安装之后的失败一律提示。
  let confirmed = false;
  try {
    // 本机 7897 有代理在听就先经它；代理坏了（端口开着但握手或请求失败）再直连一次。
    const proxy = await invoke<string | null>("update_proxy").catch(() => null);
    const checkVia = (via: string | null) => check({ timeout: 30000, ...(via ? { proxy: via } : {}) });
    const found = await proxyThenDirect(proxy, checkVia);
    const update = found.value;
    if (!update) { if (manual) toast(t("已是最新版本。")); return; }
    const notes = update.body?.trim() ? `\n\n${update.body.trim()}` : "";
    if (!await ask(t("发现新版本 {0}", update.version), t("当前版本 {0}。下载并校验签名后会关闭 Farport 进行安装，正在运行的终端会断开。", update.currentVersion) + notes, t("下载并安装"))) return;
    confirmed = true;
    const progress = progressToast();
    const install = async (target: Update) => {
      let total = 0, done = 0;
      progress.set(t("正在下载更新… {0}%", 0));
      await target.downloadAndInstall((event) => {
        if (event.event === "Started") total = event.data.contentLength ?? 0;
        if (event.event === "Progress") { done += event.data.chunkLength; progress.set(t("正在下载更新… {0}%", total > 0 ? Math.floor((done / total) * 100) : 0)); }
        if (event.event === "Finished") progress.set(t("下载完成，正在校验并安装…"));
      });
    };
    try {
      // 经代理查到的更新下载失败：直连重新取一次清单再下载。直连查到的就只直连。
      await proxyThenDirect(found.proxy, async (via) => {
        if (via === found.proxy) return install(update);
        const direct = await checkVia(null);
        if (!direct) throw new Error(t("直连没有取到这次更新。"));
        return install(direct);
      });
    } finally { progress.close(); }
    await relaunch();
  } catch (error) {
    const text = error instanceof RouteError ? t("经本机代理 {0} 失败（{1}），直连也失败（{2}）。", error.proxy, failure(error.viaProxy), failure(error.direct)) : failure(error);
    if (manual || confirmed) toast(t("检查或安装更新失败：{0}", text), "error");
  } finally { busy = false; }
}
