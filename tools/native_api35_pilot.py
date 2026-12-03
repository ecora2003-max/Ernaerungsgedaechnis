"""Verify APK and original UTP JUnit evidence for the opt-in API 35 pilot."""

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
import urllib.request

import native_api35_inventory as inventory
from android_device_suite_evidence import REQUIRED_API35_CASES, read_cases
from visual_apk_provenance import APK_ROOT, APKS, digest, positive_id, require, write_json


OUTPUT = Path("app/build/outputs")
DEVICE = OUTPUT / "device-diagnostics"
JUNIT = OUTPUT / "androidTest-results/connected"
SHARDS = ("shard-1", "shard-2", "shard-3")
LANES = ("control", *SHARDS)
PREFLIGHT = "preflight"
PREFLIGHT_CLASS = "de.ernaehrung.demo.RecipeLibraryOnDeviceTest"
RESTART_LANES = ("control", "shard-1", PREFLIGHT)
PLAN = Path("tools/native_api35_shards.json")
SCOPE = ("subjectApkSha256", "testApkSha256")
APK_FILES = tuple(item for apk in APKS.values()
                  for item in (apk, apk.with_name("output-metadata.json")))
RESTART_FILES = ("process-restart.json", "process-restart-apks-before-seed.json",
                 "process-restart-apks-after-read.json", "process-restart-seed.txt",
                 "process-restart-read.txt", "process-restart-first-pid.txt",
                 "process-restart-second-pid.txt", "process-restart-stopped-pid.txt",
                 "published-source-assets.json")


def command(*args):
    return subprocess.check_output(args, text=True).strip()


def read(path):
    return json.loads(path.read_bytes())


def context():
    head = command("git", "rev-parse", "HEAD")
    require(head == os.environ["EG_NATIVE_PILOT_HEAD"] and re.fullmatch(r"[a-f0-9]{40}", head),
            "Pilot checkout differs from the exact PR head")
    return {"sourceCommit": head, "sourceTree": command("git", "rev-parse", "HEAD^{tree}"),
            "repository": os.environ["GITHUB_REPOSITORY"],
            "runId": positive_id(os.environ["GITHUB_RUN_ID"]),
            "runAttempt": positive_id(os.environ["GITHUB_RUN_ATTEMPT"]),
            "planSha256": digest(PLAN),
            "javaReleaseSha256": digest(Path(os.environ["JAVA_HOME"]) / "release"),
            "gradleWrapperSha256": digest(Path("gradle/wrapper/gradle-wrapper.properties"))}


def selections(plan=PLAN):
    classes = read(plan)["shards"]
    require(set(classes) == set(SHARDS), "Expected exactly three named shards")
    seen = set()
    for lane in SHARDS:
        group = classes[lane]
        require(isinstance(group, list) and group and len(group) == len(set(group)) and
                all(re.fullmatch(r"de\.ernaehrung\.demo\.[A-Za-z][A-Za-z0-9_]*", name) for name in group),
                f"Invalid class selection for {lane}")
        require(seen.isdisjoint(group), f"Duplicate class allocation in {lane}")
        seen.update(group)
    required_classes = {case.split("#", 1)[0] for case in REQUIRED_API35_CASES}
    require(required_classes <= seen, "Shard plan omits currently required API 35 classes")
    return {"control": "", **{name: ",".join(classes[name]) for name in SHARDS}}


def lane_selection(lane):
    return PREFLIGHT_CLASS if lane == PREFLIGHT else selections()[lane]


def apks(root):
    for package, relative in APKS.items():
        metadata = read(root / relative.with_name("output-metadata.json"))
        elements = metadata["elements"]
        require(metadata["applicationId"] == package and len(elements) == 1 and
                elements[0]["outputFile"] == relative.name, f"Wrong AGP APK metadata for {package}")
    return {str(path): digest(root / path) for path in APK_FILES}


def signers(root):
    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools/35.0.0"
    certificates = set()
    for package, relative in APKS.items():
        apk = root / relative
        require(command(str(tools / "aapt2"), "dump", "packagename", str(apk)) == package,
                f"Unexpected signed package: {relative}")
        certificate = re.findall(r"^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-f]{64})$",
                                 command(str(tools / "apksigner"), "verify", "--print-certs", str(apk)), re.M)
        require(len(certificate) == 1, f"Expected one verified signer for {package}")
        certificates.update(certificate)
    require(len(certificates) == 1, "The subject and test APKs have different signers")
    return certificates.pop()


def build(bundle):
    pair = apks(APK_ROOT)
    certificate = signers(APK_ROOT)
    for relative in APK_FILES:
        path = bundle / "apk" / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(APK_ROOT / relative, path)
    require(apks(bundle / "apk") == pair, "Producer pair changed while being archived")
    shutil.copyfile(DEVICE / "runner-resource/build.json", bundle / "build.json")
    manifest = bundle / "manifest.json"
    write_json(manifest, {"format": "eg-native-api35-pilot-apks-v1", **context(),
                          "files": pair, "signerSha256": certificate,
                          "buildProofSha256": digest(bundle / "build.json")})
    with Path(os.environ["GITHUB_OUTPUT"]).open("a", encoding="utf-8") as output:
        output.write(f"manifest-sha256={digest(manifest)}\n")


def read_bundle(bundle, source, expected_digest):
    manifest = bundle / "manifest.json"
    require(digest(manifest) == expected_digest, "Wrong producer manifest hash")
    data = read(manifest)
    require(data["format"] == "eg-native-api35-pilot-apks-v1" and
            all(data.get(key) == value for key, value in source.items()) and
            re.fullmatch(r"[0-9a-f]{64}", data["signerSha256"]), "Wrong producer source, run, attempt or signer")
    require(apks(bundle / "apk") == data["files"] and
            digest(bundle / "build.json") == data["buildProofSha256"], "Producer APK or build evidence hash mismatch")
    return data


def snapshot():
    return {str(p): [(APK_ROOT / p).stat().st_ino, (APK_ROOT / p).stat().st_mtime_ns] for p in APK_FILES}


def stage(bundle, guard):
    manifest = read_bundle(bundle, context(), os.environ["EG_PILOT_MANIFEST_SHA"])
    require(not APK_ROOT.exists(), "A staged or built APK already exists in this consumer")
    for relative in APK_FILES:
        dest = APK_ROOT / relative
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(bundle / "apk" / relative, dest)
    require(apks(APK_ROOT) == manifest["files"], "Staged pair changed while being copied")
    write_json(guard, snapshot())


def check_staged(bundle, guard):
    manifest = read_bundle(bundle, context(), os.environ["EG_PILOT_MANIFEST_SHA"])
    require(apks(APK_ROOT) == manifest["files"] and snapshot() == read(guard),
            "The staged APK pair or AGP metadata was rebuilt, replaced or modified")
    return manifest


def pair_hashes(manifest):
    return {field: manifest["files"][str(relative)] for field, relative in zip(SCOPE, APKS.values())}


def verify_suite(path, reports_dir, expected_source, expected_selection, hashes, *, original=False):
    result = read(path)
    reports, cases = read_cases(reports_dir, since_ns=result["junitStartNs"] if original else 0)
    require(result["format"] == "android-instrumentation-v1" and result["status"] == "PASS" and
            result["gradleExit"] == 0 and result["actualSdk"] == 35 and
            result["testSelection"] == (expected_selection or "default") and
            all(result[key] == expected_source[key] for key in ("sourceCommit", "runId", "runAttempt")) and
            result["installedApksMatched"] is True and result["verifiedSuiteInstallsRemoved"] is True and
            result["packagesAbsentBeforeGradle"] == list(APKS) and
            re.fullmatch(r"emulator-[0-9]+", result["serial"]) and positive_id(result["adbTransportId"]),
            "Invalid source/run/API/selection/freshness in the original UTP proof")
    require(reports == result["junitReports"] and cases == result["caseOutcomes"] and
            set(cases.values()) == {"passed"}, "Original XML is missing, changed, failed or skipped")
    for (field, expected), package in zip(hashes.items(), APKS):
        installed = result["installedApks"][package]
        require(result[field] == expected and installed["status"] == "MATCHED" and
                installed["installedSha256"] == expected, "Original installed APK differs from the producer")
    if expected_selection:
        expected_classes = set(expected_selection.split(","))
        require({name.split("#", 1)[0] for name in cases} == expected_classes,
                "Original UTP XML does not match the entire allocated class set")
    return result, reports, cases


def verify_restart(directory, suite, hashes):
    proof = read(directory / "process-restart.json")
    checksum = digest(directory / "instrumentation-suite.json")
    require(proof["format"] == "android-actual-process-restart-v1" and proof["status"] == "PASS" and
            proof["sourceCommit"] == suite["sourceCommit"] and proof["actualSdk"] == 35 and
            proof["suiteEvidenceSha256"] == checksum and proof["forceStopObserved"] is True and
            proof["mainPidBefore"] != proof["mainPidAfter"] and proof["seedPid"] != proof["readPid"] and
            all(type(proof[key]) is int and proof[key] > 0
                for key in ("mainPidBefore", "mainPidAfter", "seedPid", "readPid")) and
            all(proof[field] == value for field, value in hashes.items()),
            "Missing actual force-stop/read proof for the original suite and exact pair")
    assets = read(directory / "published-source-assets.json")
    require(assets["format"] == "PUBLISHED_SOURCE_TEST_ASSETS_V1" and assets["status"] == "PASS" and
            assets["sourceCommit"] == suite["sourceCommit"] and assets["subjectFixtureCount"] == 0 and
            assets["testFixtureCount"] == 8 and all(assets[field] == value for field, value in hashes.items()),
            "Invalid published fixture proof for the verified installed APK pair")
    for phase in ("before-seed", "after-read"):
        path = directory / f"process-restart-apks-{phase}.json"
        detail = read(path)
        require(proof["installedApkEvidence"][phase] == {"file": path.name, "sha256": digest(path)} and
                detail["status"] == "MATCHED" and detail["phase"] == phase and
                detail["proofId"] == proof["proofId"] and detail["suiteSha256"] == checksum and
                detail["serial"] == suite["serial"] and detail["transportId"] == suite["adbTransportId"] and
                str(detail["sdk"]) == "35" and all(detail[field] == value for field, value in hashes.items()),
                "Restart used a different emulator transport or installed APK pair")


def verify_union(control, shards, required=REQUIRED_API35_CASES):
    require(required <= control.keys(), "Unfiltered control omits currently mandatory cases")
    union = set()
    for name in SHARDS:
        shard = shards[name].keys()
        require(union.isdisjoint(shard), f"Duplicate qualified case in {name}")
        union.update(shard)
    require(union == control.keys(),
            f"Case mismatch against current control, missing: {sorted(control.keys() - union)}, "
            f"unexpected: {sorted(union - control.keys())}")


def current_inventory(directory, suite):
    allocation = {cls for shard in read(PLAN)["shards"].values() for cls in shard}
    cases = inventory.verify(directory, suite, allocation, REQUIRED_API35_CASES)
    selected = suite["testSelection"]
    selected_classes = set(selected.split(","))
    expected = {case for case in cases if case.split("#", 1)[0] in selected_classes}
    require((cases if selected == "default" else expected) == set(suite["caseOutcomes"]),
            "Original test execution differs from the exact selected APK inventory")
    return cases


def verify_graph(directory, suite):
    record = read(directory / "prebuilt-task-graph.json")
    skipped = record["skipped"]
    require(record["format"] == "native-prebuilt-task-graph-v1" and
            record["connected"] == ":app:connectedDebugAndroidTest" and
            all(record[key] == suite[key] for key in ("sourceCommit", "runId", "runAttempt")) and
            record["artifactId"] == os.environ["EG_PILOT_ARTIFACT_ID"] and
            record["manifestSha256"] == os.environ["EG_PILOT_MANIFEST_SHA"] and
            isinstance(skipped, list) and len(skipped) == len(set(skipped)) and
            all(":app:" + task + variant in skipped
                for variant in ("Debug", "DebugAndroidTest")
                for task in ("package", "dexBuilder")) and
            all(":app:" + task + variant + "Kotlin" in skipped
                for variant in ("Debug", "DebugAndroidTest") for task in ("compile", "ksp")),
            "Missing proof that the original UTP graph skipped the APK compiler and DEX tasks")


def artifact_index(artifacts, source, producer_id):
    build_name = f"native-api35-pilot-apks-{source['runId']}-{source['runAttempt']}"
    lane_prefix = f"native-api35-pilot-evidence-{source['runId']}-{source['runAttempt']}-"
    names = {build_name: "producer", **{lane_prefix + lane: lane for lane in LANES}}
    result = {}
    for candidate in artifacts:
        lane = names.get(candidate["name"])
        if lane is None:
            continue
        artifact_id = positive_id(str(candidate["id"]))
        digest_value = candidate["digest"]
        run = candidate["workflow_run"]
        require(lane not in result and candidate["expired"] is False and
                re.fullmatch(r"sha256:[0-9a-f]{64}", digest_value) and
                str(run["id"]) == source["runId"] and run["head_sha"] == source["sourceCommit"],
                f"Wrong source, run, attempt or digest for artifact {candidate['name']}")
        result[lane] = {"id": artifact_id, "archiveDigest": digest_value}
    require(set(result) == set(names.values()), "Missing immutable lane artifacts")
    require(result["producer"]["id"] == producer_id and
            len({item["id"] for item in result.values()}) == len(result), "Wrong or duplicated artifact IDs")
    return result


def index(evidence):
    source = context()
    url = os.environ["GITHUB_API_URL"] + f"/repos/{source['repository']}/actions/runs/{source['runId']}/artifacts?per_page=100"
    request = urllib.request.Request(url, headers={"Accept": "application/vnd.github+json",
                                                   "Authorization": "Bearer " + os.environ["EG_PILOT_READ_TOKEN"]})
    with urllib.request.urlopen(request, timeout=20) as response:
        artifacts = json.load(response)["artifacts"]
    result = artifact_index(artifacts, source, positive_id(os.environ["EG_PILOT_ARTIFACT_ID"]))
    write_json(evidence, result)
    with Path(os.environ["GITHUB_OUTPUT"]).open("a", encoding="utf-8") as output:
        output.write("lane-artifact-ids=" + ",".join(result[lane]["id"] for lane in LANES) + "\n")


def seal(bundle, guard, evidence, lane):
    manifest = check_staged(bundle, guard)
    hashes = pair_hashes(manifest)
    result, reports, _ = verify_suite(DEVICE / "instrumentation-suite.json", JUNIT,
                                       context(), lane_selection(lane), hashes, original=True)
    verify_graph(DEVICE, result)
    if lane in RESTART_LANES:
        verify_restart(DEVICE, result, hashes)
    if lane in (PREFLIGHT, "shard-1"):
        current_inventory(DEVICE, result)
    evidence.mkdir(exist_ok=False, parents=True)
    for report in reports:
        target = evidence / "junit" / report["file"]
        target.parent.mkdir(exist_ok=True, parents=True)
        shutil.copyfile(JUNIT / report["file"], target)
    for name in ("instrumentation-suite.json", "prebuilt-task-graph.json", "fingerprint.txt", "runner-resource/device-suite.json",
                 *((inventory.TRANSCRIPT, inventory.PROOF) if lane in (PREFLIGHT, "shard-1") else ()),
                 *(RESTART_FILES if lane in RESTART_LANES else ()),
                 *(("watch-apk/proof.json",) if lane in RESTART_LANES else ())):
        dest = evidence / Path(name).name
        shutil.copyfile(DEVICE / name, dest)
    if lane in RESTART_LANES:
        shutil.copyfile(DEVICE / "runner-resource/process-restart.json", evidence / "process-restart-timing.json")
    write_json(evidence / "lane.json", {"lane": lane, "artifactId": positive_id(os.environ["EG_PILOT_ARTIFACT_ID"]),
                                      "manifestSha256": os.environ["EG_PILOT_MANIFEST_SHA"],
                                      "startedNs": int(os.environ["EG_PILOT_LANE_START"]),
                                      "finishedNs": time.time_ns()})


def aggregate(bundle, evidence, archive_index, summary):
    source = context()
    manifest = read_bundle(bundle, source, os.environ["EG_PILOT_MANIFEST_SHA"])
    hashes = pair_hashes(manifest)
    artifact_id = positive_id(os.environ["EG_PILOT_ARTIFACT_ID"])
    require({path.name for path in evidence.iterdir()} == set(LANES), "Expected four exact lane artifacts")
    archives = read(archive_index)
    require(set(archives) == {"producer", *LANES} and archives["producer"]["id"] == artifact_id,
            "The verified GitHub artifact index differs from the downloaded producers")
    cases, timings, fingerprints, watch_smoke = {}, {}, set(), {}
    ready = int(os.environ["EG_PILOT_PRODUCER_READY"])
    build = read(bundle / "build.json")
    require(build["phase"] == "build" and build["commandExitCode"] == 0 and
            build["commit"] == source["sourceCommit"] and build["runId"] == source["runId"] and
            build["runAttempt"] == source["runAttempt"], "Build timing refers to a different run")
    for lane, selection in selections().items():
        directory = evidence / lane
        verified, _, cases[lane] = verify_suite(directory / "instrumentation-suite.json",
                                                 directory / "junit", source, selection, hashes)
        verify_graph(directory, verified)
        if lane == "shard-1":
            listed = current_inventory(directory, verified)
        record = read(directory / "lane.json")
        require(record["lane"] == lane and record["artifactId"] == artifact_id and
                record["manifestSha256"] == os.environ["EG_PILOT_MANIFEST_SHA"] and
                ready <= record["startedNs"] <= record["finishedNs"], "Invalid lane or timing provenance")
        fingerprints.add((directory / "fingerprint.txt").read_text().strip())
        device = read(directory / "device-suite.json")
        require(device["phase"] == "device-suite" and device["commandExitCode"] == 0 and
                device["commit"] == source["sourceCommit"] and device["runId"] == source["runId"] and
                device["runAttempt"] == source["runAttempt"], "Device timing refers to a different run")
        timings[lane] = {"afterProducerSeconds": (record["finishedNs"] - ready) / 1e9,
                         "executingLaneSeconds": (record["finishedNs"] - record["startedNs"]) / 1e9,
                         "deviceSuiteSeconds": device["durationSeconds"], "cases": len(cases[lane])}
        if lane in RESTART_LANES:
            verify_restart(directory, verified, hashes)
            restart = read(directory / "process-restart.json")
            timing = read(directory / "process-restart-timing.json")
            require(timing["phase"] == "process-restart" and timing["commandExitCode"] == 0 and
                    timing["commit"] == source["sourceCommit"] and timing["runId"] == source["runId"] and
                    timing["runAttempt"] == source["runAttempt"], "Restart timing refers to a different run")
            timings[lane]["processRestartSeconds"] = timing["durationSeconds"]
            require(restart["actualSdk"] == 35, "Restart used the wrong SDK")
            smoke = read(directory / "proof.json")
            require(smoke["sourceCommit"] == source["sourceCommit"] and smoke["actualSdk"] == 35 and
                    (smoke["status"] == "PASS" or (smoke["status"] == "NOT_APPLICABLE" and
                     smoke["reason"] == "Hosted milestone does not prove all current build inputs; no installation attempted")),
                    "Missing result from the standard signed-milestone check")
            watch_smoke[lane] = smoke
    require(len(fingerprints) == 1 and all(fingerprints), "Consumer emulator fingerprints differ")
    require(watch_smoke["control"]["status"] == watch_smoke["shard-1"]["status"],
            "Serial and sharded signed-milestone applicability disagree")
    require(listed == set(cases["control"]), "The full control differs from the current APK inventory")
    verify_union(cases["control"], {name: cases[name] for name in SHARDS})
    result = {"status": "PILOT_EQUIVALENCE_PASS", **source, **hashes,
              "apkArtifactId": artifact_id, "artifacts": archives, "emulatorFingerprint": fingerprints.pop(),
              "caseCount": len(cases["control"]), "lanes": timings, "sharedBuildSeconds": build["durationSeconds"],
              "serialAfterProducerSeconds": timings["control"]["afterProducerSeconds"],
              "shardedAfterProducerSeconds": max(timings[name]["afterProducerSeconds"] for name in SHARDS),
              "shardedLaneSeconds": sum(timings[name]["executingLaneSeconds"] for name in SHARDS)}
    write_json(summary, result)
    summary.with_suffix(".sha256").write_text(f"{digest(summary)}  {summary.name}\n")
    print(json.dumps(result, indent=2))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    sub.add_parser("build").add_argument("bundle", type=Path)
    for name in ("stage", "check-staged", "seal", "aggregate"):
        subparser = sub.add_parser(name)
        subparser.add_argument("bundle", type=Path)
        if name != "aggregate":
            subparser.add_argument("guard", type=Path)
        if name in ("seal", "aggregate"):
            subparser.add_argument("evidence", type=Path)
        if name == "seal":
            subparser.add_argument("lane", choices=(*LANES, PREFLIGHT))
        if name == "aggregate":
            subparser.add_argument("archive_index", type=Path)
            subparser.add_argument("summary", type=Path)
    sub.add_parser("selection").add_argument("lane", choices=(*LANES, PREFLIGHT))
    sub.add_parser("index").add_argument("evidence", type=Path)
    args = parser.parse_args()
    if args.action == "selection":
        print(lane_selection(args.lane))
    else:
        command = {"build": build, "stage": stage, "check-staged": check_staged,
                   "seal": seal, "index": index, "aggregate": aggregate}
        command[args.action](**{key: value for key, value in vars(args).items() if key != "action"})


if __name__ == "__main__":
    main()
