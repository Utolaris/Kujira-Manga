"""Unit tests for Kotlin layer ownership, dependency boundaries and module cycles."""
import importlib.util
from pathlib import Path
import tempfile
import unittest


PROJECT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("check_coupling", PROJECT / "scripts" / "check-coupling.py")
check_coupling = importlib.util.module_from_spec(SPEC)
assert SPEC.loader is not None
SPEC.loader.exec_module(check_coupling)


class CheckCouplingTest(unittest.TestCase):
    def check_sources(self, sources):
        """Check a partial source tree without expecting unrelated production targets."""
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for name, code in sources.items():
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                package = ".".join(("com.par9uet.jm", *Path(name).parts[:-1]))
                path.write_text(f"package {package}\n{code}\n", encoding="utf-8")
            violations = []
            check_coupling.scan(root, violations)
        return [v for v in violations if not v.startswith("边界检查目标缺失:")]

    def test_single_layer_directories_and_mixed_packages_have_explicit_ownership(self):
        paths = [path for entries in check_coupling.LAYER_PATHS.values() for path in entries.split()]
        self.assertEqual(len(paths), len(set(paths)))
        for path, layer in (
            ("ui/screens/Example.kt", "L1"),
            ("update/AppUpdateDownloadManager.kt", "L2"),
            ("download/export/DownloadExportOperations.kt", "L3"),
            ("download/export/PdfExport.kt", "L4"),
            ("update/ApkTransfer.kt", "L4"),
            ("update/AppUpdateDownloads.kt", "Shared"),
            ("storage/StorageResult.kt", "Shared"),
            ("di/ExampleModule.kt", "DI"),
        ):
            self.assertEqual(layer, check_coupling.layer_of(path), path)
        for path in ("newFeature/Action.kt", "ui/screens/hidden/Example.kt", "update/Other.kt", "Other.kt"):
            with self.subTest(path=path):
                self.assertIsNone(check_coupling.layer_of(path))
                self.assertTrue(any(v.startswith(path + ": 未归类") for v in self.check_sources({path: "class X"})))

    def test_layer_edges_follow_declarations_instead_of_file_names(self):
        violations = self.check_sources({
            "cache/CacheCleanupOperations.kt": "internal class Cleanup\ninternal suspend fun clean() = Unit",
            "cache/CacheFiles.kt": "object Disk",
            "reader/atom/Source.kt": (
                "import com.par9uet.jm.cache.Cleanup as Task\n"
                "import com.par9uet.jm.cache.Disk\n"
                "import com.par9uet.jm.cache.*\n"
                'val label = "${com.par9uet.jm.cache.clean()}"'
            ),
            "diagnostics/LogOperations.kt": "import com.par9uet.jm.update.Manager",
            "update/AppUpdateDownloadManager.kt": "internal class Manager",
            "ui/screens/Info.kt": "import com.par9uet.jm.favorites.usecase.Sync",
            "favorites/usecase/Save.kt": "fun interface Sync",
            "di/Example.kt": "import com.par9uet.jm.update.Manager",
        })
        self.assertCountEqual([
            "reader/atom/Source.kt:2: L4 → L3: com.par9uet.jm.cache.Cleanup",
            "reader/atom/Source.kt:4: L4 → L3: com.par9uet.jm.cache.*",
            "reader/atom/Source.kt:5: L4 → L3: com.par9uet.jm.cache.clean",
            "diagnostics/LogOperations.kt:2: L3 → L2: com.par9uet.jm.update.Manager",
            "ui/screens/Info.kt:2: L1 → L3: com.par9uet.jm.favorites.usecase.Sync",
        ], violations)

    def test_same_package_and_scheduler_exceptions_are_narrow(self):
        violations = self.check_sources({
            "worker/CacheMigrationWorker.kt": "class CacheMigrationWorker",
            "worker/DownloadComicWorker.kt": "class DownloadComicWorker",
            "worker/WorkManagerCacheMigrationScheduler.kt":
                "val intended = CacheMigrationWorker::class\nval other = DownloadComicWorker::class",
            "storage/SecureStorage.kt": "class Secret\nobject Storage\ninternal fun fetch() = Unit",
            "storage/StorageResult.kt": (
                "import example.Public as Secret\n"
                "class Result(val secret: Secret)\n"
                'val text = "Storage" // fetch()\n'
                "val data = fetch()"
            ),
        })
        self.assertCountEqual([
            "worker/WorkManagerCacheMigrationScheduler.kt:3: L4 → L1: com.par9uet.jm.worker.DownloadComicWorker",
            "storage/StorageResult.kt:5: Shared → L4: com.par9uet.jm.storage.fetch",
        ], violations)

    def test_ignores_comments_and_string_literals_but_keeps_interpolations(self):
        source = '''
        package com.par9uet.jm.ui.screens

        val a = 1 // com.par9uet.jm.network.DohManager
        /*
         * outer comment /* nested com.par9uet.jm.storage.LocalSettingManager */
         * still comment com.par9uet.jm.database.AppDatabase
         */
        val literal = "com.par9uet.jm.cache.CacheBudget"
        val raw = """
            com.par9uet.jm.utils.Logger
        """
        val interpolated = "prefix ${com.par9uet.jm.core.ToastManager.show()} suffix"
        '''
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            screens = root / "ui" / "screens"
            screens.mkdir(parents=True)
            (screens / "Demo.kt").write_text(source, encoding="utf-8")
            imports, _, _, _ = check_coupling.scan(root)

        self.assertEqual({"core": 1}, dict(imports.get("ui/screens", {})))

    def test_import_alias_wildcard_and_interpolation_use_one_policy(self):
        source = '''
            package com.par9uet.jm.ui.screens
            import com.par9uet.jm.storage.LocalSettingManager as Preferences
            import org.koin.compose.*
            val literal = "com.par9uet.jm.storage.LocalSettingManager"
            val nested = """${com.par9uet.jm.database.AppDatabase.get()}"""
            val outside = com.par9uet.jm.network.DohManager::class
        '''
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            path = root / "ui/screens/Card.kt"
            path.parent.mkdir(parents=True)
            path.write_text(source, encoding="utf-8")
            violations = []
            imports, _, _, _ = check_coupling.scan(root, violations)
            problems = [v.split(": ")[-1] for v in violations if v.startswith("ui/screens/Card.kt:")]
        self.assertEqual(["com.par9uet.jm.storage.LocalSettingManager", "org.koin.compose.*",
                          "com.par9uet.jm.database.AppDatabase.get", "com.par9uet.jm.network.DohManager"], problems)
        self.assertEqual({"storage": 1, "database": 1, "network": 1}, dict(imports["ui/screens"]))

    def test_allowances_do_not_exempt_other_symbols_or_similar_names(self):
        rules = list(check_coupling.rules_for("retrofit/PublicRetrofit.kt"))
        self.assertFalse(check_coupling.forbidden_reference("com.par9uet.jm.network.applyHttpLogging", rules))
        for symbol in ("applyHttpLoggingUnsafe", "EmbeddedClientManager", "*"):
            self.assertTrue(check_coupling.forbidden_reference("com.par9uet.jm.network." + symbol, rules))
        rules = list(check_coupling.rules_for("favorites/presentation/Model.kt"))
        self.assertFalse(check_coupling.forbidden_reference("com.par9uet.jm.ui.models.ListPositionMemory", rules))
        self.assertTrue(check_coupling.forbidden_reference("com.par9uet.jm.ui.components.Card", rules))

    def test_qualified_names_span_lines_and_escaped_identifiers(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            path = root / "ui/screens/Demo.kt"
            path.parent.mkdir(parents=True)
            path.write_text("""package com.par9uet.jm.ui.screens
val user = com.par9uet.jm.session
    .UserManager::class
val settings = com.par9uet.jm.`storage`.LocalSettingManager::class
""", encoding="utf-8")
            violations = []
            imports, _, _, _ = check_coupling.scan(root, violations)
        self.assertIn("ui/screens/Demo.kt:2: com.par9uet.jm.session.UserManager", violations)
        self.assertIn("ui/screens/Demo.kt:4: com.par9uet.jm.storage.LocalSettingManager", violations)
        self.assertEqual({"session": 1, "storage": 1}, dict(imports["ui/screens"]))

    def test_root_entries_are_one_module_and_generated_symbols_do_not_form_cycles(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "ui").mkdir()
            (root / "App.kt").write_text("import com.par9uet.jm.ui.Screen\n", encoding="utf-8")
            (root / "MainActivity.kt").write_text("import com.par9uet.jm.R\n", encoding="utf-8")
            screen = root / "ui/Screen.kt"
            screen.write_text("import com.par9uet.jm.BuildConfig\n", encoding="utf-8")
            imports, _, files, _ = check_coupling.scan(root)
            self.assertEqual({"(root)": 2, "ui": 1}, dict(files))
            self.assertEqual([], check_coupling.find_cycles(imports, set(files)))
            screen.write_text("import com.par9uet.jm.MainActivity\n", encoding="utf-8")
            imports, _, files, _ = check_coupling.scan(root)
            self.assertEqual([["(root)", "ui"]], check_coupling.find_cycles(imports, set(files)))

    def test_root_functions_and_star_imports_cannot_hide_back_edges(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "ui").mkdir()
            (root / "App.kt").write_text("import com.par9uet.jm.ui.Screen\n", encoding="utf-8")
            for name in ("*", "openApp", "MainActivity.start"):
                with self.subTest(name=name):
                    (root / "ui/Screen.kt").write_text(f"import com.par9uet.jm.{name}\n", encoding="utf-8")
                    imports, _, files, _ = check_coupling.scan(root)
                    self.assertEqual([["(root)", "ui"]], check_coupling.find_cycles(imports, set(files)))

    def test_new_boundaries_reject_concrete_dependencies_and_wildcards(self):
        for path, reference in (
            ("worker/CacheMigrationWorker.kt", "com.par9uet.jm.*"),
            ("ui/screens/Home.kt", "com.par9uet.jm.session.*"),
            ("ui/pagingSource/Search.kt", "com.par9uet.jm.ui.viewModel.SearchViewModel"),
            ("ui/interaction/Back.kt", "com.par9uet.jm.ui.navigation.Route"),
            ("ui/models/Origin.kt", "com.par9uet.jm.ui.interaction.Back"),
            ("core/model/User.kt", "android.content.Context"),
            ("retrofit/protocol/Signature.kt", "retrofit2.Retrofit"),
            ("App.kt", "com.par9uet.jm.repository.ComicRepository"),
            ("ui/viewModel/UserViewModel.kt", "com.par9uet.jm.session.CandidateSession"),
            ("ui/screens/LogViewerScreen.kt", "com.par9uet.jm.utils.LogBuffer"),
            ("ui/components/JmCoverImage.kt", "com.par9uet.jm.image.ImageHostFailureKind"),
            ("worker/LocalModeExitWorker.kt", "com.par9uet.jm.session.UserManager"),
            ("startup/PostStartupCoordinator.kt", "org.koin.core.Koin"),
            ("update/AppUpdateDownloadManager.kt", "okhttp3.OkHttpClient"),
            ("download/export/PdfExport.kt", "com.par9uet.jm.reader.atom.DeviceLocalChapterFiles"),
        ):
            with self.subTest(path=path):
                rules = list(check_coupling.rules_for(path))
                self.assertTrue(check_coupling.forbidden_reference(reference, rules))

    def test_deleted_rules_and_package_drift_are_visible(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "Moved.kt").write_text("package com.par9uet.jm.ui.screens\n", encoding="utf-8")
            violations = []
            check_coupling.scan(root, violations)
        self.assertTrue(any(v.startswith("Moved.kt:") for v in violations))
        self.assertTrue(any(v.endswith(": repository/ComicRepository.kt") for v in violations))

    def test_cycles_are_rejected_even_for_former_exceptions(self):
        for parent, child in (
            ("retrofit", "retrofit/converter"),
            ("reader", "reader/coordinator"),
            ("ui/interaction", "ui/navigation"),
        ):
            with self.subTest(parent=parent):
                graph = {parent: {child}, child: {parent}}
                self.assertEqual([sorted(graph)], check_coupling.find_cycles(graph, set(graph)))

    def test_strict_cycles_flags_undocumented_scc(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for sub in ("alpha", "beta"):
                (root / sub).mkdir(parents=True)
            (root / "alpha" / "A.kt").write_text("import com.par9uet.jm.beta.B\n", encoding="utf-8")
            (root / "beta" / "B.kt").write_text("import com.par9uet.jm.alpha.A\n", encoding="utf-8")

            imports, _, _, lines = check_coupling.scan(root)
            cycles = check_coupling.find_cycles(imports, set(lines))
        self.assertEqual([["alpha", "beta"]], cycles)


if __name__ == "__main__":
    unittest.main()
