import copy
import sqlite3
import unittest
from contextlib import closing
from unittest.mock import patch

import rehearse


class ProductReconciliationTest(unittest.TestCase):
    def test_swapped_historical_pack_sizes_must_roll_back(self):
        stage = rehearse.stage

        def swap_pack_sizes(db, sheets):
            crossed = copy.deepcopy(sheets)
            first, second = crossed["Artikel"][:2]
            self.assertEqual(first["product_key"], second["product_key"])
            first_pack = first["pack_milliunits"]
            second_pack = second["pack_milliunits"]
            self.assertNotEqual(first_pack, second_pack)
            first["pack_milliunits"], second["pack_milliunits"] = second_pack, first_pack
            stage(db, crossed)
            actual = db.execute("SELECT packageAmount FROM product_versions WHERE id = ?", (first["version_key"],))
            self.assertEqual((second_pack,), actual.fetchone())

        for version in (20, 21):
            with self.subTest(version=version), closing(sqlite3.connect(":memory:")) as db:
                rehearse.create_schema(db, version)
                db.execute("INSERT INTO operations VALUES ('control','TEST','untouched',100,'control-result')")
                before = rehearse.snapshot(db)
                fixture = rehearse.load_fixture()
                with patch.object(rehearse, "stage", swap_pack_sizes):
                    with self.assertRaisesRegex(ValueError, "Product version reconciliation"):
                        rehearse.rehearse(db, fixture)
                self.assertEqual(before, rehearse.snapshot(db))
                report = rehearse.rehearse(db, fixture)
                self.assertEqual(0, report["replay_writes"])
                self.assertTrue(report["rollback_verified"])
                self.assertEqual(before, rehearse.snapshot(db))
