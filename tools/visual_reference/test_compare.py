import csv
import json
import tempfile
import unittest
from pathlib import Path

from PIL import Image, ImageDraw

from compare import Capture, FORMAT, SCALES, STATES, classify, compare, enroll, sha256


class VisualReferenceTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.folder = self.root / "capture"
        self.baseline = self.root / "baseline"
        (self.folder / "frames").mkdir(parents=True)
        self.crop = [0, 5, 30, 10]
        self.identity = {"commit": "1" * 40, "runId": "123", "runAttempt": "1", "captureId": "2" * 32}
        manifest = dict(format="eg-animated-ui-capture-v1", status="CAPTURED", api=35,
                        fingerprint="test-emulator", displaySize="30x12", density="160",
                        systemFontScale=1.0, systemNightMode="Night mode: no",
                        configuration="config: en-rUS-port-v35", animationScales=dict.fromkeys(SCALES, 1.0),
                        testClass="de.ernaehrung.demo.VisualRuntimeOnDeviceTest", testMethod="catalogSearchThroughMoreAndBack",
                        **self.identity)
        (self.folder / "capture.json").write_text(json.dumps(manifest))
        (self.folder / "visual-result.json").write_text(json.dumps(
            dict(status="RECORDED_AND_ALIGNED", stream={"width": 30, "height": 12}, **self.identity)))
        (self.folder / "screen.mp4").write_bytes(b"opaque test fixture for upstream artifact hash")
        events, frames = [], []
        for group, (state, pair) in enumerate(STATES.items()):
            for visit, event in enumerate(pair):
                idx = group * 2 + visit
                image = Image.new("RGB", (30, 12), "white")
                draw = ImageDraw.Draw(image)
                draw.rectangle((group * 10, 6, group * 10 + 6, 9), fill=(30, 125 + visit, 30))
                draw.rectangle((0, 0, 29, 3), fill=(idx * 40, 0, 0))  # unrelated body content
                image.save(self.folder / f"frames/source-{idx}.png")
                events.append((event, idx))
                frames.append((idx, str(idx / 10)))
        for name, header, rows in (("events.csv", ("event", "nearestFrame"), events),
                                   ("frame-series.csv", ("frame", "ptsSeconds"), frames)):
            with (self.folder / name).open("w", newline="") as file:
                writer = csv.writer(file)
                writer.writerow(header)
                writer.writerows(rows)
        self.checksums()

    def checksums(self):
        files = sorted(p for p in self.folder.rglob("*") if p.is_file() and p.name != "sha256sums.txt")
        (self.folder / "sha256sums.txt").write_text("".join(
            f"{sha256(p)}  {p.relative_to(self.folder)}\n" for p in files))

    def test_held_out_frames_match_despite_content_and_encoding_differences(self):
        result = enroll(Capture(self.folder), self.baseline, self.crop)
        self.assertEqual("MATCH", result["status"])
        self.assertEqual(FORMAT, json.loads((self.baseline / "manifest.json").read_text())["format"])
        self.assertEqual(["home_restored", "more_restored", "empty_result_ready"],
                         [r["event"] for r in result["controls"].values()])
        self.assertEqual("MATCH", compare(Capture(self.folder), self.baseline)["status"])

    def test_swapped_state_is_detected_and_failed_enrollment_is_not_published(self):
        (self.folder / "frames/source-1.png").write_bytes((self.folder / "frames/source-2.png").read_bytes())
        self.checksums()
        with self.assertRaisesRegex(ValueError, "WRONG_TAB"):
            enroll(Capture(self.folder), self.baseline, self.crop)
        self.assertFalse(self.baseline.exists())

    def test_blank_tie_and_ambiguous_references_are_unusable(self):
        capture = Capture(self.folder)
        refs = {state: capture.image(events[0], self.crop)[0] for state, events in STATES.items()}
        for image in (Image.new("RGB", (30,5), "white"), Image.blend(refs["start"], refs["mehr"], 0.5)):
            self.assertEqual("INCONCLUSIVE", classify(image, refs, "start")["status"])
        refs["lager"] = refs["start"]
        self.assertEqual("INCONCLUSIVE", classify(refs["start"], refs, "start")["status"])

    def test_profile_change_missing_runtime_profile_and_reused_control(self):
        capture = Capture(self.folder)
        enroll(capture, self.baseline, self.crop)
        capture.profile["density"] = "320"
        self.assertEqual("PROFILE_UNVERIFIED", compare(capture, self.baseline)["status"])
        capture = Capture(self.folder)
        capture.profile["systemFontScale"] = None
        legacy = self.root / "legacy"
        enroll(capture, legacy, self.crop)
        capture.identity = dict(capture.identity, captureId="3" * 32)
        self.assertEqual("PROFILE_UNVERIFIED", compare(capture, legacy)["status"])
        capture = Capture(self.folder)
        capture.events["home_restored"] = capture.events["home_ready"]
        with self.assertRaisesRegex(ValueError, "independent"):
            compare(capture, self.baseline)

    def test_checksums_and_source_provenance_are_mandatory(self):
        capture = Capture(self.folder)
        enroll(capture, self.baseline, self.crop)
        (self.baseline / "start.png").write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "hash mismatch"):
            compare(capture, self.baseline)
        (self.folder / "screen.mp4").write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "checksum mismatch"):
            Capture(self.folder)

    def test_independent_recording_with_matching_profile_and_replayed_movie(self):
        capture = Capture(self.folder)
        enroll(capture, self.baseline, self.crop)
        capture.identity = dict(capture.identity, captureId="4" * 32, runAttempt="2")
        with self.assertRaisesRegex(ValueError, "reuse the same video"):
            compare(capture, self.baseline)
        capture.movie = "f" * 64
        self.assertEqual("MATCH", compare(capture, self.baseline)["status"])


if __name__ == "__main__":
    unittest.main()
