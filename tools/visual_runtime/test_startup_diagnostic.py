import re
import subprocess
import tempfile
from pathlib import Path
import unittest
from unittest.mock import Mock, patch

import startup_diagnostic as startup


def proto_field(key, value):
    def integer(n):
        raw = bytearray()
        while n >= 128:
            raw.append((n & 127) | 128)
            n >>= 7
        return bytes(raw + bytes([n]))
    if isinstance(value, int):
        return integer(key << 3) + integer(value)
    return integer((key << 3) | 2) + integer(len(value)) + value


def trace_fixture(nonce, *, end=1900, source=558, draws=1, switches=True, lost=0, repeated=False,
                  render_tid=712, frame_ms=500, schedule_ms=200, snapshots=(1, 2000), drift_ns=0, clock=0):
    f = proto_field
    ms = 1_000_000
    offset = 100_000_000_000
    def log(t, sender, tag, text):
        return f(1, f(5, offset + t * ms) + f(2, sender) + f(6, tag.encode()) + f(8, text.encode()))
    begin = log(10, 801, "EG_COLD_TRACE", "BEGIN_" + nonce)
    logs = begin * (2 if repeated else 1) + log(1200, source, "ActivityTaskManager",
        "Displayed de.ernaehrung.demo/.MainActivity for user 0: +1s23ms") + log(end, 802, "EG_COLD_TRACE", "END_" + nonce)
    def atrace(tid, name):
        thread = f(2, tid) if tid is not None else b""
        return f(2, f(1, frame_ms * ms) + thread + f(3, f(2, ("B|711|" + name).encode())))
    events = atrace(711, "Choreographer#doFrame 252") + draws * atrace(render_tid, "DrawFrames 252")
    if switches:
        for tid in (711, 712):
            events += f(2, f(1, schedule_ms * ms) + f(4, f(2, 0) + f(6, tid)))
    clocks = b""
    for i, t in enumerate(snapshots):
        boot = t * ms
        pair = f(1, f(1, 1) + f(2, boot + offset + i * drift_ns)) + f(1, f(1, 6) + f(2, boot))
        clocks += f(1, f(6, pair))
    return clocks + f(1, f(39, logs)) + f(1, f(1, events + f(3, lost) + f(5, clock)))


class LauncherDiagnosticTest(unittest.TestCase):
    def test_platform_reports_state_and_both_clocks(self):
        raw = "Status: ok\nLaunchState: COLD\nActivity: de.ernaehrung.demo/.MainActivity\nTotalTime: 4193\nWaitTime: 4201\nComplete"
        self.assertEqual(startup.platform_times(raw, "COLD"), {
            "launchState": "COLD", "totalTimeMs": 4193, "waitTimeMs": 4201})
        for bad in (raw.replace("COLD", "HOT"), raw.replace("MainActivity", "Elsewhere"),
                    raw.replace("4193", "-1"), raw.replace("ok", "timeout"), raw + "\nActivity not started"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                startup.platform_times(bad, "COLD")

    def test_displayed_android_metric_must_match_this_launch(self):
        line = "12.345 I ActivityTaskManager: Displayed de.ernaehrung.demo/.MainActivity for user 0: +2s43ms"
        self.assertEqual(startup.displayed_time(line), 2043)
        self.assertEqual(startup.displayed_time(line.replace("+2s43ms", "+1m2s43ms")), 62043)
        self.assertEqual(startup.displayed_time(line.replace(".demo/.Main", ".demo/de.ernaehrung.demo.Main")
                                              .replace(" for user 0", "").replace("+2s43ms", "+43ms")), 43)
        for bad in ("", line + "\n" + line, line.replace(".MainActivity", ".Other"),
                    line.replace("+2s43ms", "+"), line.replace("user 0", "user 10")):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                startup.displayed_time(bad)

    def test_exact_real_visible_app_labels(self):
        xml = '<hierarchy><node package="de.ernaehrung.demo" text="A" bounds="[3,4][9,12]"/></hierarchy>'
        self.assertEqual(startup.bounds(xml, ["A"]), {"A": (3, 4, 9, 12)})
        for bad in (xml.replace("de.ernaehrung.demo", "system.ui"),
                    xml.replace('text="A"', 'text="A" visible-to-user="false"'),
                    xml.replace("[9,12]", "[1,3]"), xml.replace('text="A"', 'text="Approximate A"')):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                startup.bounds(bad, ["A"])

    def test_pixel_check_rejects_blank_faded_or_wrong_background(self):
        ref = bytes([80] * 12 + [245] * 40)
        self.assertTrue(startup.text_match(ref, ref))
        self.assertFalse(startup.text_match(bytes([245]*52), ref))
        self.assertFalse(startup.text_match(bytes([145]*12 + [245]*40), ref))
        self.assertFalse(startup.text_match(bytes([80]*12 + [150]*40), ref))
        with self.assertRaises(ValueError):
            startup.text_match(bytes([240]*52), bytes([240]*52))

    def test_final_digit_survives_the_long_common_prefix_only_when_pixel_exact(self):
        # The old whole-label average tolerates a missing digit after an unchanged prefix.
        width, height = 72, 10
        ref = bytearray([245] * (width * height))
        for y in range(2, 8):
            for x in range(2, 56):
                ref[y * width + x] = 80
        for y in range(2, 8):
            for x in range(63, 67):
                if y in (2, 7) or x in (63, 66):
                    ref[y * width + x] = 80
        box = startup.final_glyph_box(ref, width)
        self.assertEqual((63, 2, 67, 8), box)
        erased = bytearray(ref)
        for y in range(box[1], box[3]):
            for x in range(box[0], box[2]):
                erased[y * width + x] = 245
        self.assertTrue(startup.text_match(erased, ref))
        self.assertTrue(startup.exact_glyph(bytes(ref), ref, width, box))
        self.assertFalse(startup.exact_glyph(erased, ref, width, box))
        different = bytearray(ref)
        different[2 * width + 64] += 1
        self.assertFalse(startup.exact_glyph(different, ref, width, box))
        with self.assertRaises(ValueError):
            startup.final_glyph_box(bytes([245] * 64), 8)

    def test_first_visible_title_is_independent_of_resolved_home_data(self):
        samples = [{"file": str(n), "startMs": 10*n, "endMs": 10*n+4,
                    "title": n >= 1, "full": n == 3} for n in range(4)]
        self.assertEqual(startup.first_observed(samples, "title")["firstMatchingSampleEndMs"], 14)
        self.assertEqual(startup.first_observed(samples, "full")["firstMatchingSampleEndMs"], 34)
        samples[0]["title"] = True
        with self.assertRaisesRegex(ValueError, "baseline"):
            startup.first_observed(samples, "title")
        samples[-1]["full"] = False
        with self.assertRaisesRegex(ValueError, "final"):
            startup.first_observed(samples, "full")

    def test_compositor_waits_for_two_actual_launcher_frames_before_dispatch(self):
        ref = Mock(size=(360, 800), edges=set(range(300)))
        stale = Mock(size=ref.size, edges=set(range(400, 700)))
        shell = Mock()
        images = iter([stale, ref, stale, ref, ref, ref])
        focused = iter([True, True, True, True, False, True, True])
        with patch.object(startup, "launcher_focused", side_effect=lambda *_: next(focused)), \
                patch.object(startup, "launcher_hierarchy", return_value="workspace") as hierarchy, \
                patch.object(startup, "launcher_edges", side_effect=lambda image: image.edges), \
                patch.object(startup, "snapshot", side_effect=lambda adb: (next(images), ref.size)) as snaps, \
                patch.object(startup.time, "sleep"):
            image, _, xml = startup.launcher_baseline([], shell, "launcher/.Home", ref)
        self.assertEqual(image, ref)
        self.assertEqual(xml, "workspace")
        self.assertEqual(hierarchy.call_count, 2)
        self.assertEqual(snaps.call_count, 6)

    def test_resumed_home_requires_exact_component_and_focused_window(self):
        home = "com.android.launcher/.Home"
        activity = "  topResumedActivity=ActivityRecord{aa u0 com.android.launcher/.Home t1}"
        window = "  mCurrentFocus=Window{bb u0 com.android.launcher/com.android.launcher.Home}"
        for records, windows, expected in (
                (activity, window, True), (activity, window.replace(".Home}", ".Settings}"), False),
                (activity.replace("com.android.launcher/", "wrong.com.android.launcher/"), window, False),
                (activity, window.replace("u0", "u10"), False),
                (activity, "mFocusedApp=" + window, False)):
            with self.subTest(records=records, windows=windows):
                self.assertEqual(expected, startup.launcher_focused(Mock(side_effect=[records, windows]), home))

    def test_enrollment_rechecks_default_home_and_keeps_setup_out_of_measured_launches(self):
        setup = "com.google.android.googlesdksetup/.DefaultActivity"  # Original API 35 resolver on #334.
        home = "com.google.android.apps.nexuslauncher/.NexusLauncherActivity"
        other = "com.android.launcher/.Home"
        candidates = iter([setup, home, other, other, other])
        calls = []
        def shell(*args, **kwargs):
            calls.append(args)
            return next(candidates) if "resolve-activity" in args else "1"
        report = {}
        with patch.object(startup, "launcher_baseline", return_value=("image", (360, 800), "workspace")) as verify, \
                patch.object(startup.time, "sleep"):
            accepted, _ = startup.enroll_launcher([], shell, report)
        self.assertEqual(accepted, other)
        self.assertEqual([setup, home, other], [entry["resolvedComponent"] for entry in report["homeResolutionHistory"]])
        self.assertEqual([home, other], [call.args[2] for call in verify.call_args_list])
        self.assertFalse(any("start" in call or "install" in call for call in calls))

    def test_persistent_setup_fails_closed_before_installation(self):
        setup = "com.google.android.googlesdksetup/.DefaultActivity"
        def shell(*args, **kwargs):
            return setup if "resolve-activity" in args else "0"
        report = {}
        with patch.object(startup.time, "monotonic", side_effect=[0, 1, 2, 61]), \
                patch.object(startup.time, "sleep"), patch.object(startup, "launcher_baseline") as verify, \
                self.assertRaisesRegex(startup.LauncherNotReady, "before APK installation"):
            startup.enroll_launcher([], shell, report)
        self.assertEqual(report["homeResolutionHistory"][0]["resolvedComponent"], setup)
        verify.assert_not_called()

    def test_semantic_enrollment_requires_an_actionable_visible_workspace_item(self):
        xml = ('<hierarchy><node package="launcher" resource-id="launcher:id/hotseat">'
               '<node package="launcher" text="Camera" clickable="true" enabled="true" bounds="[1,8][9,18]" />'
               '</node></hierarchy>')
        for sample, expected in (
                (xml, xml), (xml.replace("id/hotseat", "id/dialog"), None),
                (xml.replace('package="launcher" text=', 'package="system.ui" text='), None),
                (xml.replace('enabled="true"', 'enabled="true" visible-to-user="false"'), None),
                (xml.replace("[9,18]", "[1,18]"), None)):
            with self.subTest(xml=sample):
                shell = Mock(side_effect=["UI hierarchy dumped to: path", sample])
                self.assertEqual(expected, startup.launcher_hierarchy(shell, "launcher/.Home"))

    def test_warm_requires_a_retained_process_after_activity_removal(self):
        reads = iter(["677", "733"])
        def shell(*args, **kwargs):
            if args[0].startswith("pidof"):
                return next(reads)
            if args[0] == "dumpsys":
                return "* Hist #0: ActivityRecord{a u0 com.android.launcher/.Launcher t10}"
            return ""
        with patch.object(startup, "wait_nodes"), self.assertRaisesRegex(ValueError, "Process died"):
            startup.prepare_warm(shell)

    def test_optional_trace_accepts_real_packets_and_rejects_truncation(self):
        self.assertEqual(startup.trace_packets(b"\x0a\x02\x08\x01\x0a\x02\x08\x02"), 2)
        for data in (b"", b"html", b"\x0a\x80", b"\x0a\x03\x08", b"\x0a\x00\x0a\x00"):
            with self.subTest(data=data), self.assertRaises(ValueError):
                startup.trace_packets(data)
        with tempfile.TemporaryDirectory() as tmp:
            missing = startup.catalog_trace([], lambda *args: "", Path(tmp))
            self.assertEqual(missing["status"], "UNAVAILABLE")
            self.assertFalse(list(Path(tmp).iterdir()))

    def test_cold_config_requests_perfetto_main_and_system_ids_with_both_tags(self):
        # AOSP protos/perfetto/common/android_log_constants.proto names MAIN LID_DEFAULT.
        config = re.search(r'android_log_config\s*\{([^{}]*)\}', startup.COLD_CONFIG).group(1)
        self.assertEqual(["LID_DEFAULT", "LID_SYSTEM"], re.findall(r"log_ids:\s*(\w+)", config))
        self.assertEqual(["EG_COLD_TRACE", "ActivityTaskManager"], re.findall(r'filter_tags:\s*"([^"]+)"', config))

    def test_cold_trace_requires_nonce_bracket_platform_draw_and_target_threads(self):
        def evidence(data, nonce="unique", pid="711", system="558"):
            return startup.cold_trace_evidence(data, nonce, pid, system)
        raw = trace_fixture("unique")
        proof = evidence(raw)
        self.assertEqual((100010000000, 101900000000, 1023, 1, 1), (proof["beginLogTimestampNs"], proof["endLogTimestampNs"],
                         proof["displayedMs"], proof["appDoFrameBegins"], proof["appDrawFramesBegins"]))
        for invalid in (trace_fixture("other"), trace_fixture("unique", end=1100), trace_fixture("unique", source=111),
                        trace_fixture("unique", draws=0), trace_fixture("unique", switches=False),
                        trace_fixture("unique", lost=1), trace_fixture("unique", repeated=True),
                        trace_fixture("unique", render_tid=711), trace_fixture("unique", render_tid=None),
                        trace_fixture("unique", render_tid=0), trace_fixture("unique", frame_ms=1),
                        trace_fixture("unique", frame_ms=1500), trace_fixture("unique", frame_ms=2000),
                        trace_fixture("unique", frame_ms=11), trace_fixture("unique", frame_ms=1199),
                        trace_fixture("unique", schedule_ms=1901), trace_fixture("unique", clock=4),
                        trace_fixture("unique", snapshots=(20, 2000)), trace_fixture("unique", snapshots=(1, 1800)),
                        trace_fixture("unique", drift_ns=2_000_000), raw[:-1],
                        proto_field(1, proto_field(39, 1)) + raw):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                evidence(invalid)
        with self.assertRaises(ValueError):
            evidence(raw, pid="710")
        # Both markers in an unrelated packet cannot certify an Android log event.
        fake = proto_field(1, proto_field(99, b"BEGIN_other...END_other")) + raw
        with self.assertRaises(ValueError):
            evidence(fake, nonce="other")

    def test_extra_force_stop_launch_keeps_screen_observers_outside_perfetto(self):
        for mode in ("valid", "missing-begin", "not-cold", "too-large"):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                trace = trace_fixture("other" if mode == "missing-begin" else "unique")
                calls = []
                launched = False
                def shell(*args, **kwargs):
                    nonlocal launched
                    calls.append(args)
                    if args == ("pidof " + startup.PACKAGE + " || true",):
                        return "711" if launched else ""
                    if args == ("pidof", "system_server"):
                        return "558"
                    if args[:2] == ("am", "start"):
                        self.assertEqual(("-W", "-f", startup.LAUNCHER_FLAGS, *startup.INTENT), args[2:])
                        launched = True
                        return ("Status: ok\nLaunchState: " + ("HOT" if mode == "not-cold" else "COLD") +
                                "\nActivity: " + startup.MAIN + "\nTotalTime: 1023\nWaitTime: 1045")
                    if args[0] == "stat":
                        return str(startup.TRACE_LIMIT if mode == "too-large" else len(trace))
                    return ""
                def command(args, **kwargs):
                    if "perfetto" in args:
                        calls.append(("trace-start",))
                        self.assertIn('name: "android.log"', kwargs["input"])
                        self.assertIn(str(startup.TRACE_LIMIT), kwargs["input"])
                    else:
                        self.assertIn("pull", args)
                        calls.append(("trace-pull",))
                        Path(args[-1]).write_bytes(trace)
                    return subprocess.CompletedProcess(args, 0, "ok", "")
                def nodes(*args):
                    calls.append(("semantic-home",))
                    return "<app-home/>", {}
                with (patch.object(startup.uuid, "uuid4", return_value=Mock(hex="unique")),
                      patch.object(startup, "launcher_focused", return_value=True),
                      patch.object(startup, "launcher_hierarchy", return_value="<launcher/>"),
                      patch.object(startup, "snapshot", side_effect=AssertionError("screen observer")),
                      patch.object(startup, "wait_nodes", side_effect=nodes),
                      patch.object(startup.time, "sleep"), patch.object(startup.subprocess, "run", side_effect=command)):
                    proof = startup.cold_start_trace(["adb", "-s", "emulator-5554"], shell, root, "launcher/.Home")
                self.assertEqual("TRACE_RECORDED" if mode == "valid" else "NOT_EVIDENCED", proof["status"])
                self.assertEqual(1, calls.count(("am", "force-stop", startup.PACKAGE)))
                if mode == "valid":
                    self.assertLess(calls.index(("trace-pull",)), calls.index(("semantic-home",)))
                    self.assertEqual("COLD", proof["platform"]["launchState"])
                    self.assertEqual(len(trace), proof["bytes"])


if __name__ == "__main__":
    unittest.main()
