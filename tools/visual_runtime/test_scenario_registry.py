"""Guard the actual test-class/CI selector boundary without starting a device."""
from pathlib import Path
import re
import unittest

from scenarios import SCENARIOS


ROOT = Path(__file__).resolve().parents[2]
ANDROID_TESTS = ROOT / "app/src/androidTest/java/de/ernaehrung/demo"
WORKFLOW = ROOT / ".github/workflows/android-visual-runtime.yml"


class ScenarioRegistryTest(unittest.TestCase):
    def test_all_scenarios_have_one_real_entrypoint_and_are_excluded_from_regular_suite(self):
        runner = (ANDROID_TESTS / "SyntheticPersistenceInstrumentation.kt").read_text()
        classes = re.search(r"val visualClasses = listOf\((.*?)\)", runner, re.DOTALL)
        self.assertIsNotNone(classes)
        excluded = re.findall(r'"([^"]+)"', classes.group(1))
        expected = [scenario.test_class for scenario in SCENARIOS.values()]
        self.assertCountEqual(excluded, expected)
        self.assertIn('request.getString("class") in visualClasses', runner)
        self.assertIn('listOfNotNull(request.getString("notClass")) + visualClasses', runner)
        for scenario in SCENARIOS.values():
            with self.subTest(scenario=scenario.name):
                source = (ANDROID_TESTS / (scenario.test_class.rsplit(".", 1)[1] + ".kt")).read_text()
                methods = re.findall(r"@Test\s+fun\s+([A-Za-z_][A-Za-z_0-9]*)\s*\(", source)
                self.assertEqual(methods, [scenario.method], "Capture selects the full test class")
                self.assertEqual(len(scenario.events) % 2, 0)

    def test_manual_options_and_pr_matrix_cover_every_allowlisted_scenario(self):
        workflow = WORKFLOW.read_text()
        options = re.search(r"options: \[([^\]]+)\]", workflow)
        self.assertIsNotNone(options)
        self.assertCountEqual([item.strip() for item in options.group(1).split(",")],
                              ["standard", "all", *SCENARIOS])
        consumer = workflow.split("  visual-api35:\n", 1)[1].split("    env:", 1)[0]
        self.assertIn('["catalog","backup","fitness"', consumer)
        self.assertIn("github.event.pull_request.draft && contains(github.event.pull_request.body, '[focus-recipe-pagination]') && '[\"recipe-pagination\"]'", consumer)
        self.assertIn("ready_for_review", workflow.split("  pull_request:", 1)[1].split("    paths:", 1)[0])
        self.assertIn("contains(github.event.pull_request.body, '[recipe-pagination]') || contains(github.event.pull_request.body, '[focus-recipe-pagination]')", consumer)
        for scenario in set(SCENARIOS) - {"catalog", "backup", "fitness"}:
            with self.subTest(scenario=scenario):
                marker = "ime-scroll" if scenario == "catalog-ime-scroll" else scenario
                self.assertIn(f"contains(github.event.pull_request.body, '[{marker}]')", consumer)
                self.assertIn(f',"{scenario}"', consumer)
