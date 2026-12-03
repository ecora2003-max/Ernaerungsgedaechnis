"""Run the same synthetic projection against both exact exported Room schemas."""

import sqlite3
import unittest

from rehearse import create_schema, load_fixture, rehearse, room_schema, snapshot


class ProjectionSchema21(unittest.TestCase):
    def test_historical_and_current_exports_produce_same_result_and_rollback(self):
        reports = []
        for version in (20, 21):
            with self.subTest(version=version):
                db = sqlite3.connect(":memory:")
                try:
                    create_schema(db, version)
                    self.assertEqual(version, room_schema(db))
                    db.execute("INSERT INTO operations VALUES ('control','TEST','unchanged',100,'control-result')")
                    before = snapshot(db)
                    report = rehearse(db, load_fixture())
                    self.assertEqual(version, report.pop("room_schema"))
                    reports.append(report)
                    self.assertTrue(report["rollback_verified"])
                    self.assertEqual(0, report["replay_writes"])
                    self.assertEqual(before, snapshot(db))
                    self.assertEqual([], db.execute("PRAGMA foreign_key_check").fetchall())
                finally:
                    db.close()
        self.assertEqual(reports[0], reports[1])

    def test_mismatched_version_identity_is_not_reported_as_current(self):
        db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        create_schema(db, 20)
        db.execute("PRAGMA user_version = 21")
        before = snapshot(db)
        with self.assertRaisesRegex(ValueError, "identity"):
            rehearse(db, load_fixture())
        self.assertEqual(before, snapshot(db))
