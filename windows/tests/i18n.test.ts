// 中英文词条完整性：界面里每个 t("中文") 都要有英文；远程桌面后端直接交给界面显示的固定中文提示也要有。
// 词条以中文原文为键（见 src/i18n.ts），缺了就会在英文界面里露出中文。
import assert from "node:assert/strict";
import { readdirSync, readFileSync } from "node:fs";
import { test } from "node:test";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const english: Record<string, string> = { ...JSON.parse(read("../../Sources/WorkbenchCore/Resources/en.json")), ...JSON.parse(read("../src/en.json")) };
const chinese = /[\u4e00-\u9fff]/;

test("界面里 t() 用到的中文词条都有英文", () => {
  const missing: string[] = [];
  for (const file of readdirSync(new URL("../src/", import.meta.url)).filter((name) => name.endsWith(".ts"))) {
    const text = read(`../src/${file}`);
    for (const match of text.matchAll(/\bt\(\s*"((?:[^"\\]|\\.)*)"/g)) {
      const key = JSON.parse(`"${match[1]}"`) as string;
      if (chinese.test(key) && !(key in english)) missing.push(`${file}: ${key}`);
    }
  }
  assert.deepEqual(missing, []);
});

test("远程桌面后端的固定中文提示都有英文", () => {
  const missing: string[] = [];
  for (const file of ["../src-tauri/src/rdp.rs", "../src-tauri/src/rdp/keyboard.rs"]) {
    // 测试模块里的中文是断言说明，不给用户看。
    const code = read(file).split("#[cfg(test)]")[0];
    for (const line of code.split("\n")) {
      if (line.trim().startsWith("//")) continue;
      for (const match of line.matchAll(/"((?:[^"\\]|\\.)*)"/g)) {
        const text = match[1];
        // 带格式参数的（`{e}`）拼着原始错误，整句匹配不上词条，界面按原文显示。
        if (chinese.test(text) && !text.includes("{") && !(text in english)) missing.push(`${file}: ${text}`);
      }
    }
  }
  assert.deepEqual(missing, []);
});

test("英文词条里没有中文，占位符个数与中文一致", () => {
  const extra: Record<string, string> = JSON.parse(read("../src/en.json"));
  for (const [key, value] of Object.entries(extra)) {
    assert.ok(!chinese.test(value), `英文词条里有中文：${key} → ${value}`);
    const holes = (text: string) => (text.match(/\{\d+\}/g) ?? []).sort().join();
    assert.equal(holes(value), holes(key), `占位符不一致：${key}`);
  }
});
