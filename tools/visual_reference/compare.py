"""Enroll reviewed Android navigation crops and compare independent control frames.

Requires Pillow. Only 'enroll' writes reference images. 'compare' emits a JSON
result on stdout and fails unless all three held-out controls match their tabs.
"""
import argparse
import csv
import hashlib
import json
import math
import re
import sys
from tempfile import TemporaryDirectory
from pathlib import Path

from PIL import Image, ImageChops


# Keys are the selected Android tabs, including Lager when reached via Katalog.
STATES = {"start": ("home_ready", "home_restored"), "mehr": ("more_ready", "more_restored"),
          "lager": ("catalog_ready", "empty_result_ready")}
SCALES = ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
IDENTITY = ("commit", "runId", "runAttempt", "captureId")
FORMAT = "eg-visual-navigation-reference-v1"
METHOD = "reviewed-five-tab-labels-rgb-l1-v2"
TABS = ("start", "lager", "scan", "planung", "mehr")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def valid_identity(identity):
    return (re.fullmatch(r"[0-9a-f]{40}", identity["commit"])
            and re.fullmatch(r"[0-9a-f]{32}", identity["captureId"])
            and all(re.fullmatch(r"[1-9]\d*", str(identity[k])) for k in ("runId", "runAttempt")))


def sha256(path):
    with path.open("rb") as handle:
        return hashlib.file_digest(handle, "sha256").hexdigest()


def read_csv(path):
    with path.open(newline="", encoding="utf-8") as handle:
        return list(csv.DictReader(handle))


class Capture:
    def __init__(self, directory):
        self.directory = directory
        lines = (directory / "sha256sums.txt").read_text().splitlines()
        entries = [line.split("  ", 1) for line in lines]
        self.checksums = {name: digest for digest, name in entries}
        require(len(entries) == len(self.checksums), "Duplicate artifact checksums")
        capture = json.loads(self.checked("capture.json").read_text())
        result = json.loads(self.checked("visual-result.json").read_text())
        require(capture["format"] == "eg-animated-ui-capture-v1" and capture["status"] == "CAPTURED"
                and result["status"] == "RECORDED_AND_ALIGNED", "Complete, clock-aligned recording required")
        self.identity = {key: capture[key] for key in IDENTITY}
        require(all(capture[key] == result[key] for key in IDENTITY), "Capture and analysis provenance differ")
        require(valid_identity(self.identity), "Invalid capture provenance")
        require(capture["api"] == 35 and capture["animationScales"] == dict.fromkeys(SCALES, 1.0),
                "Expected API 35 with animations enabled")
        require(capture["testClass"] == "de.ernaehrung.demo.VisualRuntimeOnDeviceTest"
                and capture["testMethod"] == "catalogSearchThroughMoreAndBack", "Unexpected Android scenario")
        self.checked("screen.mp4")
        self.movie = self.checksums["screen.mp4"]
        self.profile = {key: capture[key] for key in ("api", "fingerprint", "displaySize", "density")}
        self.profile.update({key: capture.get(key) for key in ("systemFontScale", "systemNightMode", "configuration")})
        self.size = (result["stream"]["width"], result["stream"]["height"])
        self.profile["videoSize"] = list(self.size)
        events = read_csv(self.checked("events.csv"))
        self.events = {row["event"]: int(row.get("stateFrame") or row["nearestFrame"]) for row in events}
        require(len(events) == len(self.events), "Duplicate event")
        self.frames = read_csv(self.checked("frame-series.csv"))

    def checked(self, relative):
        path = self.directory / relative
        require(sha256(path) == self.checksums[relative], f"Artifact checksum mismatch: {relative}")
        return path

    def image(self, event, crop):
        index = self.events[event]
        require(0 <= index < len(self.frames) and int(self.frames[index]["frame"]) == index,
                f"Invalid video index for {event}")
        name = f"frames/source-{index}.png"
        with Image.open(self.checked(name)) as frame:
            require(frame.size == self.size, "Video and decoded frame dimensions differ")
            left, top, right, bottom = crop
            require(0 <= left < right <= frame.width and 0 <= top < bottom <= frame.height,
                    "Navigation crop is outside the recorded display")
            image = frame.convert("RGB").crop(crop)
        source = {"event": event, "frame": index, "ptsSeconds": self.frames[index]["ptsSeconds"],
                  "originalPngSha256": self.checksums[name]}
        return image, source


def distance(left, right):
    require(left.mode == right.mode == "RGB" and left.size == right.size, "Incompatible image rasters")
    return sum((index % 256) * count for index, count in enumerate(ImageChops.difference(left, right).histogram()))


def classify(image, refs, expected):
    require(set(refs) == set(STATES) and expected in STATES, "Unexpected navigation references or target")
    require(image.width >= len(TABS) and image.width % len(TABS) == 0 and
            all(reference.size == image.size for reference in refs.values()), "Expected five equal-width tab labels")
    cell_width = image.width // len(TABS)
    labels, separations = {}, []
    for index, tab in enumerate(TABS):
        box = (index * cell_width, 0, (index + 1) * cell_width, image.height)
        observed = image.crop(box)
        originals = {state: reference.crop(box) for state, reference in refs.items()}
        scores = {state: distance(observed, original) for state, original in originals.items()}
        # Reject missing, flat-filled cells independently of their RGB distances.
        nonuniform = all(any(low < high for low, high in raster.getextrema())
                      for raster in (observed, *originals.values()))
        labels[tab] = {"referenceRgbL1": scores, "nonuniform": nonuniform}
        if tab in STATES:
            separation = min(distance(originals[tab], other) for state, other in originals.items() if state != tab)
            separations.append(separation)
            active = scores[tab]
            inactive = min(score for state, score in scores.items() if state != tab)
            status = "UNVERIFIED"
            if nonuniform and 2 * min(active, inactive) < separation:
                status = "ACTIVE" if active < inactive else "INACTIVE"
            labels[tab].update(status=status, activeInactiveSeparation=separation)

    # Scan and Planung were never selected in the reviewed source. Require proximity to EVERY
    # observed inactive appearance, using the smallest measured on/off separation of these
    # equally sized label cells. An unfamiliar appearance is unverified, never classified active.
    guard_separation = min(separations)
    for tab in TABS:
        if tab not in STATES:
            guard = labels[tab]
            consistent = guard["nonuniform"] and 2 * max(guard["referenceRgbL1"].values()) < guard_separation
            guard.update(status="INACTIVE_REFERENCE_MATCH" if consistent else "UNVERIFIED",
                         guardSeparation=guard_separation)

    selected = [tab for tab, label in labels.items() if label["status"] == "ACTIVE"]
    if len(selected) != 1 or any(label["status"] == "UNVERIFIED" for label in labels.values()):
        return {"status": "INCONCLUSIVE", "expected": expected, "selected": None, "labels": labels}
    selected_tab = selected[0]
    return {"status": "MATCH" if selected_tab == expected else "WRONG_TAB",
            "expected": expected, "selected": selected_tab, "labels": labels}


def enroll(capture, directory, crop):
    require(not directory.exists(), "Reference directory already exists")
    refs, sources = {}, {}
    for state, (reference_event, _) in STATES.items():
        refs[state], sources[state] = capture.image(reference_event, crop)
    require(all(classify(image, refs, state)["status"] == "MATCH" for state, image in refs.items()),
            "Reference states are identical, blank or ambiguous")
    directory.parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=directory.parent) as temp:
        staging = Path(temp) / "reference"
        staging.mkdir()
        for state, image in refs.items():
            path = staging / f"{state}.png"
            image.save(path)
            sources[state]["cropPngSha256"] = sha256(path)
        manifest = {"format": FORMAT, "source": capture.identity, "videoSha256": capture.movie,
                    "profile": capture.profile, "cropLTRB": crop, "references": sources}
        (staging / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
        result = compare(capture, staging)
        require(result["status"] == "MATCH", "Independent controls did not confirm reference states: "
                + str({key: item["status"] for key, item in result["controls"].items()}))
        staging.rename(directory)
        return result


def compare(capture, directory):
    manifest = json.loads((directory / "manifest.json").read_text())
    require(manifest["format"] == FORMAT and set(manifest["references"]) == set(STATES),
            "Expected three reviewed navigation references")
    require(valid_identity(manifest["source"]) and re.fullmatch(r"[a-f0-9]{64}", manifest["videoSha256"]),
            "Invalid reference video identity")
    same_capture = capture.identity == manifest["source"]
    result = {"method": METHOD, "capture": capture.identity, "reference": manifest["source"], "controls": {}}
    if capture.profile != manifest["profile"] or (not same_capture and any(
            capture.profile[key] is None for key in ("systemFontScale", "systemNightMode", "configuration"))):
        return {**result, "status": "PROFILE_UNVERIFIED", "currentProfile": capture.profile,
                "referenceProfile": manifest["profile"]}
    if same_capture:
        require(manifest["videoSha256"] == capture.movie, "Same capture has a different movie hash")
    else:
        require(manifest["videoSha256"] != capture.movie, "Different capture identities reuse the same video")
    refs = {}
    crop = manifest["cropLTRB"]
    require(crop[0] == 0 and crop[2] == capture.size[0], "Reviewed label strip must span the full display width")
    used = set()
    for state, (reference_event, _) in STATES.items():
        entry = manifest["references"][state]
        require(entry["event"] == reference_event and entry["frame"] not in used, "Invalid reference frame assignment")
        require(isinstance(entry["frame"], int) and entry["frame"] >= 0 and math.isfinite(float(entry["ptsSeconds"]))
                and re.fullmatch(r"[a-f0-9]{64}", entry["originalPngSha256"]), "Invalid review frame provenance")
        used.add(entry["frame"])
        path = directory / f"{state}.png"
        require(sha256(path) == entry["cropPngSha256"], "Review image hash mismatch")
        with Image.open(path) as file:
            refs[state] = file.convert("RGB")
        if same_capture:
            original, source = capture.image(reference_event, crop)
            require(all(source[key] == entry[key] for key in source) and distance(original, refs[state]) == 0,
                    "Reviewed reference is not the declared source crop")
    require(all(classify(refs[state], refs, state)["status"] == "MATCH" for state in STATES),
            "Unusable reference set")
    if not same_capture:
        used.clear()
    for state, (_, control_event) in STATES.items():
        image, source = capture.image(control_event, crop)
        require(source["frame"] not in used, "Control must be an independent video frame")
        used.add(source["frame"])
        result["controls"][state] = {**source, **classify(image, refs, state)}
    outcomes = {item["status"] for item in result["controls"].values()}
    result["status"] = "WRONG_TAB" if "WRONG_TAB" in outcomes else "INCONCLUSIVE" if "INCONCLUSIVE" in outcomes else "MATCH"
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("enroll", "compare"))
    parser.add_argument("capture", type=Path)
    parser.add_argument("reference", type=Path)
    parser.add_argument("--crop", nargs=4, type=int, metavar=("LEFT", "TOP", "RIGHT", "BOTTOM"))
    args = parser.parse_args()
    try:
        capture = Capture(args.capture)
        if args.action == "enroll":
            require(args.crop is not None, "Enrollment requires the manually reviewed navigation rectangle")
            result = enroll(capture, args.reference, args.crop)
        else:
            result = compare(capture, args.reference)
    except (KeyError, IndexError, TypeError, OSError, ValueError) as error:
        result = {"status": "INVALID_EVIDENCE", "reason": str(error)}
    print(json.dumps(result, indent=2))
    return 0 if result["status"] == "MATCH" else 1


if __name__ == "__main__":
    sys.exit(main())
