"""The triangle can disagree even when every individual synthetic key exists."""
from copy import deepcopy
import json
import sqlite3
import subprocess
import sys
import unittest

from rehearse import HERE, create_schema, load_fixture, load_source_headers, rehearse, snapshot
from source_event_links import example_event_sheets
from source_plan_links import example_plan_sheets


class SourceStockLinksTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(':memory:')
        self.addCleanup(self.db.close)
        create_schema(self.db)
        self.db.execute("INSERT INTO operations VALUES ('control','TEST','unchanged',100,'result')")
        self.before = snapshot(self.db)
        self.head = load_source_headers()
        self.fixture = load_fixture()
        self.fixture['format'] = 'EG synthetic rehearsal 5'
        self.sheets = self.fixture['sheets']
        self.sheets.update(example_event_sheets(self.head))
        self.sheets.update(example_plan_sheets(self.head))
        for sheet in ('Chargen', 'Bewegungen', 'Verzehr'):
            self.sheets[sheet] = {'headers': self.head[sheet].copy(), 'rows': []}
        self.add('Chargen', Charge_ID='sample-01', Bestand=0, Notiz='sample-marker')
        self.add('Chargen', Charge_ID='sample-1')
        self.add('Bewegungen', Bewegung_ID='sample-m1', Charge_ID='sample-01', Verzehr_ID='sample-v1')
        self.add('Bewegungen', Bewegung_ID='sample-m2', Charge_ID='sample-1', Menge_signiert='uninterpreted')
        self.add('Bewegungen', Bewegung_ID='sample-other', Charge_ID='sample-1')
        self.add('Verzehr', Verzehr_ID='sample-v1', Bewegung_ID='sample-m1', Charge_ID='sample-01', Wirksam=False)
        self.add('Verzehr', Verzehr_ID='sample-v2', Bewegung_ID='sample-m2', Charge_ID='sample-1')

    def add(self, sheet, **fields):
        self.sheets[sheet]['rows'].append([fields.get(field) for field in self.head[sheet]])

    def set_cell(self, sheet, row, field, value):
        self.sheets[sheet]['rows'][row][self.head[sheet].index(field)] = value

    def reject_before_writes(self, pattern):
        before = self.db.total_changes
        with self.assertRaisesRegex(ValueError, pattern) as error:
            rehearse(self.db, self.fixture)
        self.assertNotIn('sample-', str(error.exception))
        self.assertEqual(before, self.db.total_changes)
        self.assertEqual(self.before, snapshot(self.db))

    def test_consistent_triangle_keeps_inputs_and_target_unchanged_and_only_reports_counts(self):
        before = deepcopy(self.fixture)
        report = rehearse(self.db, self.fixture)
        links = report['source_stock_links']
        self.assertEqual((2, 3, 2, 1), (links['batches'], links['movements'], links['matched_consumptions'],
                                       links['explicit_movement_backlinks']))
        self.assertEqual(1, links['uninterpreted_nonempty_cells']['Verzehr']['Wirksam'])
        self.assertEqual(1, links['uninterpreted_nonempty_cells']['Chargen']['Bestand'])
        self.assertEqual(1, links['uninterpreted_nonempty_cells']['Bewegungen']['Menge_signiert'])
        self.assertNotIn('sample-', json.dumps(report))
        self.assertEqual(self.fixture, before)
        self.assertEqual(self.before, snapshot(self.db))
        self.assertTrue(report['rollback_verified'])
        self.assertEqual(report['replay_writes'], 0)
        for sheet, rows in (('Chargen', 2), ('Bewegungen', 3), ('Verzehr', 2)):
            self.assertEqual({'rows': rows, 'mapped': False}, report['sheets'][sheet])
            self.sheets[sheet]['rows'].reverse()
        self.assertEqual(report, rehearse(self.db, self.fixture))

    def test_existing_but_different_batch_is_rejected_before_any_write(self):
        self.set_cell('Verzehr', 0, 'Charge_ID', 'sample-1')
        self.reject_before_writes('Verzehr.*different source batch')

    def test_existing_but_wrong_backlink_does_not_pair_two_unrelated_rows(self):
        self.set_cell('Bewegungen', 1, 'Verzehr_ID', 'sample-v1')
        self.reject_before_writes('Bewegungen.*reciprocal')

    def test_movement_with_explicit_backlink_cannot_confirm_a_second_consumption(self):
        self.add('Verzehr', Verzehr_ID='sample-v3', Bewegung_ID='sample-m1', Charge_ID='sample-01')
        self.reject_before_writes('Bewegungen.*reciprocal')

    def test_orphan_references_blank_keys_and_duplicate_movement_ids(self):
        for sheet, row, field, bad, pattern in (
                ('Verzehr', 0, 'Bewegung_ID', 'sample-absent', 'Verzehr.*unresolved'),
                ('Bewegungen', 2, 'Charge_ID', 'sample-absent', 'Bewegungen.*unresolved'),
                ('Bewegungen', 1, 'Verzehr_ID', 'sample-absent', 'Bewegungen.*reciprocal'),
                ('Bewegungen', 1, 'Verzehr_ID', 0, 'Bewegungen.*invalid source key'),
                ('Verzehr', 0, 'Charge_ID', None, 'Verzehr.*invalid source key'),
                ('Bewegungen', 1, 'Bewegung_ID', 'sample-m1', 'Bewegungen.*duplicate')):
            with self.subTest(sheet=sheet, field=field):
                previous = self.sheets[sheet]['rows'][row][self.head[sheet].index(field)]
                self.set_cell(sheet, row, field, bad)
                self.reject_before_writes(pattern)
                self.set_cell(sheet, row, field, previous)

    def test_opt_in_cli_and_previous_format_are_distinct(self):
        output = subprocess.check_output([sys.executable, str(HERE / 'rehearse.py'), '--source-stock-links'])
        report = json.loads(output)
        self.assertIn('source_plan_links', report)
        self.assertEqual('EG synthetic rehearsal 5', report['format'])
        self.assertGreaterEqual(report['source_stock_links']['matched_consumptions'], 1)
        self.fixture['format'] = 'EG synthetic rehearsal 4'
        self.reject_before_writes('(?i)unsupported|unmapped|Chargen|Bewegungen|Verzehr')
