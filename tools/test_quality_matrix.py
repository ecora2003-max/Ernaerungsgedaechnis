"""Regression checks for the product-plan coverage gate. Run with unittest discovery."""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from check_quality_matrix import EXTENSIONS, GITHUB, MATRIX, PLAN, ROOT, check


class QualityMatrixTest(unittest.TestCase):
    def setUp(self):
        self.plan = (ROOT / PLAN).read_text(encoding="utf-8")
        self.matrix = (ROOT / MATRIX).read_text(encoding="utf-8")

    def test_checked_in_matrix_matches_plan_and_repository(self):
        check(ROOT, self.plan, self.matrix)

    def test_every_chapter_and_extension_is_required(self):
        for key in [*(f"{n:02}" for n in range(1, 34)), *EXTENSIONS]:
            with self.subTest(key=key):
                filtered = "\n".join(row for row in self.matrix.splitlines() if not row.startswith(f"| {key} |"))
                with self.assertRaisesRegex(ValueError, "fehlend"):
                    check(ROOT, self.plan, filtered)

    def test_duplicate_entry_wrong_chapter_and_unearned_status_are_rejected(self):
        row = next(line for line in self.matrix.splitlines() if line.startswith("| 01 |"))
        for broken, error in [
            (self.matrix + "\n" + row, "doppelte ID"),
            (self.matrix.replace(row.split("|")[2], " Unbekannt ", 1), "Kapiteltitel"),
            (self.matrix.replace(row, row.replace(row.split("|")[3], " PASS ", 1)), "unbekannter Stand"),
            (self.matrix.replace(row, row.rsplit("|", 2)[0] + "| ohne Link |"), "kein lokaler Prüfanker"),
        ]:
            with self.subTest(error=error), self.assertRaisesRegex(ValueError, error):
                check(ROOT, self.plan, broken)

    def test_remote_link_alone_does_not_identify_a_repository_anchor(self):
        row = next(line for line in self.matrix.splitlines() if line.startswith("| A1 |"))
        remote_only = row.rsplit("|", 2)[0] + "| [Lauf](https://example.invalid/run) |"
        with self.assertRaisesRegex(ValueError, "kein lokaler Prüfanker"):
            check(ROOT, self.plan, self.matrix.replace(row, remote_only))

    def test_acceptance_requires_scoped_commit_run_and_review_links(self):
        row = next(line for line in self.matrix.splitlines() if line.startswith("| A1 |"))
        evidence = ["commit/" + "a" * 40, "actions/runs/123/attempts/2", "pull/123#pullrequestreview-456"]
        for missing in (None, 0, 1, 2):
            with self.subTest(missing=missing):
                links = " ".join(f"[Beleg]({GITHUB}{path})" for index, path in enumerate(evidence) if index != missing)
                fields = row.strip("|").split("|")
                fields[2] = " ABGENOMMEN "
                fields[4] = f" [Plan]({PLAN.relative_to(MATRIX.parent)}) {links} "
                accepted = "|" + "|".join(fields) + "|"
                matrix = self.matrix.replace(row, accepted)
                if missing is None:
                    check(ROOT, self.plan, matrix)
                else:
                    with self.assertRaisesRegex(ValueError, "Beleg für"):
                        check(ROOT, self.plan, matrix)

    def test_missing_or_external_file_cannot_serve_as_repository_anchor(self):
        for target in ("absichtlich-fehlend.kt", "/etc/passwd"):
            with self.subTest(target=target), self.assertRaisesRegex(ValueError, "Lokaler Prüfanker"):
                check(ROOT, self.plan, self.matrix + f"\n[Ungültig]({target})")
        with TemporaryDirectory() as tmp, self.assertRaisesRegex(ValueError, "Lokaler Prüfanker"):
            check(Path(tmp).resolve(), self.plan, self.matrix)
