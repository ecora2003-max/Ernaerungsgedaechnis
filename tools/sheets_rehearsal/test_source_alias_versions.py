import copy
import json
import unittest

from source_alias_versions import check_source_alias_versions, example_alias_versions


class AliasVersionTest(unittest.TestCase):
    def setUp(self):
        self.sheets = example_alias_versions()

    def set_cell(self, sheet, row, field, value):
        source = self.sheets[sheet]
        source["rows"][row][source["headers"].index(field)] = value

    def test_explicit_historical_version_is_required_even_if_another_exists(self):
        result = check_source_alias_versions(self.sheets)
        self.assertEqual(2, result["source_products"])
        self.assertEqual(3, result["source_article_versions"])
        self.assertEqual(2, result["aliases_with_version_id"])
        self.assertEqual(1, result["aliases_without_version_id"])

        # Keep the second version of product 01; its alias still names the first.
        self.sheets["Artikel"]["rows"].pop(0)
        with self.assertRaisesRegex(ValueError, "Produktalias.Artikel_Version_ID"):
            check_source_alias_versions(self.sheets)

    def test_mismatched_known_components_under_identical_names(self):
        self.set_cell("Produktalias", 0, "Produkt_ID", "1")
        with self.assertRaisesRegex(ValueError, "Produktalias.Artikel_Version_ID"):
            check_source_alias_versions(self.sheets)

    def test_optional_version_requires_a_known_product_and_is_never_inferred(self):
        for empty in (None, ""):
            with self.subTest(empty=empty):
                self.set_cell("Produktalias", 2, "Artikel_Version_ID", empty)
                self.set_cell("Produktalias", 2, "Produkt_ID", "1")
                self.assertEqual(1, check_source_alias_versions(self.sheets)["aliases_without_version_id"])
                self.set_cell("Produktalias", 2, "Produkt_ID", "absent")
                with self.assertRaisesRegex(ValueError, "Produktalias.Produkt_ID"):
                    check_source_alias_versions(self.sheets)

    def test_duplicate_and_ambiguous_article_versions(self):
        for other_product in ("01", "1"):
            with self.subTest(other_product=other_product):
                source = copy.deepcopy(self.sheets)
                articles = source["Artikel"]
                duplicate = articles["rows"][0].copy()
                duplicate[articles["headers"].index("Produkt_ID")] = other_product
                articles["rows"].append(duplicate)
                with self.assertRaisesRegex(ValueError, "Artikel.Artikel_Version_ID: duplicate"):
                    check_source_alias_versions(source)

    def test_duplicate_alias_unknown_or_malformed_keys(self):
        cases = (("Produktalias", 1, "Alias_ID", "synthetic-A"),
                 ("Produktalias", 0, "Produkt_ID", "unknown"),
                 ("Produktalias", 0, "Artikel_Version_ID", "unknown"),
                 ("Produktalias", 0, "Artikel_Version_ID", 1),
                 ("Produktalias", 0, "Artikel_Version_ID", " 01"),
                 ("Artikel", 0, "Produkt_ID", None),
                 ("Artikel", 0, "Artikel_Version_ID", ""))
        for sheet, row, field, value in cases:
            with self.subTest(sheet=sheet, field=field, value=value):
                self.sheets = example_alias_versions()
                self.set_cell(sheet, row, field, value)
                with self.assertRaises(ValueError):
                    check_source_alias_versions(self.sheets)

    def test_repeated_reordered_rows_and_uninterpreted_cells(self):
        aliases = self.sheets["Produktalias"]["rows"]
        aliases.append(aliases[0].copy())
        self.set_cell("Produktalias", 3, "Alias_ID", "synthetic-D")
        for field in ("Zuordnung_Status", "Konflikt", "Stand"):
            self.set_cell("Produktalias", 0, field, "opaque-value")
        before = copy.deepcopy(self.sheets)
        report = check_source_alias_versions(self.sheets)
        self.assertEqual(report, check_source_alias_versions(self.sheets))
        self.assertEqual(before, self.sheets)
        for payload in self.sheets.values():
            payload["rows"].reverse()
        reordered = copy.deepcopy(self.sheets)
        self.assertEqual(report, check_source_alias_versions(self.sheets))
        self.assertEqual(reordered, self.sheets)
        self.assertEqual(3, report["aliases_with_version_id"])
        for field in ("Zuordnung_Status", "Konflikt", "Stand"):
            self.assertEqual(1, report["uninterpreted_nonempty_cells"]["Produktalias"][field])
        for private_value in ("opaque-value", "synthetic-A", "synthetic-product-name"):
            self.assertNotIn(private_value, json.dumps(report))

    def test_ordered_headers_required_even_for_empty_sheets(self):
        for payload in self.sheets.values():
            payload["rows"].clear()
        self.assertEqual(0, check_source_alias_versions(self.sheets)["aliases_with_version_id"])
        for name, payload in self.sheets.items():
            with self.subTest(name=name):
                payload["headers"].reverse()
                with self.assertRaisesRegex(ValueError, "ordered headers"):
                    check_source_alias_versions(self.sheets)
                payload["headers"].reverse()
