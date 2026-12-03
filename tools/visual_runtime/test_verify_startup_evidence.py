import hashlib
import json
from pathlib import Path
import tempfile
import unittest

from verify_startup_evidence import verify
from startup_diagnostic import cold_trace_evidence, platform_times
from test_startup_diagnostic import trace_fixture


class StartupEvidenceGateTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.report = {"status": "LAUNCHES_MEASURED"}
        self.nonce = "a" * 32
        self.data = trace_fixture(self.nonce)
        self.start = ("Status: ok\nLaunchState: COLD\nActivity: de.ernaehrung.demo/.MainActivity\n"
                      "TotalTime: 1023\nWaitTime: 1027\n")
        self.trace = {"status": "TRACE_RECORDED", "platform": platform_times(self.start, "COLD"),
                      "markerId": self.nonce, "pidAfter": "711", "systemServerPid": "558",
                      **cold_trace_evidence(self.data, self.nonce, "711", "558")}

    def write(self):
        (self.root / "startup.json").write_text(json.dumps(self.report))

    def complete(self):
        self.trace.update(bytes=len(self.data), sha256=hashlib.sha256(self.data).hexdigest())
        self.report["coldStartTrace"] = self.trace
        (self.root / "cold-start.pftrace").write_bytes(self.data)
        (self.root / "cold-trace-am-start.txt").write_text(self.start)
        self.write()

    def test_missing_opt_in_does_not_pass_even_with_completed_ordinary_starts(self):
        self.write()
        verify(self.root, "false")
        with self.assertRaisesRegex(ValueError, "Requested cold-start trace evidence absent"):
            verify(self.root, "true")

    def test_complete_opt_in_and_unexpected_trace(self):
        self.complete()
        verify(self.root, "true")
        with self.assertRaisesRegex(ValueError, "Unexpected trace"):
            verify(self.root, "false")

    def test_incomplete_and_wrong_measurements_rejected(self):
        self.complete()
        for key, value in (("status", "NOT_EVIDENCED"), ("appDoFrameBegins", 0),
                           ("appDrawFramesBegins", False), ("clockSnapshots", None),
                           ("platform", {"launchState": "WARM"}), ("bytes", 1),
                           ("sha256", "0" * 64), ("markerId", "b" * 32),
                           ("pidAfter", "710"), ("systemServerPid", "559")):
            old = self.trace[key]
            self.trace[key] = value
            self.write()
            with self.subTest(key=key), self.assertRaises(ValueError):
                verify(self.root, "true")
            self.trace[key] = old

    def test_changed_bytes_and_failed_ordinary_starts_rejected(self):
        self.complete()
        (self.root / "cold-start.pftrace").write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "bytes do not match"):
            verify(self.root, "true")
        self.report["status"] = "NOT_EVIDENCED"
        self.write()
        with self.assertRaisesRegex(ValueError, "Incomplete launcher"):
            verify(self.root, "false")

    def test_hash_matching_other_trace_is_not_cold_start_evidence(self):
        self.complete()
        other = trace_fixture("b" * 32)
        (self.root / "cold-start.pftrace").write_bytes(other)
        self.trace.update(bytes=len(other), sha256=hashlib.sha256(other).hexdigest())
        self.write()
        with self.assertRaisesRegex(ValueError, "Missing or repeated cold trace BEGIN"):
            verify(self.root, "true")
