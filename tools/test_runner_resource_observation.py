import json
from pathlib import Path
import sys
import tempfile
import unittest

from runner_resource_observation import observe, snapshot, summarize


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

    def test_invalid_cpu_delta_not_reported_as_zero(self):
        s = dict(cpuTotalTicks=100, cpuIdleAndIoWaitTicks=10, memoryTotalBytes=100,
                 memoryAvailableBytes=50, workspaceFreeBytes=100, tempFreeBytes=100)
        self.assertIsNone(summarize([s, {**s, "cpuTotalTicks": 99}])["hostCpuBusyPercent"])


if __name__ == "__main__":
    unittest.main()
