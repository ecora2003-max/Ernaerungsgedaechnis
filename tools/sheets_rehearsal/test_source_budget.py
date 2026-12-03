import copy
import json
import sqlite3
import subprocess
import sys
import unittest
from contextlib import closing
from unittest.mock import patch

import rehearse


def budget_fixture():
    fixture = rehearse.load_fixture()
    headers = rehearse.load_source_headers()
    fixture["format"] = "EG synthetic rehearsal 6"
    fixture["sheets"].update(rehearse.example_event_sheets(headers))
    fixture["sheets"].update(rehearse.example_plan_sheets(headers))
    fixture["sheets"].update(rehearse.example_stock_sheets(headers))
    fields = headers["Budget"]
    records = [{"Budget_ID": key, "Von": "2024-02-29", "Bis": end}
               for key, end in (("1", "2024-03-01"), ("01", "2024-02-29"))]
    fixture["sheets"]["Budget"] = {"headers": fields, "rows": [[row.get(field) for field in fields] for row in records]}
    return fixture


class SourceBudgetTest(unittest.TestCase):
    def test_exact_unconfirmed_periods_replay_and_full_rollback(self):
        stage_row = rehearse.stage_row
        for version in (20, 21):
            with self.subTest(version=version), closing(sqlite3.connect(":memory:")) as db:
                rehearse.create_schema(db, version)
                db.execute("INSERT INTO operations VALUES ('control','TEST','untouched',100,'control-result')")
                before = rehearse.snapshot(db)
                fixture = budget_fixture()
                original = copy.deepcopy(fixture)
                observed = []

                def observe_budget(db, table, **row):
                    stage_row(db, table, **row)
                    if table == "budgets":
                        actual = db.execute("SELECT * FROM budgets WHERE id = ?", (row["id"],)).fetchone()
                        self.assertEqual(before["operations"], rehearse.snapshot(db)["operations"])
                        observed.append(actual)

                with patch.object(rehearse, "stage_row", observe_budget):
                    report = rehearse.rehearse(db, fixture)
                expected = [("1", "2024-02-29", "2024-03-01", None, "UNKNOWN", None, None, None, None, None, None),
                            ("01", "2024-02-29", "2024-02-29", None, "UNKNOWN", None, None, None, None, None, None)]
                self.assertEqual(expected * 2, observed)
                self.assertEqual({"rows": 2, "mapped": True}, report["sheets"]["Budget"])
                self.assertEqual(2, report["target_rows"]["budgets"])
                self.assertEqual(0, report["replay_writes"])
                self.assertTrue(report["rollback_verified"])
                self.assertEqual(original, fixture)
                self.assertEqual(before, rehearse.snapshot(db))

    def test_invalid_budget_rows_fail_before_staging(self):
        for field, value in (("Budget_ID", " 1"), ("Budget_ID", "01"), ("Von", "2024-02-30"),
                             ("Von", "20240229"), ("Bis", "2024-02-28"), ("Bis", None),
                             ("Obergrenze_EUR", 0), ("Verbindlich", False), ("Ist_Ausgaben_EUR", 0),
                             ("Offene_Einkaeufe_EUR", "0"), ("Rest_nach_Plan_EUR", 0),
                             ("Konflikt", " "), ("Quelle", "Synthetische Quelle")):
            with self.subTest(field=field, value=value), closing(sqlite3.connect(":memory:")) as db:
                rehearse.create_schema(db)
                fixture = budget_fixture()
                payload = fixture["sheets"]["Budget"]
                payload["rows"][0][payload["headers"].index(field)] = value
                before = rehearse.snapshot(db)
                with patch.object(rehearse, "stage") as stage:
                    with self.assertRaisesRegex(ValueError, "Budget"):
                        rehearse.rehearse(db, fixture)
                    stage.assert_not_called()
                self.assertEqual(before, rehearse.snapshot(db))

    def test_empty_budget_still_requires_exact_header_order(self):
        with closing(sqlite3.connect(":memory:")) as db:
            rehearse.create_schema(db)
            fixture = budget_fixture()
            payload = fixture["sheets"]["Budget"]
            payload["rows"] = []
            report = rehearse.rehearse(db, fixture)
            self.assertEqual({"rows": 0, "mapped": True}, report["sheets"]["Budget"])
            payload["headers"][:2] = reversed(payload["headers"][:2])
            with self.assertRaisesRegex(ValueError, "Budget.*ordered headers"):
                rehearse.rehearse(db, fixture)

    def test_wrong_projected_budget_row_is_rejected_and_rolled_back(self):
        stage_row = rehearse.stage_row

        def substitute_budget_amount(db, table, **row):
            if table == "budgets":
                row["amountCents"] = 0
            stage_row(db, table, **row)

        for version in (20, 21):
            with self.subTest(version=version), closing(sqlite3.connect(":memory:")) as db:
                rehearse.create_schema(db, version)
                before = rehearse.snapshot(db)
                with patch.object(rehearse, "stage_row", substitute_budget_amount):
                    with self.assertRaisesRegex(ValueError, "Budget.*reconciliation"):
                        rehearse.rehearse(db, budget_fixture())
                self.assertEqual(before, rehearse.snapshot(db))

    def test_legacy_rehearsal_cannot_stage_a_budget(self):
        stage = rehearse.stage

        def insert_budget(db, sheets):
            stage(db, sheets)
            db.execute("INSERT INTO budgets (id, startsOn, endsOn, quality) VALUES ('01','2024-02-29','2024-02-29','UNKNOWN')")

        for flag in (None, "--source-event-links", "--source-plan-links", "--source-stock-links", "--source-budget"):
            with self.subTest(flag=flag):
                args = [sys.executable, str(rehearse.HERE / "rehearse.py")]
                if flag:
                    args.append(flag)
                report = json.loads(subprocess.check_output(args))
                self.assertEqual(flag == "--source-budget", report["sheets"]["Budget"]["mapped"])
                self.assertEqual(flag == "--source-budget", "budgets" in report["target_rows"])

        with closing(sqlite3.connect(":memory:")) as db:
            rehearse.create_schema(db)
            before = rehearse.snapshot(db)
            with patch.object(rehearse, "stage", insert_budget):
                with self.assertRaisesRegex(ValueError, "outside catalogue projection: budgets"):
                    rehearse.rehearse(db, rehearse.load_fixture())
            self.assertEqual(before, rehearse.snapshot(db))
