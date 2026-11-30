"""Opt-in API 35 proof on one disposable offline emulator with neither test package installed."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import uuid

APP = "de.ernaehrung.demo"
TEST = APP + ".test"
RUNNER = TEST + "/" + APP + ".SyntheticPersistenceInstrumentation"
CLASS = APP + ".StandardBackupReinstallOnDeviceTest"
METHODS = {"export": "exportStandardBackup", "restore": "restoreIntoNewInstallation", "verify": "verifyPersistedRestoreAndRetry"}
APKS = {
    APP: Path("app/build/outputs/apk/debug/app-debug.apk"),
    TEST: Path("app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"),
}
REINSTALL_AVD = "eg_backup_reinstall"
DIGEST = re.compile(r"[0-9a-f]{64}")


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def inspect_apk_pair(aapt2):
    manifests = {}
    for package, path in APKS.items():
        badge = subprocess.check_output([str(aapt2), "dump", "badging", str(path)], text=True, timeout=20)
        declarations = [line for line in badge.splitlines() if line.startswith("package:")]
        identity = re.match(r"package: name='([^']+)' versionCode='(\d*)' versionName='([^']*)'", declarations[0]) if len(declarations) == 1 else None
        require(identity and identity[1] == package and "application-debuggable" in badge.splitlines(),
                f"Unexpected package identity or non-debuggable input at {path}")
        manifests[package] = {"package": identity[1], "versionCode": int(identity[2]) if identity[2] else None,
                              "versionName": identity[3] or None}

    # The test manifest may legitimately omit versionCode/versionName. The subject's
    # actual embedded values must also match this build's sole Gradle output descriptor.
    subject = APKS[APP]
    built = json.loads((subject.parent / "output-metadata.json").read_text())
    elements = built.get("elements", [])
    require(built.get("applicationId") == APP and len(elements) == 1 and elements[0].get("outputFile") == subject.name
            and manifests[APP]["versionCode"] is not None and manifests[APP]["versionName"] is not None
            and all(elements[0].get(k) == manifests[APP][k] for k in ("versionCode", "versionName")),
            "Subject manifest version does not match Gradle build output")

    tree = subprocess.check_output([str(aapt2), "dump", "xmltree", "--file", "AndroidManifest.xml", str(APKS[TEST])],
                                   text=True, timeout=20)
    runners = []
    attrs = None
    for raw in tree.splitlines():
        line = raw.strip()
        if line.startswith("E: "):
            attrs = None
            if line.startswith("E: instrumentation "):
                attrs = {}
                runners.append(attrs)
        elif attrs is not None:
            attr = re.match(r'A: http://schemas.android.com/apk/res/android:(name|targetPackage)\(0x[0-9a-f]+\)="([^"]+)"', line)
            if attr:
                attrs[attr[1]] = attr[2]
    require(runners == [{"name": RUNNER.split("/", 1)[1], "targetPackage": APP}], "Unexpected test instrumentation or target package")
    manifests[TEST]["instrumentation"] = runners[0]
    return manifests


class Adb:
    def __init__(self, serial):
        self.serial = serial
        self.transport = None

    def inventory(self):
        return subprocess.check_output(["adb", "devices", "-l"], text=True, timeout=6)

    def bind(self):
        require(self.transport is None and re.fullmatch(r"emulator-[0-9]+", self.serial),
                "Expected one unbound disposable emulator")
        lines = [line.strip() for line in self.inventory().splitlines() if line.strip()]
        require(len(lines) == 2 and lines[0] == "List of devices attached", "Exactly one emulator is required")
        columns = lines[1].split()
        ids = [col.removeprefix("transport_id:") for col in columns[2:] if col.startswith("transport_id:")]
        require(columns[:2] == [self.serial, "device"] and len(ids) == 1 and re.fullmatch(r"[1-9][0-9]*", ids[0]),
                "Missing or ambiguous selected emulator transport")
        self.transport = ids[0]

    def command(self, *args, timeout=30, allow_missing=False):
        require(self.transport is not None, "Select the original emulator transport before device access")
        result = subprocess.run(["adb", "-t", self.transport, *args], text=True, capture_output=True, timeout=timeout)
        if result.returncode and not (allow_missing and result.returncode == 1 and not result.stdout.strip() and not result.stderr.strip()):
            raise RuntimeError(f"adb {args[0]} failed ({result.returncode}): {result.stderr or result.stdout}")
        return result.stdout.strip()


def packages(adb):
    lines = adb.command("shell", "pm", "list", "packages", "-u").splitlines()
    require(lines and all(line.startswith("package:") for line in lines), "Unreadable package inventory")
    return {line.removeprefix("package:") for line in lines}


def installed_hash(adb, package):
    paths = adb.command("shell", "pm", "path", package).splitlines()
    require(len(paths) == 1 and re.fullmatch(r"package:/data/app/[A-Za-z0-9_./=+~-]+/base\.apk", paths[0]), "Unexpected installed APK path")
    return device_hash(adb, paths[0].removeprefix("package:"))


def device_hash(adb, path):
    fields = adb.command("shell", "sha256sum", path).split()
    require(len(fields) == 2 and DIGEST.fullmatch(fields[0]) and fields[1] == path, "Missing or invalid device SHA-256")
    return fields[0]


def install_pair(adb, expected):
    measured = {}
    for package, path in APKS.items():
        require(sha256(path) == expected[package], "Input APK changed since manifest preflight")
        require(adb.command("install", *(["-t"] if package == TEST else []), str(path), timeout=90).splitlines()[-1:] == ["Success"],
                f"Fresh installation failed for {package}")
        measured[package] = installed_hash(adb, package)
        require(measured[package] == expected[package], "Installed APK differs from its local input")
    return measured


def run_phase(adb, phase, proof, source, directory):
    method = METHODS[phase]
    output = adb.command("shell", "am", "instrument", "-w", "-r", "-e", "eg_backup_reinstall", "true",
                         "-e", "class", CLASS + "#" + method, "-e", "backup_proof", proof, "-e", "backup_source", source,
                         RUNNER, timeout=210)
    (directory / (phase + ".txt")).write_text(output + "\n")
    lines = output.splitlines()
    prefix = "INSTRUMENTATION_STATUS: EG_BACKUP_REINSTALL="
    records = [json.loads(line[len(prefix):]) for line in lines if line.startswith(prefix)]
    require(len(records) == 1 and "INSTRUMENTATION_CODE: -1" in lines and "OK (1 test)" in lines
            and "INSTRUMENTATION_STATUS: class=" + CLASS in lines and "INSTRUMENTATION_STATUS: test=" + method in lines,
            f"Missing or failed original instrumentation result for {phase}")
    record = records[0]
    require(record.get("phase") == phase and record.get("proof") == proof and record.get("source") == source
            and record.get("sdk") == 35 and isinstance(record.get("pid"), int) and record["pid"] > 0
            and DIGEST.fullmatch(record.get("digest", "")), "Unexpected instrumentation evidence")
    return record


def proof_run(adb, source, proof, directory, expected):
    adb.bind()
    require(adb.command("shell", "getprop", "ro.kernel.qemu") == "1"
            and adb.command("shell", "getprop", "ro.build.version.sdk") == "35", "Expected a disposable API 35 emulator")
    require(avd_name(adb) == REINSTALL_AVD, "Unexpected reinstall AVD name")
    users = re.findall(r"UserInfo\{(\d+):", adb.command("shell", "pm", "list", "users"))
    require(users == ["0"] and adb.command("shell", "am", "get-current-user") == "0", "Expected the sole Android user to own the test install")
    require(not (packages(adb) & APKS.keys()), "Use a fresh emulator, never remove a pre-existing installation")
    document = f"/sdcard/Download/EG-reinstall-{proof}.egbackup"
    adb.command("shell", "test", "!", "-e", document)
    # The runner has booted its disposable AVD. Test-owned mutations start only
    # after checking the actual APKs, serial, AVD, user, packages and destination.
    adb.command("shell", "settings", "put", "system", "screen_off_timeout", "1800000")
    adb.command("shell", "svc", "power", "stayon", "true")
    adb.command("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    adb.command("shell", "wm", "dismiss-keyguard")
    adb.command("shell", "cmd", "connectivity", "airplane-mode", "enable")
    adb.command("shell", "svc", "wifi", "disable")
    adb.command("shell", "svc", "data", "disable")
    require(adb.command("shell", "settings", "get", "global", "airplane_mode_on") == "1", "Offline provisioning required")
    source_apks = install_pair(adb, expected)
    seed = run_phase(adb, "export", proof, source, directory)
    encrypted = device_hash(adb, document)
    signature = adb.command("shell", "run-as", APP, "cat", f"no_backup/eg-backup-{proof}")
    require(signature == f"{proof}/{source}/{seed['digest']}", "Source installation did not authorize removal")
    require(all(installed_hash(adb, pkg) == expected[pkg] for pkg in APKS), "Installed package changed before removal")
    # Only the exact two fresh installs made by this invocation can reach this point.
    for package in (TEST, APP):
        require(adb.command("uninstall", package, timeout=60) == "Success", "Full uninstall without -k failed")
    require(not (packages(adb) & APKS.keys()), "Packages or retained package data survived uninstall")
    require(device_hash(adb, document) == encrypted, "The external encrypted document did not survive uninstall")
    fresh_apks = install_pair(adb, expected)
    restored = run_phase(adb, "restore", proof, source, directory)
    require(restored["digest"] == seed["digest"], "Restored IDs, quantities or original rows differ")
    activity = APP + "/" + APP + ".MainActivity"

    def launch_pid():
        launch = adb.command("shell", "am", "start", "-W", "-n", activity)
        require("Status: ok" in launch, "Default activity did not start")
        pid = adb.command("shell", "pidof", APP)
        require(pid.isdigit() and int(pid) > 0, "Missing default app PID")
        return int(pid)

    before = launch_pid()
    adb.command("shell", "am", "force-stop", APP)
    require(not adb.command("shell", "pidof", APP, allow_missing=True), "App remained alive after force-stop")
    after = launch_pid()
    require(after != before, "Default activity did not use a new process")
    checked = run_phase(adb, "verify", proof, source, directory)
    require(checked["digest"] == seed["digest"] and restored["pid"] != checked["pid"], "Post-restart retry changed the original state")
    require(device_hash(adb, document) == encrypted, "The external original changed")
    return {"format": "android-standard-backup-reinstall-v1", "status": "PASS", "sourceCommit": source, "proofId": proof,
            "actualSdk": 35, "serial": adb.serial, "adbTransportId": adb.transport, "apkSha256": expected, "encryptedFileSha256": encrypted,
            "installedBeforeUninstall": source_apks, "installedAfterReinstall": fresh_apks,
            "mainPidBefore": before, "mainPidAfter": after, "phases": [seed, restored, checked]}


def expected_source(checkout):
    expected = os.environ.get("GITHUB_SHA", checkout)
    if os.environ.get("GITHUB_EVENT_NAME") == "pull_request":
        # GITHUB_SHA is the synthetic merge commit; actions/checkout explicitly selects the PR head.
        event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text())
        expected = event["pull_request"]["head"]["sha"]
    require(re.fullmatch(r"[0-9a-f]{40}", checkout) and checkout == expected, "Checkout and workflow commit differ")
    return checkout


def avd_name(adb):
    # ADB's emulator-console command takes a serial. Read the Android 35 boot
    # property through the bound transport, including when the serial is reused.
    name = adb.command("shell", "getprop", "ro.boot.qemu.avd_name")
    if not name:
        # Older property from AOSP DevicePropertyNames; still the same bound transport.
        name = adb.command("shell", "getprop", "ro.kernel.qemu.avd_name")
    require(re.fullmatch(r"[A-Za-z0-9_.-]+", name), "Cannot identify running AVD")
    return name


def record_standard_apks(adb, source, diagnostics):
    suite = json.loads((diagnostics / "instrumentation-suite.json").read_text())
    require(suite.get("status") == "PASS" and suite.get("sourceCommit") == source and suite.get("actualSdk") == 35
            and suite.get("testSelection") == "default", "A passing full API 35 suite on this head is required")
    adb.bind()
    require((suite.get("serial"), suite.get("adbTransportId")) == (adb.serial, adb.transport),
            "Standard suite emulator transport changed")
    built = {APP: suite["subjectApkSha256"], TEST: suite["testApkSha256"]}
    installed = {pkg: installed_hash(adb, pkg) for pkg in APKS}
    require(installed == built, "Standard AVD has a different APK pair than its suite")
    record = {"sourceCommit": source, "avd": avd_name(adb), "installed": installed,
              "serial": adb.serial, "adbTransportId": adb.transport}
    (diagnostics / "backup-reinstall-apks.json").write_text(json.dumps(record, indent=2) + "\n")


def check_inputs(source, aapt2, standard):
    expected = {pkg: sha256(path) for pkg, path in APKS.items()}
    manifests = inspect_apk_pair(aapt2)
    if standard is not None:
        require(standard.get("sourceCommit") == source and standard.get("installed") == expected
                and re.fullmatch(r"[A-Za-z0-9_.-]+", standard.get("avd", ""))
                and standard["avd"] != REINSTALL_AVD,
                "PR reinstall requires a separate fresh AVD and the exact APK pair from its standard run")
    return expected, manifests


def checked_run(adb, source, proof, directory, aapt2, standard=None):
    expected, manifests = check_inputs(source, aapt2, standard)
    result = proof_run(adb, source, proof, directory, expected)
    if standard is not None:
        result["standardRun"] = standard
        result["reinstallAvd"] = REINSTALL_AVD
    result["apkManifests"] = manifests
    return result


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--serial")
    mode = cli.add_mutually_exclusive_group(required=True)
    mode.add_argument("--check-inputs", action="store_true", help="Validate the checkout and both APKs without starting or contacting a device")
    mode.add_argument("--disposable", action="store_true", help="Confirm a fresh dedicated synthetic test emulator")
    mode.add_argument("--record-standard-apks", action="store_true", help="Read the APK hashes from the standard suite AVD")
    args = cli.parse_args()
    if not args.check_inputs and not args.serial:
        cli.error("--serial is required for device operations")
    source = expected_source(subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip())
    diagnostics = Path("app/build/outputs/device-diagnostics")
    adb = Adb(args.serial)
    if args.record_standard_apks:
        record_standard_apks(adb, source, diagnostics)
        return
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    require(sdk, "Android SDK is required for APK manifest validation")
    aapt2 = Path(sdk) / "build-tools/35.0.0/aapt2"
    standard = None
    if os.environ.get("GITHUB_EVENT_NAME") == "pull_request":
        standard = json.loads((diagnostics / "backup-reinstall-apks.json").read_text())
        require(isinstance(standard, dict), "Missing PR standard APK evidence")
    if args.check_inputs:
        check_inputs(source, aapt2, standard)
        return
    proof = str(uuid.uuid4())
    directory = Path("app/build/outputs/backup-reinstall") / proof
    directory.mkdir(parents=True, exist_ok=False)
    try:
        result = checked_run(adb, source, proof, directory, aapt2, standard)
    except Exception as failure:
        (directory / "failure.txt").write_text(str(failure) + "\n")
        raise
    (directory / "result.json").write_text(json.dumps(result, indent=2) + "\n")
    print(f"Validated default-app reinstall on API 35: {directory / 'result.json'}")


if __name__ == "__main__":
    main()
