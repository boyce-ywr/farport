// 词条以中文原文为键。与 Mac 版相同的词条直接复用其 en.json，Windows 独有的放在本目录 en.json。
import shared from "../../Sources/WorkbenchCore/Resources/en.json";
import extra from "./en.json";

const english: Record<string, string> = { ...(shared as Record<string, string>), ...(extra as Record<string, string>) };
export type Language = "zh" | "en";

export function language(): Language {
  const saved = localStorage.getItem("farport.language");
  if (saved === "zh" || saved === "en") return saved;
  return navigator.language.toLowerCase().startsWith("zh") ? "zh" : "en";
}
export function setLanguage(value: Language) { localStorage.setItem("farport.language", value); }

/** `{0}`、`{1}` 为参数占位符。 */
export function t(key: string, ...args: (string | number)[]): string {
  const text = language() === "zh" ? key : english[key] ?? key;
  return text.replace(/\{(\d+)\}/g, (_, index) => String(args[Number(index)] ?? ""));
}
/** 后端返回的中文错误：有完全匹配的词条时翻译，否则原样显示。 */
export function failure(error: unknown): string { return t(String(error instanceof Error ? error.message : error)); }
