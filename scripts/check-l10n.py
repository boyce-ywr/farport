#!/usr/bin/env python3
"""核对 Swift 源码里 L10n.text("…") 的中文词条在 en.json 里都有英文。

插值 \\(表达式) 按 LocalizedMessage 的规则换成 {0}、{1}…；只看字面量参数，变量参数跳过。
用法：python3 scripts/check-l10n.py [目录或文件…]，默认扫 Sources/WorkbenchApp、Sources/RemoteDesktop、
Sources/OpenSSHBackend、Sources/WorkbenchCore，另核对 rdp-core 失败提示模板。有缺失时退出码 1。
"""
import json
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
CJK = re.compile(r"[\u3400-\u9fff\uff00-\uffef\u3000-\u303f]")


def literal_at(source: str, start: int):
    """从 start 处的双引号开始读一个 Swift 字符串字面量，返回（键，结束位置）；不是普通字面量时返回 None。"""
    if source.startswith('"""', start) or source[start] != '"':
        return None
    key, index, count = [], start + 1, 0
    while index < len(source):
        char = source[index]
        if char == '"':
            return "".join(key), index + 1
        if char == "\n":
            return None
        if char == "\\":
            following = source[index + 1]
            if following == "(":
                depth, index = 1, index + 2
                while index < len(source) and depth:
                    if source[index] == "(":
                        depth += 1
                    elif source[index] == ")":
                        depth -= 1
                    elif source[index] == '"':
                        nested = literal_at(source, index)
                        if nested is None:
                            return None
                        index = nested[1] - 1
                    index += 1
                key.append("{%d}" % count)
                count += 1
                continue
            key.append({"n": "\n", "t": "\t", '"': '"', "\\": "\\"}.get(following, following))
            index += 2
            continue
        key.append(char)
        index += 1
    return None


def keys(path: pathlib.Path):
    source = path.read_text(encoding="utf-8")
    for match in re.finditer(r"L10n\.(?:text|key)\(\s*", source):
        result = literal_at(source, match.end())
        if result:
            yield source.count("\n", 0, match.start()) + 1, result[0]


def main() -> int:
    translations = json.loads((ROOT / "Sources/WorkbenchCore/Resources/en.json").read_text(encoding="utf-8"))
    targets = [pathlib.Path(arg) for arg in sys.argv[1:]] or [ROOT / name for name in ("Sources/WorkbenchApp", "Sources/RemoteDesktop", "Sources/OpenSSHBackend", "Sources/WorkbenchCore")]
    files = sorted({file for target in targets for file in ([target] if target.is_file() else target.rglob("*.swift"))})
    missing, checked = [], 0
    for file in files:
        if file.name.endswith("Checks.swift"):
            continue
        for line, key in keys(file):
            if not CJK.search(key):
                continue
            checked += 1
            if key not in translations:
                missing.append(f"{file.relative_to(ROOT)}:{line}: {key}")
    # rdp-core 失败提示的词条模板，Mac 用 L10n.key(messageTemplate) 翻译。
    failure = (ROOT / "rdp-core/src/failure.rs").read_text(encoding="utf-8")
    templates = failure[failure.index("pub fn template"):failure.index("/// CredSSP")]
    for key in re.findall(r'"([^"]*[\u4e00-\u9fff][^"]*)"', templates):
        checked += 1
        if key not in translations:
            missing.append(f"rdp-core/src/failure.rs: {key}")
    for item in missing:
        print("缺英文：" + item)
    print(f"{'FAIL' if missing else 'PASS'} · 检查 {checked} 处中文词条，缺 {len(missing)} 处")
    return 1 if missing else 0


if __name__ == "__main__":
    sys.exit(main())
