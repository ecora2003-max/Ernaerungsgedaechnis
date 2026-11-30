"""Exercise the catalog control entry point with a synthetic ADB transcript."""
from contextlib import nullcontext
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
        cases = {"matched": None, "paired recording": None, "ordinary recording": None,
                 "different APK": "disagree on apkSha256",
                 "differing profile after measurement": "differs at afterMeasurement",
                 "online after measurement": "differs at afterMeasurement",
                 "unpaired recording": "Missing matched catalog profile",
                 "incomplete recorded checks": "Missing matched catalog profile",
                 "invalid recorded SIM": "Missing matched catalog profile",
                 "missing frames": "Missing in-activity HWUI", "missing marker": "instrumentation checkpoints",
                 "recorder running": "screenrecord is already active"}
        for case, error in cases.items():
            with self.subTest(case=case), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                recorded, control = root / "recorded", root / "control"
                recorded.mkdir()
                events = "\n".join(f"{name} {i}" for i, name in enumerate(CATALOG.events, start=1))
                hashes = {capture.PACKAGE: "aaa", capture.PACKAGE + ".test": "aaa"}
                config = capture.catalog_configuration()
                reference = dict(format="eg-animated-ui-capture-v1", status="CAPTURED", captureId="first",
                                 commit="head", runId="123", runAttempt="1", scenario="catalog",
                                 testClass=CATALOG.test_class, testMethod=CATALOG.method, apkSha256=hashes,
                                 api=35, fingerprint="fp", displaySize="1080x2400", density="420",
                                 configuration=config, fontScale=1.0, uiMode="Night mode: no",
                                 catalogProfileChecks={phase: dict(samples=1 if phase == "afterMeasurement" else 2,
                                                        lastObservations=[capture.catalog_profile(phase, config)] *
                                                        (1 if phase == "afterMeasurement" else 2))
                                                       for phase in capture.PROFILE_PHASES},
                                 animationScales=dict.fromkeys(capture.SCALES, 1.0),
                                 renderStats={"inActivity": {"frameRows": 1, "hasFrameRows": True, "exitCode": 0}})
                if case == "different APK":
                    hashes[capture.PACKAGE] = "other"
                if case == "unpaired recording":
                    del reference["catalogProfileChecks"]
                if case == "incomplete recorded checks":
                    reference["catalogProfileChecks"]["beforeMeasurement"]["samples"] = 1
                if case == "invalid recorded SIM":
                    reference["catalogProfileChecks"]["beforeMeasurement"]["lastObservations"][0]["simOperator"] = ""
                (recorded / "capture.json").write_text(json.dumps(reference))
                (recorded / "events-logcat.txt").write_text(events)

                airplane = "0"
                instrumented = False

                def command(*args, **kwargs):
                    nonlocal airplane
                    if args[0] == "git":
                        return "head"
                    if args == ("adb", "devices"):
                        return "List of devices attached\nemulator-5554\tdevice"
                    cmd = args[3:]
                    if "EG_VISUAL:I" in cmd:
                        return events.rsplit("\n", 1)[0] if case == "missing marker" else events
                    if "sha256sum" in cmd:
                        return "aaa installed.apk"
                    if cmd == ("shell", "cmd", "connectivity", "airplane-mode", "enable"):
                        airplane = "1"
                    if cmd == ("shell", "settings", "get", "global", "airplane_mode_on"):
                        return airplane
                    if cmd[:3] == ("shell", "settings", "get"):
                        return "1.0"
                    return {("shell", "getprop", "ro.kernel.qemu"): "1",
                            ("shell", "getprop", "ro.build.version.sdk"): "35",
                            ("shell", "getprop", "ro.build.fingerprint"): "fp",
                            ("shell", "wm", "size"): "1080x2400", ("shell", "wm", "density"): "420",
                            ("shell", "cmd", "uimode", "night"): "Night mode: no",
                            ("shell", "getprop", "gsm.sim.operator.numeric"): "310260",
                            ("shell", "dumpsys", "connectivity"): ("Active default network: 101" if instrumented
                                and case == "online after measurement" else "Active default network: none"),
                            ("shell", "am", "get-config"): (config + "changed" if instrumented
                                                            and case == "differing profile after measurement" else config),
                            ("shell", "pidof screenrecord || true"): "54" if case == "recorder running" else "",
                            }.get(cmd, "")

                def device(args, **kwargs):
                    nonlocal instrumented
                    if "instrument" in args:
                        instrumented = True
                        kwargs["stdout"].write("\n".join(("INSTRUMENTATION_CODE: -1", "OK (1 test)",
                            "INSTRUMENTATION_STATUS_CODE: 0", "INSTRUMENTATION_STATUS: class=" + CATALOG.test_class,
                            "INSTRUMENTATION_STATUS: test=" + CATALOG.method)))
                    raw = "---PROFILEDATA---\nFlags,Vsync\n0,123\n---PROFILEDATA---\n"
                    if case == "missing frames" or "run-as" not in args:
                        raw = ""
                    return subprocess.CompletedProcess(args, 0, raw, "")

                is_recording = case in ("paired recording", "ordinary recording")
                flags = ["--paired-recording"] if case == "paired recording" else []
                if not is_recording:
                    flags = ["--render-control"]
                destination = root / "new-recording" if is_recording else recorded
                with (patch.object(sys, "argv", ["capture.py", "catalog", *flags]),
                      patch.dict("os.environ", GITHUB_RUN_ID="123", GITHUB_RUN_ATTEMPT="1"),
                      patch.multiple(capture, RECORDED=destination, CONTROL=control, run=command,
                                     digest=lambda path: "aaa"),
                      patch.object(capture.subprocess, "run", side_effect=device),
                      patch.object(capture.time, "sleep"),
                      patch.object(capture, "recording", return_value=nullcontext()) as encoder):
                    if error is None:
                        capture.main()
                    else:
                        with self.assertRaisesRegex(ValueError, error):
                            capture.main()
                self.assertEqual(1 if is_recording else 0, encoder.call_count)
                if is_recording:
                    proof = json.loads((destination / "capture.json").read_text())
                    self.assertEqual("CAPTURED", proof["status"])
                    self.assertEqual(case == "paired recording", "catalogProfileChecks" in proof)
                    continue
                proof = json.loads((control / "render-control.json").read_text())
                if case == "matched":
                    self.assertEqual("RENDER_CONTROL_MEASURED", proof["status"])
                    self.assertEqual("first", proof["pairedCaptureId"])
                    self.assertEqual(list(capture.PROFILE_PHASES), list(proof["catalogProfileChecks"]))
                    self.assertEqual(len(CATALOG.events) + 1, len((control / "events.csv").read_text().splitlines()))
                    self.assertTrue((control / "gfxinfo-in-activity.txt").is_file())
                else:
                    self.assertEqual("NOT_EVIDENCED", proof["status"])
                    self.assertTrue(proof["problem"])
                self.assertEqual([], list(control.glob("*.mp4")))
                self.assertFalse((control / "capture.json").exists())

    def test_waits_for_consecutive_complete_profiles_and_keeps_actual_last_mismatch(self):
        config = capture.catalog_configuration()
        missing = config.replace("mcc310-mnc260-", "")
        wrong_abi = config.replace("x86_64", "x86")
        good = ("310260", "0", config)
        for states, success in (
                ([("", "0", missing), good, ("310260", "0", wrong_abi), good, good], True),
                ([good, ("", "0", config)], False),
                ([good, ("310260", "1", config)], False),
                ([good, ("310260", "0", wrong_abi)], False)):
            with self.subTest(states=states):
                ticks = iter([0] * (len(states) + 1) + [31])
                readings = iter(value for state in states for value in state)
                proof = {}
                with patch.object(capture.time, "monotonic", side_effect=lambda: next(ticks)), \
                     patch.object(capture.time, "sleep"):
                    shell = lambda *args, **kwargs: next(readings)
                    if success:
                        capture.check_catalog_profile(shell, proof, "beforeAirplane", config)
                    else:
                        with self.assertRaisesRegex(ValueError, "beforeAirplane"):
                            capture.check_catalog_profile(shell, proof, "beforeAirplane", config)
                actual = proof["catalogProfileChecks"]["beforeAirplane"]
                self.assertEqual(len(states), actual["samples"])
                self.assertEqual(states[-2:], [(s["simOperator"], s["airplaneMode"], s["configuration"])
                                               for s in actual["lastObservations"]])
