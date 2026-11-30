#!/usr/bin/env python3
"""Fail-closed audit of this exact CI run's JUnit XML, not cached reports.

No network, user data, or Android device. This is a report verifier, not a test
substitute; instrumented Android tests remain a separate acceptance gate.
"""
import argparse
from pathlib import Path
import re
import xml.etree.ElementTree as ET


MIN_HOST_CASES = 1119  # exact #332 historical host suite, independently inventoried
BASELINE = Path(__file__).with_name("host_junit_required_332.tsv")
SCHEMA21_REQUIRED = Path(__file__).with_name("host_junit_required_schema21.tsv")


def required_baseline() -> set[tuple[str, str]]:
    data = [line.split("\t") for line in BASELINE.read_text().splitlines() if not line.startswith("#")]
    if len(data) != MIN_HOST_CASES or any(len(row) != 2 or not all(v and v.strip() == v for v in row) for row in data):
        raise ValueError("invalid original host-test baseline")
    ids = {tuple(row) for row in data}
    if len(ids) != MIN_HOST_CASES:
        raise ValueError("duplicate original host-test baseline identities")
    return ids


def required_host_cases(target_schema: int) -> set[tuple[str, str]]:
    original = required_baseline()
    if target_schema < 21:
        return original
    data = [line.split("\t") for line in SCHEMA21_REQUIRED.read_text().splitlines() if not line.startswith("#")]
    if len(data) != 33 or any(len(row) != 2 or not all(v and v.strip() == v for v in row) for row in data):
        raise ValueError("invalid schema21 mandatory host-test identities")
    new = {tuple(row) for row in data}
    if len(new) != 33 or original & new:
        raise ValueError("duplicate schema21 mandatory host-test identities")
    return original | new


def audit(directory: Path, target_schema: int, required: set | None = None) -> dict:
    required = required_host_cases(target_schema) if required is None else required
    files = sorted(directory.glob("TEST-*.xml"))
    if not files:
        raise ValueError("no current JUnit XML reports found")
    counts = {"tests": 0, "failures": 0, "errors": 0, "skipped": 0}
    identities = set()
    migrations = set()
    for file in files:
        root = ET.parse(file).getroot()
        if root.tag != "testsuite":
            raise ValueError(f"unexpected JUnit root in {file.name}: {root.tag}")
        suite = root.get("name")
        if not suite or suite.strip() != suite or file.name != f"TEST-{suite}.xml":
            raise ValueError(f"empty or mismatched JUnit suite identity in {file.name}")
        if any(node.tag not in ("properties", "testcase", "system-out", "system-err") for node in root):
            raise ValueError(f"unexpected or nested JUnit suite content in {file.name}")
        for child in root:
            if child.tag == "properties":
                if any(prop.tag != "property" or len(prop) for prop in child):
                    raise ValueError(f"unexpected JUnit properties in {file.name}")
            elif child.tag != "testcase" and len(child):
                raise ValueError(f"nested JUnit output in {file.name}")
        nodes = root.findall("testcase")
        observed = {"tests": len(nodes), "failures": 0, "errors": 0, "skipped": 0}
        for node in nodes:
            identity = (node.get("classname"), node.get("name"))
            if (not all(v and v.strip() == v for v in identity) or identity[0] != suite
                    or identity in identities):
                raise ValueError(f"empty, mismatched or duplicate JUnit identity in {file.name}: {identity}")
            if any(child.tag not in ("failure", "error", "skipped", "system-out", "system-err")
                   or len(child) for child in node):
                raise ValueError(f"unexpected testcase content: {identity}")
            identities.add(identity)
            outcome_fields = {"failure": "failures", "error": "errors", "skipped": "skipped"}
            result = [outcome_fields[child.tag] for child in node if child.tag in outcome_fields]
            if len(result) > 1:
                raise ValueError(f"conflicting testcase outcomes: {identity}")
            if result:
                observed[result[0]] += 1
            if identity[0] == "de.ernaehrung.demo.DatabaseMigrationTest":
                match = re.match(r"^upgradeFromPublishedV([1-9][0-9]*)(?:[A-Z]|$)", identity[1])
                if match:
                    version = int(match.group(1))
                    if version in migrations:
                        raise ValueError(f"duplicate published migration V{version}")
                    migrations.add(version)
        for field in counts:
            if int(root.attrib.get(field, "-1")) != observed[field]:
                raise ValueError(f"testcase {field} count mismatch in {file.name}")
            counts[field] += observed[field]
    print(f"JUNIT_XML: files={len(files)} tests={counts['tests']} failures={counts['failures']} "
          f"errors={counts['errors']} skipped={counts['skipped']} migrations={len(migrations)}")
    if counts["tests"] < MIN_HOST_CASES:
        raise ValueError(f"unexpected regression in host JVM test count (<{MIN_HOST_CASES})")
    expected = set(range(1, target_schema))
    if migrations != expected:
        raise ValueError(f"missing or unexpected published migration IDs for Room {target_schema}: "
                         f"missing={sorted(expected - migrations)}, unexpected={sorted(migrations - expected)}")
    if missing := required - identities:
        preview = ", ".join(f"{cls}#{method}" for cls, method in sorted(missing)[:5])
        raise ValueError(f"{len(missing)} required historical or mandatory new host identities missing: {preview}")
    if any(counts[key] for key in ("failures", "errors", "skipped")):
        raise ValueError("JVM tests failed, errored, or were skipped")
    return counts


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--target-schema", type=int, default=20)
    args = parser.parse_args()
    if args.target_schema < 2:
        parser.error("target-schema must be at least 2")
    try:
        audit(args.directory, args.target_schema)
    except (ValueError, OSError, ET.ParseError) as error:
        raise SystemExit(f"FAIL: {error}") from error
    print("JUNIT_XML_PASS: fresh unique host JVM and exact Room migration evidence")


if __name__ == "__main__":
    main()
