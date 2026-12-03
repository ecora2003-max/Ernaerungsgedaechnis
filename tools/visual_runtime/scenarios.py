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
body_approval_check_begin body_approval_reset
body_water_new_begin body_water_options_ready body_water_tap body_water_percent_ready""".split()),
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
BODY_RAW_SOURCE = Scenario(
    "body-raw-source", "de.ernaehrung.demo.VisualBodyRawSourceOnDeviceTest",
    "selectOneMeasurementGroupAndRestoreBothOriginals",
    tuple("body_raw_group_" + suffix for suffix in (
        "launch_begin home_ready more_begin menu_ready open_begin all_ready select_begin filtered_chart_ready "
        "original_scroll_begin filtered_original_ready reset_begin reset_chart_ready "
        "reset_originals_begin reset_originals_ready"
    ).split()),
    (),
)
PLANNING_SHOPPING = Scenario(
    "planning-shopping", "de.ernaehrung.demo.VisualPlanningShoppingOnDeviceTest",
    "inspectRollingPlanningHandoffAndBudgetStatus",
    tuple("""planning_shopping_launch_begin planning_shopping_home_ready
planning_shopping_plan_tap planning_shopping_plan_ready
planning_shopping_select_five_weeks_begin planning_shopping_plan_five_weeks_selected
planning_shopping_plan_apply planning_shopping_plan_five_weeks_applied
planning_shopping_handoff_tap planning_shopping_shop_five_weeks_selected
planning_shopping_shop_five_weeks_scope_begin planning_shopping_shop_five_weeks_applied
planning_shopping_need_scroll_begin planning_shopping_need_five_weeks_ready
planning_shopping_selector_scroll_begin planning_shopping_selector_restored
planning_shopping_select_four_weeks_begin planning_shopping_shop_four_weeks_selected
planning_shopping_budget_open planning_shopping_budget_picker_ready
planning_shopping_budget_choose planning_shopping_budget_chosen
planning_shopping_shop_apply planning_shopping_shop_four_weeks_applied
planning_shopping_budget_scroll_begin planning_shopping_budget_status_ready
planning_shopping_empty_scroll_begin planning_shopping_empty_four_weeks_ready""".split()),
    ("planning_shopping_need_scroll_begin", "planning_shopping_selector_scroll_begin"),
)
RECEIPT_REVIEW = Scenario(
    "receipt-review", "de.ernaehrung.demo.VisualReceiptReviewOnDeviceTest",
    "reviewCountedPricesAndConflictingMerchantAliasesWithoutBooking",
    tuple("""receipt_launch_begin receipt_home_ready receipt_scan_tap receipt_scan_ready
receipt_mode_tap receipt_draft_ready receipt_review_tap receipt_review_ready
receipt_first_tap receipt_unique_status receipt_choice_inspect_begin receipt_unique_ready
receipt_unit_focus receipt_ime_ready receipt_edit_begin receipt_line_unchanged
receipt_preview_inspect_begin receipt_preview_ready receipt_apply_tap receipt_line_updated
receipt_source_focus receipt_source_ime_ready receipt_source_edit_begin receipt_source_alias_invalidated
receipt_source_choice_inspect_begin receipt_source_unassigned
receipt_second_tap receipt_conflict_ready receipt_conflict_choice_begin receipt_unassigned_ready
receipt_total_scroll_begin receipt_total_unchanged""".split()),
    ("receipt_total_scroll_begin",),
)
RECIPE_CHECKPOINT = Scenario(
    "recipe-checkpoint", "de.ernaehrung.demo.VisualRecipeCheckpointOnDeviceTest",
    "restoreUnconfirmedDraftAndRejectReplacedIngredient",
    tuple("""recipe_launch_begin recipe_home_ready recipe_menu_tap recipe_menu_ready
recipe_kitchen_tap recipe_kitchen_ready recipe_panel_tap recipe_panel_ready
recipe_json_scroll_begin recipe_empty_ready recipe_stop_begin recipe_stopped
recipe_resume_begin recipe_empty_restored recipe_json_tap recipe_json_restored
recipe_inspect_tap recipe_preview_ready recipe_form_tap recipe_form_restored
recipe_stale_scroll_begin recipe_stale_answers_ready recipe_review_scroll_begin recipe_consent_off
recipe_back recipe_return_ready""".split()),
    ("recipe_json_scroll_begin", "recipe_stale_scroll_begin"),
)
NUTRITION_DIARY = Scenario(
    "nutrition-diary", "de.ernaehrung.demo.VisualNutritionDiaryOnDeviceTest",
    "resolveAmbiguousBerlinMealTimeAndShowRecordedQuality",
    tuple("""diary_launch_begin diary_home_ready diary_menu_tap diary_menu_ready
diary_open diary_page_ready diary_date_edit diary_day_ready diary_editor_open diary_product_ready
diary_meal_edit diary_both_offsets_ready diary_quality_tap diary_quality_ready
diary_first_consent_tap diary_first_consent_ready diary_ambiguous_book_tap diary_rejection_ready
diary_offset_scroll_begin diary_offsets_restored diary_offset_tap diary_offset_selected
diary_consent_inspect diary_fresh_consent_required diary_fresh_consent_tap diary_fresh_consent_ready
diary_book_tap diary_meal_recorded diary_day_scroll_begin diary_day_quality_ready
diary_coverage_inspect diary_coverage_ready""".split()),
    ("diary_offset_scroll_begin", "diary_day_scroll_begin"),
)
SHOPPING_BUDGET_UNRESOLVED = Scenario(
    "shopping-budget-unresolved", "de.ernaehrung.demo.VisualShoppingBudgetUnresolvedOnDeviceTest",
    "inspectReconciledBudgetWithAnUnresolvedPreparedPortion",
    tuple("budget_preview_" + suffix for suffix in """launch_begin home_ready menu_tap menu_ready
shopping_tap shopping_ready picker_open picker_ready budget_choose scope_ready
total_inspect unknown_total_ready balance_inspect reconciled_ready compare_scroll_begin known_price_ready
reason_inspect unknown_reason_ready candidate_inspect candidate_ready choice_tap preview_ready
summary_scroll_begin saved_total_restored""".split()),
    ("budget_preview_compare_scroll_begin", "budget_preview_summary_scroll_begin"),
)
DATA_QUALITY_HANDOFF = Scenario(
    "data-quality-handoff", "de.ernaehrung.demo.VisualDataQualityHandoffOnDeviceTest",
    "followCurrentProductIssueAndHistoricalDayWithoutSavingTheDraft",
    tuple("""quality_launch_begin quality_home_ready quality_menu_tap quality_menu_ready quality_menu_scroll_begin
quality_entry_ready quality_open quality_product_count_ready quality_issue_inspect
quality_product_issue_ready quality_catalog_tap quality_catalog_filtered quality_version_inspect
quality_current_version_ready quality_editor_inspect quality_editor_restored quality_editor_tap
quality_picker_ready quality_product_choose quality_product_selected quality_draft_focus quality_ime_ready
quality_draft_edit quality_draft_ready quality_discard_back quality_issue_restored quality_days_tap
quality_day_issue_ready quality_day_open quality_day_ready quality_coverage_inspect
quality_historical_values_ready quality_return_back quality_day_issue_restored
quality_quantity_tap quality_recipe_issue_ready quality_ingredient_tap quality_ingredient_ready
quality_amount_focus quality_amount_ime_ready quality_amount_edit quality_quantity_draft_ready
quality_ingredient_back quality_ingredient_issue_restored""".split()),
    ("quality_menu_scroll_begin",),
)
RECIPE_PIECE_REVIEW = Scenario(
    "recipe-piece-review", "de.ernaehrung.demo.VisualRecipePieceReviewOnDeviceTest",
    "reviewWeighedPieceThroughKitchenWithoutConsent",
    tuple("piece_" + suffix for suffix in """launch_begin home_ready menu_tap menu_ready
kitchen_tap kitchen_ready panel_tap panel_ready json_scroll_begin json_control_ready
load_tap json_ready inspect_tap draft_ready version_tap version_options
current_tap current_ready basis_tap basis_ready state_tap weight_empty
manual_tap review_enabled missing_tap gap_visible weight_return_begin weight_ready
weight_focus ime_ready weight_type weight_entered ime_close ime_closed
recheck_tap review_ready preview_tap amount_visible basis_inspect conversion_visible
consent_inspect consent_off""".split()),
    ("piece_json_scroll_begin",),
)
TIMED_FEFO_MEAL = Scenario(
    "timed-fefo-meal", "de.ernaehrung.demo.VisualTimedFefoMealOnDeviceTest",
    "reviewTimedFefoAndBookOnlyAfterFreshConsent",
    tuple("fefo_" + suffix for suffix in """launch_begin home_ready menu_tap menu_ready
nutrition_tap nutrition_ready day_edit day_ready editor_open product_ready
amount_edit date_proposal_ready approve_tap date_approved time_scroll_begin time_options_ready
time_edit historical_ready invalid_edit invalid_ready repair_edit fresh_approval_ready
confirm_tap confirmed book_tap booked""".split()),
    ("fefo_time_scroll_begin",),
)
HOME_TASKS = Scenario(
    "home-tasks", "de.ernaehrung.demo.VisualWorkspaceHomeTasksOnDeviceTest",
    "openAppliedPlanningAndSelectTheCorrectPendingReceiptWithoutBooking",
    tuple("home_tasks_" + suffix for suffix in (
        "launch_begin home_ready details_tap counts_ready "
        "plan_tap plan_ready plan_back home_restored receipts_tap chooser_ready "
        "list_scroll_begin options_ready second_tap review_ready raw_tap original_ready scan_back unchanged_home"
    ).split()),
    ("home_tasks_list_scroll_begin",),
)
BARCODE_HISTORY = Scenario(
    "barcode-history", "de.ernaehrung.demo.VisualBarcodeHistoryOnDeviceTest",
    "openHistoricalAliasAndInspectCurrentWithoutCopyingTheScannedCode",
    tuple("barcode_history_" + suffix for suffix in (
        "launch_begin home_ready scan_tap scan_ready input_tap ime_visible code_input_begin code_ready "
        "ime_hide ime_hidden lookup_tap match_ready historical_tap historical_ready old_pack_begin old_pack_ready "
        "old_source_begin old_source_ready read_only_begin read_only_ready details_tap nutrient_ready details_scroll_begin switch_ready "
        "current_tap current_ready blank_barcode_begin blank_barcode_ready current_pack_begin current_pack_ready unconfirmed_begin unconfirmed_ready back_begin unchanged_home"
    ).split()),
    ("barcode_history_details_scroll_begin",),
)
UNIDENTIFIED_MEAL = Scenario(
    "unidentified-meal", "de.ernaehrung.demo.VisualUnidentifiedMealOnDeviceTest",
    "recordUnidentifiedMealsWithUnknownAmountAndMeasuredVolume",
    tuple("neutral_" + suffix for suffix in (
        "launch_begin home_ready more_tap menu_ready nutrition_tap empty_day_ready editor_open unidentified_ready "
        "description_edit unknown_draft_ready unconfirmed_book rejection_ready first_consent first_consent_ready "
        "first_book unknown_meal_ready new_operation second_draft_ready volume_edit unit_required_ready "
        "unit_tap volume_approved unit_correct fresh_consent_ready second_consent second_consent_ready "
        "second_book measured_meal_ready back_tap menu_restored reopen_tap reopened_day_ready "
        "meal_inspect measured_value_ready gaps_scroll_begin gap_fold_ready gaps_tap coverage_ready"
    ).split()),
    ("neutral_gaps_scroll_begin",),
)
RECIPE_PAGINATION = Scenario(
    "recipe-pagination", "de.ernaehrung.demo.VisualRecipePaginationOnDeviceTest",
    "openTheLastRecipeFromTheFirstPage",
    tuple("recipe_paging_" + suffix for suffix in (
        "launch home more_tap more_ready open ready "
        "count_seek count_ready library_seek library_button library_tap library_row"
    ).split()),
    ("recipe_paging_library_seek",),
)
SCENARIOS = {scenario.name: scenario for scenario in (
    CATALOG, BACKUP, FITNESS, CATALOG_IME_SCROLL, BODY_CORRECTION, BODY_RAW_SOURCE, WORKOUT_HISTORY,
    PLANNING_SHOPPING, RECEIPT_REVIEW, RECIPE_CHECKPOINT, RECIPE_PAGINATION, NUTRITION_DIARY, SHOPPING_BUDGET_UNRESOLVED, DATA_QUALITY_HANDOFF, RECIPE_PIECE_REVIEW, TIMED_FEFO_MEAL, HOME_TASKS, BARCODE_HISTORY, UNIDENTIFIED_MEAL,
)}
