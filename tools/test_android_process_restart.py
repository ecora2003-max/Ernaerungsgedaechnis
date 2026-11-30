"""Host-only shell rejection tests. No emulator/Android PASS is produced here."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().with_name("run_android_process_restart.sh")
FAKE_ADB = r'''#!/usr/bin/env python3
import hashlib, json, os, sys, uuid
from pathlib import Path
args = sys.argv[3:] if sys.argv[1:2] == ['-t'] else sys.argv[1:]
if args != ['devices','-l']:
    assert sys.argv[1:3] == ['-t','7']
mode = os.environ['EG_PROOF_TEST_MODE']
statefile = Path(os.environ['EG_PROOF_TEST_STATE'])
log = Path(os.environ['EG_PROOF_TEST_CALLS'])
with log.open('a') as output: output.write(json.dumps(args) + '\n')
state = json.loads(statefile.read_text()) if statefile.exists() else {'starts': 0, 'stopped': False}
if args == ['devices','-l']:
    replaced = (mode == 'replaced' or (mode == 'replaced-after-read' and state.get('read')))
    print('List of devices attached\nemulator-5554 device product:sdk transport_id:' + ('8' if replaced else '7'))
elif args == ['get-state']:
    if mode == 'replaced-after-read' and state.get('read'): sys.exit(1)
    print('device')
elif args == ['shell', 'getprop', 'ro.kernel.qemu']:
    print('0' if mode == 'physical' else '1')
elif args == ['shell', 'getprop', 'ro.build.version.sdk']:
    print('35')
elif args == ['shell','pm','list','packages','-u']:
    print('package:android')
    if mode == 'resident': print('package:de.ernaehrung.demo')
elif args[:3] == ['shell','pm','path']:
    print('package:/data/app/' + args[3] + '-x/base.apk')
elif args[:2] == ['shell','sha256sum']:
    pkg = args[2].split('/')[-2][:-2]
    digest = hashlib.sha256(pkg.encode()).hexdigest()
    if pkg.endswith('.test') and (mode == 'before-mismatch' or (mode == 'after-mismatch' and state.get('read'))):
        digest = '0' * 64
    print(digest + '  ' + args[2])
elif args and args[0] == 'install':
    print('Success')
elif args[:3] == ['shell', 'am', 'instrument']:
    def option(name): return args[args.index(name) + 1]
    phase, proof, source = option('phase'), option('proof_id'), option('source_sha')
    if phase == 'read': state['read'] = True
    if mode == 'wrong-source': source = 'b' * 40
    values = dict(STATUS='PASS', PHASE=phase, PROOF=proof, SOURCE=source,
                  PID='10' if phase == 'seed' else '30', SDK='35')
    fields = ('product', 'original', 'revision', 'alias', 'plan', 'receipt', 'line', 'stock',
              'recipe', 'output', 'outputVersion', 'rawMeal', 'cookedMeal')
    # Stable synthetic UUID4 shapes across fake ADB processes, unrelated to real Room evidence.
    trace = {name: str(uuid.UUID(int=i + 1, version=4)) for i, name in enumerate(fields)}
    trace['price'] = 'receipt-' + 'a' * 32
    if mode == 'changed-trace' and phase == 'read':
        trace['rawMeal'] = str(uuid.uuid4())
    if mode == 'incomplete-trace':
        del trace['original']
    if mode == 'reused-trace-row':
        trace['rawMeal'] = trace['cookedMeal']
    if mode != 'missing-trace':
        values['FOOD_TRACE'] = json.dumps(trace)
    for key, value in values.items(): print('INSTRUMENTATION_RESULT: EG_RESTART_' + key + '=' + value)
    print('INSTRUMENTATION_CODE: ' + ('0' if mode == 'shell-zero-failure' else '-1'))
elif args[:3] == ['shell', 'am', 'start']:
    state['starts'] += 1
    state['stopped'] = False
    print('Status: ok')
elif args[:3] == ['shell', 'am', 'force-stop']:
    state['stopped'] = mode != 'survived'
elif args[:2] == ['shell', 'pidof']:
    if state['stopped']: sys.exit(1)
    print('20' if state['starts'] == 1 or mode == 'same-pid' else '40')
else:
    print('synthetic shell harness diagnostic only')
statefile.write_text(json.dumps(state))
'''


class ProcessRestartShellTest(unittest.TestCase):
    def run_case(self, mode):
        with tempfile.TemporaryDirectory(prefix="eg-process-shell-test-") as directory:
            root = Path(directory)
            binaries = root / "bin"
            binaries.mkdir()
            for name, content in {
                "adb": FAKE_ADB,
                "git": "#!/bin/sh\necho aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\n",
            }.items():
                path = binaries / name
                path.write_text(content)
                path.chmod(0o700)
            output = root / "app/build/outputs"
            (root / "tools").symlink_to(SCRIPT.parent, target_is_directory=True)
            suite = {"format": "android-instrumentation-v1", "status": "PASS", "gradleExit": 0, "sourceCommit": "a" * 40,
                     "runId": "12", "runAttempt": "1", "actualSdk": 35, "serial": "emulator-5554", "adbTransportId": "7",
                     "installedApksMatched": True, "verifiedSuiteInstallsRemoved": True, "installedApks": {},
                     "packagesAbsentBeforeGradle": ["de.ernaehrung.demo", "de.ernaehrung.demo.test"],
                     "caseOutcomes": {"synthetic#test": "passed"}}
            xml = output / "androidTest-results/connected/debug/TEST-device.xml"
            xml.parent.mkdir(parents=True)
            xml.write_text('<testsuite tests="1" errors="0" failures="0" skipped="0"><testcase classname="synthetic" name="test"/></testsuite>')
            suite["junitReports"] = [{"file": "debug/TEST-device.xml", "sha256": hashlib.sha256(xml.read_bytes()).hexdigest()}]
            for name, pkg, field in (("debug/app-debug.apk", "de.ernaehrung.demo", "subjectApkSha256"),
                    ("androidTest/debug/app-debug-androidTest.apk", "de.ernaehrung.demo.test", "testApkSha256")):
                path = root / "app/build/outputs/apk" / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(pkg.encode())
                suite[field] = hashlib.sha256(path.read_bytes()).hexdigest()
                suite["installedApks"][pkg] = {"status": "MATCHED", "installedSha256": suite[field], "buildPath": "apk/" + name}
            diagnostics = output / "device-diagnostics"
            diagnostics.mkdir()
            (diagnostics / "instrumentation-suite.json").write_text(json.dumps(suite))
            if mode == "changed-suite-report": xml.write_text("changed")
            if mode == "changed-local-apk": path.write_bytes(b"changed")
            env = dict(os.environ, PATH=str(binaries) + os.pathsep + os.environ["PATH"],
                       GITHUB_RUN_ID="12", GITHUB_RUN_ATTEMPT="1", EG_PROOF_TEST_MODE=mode, EG_PROOF_TEST_STATE=str(root / "state"),
                       EG_PROOF_TEST_CALLS=str(root / "calls"))
            result = subprocess.run(["bash", str(SCRIPT)], cwd=root, env=env,
                                    capture_output=True, text=True, timeout=20)
            evidence = root / "app/build/outputs/device-diagnostics/process-restart.json"
            log = root / "calls"
            calls = [json.loads(line) for line in log.read_text().splitlines()] if log.exists() else []
            if mode == "success":
                self.assertEqual(0, result.returncode, result.stderr)
                data = json.loads(evidence.read_text())
                self.assertNotEqual(data["mainPidBefore"], data["mainPidAfter"])
                self.assertNotEqual(data["seedPid"], data["readPid"])
                self.assertEqual(14, len(data["purchasedRecipeTrace"]))
                self.assertEqual(data["suiteEvidenceSha256"], hashlib.sha256((diagnostics / "instrumentation-suite.json").read_bytes()).hexdigest())
                for point, link in data["installedApkEvidence"].items():
                    raw = (diagnostics / link["file"]).read_bytes()
                    self.assertEqual(hashlib.sha256(raw).hexdigest(), link["sha256"])
                    self.assertEqual(point, json.loads(raw)["phase"])
                    self.assertEqual(data["proofId"], json.loads(raw)["proofId"])
            else:
                self.assertNotEqual(0, result.returncode, result.stdout)
                self.assertFalse(evidence.exists())
            if mode == "physical":
                self.assertEqual([["devices", "-l"], ["shell", "getprop", "ro.kernel.qemu"]], calls)
            if mode in ("resident", "replaced", "changed-suite-report", "changed-local-apk"):
                self.assertFalse(any(c[:1] == ["install"] for c in calls))
            if mode == "before-mismatch":
                self.assertFalse(any(c[:3] == ["shell", "am", "instrument"] for c in calls))

    def test_valid_shell_evidence_is_accepted(self): self.run_case("success")
    def test_physical_device_is_refused_before_install(self): self.run_case("physical")
    def test_shell_zero_does_not_hide_instrumentation_failure(self): self.run_case("shell-zero-failure")
    def test_wrong_source_is_refused(self): self.run_case("wrong-source")
    def test_surviving_process_is_refused(self): self.run_case("survived")
    def test_missing_food_trace_is_refused(self): self.run_case("missing-trace")
    def test_changed_food_trace_is_refused(self): self.run_case("changed-trace")
    def test_partial_food_trace_is_refused(self): self.run_case("incomplete-trace")
    def test_reused_food_trace_identity_is_refused(self): self.run_case("reused-trace-row")
    def test_reused_pid_is_refused(self): self.run_case("same-pid")

    def test_suite_custody_and_measured_installs_gate_the_restart(self):
        for mode in ("resident", "replaced", "changed-suite-report", "changed-local-apk",
                     "before-mismatch", "after-mismatch", "replaced-after-read"):
            with self.subTest(mode=mode):
                self.run_case(mode)


if __name__ == "__main__":
    unittest.main()
