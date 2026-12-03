"""Exercise the catalog control entry point with a synthetic ADB transcript."""
from contextlib import nullcontext
import json
from itertools import count
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import capture
from scenarios import CATALOG


def scroll_fixture(capture_id, ticks, attempts=2):
    by_event = dict(zip(CATALOG.events, ticks))
    rows = [capture_id]
    for direction in ("down", "up"):
        stamp = by_event[f"scroll_{direction}_begin"] + 3
        for attempt in range(attempts + 1):
            ops = [("target", "false")] if attempt == 0 else [
                ("scrollable", "-"), ("swipe", "true"), ("idle", "-"),
                ("target", "true" if attempt == attempts else "false")]
            for operation, result in ops:
                rows.append(f"{direction}\t{attempt}\t{operation}\t{stamp}\t{stamp+1}\t{result}")
                stamp += 2
    return ("\n".join(rows) + "\n").encode()


def measured_scroll_fixture(capture_id, ticks, attempts=2):
    rows = ["scroll-input-v2", "heading\tDeine Arbeitsbereiche\t10\t20\t100\t90"]
    for direction, start, end, label in (("down", 440, 160, "Daten & Sicherungen"), ("up", 160, 440, "Katalog")):
        for index in range(1, attempts + 1):
            rows.append(f"swipe\t{direction}\t{index}\t0\t20\t200\t580\t100\t{start}\t100\t{end}\t32")
        rows.append(f"reached\t{direction}\t{label}\t10\t250\t110\t320")
    return scroll_fixture(capture_id, ticks, attempts) + ("\n".join(rows) + "\n").encode()


class RenderControlTest(unittest.TestCase):
    def test_paired_run_and_missing_evidence(self):
        cases = {"matched": None, "different steps": None, "paired recording": None, "ordinary recording": None,
                 "missing input geometry": "Missing catalog scroll input geometry",
                 "online before ordinary recording": "Offline emulator did not settle",
                 "missing scroll control": "Missing catalog scroll observations",
                 "different scroll recording": "disagrees with capture",
                 "different scroll control": "capture identity",
                 "different scroll raw recording": "capture identity",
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
                ticks = [i * 1000 for i in range(1, len(CATALOG.events) + 1)]
                events = "\n".join(f"{name} {tick}" for name, tick in zip(CATALOG.events, ticks))
                recorded_id = "a" * 32
                recorded_bytes = measured_scroll_fixture(recorded_id, ticks)
                hashes = {capture.PACKAGE: "aaa", capture.PACKAGE + ".test": "aaa"}
                config = capture.catalog_configuration()
                reference = dict(format="eg-animated-ui-capture-v1", status="CAPTURED", captureId=recorded_id,
                                 catalogScroll=capture.scroll_summary(recorded_bytes, recorded_id, ticks),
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
                if case == "different scroll recording":
                    reference["catalogScroll"]["directions"]["down"]["gestures"] = 1
                if case == "different scroll raw recording":
                    recorded_bytes = scroll_fixture("b" * 32, ticks)
                (recorded / "catalog-scroll.tsv").write_bytes(recorded_bytes)
                (recorded / "capture.json").write_text(json.dumps(reference))
                (recorded / "events-logcat.txt").write_text(events)

                airplane = "0"
                instrumented = False
                scroll_id = None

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
                            ("shell", "dumpsys", "connectivity"): ("Active default network: 101"
                                if case == "online before ordinary recording" or instrumented
                                and case == "online after measurement" else "Active default network: none"),
                            ("shell", "am", "get-config"): (config + "changed" if instrumented
                                                            and case == "differing profile after measurement" else config),
                            ("shell", "pidof screenrecord || true"): "54" if case == "recorder running" else "",
                            }.get(cmd, "")

                def device(args, **kwargs):
                    nonlocal instrumented, scroll_id
                    if "exec-out" in args:
                        self.assertIsNotNone(scroll_id)
                        if case == "missing scroll control":
                            raise subprocess.TimeoutExpired(args, 10)
                        source_id = "b" * 32 if case == "different scroll control" else scroll_id
                        raw = measured_scroll_fixture(source_id, ticks)
                        if case == "missing input geometry":
                            raw = scroll_fixture(source_id, ticks)
                        if case == "different steps":
                            raw = raw.replace(b"\t32\n", b"\t31\n", 1)
                        return subprocess.CompletedProcess(args, 0, raw, b"")
                    if "instrument" in args:
                        instrumented = True
                        if "eg_catalog_scroll_capture" in args:
                            scroll_id = args[args.index("eg_catalog_scroll_capture") + 1]
                        kwargs["stdout"].write("\n".join(("INSTRUMENTATION_CODE: -1", "OK (1 test)",
                            "INSTRUMENTATION_STATUS_CODE: 0", "INSTRUMENTATION_STATUS: class=" + CATALOG.test_class,
                            "INSTRUMENTATION_STATUS: test=" + CATALOG.method)))
                    raw = "---PROFILEDATA---\nFlags,Vsync\n0,123\n---PROFILEDATA---\n"
                    if case == "missing frames" or "run-as" not in args:
                        raw = ""
                    return subprocess.CompletedProcess(args, 0, raw, "")

                is_recording = case in ("paired recording", "ordinary recording", "online before ordinary recording")
                flags = ["--paired-recording"] if case == "paired recording" else []
                if not is_recording:
                    flags = ["--render-control"]
                destination = root / "new-recording" if is_recording else recorded
                with (patch.object(sys, "argv", ["capture.py", "catalog", *flags]),
                      patch.dict("os.environ", GITHUB_RUN_ID="123", GITHUB_RUN_ATTEMPT="1"),
                      patch.multiple(capture, RECORDED=destination, CONTROL=control, run=command,
                                     digest=lambda path: "aaa"),
                      patch.object(capture.subprocess, "run", side_effect=device),
                      patch.object(capture.time, "monotonic", side_effect=count(0, 1)),
                      patch.object(capture.time, "sleep"),
                      patch.object(capture, "recording", return_value=nullcontext()) as encoder):
                    if error is None:
                        capture.main()
                    else:
                        with self.assertRaisesRegex(ValueError, error):
                            capture.main()
                if case == "online before ordinary recording":
                    proof = json.loads((destination / "capture.json").read_text())
                    self.assertEqual("NOT_EVIDENCED", proof["status"])
                    self.assertTrue(proof["offlinePreflight"])
                    self.assertTrue(all(sample["defaultNetwork"] == "101" for sample in proof["offlinePreflight"]))
                    encoder.assert_not_called()
                    self.assertFalse(instrumented)
                    continue
                self.assertEqual(1 if is_recording else 0, encoder.call_count)
                if is_recording:
                    proof = json.loads((destination / "capture.json").read_text())
                    self.assertEqual("CAPTURED", proof["status"])
                    if case == "ordinary recording":
                        self.assertEqual([{"airplaneMode": "1", "defaultNetwork": "none"}] * 2,
                                         proof["offlinePreflight"])
                    self.assertEqual(case == "paired recording", "catalogProfileChecks" in proof)
                    self.assertEqual(case == "paired recording", scroll_id is not None)
                    self.assertEqual(case == "paired recording", "catalogScroll" in proof)
                    self.assertEqual(case == "paired recording", (destination / "catalog-scroll.tsv").exists())
                    continue
                proof = json.loads((control / "render-control.json").read_text())
                if case in ("matched", "different steps"):
                    self.assertEqual("RENDER_CONTROL_MEASURED", proof["status"])
                    self.assertEqual(recorded_id, proof["pairedCaptureId"])
                    self.assertEqual(2, proof["catalogScroll"]["directions"]["down"]["gestures"])
                    self.assertEqual(list(capture.PROFILE_PHASES), list(proof["catalogProfileChecks"]))
                    self.assertEqual(len(CATALOG.events) + 1, len((control / "events.csv").read_text().splitlines()))
                    self.assertTrue((control / "gfxinfo-in-activity.txt").is_file())
                    compared = proof["scrollInputComparison"]
                    self.assertEqual("GLEICHE_EINGABE", compared["up"]["status"])
                    self.assertEqual("UNGLEICHE_EINGABE" if case == "different steps" else "GLEICHE_EINGABE",
                                     compared["down"]["status"])
                    self.assertEqual(["steps"] if case == "different steps" else [], compared["down"]["differences"])
                else:
                    self.assertEqual("NOT_EVIDENCED", proof["status"])
                    self.assertTrue(proof["problem"])
                self.assertEqual([], list(control.glob("*.mp4")))
                self.assertFalse((control / "capture.json").exists())

    def test_offline_preflight_requires_two_consecutive_unambiguous_android_observations(self):
        observations = iter([("1", "Active default network: 101"), ("1", "Active default network: none"),
                             ("1", "Active default network: none\nActive default network: 101"),
                             ("0", "Active default network: none"), ("1", "no readable status"),
                             ("1", "Active default network: none"), ("1", "Active default network: none")])
        current = None

        def shell(*args, timeout):
            nonlocal current
            if args == ("settings", "get", "global", "airplane_mode_on"):
                current = next(observations)
                return current[0]
            self.assertEqual(("dumpsys", "connectivity"), args)
            return current[1]

        proof = {}
        with patch.object(capture.time, "sleep") as wait:
            capture.wait_for_offline(shell, proof)
        self.assertEqual(6, wait.call_count)
        self.assertEqual(["101", "none", None, "none", None, "none", "none"],
                         [o["defaultNetwork"] for o in proof["offlinePreflight"]])

    def test_scroll_raw_rejects_invalid_bounds_calls_and_results(self):
        ident = "a" * 32
        ticks = [i * 1000 for i in range(len(CATALOG.events))]
        raw = scroll_fixture(ident, ticks)
        lines = raw.splitlines(keepends=True)
        rows = [line.decode().strip().split("\t") for line in lines[1:]]
        def mutated(index, column, value):
            data = [row.copy() for row in rows]
            data[index][column] = value
            return lines[0] + b"".join(("\t".join(row) + "\n").encode() for row in data)
        first = rows[0]
        self.assertEqual(12, capture.scroll_summary(scroll_fixture(ident, ticks, 12), ident, ticks)
                         ["directions"]["down"]["gestures"])
        cases = [scroll_fixture(ident, ticks, 13), b"", b"z" * 16_385, raw[len(lines[0]):], raw + lines[-1],
                 b"".join(lines[:-1]), mutated(0, 0, "up"), mutated(0, 2, "scrollable"),
                 mutated(0, 3, "0"), mutated(0, 4, first[3]), mutated(0, 4, "90000"),
                 mutated(0, 4, str(int(rows[1][3]) + 1)), mutated(0, 5, "true"),
                 mutated(1, 1, "2"), mutated(2, 5, "false"), mutated(3, 5, "true"),
                 mutated(4, 5, "true"), mutated(8, 5, "false")]
        for index, bad in enumerate(cases):
            with self.subTest(index=index), self.assertRaises(ValueError):
                capture.scroll_summary(bad, ident, ticks)
        direction = capture.scroll_summary(raw, ident, ticks)["directions"]["up"]
        self.assertEqual({"gestures": 2, "markerIntervalNs": 1000,
                          "callTimeNs": {"scrollable": 2, "swipe": 2, "idle": 2, "target": 3},
                          "outsideCallsNs": 991}, direction)

    def test_input_geometry_and_measured_times_are_independent(self):
        ident = "a" * 32
        ticks = [i * 1000 for i in range(len(CATALOG.events))]
        raw = measured_scroll_fixture(ident, ticks)
        recorded = capture.scroll_summary(raw, ident, ticks, require_inputs=True)
        self.assertEqual(recorded["directions"]["down"]["reachedTarget"], recorded["directions"]["up"]["startAnchor"])
        legacy = raw.replace(b"scroll-input-v2", b"scroll-input-v1").replace(b"Daten & Sicherungen", b"Trainingsjournal")
        old = capture.scroll_summary(legacy, ident, ticks, require_inputs=True)
        self.assertEqual("Trainingsjournal", old["directions"]["down"]["reachedTarget"]["label"])
        with self.assertRaises(ValueError):
            capture.scroll_summary(raw.replace(b"scroll-input-v2", b"scroll-input-v1"), ident, ticks, require_inputs=True)
        altered_ticks = ticks.copy()
        altered_ticks[CATALOG.events.index("scroll_down_ready")] += 20
        cases = [
            (raw, [], []),
            (raw.replace(b"Deine Arbeitsbereiche\t10", b"Deine Arbeitsbereiche\t11"), ["startAnchor"], []),
            (raw.replace(b"Daten & Sicherungen\t10", b"Daten & Sicherungen\t11"), [], ["startAnchor"]),
            (raw.replace(b"Katalog\t10", b"Katalog\t11"), [], []),  # final outcome, not an input
            (raw.replace(b"\t200\t580", b"\t201\t580", 1), ["viewport"], []),
            (raw.replace(b"\t440\t100", b"\t441\t100", 1), ["coordinates"], []),
            (raw.replace(b"\t32\n", b"\t31\n", 1), ["steps"], []),
            (measured_scroll_fixture(ident, ticks, 1), ["gestureCount"], ["gestureCount"]),
        ]
        for changed, down, up in cases:
            control = capture.scroll_summary(changed, ident, altered_ticks, require_inputs=True)
            compared = capture.compare_scroll_inputs(recorded, control)
            for direction, differences in (("down", down), ("up", up)):
                self.assertEqual(differences, compared[direction]["differences"])
                self.assertEqual("UNGLEICHE_EINGABE" if differences else "GLEICHE_EINGABE",
                                 compared[direction]["status"])
            self.assertEqual((1000, 1020), (compared["down"]["recordedIntervalNs"], compared["down"]["controlIntervalNs"]))
        for invalid in (raw.replace(b"\t32\n", b"\t0\n", 1), raw.replace(b"\t200\t580", b"\t0\t580", 1),
                        raw.replace(b"\t440\t100", b"\t581\t100", 1), raw.replace(b"Daten & Sicherungen", b"Katalog"),
                        raw.replace(b"swipe\tup\t1", b"swipe\tup\t2"), raw + b"extra\n",
                        raw.replace(b"10\t20\t100\t90", b"10\t50000\t100\t50100"),
                        raw.replace(b"Daten & Sicherungen\t10\t250\t110\t320", b"Daten & Sicherungen\t210\t250\t240\t320"),
                        raw.replace(b"Katalog\t10\t250\t110\t320", b"Katalog\t0\t580\t100\t600"),
                        raw[:raw.index(b"reached\tup")], raw.replace(b"\t160\t32", b"\t450\t32", 1)):
            with self.assertRaises(ValueError):
                capture.scroll_summary(invalid, ident, ticks, require_inputs=True)
        for display in ("Physical size: 1080x2400", "Physical size: 720x1600\nOverride size: 1080x2400"):
            self.assertEqual(recorded, capture.scroll_summary(raw, ident, ticks, require_inputs=True, display_size=display))
        for display in ("Physical size: 100x600", "Physical size: 1080x2400\nOverride size: 200x300", "unknown"):
            with self.assertRaises(ValueError):
                capture.scroll_summary(raw, ident, ticks, require_inputs=True, display_size=display)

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
