"""Exercise the CI init script with a real Gradle process and no network or emulator."""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]
GRADLE = Path(os.environ.get("EG_TEST_GRADLE", ROOT / "gradlew")).resolve()
INIT_SCRIPT = ROOT / "tools" / "prepare_android_test_runtime.gradle"


class AndroidTestRuntimePreparationTest(unittest.TestCase):
    def test_resolution_and_failure_before_device_execution(self):
        with tempfile.TemporaryDirectory() as temporary:
            project = Path(temporary)
            app = project / "app"
            app.mkdir()
            (project / "settings.gradle").write_text("rootProject.name = 'fixture'\ninclude ':app'\n")
            (app / "runner.jar").touch()
            (app / "build.gradle").write_text("""
def mode = providers.gradleProperty('fixture').get()
if (mode != 'absent') {
    def runner = configurations.create('_internal-unified-test-platform-fixture')
    if (mode == 'unresolved') {
        dependencies.add(runner.name, 'fixture:unresolvable:1')
    } else if (mode == 'missing-file') {
        dependencies.add(runner.name, files('missing.jar'))
    } else if (mode != 'empty') {
        dependencies.add(runner.name, files('runner.jar'))
    }
}
def unrelated = configurations.create('unrelatedClasspath')
dependencies.add(unrelated.name, 'fixture:unresolvable:1')
tasks.register('connectedDebugAndroidTest') {
    doLast { throw new GradleException('DEVICE_TASK_EXECUTED') }
}
""")
            scenarios = {
                "ready": (True, "Resolved 1 Android test-platform configurations"),
                "unresolved": (False, "fixture:unresolvable:1"),
                "empty": (False, "Android test-platform artifacts are missing"),
                "missing-file": (False, "Android test-platform artifacts are missing"),
                "absent": (False, "Android test-platform configurations were not registered"),
            }
            for mode, (should_pass, message) in scenarios.items():
                with self.subTest(mode=mode):
                    result = subprocess.run(
                        [str(GRADLE), "--offline", "--console=plain", "--max-workers=1",
                         "--init-script", str(INIT_SCRIPT), f"-Pfixture={mode}",
                         ":app:prepareAndroidTestRuntime"],
                        cwd=project, capture_output=True, text=True, timeout=120,
                    )
                    output = result.stdout + result.stderr
                    self.assertEqual(result.returncode == 0, should_pass, output)
                    self.assertIn(message, output)
                    self.assertNotIn("DEVICE_TASK_EXECUTED", output)


if __name__ == "__main__":
    unittest.main()
