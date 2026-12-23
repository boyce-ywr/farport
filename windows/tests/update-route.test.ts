// 升级检查的代理回退：代理端口开着但代理坏了时，要再直连一次；代理能用时只走代理。
import assert from "node:assert/strict";
import { test } from "node:test";
import { proxyThenDirect, RouteError } from "../src/update-route.ts";

const PROXY = "http://127.0.0.1:7897";

test("代理能用：只走代理，不再直连", async () => {
  const calls: (string | null)[] = [];
  const result = await proxyThenDirect(PROXY, async (via) => { calls.push(via); return "manifest"; });
  assert.deepEqual(result, { value: "manifest", proxy: PROXY });
  assert.deepEqual(calls, [PROXY]);
});

test("代理端口开着但握手失败：回退直连，结果标为直连", async () => {
  // 2026-12-23 sh-win 实测：7897 能连上，经它请求 latest.json 报 error sending request，直连可用。
  const calls: (string | null)[] = [];
  const result = await proxyThenDirect(PROXY, async (via) => {
    calls.push(via);
    if (via !== null) throw "error sending request for url (https://github.com/boyce-ywr/farport/releases/download/windows-latest/latest.json)";
    return "manifest";
  });
  assert.deepEqual(result, { value: "manifest", proxy: null });
  assert.deepEqual(calls, [PROXY, null]);
});

test("代理和直连都失败：两边的原因都留着", async () => {
  const failure = await proxyThenDirect(PROXY, async (via) => { throw new Error(via === null ? "直连超时" : "代理握手失败"); }).catch((error: unknown) => error);
  assert.ok(failure instanceof RouteError);
  assert.equal(failure.proxy, PROXY);
  assert.equal((failure.viaProxy as Error).message, "代理握手失败");
  assert.equal((failure.direct as Error).message, "直连超时");
  assert.match(failure.message, /代理握手失败.*直连超时/);
});

test("没有代理：只直连，出错原样抛出", async () => {
  const calls: (string | null)[] = [];
  const result = await proxyThenDirect(null, async (via) => { calls.push(via); return 1; });
  assert.deepEqual(result, { value: 1, proxy: null });
  assert.deepEqual(calls, [null]);
  const original = new Error("无法连接 GitHub");
  await assert.rejects(proxyThenDirect(null, async () => { throw original; }), (error) => error === original);
});
