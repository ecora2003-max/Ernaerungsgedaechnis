"""Measure ordinary MAIN/LAUNCHER starts on a fresh disposable API 35 AVD.

The APKs come from the verified visual producer. No instrumentation is launched.
Platform timings and host-clock screenshot sampling are separate measurements.
"""
from concurrent.futures import ThreadPoolExecutor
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


def launcher_baseline(adb, shell, home, reference=None):
    expected = launcher_edges(reference) if reference is not None else None
    previous = None
    hierarchy = None
    deadline = time.monotonic() + 20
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
    raise ValueError("No stable, focused system launcher with visible launcher controls before dispatch")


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


def main():
    source = context()
    OUT.mkdir(parents=True, exist_ok=False)
    report = {"format": "eg-launcher-startup-v1", **source, "runAttempt": os.environ["GITHUB_RUN_ATTEMPT"],
              "captureId": uuid.uuid4().hex, "status": "NOT_EVIDENCED", "cases": [],
              "intent": [*INTENT, "-f", LAUNCHER_FLAGS], "performanceVerdict": "NOT_ASSESSED",
              "scope": "Normal Android launcher intent, no instrumentation or screenrecord; diagnostic APK on software AVD."}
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
        resolved = shell("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN",
                         "-c", "android.intent.category.HOME").splitlines()
        home = resolved[-1] if resolved else ""
        require(re.fullmatch(r"[\w.]+/[\w.$]+", home) and home.split("/")[0] != PACKAGE,
                "Cannot identify system launcher")
        report["launcherPackage"] = home.split("/")[0]
        report["launcherComponent"] = home
        shell("input", "keyevent", "KEYCODE_HOME")
        launcher_image, _, hierarchy = launcher_baseline(adb, shell, home)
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
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        report["error"] = str(error)
        raise
    finally:
        report["diagnosticHostSeconds"] = round(time.monotonic() - begun, 3)
        write_json(OUT / "startup.json", report)


if __name__ == "__main__":
    main()
