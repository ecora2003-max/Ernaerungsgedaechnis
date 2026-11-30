import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import run_android_backup_reinstall as harness


PROOF = "dfbd242d-ad6a-402b-93f8-c17f4a056ad3"
SOURCE = "a" * 40
ROWS = "b" * 64
EXPECTED = {harness.APP: "c" * 64, harness.TEST: "d" * 64}


class SyntheticAdb:
    serial = "emulator-5554"

    def __init__(self):
        self.installed = set()
        self.calls = []
        self.overrides = {("emu", "avd", "name"): harness.REINSTALL_AVD + "\nOK"}
        self.pid = 30
        self.stopped = False

    def command(self, *args, **options):
        self.calls.append(args)
        if args in self.overrides:
            value = self.overrides[args]
            if isinstance(value, Exception):
                raise value
            return value
        if args == ("devices",):
            return "List of devices attached\nemulator-5554\tdevice"
        if args[:2] == ("shell", "getprop"):
            return "35" if args[2].endswith("sdk") else "1"
        if args[:4] == ("shell", "pm", "list", "users"):
            return "Users:\n UserInfo{0:Owner:13} running"
        if args[:3] == ("shell", "am", "get-current-user"):
            return "0"
        if args[:3] == ("shell", "settings", "get"):
            return "1"
        if args[:3] == ("shell", "settings", "put") or args[:2] in {
                ("shell", "svc"), ("shell", "input"), ("shell", "wm"), ("shell", "cmd")}:
            return ""
        if args[:4] == ("shell", "pm", "list", "packages"):
            return "\n".join("package:" + p for p in sorted(self.installed | {"android"}))
        if args[0] == "install":
            self.installed.add(harness.TEST if "-t" in args else harness.APP)
            return "Success"
        if args[0] == "uninstall":
            self.installed.remove(args[1])
            return "Success"
        if args[:3] == ("shell", "pm", "path"):
            if args[3] in self.installed:
                return "package:/data/app/" + args[3] + "/base.apk"
        if args[:2] == ("shell", "sha256sum"):
            p = args[2]
            checksum = EXPECTED[p.split("/")[-2]] if p.endswith(".apk") else "e" * 64
            return f"{checksum}  {p}"
        if args[:2] == ("shell", "test"):
            return ""
        if args[:2] == ("shell", "run-as"):
            return f"{PROOF}/{SOURCE}/{ROWS}"
        if args[:3] == ("shell", "am", "instrument"):
            name = next(s for s in args if s.startswith(harness.CLASS + "#")).split("#")[1]
            phase = next(k for k, v in harness.METHODS.items() if v == name)
            self.pid += 1
            marker = json.dumps(dict(phase=phase, proof=PROOF, source=SOURCE, sdk=35, pid=self.pid, digest=ROWS))
            return "\n".join(["INSTRUMENTATION_STATUS: EG_BACKUP_REINSTALL=" + marker,
                              "INSTRUMENTATION_STATUS: class=" + harness.CLASS, "INSTRUMENTATION_STATUS: test=" + name,
                              "OK (1 test)", "INSTRUMENTATION_CODE: -1"])
        if args[:3] == ("shell", "am", "start"):
            self.stopped = False
            self.pid += 1
            return "Status: ok"
        if args[:3] == ("shell", "am", "force-stop"):
            self.stopped = True
            return ""
        if args[:2] == ("shell", "pidof"):
            return "" if self.stopped else str(self.pid)
        raise AssertionError(args)


class ReinstallHarnessTest(unittest.TestCase):
    def run_fake(self, adb):
        hashes = {path: EXPECTED[pkg] for pkg, path in harness.APKS.items()}
        with tempfile.TemporaryDirectory() as directory, patch.object(harness, "sha256", side_effect=hashes.__getitem__):
            return harness.proof_run(adb, SOURCE, PROOF, Path(directory), EXPECTED)

    def test_actual_manifest_fields_are_checked_before_even_reading_the_device(self):
        ns = "http://schemas.android.com/apk/res/android:"
        def tree(name, target):
            return (f'E: instrumentation (line=3)\n  A: {ns}name(0x01010003)="{name}"\n'
                    f'  A: {ns}targetPackage(0x01010021)="{target}"')
        runner = harness.RUNNER.split("/")[1]
        correct = tree(runner, harness.APP)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            paths = {harness.APP: root / "app.apk", harness.TEST: root / "test.apk"}
            for path in paths.values():
                path.write_bytes(b"fixture")
            metadata = {"applicationId": harness.APP, "elements": [{"outputFile": "app.apk", "versionCode": 14, "versionName": "0.14.0"}]}
            (root / "output-metadata.json").write_text(json.dumps(metadata))
            for app, test, version, xml in [
                ("unrelated.existing.app", harness.TEST, 14, correct), (harness.APP, "other.test", 14, correct),
                (harness.APP, harness.TEST, 13, correct), (harness.APP, harness.TEST, 14, tree(runner, "another.target")),
                (harness.APP, harness.TEST, 14, tree("different.Runner", harness.APP)),
                (harness.APP, harness.TEST, 14, correct + "\n" + tree("extra.Runner", harness.APP)),
                (harness.APP, harness.TEST, 14, correct),
            ]:
                def sdk_output(args, **_):
                    if "xmltree" in args:
                        return xml
                    if args[-1] == str(paths[harness.APP]):
                        return f"package: name='{app}' versionCode='{version}' versionName='0.14.0'\napplication-debuggable"
                    return f"package: name='{test}' versionCode='' versionName=''\napplication-debuggable"
                with self.subTest(app=app, test=test, version=version, xml=xml), patch.dict(harness.APKS, paths, clear=True), \
                        patch.object(harness.subprocess, "check_output", side_effect=sdk_output):
                    if (app, test, version, xml) == (harness.APP, harness.TEST, 14, correct):
                        manifest = harness.inspect_apk_pair(Path("aapt2"))
                        self.assertEqual(manifest[harness.APP]["versionCode"], 14)
                        self.assertEqual(manifest[harness.TEST]["instrumentation"]["targetPackage"], harness.APP)
                    else:
                        adb = SyntheticAdb()
                        with self.assertRaises(RuntimeError):
                            harness.checked_run(adb, SOURCE, PROOF, root, Path("aapt2"))
                        self.assertEqual([], adb.calls)

    @unittest.skipUnless(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT"),
                         "Android SDK required for real binary manifest fixtures")
    def test_real_binary_manifests_reject_unrelated_app_and_runner_without_contacting_adb(self):
        sdk = Path(os.environ.get("ANDROID_HOME") or os.environ["ANDROID_SDK_ROOT"])
        aapt2 = sdk / "build-tools/35.0.0/aapt2"
        platform = sdk / "platforms/android-36/android.jar"
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            paths = {harness.APP: root / "subject.apk", harness.TEST: root / "test.apk"}
            metadata = {"applicationId": harness.APP, "elements": [{"outputFile": "subject.apk", "versionCode": 14,
                                                                    "versionName": "0.14.0"}]}
            (root / "output-metadata.json").write_text(json.dumps(metadata))

            def apk(package, output, instrumentation=""):
                manifest = root / "AndroidManifest.xml"
                manifest.write_text(f'<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}" '
                                    f'android:versionCode="14" android:versionName="0.14.0">'
                                    f'<application android:debuggable="true"/>{instrumentation}</manifest>')
                subprocess.run([aapt2, "link", "-I", platform, "--manifest", manifest, "-o", output], check=True, timeout=20)

            for app, runner, target in [(harness.APP, harness.CLASS, harness.APP),
                                        ("unrelated.existing.app", harness.RUNNER.split("/")[1], harness.APP),
                                        (harness.APP, harness.RUNNER.split("/")[1], "unrelated.target"),
                                        (harness.APP, harness.RUNNER.split("/")[1], harness.APP)]:
                apk(app, paths[harness.APP])
                apk(harness.TEST, paths[harness.TEST], f'<instrumentation android:name="{runner}" android:targetPackage="{target}" />')
                with self.subTest(app=app, runner=runner, target=target), patch.dict(harness.APKS, paths, clear=True):
                    if app == target == harness.APP and runner == harness.RUNNER.split("/")[1]:
                        _, manifests = harness.check_inputs(SOURCE, aapt2, None)
                        self.assertEqual(manifests[harness.TEST]["instrumentation"]["targetPackage"], harness.APP)
                    else:
                        adb = SyntheticAdb()
                        with self.assertRaises(RuntimeError):
                            harness.checked_run(adb, SOURCE, PROOF, root, aapt2)
                        self.assertEqual(adb.calls, [])

    def test_pr_uses_event_head_not_synthetic_merge_but_dispatch_still_uses_github_sha(self):
        merge = "f" * 40
        with tempfile.TemporaryDirectory() as directory:
            event = Path(directory) / "event.json"
            event.write_text(json.dumps({"pull_request": {"head": {"sha": SOURCE}}}))
            with patch.dict(os.environ, {"GITHUB_EVENT_NAME": "pull_request", "GITHUB_EVENT_PATH": str(event), "GITHUB_SHA": merge}):
                self.assertEqual(SOURCE, harness.expected_source(SOURCE))
                for wrong in (merge, "0" * 40):
                    with self.assertRaises(RuntimeError):
                        harness.expected_source(wrong)
            with patch.dict(os.environ, {"GITHUB_EVENT_NAME": "workflow_dispatch", "GITHUB_SHA": merge}):
                self.assertEqual(merge, harness.expected_source(merge))
                with self.assertRaises(RuntimeError):
                    harness.expected_source(SOURCE)

    def test_pr_binds_both_installed_standard_apks_and_a_separate_fresh_avd(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            suite = {"sourceCommit": SOURCE, "subjectApkSha256": EXPECTED[harness.APP],
                     "testApkSha256": EXPECTED[harness.TEST], "status": "PASS", "actualSdk": 35, "testSelection": "default"}
            (root / "instrumentation-suite.json").write_text(json.dumps(suite))
            first = SyntheticAdb()
            first.installed.update(harness.APKS)
            name = ("emu", "avd", "name")
            first.overrides[name] = "test\nOK"
            harness.record_standard_apks(first, SOURCE, root)
            self.assertFalse(any(call[0] in ("uninstall", "install") for call in first.calls))
            reference = json.loads((root / "backup-reinstall-apks.json").read_text())
            hashes = {path: EXPECTED[pkg] for pkg, path in harness.APKS.items()}
            with patch.object(harness, "inspect_apk_pair", return_value={}), patch.object(harness, "sha256", side_effect=hashes.__getitem__):
                for avd, evidence in [
                    ("test", reference), ("eg_backup_reinstall", dict(reference, installed={harness.APP: ROWS, harness.TEST: EXPECTED[harness.TEST]})),
                    ("eg_backup_reinstall", dict(reference, installed={harness.APP: EXPECTED[harness.APP], harness.TEST: ROWS})),
                    ("eg_backup_reinstall", dict(reference, sourceCommit="f" * 40)),
                    ("eg_backup_reinstall", dict(reference, avd="eg_backup_reinstall")), ("eg_backup_reinstall", reference),
                ]:
                    adb = SyntheticAdb()
                    adb.overrides[name] = avd + "\nOK"
                    if avd != "test" and evidence == reference:
                        result = harness.checked_run(adb, SOURCE, PROOF, root, Path("aapt2"), evidence)
                        self.assertEqual(result["standardRun"]["installed"], result["installedAfterReinstall"])
                        self.assertEqual("eg_backup_reinstall", result["reinstallAvd"])
                    else:
                        with self.assertRaises(RuntimeError):
                            harness.checked_run(adb, SOURCE, PROOF, root, Path("aapt2"), evidence)
                        if evidence != reference:
                            self.assertEqual(adb.calls, [])
                        else:
                            self.assert_read_only(adb)
            for field, value in (("status", "FAILED"), ("testSelection", "focused"), ("actualSdk", 26),
                                 ("sourceCommit", "0" * 40), ("testApkSha256", ROWS)):
                (root / "instrumentation-suite.json").write_text(json.dumps(dict(suite, **{field: value})))
                with self.subTest(field=field), self.assertRaises(RuntimeError):
                    harness.record_standard_apks(first, SOURCE, root)

    def test_three_phases_use_a_real_uninstall_and_compare_restart_and_both_apks(self):
        adb = SyntheticAdb()
        result = self.run_fake(adb)
        self.assertEqual(result["status"], "PASS")
        self.assertEqual([p["phase"] for p in result["phases"]], ["export", "restore", "verify"])
        self.assertEqual([c for c in adb.calls if c[0] == "uninstall"], [("uninstall", harness.TEST), ("uninstall", harness.APP)])
        self.assertEqual(sum(c[0] == "install" for c in adb.calls), 4)
        self.assertNotEqual(result["mainPidBefore"], result["mainPidAfter"])
        self.assertEqual(result["apkSha256"], EXPECTED)
        self.assertEqual(result["installedBeforeUninstall"], EXPECTED)
        self.assertEqual(result["installedAfterReinstall"], EXPECTED)

    def assert_read_only(self, adb):
        allowed = {("devices",), ("emu", "avd", "name"), ("shell", "getprop", "ro.kernel.qemu"),
                   ("shell", "getprop", "ro.build.version.sdk"), ("shell", "pm", "list", "users"),
                   ("shell", "am", "get-current-user"), ("shell", "pm", "list", "packages", "-u"),
                   ("shell", "test", "!", "-e", f"/sdcard/Download/EG-reinstall-{PROOF}.egbackup")}
        self.assertFalse(set(adb.calls) - allowed)

    def test_unexpected_device_existing_package_or_document_gets_no_harness_writes(self):
        for package, override in [(harness.APP, {}), (harness.TEST, {}),
                                  (None, {("devices",): "List of devices attached\nR58AY3\tdevice"}),
                                  (None, {("devices",): "List of devices attached\nemulator-5556\tdevice"}),
                                  (None, {("emu", "avd", "name"): "test\nOK"}),
                                  (None, {("shell", "getprop", "ro.kernel.qemu"): "0"}),
                                  (None, {("shell", "getprop", "ro.build.version.sdk"): "26"}),
                                  (None, {("shell", "am", "get-current-user"): "10"}),
                                  (None, {("shell", "pm", "list", "users"): "UserInfo{0:Owner:13}\nUserInfo{10:Other:12}"}),
                                  (None, {("shell", "test", "!", "-e", f"/sdcard/Download/EG-reinstall-{PROOF}.egbackup"):
                                          RuntimeError("document already exists")})]:
            with self.subTest(package=package, override=override):
                adb = SyntheticAdb()
                adb.overrides.update(override)
                if package:
                    adb.installed.add(package)
                with self.assertRaises(RuntimeError):
                    self.run_fake(adb)
                self.assert_read_only(adb)

    def test_airplane_mode_must_be_enabled_before_installation(self):
        adb = SyntheticAdb()
        adb.overrides[("shell", "settings", "get", "global", "airplane_mode_on")] = "0"
        with self.assertRaisesRegex(RuntimeError, "Offline provisioning required"):
            self.run_fake(adb)
        self.assertFalse(any(c[0] in ("install", "uninstall") for c in adb.calls))

    def test_failed_export_hash_private_marker_or_installed_hash_never_uninstalls(self):
        adb = SyntheticAdb()
        self.run_fake(adb)
        export = next(c for c in adb.calls if c[:3] == ("shell", "am", "instrument"))
        archive = next(c for c in adb.calls if c[:2] == ("shell", "sha256sum") and "/Download/" in c[-1])
        marker = next(c for c in adb.calls if c[:2] == ("shell", "run-as"))
        apk = next(c for c in adb.calls if c[:2] == ("shell", "sha256sum") and c[-1].endswith(".apk"))
        for call, reply in [(export, "FAILURES!!!\nINSTRUMENTATION_CODE: -1"), (archive, "Permission denied"),
                            (marker, "different-session"), (apk, "f" * 64 + "  " + apk[-1])]:
            with self.subTest(call=call):
                adb = SyntheticAdb()
                adb.overrides[call] = reply
                with self.assertRaises(RuntimeError):
                    self.run_fake(adb)
                self.assertFalse(any(c[0] == "uninstall" for c in adb.calls))

    def test_no_pass_after_changed_restored_rows_or_failed_post_restart_result(self):
        executed = SyntheticAdb()
        self.run_fake(executed)
        variants = []
        for call in executed.calls:
            if call[:3] == ("shell", "am", "instrument") and harness.CLASS + "#restoreIntoNewInstallation" in call:
                variants.append((call, SyntheticAdb().command(*call).replace(ROWS, "a" * 64)))
            if call[:3] == ("shell", "am", "instrument") and harness.CLASS + "#verifyPersistedRestoreAndRetry" in call:
                variants.append((call, "INSTRUMENTATION_CODE: -1"))
        self.assertEqual(len(variants), 2)
        for call, reply in variants:
            with self.subTest(call=call):
                adb = SyntheticAdb()
                adb.overrides[call] = reply
                with self.assertRaises(RuntimeError):
                    self.run_fake(adb)


if __name__ == "__main__":
    unittest.main()
