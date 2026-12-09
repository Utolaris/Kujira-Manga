#!/usr/bin/env python3
"""按「细分口径」统计模块耦合，定位跨层 import / FQN 引用与模块依赖环。

口径（与 ARCHITECTURE.md「耦合现状」一致）：
  模块 = 一二级包目录，下列二级包单列，其余二级目录并入一级包：
    ui/screens  ui/viewModel  ui/components  ui/navigation  ui/glass  ui/theme
    ui/pagingSource  ui/interaction  ui/models
    cache/migration
    database/model  database/dao  database/converter
    retrofit/model  retrofit/service  retrofit/converter  retrofit/interceptor
    download/{coordinator,molecule,atom,export,model}
    reader/{atom,molecule,coordinator}
    favorites/{data,model,sync,usecase,presentation}
    core/{model,network}  data/comic  repository/impl
  Ce = 该模块通过 import 或非注释 FQN 引用到的模块数
  Ca = 依赖它的模块数
  I  = Ce / (Ce + Ca)

用法：
  python3 scripts/check-coupling.py                 # 全量耦合表 + 模块环摘要
  python3 scripts/check-coupling.py ui/screens      # 只看指定模块的出边/入边明细
  python3 scripts/check-coupling.py --strict-cycles # 若出现未登记模块环则返回非零退出码
"""
import os
import re
import sys
from collections import defaultdict

ROOT = os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    "..", "app", "src", "main", "java", "com", "par9uet", "jm",
)

SINGLE = {
    ("ui", "screens"), ("ui", "viewModel"), ("ui", "components"), ("ui", "navigation"),
    ("ui", "glass"), ("ui", "theme"), ("ui", "pagingSource"), ("ui", "composable"),
    ("ui", "interaction"), ("ui", "models"),
    ("cache", "migration"),
    ("database", "model"), ("database", "dao"), ("database", "converter"),
    ("retrofit", "model"), ("retrofit", "service"), ("retrofit", "converter"),
    ("retrofit", "interceptor"),
    ("download", "coordinator"), ("download", "molecule"), ("download", "atom"),
    ("download", "export"), ("download", "model"),
    ("reader", "atom"), ("reader", "molecule"), ("reader", "coordinator"),
    ("favorites", "data"), ("favorites", "model"), ("favorites", "sync"),
    ("favorites", "usecase"), ("favorites", "presentation"),
    ("core", "model"), ("core", "network"), ("data", "comic"), ("repository", "impl"),
}

# 已在 ARCHITECTURE.md 中明确说明并登记的同层/子包内部强连通分量及允许的组内依赖边（禁止新增其他环或组内新边）
KNOWN_DOCUMENTED_CYCLES = {
    frozenset({"reader", "reader/atom", "reader/coordinator", "reader/molecule"}): frozenset({
        ("reader", "reader/atom"),
        ("reader", "reader/coordinator"),
        ("reader", "reader/molecule"),
        ("reader/atom", "reader"),
        ("reader/coordinator", "reader"),
        ("reader/molecule", "reader"),
        ("reader/molecule", "reader/atom"),
    }),
    frozenset({"retrofit", "retrofit/converter", "retrofit/interceptor"}): frozenset({
        ("retrofit", "retrofit/converter"),
        ("retrofit", "retrofit/interceptor"),
        ("retrofit/converter", "retrofit"),
        ("retrofit/interceptor", "retrofit"),
    }),
    frozenset({"ui/components", "ui/glass", "ui/interaction", "ui/navigation", "ui/theme"}): frozenset({
        ("ui/components", "ui/glass"),
        ("ui/components", "ui/interaction"),
        ("ui/components", "ui/navigation"),
        ("ui/components", "ui/theme"),
        ("ui/glass", "ui/components"),
        ("ui/glass", "ui/interaction"),
        ("ui/glass", "ui/navigation"),
        ("ui/glass", "ui/theme"),
        ("ui/interaction", "ui/glass"),
        ("ui/interaction", "ui/navigation"),
        ("ui/navigation", "ui/interaction"),
        ("ui/theme", "ui/glass"),
        ("ui/theme", "ui/interaction"),
    }),
}

IMPORT_RE = re.compile(r"^\s*import\s+(com\.par9uet\.jm\.[A-Za-z0-9_.]+)\s*$")
FQN_RE = re.compile(r"\bcom\.par9uet\.jm\.([A-Za-z0-9_.]+)")


def strip_kotlin_comments_and_strings(text: str) -> str:
    """剔除 Kotlin 注释（含行尾与嵌套块注释）及字符串/字符字面量内容，保留插值表达式 ${...} 与换行符。"""
    out = []
    n = len(text)

    def blank(ch: str) -> str:
        return "\n" if ch == "\n" else " "

    def scan_code(i: int, stop_on_brace: bool = False) -> int:
        brace_depth = 0
        while i < n:
            ch = text[i]
            nxt = text[i + 1] if i + 1 < n else ""
            if ch == "/" and nxt == "/":
                while i < n and text[i] != "\n":
                    out.append(" ")
                    i += 1
            elif ch == "/" and nxt == "*":
                depth = 1
                out.extend((" ", " "))
                i += 2
                while i < n and depth > 0:
                    if text[i] == "/" and i + 1 < n and text[i + 1] == "*":
                        depth += 1
                        out.extend((" ", " "))
                        i += 2
                    elif text[i] == "*" and i + 1 < n and text[i + 1] == "/":
                        depth -= 1
                        out.extend((" ", " "))
                        i += 2
                    else:
                        out.append(blank(text[i]))
                        i += 1
            elif text.startswith('"""', i):
                i = scan_raw_string(i)
            elif ch == '"':
                i = scan_quoted_string(i)
            elif ch == "'":
                i = scan_char_literal(i)
            elif stop_on_brace and ch == "{":
                brace_depth += 1
                out.append(ch)
                i += 1
            elif stop_on_brace and ch == "}":
                if brace_depth == 0:
                    out.append(" ")
                    return i + 1
                brace_depth -= 1
                out.append(ch)
                i += 1
            else:
                out.append(ch)
                i += 1
        return i

    def scan_raw_string(i: int) -> int:
        out.extend((" ", " ", " "))
        i += 3
        while i < n:
            if text.startswith('"""', i):
                # Kotlin raw string closes on the first """ unless immediately followed by extra quotes.
                while i < n and text[i] == '"':
                    out.append(" ")
                    i += 1
                return i
            if text[i] == "$" and i + 1 < n and text[i + 1] == "{":
                out.extend((" ", " "))
                i = scan_code(i + 2, stop_on_brace=True)
            else:
                out.append(blank(text[i]))
                i += 1
        return i

    def scan_quoted_string(i: int) -> int:
        out.append(" ")
        i += 1
        while i < n:
            ch = text[i]
            if ch == "\\" and i + 1 < n:
                out.extend((" ", blank(text[i + 1])))
                i += 2
            elif ch == '"':
                out.append(" ")
                return i + 1
            elif ch == "$" and i + 1 < n and text[i + 1] == "{":
                out.extend((" ", " "))
                i = scan_code(i + 2, stop_on_brace=True)
            else:
                out.append(blank(ch))
                i += 1
        return i

    def scan_char_literal(i: int) -> int:
        out.append(" ")
        i += 1
        while i < n:
            ch = text[i]
            if ch == "\\" and i + 1 < n:
                out.extend((" ", blank(text[i + 1])))
                i += 2
            elif ch == "'":
                out.append(" ")
                return i + 1
            else:
                out.append(blank(ch))
                i += 1
        return i

    scan_code(0)
    return "".join(out)


def module_of(parts):
    if not parts:
        return "(root)"
    if len(parts) >= 2 and (parts[0], parts[1]) in SINGLE:
        return f"{parts[0]}/{parts[1]}"
    return parts[0]


def scan(root=ROOT):
    imports = defaultdict(lambda: defaultdict(int))
    files = defaultdict(int)
    lines = defaultdict(int)
    for dirpath, _, filenames in os.walk(root):
        for fn in filenames:
            if not fn.endswith(".kt"):
                continue
            path = os.path.join(dirpath, fn)
            rel = os.path.relpath(path, root)
            src = module_of(rel.split(os.sep))
            files[src] += 1
            with open(path, encoding="utf-8", errors="replace") as f:
                raw = f.read()
            cleaned = strip_kotlin_comments_and_strings(raw)
            for line in cleaned.splitlines():
                lines[src] += 1
                stripped = line.strip()
                if not stripped or stripped.startswith("package "):
                    continue
                m = IMPORT_RE.match(line)
                if m:
                    fqn = m.group(1).split(".")
                    dst = module_of(fqn[3:]) if len(fqn) > 3 else None
                    if dst and dst != src:
                        imports[src][dst] += 1
                    continue
                for fm in FQN_RE.finditer(line):
                    parts = fm.group(1).split(".")
                    dst = module_of(parts) if parts else None
                    if dst and dst != src:
                        imports[src][dst] += 1
    dependents = defaultdict(set)
    for src, dsts in imports.items():
        for dst in dsts:
            dependents[dst].add(src)
    return imports, dependents, files, lines


def find_cycles(imports, all_modules):
    index = 0
    stack = []
    on_stack = set()
    indices = {}
    lowlink = {}
    cycles = []

    def strongconnect(v):
        nonlocal index
        indices[v] = lowlink[v] = index
        index += 1
        stack.append(v)
        on_stack.add(v)
        for w in sorted(imports.get(v, ())):
            if w not in all_modules:
                continue
            if w not in indices:
                strongconnect(w)
                lowlink[v] = min(lowlink[v], lowlink[w])
            elif w in on_stack:
                lowlink[v] = min(lowlink[v], indices[w])
        if lowlink[v] == indices[v]:
            comp = []
            while True:
                w = stack.pop()
                on_stack.remove(w)
                comp.append(w)
                if w == v:
                    break
            if len(comp) > 1:
                cycles.append(sorted(comp))

    for mod in sorted(all_modules):
        if mod not in indices:
            strongconnect(mod)
    return cycles


def check_strict_cycles(imports, cycles, known_cycles=KNOWN_DOCUMENTED_CYCLES):
    unexpected_sccs = []
    unexpected_edges = []
    for comp in cycles:
        group = frozenset(comp)
        if group not in known_cycles:
            unexpected_sccs.append(comp)
            continue
        allowed_edges = known_cycles[group]
        for src in sorted(group):
            for dst in sorted(imports.get(src, ())):
                if dst in group and (src, dst) not in allowed_edges:
                    unexpected_edges.append((src, dst))
    return unexpected_sccs, unexpected_edges


def main():
    imports, dependents, files, lines = scan()
    args = sys.argv[1:]
    strict_cycles = "--strict-cycles" in args
    positional = [a for a in args if not a.startswith("-")]
    target = positional[0] if positional else None

    if target:
        print(f"[{target}]  files={files.get(target, 0)} lines={lines.get(target, 0)}"
              f" Ce={len(imports.get(target, {}))}")
        for dst, cnt in sorted(imports.get(target, {}).items(), key=lambda kv: -kv[1]):
            print(f"    -> {dst:<24} {cnt:>4}")
        srcs = sorted(dependents.get(target, ()))
        print(f"    Ca={len(srcs)}: {srcs}")
        return

    cycles = find_cycles(imports, set(lines))
    unexpected_sccs, unexpected_edges = check_strict_cycles(imports, cycles)
    if strict_cycles:
        if unexpected_sccs or unexpected_edges:
            if unexpected_sccs:
                print("发现未登记的模块循环依赖：")
                for c in unexpected_sccs:
                    print("  -", " <-> ".join(c))
            if unexpected_edges:
                print("发现已登记模块环内新增未登记依赖边：")
                for src, dst in unexpected_edges:
                    print(f"  - {src} -> {dst}")
            sys.exit(1)
        print(
            f"模块环检查通过（已登记强连通分量 {len(cycles)} 个，"
            f"新增强连通分量 0 个，组内新增依赖边 0 条）"
        )
        return

    rows = []
    for mod in sorted(set(lines)):
        ce = len(imports.get(mod, {}))
        ca = len(dependents.get(mod, ()))
        rows.append((mod, files[mod], lines[mod], ce, ca,
                     ce / (ce + ca) if ce + ca else 0.0))
    print(f"{'module':<24}{'files':>6}{'lines':>8}{'Ce':>5}{'Ca':>5}{'I':>7}")
    print("-" * 55)
    for mod, f, l, ce, ca, i in sorted(rows, key=lambda r: -r[5]):
        print(f"{mod:<24}{f:>6}{l:>8}{ce:>5}{ca:>5}{i:>7.2f}")
    total_files = sum(files.values())
    total_lines = sum(lines.values())
    print(f"\n合计 {total_files} 个 Kotlin 文件 / {total_lines} 行")
    if cycles:
        print(f"强连通模块环 ({len(cycles)}):")
        unexpected_edge_set = set(unexpected_edges)
        for c in cycles:
            group = frozenset(c)
            if group not in KNOWN_DOCUMENTED_CYCLES:
                tag = " [未登记!]"
            elif any(s in group and d in group for s, d in unexpected_edge_set):
                tag = " [组内有新增未登记边!]"
            else:
                tag = " [已登记]"
            print("  -", " <-> ".join(c) + tag)


if __name__ == "__main__":
    main()
