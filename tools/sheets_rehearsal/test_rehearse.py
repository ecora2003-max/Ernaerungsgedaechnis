import json
import sqlite3
import unittest

from rehearse import (
    TARGETS, check_projection, create_schema, load_fixture, rehearse, reject_duplicate_fields,
    snapshot, stage, validate_inventory,
)


class SheetsRehearsalTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        create_schema(self.db)
        self.fixture = load_fixture()
        self.sheets = self.fixture["sheets"]

    def test_inventory_projection_replay_and_rollback(self):
        self.db.execute("INSERT INTO operations VALUES ('control','TEST','unchanged',100,'control-result')")
        before = snapshot(self.db)
        report = rehearse(self.db, self.fixture)
        self.assertEqual(23, len(report["sheets"]))
        self.assertEqual({"Artikel", "Produktalias", "Preise"},
                         {sheet for sheet, state in report["sheets"].items() if state["mapped"]})
        self.assertEqual(dict(zip(TARGETS, [2, 3, 2, 3])), report["target_rows"])
        self.assertEqual((2, 1, 199), (report["known_prices"], report["unknown_prices"],
                                       report["known_price_cents_checksum"]))
        self.assertEqual(0, report["replay_writes"])
        self.assertTrue(report["rollback_verified"])
        self.assertEqual(before, snapshot(self.db))
        self.assertEqual(report, rehearse(self.db, self.fixture))

    def test_history_identity_and_nulls_are_preserved_regardless_of_source_order(self):
        self.sheets["Artikel"].reverse()
        stage(self.db, self.sheets)
        versions = self.db.execute("SELECT id, productId, revision, packageAmount, barcode FROM product_versions ORDER BY id")
        self.assertEqual([
            ("v01", "p01", 1, 250000, "0000000000017"), ("v02", "p01", 2, 200000, "0000000000017"),
            ("v03", "p02", 1, None, None),
        ], versions.fetchall())
        aliases = self.db.execute("SELECT id, productId, versionId FROM product_aliases ORDER BY id")
        self.assertEqual([("al01", "p01", "v01"), ("al02", "p02", None)], aliases.fetchall())
        prices = self.db.execute("SELECT versionId, totalCents, operationId FROM price_observations ORDER BY id")
        self.assertEqual([("v01", 199, None), ("v02", 0, None), ("v03", None, None)], prices.fetchall())

    def test_all_missing_prices_have_unknown_checksum(self):
        for row in self.sheets["Preise"]:
            row["cents"] = None
        report = rehearse(self.db, self.fixture)
        self.assertEqual((0, 3, None), (report["known_prices"], report["unknown_prices"],
                                        report["known_price_cents_checksum"]))

    def test_inventory_and_format_fail_closed(self):
        for change in (
            lambda f: f.update(schema_version="1.1.1"),
            lambda f: f.update(format="source export"),
            lambda f: f["sheets"].pop("Anleitung"),
            lambda f: f["sheets"].update(Unexpected=[]),
            lambda f: f["sheets"].update(Verzehr=[{"key": "unmapped"}]),
            lambda f: f["sheets"]["Artikel"][0].update(unmapped="would be lost"),
        ):
            fixture = load_fixture()
            change(fixture)
            with self.assertRaises(ValueError):
                rehearse(self.db, fixture)
        with self.assertRaisesRegex(ValueError, "Duplicate JSON key"):
            json.loads('{"Artikel": [], "Artikel": []}', object_pairs_hook=reject_duplicate_fields)

    def test_duplicate_source_id_rejected_even_if_values_match(self):
        for sheet in ("Artikel", "Produktalias", "Preise"):
            with self.subTest(sheet=sheet):
                self.sheets[sheet].append(self.sheets[sheet][0])
                with self.assertRaisesRegex(ValueError, "duplicate row key"):
                    validate_inventory(self.fixture)
                self.sheets[sheet].pop()

    def test_conflicting_product_metadata_and_revision_keys_are_atomic(self):
        for field, value, error in (
            ("created_at", 1010, ValueError),
            ("revision", 1, sqlite3.IntegrityError),
        ):
            fixture = load_fixture()
            fixture["sheets"]["Artikel"][1][field] = value
            before = snapshot(self.db)
            with self.assertRaises(error):
                rehearse(self.db, fixture)
            self.assertEqual(before, snapshot(self.db))

    def test_orphan_and_cross_product_alias_fail_with_full_rollback(self):
        for sheet, field, value in (
            ("Produktalias", "product_key", "missing"),
            ("Produktalias", "version_key", "missing"),
            ("Produktalias", "version_key", "v03"),
            ("Preise", "version_key", "missing"),
        ):
            fixture = load_fixture()
            fixture["sheets"][sheet][0][field] = value
            before = snapshot(self.db)
            with self.assertRaisesRegex(sqlite3.IntegrityError, "FOREIGN KEY"):
                rehearse(self.db, fixture)
            self.assertEqual(before, snapshot(self.db))

    def test_invalid_units_keys_money_and_dates_are_never_coerced(self):
        for sheet, field, value in (
            ("Artikel", "pack_milliunits", 0), ("Artikel", "pack_milliunits", 1.5),
            ("Artikel", "base_unit", "kg"), ("Artikel", "product_key", " p01"),
            ("Artikel", "recorded_at", 500), ("Produktalias", "barcode", 17),
            ("Preise", "cents", "199"), ("Preise", "cents", True), ("Preise", "cents", -1),
            ("Preise", "cents", 10**12 + 1), ("Preise", "currency", "USD"),
            ("Preise", "observed_on", "2020-02-31"),
        ):
            with self.subTest(sheet=sheet, field=field, value=value):
                fixture = load_fixture()
                fixture["sheets"][sheet][0][field] = value
                before = snapshot(self.db)
                with self.assertRaises(ValueError):
                    rehearse(self.db, fixture)
                self.assertEqual(before, snapshot(self.db))

    def test_independent_sum_and_count_detect_lost_zero_and_altered_amount(self):
        stage(self.db, self.sheets)
        for original, wrong in ((0, None), (199, 198)):
            self.db.execute("SAVEPOINT corruption")
            self.db.execute("UPDATE price_observations SET totalCents=? WHERE totalCents=?", (wrong, original))
            with self.assertRaisesRegex(ValueError, "cent reconciliation"):
                check_projection(self.db, self.sheets)
            self.db.execute("ROLLBACK TO corruption")
            self.db.execute("RELEASE corruption")

    def test_exact_retry_rejects_swapped_values_even_with_identical_sum(self):
        stage(self.db, self.sheets)
        self.db.execute("UPDATE price_observations SET totalCents = 199-totalCents")
        check_projection(self.db, self.sheets)
        with self.assertRaisesRegex(ValueError, "conflicting values"):
            stage(self.db, self.sheets)

    def test_transient_booking_is_detected_even_when_ledger_ends_unchanged(self):
        self.db.execute("""
            CREATE TRIGGER transient_booking AFTER INSERT ON price_observations
            BEGIN
              INSERT INTO operations VALUES (NEW.id,'TEST','test',0,'unexpected');
              DELETE FROM operations WHERE id=NEW.id;
            END
        """)
        before = snapshot(self.db)
        with self.assertRaisesRegex(ValueError, "additional writes"):
            rehearse(self.db, self.fixture)
        self.assertEqual(before, snapshot(self.db))

    def test_unintended_booking_during_staging_fails_before_rollback(self):
        self.db.execute("""
            CREATE TRIGGER unexpected_booking AFTER INSERT ON price_observations
            BEGIN INSERT INTO operations VALUES (NEW.id,'TEST','test',0,'unexpected'); END
        """)
        before = snapshot(self.db)
        with self.assertRaisesRegex(ValueError, "outside catalogue projection: operations"):
            rehearse(self.db, self.fixture)
        self.assertEqual(before, snapshot(self.db))


if __name__ == "__main__":
    unittest.main()
