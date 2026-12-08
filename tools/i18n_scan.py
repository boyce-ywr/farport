#!/usr/bin/env python3
"""国际化辅助：扫描 Kotlin 源码里含中文的字符串字面量。

    tools/i18n_scan.py list            # 列出 main 源码里所有含中文的字面量（文件:行 + 原文）
    tools/i18n_scan.py check           # 有任何一处就返回非 0（CI / 交付前自查用）

只看字符串字面量：注释、KDoc 里的中文不算；三引号的原始字符串也算。
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
CJK = re.compile(r"[㐀-鿿　-〿＀-￯]")
MODULES = ["app", "core", "feature"]


def literals(src: str):
    """产出 (起始偏移, 结束偏移, 是否原始字符串)；模板 `${…}` 里嵌套的字面量会被单独产出。"""
    out = []
    n = len(src)

    def scan_code(i: int, stop_at_brace: bool) -> int:
        depth = 0
        while i < n:
            c = src[i]
            if src.startswith("//", i):
                j = src.find("\n", i)
                i = n if j < 0 else j
            elif src.startswith("/*", i):
                d, i = 1, i + 2
                while i < n and d:
                    if src.startswith("/*", i):
                        d, i = d + 1, i + 2
                    elif src.startswith("*/", i):
                        d, i = d - 1, i + 2
                    else:
                        i += 1
            elif src.startswith('"""', i):
                i = scan_string(i, True)
            elif c == '"':
                i = scan_string(i, False)
            elif c == "'":
                i += 2 if src[i + 1] != "\\" else 3
                while i < n and src[i] != "'":
                    i += 1
                i += 1
            elif c == "{":
                depth += 1
                i += 1
            elif c == "}":
                if stop_at_brace and depth == 0:
                    return i + 1
                depth -= 1
                i += 1
            else:
                i += 1
        return i

    def scan_string(i: int, raw: bool) -> int:
        start = i
        i += 3 if raw else 1
        while i < n:
            if raw and src.startswith('"""', i):
                i += 3
                while i < n and src[i] == '"':
                    i += 1
                break
            if not raw and src[i] == "\\":
                i += 2
                continue
            if not raw and src[i] == '"':
                i += 1
                break
            if src.startswith("${", i):
                i = scan_code(i + 2, True)
                continue
            i += 1
        out.append((start, i, raw))
        return i

    scan_code(0, False)
    return out


def main_sources():
    for m in MODULES:
        for p in sorted((ROOT / m).rglob("src/main/**/*.kt")):
            yield p


def find_all():
    for p in main_sources():
        src = p.read_text(encoding="utf-8")
        for a, b, raw in literals(src):
            text = src[a:b]
            # 模板里嵌套的字面量各自单独报；外层只看它自己的文字部分
            own = re.sub(r"\$\{.*?\}", "", text, flags=re.S) if "${" in text else text
            if CJK.search(own) or (CJK.search(text) and "${" not in text):
                yield p, src.count("\n", 0, a) + 1, text, src, a, b


def main():
    cmd = sys.argv[1] if len(sys.argv) > 1 else "list"
    hits = list(find_all())
    if cmd == "check":
        for p, line, text, *_ in hits:
            print(f"{p.relative_to(ROOT)}:{line}: {text}")
        print(f"{len(hits)} 处硬编码中文" if hits else "OK：main 源码里没有硬编码中文字面量")
        return 1 if hits else 0
    for p, line, text, src, a, b in hits:
        ls = src.rfind("\n", 0, a) + 1
        le = src.find("\n", b)
        ctx = src[ls:le if le >= 0 else len(src)].strip()
        print(f"{p.relative_to(ROOT)}:{line}\t{text}\t⟪{ctx}⟫")
    print(f"# {len(hits)}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
