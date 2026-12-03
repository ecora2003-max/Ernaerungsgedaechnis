"""Only synthetic cells are used beneath the published column names."""
from copy import deepcopy
import json
import sqlite3
import subprocess
import sys
import unittest

from rehearse import HERE, create_schema, load_fixture, rehearse, snapshot


class SourceEventLinksTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        create_schema(self.db)
        self.db.execute("INSERT INTO operations VALUES ('control','TEST','unchanged',100,'control-result')")
        self.before = snapshot(self.db)
        self.fixture = load_fixture()
        self.fixture["format"] = "EG synthetic rehearsal 3"
        self.headers = json.loads((HERE / "source_headers.json").read_text())
        self.sheets = self.fixture["sheets"]
        for sheet in ("Vorgaenge", "Bonpositionen"):
            self.sheets[sheet] = {"headers": self.headers[sheet].copy(), "rows": []}
        self.add("Vorgaenge", Vorgang_ID="test-event-a", Original_Kurztext="synthetic private marker")
        self.add("Vorgaenge", Vorgang_ID="test-event-b")
        self.add("Bonpositionen", Position_ID="test-line-1", Vorgang_ID="test-event-a", Bon_ID="test-receipt",
                 Bontext_Original="synthetic receipt marker")
        self.add("Bonpositionen", Position_ID="test-line-2", Vorgang_ID="test-event-a", Bon_ID="test-receipt")

    def add(self, sheet, **values):
        self.sheets[sheet]["rows"].append([values.get(key) for key in self.headers[sheet]])

    def rejected(self, fixture, reason):
        previously_written = self.db.total_changes
        with self.assertRaisesRegex(ValueError, reason) as failure:
            rehearse(self.db, fixture)
        self.assertNotIn("test-", str(failure.exception))
        self.assertEqual(previously_written, self.db.total_changes)
        self.assertEqual(self.before, snapshot(self.db))

    def test_multiple_positions_one_event_separate_from_room_and_no_source_values_reported(self):
        original = deepcopy(self.fixture)
        report = rehearse(self.db, self.fixture)
        self.assertEqual(self.before, snapshot(self.db))
        self.assertEqual(original, self.fixture)
        self.assertEqual({"rows": 2, "mapped": False}, report["sheets"]["Vorgaenge"])
        self.assertEqual({"rows": 2, "mapped": False}, report["sheets"]["Bonpositionen"])
        links = report["source_event_links"]
        self.assertEqual("f3e9c9fa6fbe32ec70f073b8daccba5450f1a5f25c8b03884c4308a59a957d86",
                         links["source_headers_sha256"])
        self.assertEqual(1, links["uninterpreted_nonempty_cells"]["Vorgaenge"]["Original_Kurztext"])
        self.assertEqual(2, links["uninterpreted_nonempty_cells"]["Bonpositionen"]["Bon_ID"])
        self.assertEqual(2, links["linked_positions"])
        self.assertEqual(1, links["referenced_events"])
        self.assertEqual(1, links["unreferenced_events"])
        self.assertEqual(1, links["events_with_multiple_positions"])
        self.assertIn("source_lager", report)
        self.assertEqual(0, report["replay_writes"])
        self.assertTrue(report["rollback_verified"])
        printed = json.dumps(report)
        for value in ("test-event", "test-line", "test-receipt", "synthetic private marker", "synthetic receipt marker"):
            self.assertNotIn(value, printed)
        for name in ("Vorgaenge", "Bonpositionen"):
            self.sheets[name]["rows"].reverse()
        self.assertEqual(report, rehearse(self.db, self.fixture))

    def test_duplicate_ids_in_either_source_rejected_even_when_identical(self):
        for sheet in ("Vorgaenge", "Bonpositionen"):
            with self.subTest(sheet=sheet):
                sample = deepcopy(self.fixture)
                rows = sample["sheets"][sheet]["rows"]
                rows.append(rows[0].copy())
                self.rejected(sample, sheet + ".*duplicate")

    def test_missing_padded_numeric_and_orphan_keys_are_never_inferred_from_other_ids(self):
        for sheet, col in (("Vorgaenge", "Vorgang_ID"), ("Bonpositionen", "Position_ID"), ("Bonpositionen", "Vorgang_ID")):
            for invalid in (None, "", " test-event-a", 0, True):
                with self.subTest(sheet=sheet, col=col, invalid=invalid):
                    sample = deepcopy(self.fixture)
                    sample["sheets"][sheet]["rows"][0][self.headers[sheet].index(col)] = invalid
                    self.rejected(sample, sheet + ".*" + col)
        self.sheets["Bonpositionen"]["rows"][0][self.headers["Bonpositionen"].index("Vorgang_ID")] = "control"
        self.rejected(self.fixture, "Bonpositionen.*Vorgang_ID.*unresolved")

    def test_unknown_status_and_relationships_require_review_even_for_zero_or_false(self):
        for sheet, fields in (("Vorgaenge", ("Typ", "Status", "Wirksam", "Duplikat", "Bezug_ID")),
                              ("Bonpositionen", ("Zuordnung_Status", "Buchungsstatus", "Belegdatum_Status", "Konflikt", "Bewegung_ID"))):
            for field in fields:
                for unknown in (False, 0, "synthetic status"):
                    with self.subTest(sheet=sheet, field=field, unknown=unknown):
                        sample = deepcopy(self.fixture)
                        sample["sheets"][sheet]["rows"][0][self.headers[sheet].index(field)] = unknown
                        self.rejected(sample, sheet + ".*" + field + ".*unresolved")

    def test_empty_headers_still_checked_and_malformed_cells_fail_closed(self):
        for sheet in ("Vorgaenge", "Bonpositionen"):
            with self.subTest(sheet=sheet):
                sample = deepcopy(self.fixture)
                target = sample["sheets"][sheet]
                target["rows"] = []
                target["headers"].reverse()
                self.rejected(sample, sheet + ".*headers")
                for cells in ([None], [None] * (len(self.headers[sheet]) + 1),
                              [{}] + [None] * (len(self.headers[sheet]) - 1)):
                    target["headers"] = self.headers[sheet].copy()
                    target["rows"] = [cells]
                    self.rejected(sample, sheet + ".*cells")
        for sheet in ("Vorgaenge", "Bonpositionen"):
            self.sheets[sheet]["rows"].clear()
        links = rehearse(self.db, self.fixture)["source_event_links"]
        self.assertEqual(0, links["linked_positions"])
        self.assertEqual(0, links["referenced_events"])

    def test_explicit_cli_runs_a_synthetic_example_and_default_is_compatible(self):
        for options, expected in (([], "EG synthetic rehearsal 2"), (["--source-event-links"], "EG synthetic rehearsal 3")):
            with self.subTest(options=options):
                report = json.loads(subprocess.check_output([sys.executable, str(HERE / "rehearse.py"), *options]))
                self.assertEqual(expected, report["format"])
                self.assertEqual(bool(options), "source_event_links" in report)
                if options:
                    self.assertGreater(report["source_event_links"]["linked_positions"], 1)
