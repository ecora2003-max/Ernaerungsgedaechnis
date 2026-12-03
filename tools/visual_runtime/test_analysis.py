"""Host-only checks using a generated ffmpeg test pattern; no app evidence."""
import csv
import json
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest

from analyze import MAGIC, analyze, read_events, read_frame_clock
from scenarios import BACKUP, BODY_CORRECTION, CATALOG, CATALOG_IME_SCROLL, FITNESS, NUTRITION_DIARY, PLANNING_SHOPPING, RECIPE_CHECKPOINT, RECEIPT_REVIEW, SCENARIOS, SHOPPING_BUDGET_UNRESOLVED, WORKOUT_HISTORY


class ClockTest(unittest.TestCase):
    def test_clock_rejects_missing_drift_and_different_counts(self):
        ticks = [1000000000, 1050000000, 1100000000]
        meta = MAGIC + struct.pack("<IqI3Q", 2, 0, 3, *ticks)
        self.assertEqual(read_frame_clock(meta, [0, .05, .10]), ticks)
        for data, pts in ((meta, [0, .05]), (meta, [0, .02, .10]), (b"", [0, .05, .10])):
            with self.assertRaises(ValueError):
                read_frame_clock(data, pts)

    def test_missing_and_nonmonotone_events_fail(self):
        with self.assertRaises(ValueError):
            read_events("launch_begin 1\nhome_ready 2", CATALOG)
        with self.assertRaises(ValueError):
            read_events("\n".join(e + " 1" for e in CATALOG.events), CATALOG)

    def test_diagnostic_prefix_rejects_empty_missing_repeated_or_nonmonotone_events(self):
        first, second, third = CATALOG.events[:3]
        for log in ("", f"{first} 1\n{third} 2", f"{first} 1\n{first} 2", f"{first} 2\n{second} 1"):
            with self.subTest(log=log), self.assertRaises(ValueError):
                read_events(log, CATALOG, allow_prefix=True)

    def test_backup_rejects_catalog_and_partial_marker_sets(self):
        log = "\n".join(f"{event} {i + 1}" for i, event in enumerate(BACKUP.events))
        self.assertEqual(len(read_events(log, BACKUP)), 16)
        with self.assertRaises(ValueError):
            read_events(log, CATALOG)
        with self.assertRaises(ValueError):
            read_events(log.rsplit("\n", 1)[0], BACKUP)

    def test_body_correction_requires_the_interruption_and_fresh_approval(self):
        scenario = BODY_CORRECTION
        sequence = [f"{event} {i + 1}" for i, event in enumerate(scenario.events)]
        self.assertEqual(len(read_events("\n".join(sequence), scenario)), 22)
        for missing in ("body_confirmed_ready", "body_interrupted_ready", "body_original_restored", "body_approval_reset", "body_water_options_ready", "body_water_percent_ready"):
            with self.subTest(marker=missing), self.assertRaises(ValueError):
                read_events("\n".join(line for line in sequence if line.split()[0] != missing), scenario)
        with self.assertRaises(ValueError):
            read_events("\n".join(sequence), FITNESS)
        self.assertEqual(scenario.scroll_starts, ("body_history_scroll_begin",))

    def test_workout_history_requires_both_scrolls_and_exercise_and_sport_selections(self):
        names = WORKOUT_HISTORY.events
        self.assertEqual(len(names), 32)
        self.assertEqual(WORKOUT_HISTORY.scroll_starts, ("workout_history_scroll_begin", "workout_history_scroll_up_begin"))
        log = [f"{name} {i + 1}" for i, name in enumerate(names)]
        self.assertEqual(len(read_events("\n".join(log), WORKOUT_HISTORY)), 32)
        for missing in (*WORKOUT_HISTORY.scroll_starts, "workout_history_strength_ready", "workout_history_rowing_ready",
                        "workout_history_sport_strength_ready", "workout_history_sport_rowing_ready"):
            with self.subTest(marker=missing), self.assertRaises(ValueError):
                read_events("\n".join(line for line in log if line.split()[0] != missing), WORKOUT_HISTORY)

    def test_planning_shopping_requires_selected_and_applied_ranges_and_budget_after_handoff(self):
        scenario = PLANNING_SHOPPING
        sequence = [f"{event} {i + 1}" for i, event in enumerate(scenario.events)]
        self.assertEqual(len(read_events("\n".join(sequence), scenario)), 28)
        self.assertEqual(scenario.scroll_starts, ("planning_shopping_need_scroll_begin", "planning_shopping_selector_scroll_begin"))
        for name in ("plan_five_weeks_selected", "plan_five_weeks_applied", "shop_five_weeks_selected", "shop_five_weeks_applied", "need_five_weeks_ready",
                     "selector_restored", "shop_four_weeks_selected", "budget_chosen", "shop_four_weeks_applied", "budget_status_ready", "empty_four_weeks_ready"):
            marker = f"planning_shopping_{name}"
            with self.subTest(marker=marker), self.assertRaises(ValueError):
                read_events("\n".join(line for line in sequence if line.split()[0] != marker), scenario)

    def test_diary_requires_rejection_offset_fresh_consent_and_one_recorded_meal(self):
        scenario = NUTRITION_DIARY
        sequence = [f"{event} {i + 1}" for i, event in enumerate(scenario.events)]
        self.assertEqual(len(read_events("\n".join(sequence), scenario)), 32)
        self.assertEqual(scenario.scroll_starts, ("diary_offset_scroll_begin", "diary_day_scroll_begin"))
        for label in ("both_offsets_ready", "quality_ready", "first_consent_ready", "rejection_ready",
                      "offset_selected", "fresh_consent_required", "fresh_consent_ready",
                      "meal_recorded", "day_quality_ready", "coverage_ready"):
            marker = f"diary_{label}"
            with self.subTest(marker=marker), self.assertRaises(ValueError):
                read_events("\n".join(line for line in sequence if line.split()[0] != marker), scenario)

    def test_new_scenes_require_exact_receipt_and_checkpoint_observations(self):
        for scenario, gates in (
            (RECEIPT_REVIEW, ("receipt_source_alias_invalidated", "receipt_source_unassigned", "receipt_line_unchanged", "receipt_preview_ready", "receipt_line_updated",
                              "receipt_conflict_ready", "receipt_unassigned_ready", "receipt_total_unchanged")),
            (RECIPE_CHECKPOINT, ("recipe_empty_ready", "recipe_stopped", "recipe_empty_restored",
                                 "recipe_json_restored", "recipe_preview_ready", "recipe_form_restored",
                                 "recipe_stale_answers_ready", "recipe_consent_off")),
        ):
            sequence = [f"{event} {i + 1}" for i, event in enumerate(scenario.events)]
            self.assertEqual(len(read_events("\n".join(sequence), scenario)), 32 if scenario is RECEIPT_REVIEW else 26)
            for gate in gates:
                with self.subTest(scenario=scenario.name, gate=gate), self.assertRaises(ValueError):
                    read_events("\n".join(line for line in sequence if line.split()[0] != gate), scenario)

    def test_unresolved_budget_scene_requires_known_balance_and_explicit_uncertainty(self):
        scenario = SHOPPING_BUDGET_UNRESOLVED
        sequence = [f"{event} {i + 1}" for i, event in enumerate(scenario.events)]
        self.assertEqual(len(read_events("\n".join(sequence), scenario)), 24)
        for suffix in ("unknown_total_ready", "reconciled_ready", "known_price_ready",
                       "unknown_reason_ready", "preview_ready", "saved_total_restored"):
            gate = "budget_preview_" + suffix
            with self.subTest(gate=gate), self.assertRaises(ValueError):
                read_events("\n".join(line for line in sequence if line.split()[0] != gate), scenario)

    def test_all_scenes_pair_actions_and_observations_and_scroll_starts(self):
        for scenario in SCENARIOS.values():
            with self.subTest(scenario=scenario.name):
                self.assertEqual(len(scenario.events) % 2, 0)
                self.assertEqual(len(set(scenario.events)), len(scenario.events))
                for marker in scenario.scroll_starts:
                    self.assertIn(marker, scenario.events[::2])

    def test_video_only_then_synchronized_fixture(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            proof = dict(commit="synthetic", runId="host-fixture", runAttempt="1", captureId="fixture",
                         status="CAPTURED", api=35, testClass=CATALOG.test_class, testMethod=CATALOG.method,
                         animationScales={key: 1.0 for key in
                         ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")})
            (root / "capture.json").write_text(json.dumps(proof))
            movie = root / "screen.mp4"
            subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i",
                            "testsrc2=size=160x240:rate=20:duration=4", "-c:v", "libx264",
                            "-threads", "1", "-preset", "ultrafast", str(movie)], check=True)
            ticks = [1000000000 + i * 50000000 for i in range(80)]
            (root / "events-logcat.txt").write_text("\n".join(
                f"{event} {ticks[1 + i * 4]}" for i, event in enumerate(CATALOG.events)))
            result = {}
            analyze(root, result)
            self.assertEqual(result["status"], "RECORDED_WITHOUT_EVENT_ALIGNMENT")
            self.assertTrue((root / "contact-sheet.png").is_file())
            # Add a test-only payload with AOSP's byte layout. No part of this
            # fixture is ever uploaded as visual evidence of the Android app.
            with movie.open("ab") as output:
                output.write(MAGIC + struct.pack("<IqI80Q", 2, 0, 80, *ticks))
            analyze(root, result)
            self.assertEqual(result["status"], "RECORDED_AND_ALIGNED")
            self.assertEqual(result["frameCount"], 80)
            self.assertEqual(len(result["phases"]), 10)
            self.assertTrue((root / "frames/source-1.png").is_file())
            with self.assertRaisesRegex(ValueError, "requested Android scenario"):
                analyze(root, {}, BACKUP)
            proof.update(scenario="backup", testClass=BACKUP.test_class, testMethod=BACKUP.method)
            (root / "capture.json").write_text(json.dumps(proof))
            (root / "events-logcat.txt").write_text("\n".join(
                f"{event} {ticks[1 + i * 4] + (45000000 if event == BACKUP.events[-1] else 0)}"
                for i, event in enumerate(BACKUP.events)))
            result = {}
            analyze(root, result, BACKUP)
            self.assertEqual((result["scenario"], result["status"]), ("backup", "RECORDED_AND_ALIGNED"))
            self.assertEqual(len(result["phases"]), 8)
            with (root / "events.csv").open() as stream:
                last = list(csv.DictReader(stream))[-1]
            self.assertEqual(last["nearestFrame"], last["frameAfter"])
            self.assertEqual(last["stateFrame"], last["frameBefore"])
            log_path = root / "events-logcat.txt"
            lines = log_path.read_text().splitlines()
            lines[-1] = f"{BACKUP.events[-1]} {ticks[-1] + 1000000}"
            log_path.write_text("\n".join(lines))
            partial = {}
            analyze(root, partial, BACKUP)
            self.assertEqual(partial["status"], "RECORDED_INCOMPLETE_EVENT_RANGE")
            with (root / "events.csv").open() as stream:
                last = list(csv.DictReader(stream))[-1]
            self.assertEqual((last["alignment"], last["frameAfter"]), ("OUTSIDE_RECORDING", ""))

            proof.update(scenario="fitness", testClass=FITNESS.test_class, testMethod=FITNESS.method)
            (root / "capture.json").write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError, "instrumentation checkpoints"):
                analyze(root, {}, FITNESS)  # The backup marker stream must not be attributable to fitness.
            log_path.write_text("\n".join(f"{event} {ticks[1 + i * 4]}" for i, event in enumerate(FITNESS.events)))
            fitness = {}
            analyze(root, fitness, FITNESS)
            self.assertEqual((fitness["scenario"], fitness["status"]), ("fitness", "RECORDED_AND_ALIGNED"))
            phases = fitness["phases"]
            self.assertEqual(len(phases), 7)
            scroll = next(phase for phase in phases if phase["from"] == "fitness_scroll_begin")
            self.assertEqual(scroll["to"], "fitness_overlap_ready")
            self.assertGreaterEqual(scroll["changedFrames"], 2)
            with self.assertRaisesRegex(ValueError, "requested Android scenario"):
                analyze(root, {}, CATALOG)

            ime = CATALOG_IME_SCROLL
            proof.update(scenario=ime.name, testClass=ime.test_class, testMethod=ime.method)
            (root / "capture.json").write_text(json.dumps(proof))
            # Ordinary catalog navigation cannot satisfy the extra open-keyboard scroll.
            with self.assertRaises(ValueError):
                read_events("\n".join(f"{event} {i + 1}" for i, event in enumerate(CATALOG.events)), ime)
            event_ticks = [ticks[1 + i * 4] for i in range(len(ime.events))]

            def ime_log():
                return "\n".join(f"{event} {when}" for event, when in zip(ime.events, event_ticks))

            with self.assertRaises(ValueError):
                read_events(ime_log().rsplit("\n", 1)[0], ime)
            log_path.write_text(ime_log())
            result = {}
            analyze(root, result, ime)
            self.assertEqual(result["status"], "RECORDED_AND_ALIGNED")
            self.assertEqual(len(result["phases"]), 7)
            for start in ime.scroll_starts:
                phase = next(p for p in result["phases"] if p["from"] == start)
                self.assertGreaterEqual(phase["changedFrames"], 2)
                i = ime.events.index(start)
                original = event_ticks[i + 1]
                event_ticks[i + 1] = event_ticks[i] + 1
                log_path.write_text(ime_log())
                with self.assertRaisesRegex(ValueError, f"Insufficient recorded motion for {start}"):
                    analyze(root, {}, ime)
                event_ticks[i + 1] = original

            # Runner failure can leave either an early prefix or every marker.
            # Both remain diagnostic even with the verified video clock.
            for count in (5, len(ime.events)):
                with self.subTest(failed_capture_markers=count):
                    failed = root / str(count)
                    failed.mkdir()
                    (failed / "screen.mp4").hardlink_to(movie)
                    (failed / "capture.json").write_text(json.dumps({**proof, "status": "NOT_EVIDENCED"}))
                    observed = ime_log().splitlines()[:count]
                    observed[-1] = f"{ime.events[count - 1]} {ticks[-1] + 1}"
                    (failed / "events-logcat.txt").write_text("\n".join(observed))
                    result = {"status": "NOT_EVIDENCED"}
                    with self.assertRaisesRegex(ValueError, "Visual instrumentation"):
                        analyze(failed, result, ime)
                    self.assertEqual(result["status"], "NOT_EVIDENCED")
                    self.assertEqual(result["diagnosticEventCount"], count)
                    with (failed / result["diagnosticEventBounds"]).open() as stream:
                        bounds = list(csv.DictReader(stream))
                    self.assertEqual([row["event"] for row in bounds], list(ime.events[:count]))
                    self.assertEqual((bounds[0]["alignment"], bounds[0]["frameBefore"], bounds[0]["frameAfter"]),
                                     ("BRACKETED", "1", "1"))
                    self.assertEqual((bounds[-1]["alignment"], bounds[-1]["frameAfter"]), ("OUTSIDE_RECORDING", ""))
                    self.assertFalse((failed / "events.csv").exists())
                    self.assertNotIn("phases", result)


if __name__ == "__main__":
    unittest.main()
