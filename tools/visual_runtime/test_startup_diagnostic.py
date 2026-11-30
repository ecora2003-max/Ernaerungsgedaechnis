import tempfile
from pathlib import Path
import unittest
from unittest.mock import Mock, patch

import startup_diagnostic as startup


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


if __name__ == "__main__":
    unittest.main()
