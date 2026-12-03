import copy
import json
import unittest

from source_ingredient_versions import check_source_ingredient_versions, example_ingredient_versions


class IngredientVersionTest(unittest.TestCase):
    def setUp(self):
        self.sheets = example_ingredient_versions()

    def set_cell(self, sheet, row, field, value):
        source = self.sheets[sheet]
        source["rows"][row][source["headers"].index(field)] = value

    def test_keys_known_only_in_the_other_sheet(self):
        for field, wrong_version, target in (("Rezept_Version_ID", "1", "Rezepte"),
                                             ("Artikel_Version_ID", "01", "Artikel")):
            with self.subTest(field=field):
                self.sheets = example_ingredient_versions()
                self.set_cell("Zutaten", 0, field, wrong_version)
                before = copy.deepcopy(self.sheets)
                with self.assertRaisesRegex(ValueError, f"Zutaten.{field}: reference absent from {target}"):
                    check_source_ingredient_versions(self.sheets)
                self.assertEqual(before, self.sheets)

    def test_two_namespaces_same_key_and_repeated_ingredients(self):
        self.set_cell("Artikel", 0, "Name", "opaque-label")
        self.set_cell("Rezepte", 0, "Name", "opaque-label")
        self.set_cell("Zutaten", 1, "Geplante_Menge", 0)
        source = self.sheets["Zutaten"]
        source["rows"].append(source["rows"][0].copy())
        self.set_cell("Zutaten", 2, "Zutaten_ID", "synthetic-line-3")
        for sheet in self.sheets.values():
            sheet["rows"].reverse()
        before = copy.deepcopy(self.sheets)
        result = check_source_ingredient_versions(self.sheets)
        self.assertEqual((2, 2, 3), (result["source_recipe_versions"], result["source_article_versions"],
                                     result["linked_ingredients"]))
        for sheet, field in (("Rezepte", "Name"), ("Artikel", "Name"), ("Zutaten", "Geplante_Menge")):
            self.assertEqual(1, result["uninterpreted_nonempty_cells"][sheet][field])
        for value in ("opaque-label", "shared", "synthetic-line"):
            self.assertNotIn(value, json.dumps(result))
        self.assertEqual(before, self.sheets)

    def test_unknown_padded_numeric_or_duplicate_keys(self):
        cases = (("Zutaten", 0, "Rezept_Version_ID", "unlisted"),
                 ("Zutaten", 0, "Artikel_Version_ID", 1),
                 ("Rezepte", 0, "Rezept_Version_ID", " 01"),
                 ("Artikel", 1, "Artikel_Version_ID", "1"),
                 ("Zutaten", 1, "Zutaten_ID", "synthetic-line-1"))
        for sheet, index, field, value in cases:
            with self.subTest(sheet=sheet, field=field):
                self.sheets = example_ingredient_versions()
                self.set_cell(sheet, index, field, value)
                with self.assertRaises(ValueError):
                    check_source_ingredient_versions(self.sheets)

    def test_empty_sheets_still_require_each_ordered_source_header(self):
        for payload in self.sheets.values():
            payload["rows"].clear()
        self.assertEqual(0, check_source_ingredient_versions(self.sheets)["linked_ingredients"])
        for name, payload in self.sheets.items():
            with self.subTest(name=name):
                payload["headers"].reverse()
                with self.assertRaisesRegex(ValueError, "ordered headers"):
                    check_source_ingredient_versions(self.sheets)
                payload["headers"].reverse()
