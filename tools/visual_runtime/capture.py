"""Run the visual instrumentation on a fresh, offline API 35 emulator."""
import argparse
from contextlib import contextmanager, nullcontext
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import time
import uuid

from analyze import csv_file, read_events
from catalog_scroll_inputs import compare_scroll_inputs, read_scroll_inputs
from scenarios import SCENARIOS


RECORDED = Path("app/build/outputs/visual-runtime")
CONTROL = Path("app/build/outputs/catalog-render-control")
PACKAGE = "de.ernaehrung.demo"
SCALES = ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
CATALOG_REFERENCE = Path(__file__).resolve().parents[1] / "visual_reference/baseline/manifest.json"
PROFILE_PHASES = ("beforeAirplane", "beforeMeasurement", "afterMeasurement")


def run(*args, timeout=25):
    return subprocess.check_output(args, text=True, timeout=timeout).strip()


def digest(path):
    with path.open("rb") as handle:
        return hashlib.file_digest(handle, "sha256").hexdigest()


def prepare_catalog_ime_sms(shell, proof):
    # Only the unrelated preinstalled SMS handler on this disposable image was
    # observed covering the catalog. Never act on the app, IME or a dialog.
    package = "com.google.android.apps.messaging"
    entry = "package:" + package
    result = proof["smsPreflight"] = {"package": package, "status": "NOT_VERIFIED"}
    installed = shell("pm", "list", "packages", "--user", "0", package).splitlines()
    if any(not re.fullmatch(r"package:[\w.]+", line) for line in installed):
        raise ValueError("Cannot determine installed SMS package on the disposable AVD")
    if entry not in installed:
        result["status"] = "ABSENT"
        return
    system = shell("pm", "list", "packages", "-s", "--user", "0", package).splitlines()
    resolved = shell("cmd", "package", "resolve-activity", "--brief", "--user", "0",
                     "-a", "android.intent.action.SENDTO", "-d", "smsto:0").splitlines()
    result.update(systemPackage=entry in system, resolvedSmsComponent=resolved[-1] if resolved else "")
    if entry not in system or not re.fullmatch(re.escape(package) + r"/[\w.$]+", result["resolvedSmsComponent"]):
        result["status"] = "UNCHANGED_IDENTITY_UNCONFIRMED"
        return
    def processes():
        rows = shell("ps", "-A", "-o", "PID,NAME").splitlines()
        if not rows or rows[0].split() != ["PID", "NAME"]:
            raise ValueError("Cannot verify SMS processes on the disposable AVD")
        return [row.strip() for row in rows[1:] if re.fullmatch(
            r"\s*\d+\s+" + re.escape(package) + r"(?::\S+)?\s*", row)]
    result["processesBefore"] = processes()
    shell("am", "force-stop", "--user", "0", package)
    result["processesAfter"] = processes()
    if result["processesAfter"]:
        raise ValueError("Verified system SMS handler still running before the catalog recording")
    result["status"] = "FORCE_STOPPED_BEFORE_RECORDING"


def save_catalog_ime_system_evidence(adb, shell, out, proof, phase):
    state = proof.setdefault("systemWindowObservations", {}).setdefault(phase, {})
    try:
        path = out / ("system-anr-" + phase + ".txt")
        with path.open("wb") as stream:
            subprocess.run([*adb, "logcat", "-b", "events", "-d", "-v", "monotonic", "-s", "am_anr:I", "*:S"],
                           stdout=stream, check=True, timeout=5)
        state["eventLog"] = path.name
    except (OSError, subprocess.SubprocessError) as error:
        state["eventLogError"] = str(error)
    try:
        windows = shell("dumpsys", "window", "displays", timeout=5)
        state["focus"] = [line.strip() for line in windows.splitlines()
                          if re.match(r"\s*(?:mCurrentFocus|mFocusedApp)\s*=", line)]
    except (OSError, subprocess.SubprocessError) as error:
        state["focusError"] = str(error)


@contextmanager
def recording(adb, shell, out, ident):
    help_text = shell("screenrecord --help 2>&1 || true")
    (out / "screenrecord-help.txt").write_text(help_text + "\n")
    if "--time-limit" not in help_text or "--bit-rate" not in help_text:
        raise ValueError("Required screenrecord options unavailable on this device")
    remote = "/data/local/tmp/eg-visual-" + ident
    start = f"echo $$ > {remote}.pid; exec screenrecord --time-limit 150 --bit-rate 6000000 {remote}.mp4"
    with (out / "screenrecord.txt").open("w") as recorder_log:
        recorder = subprocess.Popen([*adb, "shell", start], stdout=recorder_log, stderr=subprocess.STDOUT)
        try:
            for _ in range(50):
                if shell("pidof screenrecord || true"):
                    break
                if recorder.poll() is not None:
                    raise RuntimeError("screenrecord stopped before instrumentation")
                time.sleep(0.2)
            else:
                raise TimeoutError("screenrecord did not start")
            yield
        finally:
            # SIGINT lets Android write the MP4 trailer and Winscope clock track.
            pid = shell(f"cat {remote}.pid 2>/dev/null || true")
            if pid.isdigit() and pid in shell("pidof screenrecord || true").split():
                shell("kill", "-2", pid)
            try:
                recorder.wait(timeout=18)
            except subprocess.TimeoutExpired:
                recorder.kill()
                recorder.wait()
            subprocess.run([*adb, "pull", remote + ".mp4", str(out / "screen.mp4")], timeout=30)


def catalog_configuration():
    return json.loads(CATALOG_REFERENCE.read_text())["profile"]["configuration"]


def catalog_profile(phase, expected):
    operator = re.match(r"config: mcc(\d{3})-mnc(\d{2,3})-", expected)
    if operator is None:
        raise ValueError("Catalog reference lacks the SIM operator")
    target = {"simOperator": "".join(operator.groups()), "airplaneMode": "0" if phase == "beforeAirplane" else "1",
              "configuration": expected}
    if phase != "beforeAirplane":
        target["defaultNetwork"] = "none"
    return target


def active_default_network(shell):
    matches = re.findall(r"^\s*Active default network: (\S+)\s*$",
                         shell("dumpsys", "connectivity", timeout=3), re.M)
    return matches[0] if len(matches) == 1 else None


def wait_for_offline(shell, proof):
    observations = proof["offlinePreflight"] = []
    expected = {"airplaneMode": "1", "defaultNetwork": "none"}
    deadline = time.monotonic() + 30
    while time.monotonic() < deadline:
        observations.append({"airplaneMode": shell("settings", "get", "global", "airplane_mode_on", timeout=3),
                             "defaultNetwork": active_default_network(shell)})
        if observations[-2:] == [expected, expected]:
            return
        time.sleep(.5)
    raise ValueError("Offline emulator did not settle before recording; see offlinePreflight")


def check_catalog_profile(shell, proof, phase, expected):
    target = catalog_profile(phase, expected)
    record = proof.setdefault("catalogProfileChecks", {})[phase] = {"samples": 0, "lastObservations": []}
    deadline = time.monotonic() + 30
    required = 1 if phase == "afterMeasurement" else 2
    while time.monotonic() < deadline:
        observation = dict(simOperator=shell("getprop", "gsm.sim.operator.numeric", timeout=3),
                           airplaneMode=shell("settings", "get", "global", "airplane_mode_on", timeout=3),
                           configuration=shell("am", "get-config", timeout=3))
        if phase != "beforeAirplane":
            observation["defaultNetwork"] = active_default_network(shell)
        record["samples"] += 1
        record["lastObservations"] = (record["lastObservations"] + [observation])[-required:]
        if record["lastObservations"] == [target] * required:
            return observation["configuration"]
        # A post-measurement mismatch invalidates the pair even if it would settle later.
        if phase == "afterMeasurement":
            break
        time.sleep(.5)
    raise ValueError("Catalog SIM, connectivity or complete configuration differs at " + phase)


def scroll_summary(raw, capture_id, ticks, *, require_inputs=False, display_size=None):
    """Attribute host-visible marker intervals to the original synchronous test calls."""
    lines = raw.decode("ascii").splitlines()
    if (len(raw) > 16_384 or not lines or lines[0] != capture_id
            or not re.fullmatch("[0-9a-f]{32}", capture_id)):
        raise ValueError("Invalid catalog scroll evidence size or capture identity")
    # The grouped menu moved the journal to the top. Keep older recordings replayable.
    bottom_anchors = {"scroll-input-v1": "Trainingsjournal", "scroll-input-v2": "Daten & Sicherungen"}
    timing_end = next((i for i, line in enumerate(lines) if line in bottom_anchors), len(lines))
    rows = iter(line.split("\t") for line in lines[1:timing_end])
    events = dict(zip(SCENARIOS["catalog"].events, ticks, strict=True))
    operations = ("scrollable", "swipe", "idle", "target")
    summary = {}
    for direction in ("down", "up"):
        begin = events[f"scroll_{direction}_begin"]
        end = events[f"scroll_{direction}_ready"]
        previous = begin
        totals = dict.fromkeys(operations, 0)

        def consume(attempt, operation, allowed):
            nonlocal previous
            row = next(rows, [])
            if (len(row) != 6 or row[:3] != [direction, str(attempt), operation]
                    or row[5] not in allowed or not all(x.isdecimal() for x in row[3:5])):
                raise ValueError("Missing or invalid catalog scroll operation: " + operation)
            start, finish = map(int, row[3:5])
            if not previous <= start < finish <= end:
                raise ValueError("Catalog scroll call is outside its ordered marker interval")
            totals[operation] += finish - start
            previous = finish
            return row[5]

        consume(0, "target", ("false",))
        for attempt in range(1, 13):
            consume(attempt, "scrollable", ("-",))
            consume(attempt, "swipe", ("true",))
            consume(attempt, "idle", ("-",))
            if consume(attempt, "target", ("true", "false")) == "true":
                break
        else:
            raise ValueError("Catalog scroll never reached the requested target")
        summary[direction] = {"gestures": attempt, "markerIntervalNs": end - begin,
                              "callTimeNs": totals, "outsideCallsNs": end - begin - sum(totals.values())}
    if next(rows, None) is not None:
        raise ValueError("Unexpected trailing catalog scroll operations")
    if timing_end < len(lines):
        read_scroll_inputs(lines[timing_end + 1:], summary, display_size, bottom_anchors[lines[timing_end]])
    elif require_inputs:
        raise ValueError("Missing catalog scroll input geometry")
    return {"file": "catalog-scroll.tsv", "sha256": hashlib.sha256(raw).hexdigest(),
            "directions": summary}


def verify_pair(recorded, control):
    if recorded.get("format") != "eg-animated-ui-capture-v1" or recorded.get("status") != "CAPTURED":
        raise ValueError("Missing successful recorded catalog run")
    fields = ("commit", "runId", "runAttempt", "scenario", "testClass", "testMethod", "apkSha256",
              "api", "fingerprint", "displaySize", "density", "configuration", "fontScale",
              "uiMode", "animationScales")
    for field in fields:
        if field not in recorded or recorded[field] != control[field]:
            raise ValueError("Recorded and control runs disagree on " + field)
    expected = catalog_configuration()
    for capture in (recorded, control):
        checks = capture.get("catalogProfileChecks", {})
        for phase in PROFILE_PHASES:
            check = checks.get(phase, {})
            count = check.get("samples")
            required = 1 if phase == "afterMeasurement" else 2
            if (type(count) is not int or count < required or expected != capture["configuration"]
                    or check.get("lastObservations") != [catalog_profile(phase, expected)] * required):
                raise ValueError("Missing matched catalog profile at " + phase)
        stats = capture["renderStats"]["inActivity"]
        if stats["exitCode"] != 0 or not stats["hasFrameRows"] or stats["frameRows"] <= 0:
            raise ValueError("Missing in-activity HWUI frame rows")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scenario", choices=SCENARIOS, nargs="?", default="catalog")
    pairing = parser.add_mutually_exclusive_group()
    pairing.add_argument("--paired-recording", action="store_true",
                        help="Prepare the recorded catalog leg for an explicitly requested render control")
    pairing.add_argument("--render-control", action="store_true",
                        help="Repeat the recorded catalog measurement on a fresh AVD without a video encoder")
    args = parser.parse_args()
    paired = args.render_control or args.paired_recording
    if paired and args.scenario != "catalog":
        parser.error("Render pairing requires the catalog scenario")
    scenario = SCENARIOS[args.scenario]
    out = CONTROL if args.render_control else RECORDED
    out.mkdir(parents=True, exist_ok=False)
    ident = uuid.uuid4().hex
    proof_format = "eg-catalog-render-control-v1" if args.render_control else "eg-animated-ui-capture-v1"
    proof = dict(format=proof_format, captureId=ident,
                 commit=run("git", "rev-parse", "HEAD"), runId=os.getenv("GITHUB_RUN_ID"),
                 runAttempt=os.getenv("GITHUB_RUN_ATTEMPT"), scenario=scenario.name,
                 testClass=scenario.test_class, testMethod=scenario.method,
                 status="NOT_EVIDENCED")
    try:
        devices = run("adb", "devices").splitlines()[1:]
        if len(devices) != 1 or not re.fullmatch(r"emulator-\d+\s+device", devices[0]):
            raise ValueError("One disposable emulator must be the only attached device")
        serial = devices[0].split()[0]
        adb = ["adb", "-s", serial]

        def shell(*args, timeout=25):
            return run(*adb, "shell", *args, timeout=timeout)

        if shell("getprop", "ro.kernel.qemu") != "1" or shell("getprop", "ro.build.version.sdk") != "35":
            raise ValueError("Expected the disposable API 35 emulator")
        proof.update(serial=serial, api=35, fingerprint=shell("getprop", "ro.build.fingerprint"),
                     displaySize=shell("wm", "size"), density=shell("wm", "density"))
        if shell("pm", "list", "packages", PACKAGE):
            raise ValueError("This measurement requires a fresh installation")
        apks = {PACKAGE: Path("app/build/outputs/apk/debug/app-debug.apk"),
                PACKAGE + ".test": Path("app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk")}
        proof["apkSha256"] = {}
        for package, path in apks.items():
            run(*adb, "install", "-t", str(path), timeout=90)
            installed_path = shell("pm", "path", package).removeprefix("package:")
            installed = shell("sha256sum", installed_path).split()[0]
            if installed != digest(path):
                raise ValueError("Installed APK differs from build output: " + package)
            proof["apkSha256"][package] = installed
        shell("settings", "put", "system", "accelerometer_rotation", "0")
        shell("settings", "put", "system", "user_rotation", "0")
        shell("settings", "put", "system", "font_scale", "1.0")
        shell("cmd", "uimode", "night", "no")
        proof["systemFontScale"] = float(shell("settings", "get", "system", "font_scale"))
        proof["systemNightMode"] = shell("cmd", "uimode", "night")
        if paired:
            expected_config = catalog_configuration()
            proof["configuration"] = check_catalog_profile(shell, proof, "beforeAirplane", expected_config)
        else:
            proof["configuration"] = shell("am", "get-config")
        # Stable names consumed by the reference comparator; keep raw system values too.
        proof["fontScale"] = proof["systemFontScale"]
        proof["uiMode"] = proof["systemNightMode"]
        if proof["systemFontScale"] != 1.0 or not re.search(r"night mode:\s*no\b", proof["systemNightMode"], re.I):
            raise ValueError("Expected reference font scale 1.0 and system night mode off")
        shell("input", "keyevent", "KEYCODE_WAKEUP")
        shell("wm", "dismiss-keyguard")
        shell("svc", "power", "stayon", "true")
        shell("cmd", "connectivity", "airplane-mode", "enable")
        shell("svc", "wifi", "disable")
        shell("svc", "data", "disable")
        shell("settings", "put", "secure", "show_ime_with_hard_keyboard", "1")
        settings = {}
        for key in SCALES:
            shell("settings", "put", "global", key, "1.0")
            settings[key] = float(shell("settings", "get", "global", key))
        proof["animationScales"] = settings
        if any(value != 1.0 for value in settings.values()):
            raise ValueError("All three animation scales must be 1.0")

        def save_render_dump(label, command):
            # With the app not running a before/after dump may legitimately
            # have no frame rows. Keep original output and state the difference.
            path = out / f"gfxinfo-{label}.txt"
            try:
                proc = subprocess.run([*adb, "shell", *command], capture_output=True, text=True, timeout=12)
                raw = proc.stdout + proc.stderr
                code = proc.returncode
            except subprocess.TimeoutExpired:
                raw, code = "Timeout while collecting optional HWUI frame data\n", None
            path.write_text(raw)
            sizes = []
            for block in re.findall(r"---PROFILEDATA---(.*?)---PROFILEDATA---", raw, re.S):
                sizes.append(sum(bool(re.match(r"^[0-9]+,", line.strip())) for line in block.splitlines()))
            return {"file": path.name, "exitCode": code, "frameRows": sum(sizes), "hasFrameRows": any(sizes)}

        gfx = proof["renderStats"] = {}
        gfx["before"] = save_render_dump("before", ["dumpsys", "gfxinfo", PACKAGE, "framestats"])
        catalog_ime = args.scenario == "catalog-ime-scroll"
        if catalog_ime:
            save_catalog_ime_system_evidence(adb, shell, out, proof, "before")
        run(*adb, "logcat", "-c")
        if args.render_control and shell("pidof screenrecord || true"):
            raise ValueError("screenrecord is already active on the control AVD")
        if paired:
            check_catalog_profile(shell, proof, "beforeMeasurement", expected_config)
        else:
            wait_for_offline(shell, proof)
        if catalog_ime:
            prepare_catalog_ime_sms(shell, proof)
        try:
            recorder = nullcontext() if args.render_control else recording(adb, shell, out, ident)
            with recorder:
                shell("input", "keyevent", "KEYCODE_HOME")
                try:
                    with (out / "instrumentation.txt").open("w") as stream:
                        subprocess.run([*adb, "shell", "am", "instrument", "-w", "-r",
                                        "-e", "eg_visual_runtime", "true",
                                        *(["-e", "eg_catalog_scroll_capture", ident] if paired else []),
                                        "-e", "class", scenario.test_class,
                                        PACKAGE + ".test/de.ernaehrung.demo.SyntheticPersistenceInstrumentation"],
                                       stdout=stream, stderr=subprocess.STDOUT, check=True, timeout=125)
                finally:
                    if catalog_ime:
                        save_catalog_ime_system_evidence(adb, shell, out, proof, "after-instrumentation")
                shell("input", "keyevent", "KEYCODE_HOME")
                time.sleep(1)
            if paired:
                check_catalog_profile(shell, proof, "afterMeasurement", expected_config)
        finally:
            gfx["after"] = save_render_dump("after", ["dumpsys", "gfxinfo", PACKAGE, "framestats"])
            gfx["inActivity"] = save_render_dump("in-activity", [
                "run-as", PACKAGE, "cat", "files/eg-visual-framestats.txt"])
            (out / "events-logcat.txt").write_text(run(*adb, "logcat", "-d", "-v", "raw", "-s", "EG_VISUAL:I", "*:S") + "\n")
            (out / "crash-logcat.txt").write_text(run(*adb, "logcat", "-d", "-b", "crash", "-t", "300") + "\n")
            if paired:
                # Preserve partial data on failure. The size bound is enforced on the emulator too.
                try:
                    scroll = subprocess.run([*adb, "exec-out", "run-as", PACKAGE, "head", "-c", "16385",
                                             "files/eg-catalog-scroll.tsv"], capture_output=True, timeout=10)
                    if scroll.returncode == 0:
                        (out / "catalog-scroll.tsv").write_bytes(scroll.stdout)
                except (OSError, subprocess.TimeoutExpired):
                    pass  # Preserve any original instrumentation failure. Successful runs require this file below.
        raw = (out / "instrumentation.txt").read_text()
        required = ["INSTRUMENTATION_CODE: -1", "OK (1 test)", "INSTRUMENTATION_STATUS_CODE: 0",
                    "INSTRUMENTATION_STATUS: class=" + scenario.test_class, "INSTRUMENTATION_STATUS: test=" + scenario.method]
        if not all(line in raw.splitlines() for line in required):
            raise ValueError("Missing passed instrumentation result for this exact class and method")
        if paired:
            ticks = read_events((out / "events-logcat.txt").read_text(), scenario)
            scroll_file = out / "catalog-scroll.tsv"
            if not scroll_file.is_file():
                raise ValueError("Missing catalog scroll observations")
            proof["catalogScroll"] = scroll_summary(scroll_file.read_bytes(), ident, ticks, require_inputs=True,
                                                   display_size=proof["displaySize"])
        if args.render_control:
            recorded = json.loads((RECORDED / "capture.json").read_text())
            verify_pair(recorded, proof)
            recorded_ticks = read_events((RECORDED / "events-logcat.txt").read_text(), scenario)
            recorded_scroll = scroll_summary((RECORDED / "catalog-scroll.tsv").read_bytes(),
                                             recorded["captureId"], recorded_ticks, require_inputs=True,
                                             display_size=recorded["displaySize"])
            if recorded.get("catalogScroll") != recorded_scroll or recorded["captureId"] == ident:
                raise ValueError("Recorded catalog scroll evidence disagrees with capture")
            proof["scrollInputComparison"] = compare_scroll_inputs(recorded_scroll, proof["catalogScroll"])
            csv_file(out / "events.csv", ["event", "deviceElapsedNs"], zip(scenario.events, ticks))
            proof["pairedCaptureId"] = recorded["captureId"]
            proof["status"] = "RENDER_CONTROL_MEASURED"
        else:
            proof["status"] = "CAPTURED"
    except Exception as exc:
        proof["problem"] = str(exc)
        raise
    finally:
        result_file = out / ("render-control.json" if args.render_control else "capture.json")
        result_file.write_text(json.dumps(proof, indent=2) + "\n")


if __name__ == "__main__":
    main()
