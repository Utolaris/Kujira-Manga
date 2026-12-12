"""Unit tests for scripts/check-coupling.py lexical stripping and strict cycle-edge checks."""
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
