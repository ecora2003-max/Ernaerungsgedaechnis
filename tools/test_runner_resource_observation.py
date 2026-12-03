import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

from runner_resource_observation import identity, observe, snapshot, summarize


class ResourceObservationTest(unittest.TestCase):
    def test_real_short_child_and_original_exit_code(self):
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / "phase.json"
            code = observe([sys.executable, "-c", "import time; time.sleep(.08); raise SystemExit(7)"],
                           output, "analysis", {"commit": "a" * 40}, interval=.02)
            document = json.loads(output.read_text())
            self.assertEqual(7, code)
            self.assertEqual(7, document["commandExitCode"])
            self.assertEqual("SAMPLED", document["observationStatus"])
            self.assertGreaterEqual(document["measurements"]["samples"], 2)
            self.assertGreater(document["measurements"]["minAvailableMemoryBytes"], 0)
            self.assertNotIn("command", document)
            self.assertFalse(output.with_name("phase.json.tmp").exists())

    def test_cpu_excludes_duplicate_guest_ticks_and_uses_available_memory(self):
        with tempfile.TemporaryDirectory() as tmp:
            proc = Path(tmp)
            (proc / "stat").write_text("cpu  10 20 30 40 50 60 70 80 90 100\n")
            (proc / "meminfo").write_text("MemTotal: 1000 kB\nMemAvailable: 250 kB\n")
            s = snapshot(proc, proc, proc)
            self.assertEqual(360, s["cpuTotalTicks"])
            self.assertEqual(90, s["cpuIdleAndIoWaitTicks"])
            self.assertEqual(256000, s["memoryAvailableBytes"])
            later = {**s, "cpuTotalTicks": 460, "cpuIdleAndIoWaitTicks": 110,
                     "memoryAvailableBytes": 128000, "tempFreeBytes": s["tempFreeBytes"] - 1}
            report = summarize([s, later])
            self.assertEqual(80, report["hostCpuBusyPercent"])
            self.assertEqual(128000, report["minAvailableMemoryBytes"])

    def test_missing_sampling_is_not_a_successful_measurement_or_child_failure(self):
        def broken(*_):
            raise OSError("no counters")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "phase.json"
            self.assertEqual(0, observe([sys.executable, "-c", "pass"], path, "build", {},
                                        interval=.01, sample=broken))
            result = json.loads(path.read_text())
            self.assertEqual("INCOMPLETE", result["observationStatus"])
            self.assertIsNone(result["measurements"])
            self.assertGreaterEqual(result["samplingErrors"], 2)

    def test_nonvisual_workloads_are_bound_to_the_exact_checkout(self):
        head = "a" * 40
        with patch("runner_resource_observation.subprocess.check_output", return_value=head + "\n"):
            for workload in ("device-api26", "device-api35", "retailer-live"):
                env = {"EG_RESOURCE_HEAD": head, "EG_RESOURCE_WORKLOAD": workload,
                       "GITHUB_RUN_ID": "4123", "GITHUB_RUN_ATTEMPT": "2"}
                with patch.dict("os.environ", env, clear=True):
                    proof = identity()
                    self.assertEqual(head, proof["commit"])
                    self.assertEqual(workload, proof["workload"])
                    self.assertEqual("4123", proof["runId"])
                    self.assertIsNone(proof["scenario"])
                    self.assertIsNone(proof["apkManifestSha256"])
                for changed in ({"EG_RESOURCE_HEAD": "b" * 40}, {"EG_VISUAL_HEAD": "b" * 40},
                                {"EG_RESOURCE_WORKLOAD": "unreviewed"}):
                    with patch.dict("os.environ", {**env, **changed}, clear=True), self.assertRaises(ValueError):
                        identity()
            with patch.dict("os.environ", {"EG_RESOURCE_WORKLOAD": "device-api26"}, clear=True), self.assertRaises(ValueError):
                identity()

    def test_workflow_observes_existing_commands_without_adding_builds_or_changing_artifact_roots(self):
        workflow = Path(__file__).resolve().parents[1] / ".github/workflows"
        device = (workflow / "recipe-android-device.yml").read_text()
        live = (workflow / "retailer-live-source.yml").read_text()
        self.assertEqual(2, device.count(":app:assembleDebugAndroidTest"))
        self.assertEqual(1, live.count(":app:assembleDebugAndroidTest"))
        self.assertEqual(2, device.count("runner_resource_observation.py build"))
        self.assertEqual(2, device.count("runner_resource_observation.py device-suite"))
        self.assertEqual(2, device.count("runner_resource_observation.py process-restart"))
        self.assertEqual(1, device.count("runner_resource_observation.py backup-reinstall"))
        self.assertIn("backup-reinstall/runner-resource/backup-reinstall.json", device)
        self.assertIn("path: app/build/outputs/backup-reinstall/", device)
        self.assertIn("EG_RESOURCE_WORKLOAD: device-api26", device)
        self.assertIn("EG_RESOURCE_WORKLOAD: device-api35", device)
        self.assertIn("EG_RESOURCE_WORKLOAD: retailer-live", live)
        self.assertEqual(1, live.count("runner_resource_observation.py build"))
        self.assertEqual(1, live.count("runner_resource_observation.py retailer-live"))
        self.assertIn("app/build/outputs/live-source-evidence/runner-resource/retailer-live.json", live)
        self.assertNotIn("runner.temp }}/eg-resource", device + live)

    def test_invalid_cpu_delta_not_reported_as_zero(self):
        s = dict(cpuTotalTicks=100, cpuIdleAndIoWaitTicks=10, memoryTotalBytes=100,
                 memoryAvailableBytes=50, workspaceFreeBytes=100, tempFreeBytes=100)
        self.assertIsNone(summarize([s, {**s, "cpuTotalTicks": 99}])["hostCpuBusyPercent"])


if __name__ == "__main__":
    unittest.main()
