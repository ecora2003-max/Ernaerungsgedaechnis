"""Bind a completed retailer instrumentation run to the two APKs still on its device."""
import json
import os
from pathlib import Path
import re
import subprocess
import sys

from android_device_suite_evidence import read_cases, sha256


PACKAGES = {
    "subject": ("de.ernaehrung.demo", "apk/debug/app-debug.apk"),
    "test": ("de.ernaehrung.demo.test", "apk/androidTest/debug/app-debug-androidTest.apk"),
}
LIVE_CLASS = "de.ernaehrung.demo.PublicRetailerLiveOnDeviceTest"


def command(*args):
    return subprocess.check_output(args, text=True, timeout=30).strip()


def verify(output, started, run=command):
    reports, cases = read_cases(output / "androidTest-results/connected", started)
    if not cases or any(name.partition("#")[0] != LIVE_CLASS or result != "passed"
                        for name, result in cases.items()):
        raise ValueError("Missing fresh, passed public retailer instrumentation results")
    commit = run("git", "rev-parse", "HEAD")
    if commit != os.environ["EG_SOURCE_COMMIT"]:
        raise ValueError("Checkout differs from requested retailer test commit")
    serial = run("adb", "get-serialno")
    if not serial or serial == "unknown":
        raise ValueError("No unambiguous device serial")
    packages = {}
    for role, (package, relative) in PACKAGES.items():
        response = run("adb", "-s", serial, "shell", "pm", "path", package)
        # A split installation would need proof for every split; these builds are single APKs.
        path = re.fullmatch(r"package:(/data/app/[A-Za-z0-9_./+=~-]+/base\.apk)", response)
        if not path:
            raise ValueError(f"Expected one installed base APK for {package}")
        installed = path.group(1)
        checksum = run("adb", "-s", serial, "shell", "sha256sum", installed).split()
        built = sha256(output / relative)
        if checksum != [built, installed]:
            raise ValueError(f"Installed {package} differs from {relative}")
        packages[role] = {"package": package, "installedPath": installed, "buildPath": relative,
                          "installedSha256": checksum[0], "buildSha256": built}
    return {"format": "installed-retailer-test-apks-v1", "sourceCommit": commit,
            "runId": os.environ["GITHUB_RUN_ID"], "runAttempt": os.environ["GITHUB_RUN_ATTEMPT"],
            "serial": serial, "packages": packages, "junitReports": reports}


if __name__ == "__main__":
    output = Path("app/build/outputs")
    proof = verify(output, Path(sys.argv[1]))
    destination = output / "live-source-evidence/installed-apks.json"
    destination.write_text(json.dumps(proof, indent=2) + "\n", encoding="utf-8")
