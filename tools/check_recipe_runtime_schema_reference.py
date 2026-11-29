#!/usr/bin/env python3
"""Verify shared Android recipe-import vectors against the five-type v1 schema."""
import hashlib
import json
import sys
from pathlib import Path
from jsonschema import Draft202012Validator, FormatChecker

PIN = "bedde4677342817fe6b883962c8dfbbd60100072"


def main(schema_path, cases_path):
    blob = Path(schema_path).read_bytes()
    header = f"blob {len(blob)}\0".encode("ascii")
    if hashlib.sha1(header + blob).hexdigest() != PIN:
        raise ValueError("Unexpected v1 schema blob")
    schema = json.loads(blob)
    Draft202012Validator.check_schema(schema)
    checker = FormatChecker()
    missing_formats = {"date", "date-time", "uri"} - checker.checkers.keys()
    if missing_formats:
        raise RuntimeError(f"Install jsonschema[format] for {', '.join(sorted(missing_formats))}")
    validator = Draft202012Validator(schema, format_checker=checker)
    counts = {True: 0, False: 0}
    valid_message_types = set()
    invalid_recipe_count = 0
    for line in Path(cases_path).read_text(encoding="utf-8").splitlines():
        case = json.loads(line)
        expected = case["valid"]
        # The same vectors run through Kotlin's recipe-only gate. Other valid
        # interchange messages must pass the envelope and fail recipe import.
        expected_schema = case.get("schemaValid", expected)
        if type(expected) is not bool or type(expected_schema) is not bool:
            raise ValueError(f"{case['name']}: expected boolean verdicts")
        message = case["message"]
        schema_valid = validator.is_valid(message)
        if schema_valid != expected_schema:
            raise ValueError(f"{case['name']}: schema verdict was {schema_valid}")
        if schema_valid:
            valid_message_types.add(message["messageType"])
        elif isinstance(message, dict) and message.get("messageType") == "recipe.draft":
            invalid_recipe_count += 1
        accepted = schema_valid and message["messageType"] == "recipe.draft"
        if accepted != expected:
            raise ValueError(f"{case['name']}: recipe-import verdict was {accepted}")
        counts[expected] += 1
    missing_types = set(schema["properties"]["messageType"]["enum"]) - valid_message_types
    if missing_types:
        raise ValueError(f"Missing schema-valid vectors for {', '.join(sorted(missing_types))}")
    if invalid_recipe_count == 0:
        raise ValueError("Missing schema-invalid recipe.draft vector")
    print(f"RECIPE_RUNTIME_SCHEMA_PARITY_PASS: {sum(counts.values())} vectors "
          f"({counts[True]} recipe imports accepted / {counts[False]} rejected)")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("usage: check_recipe_runtime_schema_reference.py schema.json cases.jsonl")
    main(*sys.argv[1:])
