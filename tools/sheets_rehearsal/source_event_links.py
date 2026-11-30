"""Read-only cross-sheet checks on synthetic event and receipt-position cells."""

from collections import Counter
import hashlib
import json
import math


def check_source_event_links(sheets, headers):
    """Match opaque source keys only. No source code or free text enters a Room row or diagnostic."""
    if not isinstance(sheets, dict):
        raise ValueError("Expected synthetic worksheets")
    identities = {}
    links = Counter()
    unused_cells = {}
    for sheet, keys, unresolved in (
        ("Vorgaenge", ("Vorgang_ID",), ("Typ", "Status", "Wirksam", "Duplikat", "Bezug_ID")),
        ("Bonpositionen", ("Position_ID", "Vorgang_ID"), ("Zuordnung_Status", "Buchungsstatus", "Belegdatum_Status",
                                          "Konflikt", "Bewegung_ID")),
    ):
        key = keys[0]
        payload = sheets.get(sheet)
        fields = headers[sheet]
        if (not isinstance(payload, dict) or set(payload) != {"headers", "rows"}
                or payload["headers"] != fields or not isinstance(payload["rows"], list)):
            raise ValueError(f"{sheet}: expected verified ordered headers and synthetic rows")
        seen = set()
        unused = {field: 0 for field in fields if field not in keys}
        for cells in payload["rows"]:
            if (not isinstance(cells, list) or len(cells) != len(fields)
                    or any(not isinstance(v, (str, int, float, type(None)))
                           or isinstance(v, float) and not math.isfinite(v) for v in cells)):
                raise ValueError(f"{sheet}: invalid synthetic cells")
            row = dict(zip(fields, cells))
            for field in unresolved:
                if row[field] not in (None, ""):
                    raise ValueError(f"{sheet}.{field}: unresolved source semantics")
            for field in unused:
                if row[field] not in (None, ""):
                    unused[field] += 1
            for field in keys:
                value = row[field]
                if not isinstance(value, str) or not value or value != value.strip():
                    raise ValueError(f"{sheet}.{field}: missing or invalid source key")
            if row[key] in seen:
                raise ValueError(f"{sheet}.{key}: duplicate source key")
            seen.add(row[key])
            if sheet == "Bonpositionen":
                if row["Vorgang_ID"] not in identities["Vorgaenge"]:
                    raise ValueError("Bonpositionen.Vorgang_ID: unresolved source event reference")
                links[row["Vorgang_ID"]] += 1
        identities[sheet] = seen
        unused_cells[sheet] = unused
    canonical = json.dumps(headers, sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    return {
        "source_headers_sha256": hashlib.sha256(canonical).hexdigest(),
        "source_reference": "Bonpositionen.Vorgang_ID -> Vorgaenge.Vorgang_ID",
        "position_key": "Bonpositionen.Position_ID",
        "linked_positions": len(identities["Bonpositionen"]),
        "referenced_events": len(links),
        "unreferenced_events": len(identities["Vorgaenge"]) - len(links),
        "events_with_multiple_positions": sum(count > 1 for count in links.values()),
        "uninterpreted_nonempty_cells": unused_cells,
    }


def example_event_sheets(headers):
    """Fixed artificial input for the optional CLI example."""
    records = {
        "Vorgaenge": [{"Vorgang_ID": "synthetic-event-A"}, {"Vorgang_ID": "synthetic-event-B"}],
        "Bonpositionen": [{"Position_ID": "synthetic-line-1", "Vorgang_ID": "synthetic-event-A"},
                         {"Position_ID": "synthetic-line-2", "Vorgang_ID": "synthetic-event-A"}],
    }
    return {name: {"headers": headers[name], "rows": [[row.get(k) for k in headers[name]] for row in rows]}
            for name, rows in records.items()}
