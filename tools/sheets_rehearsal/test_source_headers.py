"""Verify the header-only snapshot offline; this test never accesses the source workbook."""
import hashlib
import json
from pathlib import Path
import unittest

from rehearse import SHEETS, reject_duplicate_fields


class SourceHeadersTest(unittest.TestCase):
    def setUp(self):
        path = Path(__file__).with_name("source_headers.json")
        self.headers = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=reject_duplicate_fields)

    def test_snapshot_only_contains_bounded_header_rows_for_all_domain_sheets(self):
        self.assertEqual(set(SHEETS) - {"Anleitung", "Dashboard", "Tests"}, set(self.headers))
        self.assertEqual(337, sum(map(len, self.headers.values())))
        for sheet, columns in self.headers.items():
            with self.subTest(sheet=sheet):
                limit = {"Tage": 31, "Artikel": 28}.get(sheet, 26)
                self.assertTrue(0 < len(columns) <= limit)
                self.assertEqual(len(columns), len(set(columns)))
                for column in columns:
                    self.assertRegex(column, r"^[A-Za-z][A-Za-z0-9_]*$")

    def test_fingerprint_includes_column_order_for_each_sheet(self):
        canonical = json.dumps(self.headers, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
        self.assertEqual("f3e9c9fa6fbe32ec70f073b8daccba5450f1a5f25c8b03884c4308a59a957d86",
                         hashlib.sha256(canonical).hexdigest())


if __name__ == "__main__":
    unittest.main()
