import tempfile
from pathlib import Path
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

import check_junit_xml as check


MIGRATION = "de.ernaehrung.demo.DatabaseMigrationTest"
OTHER = "example.HostTest"


class JunitAuditTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.count = patch.object(check, "MIN_HOST_CASES", 4)
        self.count.start()
        self.addCleanup(self.count.stop)
        self.required = {(OTHER, "ordinary")}

    def fixture(self, version_ids=(1, 2, 3), other_ids=("ordinary",), failure=None):
        for cls, names in ((MIGRATION, tuple(f"upgradeFromPublishedV{v}PreservesOldRows" for v in version_ids)),
                           (OTHER, other_ids)):
            root = ET.Element("testsuite", {"name": cls, "tests": str(len(names)),
                                            "failures": "0", "errors": "0", "skipped": "0"})
            for name in names:
                node = ET.SubElement(root, "testcase", {"classname": cls, "name": name})
                if failure == name:
                    ET.SubElement(node, "failure")
            ET.ElementTree(root).write(self.root / f"TEST-{cls}.xml")

    def audit(self):
        return check.audit(self.root, 4, self.required)

    def test_exact_historical_set(self):
        self.fixture()
        self.assertEqual(4, self.audit()["tests"])
        self.fixture(other_ids=("ordinary", "extra"))
        self.assertEqual(5, self.audit()["tests"])

    def test_missing_migration_not_replaced_by_unrelated_test(self):
        self.fixture((1, 3), ("ordinary", "more"))
        with self.assertRaisesRegex(ValueError, r"missing=\[2\]"):
            self.audit()

    def test_duplicate_or_unexpected_version_rejected(self):
        for versions, text in (((1, 1, 3), "duplicate"), ((1, 2, 4), "unexpected")):
            self.fixture(versions)
            with self.subTest(versions=versions), self.assertRaisesRegex(ValueError, text):
                self.audit()

    def test_duplicate_identity_and_stray_failure_rejected(self):
        self.fixture(other_ids=("ordinary", "ordinary"))
        with self.assertRaisesRegex(ValueError, "duplicate"):
            self.audit()
        self.fixture(failure="ordinary")
        with self.assertRaisesRegex(ValueError, "failures count mismatch"):
            self.audit()

    def test_replacing_historical_case_and_blank_id_rejected(self):
        self.fixture(other_ids=("newlyInventedCase",))
        with self.assertRaisesRegex(ValueError, "required historical or mandatory new host identities missing"):
            self.audit()
        self.fixture(other_ids=(" ",))
        with self.assertRaisesRegex(ValueError, "empty, mismatched or duplicate"):
            self.audit()

    def test_nested_suite_and_wrong_class_rejected(self):
        self.fixture()
        path = self.root / f"TEST-{OTHER}.xml"
        root = ET.parse(path).getroot()
        ET.SubElement(root, "testsuite")
        ET.ElementTree(root).write(path)
        with self.assertRaisesRegex(ValueError, "nested JUnit suite"):
            self.audit()
        self.fixture()
        root = ET.parse(path).getroot()
        root.find("testcase").set("classname", "wrong.Class")
        ET.ElementTree(root).write(path)
        with self.assertRaisesRegex(ValueError, "mismatched"):
            self.audit()

    def test_schema21_requires_exact_new_migration_and_all_new_regressions(self):
        # This small runner's setUp patches the historical minimum; use the authentic
        # baseline and mandatory manifest to verify the production requirement itself.
        with patch.object(check, "MIN_HOST_CASES", 1119):
            earlier = check.required_host_cases(20)
            later = check.required_host_cases(21)
        self.assertEqual(27, len(later - earlier))
        exact_migration = (MIGRATION, "upgradeFromPublishedV20PreservesSelfLinkedMealsAllocationsAndOriginalRetryAfterRollback")
        self.assertIn(exact_migration, later)
        self.assertIn(("de.ernaehrung.demo.BackupRoomTest",
                       "unidentifiedMealArchiveRequiresItsOwnOperationAndNoAllocationMovementOrPlanLink"), later)
        self.fixture((1, 2, 3), ("ordinary",))
        with self.assertRaisesRegex(ValueError, "mandatory new host identities missing"):
            check.audit(self.root, 4, self.required | {exact_migration})

    def test_nested_failure_or_duplicate_outcome_not_hidden_by_output(self):
        self.fixture()
        path = self.root / f"TEST-{OTHER}.xml"
        tree = ET.parse(path)
        node = tree.getroot().find("testcase")
        ET.SubElement(ET.SubElement(node, "system-out"), "failure")
        tree.write(path)
        with self.assertRaisesRegex(ValueError, "unexpected testcase content"):
            self.audit()
        self.fixture()
        tree = ET.parse(path)
        node = tree.getroot().find("testcase")
        ET.SubElement(node, "failure")
        ET.SubElement(node, "failure")
        tree.write(path)
        with self.assertRaisesRegex(ValueError, "conflicting testcase outcomes"):
            self.audit()
