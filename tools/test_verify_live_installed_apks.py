import hashlib
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from verify_live_installed_apks import LIVE_CLASS, PACKAGES, verify


class InstalledLiveApksTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.output = Path(temp.name)
        self.started = self.output / "started"
        self.started.touch()
        self.xml = self.output / "androidTest-results/connected/debug/TEST-device.xml"
        self.xml.parent.mkdir(parents=True)
        self.xml.write_text(f'<testsuite tests="1" failures="0" skipped="0" errors="0">'
                            f'<testcase classname="{LIVE_CLASS}" name="live"/></testsuite>')
        self.paths = {}
        self.installed = {}
        self.commit = "a" * 40
        env = patch.dict(os.environ, EG_SOURCE_COMMIT=self.commit, GITHUB_RUN_ID="101", GITHUB_RUN_ATTEMPT="2")
        env.start()
        self.addCleanup(env.stop)
        for package, relative in PACKAGES.values():
            artifact = self.output / relative
            artifact.parent.mkdir(parents=True)
            artifact.write_bytes(package.encode())
            device_path = f"/data/app/~~abc==/{package}-xx~/base.apk"
            self.paths[package] = "package:" + device_path
            self.installed[device_path] = hashlib.sha256(package.encode()).hexdigest()

    def run_command(self, *args):
        if args == ("git", "rev-parse", "HEAD"):
            return self.commit
        if args == ("adb", "get-serialno"):
            return "emulator-5554"
        self.assertEqual(args[:4], ("adb", "-s", "emulator-5554", "shell"))
        if args[4:6] == ("pm", "path"):
            return self.paths[args[6]]
        self.assertEqual(args[4], "sha256sum")
        return self.installed[args[5]] + "  " + args[5]

    def test_proves_both_installed_apks_and_original_result(self):
        proof = verify(self.output, self.started, self.run_command)
        self.assertEqual((proof["sourceCommit"], proof["runId"], proof["runAttempt"]),
                         (self.commit, "101", "2"))
        self.assertEqual(proof["junitReports"], [{
            "file": "debug/TEST-device.xml", "sha256": hashlib.sha256(self.xml.read_bytes()).hexdigest()}])
        for role, (name, relative) in PACKAGES.items():
            package = proof["packages"][role]
            self.assertEqual((package["package"], package["buildPath"]), (name, relative))
            self.assertEqual(package["buildSha256"], self.installed[package["installedPath"]])
            self.assertEqual(package["installedSha256"], package["buildSha256"])

    def test_either_changed_apk_fails(self):
        for package, _ in PACKAGES.values():
            with self.subTest(package=package), patch.dict(self.installed, {
                    self.paths[package].removeprefix("package:"): "b" * 64}):
                with self.assertRaisesRegex(ValueError, "differs"):
                    verify(self.output, self.started, self.run_command)

    def test_split_or_missing_package_does_not_prove_the_build(self):
        for result in ("", "package:/data/app/a/base.apk\npackage:/data/app/a/split.apk"):
            with self.subTest(result=result), patch.dict(self.paths, {"de.ernaehrung.demo": result}):
                with self.assertRaisesRegex(ValueError, "one installed"):
                    verify(self.output, self.started, self.run_command)

    def test_no_fresh_live_result_does_not_even_query_adb(self):
        def unexpected(*args):
            self.fail(f"Unexpected command {args}")
        original = self.xml.read_text()
        for xml in (original.replace(LIVE_CLASS, "OtherTest"), original.replace('skipped="0"', 'skipped="1"')
                    .replace('name="live"/>', 'name="live"><skipped/></testcase>')):
            self.xml.write_text(xml)
            with self.assertRaisesRegex(ValueError, "fresh, passed"):
                verify(self.output, self.started, unexpected)
        self.xml.write_text(original)
        os.utime(self.xml, ns=(0, 0))
        with self.assertRaisesRegex(ValueError, "fresh, passed"):
            verify(self.output, self.started, unexpected)
        self.xml.unlink()
        with self.assertRaisesRegex(ValueError, "fresh, passed"):
            verify(self.output, self.started, unexpected)
