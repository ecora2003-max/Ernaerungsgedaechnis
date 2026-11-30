"""Audit a visual Actions ZIP using its independently obtained GitHub SHA-256.

Default: inspect in place. --extract MEMBER (repeatable) makes an isolated
private review directory. Hold a shared directory lock during external review,
e.g. flock -s /tmp/eg-visual-review-... YOUR_COMMAND. --cache DIR shows a cleanup
plan. Add --apply to remove only the verified unmodified extracted copies.
The archive is opened read-only and never removed. Negative reports stay negative.
"""
import argparse
import csv
import fcntl
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import stat
import struct
import sys
import tempfile
from zipfile import BadZipFile, ZipFile

from visual_runtime.scenarios import SCENARIOS

MARKER = ".eg-resource-evidence-v1"
PREFIX = "eg-visual-review-"
HASH = re.compile(r"[0-9a-f]{64}")
KEYS = ("commit", "runId", "runAttempt", "captureId", "scenario")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def checked_names(archive):
    names = set()
    total = 0
    for info in archive.infolist():
        name = info.orig_filename
        require(name == info.filename and name not in names and not info.is_dir()
                and all(part not in ("", ".", "..") for part in name.split("/"))
                and re.fullmatch(r"[A-Za-z0-9_./-]+", name)
                and name != MARKER and not name.startswith(".")
                and stat.S_IFMT(info.external_attr >> 16) in (0, stat.S_IFREG),
                f"Unsafe or duplicate ZIP entry: {name!r}")
        total += info.file_size
        names.add(name)
    require(len(names) <= 4096 and total <= 512 * 1024**2, "Archive exceeds visual review limits")
    return names


def csv_rows(archive, member):
    with archive.open(member) as data, io.TextIOWrapper(data, encoding="utf-8") as text:
        return list(csv.DictReader(text))


def shared_build(archive, hashes, capture, required):
    members = {"visual-build.json", "apk-consumer.json"}
    present = members & hashes.keys()
    if not present and not required:
        return None
    require(present == members, "Missing shared APK provenance")
    producer = json.loads(archive.read("visual-build.json"))
    consumer = json.loads(archive.read("apk-consumer.json"))
    require(producer.get("format") == "eg-visual-apks-v1"
            and producer.get("buildJob") == "build-apks"
            and producer.get("commit") == capture["commit"]
            and producer.get("runId") == capture["runId"]
            and isinstance(producer.get("repository"), str)
            and re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", producer["repository"])
            and re.fullmatch(r"[1-9][0-9]*", producer.get("buildAttempt", ""))
            and int(producer["buildAttempt"]) <= int(capture["runAttempt"])
            and consumer.get("testAttempt") == capture["runAttempt"]
            and re.fullmatch(r"[1-9][0-9]*", consumer.get("artifactId", ""))
            and consumer.get("manifestSha256") == hashes["visual-build.json"]
            and consumer.get("captureSha256") == hashes["capture.json"]
            and consumer.get("installedPairVerified") is True,
            "Invalid shared APK source or installation provenance")
    packages = producer.get("packages", {})
    filenames = {"de.ernaehrung.demo": "app-debug.apk",
                 "de.ernaehrung.demo.test": "app-debug-androidTest.apk"}
    require(set(packages) == set(filenames)
            and all(packages[p].get("file") == filename
                    and packages[p].get("sha256") == capture["apkSha256"][p]
                    and type(packages[p].get("bytes")) is int and packages[p]["bytes"] > 0
                    for p, filename in filenames.items()), "Shared APK pair differs from installed pair")
    return {"repository": producer["repository"], "artifactId": consumer["artifactId"],
            "manifestSha256": consumer["manifestSha256"], "buildAttempt": producer["buildAttempt"],
            "testAttempt": consumer["testAttempt"]}


def inspect(archive, expected_commit, expected_scenario, require_shared=False):
    names = checked_names(archive)
    hashes = {}
    for line in archive.read("sha256sums.txt").decode().splitlines():
        digest, name = line.split("  ", 1)
        require(HASH.fullmatch(digest) and name not in hashes, "Invalid checksum manifest")
        hashes[name] = digest
    require(set(hashes) == names - {"sha256sums.txt"}, "Incomplete checksum inventory")
    for name, digest in hashes.items():
        with archive.open(name) as data:
            require(hashlib.file_digest(data, "sha256").hexdigest() == digest, f"Checksum mismatch: {name}")
    hashes["sha256sums.txt"] = hashlib.sha256(archive.read("sha256sums.txt")).hexdigest()
    capture = json.loads(archive.read("capture.json"))
    result = json.loads(archive.read("visual-result.json"))
    scenario = SCENARIOS[expected_scenario]
    require(capture["format"] == "eg-animated-ui-capture-v1" and expected_commit == capture["commit"]
            and re.fullmatch("[0-9a-f]{40}", expected_commit) and capture["scenario"] == scenario.name
            and capture["testClass"] == scenario.test_class and capture["testMethod"] == scenario.method
            and all(capture[key] == result[key] for key in KEYS)
            and re.fullmatch("[0-9a-f]{32}", capture["captureId"])
            and all(re.fullmatch("[1-9][0-9]*", capture[k]) for k in ("runId", "runAttempt")), "Invalid provenance")
    apks = capture["apkSha256"]
    require(set(apks) == {"de.ernaehrung.demo", "de.ernaehrung.demo.test"}
            and all(HASH.fullmatch(h) for h in apks.values()), "Missing APK identity")
    producer = shared_build(archive, hashes, capture, require_shared)
    profile = {k: capture[k] for k in ("api", "fingerprint", "displaySize", "density", "fontScale", "uiMode",
                                         "animationScales", "configuration")}
    require(all(v is not None and v != "" for v in profile.values()), "Missing device profile")
    status = result["status"]
    aligned = status == "RECORDED_AND_ALIGNED"
    require(aligned or status in {"NOT_EVIDENCED", "RECORDED_WITHOUT_EVENT_ALIGNMENT",
                                  "RECORDED_INCOMPLETE_EVENT_RANGE"}, "Unknown visual result")
    if aligned:
        require(capture["status"] == "CAPTURED" and capture["api"] == 35 and profile["animationScales"] == {
            k: 1.0 for k in ("animator_duration_scale", "window_animation_scale", "transition_animation_scale")
        }, "Missing animated device capture")
        verify_criteria(archive, scenario, result)
    reference = "NO_REFERENCE_RESULT"
    if "visual-reference-result.json" in names:
        comparison = json.loads(archive.read("visual-reference-result.json"))
        reference = comparison["status"]
        if reference == "MATCH":
            require(aligned and scenario.name == "catalog"
                    and all(comparison["capture"][k] == capture[k] for k in KEYS if k != "scenario"),
                    "Reference result bound to a different capture")
    summary = {k: capture[k] for k in KEYS}
    summary.update(apkSha256=apks, profile=profile, captureStatus=capture["status"], visualStatus=status,
                   referenceStatus=reference, verifiedMarkerCount=len(scenario.events) if aligned else None,
                   mediaChecks="stored clocks and frame artifacts; no new video decode", humanReview="separate", memberCount=len(names), expandedBytes=sum(x.file_size for x in archive.infolist()))
    summary["sharedBuild"] = producer
    return summary, hashes


def verify_movie_clock(archive, times):
    # Android 15 screenrecord embeds a single Winscope v2 elapsed clock. Read in
    # chunks so checking the producer's timeline does not require materializing the MP4.
    magic = b"#VV1NSC0PET1ME2#"
    position = None
    with archive.open("screen.mp4") as movie:
        header = movie.read(8)
        require(header[4:8] == b"ftyp", "Missing MP4 header")
        carry = header
        offset = len(header)
        while chunk := movie.read(65536):
            window = carry + chunk
            index = window.find(magic)
            if index >= 0:
                require(position is None and window.find(magic, index + 1) < 0, "Duplicate movie clock")
                position = offset - len(carry) + index + len(magic)
            offset += len(chunk)
            carry = window[-(len(magic)-1):]
        require(position is not None, "Missing movie clock")
        movie.seek(position)
        header = movie.read(16)
        require(len(header) == 16, "Truncated movie clock")
        version, _, count = struct.unpack("<IqI", header)
        require(version == 2 and count == len(times), "Wrong movie clock count")
        raw = movie.read(8 * count)
        require(len(raw) == count * 8 and list(struct.unpack(f"<{count}Q", raw)) == times,
                "Movie and frame series clocks disagree")


def verify_criteria(archive, scenario, result):
    require(archive.getinfo("screen.mp4").file_size > 0, "Missing movie")
    passed = set(archive.read("instrumentation.txt").decode().splitlines())
    require({"INSTRUMENTATION_CODE: -1", "OK (1 test)", "INSTRUMENTATION_STATUS_CODE: 0",
             "INSTRUMENTATION_STATUS: class=" + scenario.test_class,
             "INSTRUMENTATION_STATUS: test=" + scenario.method} <= passed, "Missing instrumentation result")
    events = csv_rows(archive, "events.csv")
    log = re.findall(r"^([a-z][a-z0-9_]+) ([0-9]+)$", archive.read("events-logcat.txt").decode(), re.M)
    require([e["event"] for e in events] == list(scenario.events)
            and [(e["event"], e["deviceElapsedNs"]) for e in events] == log, "Wrong event stream")
    frames = csv_rows(archive, "frame-series.csv")
    times = [int(f["deviceElapsedNs"]) for f in frames]
    require(len(frames) == result["frameCount"] >= 2 and all(int(f["frame"]) == i for i, f in enumerate(frames))
            and all(x < y for x, y in zip(times, times[1:])), "Invalid frame timeline")
    verify_movie_clock(archive, times)
    last = -1
    for e in events:
        t, left, right, state = (int(e[k]) for k in ("deviceElapsedNs", "frameBefore", "frameAfter", "stateFrame"))
        require(t > last and 0 <= left <= right < len(frames) and right-left <= 1 and times[left] <= t <= times[right]
                and state in (left, right) and archive.getinfo(f"frames/source-{state}.png").file_size > 0,
                "Unverified event frame")
        if e["event"] == scenario.events[-1]:
            require(state == left, "Final state frame lies after the final app checkpoint")
        with archive.open(f"frames/source-{state}.png") as png:
            require(png.read(8) == b"\x89PNG\r\n\x1a\n", "Missing recorded PNG")
        last = t
    phases = result["phases"]
    require(len(phases) == len(events) // 2, "Incomplete phase list")
    for i, phase in enumerate(phases):
        start, end = events[2*i:2*i+2]
        lo, hi = int(start["frameBefore"]), int(end["frameAfter"])
        changed = sum(float(f["fractionChangedByMoreThan12"]) >= .005 for f in frames[lo+1:hi+1])
        require((phase["from"], phase["to"], phase["firstFrame"], phase["lastFrame"], phase["changedFrames"])
                == (start["event"], end["event"], lo, hi, changed)
                and (start["event"] not in scenario.scroll_starts or changed >= 2), "Missing phase or scroll motion")


def extract(archive, digest, hashes, members, parent):
    require(len(set(members)) == len(members) and set(members) <= hashes.keys(), "Unknown or repeated member")
    cache = Path(tempfile.mkdtemp(prefix=PREFIX, dir=parent)).absolute()
    # An interrupted extraction leaves an unmanaged directory, never a cleanup candidate.
    for name in members:
        path = cache / name
        path.parent.mkdir(parents=True, exist_ok=True)
        with archive.open(name) as source, path.open("xb") as target:
            shutil.copyfileobj(source, target)
    (cache / MARKER).write_text(json.dumps({"digest": digest, "members": members}))
    return cache


def cleanup(cache, digest, hashes, apply):
    cache = cache.absolute()
    require(cache.name.startswith(PREFIX), "Not a tool-generated cache")
    fd = os.open(cache, os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        root = os.fstat(fd)
        require(root.st_uid == os.getuid() and stat.S_IMODE(root.st_mode) == 0o700, "Not a private review cache")
        # Pin the directory inode even if its name is concurrently moved.
        pinned = Path(f"/proc/self/fd/{fd}")
        marker = pinned / MARKER
        require(stat.S_ISREG(marker.lstat().st_mode), "Invalid cache marker")
        meta = json.loads(marker.read_text())
        members = set(meta["members"])
        require(meta["digest"] == digest and members and members <= hashes.keys(), "Different archive/cache")
        dirs = {d for name in members for d in Path(name).parents if d != Path(".")}
        found = {p.relative_to(pinned) for p in pinned.rglob("*")}
        require(found == {Path(n) for n in members | {MARKER}} | dirs, "Unexpected cache contents")
        require(all(stat.S_ISDIR((pinned/d).lstat().st_mode) for d in dirs), "Unsafe cache directory")
        size = 0
        for name in members:
            path = pinned / name
            info = path.lstat()
            require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1, "Unsafe cache file")
            with path.open("rb") as source:
                require(hashlib.file_digest(source, "sha256").hexdigest() == hashes[name], "Modified cache member")
            size += info.st_size
        if apply:
            require(os.path.samestat(root, cache.lstat()), "Cache moved")
            for name in members:
                (pinned / name).unlink()
            for directory in sorted(dirs, key=lambda p: len(p.parts), reverse=True):
                (pinned / directory).rmdir()
            marker.unlink()
            cache.rmdir()
        return {"removedCopyBytes" if apply else "recoverableCopyBytes": size}
    finally:
        os.close(fd)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("archive", type=Path)
    parser.add_argument("--sha256", required=True, help="GitHub artifact digest")
    parser.add_argument("--commit", required=True)
    parser.add_argument("--scenario", required=True, choices=SCENARIOS)
    parser.add_argument("--require-shared-build", action="store_true", help="Require a verified build-once producer and installed pair")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--extract", action="append", metavar="MEMBER")
    mode.add_argument("--cache", type=Path, help="Inspect this tool's existing extracted cache")
    parser.add_argument("--parent", type=Path, help="Existing scratch parent of a new private cache")
    parser.add_argument("--apply", action="store_true", help="Remove verified disposable cache copies")
    args = parser.parse_args(argv)
    if (args.apply and not args.cache) or (args.parent and not args.extract):
        parser.error("--apply requires --cache, --parent requires --extract")
    digest = args.sha256.removeprefix("sha256:")
    with args.archive.open("rb") as src:
        require(HASH.fullmatch(digest) and hashlib.file_digest(src, "sha256").hexdigest() == digest,
                "GitHub archive digest differs")
        with ZipFile(src) as archive:
            summary, hashes = inspect(archive, args.commit, args.scenario, args.require_shared_build)
            summary["archiveSha256"] = digest
            if args.extract:
                summary["cache"] = str(extract(archive, digest, hashes, args.extract, args.parent))
            elif args.cache:
                summary.update(cleanup(args.cache, digest, hashes, args.apply))
    print(json.dumps(summary, sort_keys=True))
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (BadZipFile, OSError, ValueError, KeyError, TypeError) as error:
        sys.exit(str(error))
