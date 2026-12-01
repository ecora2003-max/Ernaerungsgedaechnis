"""Rehearse synthetic catalogue, recipe and storage projections on the disposable exported Room schema."""

import argparse
import json
import math
import sqlite3
from contextlib import closing
from datetime import date
from pathlib import Path

if __package__:
    from .source_event_links import check_source_event_links, example_event_sheets, source_keys
    from .source_plan_links import check_source_plan_links, example_plan_sheets
    from .source_stock_links import check_source_stock_links, example_stock_sheets
else:
    from source_event_links import check_source_event_links, example_event_sheets, source_keys
    from source_plan_links import check_source_plan_links, example_plan_sheets
    from source_stock_links import check_source_stock_links, example_stock_sheets

HERE = Path(__file__).resolve().parent
SCHEMA_DIRECTORY = HERE.parents[1] / "app/schemas/de.ernaehrung.demo.data.local.FoodDatabase"
ROOM_IDENTITIES = {20: "116f8038c5cdfc021c1a113b53022b17", 21: "d75a7e1cffeffa857724e437e5e4e96c"}
DEFAULT_ROOM_SCHEMA = 21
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
    "Rezepte": "recipe_key version_key revision label yield_milliportions steps active_minutes total_minutes meal_prep created_at recorded_at reason".split(),
    "Zutaten": "recipe_version_key position product_version_key amount_milliunits unit note".split(),
    "Lager": "key label".split(),
}
TARGETS = ("products", "product_versions", "product_aliases", "price_observations",
           "recipes", "recipe_versions", "recipe_ingredients", "storage_locations")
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


def load_source_headers():
    return json.loads((HERE / "source_headers.json").read_text(encoding="utf-8"),
                      object_pairs_hook=reject_duplicate_fields)


def adapt_storage_source(fixture):
    """Adapt only synthetic cells under the exact reviewed Lager header, without interpreting its other fields."""
    if set(fixture) != {"format", "schema_version", "sheets"} or fixture["format"] != "EG synthetic rehearsal 2":
        raise ValueError("Expected synthetic rehearsal format 2")
    sheets = fixture["sheets"]
    payload = sheets.get("Lager") if isinstance(sheets, dict) else None
    headers = load_source_headers()["Lager"]
    if (not isinstance(payload, dict) or set(payload) != {"headers", "rows"}
            or payload["headers"] != headers or not isinstance(payload["rows"], list)):
        raise ValueError("Expected exact ordered Lager headers and a synthetic row list")
    mapped = {"Lager_ID": "storage_locations.id", "Name": "storage_locations.name"}
    unused = {column: 0 for column in headers if column not in mapped}
    locations = []
    for cells in payload["rows"]:
        if not isinstance(cells, list) or len(cells) != len(headers):
            raise ValueError("Expected exactly ten synthetic Lager cells per row")
        if any(not isinstance(cell, (str, int, float, type(None))) or
               (isinstance(cell, float) and not math.isfinite(cell)) for cell in cells):
            raise ValueError("Invalid synthetic Lager cell type")
        row = dict(zip(headers, cells))
        for column in ("Status", "Konflikt"):
            if row[column] not in (None, ""):
                raise ValueError(f"Lager: unresolved {column} value")
        for column in unused:
            if row[column] not in (None, ""):
                unused[column] += 1
        locations.append({"key": identifier(row["Lager_ID"]), "label": identifier(row["Name"])})
    adapted = {**fixture, "format": "EG synthetic rehearsal 1", "sheets": {**sheets, "Lager": locations}}
    return adapted, {"mapped_columns": mapped, "unmapped_nonempty_cells": unused}


def read_source_budgets(sheets, headers):
    keys = ("Budget_ID", "Von", "Bis")
    unresolved = tuple(field for field in headers["Budget"] if field not in keys)
    rows, _ = source_keys(sheets, headers, "Budget", keys, ("Budget_ID",), unresolved)
    for _, starts_on, ends_on in rows:
        try:
            canonical_days = tuple(date.fromisoformat(day).isoformat() for day in (starts_on, ends_on))
        except ValueError:
            raise ValueError("Budget: expected valid ISO calendar dates") from None
        if canonical_days != (starts_on, ends_on) or starts_on > ends_on:
            raise ValueError("Budget: expected an ordered ISO calendar period")
    return rows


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
            if sheet == "Zutaten":
                key = (identifier(row["recipe_version_key"]), integer(row["position"], 0, 2**31 - 1))
            else:
                key = identifier(row["version_key" if sheet in ("Artikel", "Rezepte") else "key"])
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


def create_schema(db, version=DEFAULT_ROOM_SCHEMA):
    if type(version) is not int or version not in ROOM_IDENTITIES:
        raise ValueError("Expected exported Room schema 20 or 21")
    schema = json.loads((SCHEMA_DIRECTORY / f"{version}.json").read_text(encoding="utf-8"))["database"]
    if schema["version"] != version or schema["identityHash"] != ROOM_IDENTITIES[version]:
        raise ValueError("Exported Room schema identity mismatch")
    db.execute("PRAGMA foreign_keys = ON")
    for entity in schema["entities"]:
        name = entity["tableName"]
        for statement in [entity, *entity.get("indices", [])]:
            db.execute(statement["createSql"].replace("${TABLE_NAME}", name))
    for view in schema["views"]:
        db.execute(view["createSql"].replace("${VIEW_NAME}", view["viewName"]))
    for statement in schema["setupQueries"]:
        db.execute(statement)
    db.execute(f"PRAGMA user_version = {version}")


def room_schema(db):
    version, = db.execute("PRAGMA user_version").fetchone()
    identity = db.execute("SELECT identity_hash FROM room_master_table WHERE id=42").fetchone()
    if version not in ROOM_IDENTITIES or identity != (ROOM_IDENTITIES[version],):
        raise ValueError("Synthetic target schema version and Room identity must match")
    return version


def stage_row(db, table, key_fields=("id",), **row):
    # Only our mappings supply SQL identifiers. All values from the fixture are parameters.
    columns = ", ".join(row)
    predicate = " AND ".join(f"{key} = ?" for key in key_fields)
    key_values = tuple(row[key] for key in key_fields)
    current = db.execute(f"SELECT {columns} FROM {table} WHERE {predicate}", key_values).fetchone()
    if current is None:
        placeholders = ", ".join("?" for _ in row)
        db.execute(f"INSERT INTO {table} ({columns}) VALUES ({placeholders})", tuple(row.values()))
    elif current != tuple(row.values()):
        raise ValueError(f"{table}: conflicting values for key {key_values}")


def stage_budgets(db, rows):
    for budget_id, starts_on, ends_on in rows:
        stage_row(db, "budgets", id=budget_id, startsOn=starts_on, endsOn=ends_on, amountCents=None,
                  quality="UNKNOWN", label=None, currency=None, supersedesId=None, operationId=None,
                  recordedAt=None, reason=None)


def check_budget_projection(db, rows):
    expected = sorted((budget_id, starts_on, ends_on, None, "UNKNOWN", None, None, None, None, None, None)
                      for budget_id, starts_on, ends_on in rows)
    actual = db.execute("""
        SELECT id, startsOn, endsOn, amountCents, quality, label, currency,
               supersedesId, operationId, recordedAt, reason
        FROM budgets ORDER BY id
    """).fetchall()
    if actual != expected:
        raise ValueError("Budget period reconciliation failed")
    return len(actual)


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

    # Historical recipe versions must link to exact article versions, without production or stock entries.
    recipe_records = {row["version_key"]: row for row in sheets["Rezepte"]}
    products = {row["version_key"]: row for row in sheets["Artikel"]}
    grouped = {key: [] for key in recipe_records}
    for row in sheets["Zutaten"]:
        recipe_key = identifier(row["recipe_version_key"])
        product_key = identifier(row["product_version_key"])
        if recipe_key not in grouped or product_key not in products:
            raise ValueError("Orphan synthetic recipe ingredient")
        product = products[product_key]
        if row["unit"] != product["base_unit"]:
            raise ValueError("Recipe ingredient unit differs from its exact product version")
        if timestamp(product["recorded_at"]) > timestamp(recipe_records[recipe_key]["recorded_at"]):
            raise ValueError("Ingredient product version did not yet exist at recipe recording")
        grouped[recipe_key].append(row)
    for row in sheets["Rezepte"]:
        version_key = identifier(row["version_key"])
        recipe_id = identifier(row["recipe_key"])
        created, recorded = timestamp(row["created_at"]), timestamp(row["recorded_at"])
        if recorded < created or not isinstance(row["steps"], str) or type(row["meal_prep"]) is not bool:
            raise ValueError("Invalid synthetic recipe chronology or metadata")
        active, total = row["active_minutes"], row["total_minutes"]
        if active is not None:
            integer(active, 0, 2**31 - 1)
        if total is not None:
            integer(total, 0, 2**31 - 1)
        if active is not None and total is not None and active > total:
            raise ValueError("Recipe active preparation time exceeds total")
        ingredients = grouped[version_key]
        if (not ingredients or sorted(ingredient["position"] for ingredient in ingredients) != list(range(len(ingredients)))
                or len({ingredient["product_version_key"] for ingredient in ingredients}) != len(ingredients)):
            raise ValueError("Recipe ingredients require contiguous positions and distinct product versions")
        stage_row(db, "recipes", id=recipe_id, createdAt=created)
        stage_row(db, "recipe_versions", id=version_key, recipeId=recipe_id,
                  revision=integer(row["revision"], 1, 2**31 - 1), name=identifier(row["label"]),
                  yieldPortions=integer(row["yield_milliportions"], 1, MAX_AMOUNT),
                  portionWeightGrams=None, steps=row["steps"], activeMinutes=active, totalMinutes=total,
                  mealPrep=int(row["meal_prep"]), storageInstructions=None, safetySource=None,
                  quality="UNKNOWN", recordedAt=recorded, changeReason=identifier(row["reason"]))
        for ingredient in ingredients:
            amount = ingredient["amount_milliunits"]
            note = ingredient["note"]
            if note is not None and not isinstance(note, str):
                raise ValueError("Invalid recipe ingredient note")
            stage_row(db, "recipe_ingredients", key_fields=("recipeVersionId", "position"),
                      recipeVersionId=version_key, position=ingredient["position"],
                      productVersionId=ingredient["product_version_key"],
                      amount=None if amount is None else integer(amount, 1, MAX_AMOUNT),
                      unit=ingredient["unit"], note=note)

    # A name alone is not evidence that a location or its capacity was confirmed.
    for row in sheets["Lager"]:
        stage_row(db, "storage_locations", id=row["key"], name=identifier(row["label"]),
                  confirmed=0, usableCapacityMl=None, temperatureCelsius=None)


def check_projection(db, sheets):
    expected_counts = (
        len({row["product_key"] for row in sheets["Artikel"]}), len(sheets["Artikel"]),
        len(sheets["Produktalias"]), len(sheets["Preise"]),
        len({row["recipe_key"] for row in sheets["Rezepte"]}), len(sheets["Rezepte"]),
        len(sheets["Zutaten"]), len(sheets["Lager"]),
    )
    counts = {table: db.execute(f"SELECT COUNT(*) FROM {table}").fetchone()[0] for table in TARGETS}
    if tuple(counts.values()) != expected_counts or db.execute("PRAGMA foreign_key_check").fetchall():
        raise ValueError("Row-count or foreign-key reconciliation failed")
    expected_locations = sorted((row["key"], row["label"], 0, None, None) for row in sheets["Lager"])
    actual_locations = db.execute("SELECT id, name, confirmed, usableCapacityMl, temperatureCelsius "
                                  "FROM storage_locations ORDER BY id").fetchall()
    if actual_locations != expected_locations:
        raise ValueError("Unconfirmed storage location reconciliation failed")
    # The rehearsal projects complete histories. Room's unique identity/revision index
    # rejects duplicate revisions, while FoodStore and KitchenOperations append from 1.
    for table, identity in (("product_versions", "productId"), ("recipe_versions", "recipeId")):
        gap = db.execute(f"SELECT 1 FROM {table} GROUP BY {identity} "
                         "HAVING MIN(revision) <> 1 OR MAX(revision) <> COUNT(*) LIMIT 1").fetchone()
        if gap:
            raise ValueError(f"{table}: incomplete revision sequence")
    if db.execute("SELECT 1 FROM product_versions GROUP BY productId "
                  "HAVING COUNT(DISTINCT baseUnit) > 1 LIMIT 1").fetchone():
        raise ValueError("Inconsistent product base unit across revisions")
    expected_products = sorted(
        (row["version_key"], row["product_key"], row["created_at"], row["revision"], row["label"],
         row["barcode"], row["base_unit"], row["pack_milliunits"], row["basis_milliunits"],
         row["recorded_at"], row["reason"], "DEMO", "UNKNOWN")
        for row in sheets["Artikel"]
    )
    actual_products = db.execute("""
        SELECT v.id, v.productId, p.createdAt, v.revision, v.name, v.barcode, v.baseUnit,
               v.packageAmount, v.nutritionBasis, v.recordedAt, v.changeReason, v.source, v.quality
        FROM product_versions AS v JOIN products AS p ON p.id = v.productId
        ORDER BY v.id
    """).fetchall()
    if actual_products != expected_products:
        raise ValueError("Product version reconciliation failed")
    if db.execute("""
        SELECT 1 FROM recipe_versions AS current
        JOIN recipe_versions AS previous ON previous.recipeId = current.recipeId
          AND previous.revision = current.revision - 1
        WHERE current.recordedAt < previous.recordedAt LIMIT 1
    """).fetchone():
        raise ValueError("A recipe revision predates its predecessor")
    known = [row["cents"] for row in sheets["Preise"] if row["cents"] is not None]
    known_count, cents = db.execute("SELECT COUNT(totalCents), SUM(totalCents) FROM price_observations").fetchone()
    if (known_count, cents) != (len(known), sum(known) if known else None):
        raise ValueError("Price-cent reconciliation failed")
    expected_prices = sorted((row["key"], row["version_key"], row["observed_on"], row["currency"], row["cents"])
                             for row in sheets["Preise"])
    actual_prices = db.execute("SELECT id, versionId, observedOn, currency, totalCents "
                               "FROM price_observations ORDER BY id").fetchall()
    if actual_prices != expected_prices:
        raise ValueError("Price observation reconciliation failed")
    # Reconcile each historical ingredient, not just aggregate totals across incompatible units.
    expected_items = sorted((row["recipe_version_key"], row["position"], row["product_version_key"],
                             row["amount_milliunits"], row["unit"], row["note"]) for row in sheets["Zutaten"])
    actual_items = db.execute("SELECT recipeVersionId, position, productVersionId, amount, unit, note "
                              "FROM recipe_ingredients ORDER BY recipeVersionId, position").fetchall()
    if actual_items != expected_items:
        raise ValueError("Recipe ingredient version/amount reconciliation failed")
    return {"target_rows": counts, "known_prices": known_count, "unknown_prices": len(sheets["Preise"]) - known_count,
            "known_price_cents_checksum": cents,
            "known_ingredient_amounts": sum(row["amount_milliunits"] is not None for row in sheets["Zutaten"]),
            "unknown_ingredient_amounts": sum(row["amount_milliunits"] is None for row in sheets["Zutaten"])}


def snapshot(db):
    tables = db.execute("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name")
    return {
        name: db.execute(f'SELECT rowid, * FROM "{name}" ORDER BY rowid').fetchall()
        for (name,) in tables
    }


def rehearse(db, fixture):
    """Use only the disposable, empty target created by main or the tests."""
    target_version = room_schema(db)
    source_format = fixture.get("format")
    header_evidence = {}
    source_counts = {}
    budget_rows = None
    if source_format in ("EG synthetic rehearsal 3", "EG synthetic rehearsal 4", "EG synthetic rehearsal 5", "EG synthetic rehearsal 6"):
        source_sheets = fixture.get("sheets")
        headers = load_source_headers()
        header_evidence["source_event_links"] = check_source_event_links(source_sheets, headers)
        names = ("Vorgaenge", "Bonpositionen")
        if source_format in ("EG synthetic rehearsal 4", "EG synthetic rehearsal 5", "EG synthetic rehearsal 6"):
            header_evidence["source_plan_links"] = check_source_plan_links(source_sheets, headers)
            names += ("Plan", "Bedarf")
        if source_format in ("EG synthetic rehearsal 5", "EG synthetic rehearsal 6"):
            header_evidence["source_stock_links"] = check_source_stock_links(source_sheets, headers)
            names += ("Chargen", "Bewegungen", "Verzehr")
        if source_format == "EG synthetic rehearsal 6":
            budget_rows = read_source_budgets(source_sheets, headers)
            names += ("Budget",)
        source_counts = {name: len(source_sheets[name]["rows"]) for name in names}
        # Source-header sheets are validated above. Only Budget has a separate Room projection.
        fixture = {**fixture, "format": "EG synthetic rehearsal 2",
                   "sheets": {**source_sheets, **{name: [] for name in names}}}
    if fixture.get("format") == "EG synthetic rehearsal 2":
        fixture, storage_report = adapt_storage_source(fixture)
        header_evidence["source_lager"] = storage_report
    validate_inventory(fixture)
    sheets = fixture["sheets"]
    targets = TARGETS if budget_rows is None else (*TARGETS, "budgets")
    before = snapshot(db)
    db.execute("SAVEPOINT rehearsal")
    try:
        start_changes = db.total_changes
        stage(db, sheets)
        if budget_rows is not None:
            stage_budgets(db, budget_rows)
        report = check_projection(db, sheets)
        if budget_rows is not None:
            report["target_rows"]["budgets"] = check_budget_projection(db, budget_rows)
        first = snapshot(db)
        for name in before.keys() - set(targets):
            if first[name] != before[name]:
                raise ValueError(f"Unexpected change outside catalogue projection: {name}")
        inserted_rows = sum(len(first[table]) - len(before[table]) for table in targets)
        if db.total_changes - start_changes != inserted_rows:
            raise ValueError("Unexpected additional writes during staging")
        changes = db.total_changes
        stage(db, sheets)
        if budget_rows is not None:
            stage_budgets(db, budget_rows)
        if db.total_changes != changes or snapshot(db) != first:
            raise ValueError("Identical replay changed staged data")
    finally:
        db.execute("ROLLBACK TO rehearsal")
        db.execute("RELEASE rehearsal")
        if snapshot(db) != before:
            raise RuntimeError("Rollback failed to restore the initial database")
    return {
        "format": source_format, "source_schema": fixture["schema_version"], "room_schema": target_version, **header_evidence,
        "sheets": {sheet: {"rows": source_counts.get(sheet, len(sheets[sheet])),
                           "mapped": sheet in FIELDS or (sheet == "Budget" and budget_rows is not None)}
                   for sheet in SHEETS},
        **report, "replay_writes": 0, "rollback_verified": True,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-event-links", action="store_true",
                        help="also check fixed synthetic source event and receipt-position references")
    parser.add_argument("--source-plan-links", action="store_true",
                        help="also check fixed synthetic versioned plan references from demand rows")
    parser.add_argument("--source-stock-links", action="store_true",
                        help="also check explicit synthetic consumption/movement/batch references")
    parser.add_argument("--source-budget", action="store_true",
                        help="also stage a fixed synthetic budget period with no amount or confirmation")
    parser.add_argument("--room-schema", choices=sorted(ROOM_IDENTITIES), type=int, default=DEFAULT_ROOM_SCHEMA,
                        help="use the exact exported schema (default current Room 21)")
    options = parser.parse_args()
    fixture = load_fixture()
    if options.source_event_links or options.source_plan_links or options.source_stock_links or options.source_budget:
        headers = load_source_headers()
        fixture["format"] = "EG synthetic rehearsal 3"
        fixture["sheets"].update(example_event_sheets(headers))
        if options.source_plan_links or options.source_stock_links or options.source_budget:
            fixture["format"] = "EG synthetic rehearsal 4"
            fixture["sheets"].update(example_plan_sheets(headers))
        if options.source_stock_links or options.source_budget:
            fixture["format"] = "EG synthetic rehearsal 5"
            fixture["sheets"].update(example_stock_sheets(headers))
        if options.source_budget:
            fixture["format"] = "EG synthetic rehearsal 6"
            columns = headers["Budget"]
            record = {"Budget_ID": "synthetic-budget", "Von": "2024-02-29", "Bis": "2024-03-01"}
            fixture["sheets"]["Budget"] = {"headers": columns, "rows": [[record.get(column) for column in columns]]}
    with closing(sqlite3.connect(":memory:")) as db:
        create_schema(db, options.room_schema)
        print(json.dumps(rehearse(db, fixture), ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
