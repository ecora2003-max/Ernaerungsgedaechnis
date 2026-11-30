import json
import base64
import hashlib
import os
from pathlib import Path
import subprocess
import struct
import sys
import tempfile
import unittest
import zlib
from unittest.mock import patch

import run_android_backup_reinstall as harness


PROOF = "dfbd242d-ad6a-402b-93f8-c17f4a056ad3"
SOURCE = "a" * 40
ROWS = "b" * 64
BOOT = '1a6a1c1e-9aee-4881-ac33-a7e53bbbbb99'
EXPECTED = {harness.APP: "c" * 64, harness.TEST: "d" * 64}


def chunk(tag, data):
    return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))


def png(idat=None, width=1):
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, 1, 8, 0, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(b"\x00\x00") if idat is None else idat) + chunk(b"IEND", b""))


def markers(kind, data, phase="export"):
    size = harness.CHUNK_SIZE
    count = (len(data) + size - 1) // size
    return ["|".join(map(str, (PROOF, SOURCE, phase, kind, len(data), hashlib.sha256(data).hexdigest(),
                              i, count, base64.b64encode(data[i * size:(i + 1) * size]).decode()))) for i in range(count)]


class SyntheticAdb(harness.Adb):
    serial = "emulator-5554"

    def __init__(self):
        super().__init__("emulator-5554")
        self.installed = set()
        self.calls = []
        self.overrides = {("shell", "getprop", "ro.boot.qemu.avd_name"): harness.REINSTALL_AVD}
        self.pid = 30
        self.stopped = False

    def inventory(self, timeout=6):
        return self.command("devices", "-l")

    def phase_transcript(self, args, path, timeout=210):
        path.write_text(self.command(*args) + '\n')

    def probe(self, command, limit, timeout):
        self.calls.append(("probe", command))
        if command.startswith("dumpsys"):
            return b"mCurrentFocus=Window{u0 com.google.android.documentsui/.FilesActivity}\n"
        if command.startswith("logcat"):
            return b"TestRunner: synthetic fixture failed\n"
        if command.startswith("screencap"):
            return png()
        if command.startswith("uiautomator"):
            return b'<hierarchy><node text="after"/></hierarchy>\nUI hierchary dumped to: /proc/self/fd/1\n'
        raise AssertionError(command)

    def command(self, *args, **options):
        self.calls.append(args)
        if args in self.overrides:
            value = self.overrides[args]
            if isinstance(value, Exception):
                raise value
            return value
        if args == ("devices", "-l"):
            return "List of devices attached\nemulator-5554\tdevice product:test transport_id:7"
        if args == ("get-state",):
            return "device"
        if args == ("shell", "cat", harness.BOOT_PATH):
            return BOOT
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
            package = harness.TEST if "-t" in args else harness.APP
            if "-R" in args and package in self.installed:
                raise RuntimeError("adb install failed (1): Failure [INSTALL_FAILED_ALREADY_EXISTS]")
            self.installed.add(package)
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
    def run_fake(self, adb, directory=None):
        hashes = {path: EXPECTED[pkg] for pkg, path in harness.APKS.items()}
        with tempfile.TemporaryDirectory() as tmp, patch.object(harness, "sha256", side_effect=hashes.__getitem__):
            return harness.proof_run(adb, SOURCE, PROOF, Path(directory or tmp), EXPECTED)

    def test_each_failed_phase_keeps_its_own_before_teardown_surface_and_original_error(self):
        success = SyntheticAdb()
        with tempfile.TemporaryDirectory() as tmp:
            self.run_fake(success, tmp)
            self.assertEqual([], list(Path(tmp).glob('*failure*')))
            self.assertFalse(any(c[0] in ('probe', 'get-state') for c in success.calls))
        phases = [c for c in success.calls if c[:3] == ("shell", "am", "instrument")]
        for phase, call in zip(harness.METHODS, phases, strict=True):
            with self.subTest(phase=phase), tempfile.TemporaryDirectory() as tmp:
                path = Path(tmp)
                adb = SyntheticAdb()
                live = {"screenshot": png(), "hierarchy": b'<hierarchy><node text="Downloads"/></hierarchy>',
                        "foreground": b"com.google.android.documentsui"}
                stamps = [harness.SURFACE_PREFIX + row for kind, raw in live.items() for row in markers(kind, raw, phase)]
                adb.overrides[call] = "\n".join([*stamps, "FAILURES!!!", "INSTRUMENTATION_CODE: -1"])
                with self.assertRaisesRegex(RuntimeError, "failed original instrumentation result for " + phase):
                    self.run_fake(adb, path)
                report = json.loads((path / (phase + '-failure-evidence.json')).read_bytes())
                self.assertEqual((phase, PROOF, SOURCE, "7"), tuple(report[k] for k in ('phase','proof','sourceCommit','originalTransport')))
                self.assertEqual(set(live) | {'logcat'}, set(report['files']))
                for kind, file in report['files'].items():
                    raw = (path / file['file']).read_bytes()
                    self.assertEqual((len(raw), hashlib.sha256(raw).hexdigest()), (file['bytes'], file['sha256']))
                    if kind in live:
                        self.assertEqual((live[kind], 'before-teardown'), (raw, file['timing']))
                after = adb.calls[adb.calls.index(call) + 1:]
                self.assertTrue(all(c[0] in ('devices','get-state','probe') or c == ('shell','cat',harness.BOOT_PATH) for c in after))
                self.assertEqual(1, sum(c[0] == 'probe' for c in after))

    def test_incomplete_foreign_duplicate_or_tampered_live_surface_is_never_used(self):
        raw = b'<hierarchy><node text="' + b'A' * harness.CHUNK_SIZE + b'"/></hierarchy>'
        good = markers('hierarchy', raw)
        self.assertEqual(raw, harness.live_surface(good, 'hierarchy', PROOF, SOURCE, 'export'))
        for rows in (good[:1], good[::-1], good + good[-1:], [good[0].replace(PROOF, 'other'), *good[1:]],
                     [good[0], good[1].replace(SOURCE, 'c' * 40)], [r.replace('|export|', '|restore|') for r in good],
                     [r.replace(hashlib.sha256(raw).hexdigest(), ROWS) for r in good],
                     [r.replace(str(len(raw))+'|', '99999999|') for r in good]):
            with self.subTest(first=rows[0][:30]), self.assertRaises((RuntimeError, ValueError)):
                harness.live_surface(rows, 'hierarchy', PROOF, SOURCE, 'export')
        for kind, invalid in [('screenshot', png()[:-5]), ('screenshot', png()[:39]+b'bad'+png()[42:]),
                              ('screenshot', png(idat=b'wrong')), ('screenshot', png(width=20000)),
                              ('screenshot', png(idat=zlib.compress(b'x' * 65536))),
                              ('hierarchy', b'<hierarchy/>'), ('foreground', b'bad\npackage')]:
            with self.assertRaises((RuntimeError, ValueError)):
                harness.live_surface(markers(kind, invalid), kind, PROOF, SOURCE, 'export')

    def test_fallback_is_distinct_and_lost_transport_stops_before_any_replacement_read(self):
        for inventory in (None, 'emulator-5554 device transport_id:8', 'physical-phone device transport_id:7'):
            with self.subTest(inventory=inventory), tempfile.TemporaryDirectory() as tmp:
                adb = SyntheticAdb()
                adb.bind()
                adb.boot_id = BOOT
                if inventory:
                    adb.overrides[("devices", "-l")] = 'List of devices attached\n' + inventory
                with self.assertRaisesRegex(RuntimeError, 'original refusal'):
                    with harness.observing_phase(adb, 'restore', PROOF, SOURCE, Path(tmp)):
                        raise RuntimeError('original refusal')
                report = json.loads((Path(tmp) / 'restore-failure-evidence.json').read_bytes())
                if inventory:
                    self.assertEqual({}, report['files'])
                    self.assertEqual([('devices','-l'), ('devices','-l')], adb.calls)
                else:
                    self.assertEqual(4, len(report['files']))
                    self.assertTrue(all(item['timing'] == 'after-phase' for item in report['files'].values()))
        with tempfile.TemporaryDirectory() as tmp:
            adb = SyntheticAdb()
            adb.bind()
            adb.boot_id = BOOT
            with patch.object(adb, 'original_present', side_effect=[True, False]):
                harness.record_phase_failure(adb, 'export', PROOF, SOURCE, Path(tmp))
            self.assertEqual(1, sum(r[0] == 'probe' for r in adb.calls))
            with patch.object(harness, 'record_phase_failure', side_effect=OSError('disk unavailable')):
                with self.assertRaisesRegex(ValueError, 'original refusal'):
                    with harness.observing_phase(adb, 'verify', PROOF, SOURCE, Path(tmp)):
                        raise ValueError('original refusal')

    def test_reused_serial_and_transport_id_require_original_emulator_boot_before_probes(self):
        for baseline, current in [(BOOT, '20aac802-bbd7-43c7-9cdb-4dd34d1ef15d'),
                                  (BOOT, RuntimeError('boot unreadable')), (None, BOOT)]:
            with self.subTest(baseline=baseline, current=current), tempfile.TemporaryDirectory() as tmp:
                adb = SyntheticAdb()
                adb.bind()
                adb.boot_id = baseline
                adb.overrides[('shell', 'cat', harness.BOOT_PATH)] = current
                adb.calls.clear()
                with self.assertRaisesRegex(RuntimeError, 'original phase'):
                    with harness.observing_phase(adb, 'export', PROOF, SOURCE, Path(tmp)):
                        raise RuntimeError('original phase')
                report = json.loads((Path(tmp) / 'export-failure-evidence.json').read_bytes())
                self.assertFalse(report['files'])
                self.assertIn('transport', report['unavailable'])
                self.assertEqual([('devices', '-l'), ('get-state',), ('shell', 'cat', harness.BOOT_PATH)]
                                 if baseline else [], adb.calls)

    def test_real_partial_transcript_keeps_complete_foreground_on_timeout_and_nonzero(self):
        foreground = b'com.google.android.documentsui'
        screenshot = png()[:-12] + chunk(b'tEXt', b'Note\0' + b'x' * harness.CHUNK_SIZE) + png()[-12:]
        rows = markers('foreground', foreground) + markers('screenshot', screenshot)[:1]
        emitted = ''.join(harness.SURFACE_PREFIX + row + '\n' for row in rows)
        executable = subprocess.Popen
        for ending, timeout, error in [('time.sleep(10)', 0.5, subprocess.TimeoutExpired),
                                       ('sys.exit(17)', 4, RuntimeError)]:
            with self.subTest(ending=ending), tempfile.TemporaryDirectory() as tmp:
                path = Path(tmp)
                fixture = path / 'fixture.txt'
                fixture.write_text(emitted)
                program = ('import sys,time; sys.stdout.buffer.write(open(sys.argv[1],"rb").read()); '
                           'sys.stdout.flush(); ' + ending)
                def local(args, **kwargs):
                    self.assertEqual(['adb', '-t', '7', 'shell', 'am', 'instrument'], args)
                    return executable([sys.executable, '-c', program, str(fixture)], **kwargs)
                adb = harness.Adb('emulator-5554')
                adb.transport, adb.boot_id = '7', BOOT
                with patch.object(subprocess, 'Popen', side_effect=local), patch.object(adb, 'original_present', return_value=False), \
                     patch.object(adb, 'probe') as probe, self.assertRaises(error) as original:
                    with harness.observing_phase(adb, 'export', PROOF, SOURCE, path):
                        adb.phase_transcript(['shell', 'am', 'instrument'], path / 'export.txt', timeout)
                self.assertNotIn(rows[0].split('|')[-1], str(original.exception))
                if error is RuntimeError:
                    self.assertIn('exited 17', str(original.exception))
                self.assertEqual(emitted, (path / 'export.txt').read_text())
                report = json.loads((path / 'export-failure-evidence.json').read_bytes())
                self.assertEqual(['foreground'], list(report['files']))
                self.assertEqual('before-teardown', report['files']['foreground']['timing'])
                self.assertEqual(foreground, (path / report['files']['foreground']['file']).read_bytes())
                self.assertIn('screenshot', report['unavailable'])
                probe.assert_not_called()

    def test_fallback_adb_reads_bind_the_old_transport_and_enforce_a_deadline_and_size(self):
        adb = harness.Adb('emulator-5554')
        adb.transport = '7'
        adb.boot_id = BOOT
        with patch.object(harness.subprocess, 'check_output', return_value=b'123') as sdk:
            self.assertEqual(b'123', adb.probe('screencap -p', 3, 2))
            self.assertEqual(['adb','-t','7','exec-out', f'test "$(cat {harness.BOOT_PATH})" = {BOOT} && {{ screencap -p; }} | head -c 4'], sdk.call_args.args[0])
            with self.assertRaisesRegex(RuntimeError, 'oversized'):
                adb.probe('screencap -p', 2, 2)
        with tempfile.TemporaryDirectory() as tmp, patch.object(harness.time, 'monotonic', side_effect=[10,24]):
            fake = SyntheticAdb()
            fake.bind()
            fake.boot_id = BOOT
            harness.record_phase_failure(fake, 'verify', PROOF, SOURCE, Path(tmp))
            self.assertEqual([('devices','-l')], fake.calls)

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
                     "testApkSha256": EXPECTED[harness.TEST], "status": "PASS", "actualSdk": 35, "testSelection": "default",
                     "serial": "emulator-5554", "adbTransportId": "7"}
            (root / "instrumentation-suite.json").write_text(json.dumps(suite))
            wrong = SyntheticAdb()
            wrong.overrides[("devices", "-l")] = "List of devices attached\nemulator-5554 device transport_id:8"
            with self.assertRaisesRegex(RuntimeError, "Standard suite emulator transport changed"):
                harness.record_standard_apks(wrong, SOURCE, root)
            self.assertEqual([("devices", "-l")], wrong.calls)
            first = SyntheticAdb()
            first.installed.update(harness.APKS)
            name = ("shell", "getprop", "ro.boot.qemu.avd_name")
            first.overrides[name] = "test"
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
                    adb.overrides[name] = avd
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

    def test_neither_install_pair_replaces_a_package_that_appears_after_the_absence_check(self):
        class ConcurrentInstallAdb(SyntheticAdb):
            def __init__(self, install_number):
                super().__init__()
                self.install_number = install_number

            def command(self, *args, **options):
                if args[0] == "install":
                    self.install_number -= 1
                    if self.install_number == 0:
                        self.installed.add(harness.TEST if "-t" in args else harness.APP)
                return super().command(*args, **options)

        for install_number in range(1, 5):
            with self.subTest(install_number=install_number):
                adb = ConcurrentInstallAdb(install_number)
                package = harness.APP if install_number % 2 else harness.TEST
                with self.assertRaisesRegex(RuntimeError, "INSTALL_FAILED_ALREADY_EXISTS"):
                    self.run_fake(adb)
                self.assertIn(package, adb.installed)
                self.assertEqual(install_number, sum(call[0] == "install" for call in adb.calls))
                expected_uninstalls = [] if install_number <= 2 else [("uninstall", harness.TEST), ("uninstall", harness.APP)]
                self.assertEqual(expected_uninstalls, [call for call in adb.calls if call[0] == "uninstall"])

    def assert_read_only(self, adb):
        allowed = {("devices", "-l"), ("shell", "getprop", "ro.boot.qemu.avd_name"), ("shell", "getprop", "ro.kernel.qemu"),
                   ("shell", "getprop", "ro.build.version.sdk"), ("shell", "pm", "list", "users"),
                   ("shell", "am", "get-current-user"), ("shell", "pm", "list", "packages", "-u"),
                   ("shell", "test", "!", "-e", f"/sdcard/Download/EG-reinstall-{PROOF}.egbackup")}
        self.assertFalse(set(adb.calls) - allowed)

    def test_unexpected_device_existing_package_or_document_gets_no_harness_writes(self):
        for package, override in [(harness.APP, {}), (harness.TEST, {}),
                                  (None, {("devices", "-l"): "List of devices attached\nR58AY3\tdevice"}),
                                  (None, {("devices", "-l"): "List of devices attached\nemulator-5556\tdevice"}),
                                  (None, {("shell", "getprop", "ro.boot.qemu.avd_name"): "test"}),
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

    def test_replacement_after_authorization_cannot_receive_uninstall_or_other_device_commands(self):
        original = SyntheticAdb()
        foreign = SyntheticAdb()
        foreign.installed.update(harness.APKS)
        preflight = "List of devices attached\nemulator-5554 device product:test transport_id:7"
        active = "7"
        hash_reads = 0
        targeted = []

        def sdk(args, **kwargs):
            nonlocal active, hash_reads
            self.assertEqual("adb", args[0])
            targeted.append(args[1:3])
            cmd = tuple(args[3:])
            if args[1:3] == ["-t", "7"] and active == "8":
                return subprocess.CompletedProcess(args, 1, "", "transport 7 is no longer available")
            device = original if active == "7" else foreign
            out = device.command(*cmd)
            if cmd[:2] == ("shell", "sha256sum") and cmd[-1].endswith(harness.TEST + "/base.apk"):
                hash_reads += 1
                if hash_reads == 2:  # The last APK match, immediately before the first full uninstall.
                    active = "8"
            return subprocess.CompletedProcess(args, 0, out, "")

        def instrument(adb, args, path, timeout=210):
            path.write_text(adb.command(*args))

        with patch.object(harness.Adb, "phase_transcript", instrument), patch.object(harness.subprocess, "check_output", return_value=preflight) as inventory, \
             patch.object(harness.subprocess, "run", side_effect=sdk), self.assertRaisesRegex(RuntimeError, "transport 7"):
            self.run_fake(harness.Adb(original.serial))
        inventory.assert_called_once_with(["adb", "devices", "-l"], text=True, timeout=6)
        self.assertTrue(targeted)
        self.assertTrue(all(pair == ["-t", "7"] for pair in targeted))
        self.assertEqual([], foreign.calls)
        self.assertEqual(set(harness.APKS), foreign.installed)

    def test_avd_identity_falls_back_only_on_an_empty_property(self):
        modern = ("shell", "getprop", "ro.boot.qemu.avd_name")
        old = ("shell", "getprop", "ro.kernel.qemu.avd_name")
        for modern_value, old_value, accepted in (
            ("", harness.REINSTALL_AVD, True),
            ("", "", False),
            ("test", harness.REINSTALL_AVD, False),
            ("bad name", harness.REINSTALL_AVD, False),
        ):
            with self.subTest(modern=modern_value, legacy=old_value):
                adb = SyntheticAdb()
                adb.overrides.update({modern: modern_value, old: old_value})
                if accepted:
                    self.assertEqual("PASS", self.run_fake(adb)["status"])
                else:
                    with self.assertRaises(RuntimeError):
                        self.run_fake(adb)
                    self.assertFalse(any(call[0] in ("install", "uninstall") for call in adb.calls))
                self.assertEqual(not modern_value, old in adb.calls)

    def test_ambiguous_or_offline_transport_is_rejected_before_device_access(self):
        for rows in ["emulator-5554 device", "emulator-5554 offline transport_id:7",
                     "emulator-5554 device transport_id:7 transport_id:8",
                     "emulator-5554 device transport_id:7\nemulator-5556 device transport_id:8"]:
            with self.subTest(rows=rows), patch.object(harness.subprocess, "check_output",
                    return_value="List of devices attached\n" + rows), patch.object(harness.subprocess, "run") as sdk:
                with self.assertRaises(RuntimeError):
                    self.run_fake(harness.Adb("emulator-5554"))
                sdk.assert_not_called()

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
