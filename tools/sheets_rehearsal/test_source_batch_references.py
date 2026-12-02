from copy import deepcopy
import json
import subprocess
import sys
import unittest

from rehearse import HERE
from source_batch_references import check_source_batch_references, example_batch_references


class SourceBatchReferencesTest(unittest.TestCase):
    def setUp(self):
        self.sheets = example_batch_references()

    def set_cell(self, sheet, row, field, value):
        source = self.sheets[sheet]
        source["rows"][row][source["headers"].index(field)] = value

    def assert_rejected(self, message):
        before = deepcopy(self.sheets)
        with self.assertRaisesRegex(ValueError, message) as error:
            check_source_batch_references(self.sheets)
        self.assertNotIn("synthetic-", str(error.exception))
        self.assertEqual(before, self.sheets)

    def test_exact_references_survive_same_names_repeated_targets_and_independent_reordering(self):
        before = deepcopy(self.sheets)
        report = check_source_batch_references(self.sheets)
        self.assertEqual(4, report["source_batches"])
        self.assertEqual(2, report["source_article_versions"])
        self.assertEqual(2, report["source_storage_locations"])
        self.assertEqual(3, report["batches_with_article_reference"])
        self.assertEqual(3, report["batches_with_storage_reference"])
        self.assertEqual(1, report["blank_article_references"])
        self.assertEqual(1, report["blank_storage_references"])
        unused = report["uninterpreted_nonempty_cells"]
        self.assertEqual(2, unused["Artikel"]["Name"])
        self.assertEqual(2, unused["Lager"]["Name"])
        self.assertEqual(1, unused["Chargen"]["Bestand"])
        self.assertEqual(1, unused["Chargen"]["Freigabe"])
        self.assertNotIn("synthetic", json.dumps(report))
        self.assertEqual(before, self.sheets)
        for sheet in self.sheets.values():
            sheet["rows"].reverse()
            self.assertEqual(report, check_source_batch_references(self.sheets))

    def test_same_name_and_shorter_numeric_text_cannot_replace_removed_target(self):
        for target, row, field in (("Artikel", 0, "Artikel_Version_ID"), ("Lager", 1, "Lager_ID")):
            with self.subTest(target=target):
                self.sheets = example_batch_references()
                self.sheets[target]["rows"].pop(row)
                self.assert_rejected(rf"Chargen\.{field}: reference absent from {target}")

    def test_reference_must_exist_in_its_own_sheet(self):
        for target, field, value in (("Artikel", "Artikel_Version_ID", "001"), ("Lager", "Lager_ID", "01")):
            for wrong_key in (value, "synthetic-orphan"):
                with self.subTest(target=target, wrong_key=wrong_key):
                    self.sheets = example_batch_references()
                    self.set_cell("Chargen", 0, field, wrong_key)
                    self.assert_rejected(rf"Chargen\.{field}: reference absent from {target}")

    def test_duplicate_identities_make_the_synthetic_subset_invalid(self):
        for sheet, field in (("Artikel", "Artikel_Version_ID"), ("Lager", "Lager_ID"), ("Chargen", "Charge_ID")):
            with self.subTest(sheet=sheet):
                self.sheets = example_batch_references()
                self.sheets[sheet]["rows"].append(self.sheets[sheet]["rows"][0].copy())
                self.assert_rejected(rf"{sheet}\.{field}: duplicate source key")

    def test_blanks_and_nontext_keys_are_distinct(self):
        for field in ("Artikel_Version_ID", "Lager_ID"):
            for value in (0, False, 1, " 1", " "):
                with self.subTest(field=field, value=value):
                    self.sheets = example_batch_references()
                    self.set_cell("Chargen", 0, field, value)
                    self.assert_rejected(rf"Chargen\.{field}: missing or invalid source key")
        for sheet, field in (("Artikel", "Artikel_Version_ID"), ("Lager", "Lager_ID"), ("Chargen", "Charge_ID")):
            with self.subTest(sheet=sheet):
                self.sheets = example_batch_references()
                self.set_cell(sheet, 0, field, None)
                self.assert_rejected(rf"{sheet}\.{field}: missing or invalid source key")

    def test_empty_sheets_require_the_reviewed_column_order(self):
        for sheet in self.sheets.values():
            sheet["rows"].clear()
        self.assertEqual(0, check_source_batch_references(self.sheets)["source_batches"])
        empty_sheets = deepcopy(self.sheets)
        for sheet in empty_sheets:
            with self.subTest(sheet=sheet):
                self.sheets = deepcopy(empty_sheets)
                self.sheets[sheet]["headers"].reverse()
                self.assert_rejected(rf"{sheet}: expected verified ordered headers")

    def test_standalone_command_uses_the_synthetic_example(self):
        output = subprocess.check_output([sys.executable, str(HERE / "source_batch_references.py")])
        self.assertEqual(check_source_batch_references(self.sheets), json.loads(output))
