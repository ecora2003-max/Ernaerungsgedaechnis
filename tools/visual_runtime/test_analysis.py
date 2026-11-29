"""Host-only checks using a generated ffmpeg test pattern; no app evidence."""
import json
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest

from analyze import EVENTS, MAGIC, analyze, read_events, read_frame_clock


class ClockTest(unittest.TestCase):
    def test_clock_rejects_missing_drift_and_different_counts(self):
        ticks = [1000000000, 1050000000, 1100000000]
        meta = MAGIC + struct.pack("<IqI3Q", 2, 0, 3, *ticks)
        self.assertEqual(read_frame_clock(meta, [0, .05, .10]), ticks)
        for data, pts in ((meta, [0, .05]), (meta, [0, .02, .10]), (b"", [0, .05, .10])):
            with self.assertRaises(ValueError):
                read_frame_clock(data, pts)

    def test_missing_and_nonmonotone_events_fail(self):
        with self.assertRaises(ValueError):
            read_events("launch_begin 1\nhome_ready 2")
        with self.assertRaises(ValueError):
            read_events("\n".join(e + " 1" for e in EVENTS))

    def test_video_only_then_synchronized_fixture(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            proof = dict(commit="synthetic", runId="host-fixture", runAttempt="1", captureId="fixture",
                         status="CAPTURED", api=35, animationScales={key: 1.0 for key in
                         ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")})
            (root / "capture.json").write_text(json.dumps(proof))
            movie = root / "screen.mp4"
            subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i",
                            "testsrc2=size=160x240:rate=20:duration=4", "-c:v", "libx264",
                            "-threads", "1", "-preset", "ultrafast", str(movie)], check=True)
            ticks = [1000000000 + i * 50000000 for i in range(80)]
            (root / "events-logcat.txt").write_text("\n".join(
                f"{event} {ticks[1 + i * 4]}" for i, event in enumerate(EVENTS)))
            result = {}
            analyze(root, result)
            self.assertEqual(result["status"], "RECORDED_WITHOUT_EVENT_ALIGNMENT")
            self.assertTrue((root / "contact-sheet.png").is_file())
            # Add a test-only payload with AOSP's byte layout. No part of this
            # fixture is ever uploaded as visual evidence of the Android app.
            with movie.open("ab") as output:
                output.write(MAGIC + struct.pack("<IqI80Q", 2, 0, 80, *ticks))
            analyze(root, result)
            self.assertEqual(result["status"], "RECORDED_AND_ALIGNED")
            self.assertEqual(result["frameCount"], 80)
            self.assertEqual(len(result["phases"]), 10)
            self.assertTrue((root / "frames/source-1.png").is_file())


if __name__ == "__main__":
    unittest.main()
