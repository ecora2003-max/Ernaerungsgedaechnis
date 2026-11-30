"""Synthetic rows only, projected into the exported Room 20 schema in memory."""
from copy import deepcopy
import json
import sqlite3
import unittest

from rehearse import adapt_storage_source, check_projection, create_schema, load_fixture, rehearse, snapshot, stage


class SourceLagerTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        create_schema(self.db)
        self.db.execute("INSERT INTO operations VALUES ('control','TEST','unchanged',100,'synthetic-result')")
        self.fixture = load_fixture()
        self.sheet = self.fixture["sheets"]["Lager"]

    def rejected(self, fixture):
        before = snapshot(self.db)
        with self.assertRaises(ValueError):
            rehearse(self.db, fixture)
        self.assertEqual(before, snapshot(self.db))

    def test_real_header_shape_projects_only_id_and_name_through_normal_entry(self):
        before = snapshot(self.db)
        report = rehearse(self.db, self.fixture)
        self.assertEqual("EG synthetic rehearsal 2", report["format"])
        self.assertEqual({"Lager_ID": "storage_locations.id", "Name": "storage_locations.name"},
                         report["source_lager"]["mapped_columns"])
        self.assertEqual({"Status": 0, "Nutzbar_Liter": 1, "Temperatur_C": 1, "Belegt_Liter": 1, "Frei_Liter": 1,
                          "Chargen_ohne_Volumen": 1, "Konflikt": 0, "Quelle_Stand": 1},
                         report["source_lager"]["unmapped_nonempty_cells"])
        self.assertNotIn("Synthetische Restangabe", json.dumps(report))
        self.assertEqual(0, report["replay_writes"])
        self.assertTrue(report["rollback_verified"])
        self.assertEqual(before, snapshot(self.db))
        self.assertEqual(report, rehearse(self.db, self.fixture))
        projected, _ = adapt_storage_source(self.fixture)
        stage(self.db, projected["sheets"])
        self.assertEqual([("loc01", "Synthetischer Lagerort", 0, None, None)],
                         self.db.execute("SELECT id,name,confirmed,usableCapacityMl,temperatureCelsius "
                                         "FROM storage_locations").fetchall())
        for table in ("storage_location_reviews", "storage_capacity_reviews", "batches", "stock_movements"):
            self.assertEqual([], self.db.execute(f"SELECT * FROM {table}").fetchall())
        self.assertEqual(before["operations"], snapshot(self.db)["operations"])

    def test_invalid_missing_duplicate_reordered_or_unverified_header_is_rejected_even_when_empty(self):
        headers = self.sheet["headers"]
        variants = [None, {"headers": headers}, {"headers": headers, "rows": [], "extra": True},
                    {"headers": headers, "rows": {}}, [{"key": "loc01", "label": "Synthetisches Lager"}]]
        for changed in (headers[1:], headers[:-1], headers + ["Extra"], [headers[1], headers[0], *headers[2:]],
                        [headers[0], *headers[:-1]], ["lager_id", *headers[1:]]):
            variants.append({"headers": changed, "rows": []})
        for variant in variants:
            with self.subTest(variant=variant):
                fixture = deepcopy(self.fixture)
                fixture["sheets"]["Lager"] = variant
                self.rejected(fixture)

    def test_bad_width_unresolved_flags_and_invalid_cells_do_not_stage_partial_rows(self):
        original = self.sheet["rows"][0]
        variants = [original[:-1], original + [None], {}, None]
        for idx, value in ((0, None), (0, 12), (0, " padded"), (1, None), (1, ""), (1, " "),
                           (2, "bestätigt"), (2, False), (8, 0), (8, "kein Konflikt"), (8, " "),
                           (3, float("nan")), (4, {}), (9, [])):
            row = list(original)
            row[0] = "loc02"
            row[idx] = value
            variants.append(row)
        for bad in variants:
            with self.subTest(row=bad):
                fixture = deepcopy(self.fixture)
                fixture["sheets"]["Lager"]["rows"].append(bad)
                self.rejected(fixture)

    def test_duplicate_source_and_existing_conflicting_rows_are_atomic(self):
        duplicate = self.sheet["rows"][0].copy()
        self.sheet["rows"].append(duplicate)
        self.rejected(self.fixture)
        duplicate[1] = "Anderer synthetischer Name"
        self.rejected(self.fixture)
        self.sheet["rows"].pop()
        self.db.execute("INSERT INTO storage_locations VALUES ('loc01','Abweichender Altort',1,100,4)")
        self.rejected(self.fixture)

    def test_empty_cells_and_duplicate_names_with_independent_keys_preserve_identities(self):
        self.sheet["rows"] = [["0002", "Gleicher Testname", "", None, None, None, None, None, "", ""],
                              ["0001", "Gleicher Testname", None, None, None, None, None, None, "", None]]
        before = snapshot(self.db)
        report = rehearse(self.db, self.fixture)
        self.assertEqual(2, report["target_rows"]["storage_locations"])
        self.assertTrue(all(n == 0 for n in report["source_lager"]["unmapped_nonempty_cells"].values()))
        self.sheet["rows"].reverse()
        self.assertEqual(report, rehearse(self.db, self.fixture))
        adapted, _ = adapt_storage_source(self.fixture)
        stage(self.db, adapted["sheets"])
        self.assertEqual([("0001", "Gleicher Testname"), ("0002", "Gleicher Testname")],
                         self.db.execute("SELECT id,name FROM storage_locations ORDER BY id").fetchall())
        self.assertEqual(before["storage_capacity_reviews"], snapshot(self.db)["storage_capacity_reviews"])

    def test_unexpected_trigger_or_wrong_target_fact_rolls_back(self):
        self.db.execute("""CREATE TRIGGER bad_storage AFTER INSERT ON storage_locations BEGIN
            UPDATE storage_locations SET confirmed=1, usableCapacityMl=3500 WHERE id=NEW.id; END""")
        self.rejected(self.fixture)
        self.db.execute("DROP TRIGGER bad_storage")
        adapted, _ = adapt_storage_source(self.fixture)
        stage(self.db, adapted["sheets"])
        self.db.execute("UPDATE storage_locations SET temperatureCelsius=0")
        with self.assertRaisesRegex(ValueError, "Unconfirmed storage location"):
            check_projection(self.db, adapted["sheets"])

    def test_empty_sheet_and_legacy_input_do_not_claim_unobserved_values_or_headers(self):
        self.sheet["rows"].clear()
        report = rehearse(self.db, self.fixture)
        self.assertEqual(0, report["target_rows"]["storage_locations"])
        self.assertTrue(all(n == 0 for n in report["source_lager"]["unmapped_nonempty_cells"].values()))
        legacy, _ = adapt_storage_source(self.fixture)
        self.assertNotIn("source_lager", rehearse(self.db, legacy))


if __name__ == "__main__":
    unittest.main()
