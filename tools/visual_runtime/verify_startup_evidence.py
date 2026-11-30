"""Fail closed if an explicitly requested startup trace was silently omitted."""
import argparse
import hashlib
import json
from pathlib import Path
import re

from startup_diagnostic import cold_trace_evidence, platform_times


def verify(directory: Path, requested: str) -> None:
    if requested not in ("true", "false"):
        raise ValueError("Expected an explicit startup-trace request flag")
    report = json.loads((directory / "startup.json").read_text())
    if report.get("status") != "LAUNCHES_MEASURED":
        raise ValueError("Incomplete launcher measurements")
    trace = report.get("coldStartTrace")
    if requested == "false":
        if trace is not None or (directory / "cold-start.pftrace").exists():
            raise ValueError("Unexpected trace in non-trace run")
        return
    if not isinstance(trace, dict) or trace.get("status") != "TRACE_RECORDED":
        raise ValueError("Requested cold-start trace evidence absent or incomplete")
    data = (directory / "cold-start.pftrace").read_bytes()
    if not data or trace.get("bytes") != len(data) or trace.get("sha256") != hashlib.sha256(data).hexdigest():
        raise ValueError("Requested cold-start trace bytes do not match the diagnostic report")
    # Repeat the independent parser against the actual trace; status, digest
    # and self-reported counters alone would also accept an unrelated trace.
    nonce, pid, system = (trace.get(k) for k in ("markerId", "pidAfter", "systemServerPid"))
    if not isinstance(nonce, str) or not re.fullmatch(r"[0-9a-f]{32}", nonce):
        raise ValueError("Missing cold trace marker identity")
    if any(not isinstance(p, str) or not re.fullmatch(r"[1-9]\d*", p) for p in (pid, system)):
        raise ValueError("Missing traced app or system-server process identity")
    raw = cold_trace_evidence(data, nonce, pid, system)
    if any(trace.get(key) != value for key, value in raw.items()):
        raise ValueError("Cold trace measurements differ from raw Perfetto evidence")
    timing = platform_times((directory / "cold-trace-am-start.txt").read_text(), "COLD")
    if trace.get("platform") != timing:
        raise ValueError("Requested cold-start activity evidence differs from report")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("requested", choices=("true", "false"))
    args = parser.parse_args()
    verify(args.directory, args.requested)


if __name__ == "__main__":
    main()
