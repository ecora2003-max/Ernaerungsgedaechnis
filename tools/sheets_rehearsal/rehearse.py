"""Rehearse a synthetic catalogue projection against Room 20, always in memory."""

import json
import sqlite3
from contextlib import closing
from datetime import date
from pathlib import Path

HERE = Path(__file__).resolve().parent
SCHEMA = HERE.parents[1] / "app/schemas/de.ernaehrung.demo.data.local.FoodDatabase/20.json"
SHEETS = (
    "Profil", "Tage", "Gewicht", "Aktivitaet", "Verzehr", "Artikel", "Rezepte", "Zutaten",
    "Chargen", "Bewegungen", "Lager", "Plan", "Bedarf", "Einkauf", "Preise", "Budget",
    "Kalibrierung", "Vorgaenge", "Produktalias", "Bonpositionen", "Dashboard", "Anleitung", "Tests",
)
# These are columns of our fixture, not column names attested for the live spreadsheet.
FIELDS = {
    "Artikel": "product_key version_key revision label barcode base_unit pack_milliunits basis_milliunits created_at recorded_at reason".split(),
    "Produktalias": "key product_key version_key label barcode recorded_at".split(),
    "Preise": "key version_key observed_on currency cents".split(),
}
TARGETS = ("products", "product_versions", "product_aliases", "price_observations")
MAX_AMOUNT = 1_000_000_000_000  # Amounts.MAX and Money.MAX_CENTS


def reject_duplicate_fields(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"Duplicate JSON key: {key}")
        result[key] = value
    return result


def load_fixture():
    return json.loads((HERE / "fixture.json").read_text(encoding="utf-8"), object_pairs_hook=reject_duplicate_fields)


def validate_inventory(fixture):
    if set(fixture) != {"format", "schema_version", "sheets"} or (
        fixture["format"], fixture["schema_version"]
    ) != ("EG synthetic rehearsal 1", "1.1.0"):
        raise ValueError("Expected synthetic rehearsal format 1 and source version 1.1.0")
    sheets = fixture["sheets"]
    if not isinstance(sheets, dict) or set(sheets) != set(SHEETS):
        raise ValueError("Expected the exact 23-sheet inventory from section 25.1")
    for sheet, rows in sheets.items():
        if not isinstance(rows, list):
            raise ValueError(f"{sheet}: expected rows")
        if sheet not in FIELDS and rows:
            raise ValueError(f"{sheet}: populated sheet has no projection")
        seen = set()
        for row in rows:
            if not isinstance(row, dict) or set(row) != set(FIELDS[sheet]):
                raise ValueError(f"{sheet}: wrong synthetic columns")
            key = identifier(row["version_key" if sheet == "Artikel" else "key"])
            if key in seen:
                raise ValueError(f"{sheet}: duplicate row key {key}")
            seen.add(key)


def identifier(value):
    if not isinstance(value, str) or not value or value != value.strip():
        raise ValueError(f"Expected a nonblank, unpadded string: {value!r}")
    return value


def integer(value, lo, hi):
    if type(value) is not int or not lo <= value <= hi:
        raise ValueError(f"Expected integer in [{lo}, {hi}]: {value!r}")
    return value


def timestamp(value):
    return integer(value, 0, 2**63 - 1)


def create_schema(db):
    schema = json.loads(SCHEMA.read_text(encoding="utf-8"))["database"]
    if schema["version"] != 20:
        raise ValueError("Expected exported Room schema 20")
    db.execute("PRAGMA foreign_keys = ON")
    for entity in schema["entities"]:
        name = entity["tableName"]
        for statement in [entity, *entity.get("indices", [])]:
            db.execute(statement["createSql"].replace("${TABLE_NAME}", name))
    for view in schema["views"]:
        db.execute(view["createSql"].replace("${VIEW_NAME}", view["viewName"]))
    for statement in schema["setupQueries"]:
        db.execute(statement)


def stage_row(db, table, **row):
    # Only our mappings supply SQL identifiers. All values from the fixture are parameters.
    columns = ", ".join(row)
    current = db.execute(f"SELECT {columns} FROM {table} WHERE id = ?", (row["id"],)).fetchone()
    if current is None:
        placeholders = ", ".join("?" for _ in row)
        db.execute(f"INSERT INTO {table} ({columns}) VALUES ({placeholders})", tuple(row.values()))
    elif current != tuple(row.values()):
        raise ValueError(f"{table}: conflicting values for key {row['id']}")


def stage(db, sheets):
    provenance = {"source": "DEMO", "quality": "UNKNOWN"}
    for row in sheets["Artikel"]:
        product_id = identifier(row["product_key"])
        created, recorded = timestamp(row["created_at"]), timestamp(row["recorded_at"])
        if recorded < created or row["base_unit"] not in ("GRAM", "MILLILITRE", "PORTION"):
            raise ValueError("Invalid synthetic article chronology or base unit")
        stage_row(db, "products", id=product_id, createdAt=created)
        pack = row["pack_milliunits"]
        stage_row(db, "product_versions", id=row["version_key"], productId=product_id,
                  revision=integer(row["revision"], 1, 2**31 - 1), name=identifier(row["label"]),
                  barcode=None if row["barcode"] is None else identifier(row["barcode"]),
                  baseUnit=row["base_unit"], packageAmount=None if pack is None else integer(pack, 1, MAX_AMOUNT),
                  nutritionBasis=integer(row["basis_milliunits"], 1, MAX_AMOUNT),
                  recordedAt=recorded, changeReason=identifier(row["reason"]), **provenance)
    for row in sheets["Produktalias"]:
        version = row["version_key"]
        stage_row(db, "product_aliases", id=row["key"], productId=identifier(row["product_key"]),
                  versionId=None if version is None else identifier(version), text=identifier(row["label"]),
                  barcode=None if row["barcode"] is None else identifier(row["barcode"]),
                  recordedAt=timestamp(row["recorded_at"]), **provenance)
    for row in sheets["Preise"]:
        day = identifier(row["observed_on"])
        if row["currency"] != "EUR" or date.fromisoformat(day).isoformat() != day:
            raise ValueError("Expected explicit EUR and ISO observation date")
        cents = row["cents"]
        stage_row(db, "price_observations", id=row["key"], versionId=identifier(row["version_key"]),
                  observedOn=day, totalCents=None if cents is None else integer(cents, 0, MAX_AMOUNT),
                  currency="EUR", **provenance)


def check_projection(db, sheets):
    expected_counts = (
        len({row["product_key"] for row in sheets["Artikel"]}), len(sheets["Artikel"]),
        len(sheets["Produktalias"]), len(sheets["Preise"]),
    )
    counts = {table: db.execute(f"SELECT COUNT(*) FROM {table}").fetchone()[0] for table in TARGETS}
    if tuple(counts.values()) != expected_counts or db.execute("PRAGMA foreign_key_check").fetchall():
        raise ValueError("Row-count or foreign-key reconciliation failed")
    known = [row["cents"] for row in sheets["Preise"] if row["cents"] is not None]
    known_count, cents = db.execute("SELECT COUNT(totalCents), SUM(totalCents) FROM price_observations").fetchone()
    if (known_count, cents) != (len(known), sum(known) if known else None):
        raise ValueError("Price-cent reconciliation failed")
    return {"target_rows": counts, "known_prices": known_count, "unknown_prices": len(sheets["Preise"]) - known_count,
            "known_price_cents_checksum": cents}


def snapshot(db):
    tables = db.execute("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name")
    return {
        name: db.execute(f'SELECT rowid, * FROM "{name}" ORDER BY rowid').fetchall()
        for (name,) in tables
    }


def rehearse(db, fixture):
    """Use only the disposable, empty target created by main or the tests."""
    validate_inventory(fixture)
    sheets = fixture["sheets"]
    before = snapshot(db)
    db.execute("SAVEPOINT rehearsal")
    try:
        start_changes = db.total_changes
        stage(db, sheets)
        report = check_projection(db, sheets)
        first = snapshot(db)
        for name in before.keys() - set(TARGETS):
            if first[name] != before[name]:
                raise ValueError(f"Unexpected change outside catalogue projection: {name}")
        inserted_rows = sum(len(first[table]) - len(before[table]) for table in TARGETS)
        if db.total_changes - start_changes != inserted_rows:
            raise ValueError("Unexpected additional writes during staging")
        changes = db.total_changes
        stage(db, sheets)
        if db.total_changes != changes or snapshot(db) != first:
            raise ValueError("Identical replay changed staged data")
    finally:
        db.execute("ROLLBACK TO rehearsal")
        db.execute("RELEASE rehearsal")
        if snapshot(db) != before:
            raise RuntimeError("Rollback failed to restore the initial database")
    return {
        "format": fixture["format"], "source_schema": fixture["schema_version"], "room_schema": 20,
        "sheets": {sheet: {"rows": len(sheets[sheet]), "mapped": sheet in FIELDS} for sheet in SHEETS},
        **report, "replay_writes": 0, "rollback_verified": True,
    }


def main():
    with closing(sqlite3.connect(":memory:")) as db:
        create_schema(db)
        print(json.dumps(rehearse(db, load_fixture()), ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
