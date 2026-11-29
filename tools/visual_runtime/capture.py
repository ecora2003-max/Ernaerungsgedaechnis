"""Record one fresh, offline API 35 emulator using the app's visual instrumentation."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import time
import uuid

from scenarios import SCENARIOS


OUT = Path("app/build/outputs/visual-runtime")
PACKAGE = "de.ernaehrung.demo"
SCALES = ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")


def run(*args, timeout=25):
    return subprocess.check_output(args, text=True, timeout=timeout).strip()


def digest(path):
    with path.open("rb") as handle:
        return hashlib.file_digest(handle, "sha256").hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scenario", choices=SCENARIOS, nargs="?", default="catalog")
    scenario = SCENARIOS[parser.parse_args().scenario]
    OUT.mkdir(parents=True, exist_ok=False)
    ident = uuid.uuid4().hex
    proof = dict(format="eg-animated-ui-capture-v1", captureId=ident,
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
            raise ValueError("Recording requires a fresh installation")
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
        help_text = shell("screenrecord --help 2>&1 || true")
        (OUT / "screenrecord-help.txt").write_text(help_text + "\n")
        if "--time-limit" not in help_text or "--bit-rate" not in help_text:
            raise ValueError("Required screenrecord options unavailable on this device")
        shell("settings", "put", "system", "accelerometer_rotation", "0")
        shell("settings", "put", "system", "user_rotation", "0")
        shell("settings", "put", "system", "font_scale", "1.0")
        shell("cmd", "uimode", "night", "no")
        proof["systemFontScale"] = float(shell("settings", "get", "system", "font_scale"))
        proof["systemNightMode"] = shell("cmd", "uimode", "night")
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
            path = OUT / f"gfxinfo-{label}.txt"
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
        run(*adb, "logcat", "-c")
        remote = "/data/local/tmp/eg-visual-" + ident
        # The command replaces its shell with screenrecord, retaining this PID.
        start = f"echo $$ > {remote}.pid; exec screenrecord --time-limit 150 --bit-rate 6000000 {remote}.mp4"
        with (OUT / "screenrecord.txt").open("w") as recorder_log:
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
                # Generate an initial frame before the first touch. After the
                # tested flow, HOME adds a final frame after its last checkpoint.
                shell("input", "keyevent", "KEYCODE_HOME")
                with (OUT / "instrumentation.txt").open("w") as stream:
                    subprocess.run([*adb, "shell", "am", "instrument", "-w", "-r",
                                    "-e", "eg_visual_runtime", "true", "-e", "class", scenario.test_class,
                                    PACKAGE + ".test/de.ernaehrung.demo.SyntheticPersistenceInstrumentation"],
                                   stdout=stream, stderr=subprocess.STDOUT, check=True, timeout=125)
                shell("input", "keyevent", "KEYCODE_HOME")
                time.sleep(1)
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
                subprocess.run([*adb, "pull", remote + ".mp4", str(OUT / "screen.mp4")], timeout=30)
                gfx["after"] = save_render_dump("after", ["dumpsys", "gfxinfo", PACKAGE, "framestats"])
                gfx["inActivity"] = save_render_dump("in-activity", [
                    "run-as", PACKAGE, "cat", "files/eg-visual-framestats.txt"])
                (OUT / "events-logcat.txt").write_text(run(*adb, "logcat", "-d", "-v", "raw", "-s", "EG_VISUAL:I", "*:S") + "\n")
                (OUT / "crash-logcat.txt").write_text(run(*adb, "logcat", "-d", "-b", "crash", "-t", "300") + "\n")
        raw = (OUT / "instrumentation.txt").read_text()
        required = ["INSTRUMENTATION_CODE: -1", "OK (1 test)", "INSTRUMENTATION_STATUS_CODE: 0",
                    "INSTRUMENTATION_STATUS: class=" + scenario.test_class, "INSTRUMENTATION_STATUS: test=" + scenario.method]
        if not all(line in raw.splitlines() for line in required):
            raise ValueError("Missing passed instrumentation result for this exact class and method")
        proof["status"] = "CAPTURED"
    except Exception as exc:
        proof["problem"] = str(exc)
        raise
    finally:
        (OUT / "capture.json").write_text(json.dumps(proof, indent=2) + "\n")


if __name__ == "__main__":
    main()
