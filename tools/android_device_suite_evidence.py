"""Record original Android instrumentation results and the APKs used by this run."""
import hashlib
import json
import os
import subprocess
import sys
from pathlib import Path
from xml.etree import ElementTree as ET


def sha256(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def read_cases(report_dir, started):
    reports = []
    cases = {}
    for path in sorted(report_dir.rglob("TEST-*.xml")):
        if path.stat().st_mtime_ns < started.stat().st_mtime_ns:
            continue
        suite = ET.parse(path).getroot()
        nodes = suite.findall("testcase")
        if suite.tag != "testsuite" or int(suite.attrib["tests"]) != len(nodes):
            raise ValueError(f"Invalid original test count in {path.name}")
        outcomes = {"failure": 0, "error": 0, "skipped": 0}
        for node in nodes:
            name = node.attrib["classname"] + "#" + node.attrib["name"]
            if name in cases:
                raise ValueError(f"Duplicate result for {name}")
            outcome = next((key for key in outcomes if node.find(key) is not None), "passed")
            if outcome != "passed":
                outcomes[outcome] += 1
            cases[name] = outcome
        for outcome, field in (("failure", "failures"), ("error", "errors"), ("skipped", "skipped")):
            if outcomes[outcome] != int(suite.attrib[field]):
                raise ValueError(f"Invalid {field} count in {path.name}")
        reports.append({"file": str(path.relative_to(report_dir)), "sha256": sha256(path)})
    return reports, cases


# Mandatory acceptance regressions must be present even when a partial
# report still exceeds the historical suite-size lower bound.
MIN_DEFAULT_API35_CASES = 73
REQUIRED_API35_CASES = {
    "de.ernaehrung.demo.RecognitionOnDeviceTest#bundledMlKitSeparatesPrintedCountPriceAndTotalOnOneMerchandiseLine",
    "de.ernaehrung.demo.BodyMeasurementOnDeviceTest#waterPercentPresetPreservesOtherDraftsAndSavesOnlyExplicitOriginals",
    "de.ernaehrung.demo.RecipeOnDeviceEndToEndTest#explicitCheckpointReadsRespectActivityStopAndCurrentProductVersions",
    "de.ernaehrung.demo.MultiBatchProductionOnDeviceTest#plannedYieldRemainsSeparateFromActualProductionAndConfirmedContainerCapacity",
    "de.ernaehrung.demo.ActualEventApprovalOnDeviceTest#packReceiptsRequireTheReviewedSizeOfTheSelectedVersion",
    "de.ernaehrung.demo.BodyMeasurementOnDeviceTest#measurementProtocolFollowsTheSelectedMetricAndMethodInTheManualForm",
    "de.ernaehrung.demo.ActualEventApprovalOnDeviceTest#metricReceiptsUseTheReviewedUnitAndAreBookedOnlyOnce",
    "de.ernaehrung.demo.LiveOffersOnDeviceTest#priceComparisonExplainsEqualDisplayedCentsOnlyForDifferentExactRates",
    "de.ernaehrung.demo.WorkoutExerciseHistoryOnDeviceTest#selectedExerciseKeepsOriginalSetsFromCurrentSessionsAndLegacyRecordsSeparate",
    "de.ernaehrung.demo.WorkoutEnduranceHistoryOnDeviceTest#selectedSportKeepsCurrentOriginalDurationAndDistanceSeparateFromLegacyAndImport",
    "de.ernaehrung.demo.BodyRawHistoryOnDeviceTest#overlappingRawPointsFromSevenGroupsCanBeReadSeparatelyAfterCorrection",
    "de.ernaehrung.demo.BodyRawHistoryOnDeviceTest#earlierMediansShowTheirOwnWindowSampleAndRangeWithoutBridgingSourcesOrMissingDays",
}


def main():
    result, actual_sdk, serial, start_marker = sys.argv[1:]
    output = Path("app/build/outputs")
    selection = os.environ.get("EG_ANDROID_TEST_CLASS", "")
    proof = {
        "format": "android-instrumentation-v1",
        "sourceCommit": subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip(),
        "runId": os.environ.get("GITHUB_RUN_ID"),
        "runAttempt": os.environ.get("GITHUB_RUN_ATTEMPT"),
        "actualSdk": int(actual_sdk),
        "serial": serial,
        "testSelection": selection or "default",
        "gradleExit": int(result),
        "status": "NO_TEST_RESULTS",
    }
    try:
        proof["subjectApkSha256"] = sha256(output / "apk/debug/app-debug.apk")
        proof["testApkSha256"] = sha256(output / "apk/androidTest/debug/app-debug-androidTest.apk")
        reports, cases = read_cases(output / "androidTest-results/connected", Path(start_marker))
        proof["junitReports"] = reports
        proof["caseOutcomes"] = cases
        if cases:
            # A partial XML can be internally consistent after a filter.
            if actual_sdk == "35" and not selection:
                missing = REQUIRED_API35_CASES - cases.keys()
                if len(cases) < MIN_DEFAULT_API35_CASES or missing:
                    raise ValueError(f"Incomplete default API 35 suite: {len(cases)} original cases; expected at least {MIN_DEFAULT_API35_CASES}; missing mandatory cases: {sorted(missing)}")
            classes = {name.split("#", 1)[0] for name in cases}
            requested = set(selection.split(",")) if selection else set()
            covered = classes | cases.keys()
            unexpected = [name for name in cases if name not in requested and name.split("#", 1)[0] not in requested]
            if requested and (requested - covered or unexpected):
                raise ValueError("Original results do not match selected classes/methods")
            passed = all(outcome == "passed" for outcome in cases.values())
            proof["status"] = "PASS" if result == "0" and passed else "FAILED"
    except (ET.ParseError, KeyError, OSError, ValueError) as error:
        proof.update(status="INVALID_EVIDENCE", problem=str(error))
    destination = output / "device-diagnostics/instrumentation-suite.json"
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(json.dumps(proof, indent=2) + "\n", encoding="utf-8")
    print(f"Android API {actual_sdk}: {proof['status']} ({len(proof.get('caseOutcomes', {}))} original cases)")
    return 0 if proof["status"] == "PASS" else 1


if __name__ == "__main__":
    sys.exit(main())
