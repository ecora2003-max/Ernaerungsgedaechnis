"""Audit sampled Linux runner telemetry without extracting original archives.

A sound measurement is not an application PASS and is not per-process CPU,
peak RAM, emulator FPS, or a causal recording-overhead comparison.
"""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import re
from zipfile import ZipFile

from runner_resource_observation import summarize


MAX_JSON = 16 * 1024 * 1024
WORKLOADS = {"device-api26", "device-api35", "retailer-live"}
SAMPLE_FIELDS = {"cpuTotalTicks", "cpuIdleAndIoWaitTicks", "memoryTotalBytes",
                 "memoryAvailableBytes", "workspaceFreeBytes", "tempFreeBytes"}
PHASES = {"build", "capture", "analysis", "render-control", "device-suite",
          "process-restart", "backup-reinstall", "retailer-live"}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def number(value):
    return type(value) in (int, float) and math.isfinite(value)


def validate(document, expected):
    require(isinstance(document, dict) and document.get("format") == "eg-runner-resource-v1",
            "Unknown resource observation format")
    require(all(document.get(k) == v for k, v in expected.items()), "Observation provenance mismatch")
    require(re.fullmatch(r"[0-9a-f]{40}", document.get("commit") or "") and
            all(re.fullmatch(r"[1-9][0-9]*", document.get(k) or "") for k in ("runId", "runAttempt")),
            "Invalid commit/run identity")
    phase, workload = document.get("phase"), document.get("workload")
    require(phase in PHASES and (workload is None or workload in WORKLOADS), "Unknown phase or workload")
    if phase in ("device-suite", "process-restart", "backup-reinstall"):
        require(workload in ("device-api26", "device-api35") and
                (phase != "backup-reinstall" or workload == "device-api35"), "Incorrect device workload")
    if phase == "retailer-live":
        require(workload == "retailer-live", "Incorrect retailer workload")
    if workload is not None:
        require(document.get("scenario") is None and
                (phase == "build" or phase == "retailer-live" and workload == "retailer-live" or
                 phase in ("device-suite", "process-restart", "backup-reinstall") and workload != "retailer-live"),
                "Visual/nonvisual workload mixed")
    if phase in ("capture", "analysis", "render-control"):
        require(workload is None and isinstance(document.get("scenario"), str) and document["scenario"] and
                (phase != "render-control" or document["scenario"] == "catalog"), "Missing visual scenario")
    artifact = [document.get(key) for key in ("apkArtifactId", "apkBuildAttempt", "apkManifestSha256")]
    if phase in ("capture", "analysis", "render-control") or any(v is not None for v in artifact):
        require(all(isinstance(v, str) for v in artifact) and
                re.fullmatch(r"[1-9][0-9]*", artifact[0]) and re.fullmatch(r"[1-9][0-9]*", artifact[1])
                and re.fullmatch(r"[0-9a-f]{64}", artifact[2]) and int(artifact[1]) <= int(document["runAttempt"]),
                "Invalid shared APK observation linkage")
    duration, interval = document.get("durationSeconds"), document.get("sampleIntervalSeconds")
    require(number(duration) and duration >= 0 and number(interval) and interval > 0, "Invalid timing")
    count, errors = document.get("logicalCpuCount"), document.get("samplingErrors")
    require((count is None or type(count) is int and count > 0) and type(errors) is int and errors >= 0
            and type(document.get("commandExitCode")) is int, "Invalid CPU, sampling or process counters")
    samples = document.get("samples")
    require(isinstance(samples, list), "Missing raw samples")
    previous = 0
    first_total = None
    previous_cpu_total = None
    for sample in samples:
        require(isinstance(sample, dict) and set(sample) == SAMPLE_FIELDS | {"elapsedSeconds"},
                "Invalid sample fields")
        elapsed = sample["elapsedSeconds"]
        require(number(elapsed) and previous <= elapsed <= duration, "Invalid sample clock")
        previous = elapsed
        require(all(type(sample[k]) is int and sample[k] >= 0 for k in SAMPLE_FIELDS)
                and sample["cpuTotalTicks"] >= sample["cpuIdleAndIoWaitTicks"]
                and sample["memoryTotalBytes"] > 0
                and sample["memoryAvailableBytes"] <= sample["memoryTotalBytes"], "Invalid raw resource sample")
        require(previous_cpu_total is None or sample["cpuTotalTicks"] >= previous_cpu_total, "CPU cumulative total moved backwards")
        previous_cpu_total = sample["cpuTotalTicks"]
        if first_total is None:
            first_total = sample["memoryTotalBytes"]
        require(first_total == sample["memoryTotalBytes"], "Resource host memory total changed")
    recomputed = summarize(samples) if samples else None
    complete = len(samples) >= 2 and errors == 0 and recomputed["hostCpuBusyPercent"] is not None
    status = "SAMPLED" if complete else "INCOMPLETE"
    aggregate = document.get("measurements")
    require(aggregate == recomputed and (recomputed is None or
            all(type(aggregate[k]) is type(v) for k, v in recomputed.items())) and document.get("observationStatus") == status,
            "Resource aggregate differs from original samples")
    return {"phase": phase, "scenario": document.get("scenario"), "workload": workload,
            "durationSeconds": duration, "commandExitCode": document["commandExitCode"],
            "observationStatus": status, "measurements": recomputed}


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("original", type=Path)
    p.add_argument("--sha256", required=True, help="Independently obtained exact original digest")
    p.add_argument("--member", help="Exact JSON ZIP member; never extracted")
    p.add_argument("--repository", required=True)
    p.add_argument("--commit", required=True)
    p.add_argument("--run", required=True)
    p.add_argument("--attempt", required=True)
    p.add_argument("--phase", required=True, choices=sorted(PHASES))
    scope = p.add_mutually_exclusive_group()
    scope.add_argument("--scenario")
    scope.add_argument("--workload", choices=sorted(WORKLOADS))
    p.add_argument("--artifact")
    p.add_argument("--manifest")
    p.add_argument("--build-attempt")
    args = p.parse_args(argv)
    with args.original.open("rb") as original:
        before = os.fstat(original.fileno())
        require(re.fullmatch(r"[0-9a-f]{64}", args.sha256) and
                hashlib.file_digest(original, "sha256").hexdigest() == args.sha256, "Wrong original digest")
        original.seek(0)
        if args.member:
            with ZipFile(original) as archive:
                matches = [info for info in archive.infolist() if info.filename == args.member]
                require(len(matches) == 1 and not matches[0].is_dir() and matches[0].file_size <= MAX_JSON,
                        "Missing, duplicate or oversized JSON member")
                content = archive.read(matches[0])
        else:
            require(before.st_size <= MAX_JSON, "Oversized resource JSON")
            content = original.read(MAX_JSON + 1)
        after = os.fstat(original.fileno())
        require((before.st_size, before.st_mtime_ns, before.st_ctime_ns) ==
                (after.st_size, after.st_mtime_ns, after.st_ctime_ns), "Original changed during verification")
    expected = {"repository": args.repository, "commit": args.commit, "runId": args.run,
                "runAttempt": args.attempt, "phase": args.phase, "scenario": args.scenario, "workload": args.workload}
    fields = (args.artifact, args.manifest, args.build_attempt)
    if args.phase in ("capture", "analysis", "render-control") or any(x is not None for x in fields):
        require(all(x is not None for x in fields), "Supply all three shared APK identity fields")
        expected.update(apkArtifactId=args.artifact, apkManifestSha256=args.manifest, apkBuildAttempt=args.build_attempt)
    print(json.dumps(validate(json.loads(content), expected), sort_keys=True, indent=2))


if __name__ == "__main__":
    main()
