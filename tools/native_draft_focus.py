"""Fail-safe opt-in selection for draft API35 instrumented development runs."""
import json
import os
import re
from pathlib import Path

PACKAGE = "de.ernaehrung.demo."
# Exact original method identities, not arbitrary PR-body commands.
FOCUSES = {
    "recipe-library": ("RecipeLibraryOnDeviceTest#actualLibrarySearchAndFiltersPreserveVersionsAndOnlyPrepareAnUnconfirmedProductionAcrossRestart",),
    "body-history": (
        "BodyRawHistoryOnDeviceTest#overlappingRawPointsFromSevenGroupsCanBeReadSeparatelyAfterCorrection",
        "BodyRawHistoryOnDeviceTest#earlierMediansShowTheirOwnWindowSampleAndRangeWithoutBridgingSourcesOrMissingDays",
    ),
    "training": (
        "ManualWorkoutOnDeviceTest#offlineActualManualTrainingCorrectionRecreationAndPrivacyPurgePreserveBodyFoodAndImportedWorkout",
        "WorkoutExerciseHistoryOnDeviceTest#selectedExerciseKeepsOriginalSetsFromCurrentSessionsAndLegacyRecordsSeparate",
    ),
    "receipt-correction": (
        "RecognitionOnDeviceTest#correctingAManuallySelectedReceiptLineKeepsTheOtherAliasAndThePaidAmountAfterRoomReopen",
    ),
    "recipe-ai": (
        "DirectRecipeAiOnDeviceTest#syntheticCloudTransportThroughActualRecipeUiRejectsLateResponseAndRequiresFreshConsentBeforePinnedImport",
        "RecipeAiLifecycleOnDeviceTest#offlineSharedAiReplyThroughRealDeviceApprovalProductionAndSeparateEatingPersistsWithoutDuplicateBookings",
    ),
    "credential": ("RecipeDeviceCredentialUiTest#offlineAllergenProposalThroughRealCredentialFoodStoreCookingAndSeparateEatingUi",),
}
MARKER = re.compile(r"^<!-- eg-focus:([a-z-]+) -->$", re.MULTILINE)
IDENTITY = re.compile(r"[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)+(?:#[A-Za-z_$][\w$]*)?", re.ASCII)


def choose(event_name, event, manual_class="", manual_backup=False):
    """Return mode, exact selection, non-draft-PR candidate eligibility."""
    if event_name == "workflow_dispatch":
        if manual_class and not all(IDENTITY.fullmatch(item) for item in manual_class.split(",")):
            raise ValueError("Invalid manual class/method selection")
        return ("manual-backup" if manual_backup else "manual-focus" if manual_class else "full",
                manual_class, False)
    if event_name != "pull_request":
        return "full", "", False
    pr = event.get("pull_request", {})
    draft = pr.get("draft")
    body = pr.get("body") or ""
    if not isinstance(body, str):
        raise ValueError("Invalid PR body")
    # Freeze this choice from the triggering event. Backup and every ready PR
    # keep the complete existing lane, even when a draft marker remains.
    if draft is True and "[backup-reinstall]" not in body.casefold():
        markers = MARKER.findall(body)
        if body.casefold().count("eg-focus:") == 1 and len(markers) == 1 and markers[0] in FOCUSES:
            return "draft-focus", ",".join(PACKAGE + case for case in FOCUSES[markers[0]]), False
    return "full", "", draft is False and event.get("action") in {
        "opened", "synchronize", "reopened", "ready_for_review"
    }


def main():
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text())
    mode, selected, candidate = choose(
        os.environ["GITHUB_EVENT_NAME"], event,
        os.environ.get("EG_MANUAL_TEST_CLASS", ""),
        os.environ.get("EG_MANUAL_BACKUP", "") == "true",
    )
    with Path(os.environ["GITHUB_OUTPUT"]).open("a") as out:
        out.write(f"mode={mode}\ntest_class={selected}\ncandidate={str(candidate).lower()}\n")
    print(f"Native API35 selection: {mode}; full-release candidate={candidate}; "
          f"explicit selectors={len(selected.split(',')) if selected else 0}")


if __name__ == "__main__":
    main()
