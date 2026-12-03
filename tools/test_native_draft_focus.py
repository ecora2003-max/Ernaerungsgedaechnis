import unittest
from native_draft_focus import FOCUSES, PACKAGE, choose


class NativeDraftFocusTest(unittest.TestCase):
    def pr(self, draft, body, action="synchronize"):
        return choose("pull_request", {"action": action, "pull_request": {"draft": draft, "body": body}})

    def test_exact_known_draft_marker_limits_original_cases(self):
        for focus, cases in FOCUSES.items():
            with self.subTest(focus=focus):
                self.assertEqual(self.pr(True, f"Details\n<!-- eg-focus:{focus} -->\n"),
                                 ("draft-focus", ",".join(PACKAGE + case for case in cases), False))

    def test_default_unknown_duplicate_and_injected_markers_are_full(self):
        for body in (None, "", "<!-- eg-focus:unknown -->", "<!-- eg-focus:training -->\n<!-- eg-focus:training -->",
                     "<!-- eg-focus:training -->\nEG-FOCUS:unknown", "<!-- eg-focus:training; echo bad -->",
                     "text <!-- eg-focus:training -->"):
            self.assertEqual(self.pr(True, body), ("full", "", False))

    def test_ready_event_always_restores_full(self):
        for action in ("opened", "synchronize", "reopened", "ready_for_review"):
            self.assertEqual(self.pr(False, "<!-- eg-focus:training -->", action), ("full", "", True))

    def test_converted_to_draft_cannot_be_candidate(self):
        self.assertEqual(self.pr(True, "<!-- eg-focus:training -->", "converted_to_draft")[0], "draft-focus")
        self.assertEqual(self.pr(False, "", "converted_to_draft"), ("full", "", False))

    def test_backup_stays_full_even_in_draft(self):
        self.assertEqual(self.pr(True, "<!-- eg-focus:training -->\n[BACKUP-REINSTALL]"), ("full", "", False))

    def test_missing_draft_flag_and_unknown_event_fail_closed_for_candidate(self):
        self.assertEqual(self.pr(None, "<!-- eg-focus:training -->"), ("full", "", False))
        self.assertEqual(choose("push", {}), ("full", "", False))

    def test_explicit_manual_mode_retains_selection_without_candidate(self):
        case = PACKAGE + FOCUSES["recipe-library"][0]
        self.assertEqual(choose("workflow_dispatch", {}, case), ("manual-focus", case, False))
        self.assertEqual(choose("workflow_dispatch", {}, "", True), ("manual-backup", "", False))
        self.assertEqual(choose("workflow_dispatch", {}), ("full", "", False))
        with self.assertRaises(ValueError):
            choose("workflow_dispatch", {}, case + "\nmode=full")


if __name__ == "__main__":
    unittest.main()
