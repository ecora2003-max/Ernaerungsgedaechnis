import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import check_kvm_capability as kvm

GOOD = "accel:\n0\nKVM (version 12) is installed and usable.\naccel\n"


class KvmCapabilityTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.sdk = self.root / "sdk"
        self.binary = self.sdk / "emulator" / "emulator"
        self.binary.parent.mkdir(parents=True)

    def stub(self, source):
        self.binary.write_text("#!" + sys.executable + "\nimport os, sys, time\n"
                               "assert sys.argv[1:] == ['-accel-check']\n" + source + "\n")
        self.binary.chmod(0o700)

    def test_sdk_protocol_requires_success_and_unambiguous_kvm_result(self):
        for text, exit_code, usable in [
                (GOOD, 0, True), (GOOD.removesuffix("accel\n"), 0, True),
                ("INFO    | Android emulator version 36\n" + GOOD, 0, True),
                (GOOD, 2, False), ("", 0, False), (GOOD.replace("0\n", "1\n"), 0, False),
                (GOOD.replace("usable", "unusable"), 0, False), (GOOD + GOOD, 0, False),
                ("INFO | KVM disabled\n" + GOOD, 0, False), (GOOD + "KVM failed\n", 0, False),
                (GOOD.replace("KVM (version 12)", "WHPX"), 0, False)]:
            with self.subTest(text=text, exit_code=exit_code):
                self.stub(f"sys.stdout.write({text!r}); sys.exit({exit_code})")
                result = kvm.observation(self.binary, Path("/dev/null"))
                self.assertEqual("CHARACTER_DEVICE", result["devicePresence"])
                self.assertEqual("USABLE" if usable else "NOT_EVIDENCED", result["hostKvmCapability"])
                self.assertEqual(text, result["rawOutput"])
                self.assertEqual(exit_code, result["exitCode"])

    def test_missing_file_timeout_and_output_limit(self):
        result = kvm.observation(self.binary, self.root / "absent")
        self.assertEqual(("ABSENT", "START_FAILED", "NOT_EVIDENCED"),
                         (result["devicePresence"], result["probe"], result["hostKvmCapability"]))
        for source, state, timeout in [
                ("sys.stdout.write('x' * 9000); sys.stdout.flush()", "OUTPUT_LIMIT", 2),
                ("print('readable', flush=True); time.sleep(3)", "TIMEOUT", .2)]:
            with self.subTest(state=state):
                self.stub(source)
                result = kvm.observation(self.binary, self.binary, timeout)
                self.assertEqual("NOT_CHARACTER_DEVICE", result["devicePresence"])
                self.assertEqual("NOT_EVIDENCED", result["hostKvmCapability"])
                self.assertEqual(state, result["probe"])
                self.assertIsNone(result["exitCode"])
                self.assertGreater(len(result["rawOutput"]), 0)
                self.assertLessEqual(len(result["rawOutput"]), kvm.OUTPUT_LIMIT)

    def test_cli_binds_exact_checkout_job_and_sdk_without_leaking_environment(self):
        head = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
        output = self.root / "out" / "kvm.json"
        self.stub("assert 'SECRET_SENTINEL' not in os.environ\n" + f"sys.stdout.write({GOOD!r})")
        env = {"GITHUB_REPOSITORY": "example/project", "GITHUB_JOB": "visual-api35",
               "EG_VISUAL_SCENARIO": "catalog", "EG_VISUAL_PAIRED": "true", "GITHUB_RUN_ID": "1234",
               "GITHUB_RUN_ATTEMPT": "2", "EG_VISUAL_HEAD": head, "ANDROID_HOME": str(self.sdk),
               "SECRET_SENTINEL": "sensitive-test-value"}
        with patch.dict(os.environ, env), patch.object(sys, "argv", ["helper", str(output)]):
            kvm.main()
            positive = json.loads(output.read_text())
            self.assertEqual("USABLE", positive["hostKvmCapability"])
            self.assertEqual(GOOD, positive["rawOutput"])
            self.stub("sys.exit(1)")
            kvm.main()
            data = json.loads(output.read_text())
            self.assertEqual(("example/project", head, "1234", "2", "visual-api35", "catalog"),
                             tuple(data[k] for k in ("repository", "commit", "runId", "runAttempt", "job", "scenario")))
            self.assertEqual(str(self.binary), data["sdkEmulator"])
            self.assertEqual("NOT_EVIDENCED", data["hostKvmCapability"])
            self.assertNotIn("sensitive-test-value", output.read_text())
            for key, wrong in (("EG_VISUAL_HEAD", "f" * 40), ("GITHUB_JOB", "other"),
                               ("EG_VISUAL_PAIRED", "false"), ("EG_VISUAL_SCENARIO", "fitness"),
                               ("GITHUB_RUN_ATTEMPT", "0"), ("ANDROID_HOME", "relative")):
                with self.subTest(key=key), patch.dict(os.environ, {key: wrong}), self.assertRaises(ValueError):
                    kvm.main()


if __name__ == "__main__":
    unittest.main()
