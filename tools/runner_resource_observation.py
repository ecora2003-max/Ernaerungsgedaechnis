"""Observe one Linux runner phase without changing the command's outcome.

These are sampled host-wide counters, not per-process peaks or emulator FPS.
No environment dump, arguments, credentials, file content or persistent daemon.
"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time


def snapshot(workspace, temp, proc=Path("/proc")):
    cpu = (proc / "stat").read_text().splitlines()[0].split()
    if cpu[0] != "cpu" or len(cpu) < 9:
        raise ValueError("Linux aggregate CPU counters unavailable")
    # guest/guest_nice are already included in user/nice.
    ticks = [int(v) for v in cpu[1:9]]
    mem = {}
    for line in (proc / "meminfo").read_text().splitlines():
        key, _, value = line.partition(":")
        if key in ("MemTotal", "MemAvailable"):
            number, unit = value.split()
            if unit != "kB":
                raise ValueError("Unexpected memory unit")
            mem[key] = int(number) * 1024
    if mem["MemAvailable"] > mem["MemTotal"]:
        raise ValueError("Invalid available memory")
    return {
        "cpuTotalTicks": sum(ticks),
        "cpuIdleAndIoWaitTicks": ticks[3] + ticks[4],
        "memoryTotalBytes": mem["MemTotal"],
        "memoryAvailableBytes": mem["MemAvailable"],
        "workspaceFreeBytes": shutil.disk_usage(workspace).free,
        "tempFreeBytes": shutil.disk_usage(temp).free,
    }


def summarize(samples):
    first, last = samples[0], samples[-1]
    total = last["cpuTotalTicks"] - first["cpuTotalTicks"]
    idle = last["cpuIdleAndIoWaitTicks"] - first["cpuIdleAndIoWaitTicks"]
    busy = round(100 * (total - idle) / total, 3) if total > 0 and 0 <= idle <= total else None
    return {
        "samples": len(samples),
        "hostCpuBusyPercent": busy,
        "memoryTotalBytes": first["memoryTotalBytes"],
        "minAvailableMemoryBytes": min(s["memoryAvailableBytes"] for s in samples),
        "workspaceFreeBytesStart": first["workspaceFreeBytes"],
        "workspaceFreeBytesEnd": last["workspaceFreeBytes"],
        "minWorkspaceFreeBytes": min(s["workspaceFreeBytes"] for s in samples),
        "tempFreeBytesStart": first["tempFreeBytes"],
        "tempFreeBytesEnd": last["tempFreeBytes"],
        "minTempFreeBytes": min(s["tempFreeBytes"] for s in samples),
    }


def identity():
    commit = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
    expected = [os.environ[key] for key in ("EG_RESOURCE_HEAD", "EG_VISUAL_HEAD") if key in os.environ]
    if not re.fullmatch(r"[0-9a-f]{40}", commit) or any(value != commit for value in expected):
        raise ValueError("Wrong runner checkout")
    fields = {
        "commit": commit, "repository": os.environ.get("GITHUB_REPOSITORY"),
        "runId": os.environ.get("GITHUB_RUN_ID"),
        "runAttempt": os.environ.get("GITHUB_RUN_ATTEMPT"),
        "scenario": os.environ.get("EG_VISUAL_SCENARIO"),
        "workload": os.environ.get("EG_RESOURCE_WORKLOAD"),
        "apkArtifactId": os.environ.get("EG_APK_ARTIFACT_ID"),
        "apkBuildAttempt": os.environ.get("EG_APK_BUILD_ATTEMPT"),
        "apkManifestSha256": os.environ.get("EG_APK_MANIFEST_SHA"),
    }
    for key in ("runId", "runAttempt", "apkArtifactId", "apkBuildAttempt"):
        if fields[key] is not None and not re.fullmatch(r"[1-9][0-9]*", fields[key]):
            raise ValueError("Invalid run/artifact identity")
    if fields["workload"] not in (None, "device-api26", "device-api35", "retailer-live") or (
            fields["workload"] is not None and "EG_RESOURCE_HEAD" not in os.environ):
        raise ValueError("Unknown runner resource workload")
    sha = fields["apkManifestSha256"]
    if sha is not None and not re.fullmatch(r"[0-9a-f]{64}", sha):
        raise ValueError("Invalid APK manifest digest")
    return fields


def observe(command, output, phase, context, interval=2, clock=time.monotonic,
            sample=snapshot, workspace=Path("."), temp=Path("/tmp")):
    """Keep only aggregate metrics; no potentially sensitive command arguments."""
    if interval <= 0:
        raise ValueError("Sampling interval must be positive")
    samples, errors = [], 0
    start = clock()

    def take():
        nonlocal errors
        try:
            samples.append({**sample(workspace, temp), "elapsedSeconds": round(clock() - start, 3)})
        except (OSError, ValueError, KeyError, IndexError):
            errors += 1

    take()
    process = subprocess.Popen(command)
    try:
        while True:
            try:
                code = process.wait(timeout=interval)
                break
            except subprocess.TimeoutExpired:
                take()
    except BaseException:
        process.terminate()
        try:
            process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()
        raise
    finally:
        take()
        summary = summarize(samples) if samples else None
        complete = len(samples) >= 2 and errors == 0 and summary["hostCpuBusyPercent"] is not None
        document = {
            "format": "eg-runner-resource-v1", **context, "phase": phase,
            "logicalCpuCount": os.cpu_count(), "sampleIntervalSeconds": interval,
            "durationSeconds": round(clock() - start, 3),
            "commandExitCode": process.returncode, "samplingErrors": errors,
            "observationStatus": "SAMPLED" if complete else "INCOMPLETE",
            "measurements": summary, "samples": samples,
        }
        # Publish the complete observation in one filesystem rename.
        pending = output.with_name(output.name + ".tmp")
        try:
            output.parent.mkdir(parents=True, exist_ok=True)
            pending.write_text(json.dumps(document, sort_keys=True, indent=2) + "\n")
            pending.replace(output)
        except OSError:
            # Telemetry loss is visible but cannot change the underlying app test verdict.
            print("Runner resource observation could not be written", file=sys.stderr)
    return code if code >= 0 else 128 - code


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phase", choices=("build", "capture", "analysis", "render-control", "device-suite", "process-restart", "backup-reinstall", "retailer-live"))
    parser.add_argument("output", type=Path)
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    command = args.command
    if command[:1] == ["--"]:
        command = command[1:]
    if not command:
        parser.error("Expected a command")
    return observe(command, args.output, args.phase, identity(),
                   temp=Path(os.environ.get("RUNNER_TEMP", "/tmp")))


if __name__ == "__main__":
    raise SystemExit(main())
