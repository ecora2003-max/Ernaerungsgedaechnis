"""Pure telemetry checks and an actual original-digest-bound ZIP round trip."""
from copy import deepcopy
import contextlib
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

from check_runner_resource_observation import main, validate
from runner_resource_observation import summarize


class ResourceAuditTest(unittest.TestCase):
    def setUp(self):
        self.expected = dict(repository="example/project", commit="a" * 40, runId="7", runAttempt="2",
                             phase="capture", scenario="catalog", workload=None)
        first = dict(cpuTotalTicks=100, cpuIdleAndIoWaitTicks=40, memoryTotalBytes=1000,
                     memoryAvailableBytes=500, workspaceFreeBytes=450, tempFreeBytes=700, elapsedSeconds=0.0)
        last = dict(first, cpuTotalTicks=200, cpuIdleAndIoWaitTicks=60, memoryAvailableBytes=400, elapsedSeconds=2.0)
        self.proof = dict(self.expected, format="eg-runner-resource-v1", durationSeconds=2.01,
                          sampleIntervalSeconds=2, logicalCpuCount=4, samplingErrors=0, commandExitCode=1,
                          samples=[first, last], apkArtifactId="6", apkBuildAttempt="1", apkManifestSha256="b" * 64,
                          observationStatus="SAMPLED", measurements=summarize([first, last]))

    def test_recomputes_without_hiding_failed_child(self):
        result = validate(self.proof, self.expected)
        self.assertEqual("SAMPLED", result["observationStatus"])
        self.assertEqual(1, result["commandExitCode"])
        self.assertEqual(80.0, result["measurements"]["hostCpuBusyPercent"])
        self.assertEqual(400, result["measurements"]["minAvailableMemoryBytes"])

    def test_rejects_identity_sample_and_aggregate_mutations(self):
        for field, value in (("commit", "f" * 40), ("runAttempt", "5"), ("workload", "device-api35"),
                             ("apkBuildAttempt", "3"), ("apkManifestSha256", None), ("logicalCpuCount", False),
                             ("observationStatus", "INCOMPLETE"), ("durationSeconds", 1.5)):
            with self.subTest(field=field), self.assertRaises(ValueError):
                validate(dict(self.proof, **{field: value}), self.expected)
        for field, value in (("memoryAvailableBytes", 4000), ("cpuIdleAndIoWaitTicks", 300),
                             ("elapsedSeconds", -1), ("workspaceFreeBytes", True)):
            bad = deepcopy(self.proof)
            bad["samples"][1][field] = value
            with self.subTest(sample=field), self.assertRaises(ValueError):
                validate(bad, self.expected)
        bad = deepcopy(self.proof)
        bad["measurements"]["minAvailableMemoryBytes"] = 999
        with self.assertRaisesRegex(ValueError, "aggregate"):
            validate(bad, self.expected)

    def test_visual_cannot_omit_apk_link_and_cpu_total_cannot_jump_backwards(self):
        missing = dict(self.proof, apkArtifactId=None, apkBuildAttempt=None, apkManifestSha256=None)
        with self.assertRaisesRegex(ValueError, "shared APK"):
            validate(missing, self.expected)
        bad = deepcopy(self.proof)
        bad["samples"].insert(1, dict(bad["samples"][0], elapsedSeconds=1.0, cpuTotalTicks=90))
        bad["measurements"] = summarize(bad["samples"])
        with self.assertRaisesRegex(ValueError, "backwards"):
            validate(bad, self.expected)

    def test_incomplete_samples_stay_incomplete_and_device_identity_is_separate(self):
        expected = dict(self.expected, phase="device-suite", scenario=None, workload="device-api26")
        actual = {**self.proof, **expected}
        actual.update(samplingErrors=3, samples=[], measurements=None, observationStatus="INCOMPLETE",
                      apkArtifactId=None, apkBuildAttempt=None, apkManifestSha256=None)
        self.assertEqual("INCOMPLETE", validate(actual, expected)["observationStatus"])
        with self.assertRaises(ValueError):
            validate(dict(actual, phase="backup-reinstall"), dict(expected, phase="backup-reinstall"))

    def test_zip_external_hash_and_exact_member(self):
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / "resource.zip"
            with ZipFile(path, "w") as archive:
                archive.writestr("capture.json", json.dumps(self.proof))
            digest = hashlib.sha256(path.read_bytes()).hexdigest()
            args = [str(path), "--sha256", digest, "--member", "capture.json", "--repository", "example/project",
                    "--commit", "a" * 40, "--run", "7", "--attempt", "2", "--phase", "capture", "--scenario", "catalog",
                    "--artifact", "6", "--manifest", "b" * 64, "--build-attempt", "1"]
            with contextlib.redirect_stdout(io.StringIO()) as output:
                main(args)
            self.assertEqual(1, json.loads(output.getvalue())["commandExitCode"])
            for idx, val in ((2, "f" * 64), (4, "wrong.json"), (6, "other/project"), (18, "9")):
                bad = args.copy()
                bad[idx] = val
                with self.subTest(index=idx), self.assertRaises(ValueError):
                    main(bad)


if __name__ == "__main__":
    unittest.main()
