"""Read-only cross-sheet checks on synthetic event and receipt-position cells."""

from collections import Counter
import hashlib
import json
import math


def source_keys(sheets, headers, sheet, keys, identity_fields, unresolved=(), optional_keys=()):
    """Validate a synthetic header and return only opaque key tuples and unused-cell counts."""
    if not isinstance(sheets, dict):
        raise ValueError("Expected synthetic worksheets")
    payload = sheets.get(sheet)
    fields = headers[sheet]
    if (not isinstance(payload, dict) or set(payload) != {"headers", "rows"}
            or payload["headers"] != fields or not isinstance(payload["rows"], list)):
        raise ValueError(f"{sheet}: expected verified ordered headers and synthetic rows")
    unused = {field: 0 for field in fields if field not in keys}
    seen = set()
    result = []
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
            if field in optional_keys and value in (None, ""):
                continue
            if not isinstance(value, str) or not value or value != value.strip():
                raise ValueError(f"{sheet}.{field}: missing or invalid source key")
        identity = tuple(row[field] for field in identity_fields)
        if identity in seen:
            raise ValueError(f"{sheet}.{','.join(identity_fields)}: duplicate source key")
        seen.add(identity)
        result.append(tuple(row[field] for field in keys))
    return result, unused


def check_source_event_links(sheets, headers):
    """Match opaque source keys only. No source code or free text enters a Room row or diagnostic."""
    events, unused_events = source_keys(sheets, headers, "Vorgaenge", ("Vorgang_ID",), ("Vorgang_ID",),
                                       ("Typ", "Status", "Wirksam", "Duplikat", "Bezug_ID"))
    positions, unused_positions = source_keys(
        sheets, headers, "Bonpositionen", ("Position_ID", "Vorgang_ID"), ("Position_ID",),
        ("Zuordnung_Status", "Buchungsstatus", "Belegdatum_Status", "Konflikt", "Bewegung_ID"))
    event_ids = {event_id for (event_id,) in events}
    links = Counter(event_id for _, event_id in positions)
    if not links.keys() <= event_ids:
        raise ValueError("Bonpositionen.Vorgang_ID: unresolved source event reference")
    canonical = json.dumps(headers, sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    return {
        "source_headers_sha256": hashlib.sha256(canonical).hexdigest(),
        "source_reference": "Bonpositionen.Vorgang_ID -> Vorgaenge.Vorgang_ID",
        "position_key": "Bonpositionen.Position_ID",
        "linked_positions": len(positions),
        "referenced_events": len(links),
        "unreferenced_events": len(events) - len(links),
        "events_with_multiple_positions": sum(count > 1 for count in links.values()),
        "uninterpreted_nonempty_cells": {"Vorgaenge": unused_events, "Bonpositionen": unused_positions},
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
