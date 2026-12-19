#!/usr/bin/env python3
"""统计模块耦合，检查分层和依赖环。

模块按一级包与 SINGLE 中列出的二级包划分，根包入口合并为 (root)。
  Ce = 该模块通过 import 或非注释 FQN 引用到的模块数
  Ca = 依赖它的模块数
  I  = Ce / (Ce + Ca)

用法：
  python3 scripts/check-coupling.py                 # 全量耦合表 + 模块环摘要
  python3 scripts/check-coupling.py ui/screens      # 只看指定模块的出边/入边明细
  python3 scripts/check-coupling.py --strict-cycles --boundaries  # 循环与分层检查
  python3 scripts/check-coupling.py --dot [模块名]  # 全图或指定模块的直接上下游
"""
import argparse
from pathlib import Path
import re
import sys
from collections import defaultdict

ROOT = Path(__file__).resolve().parents[1] / "app/src/main/java/com/par9uet/jm"

SINGLE = {
    ("ui", "screens"), ("ui", "viewModel"), ("ui", "components"), ("ui", "navigation"),
    ("ui", "glass"), ("ui", "theme"), ("ui", "pagingSource"),
    ("ui", "interaction"), ("ui", "models"),
    ("cache", "migration"),
    ("database", "model"), ("database", "dao"), ("database", "converter"),
    ("retrofit", "model"), ("retrofit", "service"), ("retrofit", "converter"),
    ("retrofit", "interceptor"), ("retrofit", "protocol"),
    ("download", "coordinator"), ("download", "molecule"), ("download", "atom"),
    ("download", "export"), ("download", "model"),
    ("reader", "atom"), ("reader", "molecule"), ("reader", "coordinator"),
    ("favorites", "data"), ("favorites", "model"), ("favorites", "sync"),
    ("favorites", "usecase"), ("favorites", "presentation"),
    ("core", "model"), ("core", "network"), ("data", "comic"), ("repository", "impl"),
}

# 路径相对于主源码包，规则为 (来源路径, 禁止的包或符号, 允许的窄例外)。
# 应用内引用省略 com.par9uet.jm.，外部引用保留完整名称。末尾的点表示包前缀。
DOMAIN = (
    "session. storage. download. reader. favorites. notification. cache. backup. "
    "update. repository. startup. dinner."
)
PRESENTATION = "ui.interaction. ui.haptics. ui.components. ui.glass. ui.screens."
RULES = [
    ("repository/ComicRepository.kt repository/RemoteSettingRepository.kt", "retrofit.", ""),
    ("retrofit/model/RemoteSettingResponse.kt", "core.model.", ""),
    ("network", "repository. data. session. retrofit.", ""),
    ("retrofit", "data. session. network.", "network.applyAppHttpDefaults network.applyHttpLogging network.apiTraffic"),
    ("data", "reader. repository. session.", ""),
    ("session", "ui. data. repository.", "data.models."),
    ("core", DOMAIN + " ui. network.", ""),
    ("core/model", "android. androidx. org.koin. okhttp3. retrofit2. data. database.", ""),
    ("retrofit/protocol", "retrofit. ui. storage. okhttp3. retrofit2.", "retrofit.protocol."),
    ("utils", DOMAIN + " ui. data.", ""),
    ("image contentfilter launcher database", DOMAIN + " ui.", ""),
    ("coil", "androidx.compose. org.koin. ui. storage.LocalSettingManager network.DohManager", ""),
    ("backup", "ui. download.coordinator.", ""),
    ("update", "ui.", ""),
    ("cache/CacheFiles.kt", "ui. reader.", ""),
    ("cache/migration", "ui. worker. reader. download.", ""),
    ("reader/atom", "reader.molecule. reader.coordinator. ui. worker.", ""),
    ("reader/molecule", "reader.coordinator. ui. worker.", ""),
    ("download/export", "download.molecule.", ""),
    ("download/coordinator/DownloadManager.kt",
     "download.coordinator.DownloadComicCoordinator database. download.atom. java.io.", ""),
    ("download/molecule", "ui. worker. download.coordinator. reader. java.io. androidx.work.", ""),
    ("download/atom", "download.molecule. download.coordinator. reader. ui. worker. database.dao. database.AppDatabase", ""),
    ("worker/DownloadComicWorker.kt", "database. repository. reader. download.molecule. download.atom. coil. java.io.", ""),
    ("worker/CacheMigrationWorker.kt",
     "database. repository. reader. download. cache. coil. java.io. android.provider. MainActivity R",
     "cache.migration."),
    ("favorites", "ui.", "ui.models.ListPositionMemory ui.models.ListPositionKeyFavorites"),
    ("favorites/model", "database. favorites.sync. favorites.usecase. favorites.data.", ""),
    ("favorites/data", "repository. session. download.coordinator.", ""),
    ("favorites/presentation", "database.", ""),
    ("favorites/usecase", "favorites.sync. session.", ""),
    ("App.kt ui", "retrofit.model.", ""),
    ("ui", "database. favorites.data. repository.impl. network.Embedded*", ""),
    ("ui/screens", "cache. network. storage. download.export. download.coordinator. reader.coordinator. "
     "session.UserManager org.koin.compose.getKoin org.koin.androidx.compose.getKoin "
     "org.koin.compose.koinInject org.koin.androidx.compose.koinInject", ""),
    ("ui/components", DOMAIN + " database. network. ui.viewModel. ui.screens.", "dinner.model."),
    ("ui/glass", "ui.screens. ui.components.", ""),
    ("ui/models", DOMAIN + " network. ui.", "ui.models."),
    ("ui/interaction", "ui.", "ui.interaction. ui.models."),
    ("ui/pagingSource", "ui. storage. network. retrofit. androidx.compose. org.koin.", "ui.pagingSource."),
    ("ui/theme", "ui.glass. ui.components. ui.screens.", ""),
    ("ui/navigation", "ui.glass. ui.components. ui.screens.", ""),
    ("ui/viewModel favorites/presentation favorites/sync session", PRESENTATION, ""),
    ("ui/viewModel/ComicReadViewModel.kt", "java.io. java.util.zip. cache.", ""),
    ("ui/viewModel/CachePathViewModel.kt", "worker. androidx.work.", ""),
    ("ui/screens/ExtractCodeScreen.kt", "repository.", ""),
    ("ui/screens/CacheCleanupScreen.kt ui/screens/downloadScreen/DownloadComicDetailScreen.kt",
     "java.io. kotlinx.coroutines.", ""),
    ("ui/screens/CheckUpdateInfoCards.kt ui/screens/CheckUpdateScreen.kt ui/screens/BackupRestoreScreen.kt",
     "okhttp3. com.google.gson. java.io.File androidx.core.content.FileProvider backup.BackupManager "
     "update.AppUpdateDownloadManager", ""),
]

APP = "com.par9uet.jm."
REFERENCE = re.compile(
    r"\b(?:com|org|java|androidx|android|kotlinx|coil|okhttp3|retrofit2)"
    r"(?:\s*\.\s*\w+)+(?:\s*\.\s*\*)?"
)
PACKAGE = re.compile(r"^\s*package\s+([\w.]+)", re.MULTILINE)


def matches(reference, pattern):
    if pattern.endswith("."):
        return reference.startswith(pattern)
    if pattern.endswith("*") and not pattern.endswith(".*"):
        return reference.startswith(pattern[:-1])
    return reference == pattern or reference.startswith(pattern + ".")


def rules_for(path):
    yield ("store.",), ()
    for paths, forbidden, exceptions in RULES:
        if any(path == p or path.startswith(p + "/") for p in paths.split()):
            yield forbidden.split(), exceptions.split()


def forbidden_reference(reference, rules):
    name = reference[len(APP):] if reference.startswith(APP) else reference
    # A star import can bring a restricted symbol into scope, but must never inherit
    # a single-symbol exception. Kotlin stars cover only their immediate package.
    wildcard = "" if name == "*" else name[:-2] if name.endswith(".*") else None
    return any(
        any(matches(name, pattern) or
            (not pattern.endswith(".") and pattern.rpartition(".")[0] == wildcard)
            for pattern in forbidden)
        and not any(matches(name, pattern) for pattern in exceptions)
        for forbidden, exceptions in rules
    )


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


def scan(root=ROOT, violations=None):
    root = Path(root)
    imports = defaultdict(lambda: defaultdict(int))
    files = defaultdict(int)
    lines = defaultdict(int)
    if violations is not None:
        for path in sorted({p for paths, _, _ in RULES for p in paths.split()}):
            if not (root / path).exists():
                violations.append(f"边界检查目标缺失: {path}")
    for path in sorted(root.rglob("*.kt")):
        rel = path.relative_to(root)
        src = module_of(rel.parts[:-1])
        files[src] += 1
        raw = path.read_text(encoding="utf-8")
        cleaned = re.sub(r"`(\w+)`", r"\1", strip_kotlin_comments_and_strings(raw))
        package = PACKAGE.search(cleaned)
        lines[src] += len(raw.splitlines())
        if violations is not None:
            rules = list(rules_for(rel.as_posix()))
            expected = ".".join(("com.par9uet.jm", *rel.parts[:-1]))
            if not package or package[1] != expected or rel.parts[0] == "store":
                violations.append(f"{rel}: 包名与目录不一致或已停用 ({expected})")
        # Kotlin 允许在点号前换行，不能按行拆开全限定引用。
        for match in REFERENCE.finditer(cleaned):
            if package and match.start() == package.start(1):
                continue
            reference = "".join(match.group().split())
            if violations is not None and forbidden_reference(reference, rules):
                number = cleaned.count("\n", 0, match.start()) + 1
                violations.append(f"{rel}:{number}: {reference}")
            if not reference.startswith(APP):
                continue
            parts = reference[len(APP):].split(".")
            if parts[0] in {"R", "BuildConfig"}:  # Generated symbols are not entry points.
                continue
            dst = module_of([] if len(parts) == 1 or parts[0][0].isupper() else parts)
            if dst != src:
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


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("target", nargs="?")
    parser.add_argument("--strict-cycles", action="store_true")
    parser.add_argument("--boundaries", action="store_true")
    parser.add_argument("--dot", action="store_true")
    args = parser.parse_args()
    violations = []
    imports, dependents, files, lines = scan(violations=violations if args.boundaries else None)
    if not files:
        sys.exit(f"未找到 Kotlin 源文件: {ROOT}")
    cycles = find_cycles(imports, set(files))
    if args.strict_cycles:
        violations.extend("模块循环依赖: " + ", ".join(group) for group in cycles)
    if violations:
        sys.exit("\n".join(violations))
    target = args.target
    if target and target not in files:
        parser.error(f"未知模块: {target}")
    if args.dot:
        print("digraph dependencies {")
        print("  rankdir=LR;")
        for src in sorted(files):
            if not target or src == target:
                print(f'  "{src}";')
            for dst in sorted(imports.get(src, ())):
                if not target or target in (src, dst):
                    print(f'  "{src}" -> "{dst}" [label="{imports[src][dst]}"];')
        print("}")
        return

    if target:
        print(f"[{target}]  files={files.get(target, 0)} lines={lines.get(target, 0)}"
              f" Ce={len(imports.get(target, {}))}")
        for dst, cnt in sorted(imports.get(target, {}).items(), key=lambda kv: -kv[1]):
            print(f"    -> {dst:<24} {cnt:>4}")
        srcs = sorted(dependents.get(target, ()))
        print(f"    Ca={len(srcs)}: {srcs}")
        return

    if args.strict_cycles or args.boundaries:
        print(f"检查通过：{len(files)} 个模块，{len(cycles)} 个模块环" + ("，分层违规 0 项" if args.boundaries else ""))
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
        for group in cycles:
            print("  -", ", ".join(group))


if __name__ == "__main__":
    main()
