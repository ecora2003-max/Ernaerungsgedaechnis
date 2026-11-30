"""Only synthetic plan and demand cells under the reviewed headers."""
from copy import deepcopy
import json
import sqlite3
import subprocess
import sys
import unittest

from rehearse import HERE, create_schema, load_fixture, load_source_headers, rehearse, snapshot
from source_event_links import example_event_sheets


class SourcePlanLinksTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        create_schema(self.db)
        self.db.execute("INSERT INTO operations VALUES ('sentinel','TEST','unchanged',100,'result')")
        self.before = snapshot(self.db)
        self.headers = load_source_headers()
        self.fixture = load_fixture()
        self.fixture['format'] = 'EG synthetic rehearsal 4'
        self.sheets = self.fixture['sheets']
        self.sheets.update(example_event_sheets(self.headers))
        for name in ('Plan', 'Bedarf'):
            self.sheets[name] = {'headers': self.headers[name].copy(), 'rows': []}
        self.add('Plan', Plan_ID='example-A', Version='01', Notiz='example-private', Status='example-status')
        self.add('Plan', Plan_ID='example-A', Version='1')
        self.add('Plan', Plan_ID='example-B', Version='02')
        self.add('Bedarf', Bedarf_ID='example-demand-a', Plan_ID='example-A', Plan_Version='01', Menge=0)
        self.add('Bedarf', Bedarf_ID='example-demand-b', Plan_ID='example-A', Plan_Version='01')
        self.add('Bedarf', Bedarf_ID='example-demand-c', Plan_ID='example-A', Plan_Version='1')

    def add(self, name, **values):
        self.sheets[name]['rows'].append([values.get(field) for field in self.headers[name]])

    def reject(self, message):
        writes = self.db.total_changes
        with self.assertRaisesRegex(ValueError, message) as error:
            rehearse(self.db, self.fixture)
        self.assertNotIn('example-', str(error.exception))
        self.assertEqual(writes, self.db.total_changes)
        self.assertEqual(self.before, snapshot(self.db))

    def test_exact_plan_revision_many_demands_inputs_and_room_unchanged(self):
        before_fixture = deepcopy(self.fixture)
        result = rehearse(self.db, self.fixture)
        links = result['source_plan_links']
        self.assertEqual((3, 3, 2, 1), (links['plan_versions'], links['linked_demands'],
                                      links['referenced_plan_versions'], links['unreferenced_plan_versions']))
        self.assertEqual(1, links['uninterpreted_nonempty_cells']['Plan']['Notiz'])
        self.assertEqual(1, links['uninterpreted_nonempty_cells']['Plan']['Status'])
        self.assertEqual(1, links['uninterpreted_nonempty_cells']['Bedarf']['Menge'])
        for sheet in ('Plan', 'Bedarf'):
            self.assertEqual({'rows': 3, 'mapped': False}, result['sheets'][sheet])
        self.assertNotIn('example-', json.dumps(result))
        self.assertTrue(result['rollback_verified'])
        self.assertEqual(0, result['replay_writes'])
        self.assertEqual(self.before, snapshot(self.db))
        self.assertEqual(before_fixture, self.fixture)
        for sheet in ('Plan', 'Bedarf'):
            self.sheets[sheet]['rows'].reverse()
        self.assertEqual(result, rehearse(self.db, self.fixture))

    def test_valid_individual_components_do_not_satisfy_an_absent_pair(self):
        self.add('Bedarf', Bedarf_ID='example-orphan', Plan_ID='example-A', Plan_Version='02')
        self.reject(r'Bedarf.*unresolved source plan version')

    def test_duplicate_plan_revision_and_duplicate_demand_id_rejected_before_staging(self):
        for sheet in ('Plan', 'Bedarf'):
            with self.subTest(sheet=sheet):
                rows = self.sheets[sheet]['rows']
                rows.append(rows[0].copy())
                self.reject(sheet + '.*duplicate source key')
                rows.pop()

    def test_key_types_and_whitespace_are_not_coerced(self):
        for sheet, keys in (('Plan', ('Plan_ID', 'Version')), ('Bedarf', ('Bedarf_ID', 'Plan_ID', 'Plan_Version'))):
            for key in keys:
                for invalid in (None, '', ' 01', 1, False):
                    with self.subTest(sheet=sheet, key=key, invalid=invalid):
                        row = self.sheets[sheet]['rows'][0]
                        pos = self.headers[sheet].index(key)
                        old, row[pos] = row[pos], invalid
                        self.reject(sheet + '.*' + key + '.*invalid source key')
                        row[pos] = old

    def test_all_headers_checked_including_empty_sheets_and_older_formats_reject_plan_data(self):
        for sheet in ('Plan', 'Bedarf'):
            self.sheets[sheet]['rows'].clear()
        self.assertEqual(0, rehearse(self.db, self.fixture)['source_plan_links']['referenced_plan_versions'])
        for sheet in ('Plan', 'Bedarf'):
            self.sheets[sheet]['headers'].reverse()
            self.reject(sheet + '.*verified ordered headers')
            self.sheets[sheet]['headers'].reverse()
        self.add('Plan', Plan_ID='example-A', Version='01')
        self.fixture['format'] = 'EG synthetic rehearsal 3'
        self.reject(r'(?i)Plan|unsupported|Unmapped')

    def test_opt_in_cli_example_includes_plan_and_existing_event_checks(self):
        output = subprocess.check_output([sys.executable, str(HERE / 'rehearse.py'), '--source-plan-links'])
        report = json.loads(output)
        self.assertEqual('EG synthetic rehearsal 4', report['format'])
        self.assertIn('source_event_links', report)
        self.assertGreaterEqual(report['source_plan_links']['referenced_plan_versions'], 2)
