#!/usr/bin/env python3
"""Cheap source preflight for required Host/Native IDs; not an execution or JUnit gate."""
import argparse
from collections import defaultdict
from pathlib import Path
import re

from android_device_suite_evidence import NEUTRAL_MEAL_CASE, RECEIPT_CORRECTION_CASE, RECIPE_REPLY_CONTEXT_CASE, REQUIRED_API35_CASES, baseline_cases
from check_junit_xml import required_host_cases

# A lightweight source check for the current Kotlin JUnit4 convention, not a Kotlin parser.
# Actual compilation and matching original JUnit/Android run records remain decisive.
HIDDEN = re.compile(r'""".*?"{3,}|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*.*?\*/', re.S)
METHOD = re.compile(r'@Test\b(?:\s*\([^\n]*\))?\s*(?:(?:@\w+(?:\([^\n]*\))?)\s*)*(?:(?:public|internal|suspend)\s+)*fun\s+(\w+)\s*\(')


def visible_code(source):
    return HIDDEN.sub(lambda m: "".join("\n" if c == "\n" else " " for c in m[0]), source)


def inventory(root):
    found = defaultdict(set)
    for path in sorted(root.rglob("*.kt")):
        source = visible_code(path.read_text(encoding="utf-8"))
        package = re.search(r"^package[ \t]+([\w.]+)[ \t]*$", source, re.M)
        if package is None or not re.search(r"\bclass\s+" + re.escape(path.stem) + r"\b", source):
            continue
        identity = f"{package[1]}.{path.stem}"
        # Multiple files or classes with the same apparent name cannot establish an
        # exact identity here. The compiled runner and original reports still decide.
        found[identity].update(METHOD.findall(source))
    return {(cls, method) for cls, methods in found.items() for method in methods}


def check_inventory(label, directory, cases):
    missing = cases - inventory(directory)
    # A Kotlin parser/compiler remains the authority for unusual declaration forms.
    # Only hard-fail if a required method name is absent from all source text.
    if missing:
        raw = "\n".join(p.read_text(encoding="utf-8") for p in directory.rglob("*.kt"))
        absent = {(cls, method) for cls, method in missing
                  if not re.search(r"\b" + re.escape(method) + r"\b", raw)}
        if absent:
            raise ValueError(f"{label} required source names absent: " +
                             ", ".join(f"{cls}#{method}" for cls, method in sorted(absent)[:10]))
        print(f"STATIC_SOURCE_PREFLIGHT {label}: {len(missing)} declaration shapes uncertain; "
              "defer exact identities to the original test gate")
    print(f"STATIC_SOURCE_PREFLIGHT {label}: {len(cases)-len(missing)}/{len(cases)} "
          "declaration-like names observed; no compilation or execution claim")


def check(root, target_schema):
    native = {tuple(case.split("#", 1)) for case in REQUIRED_API35_CASES | baseline_cases(26) | {NEUTRAL_MEAL_CASE, RECEIPT_CORRECTION_CASE, RECIPE_REPLY_CONTEXT_CASE}}
    required = (
        ("Host", root / "app/src/test/java", required_host_cases(target_schema)),
        ("Native", root / "app/src/androidTest/java", native),
    )
    for label, directory, cases in required:
        check_inventory(label, directory, cases)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--target-schema", type=int, default=21)
    args = parser.parse_args()
    try:
        check(args.root, args.target_schema)
    except (OSError, ValueError) as error:
        raise SystemExit(str(error)) from error
