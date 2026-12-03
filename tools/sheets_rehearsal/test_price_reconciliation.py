import copy
import sqlite3
import unittest
from contextlib import closing
from unittest.mock import patch

import rehearse


class PriceReconciliationTest(unittest.TestCase):
    def test_swapped_price_versions_preserve_total_but_must_roll_back(self):
        stage = rehearse.stage

        def swap_price_versions(db, sheets):
            crossed = copy.deepcopy(sheets)
            first, second = crossed["Preise"][:2]
            self.assertNotEqual(first["version_key"], second["version_key"])
            first["version_key"], second["version_key"] = second["version_key"], first["version_key"]
            stage(db, crossed)

        for version in (20, 21):
            with self.subTest(version=version), closing(sqlite3.connect(":memory:")) as db:
                rehearse.create_schema(db, version)
                db.execute("INSERT INTO operations VALUES ('control','TEST','untouched',100,'control-result')")
                before = rehearse.snapshot(db)
                fixture = rehearse.load_fixture()
                with patch.object(rehearse, "stage", swap_price_versions):
                    with self.assertRaisesRegex(ValueError, "Price observation reconciliation"):
                        rehearse.rehearse(db, fixture)
                self.assertEqual(before, rehearse.snapshot(db))
                self.assertTrue(rehearse.rehearse(db, fixture)["rollback_verified"])
                self.assertEqual(before, rehearse.snapshot(db))
