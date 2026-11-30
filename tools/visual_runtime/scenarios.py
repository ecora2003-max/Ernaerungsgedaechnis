"""Allowlisted visual suites, exact Android entry points and expected UI checkpoints."""
from dataclasses import dataclass


@dataclass(frozen=True)
class Scenario:
    name: str
    test_class: str
    method: str
    events: tuple[str, ...]
    scroll_starts: tuple[str, ...]


CATALOG = Scenario(
    "catalog", "de.ernaehrung.demo.VisualRuntimeOnDeviceTest", "catalogSearchThroughMoreAndBack",
    tuple("""launch_begin home_ready more_tap more_ready scroll_down_begin scroll_down_ready
scroll_up_begin scroll_up_ready catalog_tap catalog_ready focus_tap ime_ready query_begin query_ready
ime_back empty_result_ready app_back more_restored system_back home_restored""".split()),
    ("scroll_down_begin", "scroll_up_begin"),
)
BACKUP = Scenario(
    "backup", "de.ernaehrung.demo.VisualBackupPreviewOnDeviceTest", "previewOneSyntheticProductAndLeaveWithoutRestoring",
    tuple("""backup_launch_begin backup_home_ready backup_menu_tap backup_menu_ready
backup_scroll_begin backup_entry_ready backup_open backup_open_ready backup_picker_tap backup_picker_ready
backup_file_tap backup_file_ready backup_preview_tap backup_preview_ready backup_back backup_return_ready""".split()),
    ("backup_scroll_begin",),
)
FITNESS = Scenario(
    "fitness", "de.ernaehrung.demo.VisualFitnessCoverageOnDeviceTest", "inspectSyntheticActivityCoverageAndOverlap",
    tuple("""fitness_launch_begin fitness_home_ready fitness_menu_tap fitness_menu_ready
fitness_entry_tap fitness_entry_ready fitness_coverage_tap fitness_coverage_ready fitness_details_tap fitness_details_ready
fitness_scroll_begin fitness_overlap_ready fitness_back fitness_return_ready""".split()),
    ("fitness_scroll_begin",),
)
CATALOG_IME_SCROLL = Scenario(
    "catalog-ime-scroll", "de.ernaehrung.demo.VisualCatalogImeScrollOnDeviceTest",
    "revealCatalogResultWithTheKeyboardOpenAndReturnToTheQuery",
    tuple("""catalog_ime_launch_begin catalog_ime_home_ready catalog_ime_menu_tap catalog_ime_menu_ready
catalog_ime_open catalog_ime_catalog_ready catalog_ime_focus catalog_ime_query_ready
catalog_ime_scroll_down_begin catalog_ime_result_ready catalog_ime_scroll_up_begin catalog_ime_field_restored
catalog_ime_back catalog_ime_closed""".split()),
    ("catalog_ime_scroll_down_begin", "catalog_ime_scroll_up_begin"),
)
BODY_CORRECTION = Scenario(
    "body-correction", "de.ernaehrung.demo.VisualBodyCorrectionOnDeviceTest",
    "interruptConfirmedBodyCorrectionAndReselectTheOriginal",
    tuple("""body_launch_begin body_home_ready body_menu_tap body_menu_ready body_open_begin body_open_ready
body_history_scroll_begin body_history_ready body_correction_tap body_original_ready body_edit_begin body_confirmed_ready
body_recreate_begin body_interrupted_ready body_reselect_begin body_original_restored
body_approval_check_begin body_approval_reset""".split()),
    ("body_history_scroll_begin",),
)
WORKOUT_HISTORY = Scenario(
    "workout-history", "de.ernaehrung.demo.VisualWorkoutHistoryOnDeviceTest",
    "inspectCorrectedSetsAcrossExerciseSelections",
    tuple("""workout_history_launch_begin workout_history_home_ready workout_history_menu_tap workout_history_menu_ready
workout_history_journal_tap workout_history_journal_ready workout_history_fold_tap workout_history_fold_ready
workout_history_picker_tap workout_history_picker_ready workout_history_strength_tap workout_history_strength_ready
workout_history_scroll_begin workout_history_older_ready workout_history_scroll_up_begin workout_history_selector_ready
workout_history_filter_tap workout_history_filter_ready workout_history_rowing_tap workout_history_rowing_ready
workout_history_sport_fold_tap workout_history_sport_fold_ready workout_history_sport_picker_tap workout_history_sport_picker_ready
workout_history_sport_strength_tap workout_history_sport_strength_ready workout_history_sport_filter_tap workout_history_sport_filter_ready
workout_history_sport_rowing_tap workout_history_sport_rowing_ready workout_history_back workout_history_return_ready""".split()),
    ("workout_history_scroll_begin", "workout_history_scroll_up_begin"),
)
SCENARIOS = {scenario.name: scenario for scenario in (CATALOG, BACKUP, FITNESS, CATALOG_IME_SCROLL, BODY_CORRECTION, WORKOUT_HISTORY)}
