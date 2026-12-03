import json
import os
import subprocess
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch

import visual_apk_provenance as apk


class VisualApkTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.input = self.root / "built"
        self.bundle = self.root / "bundle"
        self.staged = self.root / "installed"
        self.source = {"repository": "example/synthetic", "commit": "a" * 40, "runId": "405"}
        for package, path in apk.APKS.items():
            path = self.input / path
            path.parent.mkdir(parents=True)
            path.write_bytes(package.encode())
        # These tiny fixtures stand in for APKs. The producer uses SDK aapt2 to read the real APK manifest.
        self.reader = patch.object(apk.subprocess, "check_output",
                                   side_effect=lambda cmd, **kwargs: Path(cmd[-1]).read_text())
        self.reader.start()
        self.addCleanup(self.reader.stop)
        self.sha = apk.build(self.bundle, self.input, self.source, "1", "aapt2")

    def stage(self, **changed):
        values = dict(bundle=self.bundle, apk_root=self.staged, source=self.source, build_attempt="1",
                      test_attempt="1", expected_digest=self.sha, artifact_id="744")
        return apk.stage(**dict(values, **changed))

    def test_valid_primary_and_selective_retry_verify_same_pair(self):
        first = self.stage()
        shutil.rmtree(self.staged)
        retry = self.stage(test_attempt="3")
        self.assertEqual(first["producer"], retry["producer"])
        self.assertEqual("1", retry["producer"]["buildAttempt"])
        self.assertEqual("3", retry["testAttempt"])
        for package, path in apk.APKS.items():
            self.assertEqual(apk.digest(self.input / path), apk.digest(self.staged / path))
            self.assertEqual(apk.digest(self.staged / path), retry["producer"]["packages"][package]["sha256"])

    def test_wrong_provenance_or_missing_job_output_blocks_staging(self):
        variants = [dict(source=dict(self.source, **{field: value}))
                    for field, value in (("commit", "b" * 40), ("runId", "404"), ("repository", "other/repo"))]
        variants.extend([{"artifact_id": ""}, {"artifact_id": "1,2"}, {"expected_digest": ""},
                         {"expected_digest": "f" * 64}, {"build_attempt": "2", "test_attempt": "1"},
                         {"build_attempt": "2", "test_attempt": "2"}, {"test_attempt": "0"}])
        for variant in variants:
            with self.subTest(variant=variant), self.assertRaises(ValueError):
                self.stage(**variant)
            self.assertFalse(self.staged.exists())

    def test_deliberately_swapped_producer_packages_fail_before_manifest(self):
        first, second = [self.input / p for p in apk.APKS.values()]
        first.write_bytes(second.read_bytes())
        target = self.root / "bad-pair"
        with self.assertRaisesRegex(ValueError, "Wrong Android package"):
            apk.build(target, self.input, self.source, "1", "aapt2")
        self.assertFalse((target / apk.MANIFEST).exists())

    def test_replaced_tampered_missing_extra_and_symlink_input_never_stages(self):
        first, second = [path.name for path in apk.APKS.values()]
        for mutation in ("swapped", "altered", "empty", "missing", "extra", "symlink", "manifest"):
            trial = self.root / mutation
            shutil.copytree(self.bundle, trial)
            path = trial / first
            if mutation == "swapped":
                path.write_bytes((trial / second).read_bytes())
            elif mutation == "altered":
                path.write_bytes(b"corrupted")
            elif mutation == "empty":
                path.write_bytes(b"")
            elif mutation == "missing":
                path.unlink()
            elif mutation == "extra":
                (trial / "unexpected.apk").write_bytes(b"extra")
            elif mutation == "symlink":
                path.unlink()
                path.symlink_to(self.bundle / first)
            else:
                with (trial / apk.MANIFEST).open("a") as out:
                    out.write("\n")
            with self.subTest(mutation=mutation), self.assertRaises(ValueError):
                self.stage(bundle=trial)
            self.assertFalse(self.staged.exists())

    def test_existing_checkout_apk_stops_installation_and_is_preserved(self):
        target = self.staged / list(apk.APKS.values())[1]
        target.parent.mkdir(parents=True)
        target.write_bytes(b"stale")
        with self.assertRaisesRegex(ValueError, "already contains"):
            self.stage()
        self.assertEqual(b"stale", target.read_bytes())
        self.assertFalse((self.staged / list(apk.APKS.values())[0]).exists())

    def test_capture_and_control_only_attest_exact_installed_pair_and_consumer_attempt(self):
        proof = self.stage(test_attempt="2")
        expected = {p: fields["sha256"] for p, fields in proof["producer"]["packages"].items()}
        capture = dict(commit=self.source["commit"], runId="405", runAttempt="2", apkSha256=expected)
        for name in ("capture.json", "render-control.json", "startup.json"):
            path = self.root / name
            apk.write_json(path, capture)
            apk.bind_capture(proof, path)
            self.assertEqual(self.sha, apk.digest(path.with_name(apk.MANIFEST)))
            self.assertEqual({"artifactId": "744", "manifestSha256": self.sha, "captureSha256": apk.digest(path),
                              "installedPairVerified": True, "testAttempt": "2"},
                             json.loads(path.with_name("apk-consumer.json").read_text()))
        for changed in ({"apkSha256": {}}, {"apkSha256": dict.fromkeys(expected, "f" * 64)},
                        {"commit": "b" * 40}, {"runId": "999"}, {"runAttempt": "1"}):
            apk.write_json(path, dict(capture, **changed))
            with self.subTest(changed=changed), self.assertRaises(ValueError):
                apk.bind_capture(proof, path)
            self.assertFalse(json.loads(path.with_name("apk-consumer.json").read_text())["installedPairVerified"])

    def test_exact_paired_recording_shell_works_in_emulator_runner_posix_sh(self):
        workflow = (Path(__file__).resolve().parents[1] / ".github/workflows/android-visual-runtime.yml").read_text()
        stanza = workflow.split("          # Emulator-runner executes each script line", 1)[1]
        folded = stanza.split("          script: >-\n", 1)[1].split("      - name:", 1)[0]
        command = " ".join(line.strip() for line in folded.splitlines() if line.strip())
        # Exercise the actual expanded POSIX shell; the replacement only prints
        # the arguments the real Python capture would receive.
        prefix = 'python3 tools/runner_resource_observation.py capture "$RUNNER_TEMP/runner-resource/capture.json" -- python3 tools/visual_runtime/capture.py'
        self.assertIn(prefix, command)
        command = command.replace(prefix, "printf '%s\\n'")
        for scene, paired, expected in (("catalog", "true", ["catalog", "--paired-recording"]),
                                        ("catalog", "false", ["catalog"]),
                                        ("backup", "false", ["backup"])):
            output = subprocess.run(["sh", "-c", command], text=True, check=True, capture_output=True,
                env={**os.environ, "EG_VISUAL_SCENARIO": scene, "EG_VISUAL_PAIRED": paired}).stdout
            self.assertEqual(expected, output.splitlines())

    def test_exact_startup_shell_delivers_requested_trace_in_emulator_runner(self):
        workflow = (Path(__file__).resolve().parents[1] / ".github/workflows/android-visual-runtime.yml").read_text()
        diagnostic = workflow.split("  startup-diagnostic:\n", 1)[1]
        folded = diagnostic.split("          script: >-\n", 1)[1].split("      - name:", 1)[0]
        command = " ".join(line.strip() for line in folded.splitlines() if line.strip())
        prefix = "/usr/bin/python3 tools/visual_runtime/startup_diagnostic.py"
        self.assertIn(prefix, command)
        command = command.replace(prefix, "printf '%s\\n'")
        for requested, expected in (("true", ["--trace-cold-start"]), ("false", [""])):
            result = subprocess.run(["sh", "-c", command], text=True, check=True, capture_output=True,
                                    env={**os.environ, "EG_TRACE_COLD_START": requested})
            self.assertEqual(expected, result.stdout.splitlines())

    def test_workflow_builds_once_and_scenarios_use_producer_outputs(self):
        workflow = (Path(__file__).resolve().parents[1] / ".github/workflows/android-visual-runtime.yml").read_text()
        build, consumer_jobs = workflow.split("  visual-api35:\n")
        consumers, diagnostic = consumer_jobs.split("  startup-diagnostic:\n")
        self.assertEqual(1, workflow.count(":app:assembleDebugAndroidTest"))
        self.assertIn(":app:assembleDebugAndroidTest", build)
        self.assertIn("needs: build-apks", consumers)
        self.assertIn("artifact-ids: ${{ needs.build-apks.outputs.artifact-id }}", consumers)
        self.assertLess(consumers.index("visual_apk_provenance.py stage"), consumers.index("android-emulator-runner@"))
        self.assertEqual(2, consumers.count("visual_apk_provenance.py bind"))
        self.assertLess(consumers.index("visual_apk_provenance.py bind"), consumers.index("visual_runtime/analyze.py"))
        self.assertEqual(2, consumers.count("disable-animations: false"))
        self.assertIn('capture.py catalog --render-control', consumers)
        self.assertIn("test_check_kvm_capability.py", build)
        self.assertLess(consumers.index("capture.py catalog --render-control"),
                        consumers.index("check_kvm_capability.py app/build/outputs/catalog-render-control/kvm-capability.json"))
        self.assertLess(consumers.index("check_kvm_capability.py app/build/outputs/catalog-render-control/kvm-capability.json"),
                        consumers.index('visual_apk_provenance.py bind "$RUNNER_TEMP/visual-apk-input.json" "$out/render-control.json"'))

        self.assertIn("EG_VISUAL_PAIRED: ${{ matrix.scenario == 'catalog' && (inputs.render_control || (github.event_name == 'pull_request' && contains(github.event.pull_request.body, '[render-control]'))) }}", consumers)
        self.assertIn('if [ "$EG_VISUAL_PAIRED" = true ]; then set -- "$@" --paired-recording; fi', consumers)
        self.assertIn('capture.py "$@"', consumers)
        self.assertIn("retention-days: 7", build)
        self.assertIn("permissions:\n  contents: read\n", build)
        self.assertNotIn("github-token:", consumers)
        self.assertIn('["catalog","backup","fitness"{0}{1}{2}{3}{4}{5}{6}{7}{8}{9}{10}{11}{12}{13}{14}{15}]', consumers)
        for marker in ("[ime-scroll]", "[body-correction]", "[workout-history]",
                       "[planning-shopping]", "[receipt-review]", "[recipe-checkpoint]", "[nutrition-diary]", "[shopping-budget-unresolved]", "[data-quality-handoff]", "[recipe-piece-review]", "[timed-fefo-meal]", "[home-tasks]", "[barcode-history]", "[unidentified-meal]", "[body-raw-source]", "[recipe-pagination]"):
            self.assertIn(marker, consumers)
        self.assertIn("inputs.startup_diagnostic", diagnostic)
        self.assertIn("inputs.trace_cold_start", diagnostic)
        self.assertIn("'[startup-trace]'", diagnostic)
        self.assertIn('if [ "$EG_TRACE_COLD_START" = true ]; then set -- --trace-cold-start; fi', diagnostic)
        self.assertIn("'[startup-diagnostic]'", diagnostic)
        self.assertIn('verify_startup_evidence.py "$out" "$EG_TRACE_COLD_START"', diagnostic)
        self.assertIn("needs: build-apks", diagnostic)
        self.assertIn("artifact-ids: ${{ needs.build-apks.outputs.artifact-id }}", diagnostic)
        self.assertIn("digest-mismatch: error", diagnostic)
        self.assertLess(diagnostic.index("visual_apk_provenance.py stage"), diagnostic.index("android-emulator-runner@"))
        self.assertIn("disable-animations: false", diagnostic)
        self.assertIn("avd-name: launcher_startup_diagnostic", diagnostic)
        self.assertIn("-wipe-data", diagnostic)
        self.assertIn("visual_runtime/startup_diagnostic.py", diagnostic)
        self.assertIn('visual_apk_provenance.py bind "$RUNNER_TEMP/visual-apk-input.json" "$out/startup.json"', diagnostic)
        self.assertNotIn("gradlew", diagnostic)
        self.assertNotIn("github-token:", diagnostic)


if __name__ == "__main__":
    unittest.main()
