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
  python3 scripts/check-coupling.py --layers [模块名]     # 归属统计或模块内逐文件清单
  python3 scripts/check-coupling.py --dot [模块名]  # 全图或指定模块的直接上下游
"""
import argparse
from pathlib import Path
import re
import sys
from collections import Counter, defaultdict

MAIN = Path(__file__).resolve().parents[1] / "app/src/main"
ROOT = MAIN / "java/com/par9uet/jm"

SINGLE = {
    ("ui", "screens"), ("ui", "viewModel"), ("ui", "components"), ("ui", "navigation"),
    ("ui", "glass"), ("ui", "theme"), ("ui", "pagingSource"),
    ("ui", "interaction"), ("ui", "models"),
    ("cache", "migration"), ("cover", "coordinator"), ("cover", "molecule"),
    ("dinner", "atom"), ("dinner", "model"), ("notification", "model"),
    ("core", "concurrent"), ("data", "models"),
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

# 单一职责目录只覆盖直属文件。混合目录按文件登记，新子目录不会继承父目录的层级。
LAYER_PATHS = {
    "L1": """
        App.kt JmApplication.kt MainActivity.kt
        ui/screens ui/screens/downloadScreen ui/screens/readScreen ui/screens/tabScreen
        ui/components ui/interaction ui/navigation ui/glass ui/theme
        worker/CacheMigrationWorker.kt worker/DownloadComicWorker.kt worker/LocalModeExitWorker.kt
    """,
    "L2": """
        ui/viewModel ui/pagingSource cover/coordinator reader/coordinator download/coordinator favorites/presentation favorites/sync
        startup cache/migration/CacheMigrationCoordinator.kt notification/NotificationUnreadCoordinator.kt
        session/ClipboardDetectionSession.kt session/LocalModeCoordinator.kt session/LocalModeGate.kt
        session/NightLocalModePrompt.kt session/SessionReadinessHolder.kt session/UserManager.kt
        update/AutoUpdateChecker.kt update/AppUpdateDownloadManager.kt
    """,
    "L3": """
        cover/molecule reader/molecule download/molecule download/export/DownloadExportOperations.kt
        favorites/usecase repository/impl diagnostics/LogOperations.kt
        backup/BackupRestoreOperations.kt cache/CacheCleanupOperations.kt
        cache/migration/CacheMigrationOperations.kt cache/migration/DeviceCacheMigrationOperations.kt
        dinner/DinnerRepository.kt notification/NotificationRepository.kt
    """,
    "L4": """
        database database/dao database/converter database/model data/comic data/comic/mapper
        retrofit retrofit/service retrofit/converter retrofit/model retrofit/interceptor
        network image coil launcher contentfilter dinner/atom core/concurrent
        core/BaseRepository.kt core/Haptics.kt core/ToastManager.kt session/LoginSessionGate.kt
        storage utils download/atom download/export/PdfExport.kt favorites/data
        backup/BackupManager.kt update/ApkInstaller.kt update/ApkTransfer.kt
        update/GithubReleaseSource.kt update/UpdateNotifications.kt
        cache/CacheBudget.kt cache/CacheDocumentIo.kt cache/CacheDocumentPaths.kt cache/CacheFiles.kt
        cache/CacheMigrationPaths.kt cache/ComicDownloadCache.kt cache/Config.kt cache/DocumentTreeDownloadSize.kt
        cache/migration/CacheMigrationNotifications.kt
        worker/WorkManagerCacheMigrationScheduler.kt worker/WorkManagerDownloadWorkScheduler.kt
        worker/WorkManagerLocalModeExitScheduler.kt
        reader/atom reader/ReaderConcurrencyPolicy.kt reader/ReaderDynamicLimiter.kt reader/ReaderVisibleLoadDeadline.kt
        reader/ReaderImageDecoder.kt reader/ReaderInFlightRegistry.kt
        reader/ReaderLruCache.kt reader/ReaderNetworkScheduler.kt reader/ReaderPrefetchPlanner.kt
        reader/ReaderPrefetchPolicy.kt reader/ReaderRemoteFetcher.kt reader/ReaderScramble.kt
    """,
    "Shared": """
        core/model core/network core/SessionRecoveryException.kt data/models ui/models
        dinner/model notification/model favorites/model download/model repository retrofit/protocol
        reader/ComicPicImageStateReader.kt reader/ReaderImageModels.kt reader/ReaderPagePipeline.kt
        cover/CoverSizing.kt download/DownloadWorkScheduler.kt update/AppRelease.kt update/AppUpdateDownloads.kt
        cache/CacheModels.kt cache/migration/CacheMigrationScheduler.kt
        cache/migration/CacheMigrationWork.kt cache/migration/CacheMigrationWorkState.kt
        backup/BackupContent.kt backup/BackupTaskScheduler.kt
        storage/LocalSettingContracts.kt storage/LocalSettingPersistence.kt storage/StorageResult.kt
        image/JmImageHosts.kt
        session/AccountRequestScope.kt session/AuthenticatedRequestRecovery.kt session/SessionState.kt
        session/UserRepository.kt utils/LogEntry.kt
    """,
    "DI": "di",
}
PATH_LAYER = {path: layer for layer, paths in LAYER_PATHS.items() for path in paths.split()}


def layer_of(path):
    return PATH_LAYER.get(path) or PATH_LAYER.get(path.rpartition("/")[0])


# 按实际声明识别跨层引用，尤其是同一个包中并存的入口、端口和实现。
# L2 可直接使用偏好端口、进度、缓存等适配器；其余领域限制见 RULES。
ALLOWED_LAYERS = {
    "L1": {"L1", "L2", "Shared"},
    "L2": {"L2", "L3", "L4", "Shared"},
    "L3": {"L3", "L4", "Shared"},
    "L4": {"L4", "Shared"},
    "Shared": {"Shared"},
}
# Android/Compose 输出、环境值和无副作用的展示协议。例外不会放行整个包。
LAYER_EXCEPTIONS = {
    "L1": (
        "core.AppHaptics core.performLongPressHaptic core.performMenuOpenHaptic core.performTickHaptic "
        "core.performToggleHaptic core.ToastManager core.concurrent.ForegroundWork "
        "coil.CoverImageHostResolver coil.CoverImageLoaderHolder coil.CoverWorkGate "
        "coil.CoverWorkGateParameter coil.jmCoverCacheKey "
        "contentfilter.parseCommentBody contentfilter.serializeExcludedTags contentfilter.deserializeExcludedTags "
        "utils.log utils.logError utils.formatBytes utils.formatAlbumAddTimeDisplay utils.EXTRA_NAVIGATE_ROUTE "
        "cache.migration.CacheMigrationNotifications utils.COMIC_DOWNLOAD_FOREGROUND_NOTIFICATION_ID "
        "utils.comicDownloadForegroundNotification utils.LOCAL_MODE_SYNC_NOTIFICATION_ID "
        "utils.localModeSyncNotification utils.showLocalModeSyncResultNotification"
    ).split(),
    "Shared": ("utils.md5",),
}
# WorkManager 调度器必须把对应的 Worker 类型交给系统；不允许调用其他入口。
WORKER_TARGET = {
    "worker/WorkManagerCacheMigrationScheduler.kt": "worker.CacheMigrationWorker",
    "worker/WorkManagerDownloadWorkScheduler.kt": "worker.DownloadComicWorker",
    "worker/WorkManagerLocalModeExitScheduler.kt": "worker.LocalModeExitWorker",
}

# 路径相对于主源码包，规则为 (来源路径, 禁止的包或符号, 允许的窄例外)。
# 应用内引用省略 com.par9uet.jm.，外部引用保留完整名称。末尾的点表示包前缀。
DOMAIN = (
    "session. storage. download. reader. favorites. notification. cache. backup. "
    "update. repository. startup. dinner. cover. diagnostics."
)
PRESENTATION = "ui.interaction. ui.haptics. ui.components. ui.glass. ui.screens."
RULES = [
    ("repository/ComicRepository.kt repository/RemoteSettingRepository.kt", "retrofit.", ""),
    ("retrofit/model/RemoteSettingResponse.kt", "core.model.", ""),
    ("network", "repository. data. session. retrofit.", ""),
    ("retrofit", "data. session. network.", "network.applyAppHttpDefaults network.applyHttpLogging network.apiTraffic"),
    ("data", "reader. repository. session.", ""),
    ("session", "ui. data. repository. retrofit.", "data.models."),
    ("App.kt ui", "session.CandidateSession session.UserRepository session.LoginSessionGate", ""),
    ("App.kt", "storage. network. database. repository. diagnostics.", ""),
    ("di/DatabaseModule.kt", "androidx.room.migration. androidx.sqlite.", ""),
    ("update/AppUpdateDownloadManager.kt", "okhttp3. java.io. android. network.", ""),
    ("cover/coordinator cover/molecule", "ui. androidx.compose.", ""),
    ("worker/LocalModeExitWorker.kt", "session. favorites. database. repository. network. storage.",
     "session.LocalModeCoordinator session.LocalModeExitOutcome"),
    ("worker/WorkManagerLocalModeExitScheduler.kt", "session. favorites.", ""),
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
    ("download/export/PdfExport.kt", "database. reader.", ""),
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
    ("favorites/presentation favorites/sync", "database. favorites.data.", ""),
    ("favorites/usecase", "favorites.sync. session.", ""),
    ("App.kt ui", "retrofit.model.", ""),
    ("ui", "database. favorites.data. repository.impl. network.Embedded*", ""),
    ("ui/screens", "cache. network. storage. repository. diagnostics. utils.LogBuffer utils.LogExporter "
     "contentfilter. backup.BackupFile backup.BackupMeta core.model.User "
     "download.export. download.coordinator. reader.coordinator. "
     "session.UserManager org.koin.compose.getKoin org.koin.androidx.compose.getKoin "
     "org.koin.compose.koinInject org.koin.androidx.compose.koinInject",
     "contentfilter.serializeExcludedTags contentfilter.deserializeExcludedTags"),
    ("ui/components", DOMAIN + " database. network. image. ui.viewModel. ui.screens.",
     "dinner.model. cover.coordinator. cover.bucketCoverDimensionPx"),
    ("ui/glass", "ui.screens. ui.components.", ""),
    ("ui/models", DOMAIN + " network. ui.", "ui.models."),
    ("ui/interaction", "ui.", "ui.interaction. ui.models."),
    ("ui/pagingSource", "ui. storage. network. retrofit. androidx.compose. org.koin.", "ui.pagingSource."),
    ("ui/theme", "ui.glass. ui.components. ui.screens.", ""),
    ("ui/navigation", "ui.glass. ui.components. ui.screens.", ""),
    ("ui/viewModel favorites/presentation favorites/sync session", PRESENTATION, ""),
    ("ui/viewModel/ComicReadViewModel.kt", "java.io. java.util.zip. cache.", ""),
    ("ui/viewModel/CachePathViewModel.kt", "worker. androidx.work.", ""),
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
# 只索引包级声明，不把类成员或局部变量当作可直接导入的符号。
DECLARATION = re.compile(
    r"^(?:@[\w.]+[ \t]+)*(?:(?:internal|public|abstract|open|sealed|data|enum|value|const|suspend|inline|"
    r"tailrec|operator|infix|fun(?= interface))[ \t]+)*"
    r"(?:class|interface|object|typealias|val|var|fun)[ \t]+(?:<[^\n]+?>[ \t]+)?(?:[\w.<>?]+\.)?(\w+)\b",
    re.MULTILINE,
)
PACKAGE = re.compile(r"^\s*package\s+([\w.]+)", re.MULTILINE)
NAMED_IMPORT = re.compile(r"^\s*import\s+[\w.]+\.(\w+)(?:[ \t]+as[ \t]+(\w+))?\s*$", re.MULTILINE)


def matches(reference, pattern):
    if pattern.endswith("."):
        return reference.startswith(pattern)
    if pattern.endswith("*") and not pattern.endswith(".*"):
        return reference.startswith(pattern[:-1])
    return reference == pattern or reference.startswith(pattern + ".")


def rules_for(path):
    yield ("store.",), ()
    layer = layer_of(path)
    if layer != "DI" and path != "JmApplication.kt":
        yield ("di.",), ()
    if layer in ("L2", "L3", "L4", "Shared"):
        yield ("org.koin.",), ()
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


def layer_violation(path, name, symbols):
    layer = layer_of(path)
    if layer not in ALLOWED_LAYERS or (path == "JmApplication.kt" and name.startswith("di.")):
        return None
    symbol = name
    while symbol and symbol not in symbols:
        symbol = symbol.rpartition(".")[0]
    if not symbol or WORKER_TARGET.get(path) == symbol:
        return None
    forbidden = symbols[symbol] - ALLOWED_LAYERS[layer]
    if forbidden and not any(matches(name, p) for p in LAYER_EXCEPTIONS.get(layer, ())):
        return f"{layer} → {', '.join(sorted(forbidden))}: {APP}{name}"
    return None


def same_package_violations(sources, symbols):
    """同包的简单名不需要 import。只在混合层包中查找本包的顶层符号。"""
    by_package = defaultdict(set)
    for name in symbols:
        package, _, short = name.rpartition(".")
        if short != "*":
            by_package[package].add(short)
    for path, (package, source) in sources.items():
        prefix = package + "." if package else ""
        if len(symbols[prefix + "*"]) < 2:
            continue
        blocked = {}
        for short in by_package[package]:
            problem = layer_violation(path, prefix + short, symbols)
            if problem:
                blocked[short] = problem
        if not blocked:
            continue
        # 显式导入和别名会遮蔽本包同名符号，已由全限定引用检查覆盖。
        for imported, alias in NAMED_IMPORT.findall(source):
            blocked.pop(alias or imported, None)
        for match in re.finditer(r"(?<!\.)\b\w+\b", source):
            problem = blocked.pop(match.group(), None)
            if problem:
                number = source.count("\n", 0, match.start()) + 1
                yield f"{path}:{number}: {problem}"


def scan(root=ROOT, violations=None, layers=None):
    root = Path(root)
    imports = defaultdict(lambda: defaultdict(int))
    files = defaultdict(int)
    lines = defaultdict(int)
    symbols = defaultdict(set)
    references = []
    sources = {}
    if violations is not None:
        if root == ROOT:
            for directory in (MAIN / "java", MAIN / "kotlin"):
                for path in directory.rglob("*.kt"):
                    if root not in path.parents:
                        violations.append(f"{path.relative_to(MAIN)}: 未归类，请放在 {ROOT.relative_to(MAIN)} 下")
        targets = {p for paths, _, _ in RULES for p in paths.split()}
        for path in sorted(targets | PATH_LAYER.keys()):
            if not (root / path).exists():
                violations.append(f"边界检查目标缺失: {path}")
    for path in sorted(root.rglob("*.kt")):
        rel = path.relative_to(root)
        relative = rel.as_posix()
        layer = layer_of(relative)
        if layers is not None:
            layers[relative] = layer
        src = module_of(rel.parts[:-1])
        files[src] += 1
        raw = path.read_text(encoding="utf-8")
        cleaned = re.sub(r"`(\w+)`", r"\1", strip_kotlin_comments_and_strings(raw))
        package = PACKAGE.search(cleaned)
        lines[src] += len(raw.splitlines())
        if violations is not None:
            rules = list(rules_for(relative))
            if not layer:
                violations.append(f"{rel}: 未归类，请在 LAYER_PATHS 登记职责")
            else:
                package_name = ".".join(rel.parts[:-1])
                sources[relative] = (package_name, cleaned)
                prefix = package_name + "." if package_name else ""
                symbols[prefix + "*"].add(layer)
                for symbol in DECLARATION.findall(cleaned):
                    symbols[prefix + symbol].add(layer)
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
            elif violations is not None and reference.startswith(APP):
                number = cleaned.count("\n", 0, match.start()) + 1
                references.append((relative, number, reference[len(APP):]))
            if not reference.startswith(APP):
                continue
            parts = reference[len(APP):].split(".")
            if parts[0] in {"R", "BuildConfig"}:  # Generated symbols are not entry points.
                continue
            dst = module_of([] if len(parts) == 1 or parts[0][0].isupper() else parts)
            if dst != src:
                imports[src][dst] += 1
    for path, number, name in references:
        problem = layer_violation(path, name, symbols)
        if problem:
            violations.append(f"{path}:{number}: {problem}")
    if violations is not None:
        violations.extend(same_package_violations(sources, symbols))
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
    output = parser.add_mutually_exclusive_group()
    output.add_argument("--dot", action="store_true")
    output.add_argument("--layers", action="store_true")
    args = parser.parse_args()
    violations = []
    layers = {}
    checking = args.boundaries or args.layers
    imports, dependents, files, lines = scan(violations=violations if checking else None, layers=layers)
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
    if args.layers:
        selected = {path: layer for path, layer in layers.items()
                    if not target or module_of(Path(path).parts[:-1]) == target}
        by_layer = Counter(selected.values())
        counts = "，".join(f"{layer} {by_layer[layer]}" for layer in LAYER_PATHS)
        print(f"{len(selected)} 个 Kotlin 文件：{counts}")
        if target:
            for path, layer in selected.items():
                print(f"{layer:<7} {path}")
        return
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
        print(f"检查通过：{len(files)} 个模块，{len(cycles)} 个模块环" + (f"，{len(layers)} 个文件已归类，分层违规 0 项" if args.boundaries else ""))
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
