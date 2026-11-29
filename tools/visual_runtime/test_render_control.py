"""Exercise the catalog control entry point with a synthetic ADB transcript."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import capture
from scenarios import CATALOG


class RenderControlTest(unittest.TestCase):
    def test_paired_run_and_missing_evidence(self):
        cases = {"matched": None, "different APK": "disagree on apkSha256",
                 "missing frames": "Missing in-activity HWUI", "missing marker": "instrumentation checkpoints",
                 "recorder running": "screenrecord is already active"}
        for case, error in cases.items():
            with self.subTest(case=case), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                recorded, control = root / "recorded", root / "control"
                recorded.mkdir()
                events = "\n".join(f"{name} {i}" for i, name in enumerate(CATALOG.events, start=1))
                hashes = {capture.PACKAGE: "aaa", capture.PACKAGE + ".test": "aaa"}
                reference = dict(format="eg-animated-ui-capture-v1", status="CAPTURED", captureId="first",
                                 commit="head", runId="123", runAttempt="1", scenario="catalog",
                                 testClass=CATALOG.test_class, testMethod=CATALOG.method, apkSha256=hashes,
                                 api=35, fingerprint="fp", displaySize="1080x2400", density="420",
                                 configuration="cfg", fontScale=1.0, uiMode="Night mode: no",
                                 animationScales=dict.fromkeys(capture.SCALES, 1.0),
                                 renderStats={"inActivity": {"frameRows": 1, "hasFrameRows": True, "exitCode": 0}})
                if case == "different APK":
                    hashes[capture.PACKAGE] = "other"
                (recorded / "capture.json").write_text(json.dumps(reference))
                (recorded / "events-logcat.txt").write_text(events)

                def command(*args, **kwargs):
                    if args[0] == "git":
                        return "head"
                    if args == ("adb", "devices"):
                        return "List of devices attached\nemulator-5554\tdevice"
                    cmd = args[3:]
                    if "EG_VISUAL:I" in cmd:
                        return events.rsplit("\n", 1)[0] if case == "missing marker" else events
                    if "sha256sum" in cmd:
                        return "aaa installed.apk"
                    if cmd[:3] == ("shell", "settings", "get"):
                        return "1.0"
                    return {("shell", "getprop", "ro.kernel.qemu"): "1",
                            ("shell", "getprop", "ro.build.version.sdk"): "35",
                            ("shell", "getprop", "ro.build.fingerprint"): "fp",
                            ("shell", "wm", "size"): "1080x2400", ("shell", "wm", "density"): "420",
                            ("shell", "cmd", "uimode", "night"): "Night mode: no",
                            ("shell", "am", "get-config"): "cfg",
                            ("shell", "pidof screenrecord || true"): "54" if case == "recorder running" else "",
                            }.get(cmd, "")

                def device(args, **kwargs):
                    if "instrument" in args:
                        kwargs["stdout"].write("\n".join(("INSTRUMENTATION_CODE: -1", "OK (1 test)",
                            "INSTRUMENTATION_STATUS_CODE: 0", "INSTRUMENTATION_STATUS: class=" + CATALOG.test_class,
                            "INSTRUMENTATION_STATUS: test=" + CATALOG.method)))
                    raw = "---PROFILEDATA---\nFlags,Vsync\n0,123\n---PROFILEDATA---\n"
                    if case == "missing frames" or "run-as" not in args:
                        raw = ""
                    return subprocess.CompletedProcess(args, 0, raw, "")

                with (patch.object(sys, "argv", ["capture.py", "catalog", "--render-control"]),
                      patch.dict("os.environ", GITHUB_RUN_ID="123", GITHUB_RUN_ATTEMPT="1"),
                      patch.multiple(capture, RECORDED=recorded, CONTROL=control, run=command,
                                     digest=lambda path: "aaa"),
                      patch.object(capture.subprocess, "run", side_effect=device),
                      patch.object(capture.time, "sleep"),
                      patch.object(capture, "recording", side_effect=AssertionError("Encoder invoked"))):
                    if error is None:
                        capture.main()
                    else:
                        with self.assertRaisesRegex(ValueError, error):
                            capture.main()
                proof = json.loads((control / "render-control.json").read_text())
                if case == "matched":
                    self.assertEqual("RENDER_CONTROL_MEASURED", proof["status"])
                    self.assertEqual("first", proof["pairedCaptureId"])
                    self.assertEqual(len(CATALOG.events) + 1, len((control / "events.csv").read_text().splitlines()))
                    self.assertTrue((control / "gfxinfo-in-activity.txt").is_file())
                else:
                    self.assertEqual("NOT_EVIDENCED", proof["status"])
                    self.assertTrue(proof["problem"])
                self.assertEqual([], list(control.glob("*.mp4")))
                self.assertFalse((control / "capture.json").exists())
