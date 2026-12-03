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
