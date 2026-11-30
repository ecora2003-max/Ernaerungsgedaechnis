"""Record original Android instrumentation results and the APKs used by this run."""
import hashlib
import json
import os
import re
import subprocess
import sys
from pathlib import Path
from xml.etree import ElementTree as ET

from run_android_backup_reinstall import APP, TEST, device_hash, packages


SUITE_APKS = {APP: ("subjectApkSha256", "apk/debug/app-debug.apk"),
             TEST: ("testApkSha256", "apk/androidTest/debug/app-debug-androidTest.apk")}
DEVICE_ERRORS = (OSError, RuntimeError, ValueError, subprocess.SubprocessError)


class SuiteDevice:
    def __init__(self, serial, sdk, expected=None):
        lines = subprocess.check_output(["adb", "devices", "-l"], text=True, timeout=6).strip().splitlines()
        rows = [line.strip() for line in lines[1:] if line.strip()]
        if not re.fullmatch(r"emulator-[0-9]+", serial) or sdk not in ("26", "35") or len(rows) != 1:
            raise ValueError("Expected the selected disposable API 26/35 emulator only")
        device = re.fullmatch(re.escape(serial) + r"\s+device\s+.*\btransport_id:([1-9][0-9]*)", rows[0])
        if not device:
            raise ValueError("Missing emulator transport identity")
        self.transport = device[1]
        self.identity = {"serial": serial, "sdk": sdk, "transportId": self.transport}
        if expected is not None and self.identity != expected:
            raise ValueError("Selected emulator changed after suite preflight")
        if (self.command("shell", "getprop", "ro.kernel.qemu", timeout=5) != "1"
                or self.command("shell", "getprop", "ro.build.version.sdk", timeout=5) != sdk):
            raise ValueError("Expected the selected disposable API 26/35 emulator")

    def command(self, *args, timeout=20):
        # -t cannot silently redirect cleanup to a replacement device that acquired
        # the same emulator serial after a disconnect.
        return subprocess.check_output(["adb", "-t", self.transport, *args], text=True, timeout=timeout).strip()


def begin(adb, marker):
    inventory = packages(adb)
    if "android" not in inventory or inventory.intersection(SUITE_APKS):
        raise ValueError("Expected both suite APKs absent, including retained data")
    marker.write_text(json.dumps(adb.identity))


def inspect_suite_apks(adb, proof):
    observed = proof["installedApks"] = {}
    for package, (field, relative) in SUITE_APKS.items():
        entry = observed[package] = {"status": "UNAVAILABLE", "buildPath": relative}
        try:
            path = adb.command("shell", "pm", "path", package, timeout=6)
            if not re.fullmatch(r"package:/data/app/[A-Za-z0-9_./+=~-]+/base\.apk", path):
                raise ValueError("Expected exactly one installed base APK")
            entry["installedPath"] = path.removeprefix("package:")
            entry["installedSha256"] = device_hash(adb, entry["installedPath"])
            if field in proof:
                entry["status"] = "MATCHED" if entry["installedSha256"] == proof[field] else "MISMATCH"
        except DEVICE_ERRORS as error:
            entry["problem"] = str(error)
    return all(entry["status"] == "MATCHED" for entry in observed.values())


def restore_fresh_emulator(adb):
    # Restore AGP's usual post-suite removal only for the two fresh, verified test installs.
    # Their suite data must not enter the subsequent process-restart installation.
    for package in (TEST, APP):
        if adb.command("uninstall", package, timeout=20) != "Success":
            raise ValueError("Could not remove verified suite package " + package)
    remaining = packages(adb)
    if "android" not in remaining or remaining.intersection(SUITE_APKS):
        raise ValueError("Verified suite packages or retained data still present")


def restart_apks(phase, source, suite_hash, proof_id):
    output = Path("app/build/outputs")
    directory = output / "device-diagnostics"
    original = directory / "instrumentation-suite.json"
    raw = original.read_bytes()
    suite = json.loads(raw)
    if (phase not in ("prepare", "before-seed", "after-read") or hashlib.sha256(raw).hexdigest() != suite_hash
            or suite.get("format") != "android-instrumentation-v1" or suite.get("status") != "PASS"
            or suite.get("gradleExit") != 0 or suite.get("sourceCommit") != source
            or not re.fullmatch(r"[0-9a-f]{40}", source) or not suite.get("runId") or not suite.get("runAttempt")
            or suite["runId"] != os.environ.get("GITHUB_RUN_ID") or suite["runAttempt"] != os.environ.get("GITHUB_RUN_ATTEMPT")
            or suite.get("installedApksMatched") is not True or suite.get("verifiedSuiteInstallsRemoved") is not True
            or suite.get("packagesAbsentBeforeGradle") != list(SUITE_APKS)):
        raise ValueError("Missing verified suite evidence from this checkout, run and attempt")
    report_dir = output / "androidTest-results/connected"
    reports, cases = read_cases(report_dir, since_ns=suite.get("junitStartNs", 0))
    if (not reports or reports != suite.get("junitReports") or cases != suite.get("caseOutcomes")
            or set(cases.values()) != {"passed"}):
        raise ValueError("Restart requires the suite's original passing JUnit evidence")
    sdk = str(suite["actualSdk"])
    expected = {"serial": suite["serial"], "sdk": sdk, "transportId": suite["adbTransportId"]}
    record = {"phase": phase, "proofId": proof_id, "suiteSha256": suite_hash, **expected}
    for package, (field, relative) in SUITE_APKS.items():
        built = sha256(output / relative)
        original_apk = suite["installedApks"][package]
        if (original_apk["status"] != "MATCHED" or suite[field] != built
                or original_apk["installedSha256"] != built or original_apk["buildPath"] != relative):
            raise ValueError("Restart input differs from suite APK: " + package)
        record[field] = built
    adb = SuiteDevice(suite["serial"], sdk, expected=expected)
    if phase == "prepare":
        present = packages(adb)
        if "android" not in present or present.intersection(SUITE_APKS):
            raise ValueError("Restart requires the suite's verified fresh post-cleanup installation state")
        print(adb.transport, sdk)
        return
    matched = inspect_suite_apks(adb, record)
    record["status"] = "MATCHED" if matched else "NOT_EVIDENCED"
    (directory / f"process-restart-apks-{phase}.json").write_text(json.dumps(record, indent=2) + "\n")
    if not matched:
        raise ValueError("Installed restart APK differs or is unavailable at " + phase)


def sha256(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def read_cases(report_dir, started=None, *, since_ns=0):
    if started is not None:
        since_ns = started.stat().st_mtime_ns
    if type(since_ns) is not int or since_ns < 0:
        raise ValueError("Invalid suite report cutoff")
    reports = []
    cases = {}
    for path in sorted(report_dir.rglob("TEST-*.xml")):
        if path.stat().st_mtime_ns < since_ns:
            continue
        suite = ET.parse(path).getroot()
        nodes = suite.findall("testcase")
        if any(child.tag not in ("properties", "testcase", "system-out", "system-err")
               for child in suite):
            raise ValueError(f"Unexpected or nested JUnit suite content in {path.name}")
        for child in suite:
            if child.tag == "properties":
                if any(prop.tag != "property" or len(prop) for prop in child):
                    raise ValueError(f"Unexpected JUnit properties in {path.name}")
            elif child.tag != "testcase" and len(child):
                raise ValueError(f"Nested JUnit output in {path.name}")
        if suite.tag != "testsuite" or int(suite.attrib["tests"]) != len(nodes):
            raise ValueError(f"Invalid original test count in {path.name}")
        outcomes = {"failure": 0, "error": 0, "skipped": 0}
        for node in nodes:
            parts = (node.attrib["classname"], node.attrib["name"])
            if any(not part or part.strip() != part or "#" in part for part in parts):
                raise ValueError(f"Invalid original testcase identity in {path.name}")
            name = "#".join(parts)
            if any(child.tag not in ("failure", "error", "skipped", "system-out", "system-err")
                   or len(child) for child in node):
                raise ValueError(f"Unexpected or nested testcase content: {name}")
            results = [child.tag for child in node if child.tag in outcomes]
            if len(results) > 1:
                raise ValueError(f"Conflicting testcase outcomes: {name}")
            if name in cases:
                raise ValueError(f"Duplicate result for {name}")
            outcome = results[0] if results else "passed"
            if outcome != "passed":
                outcomes[outcome] += 1
            cases[name] = outcome
        for outcome, field in (("failure", "failures"), ("error", "errors"), ("skipped", "skipped")):
            if outcomes[outcome] != int(suite.attrib[field]):
                raise ValueError(f"Invalid {field} count in {path.name}")
        reports.append({"file": str(path.relative_to(report_dir)), "sha256": sha256(path)})
    return reports, cases


NATIVE_BASELINE = Path(__file__).with_name("native_junit_required_332.json")


def baseline_cases(api):
    raw = json.loads(NATIVE_BASELINE.read_text())
    if raw.get("format") != "eg-native-junit-baseline-v1":
        raise ValueError("Unknown native JUnit baseline format")
    rows = raw[f"api{api}"]["requiredCases"]
    if (not isinstance(rows, list) or not rows or len(rows) != len(set(rows))
            or any(not isinstance(case, str) or case.strip() != case or case.count("#") != 1
                   or not all(case.split("#")) for case in rows)):
        raise ValueError(f"Invalid native baseline for API {api}")
    return set(rows)


NEUTRAL_MEAL_CASE = "de.ernaehrung.demo.NutritionDayConfirmationOnDeviceTest#restaurantMealWithKnownVolumeAndUnidentifiedFoodPersistsOfflineWithoutCatalogOrStockEffects"


RECEIPT_CORRECTION_CASE = "de.ernaehrung.demo.RecognitionOnDeviceTest#correctingAManuallySelectedReceiptLineKeepsTheOtherAliasAndThePaidAmountAfterRoomReopen"


RECIPE_REPLY_CONTEXT_CASE = "de.ernaehrung.demo.RecipeAiLifecycleOnDeviceTest#offlineReplyRechecksTheSelectedRoomStockBeforeReplacingTheCurrentDraft"


STOCK_CATALOG_HISTORY_CASE = "de.ernaehrung.demo.StockOverviewOnDeviceTest#exhaustedLastBatchLeavesCorrectedCatalogHistoricalAliasAndOriginalMealAfterRoomReopen"


def require_api26_default(cases):
    historical = baseline_cases(26)
    if len(historical) != 40:
        raise ValueError("Expected all 40 historical API26 identities")
    required = historical | {NEUTRAL_MEAL_CASE, RECEIPT_CORRECTION_CASE, RECIPE_REPLY_CONTEXT_CASE, STOCK_CATALOG_HISTORY_CASE}
    if len(required) != 44 or set(cases) != required:
        raise ValueError(f"Incomplete default API 26 suite: missing {sorted(required - set(cases))}; "
                         f"unexpected {sorted(set(cases) - required)}")


# Mandatory acceptance regressions must be present even when a partial
# report still exceeds the historical suite-size lower bound.
MIN_DEFAULT_API35_CASES = 81
REQUIRED_API35_CASES = baseline_cases(35) | {
    NEUTRAL_MEAL_CASE,
    RECEIPT_CORRECTION_CASE,
    RECIPE_REPLY_CONTEXT_CASE,
    STOCK_CATALOG_HISTORY_CASE,
    "de.ernaehrung.demo.DataQualityOnDeviceTest#qualityActionCorrectsOnlyTheExactIngredientAfterRoomReopen",
    "de.ernaehrung.demo.ProductSourceReviewOnDeviceTest#editedLookupCannotKeepTheSourceOrAnOldPackAliasWithoutFreshReview",
    "de.ernaehrung.demo.MultiBatchMealOnDeviceTest#preciseMealUsesHistoricallyReviewedBatchAndLocationAfterAClockEdit",
    "de.ernaehrung.demo.RecognitionOnDeviceTest#bundledMlKitSeparatesPrintedCountPriceAndTotalOnOneMerchandiseLine",
    "de.ernaehrung.demo.BodyMeasurementOnDeviceTest#waterPercentPresetPreservesOtherDraftsAndSavesOnlyExplicitOriginals",
    "de.ernaehrung.demo.RecipeOnDeviceEndToEndTest#explicitCheckpointReadsRespectActivityStopAndCurrentProductVersions",
    "de.ernaehrung.demo.RecipeOnDeviceEndToEndTest#weighedPiecePreviewShowsCurrentVersionAndConversionBeforeConsent",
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


if len(baseline_cases(35)) != 75 or len(REQUIRED_API35_CASES) != MIN_DEFAULT_API35_CASES:
    raise ValueError("Expected all 75 historical API35 identities plus mandatory new tests")


def main():
    if sys.argv[1] == "--restart-apks":
        restart_apks(*sys.argv[2:])
        return 0
    if sys.argv[1] == "--begin":
        sdk, serial, start_marker = sys.argv[2:]
        try:
            adb = SuiteDevice(serial, sdk)
            begin(adb, Path(start_marker))
        except DEVICE_ERRORS as error:
            destination = Path("app/build/outputs/device-diagnostics/instrumentation-suite.json")
            destination.parent.mkdir(parents=True, exist_ok=True)
            destination.write_text(json.dumps({"format": "android-instrumentation-v1", "status": "PREFLIGHT_FAILED",
                                               "actualSdk": int(sdk), "serial": serial, "gradleExit": None,
                                               "problem": str(error)}, indent=2) + "\n")
            print(str(error), file=sys.stderr)
            return 1
        print(adb.transport)
        return 0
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
    marker = Path(start_marker)
    matched = False
    for field, relative in SUITE_APKS.values():
        try:
            proof[field] = sha256(output / relative)
        except OSError as error:
            proof.setdefault("buildApkProblems", {})[relative] = str(error)
    try:
        identity = json.loads(marker.read_text())
        if not isinstance(identity, dict):
            raise ValueError("Missing original emulator preflight")
        adb = SuiteDevice(serial, actual_sdk, expected=identity)
        proof["adbTransportId"] = adb.transport
        proof["packagesAbsentBeforeGradle"] = list(SUITE_APKS)
        matched = inspect_suite_apks(adb, proof)
    except DEVICE_ERRORS as error:
        proof["installedApkProblem"] = str(error)
    proof["installedApksMatched"] = matched
    try:
        proof["junitStartNs"] = marker.stat().st_mtime_ns
        reports, cases = read_cases(output / "androidTest-results/connected", since_ns=proof["junitStartNs"])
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
            if proof["status"] == "PASS":
                if not matched:
                    raise ValueError("Suite APK bytes could not be verified on this emulator")
                restore_fresh_emulator(adb)
                proof["verifiedSuiteInstallsRemoved"] = True
    except (ET.ParseError, KeyError, *DEVICE_ERRORS) as error:
        proof.update(status="INVALID_EVIDENCE", problem=str(error))
    destination = output / "device-diagnostics/instrumentation-suite.json"
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(json.dumps(proof, indent=2) + "\n", encoding="utf-8")
    print(f"Android API {actual_sdk}: {proof['status']} ({len(proof.get('caseOutcomes', {}))} original cases)")
    return 0 if proof["status"] == "PASS" else 1


if __name__ == "__main__":
    sys.exit(main())
