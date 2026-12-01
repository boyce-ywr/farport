/** 只读语法高亮：按扩展名选一组注释、字符串和关键字规则，逐个记号上色。不解析语法，够用即可。 */
const escape = (text: string) => text.replace(/[&<>]/g, (char) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;" })[char]!);
const words = (list: string) => new Set(list.split(" "));
const cLike = words("abstract as async await break case catch class const continue default defer do else enum export extends extern final finally fn for func function go if implements import in instanceof interface let match mod mut namespace new package private protected pub public return static struct super switch this throw throws try type typeof union unsafe use var void volatile while yield impl trait where self Self nil null true false undefined None int long short char float double bool boolean string String");
const hash = words("and as assert async await break case class continue def del do done elif else esac except export fi finally for from function global if import in is lambda local nonlocal not or pass raise return then try until while with yield True False None true false null nil end begin module require unless");
const sql = words("select from where insert into values update set delete create table index view drop alter add column primary key foreign references join left right inner outer on group by order having limit offset union all distinct as and or not null is in like between case when then else end begin commit rollback");
interface Rules { line: string[]; block: [string, string][]; quotes: string; keywords: Set<string>; caseless?: boolean }
const families: Record<string, Rules> = {
  c: { line: ["//"], block: [["/*", "*/"]], quotes: "\"'`", keywords: cLike },
  hash: { line: ["#"], block: [], quotes: "\"'", keywords: hash },
  sql: { line: ["--"], block: [["/*", "*/"]], quotes: "'\"", keywords: sql, caseless: true },
  markup: { line: [], block: [["<!--", "-->"]], quotes: "\"'", keywords: new Set() },
};
const byExtension: Record<string, string> = {};
for (const name of "js mjs cjs ts tsx jsx java go rs c h cc cpp hpp cs swift kt kts scala json jsonc css scss php dart m mm".split(" ")) byExtension[name] = "c";
for (const name of "py sh bash zsh fish yaml yml toml rb pl conf ini cfg env dockerfile makefile mk tf r properties".split(" ")) byExtension[name] = "hash";
byExtension.sql = "sql";
for (const name of "xml html htm svg plist xhtml vue".split(" ")) byExtension[name] = "markup";

/** 返回带 <span> 的 HTML；不认识的扩展名返回 null（按纯文本显示）。 */
export function highlight(text: string, name: string): string | null {
  const lower = name.toLowerCase(), extension = lower.includes(".") ? lower.split(".").pop()! : lower;
  const rules = families[byExtension[extension] ?? ""];
  if (!rules || text.length > 600_000) return null;
  let output = "", index = 0;
  const span = (kind: string, value: string) => `<span class="hl-${kind}">${escape(value)}</span>`;
  while (index < text.length) {
    const rest = text.startsWith.bind(text);
    const line = rules.line.find((mark) => rest(mark, index));
    if (line) { let end = text.indexOf("\n", index); if (end < 0) end = text.length; output += span("comment", text.slice(index, end)); index = end; continue; }
    const block = rules.block.find(([open]) => rest(open, index));
    if (block) { let end = text.indexOf(block[1], index + block[0].length); end = end < 0 ? text.length : end + block[1].length; output += span("comment", text.slice(index, end)); index = end; continue; }
    const char = text[index];
    if (rules.quotes.includes(char)) {
      let end = index + 1;
      while (end < text.length && text[end] !== char && (char === "`" || text[end] !== "\n")) end += text[end] === "\\" ? 2 : 1;
      end = Math.min(text.length, end + 1);
      output += span("string", text.slice(index, end)); index = end; continue;
    }
    if (/[0-9]/.test(char) && !/[A-Za-z_$]/.test(text[index - 1] ?? "")) { const match = /^[0-9][0-9a-fA-FxX_.]*/.exec(text.slice(index, index + 40))!; output += span("number", match[0]); index += match[0].length; continue; }
    if (/[A-Za-z_$]/.test(char)) {
      const match = /^[A-Za-z_$][A-Za-z0-9_$]*/.exec(text.slice(index, index + 80))!;
      const word = match[0];
      output += rules.keywords.has(rules.caseless ? word.toLowerCase() : word) ? span("keyword", word) : escape(word);
      index += word.length; continue;
    }
    if (rules === families.markup && char === "<") { const match = /^<\/?[A-Za-z][\w:.-]*/.exec(text.slice(index, index + 80)); if (match) { output += span("keyword", match[0]); index += match[0].length; continue; } }
    output += escape(char); index += 1;
  }
  return output;
}
