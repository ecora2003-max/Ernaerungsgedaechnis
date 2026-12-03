"""Measure ordinary MAIN/LAUNCHER starts on a fresh disposable API 35 AVD.

The APKs come from the verified visual producer. No instrumentation is launched.
Platform timings and host-clock screenshot sampling are separate measurements.
"""
from concurrent.futures import ThreadPoolExecutor
import argparse
import io
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import uuid
import xml.etree.ElementTree as ET

from capture import PACKAGE, SCALES, run

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from visual_apk_provenance import APKS, APK_ROOT, context, digest, require, write_json

OUT = Path("app/build/outputs/launcher-startup")
MAIN = PACKAGE + "/.MainActivity"
HOME_LABELS = ("Dein Alltag. Im Blick.", "Bekannte Produkte: 0")
INTENT = ("-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-n", MAIN)
LAUNCHER_FLAGS = "0x10200000"  # NEW_TASK | RESET_TASK_IF_NEEDED, identical for all measured starts.
NO_HISTORY_FLAGS = "0x50008000"  # NEW_TASK | CLEAR_TASK | NO_HISTORY, for warm preparation only.


def platform_times(raw, expected):
    fields = dict(re.findall(r"^(Status|LaunchState|Activity|TotalTime|WaitTime):\s*([^\n]+)", raw, re.M))
    require(fields.get("Status") == "ok" and fields.get("Activity") in
            (MAIN, PACKAGE + "/" + PACKAGE + ".MainActivity"), "Wrong launcher target or failed activity start")
    require(fields.get("LaunchState") == expected and "not started" not in raw.lower(), "Unexpected Android launch state")
    require(all(re.fullmatch(r"[0-9]+", fields.get(k, "")) for k in ("TotalTime", "WaitTime")),
            "Missing Android start -W timings")
    return {"launchState": expected, "totalTimeMs": int(fields["TotalTime"]), "waitTimeMs": int(fields["WaitTime"])}


def displayed_time(lines):
    activity = re.escape(PACKAGE) + r"/(?:" + re.escape(PACKAGE) + r")?\.MainActivity"
    found = re.findall(r"\bDisplayed " + activity + r"(?: for user 0)?: \+(?:(\d+)m(?!s))?(?:(\d+)s)?(?:(\d+)ms)?(?=\s|$)", lines)
    require(len(found) == 1 and any(found[0]), "Expected exactly one Displayed timing for this MainActivity")
    minutes, seconds, millis = (int(part or 0) for part in found[0])
    return minutes * 60000 + seconds * 1000 + millis


def bounds(xml, labels):
    root = ET.fromstring(xml)
    result = {}
    for label in labels:
        nodes = [n for n in root.iter("node") if n.get("package") == PACKAGE and n.get("text") == label
                 and n.get("visible-to-user", "true") == "true"]
        require(len(nodes) == 1, "Missing or ambiguous app label: " + label)
        m = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", nodes[0].get("bounds", ""))
        require(m, "Missing app label bounds")
        l, t, r, b = map(int, m.groups())
        require(l < r and t < b, "Empty app label bounds")
        result[label] = (l, t, r, b)
    return result


def wait_nodes(shell, labels):
    deadline = time.monotonic() + 16
    while time.monotonic() < deadline:
        try:
            raw = shell("uiautomator", "dump", "/data/local/tmp/eg-launcher-ui.xml", timeout=8)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            raw = ""
        if "dumped to" in raw.lower():
            xml = shell("cat", "/data/local/tmp/eg-launcher-ui.xml")
            try:
                return xml, bounds(xml, labels)
            except (ValueError, ET.ParseError):
                pass
        time.sleep(.15)
    raise ValueError("App content did not appear: " + ", ".join(labels))


def text_match(actual, reference):
    # Compare dark glyphs AND the light reference background. A flat splash or
    # a faded/half-drawn label cannot corroborate the actual semantic reference.
    require(len(actual) == len(reference) and len(actual) > 0, "Label image dimensions differ")
    ink = [i for i, v in enumerate(reference) if v < 160]
    paper = [i for i, v in enumerate(reference) if v > 210]
    require(len(ink) >= 8 and len(paper) >= 8, "Reference lacks distinguishable text")
    return (sum(abs(actual[i]-reference[i]) for i in ink) / len(ink) <= 16 and
            sum(abs(actual[i]-reference[i]) for i in paper) / len(paper) <= 12)


def snapshot(adb):
    from PIL import Image
    raw = subprocess.check_output([*adb, "exec-out", "screencap", "-p"], timeout=8)
    with Image.open(io.BytesIO(raw)) as image:
        w, h = image.size
        require(image.format == "PNG" and w < h, "Missing portrait device screenshot")
        return image.convert("L").resize((w // 3, h // 3), Image.Resampling.BOX), (w, h)


def final_glyph_box(pixels, width):
    # The verified reference label ends in a separated zero on the empty fixture.
    # Isolate its last ink-bearing column run; a common prefix must never attest its value.
    require(width > 0 and len(pixels) % width == 0, "Invalid label raster")
    ink = [i for i, value in enumerate(pixels) if value < 160]
    require(ink, "Missing resolved count glyph")
    columns = {i % width for i in ink}
    right = max(columns)
    left = right
    while left - 1 in columns:
        left -= 1
    rows = [i // width for i in ink if i % width >= left]
    require(any(x < left - 1 for x in columns) and right - left >= 2 and max(rows) - min(rows) >= 3,
            "No separate, distinguishable final count glyph")
    return left, min(rows), right + 1, max(rows) + 1


def exact_glyph(actual, reference, width, box):
    l, t, r, b = box
    return all(actual[y*width+l:y*width+r] == reference[y*width+l:y*width+r] for y in range(t, b))


def first_observed(samples, key):
    require(not samples[0][key], "Launcher baseline already shows target content")
    require(samples[-1][key], "No final screenshot with the verified home label")
    i = next(i for i, item in enumerate(samples) if item[key])
    return {"firstMatchingSample": samples[i]["file"], "previousSampleStartMs": max(0, samples[i-1]["startMs"]),
            "firstMatchingSampleEndMs": samples[i]["endMs"]}


def sample_result(directory, samples, rects, size):
    from PIL import Image
    with Image.open(directory / "reference.png") as reference:
        sx, sy = reference.width / size[0], reference.height / size[1]
        rois = []
        for label in HOME_LABELS:
            l, t, r, b = rects[label]
            require(0 <= l < r <= size[0] and 0 <= t < b <= size[1], "UI bounds outside visible display")
            box = (int(l*sx), int(t*sy), int(r*sx), int(b*sy))
            rois.append((box, reference.crop(box).tobytes()))
        count_box, count_label = rois[1]
        count_width = count_box[2] - count_box[0]
        zero_box = final_glyph_box(count_label, count_width)
        for row in samples:
            with Image.open(directory / row["file"]) as image:
                require(image.size == reference.size, "Display changed during sampling")
                title_box, title_reference = rois[0]
                row["homeTitleVisible"] = text_match(image.crop(title_box).tobytes(), title_reference)
                observed = image.crop(count_box).tobytes()
                row["resolvedCountDigitExact"] = exact_glyph(observed, count_label, count_width, zero_box)
                row["bothLabelsVisible"] = (row["homeTitleVisible"] and row["resolvedCountDigitExact"]
                                            and text_match(observed, count_label))
    # The home title may already be visible while the catalog count still shows Lädt.
    return {"firstSampledHomeTitle": first_observed(samples, "homeTitleVisible"),
            "firstSampledHomeWithResolvedCount": first_observed(samples, "bothLabelsVisible")}


def process_id(shell):
    value = shell("pidof " + PACKAGE + " || true")
    require(not value or re.fullmatch(r"[1-9]\d*", value), "Unexpected app process set")
    return value


def launcher_edges(image):
    from PIL import ImageFilter
    # The dock and icon row distinguish the launcher from our home page and
    # the Android splash. Ignore clocks, notification banners and navigation bars.
    w, h = image.size
    band = image.filter(ImageFilter.FIND_EDGES).crop((2, h*3//5, w-2, h*5//6))
    return {i for i, value in enumerate(band.tobytes()) if value >= 70}


def launcher_component_matches(line, home):
    package, activity = home.split("/")
    qualified = package + activity if activity.startswith(".") else activity
    match = re.search(r"\bu0 (\S+?)/([\w.$]+)(?=[\s}])", line)
    return bool(match and match[1] == package and
                (package + match[2] if match[2].startswith(".") else match[2]) == qualified)


def launcher_focused(shell, home):
    records = shell("dumpsys", "activity", "activities", timeout=4)
    if not any(re.match(r"\s*(?:topResumedActivity|mResumedActivity)\s*[:=]", line)
               and launcher_component_matches(line, home) for line in records.splitlines()):
        return False
    windows = shell("dumpsys", "window", "displays", timeout=4)
    return any(re.match(r"\s*mCurrentFocus\s*=", line) and launcher_component_matches(line, home)
               for line in windows.splitlines())


def launcher_hierarchy(shell, home):
    path = "/data/local/tmp/eg-launcher-surface.xml"
    raw = shell("uiautomator", "dump", path, timeout=8)
    if "dumped to" not in raw.lower():
        return None
    xml = shell("cat", path, timeout=3)
    package = home.split("/")[0]
    # An activity can stay resumed behind a dialog or in its app drawer.
    # Require an actual visible actionable item in the HOME workspace or dock.
    for container in ET.fromstring(xml).iter("node"):
        if (container.get("package") != package or container.get("visible-to-user", "true") != "true"
                or container.get("resource-id") not in (package + ":id/workspace", package + ":id/hotseat")):
            continue
        for node in container.iter("node"):
            bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
            if (node.get("package") == package and node.get("visible-to-user", "true") == "true"
                    and node.get("enabled") == "true" and node.get("clickable") == "true"
                    and (node.get("text") or node.get("content-desc")) and bounds
                    and int(bounds[1]) < int(bounds[3]) and int(bounds[2]) < int(bounds[4])):
                return xml
    return None


def similar_edges(first, second):
    return (first is not None and second is not None and min(len(first), len(second)) >= 200
            and len(first & second) >= .80 * len(first | second))


class LauncherNotReady(ValueError):
    pass


def launcher_baseline(adb, shell, home, reference=None, timeout_seconds=20):
    expected = launcher_edges(reference) if reference is not None else None
    previous = None
    hierarchy = None
    deadline = time.monotonic() + timeout_seconds
    while time.monotonic() < deadline:
        if launcher_focused(shell, home):
            if hierarchy is None:
                try:
                    hierarchy = launcher_hierarchy(shell, home)
                except (subprocess.CalledProcessError, subprocess.TimeoutExpired, ET.ParseError):
                    pass
            if hierarchy is None:
                time.sleep(.15)
                continue
            image, size = snapshot(adb)
            edges = launcher_edges(image)
            matches_reference = (expected is None or (image.size == reference.size and similar_edges(edges, expected)
                                                       and similar_edges(previous, expected)))
            if matches_reference and similar_edges(previous, edges):
                return image, size, hierarchy
            previous = edges
        else:
            previous = None
            hierarchy = None
        time.sleep(.15)
    raise LauncherNotReady("No stable, focused system launcher with visible launcher controls before dispatch")


def enroll_launcher(adb, shell, report):
    def resolve_home():
        raw = shell("cmd", "package", "resolve-activity", "--brief", "--user", "0",
                    "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME", timeout=4)
        lines = raw.splitlines()
        return lines[-1] if lines else ""

    began = time.monotonic()
    deadline = began + 60
    history = report["homeResolutionHistory"] = []
    shell("input", "keyevent", "KEYCODE_HOME")
    while time.monotonic() < deadline:
        home = resolve_home()
        if not history or history[-1]["resolvedComponent"] != home:
            history.append({"resolvedComponent": home, "elapsedMs": round((time.monotonic() - began) * 1000),
                            "deviceProvisioned": shell("settings", "get", "global", "device_provisioned", timeout=3),
                            "userSetupComplete": shell("settings", "get", "secure", "user_setup_complete", timeout=3)})
            if len(history) > 1:
                shell("input", "keyevent", "KEYCODE_HOME")
        # On the fresh API 35 image Android can temporarily resolve HOME to its
        # setup activity. Never use that surface as a launcher reference.
        if (re.fullmatch(r"[\w.]+/[\w.$]+", home)
                and home.split("/")[0] not in (PACKAGE, "com.google.android.googlesdksetup")):
            try:
                baseline = launcher_baseline(adb, shell, home, timeout_seconds=min(20, deadline - time.monotonic()))
            except LauncherNotReady:
                pass
            else:
                if resolve_home() == home:
                    return home, baseline
        time.sleep(.25)
    raise LauncherNotReady("Android did not expose a stable verified default HOME workspace before APK installation")


def measure(adb, shell, directory, case, before, baseline):
    directory.mkdir()
    shell("logcat", "-c")
    before_image, size, hierarchy = baseline
    before_image.save(directory / "baseline.png")
    (directory / "launcher.xml").write_text(hierarchy)
    samples = [{"file": "baseline.png", "startMs": 0, "endMs": 0}]
    outcome = {"case": case, "status": "NOT_EVIDENCED", "pidBefore": before or None,
               "clock": "host monotonic from dispatch; adb screencap sampled, includes observation overhead"}
    def launch():
        raw = shell("am", "start", "-W", "-f", LAUNCHER_FLAGS, *INTENT, timeout=30)
        (directory / "am-start.txt").write_text(raw + "\n")
        xml, rects = wait_nodes(shell, HOME_LABELS)
        (directory / "home.xml").write_text(xml)
        return raw, rects
    start = time.monotonic()
    def ms():
        return round((time.monotonic() - start) * 1000, 2)
    try:
        with ThreadPoolExecutor(max_workers=1) as executor:
            future = executor.submit(launch)
            while ms() < 50000 and len(samples) <= 180:
                t = ms()
                image, observed_size = snapshot(adb)
                end = ms()
                require(observed_size == size, "Unexpected display change")
                name = f"sample-{len(samples):03}.png"
                image.save(directory / name)
                samples.append({"file": name, "startMs": t, "endMs": end})
                if future.done():
                    break
                time.sleep(.12)
            require(future.done(), "No verified home before sampling deadline")
            raw, rects = future.result()
        reference, observed_size = snapshot(adb)
        require(observed_size == size, "Reference display changed")
        reference.save(directory / "reference.png")
        outcome["labelBounds"] = rects
        outcome["sourceSize"] = size
        outcome["pidAfter"] = process_id(shell)
        require(outcome["pidAfter"] and (case != "warm" or before == outcome["pidAfter"]),
                "Warm process identity changed or target process missing")
        outcome["platform"] = platform_times(raw, "WARM" if case == "warm" else "COLD")
        log = shell("logcat", "-d", "-v", "monotonic", "-s", "ActivityTaskManager:I", "ActivityManager:I", "*:S")
        lines = [l for l in log.splitlines() if "Displayed " in l and PACKAGE + "/" in l]
        (directory / "displayed.txt").write_text("\n".join(lines) + "\n")
        outcome["sampledContent"] = sample_result(directory, samples, rects, size)
        outcome["displayedMs"] = displayed_time("\n".join(lines))
        outcome["status"] = "MEASURED"
    finally:
        outcome["elapsedHostMs"] = ms()
        write_json(directory / "samples.json", samples)
        write_json(directory / "case.json", outcome)
    return outcome


def prepare_warm(shell):
    # Android 12+ moves a root launcher activity to the background on Back.
    # Prepare a transient NO_HISTORY instance in the same process instead.
    # The measured launch itself uses exactly the same flags as both cold starts.
    shell("am", "start", "-W", "-f", NO_HISTORY_FLAGS, *INTENT)
    wait_nodes(shell, HOME_LABELS)
    pid = process_id(shell)
    require(pid, "Warm preparation lost the app process")
    shell("input", "keyevent", "KEYCODE_HOME")
    for _ in range(40):
        records = shell("dumpsys", "activity", "activities")
        active = [l for l in records.splitlines() if re.search(r"\bHist\s*#\d+:\s*ActivityRecord\{", l)]
        if active and not any(PACKAGE + "/" in l for l in active):
            require(process_id(shell) == pid, "Process died during warm preparation")
            return pid
        time.sleep(.2)
    raise ValueError("Warm preparation did not remove the activity")


def tap_label(shell, label):
    _, rects = wait_nodes(shell, (label,))
    l, t, r, b = rects[label]
    shell("input", "tap", str((l+r)//2), str((t+b)//2))


def trace_packets(data):
    # Perfetto Trace wraps repeated length-delimited TracePacket (protobuf field 1).
    pos = count = 0
    while pos < len(data):
        require(data[pos] == 10, "Unexpected trace envelope")
        pos += 1
        length = shift = 0
        while True:
            require(pos < len(data) and shift <= 28, "Truncated trace length")
            byte = data[pos]
            pos += 1
            length |= (byte & 127) << shift
            if byte < 128:
                break
            shift += 7
        require(length > 0 and pos + length <= len(data), "Incomplete trace packet")
        pos += length
        count += 1
    require(count > 1, "Missing trace packets")
    return count


def catalog_trace(adb, shell, out):
    # Separate follow-up, after all three timed launches. It cannot perturb
    # their comparison. The bounded trace is evidence for later inspection.
    remote = "/data/misc/perfetto-traces/eg-launcher-catalog.pftrace"
    try:
        if not shell("command -v perfetto || true"):
            return {"status": "UNAVAILABLE", "reason": "perfetto missing on AVD"}
        tap_label(shell, "Mehr")
        _, rects = wait_nodes(shell, ("Katalog",))
        l, t, r, b = rects["Katalog"]
        start = time.monotonic()
        shell("perfetto", "--background-wait", "-t", "6s", "-b", "4mb", "-o", remote,
              "sched", "gfx", "view", "wm", "am")
        tap = time.monotonic()
        shell("input", "tap", str((l+r)//2), str((t+b)//2))
        xml, _ = wait_nodes(shell, ("Katalog", "Produkt speichern / neue Version"))
        (out / "trace-catalog.xml").write_text(xml)
        observed = time.monotonic()
        time.sleep(max(0, tap + 7 - observed))
        path = out / "catalog.pftrace"
        run(*adb, "pull", remote, str(path), timeout=12)
        packet_count = trace_packets(path.read_bytes())
        return {"status": "TRACE_RECORDED", "phase": "Mehr to Katalog; separate untimed navigation",
                "durationLimitSeconds": 6, "requestedCategories": ["sched", "gfx", "view", "wm", "am"],
                "traceCommandToTapHostMs": round((tap-start)*1000), "tapToHierarchyHostMs": round((observed-tap)*1000),
                "packets": packet_count, "sha256": digest(path)}
    except (ValueError, OSError, subprocess.SubprocessError) as err:
        return {"status": "NOT_EVIDENCED", "reason": str(err)}


TRACE_LIMIT = 4 * 1024 * 1024
# AndroidLogId calls the MAIN log buffer LID_DEFAULT (0), and SYSTEM is LID_SYSTEM (3).
COLD_CONFIG = """
buffers { size_kb: 4096 fill_policy: RING_BUFFER }
duration_ms: 10000
write_into_file: true
max_file_size_bytes: 4194304
data_sources { config { name: "linux.ftrace" ftrace_config {
  ftrace_events: "sched/sched_switch" ftrace_events: "sched/sched_waking"
  atrace_categories: "gfx" atrace_categories: "view" atrace_categories: "wm" atrace_categories: "am"
  atrace_apps: "de.ernaehrung.demo"
} } }
data_sources { config { name: "linux.process_stats" process_stats_config { scan_all_processes_on_start: true } } }
data_sources { config { name: "android.log" android_log_config {
  log_ids: LID_DEFAULT log_ids: LID_SYSTEM filter_tags: "EG_COLD_TRACE" filter_tags: "ActivityTaskManager"
} } }
""".strip() + "\n"


def proto_varint(data, pos):
    value = 0
    for shift in range(0, 70, 7):
        require(pos < len(data), "Truncated protobuf varint")
        byte = data[pos]
        pos += 1
        value |= (byte & 127) << shift
        if byte < 128:
            return value, pos
    raise ValueError("Oversized protobuf varint")


def proto_fields(data):
    require(isinstance(data, bytes), "Expected a Perfetto protobuf message")
    pos = 0
    while pos < len(data):
        key, pos = proto_varint(data, pos)
        wire = key & 7
        require(key >> 3 and wire in (0, 1, 2, 5), "Invalid Perfetto protobuf field")
        if wire == 0:
            value, pos = proto_varint(data, pos)
        else:
            if wire == 2:
                size, pos = proto_varint(data, pos)
            else:
                size = 8 if wire == 1 else 4
            require(pos + size <= len(data), "Truncated Perfetto protobuf field")
            value = data[pos:pos + size]
            pos += size
        yield key >> 3, value


def packed_numbers(data):
    require(isinstance(data, bytes), "Missing packed scheduler values")
    pos = 0
    while pos < len(data):
        value, pos = proto_varint(data, pos)
        yield value


def trace_clocks(body):
    clocks = {}
    for field, clock in proto_fields(body):
        if field != 1:
            continue
        c = dict(proto_fields(clock))
        if c.get(1) in (1, 6):  # Builtin CLOCK_REALTIME and CLOCK_BOOTTIME.
            require(not c.get(3) and c.get(4, 1) == 1 and isinstance(c.get(2), int),
                    "Unsupported incremental or scaled trace clock")
            require(c[1] not in clocks, "Ambiguous trace clock snapshot")
            clocks[c[1]] = c[2]
    if 1 in clocks and 6 in clocks:
        return clocks[1], clocks[6]
    return None


def cold_ftrace(body, pid, switches, frames):
    # Clock omitted/zero means BOOTTIME on this Android trace. Never compare
    # an unsupported kernel clock with the REALTIME AndroidLog timestamps.
    ui = f"B|{pid}|Choreographer#doFrame ".encode()
    render = f"B|{pid}|DrawFrames ".encode()
    for key, event in proto_fields(body):
        if key == 5:
            require(event == 0, "Unsupported ftrace clock")
        if key == 3:
            require(not event, "Kernel reported lost ftrace events")
        if key == 4:  # CompactSched: first switch timestamp absolute, subsequent values deltas.
            compact = dict(proto_fields(event))
            if 1 in compact or 3 in compact:
                stamp = 0
                for delta, tid in zip(packed_numbers(compact.get(1)), packed_numbers(compact.get(3)), strict=True):
                    stamp += delta
                    switches.append((stamp, tid))
        elif key == 2:
            fields = dict(proto_fields(event))
            stamp, tid = fields.get(1), fields.get(2)
            if 4 in fields:
                switch = dict(proto_fields(fields[4]))
                if isinstance(stamp, int) and 2 in switch and 6 in switch:
                    switches.append((stamp, switch[6]))
            if 3 in fields and isinstance(stamp, int) and isinstance(tid, int) and tid > 0:
                buf = dict(proto_fields(fields[3])).get(2, b"")
                require(isinstance(buf, bytes), "Invalid ftrace print buffer")
                if ((tid == pid and buf.startswith(ui) and buf[len(ui):].strip().isdigit())
                        or (tid != pid and buf.startswith(render) and buf[len(render):].strip().isdigit())):
                    frames.append((stamp, tid))


def cold_trace_evidence(data, nonce, pid, system_server):
    # Perfetto trace_packet.proto: fields 1/6/39 are ftrace/clock_snapshot/android_log.
    packets = trace_packets(data)
    clocks, logs, switches, frames = [], [], [], []
    for _, packet in proto_fields(data):
        for field, body in proto_fields(packet):
            if field == 1:
                cold_ftrace(body, int(pid), switches, frames)
            elif field == 6:
                sample = trace_clocks(body)
                if sample:
                    clocks.append(sample)
            elif field == 39:
                for key, event in proto_fields(body):
                    if key == 1:  # AndroidLogPacket.events
                        log = dict(proto_fields(event))
                        logs.append((log.get(5), log.get(2), log.get(6), log.get(8)))
    bounds = []
    for edge in ("BEGIN", "END"):
        matches = [t for t, _, tag, msg in logs if tag == b"EG_COLD_TRACE" and msg == f"{edge}_{nonce}".encode()]
        require(len(matches) == 1 and isinstance(matches[0], int), "Missing or repeated cold trace " + edge)
        bounds.append(matches[0])
    begin, end = bounds
    require(begin < end, "Reversed cold trace markers")
    displayed = [(t, msg) for t, p, tag, msg in logs if isinstance(t, int) and begin < t < end
                 and p == int(system_server) and tag == b"ActivityTaskManager" and isinstance(msg, bytes)
                 and b"Displayed " + PACKAGE.encode() + b"/" in msg]
    require(len(displayed) == 1, "Missing or repeated system Displayed inside cold trace")
    displayed_at, message = displayed[0]
    displayed_ms = displayed_time(message.decode())

    # Require snapshots on BOTH sides of the log interval. Use their worst-case
    # offsets plus a 1ms guard; a frame touching an uncertain boundary cannot count.
    clocks = sorted(set(clocks))
    prior = [c for c in clocks if c[0] <= begin]
    later = [c for c in clocks if c[0] >= end]
    require(prior and later, "No REALTIME/BOOTTIME snapshots bracketing the cold trace")
    window = [c for c in clocks if prior[-1][0] <= c[0] <= later[0][0]]
    require(all(b[1] > a[1] and b[0] > a[0] for a, b in zip(window, window[1:])),
            "Nonmonotonic cold trace clock mapping")
    offsets = [real - boot for real, boot in window]
    guard = 1_000_000
    require(max(offsets) - min(offsets) <= guard, "Unstable cold trace clock mapping")
    boot_start = begin - min(offsets) + guard
    boot_end = displayed_at - max(offsets) - guard
    frame_tids = [tid for at, tid in frames if boot_start < at < boot_end]
    ui_count = frame_tids.count(int(pid))
    render_count = len(frame_tids) - ui_count
    scheduled = {tid for at, tid in switches if boot_start < at < boot_end}
    require(ui_count and render_count and int(pid) in scheduled and (set(frame_tids) - {int(pid)}) & scheduled,
            "Missing scheduled app main or render frames between BEGIN and system Displayed")
    return {"packets": packets, "displayedMs": displayed_ms, "displayedLogTimestampNs": displayed_at,
            "beginLogTimestampNs": begin, "endLogTimestampNs": end, "clockSnapshots": len(window),
            "realtimeMinusBoottimeNs": [min(offsets), max(offsets)], "boundaryGuardNs": guard,
            "appDoFrameBegins": ui_count, "appDrawFramesBegins": render_count}


def cold_start_trace(adb, shell, out, home):
    # An additional force-stop launch after all ordinary measurements. No screen
    # recording, screenshot sampling or accessibility polling inside the trace.
    nonce = uuid.uuid4().hex
    remote = "/data/misc/perfetto-traces/eg-cold-" + nonce + ".pftrace"
    result = {"status": "NOT_EVIDENCED", "markerId": nonce, "durationLimitSeconds": 10, "maxBytes": TRACE_LIMIT}
    try:
        shell("am", "force-stop", PACKAGE)
        shell("input", "keyevent", "KEYCODE_HOME")
        deadline = time.monotonic() + 20
        baseline = None
        while time.monotonic() < deadline and baseline is None:
            if launcher_focused(shell, home):
                try:
                    baseline = launcher_hierarchy(shell, home)
                except (subprocess.SubprocessError, ET.ParseError):
                    pass
            if baseline is None:
                time.sleep(.2)
        require(baseline and launcher_focused(shell, home) and not process_id(shell), "Missing cold launcher baseline")
        (out / "cold-trace-launcher.xml").write_text(baseline)
        system_server = shell("pidof", "system_server")
        require(re.fullmatch(r"[1-9]\d*", system_server), "Missing system_server identity")
        result["systemServerPid"] = system_server
        (out / "cold-trace-config.pbtxt").write_text(COLD_CONFIG)
        start = subprocess.run([*adb, "shell", "perfetto", "--background-wait", "--txt", "-c", "-", "-o", remote],
                               input=COLD_CONFIG, capture_output=True, text=True, timeout=15)
        (out / "cold-trace-perfetto.txt").write_text((start.stdout + start.stderr)[-4096:])
        start.check_returncode()
        ready = time.monotonic()
        shell("log", "-t", "EG_COLD_TRACE", "BEGIN_" + nonce)
        raw = shell("am", "start", "-W", "-f", LAUNCHER_FLAGS, *INTENT, timeout=25)
        (out / "cold-trace-am-start.txt").write_text(raw + "\n")
        result["platform"] = platform_times(raw, "COLD")
        pid = process_id(shell)
        require(pid, "Missing traced app process")
        time.sleep(.5)  # Give the asynchronous platform Displayed logger a chance to publish.
        shell("log", "-t", "EG_COLD_TRACE", "END_" + nonce)
        result["pidAfter"] = pid
        time.sleep(max(0, ready + 10.5 - time.monotonic()))
        prior_size = None
        deadline = time.monotonic() + 4
        while time.monotonic() < deadline:
            try:
                size = shell("stat", "-c", "%s", remote, timeout=3)
            except subprocess.SubprocessError:
                size = ""
            if size.isdecimal() and int(size) > 0 and size == prior_size:
                break
            prior_size = size
            time.sleep(.25)
        else:
            raise ValueError("Cold trace missing, empty or still changing after finalization deadline")
        require(int(size) < TRACE_LIMIT, "Cold trace reached size limit")
        path = out / "cold-start.pftrace"
        pull = subprocess.run([*adb, "pull", remote, str(path)], capture_output=True, text=True, timeout=10)
        (out / "cold-trace-pull.txt").write_text((pull.stdout + pull.stderr)[-4096:])
        pull.check_returncode()
        require(path.stat().st_size == int(size), "Cold trace changed during transfer")
        result.update(cold_trace_evidence(path.read_bytes(), nonce, pid, system_server))
        xml, _ = wait_nodes(shell, HOME_LABELS)
        require(process_id(shell) == pid, "Traced process changed before final verified home")
        (out / "cold-trace-app-home.xml").write_text(xml)
        result.update(status="TRACE_RECORDED", sha256=digest(path), bytes=int(size))
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        result["reason"] = str(error)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--trace-cold-start", action="store_true",
                        help="Trace one separate force-stop launch after the original three measurements")
    args = parser.parse_args()
    source = context()
    OUT.mkdir(parents=True, exist_ok=False)
    report = {"format": "eg-launcher-startup-v1", **source, "runAttempt": os.environ["GITHUB_RUN_ATTEMPT"],
              "captureId": uuid.uuid4().hex, "status": "NOT_EVIDENCED", "cases": [],
              "intent": [*INTENT, "-f", LAUNCHER_FLAGS], "performanceVerdict": "NOT_ASSESSED",
              "scope": "Normal Android launcher intent, no instrumentation or screenrecord; diagnostic APK on software AVD."}
    if args.trace_cold_start:
        report["coldStartTrace"] = {"status": "NOT_EVIDENCED", "reason": "Prerequisite measured starts unavailable"}
    begun = time.monotonic()
    try:
        devices = run("adb", "devices").splitlines()[1:]
        require(len(devices) == 1 and re.fullmatch(r"emulator-\d+\s+device", devices[0]),
                "Expected one disposable AVD")
        adb = ["adb", "-s", devices[0].split()[0]]
        def shell(*args, timeout=20):
            return run(*adb, "shell", *args, timeout=timeout)
        require(shell("getprop", "ro.kernel.qemu") == "1" and shell("getprop", "ro.build.version.sdk") == "35",
                "Expected actual API 35 emulator")
        require(not shell("pm", "list", "packages", PACKAGE), "Pre-existing app or test data on AVD")
        shell("cmd", "connectivity", "airplane-mode", "enable")
        shell("svc", "wifi", "disable")
        shell("svc", "data", "disable")
        require(shell("settings", "get", "global", "airplane_mode_on") == "1", "Airplane mode was not enabled")
        shell("settings", "put", "system", "accelerometer_rotation", "0")
        shell("settings", "put", "system", "user_rotation", "0")
        shell("settings", "put", "system", "font_scale", "1.0")
        shell("cmd", "uimode", "night", "no")
        for scale in SCALES:
            shell("settings", "put", "global", scale, "1.0")
        shell("input", "keyevent", "KEYCODE_WAKEUP")
        shell("wm", "dismiss-keyguard")
        shell("svc", "power", "stayon", "true")
        report["profile"] = {"api": 35, "serial": adb[-1], "fingerprint": shell("getprop", "ro.build.fingerprint"),
                             "displaySize": shell("wm", "size"), "density": shell("wm", "density"),
                             "fontScale": float(shell("settings", "get", "system", "font_scale")),
                             "uiMode": shell("cmd", "uimode", "night"), "configuration": shell("am", "get-config"),
                             "animationScales": {k: float(shell("settings", "get", "global", k)) for k in SCALES}}
        profile = report["profile"]
        require(all(profile[k] for k in ("fingerprint", "displaySize", "density", "configuration"))
                and profile["fontScale"] == 1 and all(v == 1 for v in profile["animationScales"].values())
                and "night mode: no" in profile["uiMode"].lower(), "Unexpected diagnostic device profile")
        home, (launcher_image, _, hierarchy) = enroll_launcher(adb, shell, report)
        report["launcherPackage"] = home.split("/")[0]
        report["launcherComponent"] = home
        launcher_image.save(OUT / "launcher-reference.png")
        (OUT / "launcher-reference.xml").write_text(hierarchy)
        report["baselineReference"] = "Two stable, focused launcher screenshots with visible launcher controls before APK installation"
        report["apkSha256"] = {}
        for package, relative in APKS.items():
            apk = APK_ROOT / relative
            run(*adb, "install", "-t", str(apk), timeout=90)
            location = shell("pm", "path", package)
            require(re.fullmatch(r"package:/[^\s]+/base\.apk", location), "Missing installed base APK")
            installed = shell("sha256sum", location.removeprefix("package:")).split()[0]
            require(installed == digest(apk), "Installed APK differs: " + package)
            report["apkSha256"][package] = installed
        resolver = shell("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN",
                         "-c", "android.intent.category.LAUNCHER", PACKAGE).splitlines()[-1]
        require(resolver == MAIN or resolver == PACKAGE + "/" + PACKAGE + ".MainActivity", "Unexpected launcher activity")
        for case in ("fresh-install", "force-stop", "warm"):
            try:
                if case == "force-stop":
                    shell("am", "force-stop", PACKAGE)
                if case == "warm":
                    before = prepare_warm(shell)
                else:
                    shell("input", "keyevent", "KEYCODE_HOME")
                    before = process_id(shell)
                    require(not before, "Cold start unexpectedly retained an app process")
                baseline = launcher_baseline(adb, shell, home, launcher_image)
                observation = measure(adb, shell, OUT / case, case, before, baseline)
            except (OSError, ValueError, subprocess.SubprocessError) as error:
                observation = {"case": case, "status": "NOT_EVIDENCED", "error": str(error)}
            report["cases"].append(observation)
        if report["cases"][-1]["status"] == "MEASURED":
            report["catalogTrace"] = catalog_trace(adb, shell, OUT)
        else:
            report["catalogTrace"] = {"status": "NOT_EVIDENCED", "reason": "Final verified home unavailable"}
        require(all(c["status"] == "MEASURED" for c in report["cases"]), "Incomplete launcher measurement; see case evidence")
        report["status"] = "LAUNCHES_MEASURED"
        if args.trace_cold_start:
            report["coldStartTrace"] = cold_start_trace(adb, shell, OUT, home)
            require(report["coldStartTrace"]["status"] == "TRACE_RECORDED", "Incomplete opt-in cold trace; see evidence")
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        report["error"] = str(error)
        raise
    finally:
        report["diagnosticHostSeconds"] = round(time.monotonic() - begun, 3)
        write_json(OUT / "startup.json", report)


if __name__ == "__main__":
    main()
