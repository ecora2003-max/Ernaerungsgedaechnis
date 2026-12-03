import copy
import json
import unittest

from source_shopping_prices import check_source_shopping_prices, example_shopping_prices


class ShoppingPriceTest(unittest.TestCase):
    def setUp(self):
        self.sheets = example_shopping_prices()

    def set_cell(self, sheet, row, field, value):
        source = self.sheets[sheet]
        source["rows"][row][source["headers"].index(field)] = value

    def test_existing_price_for_another_existing_version_is_rejected(self):
        self.assertEqual(1, check_source_shopping_prices(self.sheets)["linked_positions"])
        self.set_cell("Einkauf", 0, "Artikel_Version_ID", "1")
        before = copy.deepcopy(self.sheets)
        with self.assertRaisesRegex(ValueError, "Artikel_Version_ID: selected price belongs to a different version"):
            check_source_shopping_prices(self.sheets)
        self.assertEqual(before, self.sheets)
        self.set_cell("Einkauf", 0, "Preis_ID", "synthetic-price-B")
        self.assertEqual(1, check_source_shopping_prices(self.sheets)["linked_positions"])

    def test_shared_price_repeated_version_and_unpriced_position(self):
        self.set_cell("Preise", 1, "Artikel_Version_ID", "01")
        self.sheets["Einkauf"]["rows"].append(self.sheets["Einkauf"]["rows"][0].copy())
        self.set_cell("Einkauf", 2, "Position_ID", "synthetic-extra")
        self.set_cell("Einkauf", 1, "Artikel_Version_ID", "01")
        self.set_cell("Einkauf", 1, "Preis_ID", "")
        self.set_cell("Einkauf", 1, "Status", "synthetic-uninterpreted")
        self.set_cell("Preise", 1, "Preis_EUR", 0)
        self.sheets["Preise"]["rows"].reverse()
        before = copy.deepcopy(self.sheets)
        result = check_source_shopping_prices(self.sheets)
        self.assertEqual((2, 2, 1), (result["source_prices"], result["linked_positions"],
                                     result["positions_without_price_id"]))
        self.assertEqual(1, result["uninterpreted_nonempty_cells"]["Einkauf"]["Status"])
        self.assertEqual(1, result["uninterpreted_nonempty_cells"]["Preise"]["Preis_EUR"])
        self.assertNotIn("synthetic-", json.dumps(result))
        self.assertEqual(before, self.sheets)

    def test_missing_duplicate_or_nontext_keys(self):
        cases = [
            ("Einkauf", 0, "Preis_ID", "synthetic-missing"),
            ("Einkauf", 1, "Position_ID", "synthetic-line-1"),
            ("Preise", 1, "Preis_ID", "synthetic-price-A"),
            ("Einkauf", 0, "Preis_ID", " synthetic-price-A"),
            ("Preise", 0, "Artikel_Version_ID", 1),
            ("Einkauf", 1, "Artikel_Version_ID", None),
        ]
        for sheet, index, field, value in cases:
            with self.subTest(sheet=sheet, field=field, value=value):
                self.sheets = example_shopping_prices()
                self.set_cell(sheet, index, field, value)
                with self.assertRaises(ValueError) as error:
                    check_source_shopping_prices(self.sheets)
                self.assertNotIn("synthetic-", str(error.exception))

    def test_empty_sheets_require_both_original_ordered_headers(self):
        for source in self.sheets.values():
            source["rows"].clear()
        self.assertEqual(0, check_source_shopping_prices(self.sheets)["linked_positions"])
        for sheet, source in self.sheets.items():
            with self.subTest(sheet=sheet):
                source["headers"].reverse()
                with self.assertRaisesRegex(ValueError, "ordered headers"):
                    check_source_shopping_prices(self.sheets)
                source["headers"].reverse()

    def test_matching_price_and_position_can_share_a_missing_historical_version(self):
        self.sheets = example_shopping_prices(with_article_versions=True)
        self.sheets["Artikel"]["rows"].pop(0)  # Keep the other version of the same product.
        # The existing two-sheet view has no article index and preserves its report.
        legacy = check_source_shopping_prices(self.sheets)
        self.assertEqual(1, legacy["linked_positions"])
        self.assertNotIn("source_article_versions", legacy)
        with self.assertRaisesRegex(ValueError, "Preise.Artikel_Version_ID: reference absent from Artikel"):
            check_source_shopping_prices(self.sheets, with_article_versions=True)

    def test_unselected_price_and_unpriced_position_each_require_an_article(self):
        for sheet in ("Preise", "Einkauf"):
            with self.subTest(sheet=sheet):
                self.sheets = example_shopping_prices(with_article_versions=True)
                self.set_cell(sheet, 1, "Artikel_Version_ID", "synthetic-absent")
                with self.assertRaisesRegex(ValueError, f"{sheet}.Artikel_Version_ID: reference absent from Artikel"):
                    check_source_shopping_prices(self.sheets, with_article_versions=True)

    def test_article_versions_preserve_history_missing_price_and_input_order(self):
        self.sheets = example_shopping_prices(with_article_versions=True)
        report = check_source_shopping_prices(self.sheets, with_article_versions=True)
        self.assertEqual(2, report["source_article_versions"])
        self.assertEqual(1, report["linked_positions"])
        self.assertEqual(1, report["positions_without_price_id"])
        self.assertEqual(2, report["uninterpreted_nonempty_cells"]["Artikel"]["Name"])
        self.assertNotIn("synthetic-", json.dumps(report))
        for source in self.sheets.values():
            source["rows"].reverse()
        before = copy.deepcopy(self.sheets)
        for _ in range(2):
            self.assertEqual(report, check_source_shopping_prices(self.sheets, with_article_versions=True))
        self.assertEqual(before, self.sheets)

    def test_three_sheet_mode_requires_the_original_article_header(self):
        with self.assertRaisesRegex(ValueError, "Artikel: expected verified ordered headers"):
            check_source_shopping_prices(self.sheets, with_article_versions=True)
        self.sheets = example_shopping_prices(with_article_versions=True)
        for source in self.sheets.values():
            source["rows"].clear()
        report = check_source_shopping_prices(self.sheets, with_article_versions=True)
        self.assertEqual(0, report["source_article_versions"])
        self.sheets["Artikel"]["headers"].reverse()
        with self.assertRaisesRegex(ValueError, "Artikel: expected verified ordered headers"):
            check_source_shopping_prices(self.sheets, with_article_versions=True)

    def test_ambiguous_or_malformed_article_versions(self):
        for value in ("01", None, 1, " 1"):
            with self.subTest(value=value):
                self.sheets = example_shopping_prices(with_article_versions=True)
                self.set_cell("Artikel", 1, "Artikel_Version_ID", value)
                with self.assertRaisesRegex(ValueError, "Artikel.Artikel_Version_ID"):
                    check_source_shopping_prices(self.sheets, with_article_versions=True)
