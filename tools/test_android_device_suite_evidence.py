import contextlib
import io
import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import android_device_suite_evidence as evidence


class DeviceSuiteEvidenceTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.enterContext(contextlib.chdir(work.name))
        self.output = Path("app/build/outputs")
        self.report = self.output / "androidTest-results/connected/debug/TEST-emulator.xml"
        self.report.parent.mkdir(parents=True)
        for apk in ("apk/debug/app-debug.apk", "apk/androidTest/debug/app-debug-androidTest.apk"):
            path = self.output / apk
            path.parent.mkdir(parents=True)
            path.write_bytes(apk.encode())
        self.marker = Path("start")
        self.marker.touch()

    def report_case(self, outcome=""):
        self.report.write_text(
            f'<testsuite tests="1" errors="0" failures="0" skipped="{int(outcome == "skipped")}">'
            '<testcase classname="de.example.DeviceTest" name="scenario">'
            + (f'<{outcome}/>' if outcome else '') + '</testcase></testsuite>'
        )

    def run_proof(self, result=0, selected="", sdk="26"):
        with (patch("sys.argv", ["proof", str(result), sdk, "emulator-5554", str(self.marker)]),
              patch.dict(os.environ, {"EG_ANDROID_TEST_CLASS": selected}),
              patch.object(evidence.subprocess, "check_output", return_value="a" * 40),
              contextlib.redirect_stdout(io.StringIO())):
            code = evidence.main()
        proof = json.loads((self.output / "device-diagnostics/instrumentation-suite.json").read_text())
        self.assertEqual(code, int(proof["status"] != "PASS"))
        return proof

    def test_success_binds_original_report_and_both_apks(self):
        self.report_case()
        proof = self.run_proof(selected="de.example.DeviceTest#scenario")
        self.assertEqual(proof["status"], "PASS")
        self.assertEqual(proof["junitReports"][0]["sha256"], evidence.sha256(self.report))
        self.assertNotEqual(proof["subjectApkSha256"], proof["testApkSha256"])
        self.assertEqual(proof["caseOutcomes"], {"de.example.DeviceTest#scenario": "passed"})

    def test_stale_or_absent_reports_cannot_pass(self):
        self.assertEqual(self.run_proof(result=1)["status"], "NO_TEST_RESULTS")
        self.report_case()
        os.utime(self.report, (1, 1))
        self.assertEqual(self.run_proof()["status"], "NO_TEST_RESULTS")

    def test_skipped_or_failed_gradle_blocks_pass(self):
        self.report_case("skipped")
        self.assertEqual(self.run_proof()["status"], "FAILED")
        self.report_case()
        self.assertEqual(self.run_proof(result=1)["status"], "FAILED")

    def test_missing_requested_result_fails(self):
        self.report_case()
        self.assertEqual(self.run_proof(selected="de.example.DeviceTest,missing.Class")["status"], "INVALID_EVIDENCE")

    def test_default_api35_requires_full_baseline_but_focused_case_can_pass(self):
        self.report_case()
        self.assertEqual(self.run_proof(sdk="35")["status"], "INVALID_EVIDENCE")
        proof = self.run_proof(sdk="35", selected="de.example.DeviceTest#scenario")
        self.assertEqual(proof["status"], "PASS")

    def test_default_api35_rejects_large_but_incomplete_report(self):
        required = sorted(evidence.REQUIRED_API35_CASES)
        synthetic = [f"de.example.DeviceTest#case{i}" for i in range(evidence.MIN_DEFAULT_API35_CASES - len(required))]
        def report_names(names):
            cases = "".join(
                f'<testcase classname="{name.split("#")[0]}" name="{name.split("#")[1]}"/>'
                for name in names
            )
            self.report.write_text(
                f'<testsuite tests="{len(names)}" errors="0" failures="0" skipped="0">{cases}</testsuite>'
            )
        report_names(synthetic + required)
        self.assertEqual(self.run_proof(sdk="35")["status"], "PASS")
        report_names(synthetic + required[:-1] + ["de.example.DeviceTest#replacement"])
        self.assertEqual(self.run_proof(sdk="35")["status"], "INVALID_EVIDENCE")

    def test_bad_original_counts_fail(self):
        self.report_case("failure")
        self.assertEqual(self.run_proof()["status"], "INVALID_EVIDENCE")


if __name__ == "__main__":
    unittest.main()
