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

    def test_strict_cycles_flags_new_internal_edge_inside_documented_scc(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for sub in ("retrofit", "retrofit/converter", "retrofit/interceptor"):
                (root / sub).mkdir(parents=True)
            (root / "retrofit" / "A.kt").write_text(
                "import com.par9uet.jm.retrofit.converter.B\nimport com.par9uet.jm.retrofit.interceptor.C\n",
                encoding="utf-8",
            )
            (root / "retrofit" / "converter" / "B.kt").write_text(
                "import com.par9uet.jm.retrofit.A\nimport com.par9uet.jm.retrofit.interceptor.C\n",
                encoding="utf-8",
            )
            (root / "retrofit" / "interceptor" / "C.kt").write_text(
                "import com.par9uet.jm.retrofit.A\n",
                encoding="utf-8",
            )

            imports, _, _, lines = check_coupling.scan(root)
            cycles = check_coupling.find_cycles(imports, set(lines))
            group = frozenset({"retrofit", "retrofit/converter", "retrofit/interceptor"})
            allowed = {(a, b) for a in group for b in group if "retrofit" in (a, b)}
            unexpected_sccs, unexpected_edges = check_coupling.check_strict_cycles(
                imports, cycles, {group: allowed}
            )

        self.assertEqual([], unexpected_sccs)
        self.assertEqual([("retrofit/converter", "retrofit/interceptor")], unexpected_edges)

    def test_strict_cycles_flags_undocumented_scc(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for sub in ("alpha", "beta"):
                (root / sub).mkdir(parents=True)
            (root / "alpha" / "A.kt").write_text("import com.par9uet.jm.beta.B\n", encoding="utf-8")
            (root / "beta" / "B.kt").write_text("import com.par9uet.jm.alpha.A\n", encoding="utf-8")

            imports, _, _, lines = check_coupling.scan(root)
            cycles = check_coupling.find_cycles(imports, set(lines))
            unexpected_sccs, unexpected_edges = check_coupling.check_strict_cycles(imports, cycles)

        self.assertEqual([["alpha", "beta"]], unexpected_sccs)
        self.assertEqual([], unexpected_edges)


if __name__ == "__main__":
    unittest.main()
