"""List the default AndroidJUnitRunner cases on the verified API 35 APK pair."""
import json
import re
from pathlib import Path

from android_device_suite_evidence import SuiteDevice, inspect_suite_apks
from visual_apk_provenance import digest, require, write_json


TRANSCRIPT = "apk-inventory.txt"
PROOF = "apk-inventory.json"
RUNNER = "de.ernaehrung.demo.test/de.ernaehrung.demo.SyntheticPersistenceInstrumentation"


def listed_cases(transcript):
    """Match AndroidJUnitRunner's complete, numbered start/finish event pairs."""
    fields, cases, seen = {}, [], set()
    started = None
    total = None
    lines = transcript.splitlines()
    require(lines and lines[-1] == "INSTRUMENTATION_CODE: -1" and
            sum(line.startswith("INSTRUMENTATION_CODE:") for line in lines) == 1,
            "The inventory runner did not finish normally")
    for line in lines:
        if line.startswith("INSTRUMENTATION_STATUS: "):
            name, _, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            require(name not in fields, "Duplicate inventory status field")
            fields[name] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = line.removeprefix("INSTRUMENTATION_STATUS_CODE: ")
            require(code in ("1", "0") and fields.get("id") == "AndroidJUnitRunner" and
                    re.fullmatch(r"[1-9][0-9]*", fields.get("numtests", "")) and
                    fields.get("current") == str(len(cases) + 1), "Unexpected inventory status or sequence")
            size = int(fields["numtests"])
            require(total in (None, size), "Inventory size changed during discovery")
            total = size
            cls, method = fields.get("class", ""), fields.get("test", "")
            require(re.fullmatch(r"[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)+", cls)
                    and method and method == method.strip() and "#" not in method, "Invalid inventory identity")
            case = f"{cls}#{method}"
            if code == "1":
                require(started is None and case not in seen, "Duplicate or overlapping inventory identity")
                started = case
            else:
                require(case == started, "Inventory finish does not match the started case")
                cases.append(case)
                seen.add(case)
                started = None
            fields = {}
        elif line.startswith(("INSTRUMENTATION_FAILED", "INSTRUMENTATION_ABORTED")):
            raise ValueError("Inventory instrumentation failed")
    require(total == len(cases) and not fields and started is None and cases, "Incomplete inventory")
    return set(cases)


def check_allocation(cases, allocation, required):
    classes = {name.split("#", 1)[0] for name in cases}
    require(classes == set(allocation) and required <= cases,
            "Default APK inventory and allocated or required cases differ")


def inventory_context(suite):
    return {key: suite[key] for key in ("sourceCommit", "runId", "runAttempt", "actualSdk", "serial",
                                         "adbTransportId", "subjectApkSha256", "testApkSha256")}


def collect(directory):
    suite_file = directory / "instrumentation-suite.json"
    suite = json.loads(suite_file.read_bytes())
    proof = json.loads((directory / "process-restart.json").read_bytes())
    require(proof["status"] == "PASS" and proof["suiteEvidenceSha256"] == digest(suite_file),
            "Inventory requires the completed original restart proof")
    expected = {"serial": suite["serial"], "sdk": "35", "transportId": suite["adbTransportId"]}
    device = SuiteDevice(suite["serial"], "35", expected)
    require(suite["status"] == "PASS" and suite["actualSdk"] == 35, "Expected the original API 35 suite")
    installed = {}
    for phase in ("before", "after"):
        observed = {"subjectApkSha256": suite["subjectApkSha256"], "testApkSha256": suite["testApkSha256"]}
        require(inspect_suite_apks(device, observed), "Inventory APK hashes differ from the actual suite")
        installed[phase] = {pkg: entry["installedSha256"] for pkg, entry in observed["installedApks"].items()}
        if phase == "before":
            transcript = device.command("shell", "am", "instrument", "-w", "-r", "-e", "log", "true",
                                        RUNNER, timeout=70)
            (directory / TRANSCRIPT).write_text(transcript + "\n")
    cases = listed_cases(transcript)
    write_json(directory / PROOF, {"format": "native-default-apk-inventory-v1", **inventory_context(suite),
                                  "suiteSha256": digest(suite_file), "installed": installed,
                                  "transcriptSha256": digest(directory / TRANSCRIPT), "cases": sorted(cases)})
    print(f"Listed {len(cases)} default test identities on the verified installed APK pair")


def verify(directory, suite, allocation, required):
    proof = json.loads((directory / PROOF).read_bytes())
    cases = listed_cases((directory / TRANSCRIPT).read_text())
    pair = {pkg: entry["installedSha256"] for pkg, entry in suite["installedApks"].items()}
    require(proof["format"] == "native-default-apk-inventory-v1" and
            all(proof[k] == v for k, v in inventory_context(suite).items()) and
            proof["suiteSha256"] == digest(directory / "instrumentation-suite.json") and
            proof["installed"] == {"before": pair, "after": pair} and
            proof["transcriptSha256"] == digest(directory / TRANSCRIPT) and proof["cases"] == sorted(cases),
            "Inventory proof does not match the original suite, transcript or APKs")
    check_allocation(cases, allocation, required)
    return cases


if __name__ == "__main__":
    import sys
    collect(Path(sys.argv[1]))
