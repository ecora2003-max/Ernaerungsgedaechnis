"""Align Android screenrecord frames with UiAutomator events on the device's elapsed clock."""
from bisect import bisect_left, bisect_right
import argparse
import csv
import hashlib
import json
from pathlib import Path
import re
import struct
import subprocess
import sys


from scenarios import CATALOG, SCENARIOS


MAGIC = b"#VV1NSC0PET1ME2#"


def read_events(log, scenario, *, allow_prefix=False):
    entries = [line.split() for line in log.splitlines() if re.fullmatch(r"[a-z_]+ \d+", line.strip())]
    expected = scenario.events[:len(entries)] if allow_prefix else scenario.events
    if not entries or tuple(name for name, tick in entries) != expected:
        raise ValueError("Missing, repeated or out-of-order instrumentation checkpoints")
    ticks = [int(tick) for name, tick in entries]
    if any(right <= left for left, right in zip(ticks, ticks[1:])):
        raise ValueError("Non-increasing instrumentation clock")
    return ticks


def read_frame_clock(raw, pts):
    # AOSP Android 15 frameworks/av/cmds/screenrecord/screenrecord.cpp,
    # writeWinscopeMetadata: magic, uint32 version, int64 offset, uint32
    # count, then one elapsedRealtimeNano timestamp per encoded video frame.
    if not pts or raw.count(MAGIC) != 1:
        raise ValueError("Missing unique Android screenrecord Winscope v2 clock")
    pos = raw.index(MAGIC) + len(MAGIC)
    version, _, count = struct.unpack_from("<IqI", raw, pos)
    if version != 2 or count != len(pts):
        raise ValueError("Winscope frame count disagrees with decoded video")
    ticks = list(struct.unpack_from(f"<{count}Q", raw, pos + 16))
    if any(b <= a for a, b in zip(ticks, ticks[1:])) or any(b <= a for a, b in zip(pts, pts[1:])):
        raise ValueError("Ambiguous frame order")
    # MP4 timescale quantization is expected. Large drift breaks attribution.
    if max(abs((tick - ticks[0]) / 1e9 - (p - pts[0])) for tick, p in zip(ticks, pts)) > 0.005:
        raise ValueError("MP4 presentation time drifts from screenrecord's elapsed clock")
    return ticks


def csv_file(path, headers, rows):
    with path.open("w", newline="") as target:
        writer = csv.writer(target)
        writer.writerow(headers)
        writer.writerows(rows)


def run(*args):
    return subprocess.check_output(args, timeout=180)


def ffmpeg(movie):
    return ["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-y", "-i", str(movie), "-map", "0:v:0"]


def measure(movie, ticks, pts):
    # Compare a downsampled central viewport. Status/navigation bars are
    # excluded. These values describe the recording, not display jank or FPS.
    pixels = 80 * 112
    args = [*ffmpeg(movie), "-vf", "scale=80:128,crop=80:112:0:8,format=gray", "-vsync", "0",
            "-enc_time_base", "1:1000000", "-pix_fmt", "gray", "-f", "rawvideo", "-"]
    rows = []
    previous = None
    with subprocess.Popen(args, stdout=subprocess.PIPE) as pipe:
        for i, pt in enumerate(pts):
            frame = pipe.stdout.read(pixels)
            if len(frame) != pixels:
                raise ValueError("Decoded pixel series ended early")
            changed = 0
            total = 0
            if previous is not None:
                for left, right in zip(previous, frame):
                    delta = abs(left - right)
                    total += delta
                    changed += delta > 12
            rows.append([i, pt, ticks[i] if ticks else "", round((pt - pts[i - 1]) * 1000, 3) if i else 0,
                         round(total / pixels, 4), round(changed / pixels, 5)])
            previous = frame
        if pipe.stdout.read(1) or pipe.wait(timeout=20) != 0:
            raise ValueError("Decoded pixel series differs from ffprobe")
    return rows


def select(indices):
    return "select=" + "+".join("eq(n\\," + str(i) + ")" for i in indices)


def contact(movie, folder, frames, labels):
    nearest = sorted(set(frames))
    grid = f"tile=4x{(len(nearest) + 3) // 4}:padding=3:color=white"
    run(*ffmpeg(movie), "-vf", select(nearest) + ",scale=180:-2," + grid, "-frames:v", "1", str(folder / "contact-sheet.png"))
    csv_file(folder / "contact-index.csv", ["position", "sourceFrame", "events"], [
        (i, frame, " ".join(e for e, f in zip(labels, frames) if f == frame)) for i, frame in enumerate(nearest)])


def write_event_bounds(path, names, events, ticks):
    rows = []
    for name, when in zip(names, events):
        before = bisect_right(ticks, when) - 1
        after = bisect_left(ticks, when)
        bounded = before >= 0 and after < len(ticks)
        rows.append([name, when, "BRACKETED" if bounded else "OUTSIDE_RECORDING",
                     before if before >= 0 else "", after if after < len(ticks) else ""])
    csv_file(path, ["event", "deviceElapsedNs", "alignment", "frameBefore", "frameAfter"], rows)


def analyze(folder, result, expected_scenario=CATALOG):
    capture = json.loads((folder / "capture.json").read_text())
    result.update(commit=capture["commit"], runId=capture["runId"], captureId=capture["captureId"],
                  runAttempt=capture["runAttempt"], tool="Android screenrecord + ffmpeg")
    # Original catalog captures predate the explicit scenario field. Their
    # exact class/method must still match. A backup can never accept one.
    name = capture.get("scenario", "catalog")
    if (name != expected_scenario.name or capture.get("testClass") != expected_scenario.test_class or
            capture.get("testMethod") != expected_scenario.method):
        raise ValueError("Recording does not match the requested Android scenario")
    result["scenario"] = name
    movie = folder / "screen.mp4"
    probe = json.loads(run("ffprobe", "-v", "error", "-select_streams", "v:0", "-show_frames",
                           "-show_entries", "stream=codec_name,width,height,time_base:frame=best_effort_timestamp_time",
                           "-show_streams", "-of", "json", str(movie)))
    (folder / "ffprobe.json").write_text(json.dumps(probe) + "\n")
    pts = [float(f["best_effort_timestamp_time"]) for f in probe["frames"]]
    if len(pts) < 2 or any(b <= a for a, b in zip(pts, pts[1:])):
        raise ValueError("Video has insufficient ordered frames")
    ticks = None
    try:
        ticks = read_frame_clock(movie.read_bytes(), pts)
    except (ValueError, struct.error) as error:
        result["alignmentProblem"] = str(error)
    series = measure(movie, ticks, pts)
    csv_file(folder / "frame-series.csv", ["frame", "ptsSeconds", "deviceElapsedNs", "intervalMs",
             "meanAbsoluteLumaDelta_0to255", "fractionChangedByMoreThan12"], series)
    result.update(frameCount=len(pts), stream=probe["streams"][0], reviewRequired=True)
    # Preserve independent PTS/changes and a chronological contact sheet even
    # when no clock correlation or completed scenario can be demonstrated.
    samples = [i * (len(pts) - 1) // 11 for i in range(12)]
    contact(movie, folder, samples, [])
    if capture["api"] != 35 or capture["animationScales"] != {
        key: 1.0 for key in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
    }:
        raise ValueError("Visual instrumentation, real device, or animation scales unverified")
    event_log = folder / "events-logcat.txt"
    names = expected_scenario.events
    if capture["status"] != "CAPTURED":
        if ticks is not None and event_log.is_file():
            try:
                observed = read_events(event_log.read_text(), expected_scenario, allow_prefix=True)
            except ValueError as error:
                result["diagnosticAlignmentProblem"] = str(error)
            else:
                filename = "diagnostic-event-bounds.csv"
                write_event_bounds(folder / filename, names, observed, ticks)
                result.update(diagnosticEventBounds=filename, diagnosticEventCount=len(observed))
        raise ValueError("Visual instrumentation, real device, or animation scales unverified")
    events = read_events(event_log.read_text(), expected_scenario)
    csv_file(folder / "events.csv", ["event", "deviceElapsedNs"], zip(names, events))
    if ticks is None:
        result["status"] = "RECORDED_WITHOUT_EVENT_ALIGNMENT"
        return
    if not ticks[0] <= events[0] < events[-1] <= ticks[-1]:
        # A verified clock exposes a genuine missing part of the recording.
        # Keep bounded observations and leave missing screen evidence empty.
        write_event_bounds(folder / "events.csv", names, events, ticks)
        result.update(status="RECORDED_INCOMPLETE_EVENT_RANGE", alignmentProblem="Events extend past recorded frames")
        return
    frames = []
    event_rows = []
    chosen = set()
    for name, when in zip(names, events):
        before = max(0, bisect_right(ticks, when) - 1)
        after = min(len(ticks) - 1, bisect_left(ticks, when))
        nearest = min([before, after], key=lambda i: abs(ticks[i] - when))
        # After the final marker, instrumentation deliberately switches to a
        # system surface to bracket the recording. Never enroll cleanup UI as
        # the final app state. Preserve the true nearest frame separately.
        state_frame = before if name == names[-1] else nearest
        frames.append(state_frame)
        chosen.update([before, after])
        event_rows.append([name, when, before, after, nearest, round((ticks[nearest] - when) / 1e6, 3), state_frame])
    indices = sorted(chosen)
    frame_dir = folder / "frames"
    frame_dir.mkdir(exist_ok=True)
    run(*ffmpeg(movie), "-vf", select(indices), "-vsync", "0", "-start_number", "0", str(frame_dir / "%03d.png"))
    for seq, idx in enumerate(indices):
        (frame_dir / f"{seq:03}.png").rename(frame_dir / f"source-{idx}.png")
    csv_file(folder / "events.csv", ["event", "deviceElapsedNs", "frameBefore", "frameAfter", "nearestFrame",
             "nearestMinusEventMs", "stateFrame"], event_rows)
    contact(movie, folder, frames, names)
    phases = []
    for i in range(0, len(names), 2):
        # The before-frame provides the baseline. Stop at the first actual
        # sample on/after the semantic checkpoint, recording the sampling gap.
        lo = event_rows[i][2]
        hi = event_rows[i + 1][3]
        changed = sum(row[5] >= 0.005 for row in series[lo + 1:hi + 1])
        phases.append({"from": names[i], "to": names[i + 1],
                       "eventIntervalMs": round((events[i + 1] - events[i]) / 1e6, 3),
                       "firstFrame": lo, "lastFrame": hi, "changedFrames": changed})
    result["phases"] = phases
    # Visible scrolling is required in both directions. Pixel differences are
    # a motion check, not a quantitative judgement of animation smoothness.
    for phase in phases:
        if phase["from"] in expected_scenario.scroll_starts and phase["changedFrames"] < 2:
            raise ValueError("Insufficient recorded motion for " + phase["from"])
    result["status"] = "RECORDED_AND_ALIGNED"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("scenario", choices=SCENARIOS, nargs="?", default="catalog")
    args = parser.parse_args()
    out = args.directory
    out.mkdir(parents=True, exist_ok=True)
    result = {"status": "NOT_EVIDENCED"}
    try:
        analyze(out, result, SCENARIOS[args.scenario])
    except (KeyError, OSError, ValueError, struct.error, subprocess.SubprocessError) as error:
        result["reason"] = str(error)
    (out / "visual-result.json").write_text(json.dumps(result, indent=2) + "\n")
    checksums = []
    for file in sorted(out.rglob("*")):
        if file.is_file() and file.name != "sha256sums.txt":
            with file.open("rb") as stream:
                checksums.append(hashlib.file_digest(stream, "sha256").hexdigest() + "  " + str(file.relative_to(out)))
    (out / "sha256sums.txt").write_text("\n".join(checksums) + "\n")
    print(result["status"], result.get("reason", ""))
    # Preserve partial evidence above, but do not pass the temporal acceptance gate.
    return int(result["status"] != "RECORDED_AND_ALIGNED")


if __name__ == "__main__":
    sys.exit(main())
