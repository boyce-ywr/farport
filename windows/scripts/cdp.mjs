// 验收用：通过 WebView2 调试端口驱动 Farport 窗口，避开系统输入法和桌面焦点的干扰。
// 用法：node cdp.mjs 步骤.json
// 步骤：{"type":"文本"} {"key":"Enter"} {"ctrl":"b"} {"chord":"ctrl+shift+d"} {"wait":毫秒} {"eval":"JS 表达式"} {"shot":"输出.png"} {"text":true}（打印终端可见文字）
import { readFileSync, writeFileSync } from "node:fs";

const port = process.env.FARPORT_CDP_PORT ?? "9222";
const steps = JSON.parse(readFileSync(process.argv[2], "utf8"));
const targets = await (await fetch(`http://127.0.0.1:${port}/json`)).json();
const page = targets.find((target) => target.type === "page");
if (!page) throw new Error("没有找到 Farport 页面");

const socket = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((resolve, reject) => { socket.onopen = resolve; socket.onerror = reject; });
let nextId = 0;
const pending = new Map();
socket.onmessage = (event) => {
  const message = JSON.parse(event.data);
  const waiter = pending.get(message.id);
  if (!waiter) return;
  pending.delete(message.id);
  if (message.error) waiter.reject(new Error(message.error.message)); else waiter.resolve(message.result);
};
const send = (method, params = {}) => new Promise((resolve, reject) => {
  const id = ++nextId;
  pending.set(id, { resolve, reject });
  socket.send(JSON.stringify({ id, method, params }));
});
const evaluate = async (expression) => {
  const { result, exceptionDetails } = await send("Runtime.evaluate", { expression, awaitPromise: true, returnByValue: true });
  if (exceptionDetails) throw new Error(exceptionDetails.exception?.description ?? exceptionDetails.text);
  return result.value;
};
const keys = { Enter: [13, "\r"], Escape: [27, ""], Tab: [9, "\t"], Backspace: [8, ""] };

for (const step of steps) {
  if (step.type !== undefined) await send("Input.insertText", { text: step.type });
  else if (step.key !== undefined) {
    const [code, text] = keys[step.key];
    const base = { key: step.key, code: step.key, windowsVirtualKeyCode: code };
    await send("Input.dispatchKeyEvent", { ...base, type: text ? "keyDown" : "rawKeyDown", text });
    await send("Input.dispatchKeyEvent", { ...base, type: "keyUp" });
  } else if (step.chord !== undefined) {
    // 例如 "ctrl+shift+d"、"ctrl+Tab"
    const parts = step.chord.split("+"), name = parts.pop();
    const modifiers = (parts.includes("alt") ? 1 : 0) | (parts.includes("ctrl") ? 2 : 0) | (parts.includes("shift") ? 8 : 0);
    const code = keys[name]?.[0] ?? name.toUpperCase().charCodeAt(0);
    const base = { key: name, code: keys[name] ? name : `Key${name.toUpperCase()}`, windowsVirtualKeyCode: code, modifiers };
    await send("Input.dispatchKeyEvent", { ...base, type: "rawKeyDown" });
    await send("Input.dispatchKeyEvent", { ...base, type: "keyUp" });
  } else if (step.ctrl !== undefined) {
    const base = { key: step.ctrl, code: `Key${step.ctrl.toUpperCase()}`, windowsVirtualKeyCode: step.ctrl.toUpperCase().charCodeAt(0), modifiers: 2 };
    await send("Input.dispatchKeyEvent", { ...base, type: "rawKeyDown" });
    await send("Input.dispatchKeyEvent", { ...base, type: "keyUp" });
  } else if (step.wait !== undefined) await new Promise((resolve) => setTimeout(resolve, step.wait));
  else if (step.eval !== undefined) console.log(JSON.stringify(await evaluate(step.eval)));
  else if (step.shot !== undefined) writeFileSync(step.shot, Buffer.from((await send("Page.captureScreenshot", { format: "png" })).data, "base64"));
  else if (step.text) console.log(await evaluate(`[...document.querySelectorAll(".xterm-rows > div")].map((row) => row.textContent.trimEnd()).join("\\n").trimEnd()`));
}
socket.close();
