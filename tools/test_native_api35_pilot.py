import copy
from pathlib import Path
import tempfile
from unittest.mock import patch

import native_api35_inventory as inventory
import unittest

from android_device_suite_evidence import read_cases
from native_api35_pilot import (APKS, LANES, PLAN, PREFLIGHT, SHARDS, apks, artifact_index, digest, lane_selection, read,
                                 read_bundle, selections, verify_restart, verify_suite, verify_union, write_json)


SOURCE = {"sourceCommit": "a" * 40, "runId": "123", "runAttempt": "2"}
HASHES = {"subjectApkSha256": "1" * 64, "testApkSha256": "2" * 64}
CASE = "de.ernaehrung.demo.PlanExecutionOnDeviceTest#actualPlanPasses"
CLASS, METHOD = CASE.split("#")


class NativePilotTest(unittest.TestCase):
    def setUp(self):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.root = Path(root.name)

    def test_partition_covers_current_mandatory_classes_and_rejects_repeated_class(self):
        expected = selections()
        self.assertEqual(expected["control"], "")
        self.assertEqual(set(expected), set(LANES))
        self.assertEqual(lane_selection(PREFLIGHT), "de.ernaehrung.demo.RecipeLibraryOnDeviceTest")
        self.assertNotIn(PREFLIGHT, expected)
        invalid = read(PLAN)
        invalid["shards"]["shard-1"].append(invalid["shards"]["shard-2"][0])
        path = self.root / "plan.json"
        write_json(path, invalid)
        with self.assertRaisesRegex(ValueError, "Duplicate class allocation"):
            selections(path)

    def test_union_is_identical_to_current_control_and_rejects_missing_extra_and_duplicate(self):
        control = {f"C#{name}": "passed" for name in "abc"}
        valid = {lane: {case: "passed"} for lane, case in zip(SHARDS, control)}
        verify_union(control, valid, control.keys())
        for invalid in ({**valid, SHARDS[0]: {}},
                        {**valid, SHARDS[0]: {**valid[SHARDS[0]], "C#d": "passed"}},
                        {**valid, SHARDS[0]: {**valid[SHARDS[0]], "C#b": "passed"}}):
            with self.assertRaises(ValueError):
                verify_union(control, invalid, control.keys())
        with self.assertRaisesRegex(ValueError, "mandatory"):
            verify_union(control, valid, {"C#required"})

    def make_bundle(self):
        bundle = self.root
        for package, relative in APKS.items():
            path = bundle / "apk" / relative
            path.parent.mkdir(parents=True)
            path.write_bytes(package.encode())
            write_json(path.with_name("output-metadata.json"),
                       {"applicationId": package, "elements": [{"outputFile": relative.name}]})
        build = bundle / "build.json"
        build.write_text("{}\n")
        manifest_path = bundle / "manifest.json"
        write_json(manifest_path, {"format": "eg-native-api35-pilot-apks-v1", **SOURCE,
                                   "files": apks(bundle / "apk"), "signerSha256": "f" * 64,
                                   "buildProofSha256": digest(build)})
        return bundle, digest(manifest_path)

    def test_bundle_rejects_wrong_attempt_and_modified_apk(self):
        bundle, manifest_hash = self.make_bundle()
        read_bundle(bundle, SOURCE, manifest_hash)
        with self.assertRaisesRegex(ValueError, "producer source"):
            read_bundle(bundle, {**SOURCE, "runAttempt": "3"}, manifest_hash)
        (bundle / "apk" / next(iter(APKS.values()))).write_bytes(b"replaced")
        with self.assertRaisesRegex(ValueError, "hash mismatch"):
            read_bundle(bundle, SOURCE, manifest_hash)

    def test_bundle_rejects_modified_agp_output_metadata(self):
        bundle, manifest_hash = self.make_bundle()
        metadata = bundle / "apk" / next(iter(APKS.values())).with_name("output-metadata.json")
        write_json(metadata, {**read(metadata), "elements": [{"outputFile": "other.apk"}]})
        with self.assertRaisesRegex(ValueError, "Wrong AGP APK metadata"):
            read_bundle(bundle, SOURCE, manifest_hash)

    def make_suite(self, skipped=False):
        original_dir = self.root / "junit"
        original_dir.mkdir(exist_ok=True)
        original = original_dir / "TEST-original.xml"
        child = "<skipped/>" if skipped else ""
        original.write_text(f'<testsuite tests="1" failures="0" errors="0" skipped="{int(skipped)}">'
                            f'<testcase classname="{CLASS}" name="{METHOD}">{child}</testcase></testsuite>')
        reports, cases = read_cases(original_dir)
        result = {**SOURCE, **HASHES, "format": "android-instrumentation-v1", "status": "PASS",
                  "actualSdk": 35, "gradleExit": 0, "testSelection": CLASS,
                  "installedApksMatched": True, "verifiedSuiteInstallsRemoved": True,
                  "packagesAbsentBeforeGradle": list(APKS), "serial": "emulator-5554", "adbTransportId": "1",
                  "junitStartNs": 0, "junitReports": reports, "caseOutcomes": cases,
                  "installedApks": {package: {"status": "MATCHED", "installedSha256": value}
                                    for package, value in zip(APKS, HASHES.values())}}
        path = self.root / "instrumentation-suite.json"
        write_json(path, result)
        return path, original_dir, result

    def test_suite_rejects_wrong_api_run_selection_and_installed_hash(self):
        suite, original, valid = self.make_suite()
        verify_suite(suite, original, SOURCE, CLASS, HASHES)
        for change in ({"actualSdk": 26}, {"runAttempt": "1"}, {"testSelection": "default"},
                       {"installedApks": {package: {"status": "MATCHED", "installedSha256": "bad"}
                                          for package in APKS}}):
            with self.subTest(change=change):
                write_json(suite, {**valid, **change})
                with self.assertRaises(ValueError):
                    verify_suite(suite, original, SOURCE, CLASS, HASHES)

    def test_suite_rejects_real_skipped_case_even_with_forged_pass_metadata(self):
        suite, original, _ = self.make_suite(skipped=True)
        with self.assertRaisesRegex(ValueError, "skipped"):
            verify_suite(suite, original, SOURCE, CLASS, HASHES)

    def test_restart_rejects_changed_emulator_transport_even_if_hash_is_rebound(self):
        path, _, suite = self.make_suite()
        checksum = digest(path)
        restart = {**HASHES, "format": "android-actual-process-restart-v1", "status": "PASS",
                   "sourceCommit": SOURCE["sourceCommit"], "actualSdk": 35, "proofId": "p",
                   "suiteEvidenceSha256": checksum, "forceStopObserved": True,
                   "mainPidBefore": 1, "mainPidAfter": 2, "seedPid": 3, "readPid": 4,
                   "installedApkEvidence": {}}
        write_json(self.root / "published-source-assets.json",
                   {**HASHES, "format": "PUBLISHED_SOURCE_TEST_ASSETS_V1", "status": "PASS",
                    "sourceCommit": SOURCE["sourceCommit"], "subjectFixtureCount": 0, "testFixtureCount": 8})
        for phase in ("before-seed", "after-read"):
            phase_path = self.root / f"process-restart-apks-{phase}.json"
            write_json(phase_path, {**HASHES, "status": "MATCHED", "phase": phase, "proofId": "p",
                                    "suiteSha256": checksum, "serial": suite["serial"],
                                    "transportId": suite["adbTransportId"], "sdk": "35"})
            restart["installedApkEvidence"][phase] = {"file": phase_path.name, "sha256": digest(phase_path)}
        proof = self.root / "process-restart.json"
        write_json(proof, restart)
        verify_restart(self.root, suite, HASHES)
        bad = self.root / "process-restart-apks-after-read.json"
        write_json(bad, {**read(bad), "transportId": "2"})
        restart["installedApkEvidence"]["after-read"]["sha256"] = digest(bad)
        write_json(proof, restart)
        with self.assertRaisesRegex(ValueError, "different emulator transport"):
            verify_restart(self.root, suite, HASHES)

    def inventory_text(self, methods):
        lines = []
        for i, method in enumerate(methods, 1):
            for code in (1, 0):
                for key, value in {"class": CLASS, "test": method, "id": "AndroidJUnitRunner",
                                   "numtests": len(methods), "current": i}.items():
                    lines.append(f"INSTRUMENTATION_STATUS: {key}={value}")
                lines.append(f"INSTRUMENTATION_STATUS_CODE: {code}")
        return "\n".join([*lines, "INSTRUMENTATION_CODE: -1", ""])

    def test_apk_inventory_requires_complete_unique_start_and_finish_events(self):
        raw = self.inventory_text([METHOD, "newMethod"])
        cases = inventory.listed_cases(raw)
        self.assertEqual(cases, {CASE, CLASS + "#newMethod"})
        bad_inputs = (self.inventory_text([METHOD, METHOD]), raw.replace("numtests=2", "numtests=3"),
                      raw.replace("current=2", "current=1"), raw.replace("STATUS_CODE: 0", "STATUS_CODE: -3"),
                      raw.replace("INSTRUMENTATION_CODE: -1", ""), raw.replace("STATUS_CODE: 1", "STATUS_CODE: 0", 1))
        for bad in bad_inputs:
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                inventory.listed_cases(bad)

    def test_apk_inventory_rejects_unassigned_classes_and_missing_mandatory_methods(self):
        inventory.check_allocation({CASE}, {CLASS}, {CASE})
        for cases in (set(), {CASE, "de.ernaehrung.demo.NewTest#method"}, {CLASS + "#replacement"}):
            with self.subTest(cases=cases), self.assertRaises(ValueError):
                inventory.check_allocation(cases, {CLASS}, {CASE})

    def test_apk_inventory_binds_raw_listing_and_detects_added_method_missing_from_real_xml(self):
        from native_api35_pilot import current_inventory
        path, _, suite = self.make_suite()
        raw = self.root / inventory.TRANSCRIPT
        raw.write_text(self.inventory_text([METHOD, "newMethod"]))
        pair = {pkg: data["installedSha256"] for pkg, data in suite["installedApks"].items()}
        proof = {"format": "native-default-apk-inventory-v1", **inventory.inventory_context(suite),
                 "suiteSha256": digest(path), "installed": {"before": pair, "after": pair},
                 "transcriptSha256": digest(raw), "cases": sorted(inventory.listed_cases(raw.read_text()))}
        write_json(self.root / inventory.PROOF, proof)
        self.assertEqual(inventory.verify(self.root, suite, {CLASS}, {CASE}), {CASE, CLASS + "#newMethod"})
        with patch("native_api35_pilot.read", return_value={"shards": {"shard-1": [CLASS]}}), \
                patch("native_api35_pilot.REQUIRED_API35_CASES", {CASE}):
            with self.assertRaisesRegex(ValueError, "exact selected APK inventory"):
                current_inventory(self.root, suite)
        for changes in ({"subjectApkSha256": "f" * 64}, {"installed": {"before": pair}},
                        {"runAttempt": "3"}, {"transcriptSha256": "a" * 64}, {"cases": [CASE]}):
            write_json(self.root / inventory.PROOF, {**proof, **changes})
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                inventory.verify(self.root, suite, {CLASS}, {CASE})

    def test_artifact_index_requires_same_run_attempt_source_and_archive_hash(self):
        names = ["native-api35-pilot-apks-123-2",
                 *(f"native-api35-pilot-evidence-123-2-{lane}" for lane in LANES)]
        artifacts = [{"name": label, "id": index, "expired": False, "digest": "sha256:" + "f" * 64,
                      "workflow_run": {"id": 123, "head_sha": SOURCE["sourceCommit"]}}
                     for index, label in enumerate(names, 1)]
        self.assertEqual(set(artifact_index(artifacts, SOURCE, "1")), {*LANES, "producer"})
        for update in ({"name": names[1].replace("123-2", "123-1")},
                       {"digest": "unverified"}, {"workflow_run": {"id": 123, "head_sha": "b" * 40}}):
            with self.subTest(update=update):
                invalid = copy.deepcopy(artifacts)
                invalid[1].update(update)
                with self.assertRaises(ValueError):
                    artifact_index(invalid, SOURCE, "1")


if __name__ == "__main__":
    unittest.main()
