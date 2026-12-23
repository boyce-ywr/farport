// 更新检查与下载走哪条路：本机 7897 端口有代理时先经代理，失败了再直连一次。
// 不引用 Tauri，`npm test` 直接在 Node 里跑它的测试。

/** 经代理和直连都失败了。两边的原因都留着，提示里一起说。 */
export class RouteError extends Error {
  readonly proxy: string;
  readonly viaProxy: unknown;
  readonly direct: unknown;
  constructor(proxy: string, viaProxy: unknown, direct: unknown) {
    super(`via proxy ${proxy}: ${reason(viaProxy)}; direct: ${reason(direct)}`);
    this.proxy = proxy; this.viaProxy = viaProxy; this.direct = direct;
  }
}

/** 错误对象或后端交来的字符串，取出给人看的那句。 */
export function reason(error: unknown): string { return String(error instanceof Error ? error.message : error); }

/**
 * 有代理时先经代理跑 `run`；失败了不带代理再跑一次。本机代理端口开着、代理本身却坏了（握手失败、上游不通）时，
 * 不至于一直升级失败。代理能用时照旧只走代理。没有代理时只直连，出错原样抛出。
 * 返回结果和实际走的代理（直连时为 null）。
 */
export async function proxyThenDirect<T>(proxy: string | null, run: (proxy: string | null) => Promise<T>): Promise<{ value: T; proxy: string | null }> {
  if (proxy === null) return { value: await run(null), proxy: null };
  let viaProxy: unknown;
  try { return { value: await run(proxy), proxy }; } catch (error) { viaProxy = error; }
  try { return { value: await run(null), proxy: null }; } catch (direct) { throw new RouteError(proxy, viaProxy, direct); }
}
