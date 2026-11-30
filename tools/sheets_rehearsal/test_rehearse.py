import json
import sqlite3
import unittest

from rehearse import (
    TARGETS, adapt_storage_source, check_projection, create_schema, load_fixture as load_source_fixture,
    rehearse, reject_duplicate_fields,
    snapshot, stage, validate_inventory,
)


def load_fixture():
    # These original lower-level projection tests also pin compatibility for format 1.
    return adapt_storage_source(load_source_fixture())[0]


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
        self.assertEqual({"Artikel", "Produktalias", "Preise", "Rezepte", "Zutaten", "Lager"},
                         {sheet for sheet, state in report["sheets"].items() if state["mapped"]})
        self.assertEqual(dict(zip(TARGETS, [2, 3, 2, 3, 1, 2, 3, 1])), report["target_rows"])
        self.assertEqual((2, 1, 199), (report["known_prices"], report["unknown_prices"],
                                       report["known_price_cents_checksum"]))
        self.assertEqual((2, 1), (report["known_ingredient_amounts"], report["unknown_ingredient_amounts"]))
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

    def test_recipe_versions_retain_exact_historical_products_unknowns_and_storage_is_unconfirmed(self):
        self.sheets["Rezepte"].reverse()
        self.sheets["Zutaten"].reverse()
        stage(self.db, self.sheets)
        versions = self.db.execute("SELECT id, recipeId, revision, yieldPortions, activeMinutes, totalMinutes, mealPrep "
                                   "FROM recipe_versions ORDER BY id").fetchall()
        self.assertEqual([("rv01", "r01", 1, 2000, 0, None, 0),
                          ("rv02", "r01", 2, 3000, 10, 20, 1)], versions)
        items = self.db.execute("SELECT recipeVersionId, position, productVersionId, amount, unit "
                                "FROM recipe_ingredients ORDER BY recipeVersionId, position").fetchall()
        self.assertEqual([("rv01", 0, "v01", 125000, "GRAM"),
                          ("rv02", 0, "v02", 200000, "GRAM"),
                          ("rv02", 1, "v03", None, "MILLILITRE")], items)
        self.assertEqual([("loc01", 0, None, None)],
                         self.db.execute("SELECT id, confirmed, usableCapacityMl, temperatureCelsius FROM storage_locations").fetchall())
        for table in ("operations", "batches", "stock_movements", "recipe_output_products"):
            self.assertEqual(0, self.db.execute(f"SELECT count(*) FROM {table}").fetchone()[0])

    def test_recipe_invalid_history_units_unknown_and_missing_rows_roll_back(self):
        variants = [
            ("Zutaten", 0, "recipe_version_key", "missing"),
            ("Zutaten", 0, "product_version_key", "missing"),
            ("Zutaten", 0, "product_version_key", "v02"),  # Later version than the recipe
            ("Zutaten", 0, "unit", "MILLILITRE"),
            ("Zutaten", 0, "amount_milliunits", 0),
            ("Zutaten", 0, "amount_milliunits", 1.5),
            ("Zutaten", 0, "position", 1),
            ("Rezepte", 0, "yield_milliportions", 0),
            ("Rezepte", 0, "recorded_at", 1500),
            ("Rezepte", 1, "active_minutes", 22),
            ("Rezepte", 1, "meal_prep", 1),
            ("Lager", 0, "label", ""),
        ]
        for sheet, position, field, value in variants:
            with self.subTest(sheet=sheet, field=field, value=value):
                fixture = load_fixture()
                fixture["sheets"][sheet][position][field] = value
                before = snapshot(self.db)
                with self.assertRaises(ValueError):
                    rehearse(self.db, fixture)
                self.assertEqual(before, snapshot(self.db))
        fixture = load_fixture()
        fixture["sheets"]["Zutaten"].pop(0)
        with self.assertRaisesRegex(ValueError, "contiguous positions"):
            rehearse(self.db, fixture)
        self.assertEqual(0, self.db.execute("SELECT count(*) FROM recipe_versions").fetchone()[0])

    def test_recipe_reconciliation_detects_changed_exact_version_or_null_amount(self):
        stage(self.db, self.sheets)
        for sql in (
            "UPDATE recipe_ingredients SET productVersionId='v02' WHERE recipeVersionId='rv01'",
            "UPDATE recipe_ingredients SET amount=0 WHERE productVersionId='v03'",
        ):
            with self.subTest(sql=sql):
                self.db.execute("SAVEPOINT recipe_test")
                self.db.execute(sql)
                with self.assertRaisesRegex(ValueError, "ingredient version/amount reconciliation"):
                    check_projection(self.db, self.sheets)
                self.db.execute("ROLLBACK TO recipe_test")
                self.db.execute("RELEASE recipe_test")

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
        for sheet in ("Artikel", "Produktalias", "Preise", "Rezepte", "Zutaten", "Lager"):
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

    def test_complete_history_requires_all_revisions_of_each_identity(self):
        before = snapshot(self.db)
        for sheet, index, revision in (("Artikel", 2, 2), ("Artikel", 1, 7),
                                       ("Rezepte", 0, 3), ("Rezepte", 1, 7)):
            with self.subTest(sheet=sheet, index=index, revision=revision):
                fixture = load_fixture()
                fixture["sheets"][sheet][index]["revision"] = revision
                with self.assertRaisesRegex(ValueError, "revision sequence"):
                    rehearse(self.db, fixture)
                self.assertEqual(before, snapshot(self.db))

    def test_product_cannot_change_its_base_unit_across_revisions(self):
        self.sheets["Artikel"][1]["base_unit"] = "MILLILITRE"
        self.sheets["Zutaten"][1]["unit"] = "MILLILITRE"
        before = snapshot(self.db)
        with self.assertRaisesRegex(ValueError, "product base unit"):
            rehearse(self.db, self.fixture)
        self.assertEqual(before, snapshot(self.db))

    def test_recipe_revision_cannot_predate_its_predecessor(self):
        self.sheets["Rezepte"][0]["recorded_at"] = 2600
        before = snapshot(self.db)
        with self.assertRaisesRegex(ValueError, "recipe revision predates"):
            rehearse(self.db, self.fixture)
        self.assertEqual(before, snapshot(self.db))

    def test_same_instant_recipe_revisions_and_portion_product_in_reverse_source_order(self):
        self.sheets["Rezepte"][0]["recorded_at"] = self.sheets["Rezepte"][1]["recorded_at"]
        for product in self.sheets["Artikel"][:2]:
            product["base_unit"] = "PORTION"
        for ingredient in self.sheets["Zutaten"][:2]:
            ingredient["unit"] = "PORTION"
        for sheet in ("Artikel", "Rezepte", "Zutaten"):
            self.sheets[sheet].reverse()
        report = rehearse(self.db, self.fixture)
        self.assertTrue(report["rollback_verified"])
        self.assertEqual(0, report["replay_writes"])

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

    def test_price_reconciliation_and_retry_reject_swapped_values_with_identical_sum(self):
        stage(self.db, self.sheets)
        self.db.execute("UPDATE price_observations SET totalCents = 199-totalCents")
        with self.assertRaisesRegex(ValueError, "Price observation reconciliation"):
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
