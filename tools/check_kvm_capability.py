"""Check host KVM usability with the SDK emulator used by the catalog control."""
import argparse
import json
import os
from pathlib import Path
import re
import selectors
import signal
import stat
import subprocess
import time

from visual_apk_provenance import context, positive_id

OUTPUT_LIMIT = 4096
TIME_LIMIT = 5


def device_presence(path):
    try:
        return "CHARACTER_DEVICE" if stat.S_ISCHR(path.stat().st_mode) else "NOT_CHARACTER_DEVICE"
    except FileNotFoundError:
        return "ABSENT"
    except OSError:
        return "UNKNOWN"


def run_check(binary, timeout=TIME_LIMIT):
    # Read at most one byte beyond the bound. Do not inherit runner credentials.
    data = bytearray()
    deadline = time.monotonic() + timeout
    completed = False
    try:
        proc = subprocess.Popen([str(binary), "-accel-check"], stdin=subprocess.DEVNULL,
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, start_new_session=True,
                                env={"PATH": os.defpath, "LC_ALL": "C", "ANDROID_HOME": str(binary.parents[1])})
    except OSError:
        return "START_FAILED", None, b""
    try:
        with proc.stdout, selectors.DefaultSelector() as streams:
            streams.register(proc.stdout, selectors.EVENT_READ)
            while True:
                remaining = deadline - time.monotonic()
                if remaining <= 0 or not streams.select(remaining):
                    return "TIMEOUT", None, bytes(data)
                chunk = os.read(proc.stdout.fileno(), OUTPUT_LIMIT + 1 - len(data))
                if not chunk:
                    break
                data.extend(chunk)
                if len(data) > OUTPUT_LIMIT:
                    return "OUTPUT_LIMIT", None, bytes(data[:OUTPUT_LIMIT])
        code = proc.wait(timeout=max(0, deadline - time.monotonic()))
        completed = True
        return "COMPLETED", code, bytes(data)
    except subprocess.TimeoutExpired:
        return "TIMEOUT", None, bytes(data)
    finally:
        if not completed:
            try:
                os.killpg(proc.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
        proc.wait()


def observation(binary, device=Path("/dev/kvm"), timeout=TIME_LIMIT):
    presence = device_presence(device)
    state, code, data = run_check(binary, timeout)
    raw = data.decode("utf-8", errors="replace")
    lines = raw.strip().splitlines()
    # SDKs may preface the protocol with informational lines. A conflicting accelerator
    # claim, second result block or incomplete/negative Linux result cannot qualify.
    if lines[-1:] == ["accel"]:
        lines.pop()
    prefix = lines[:-3]
    usable = (state == "COMPLETED" and code == 0 and lines[-3:-1] == ["accel:", "0"]
              and re.fullmatch(r"KVM \(version [0-9]+\) is installed and usable\.", lines[-1]) is not None
              and all(re.match(r"INFO\s*\|", line) and not re.search(r"kvm|accel|hypervisor", line, re.I)
                      for line in prefix))
    return {"sdkEmulator": str(binary), "devicePresence": presence, "probe": state, "exitCode": code,
            "rawOutput": raw, "hostKvmCapability": "USABLE" if usable else "NOT_EVIDENCED"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    identity = context()
    job = os.environ["GITHUB_JOB"]
    if (job != "visual-api35" or os.environ.get("EG_VISUAL_SCENARIO") != "catalog"
            or os.environ.get("EG_VISUAL_PAIRED") != "true"):
        raise ValueError("Expected the paired catalog job")
    sdk = Path(os.environ["ANDROID_HOME"])
    if not sdk.is_absolute():
        raise ValueError("ANDROID_HOME must be the absolute SDK path")
    report = {"format": "eg-host-kvm-capability-v1", **identity, "job": job, "scenario": "catalog",
              "runAttempt": positive_id(os.environ["GITHUB_RUN_ATTEMPT"]),
              **observation(sdk / "emulator" / "emulator")}
    args.output.parent.mkdir(parents=True, exist_ok=True)
    pending = args.output.with_suffix(args.output.suffix + ".tmp")
    pending.write_text(json.dumps(report, indent=2) + "\n")
    pending.replace(args.output)


if __name__ == "__main__":
    main()
