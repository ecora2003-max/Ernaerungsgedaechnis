"""Read-only comparison of explicit batch, movement and consumption keys in a synthetic subset."""
if __package__:
    from .source_event_links import source_keys
else:
    from source_event_links import source_keys


def check_source_stock_links(sheets, headers):
    batches, unused_batches = source_keys(sheets, headers, "Chargen", ("Charge_ID",), ("Charge_ID",))
    movements, unused_movements = source_keys(sheets, headers, "Bewegungen",
                                              ("Bewegung_ID", "Charge_ID", "Verzehr_ID"), ("Bewegung_ID",),
                                              optional_keys=("Verzehr_ID",))
    consumptions, unused_consumptions = source_keys(sheets, headers, "Verzehr",
                                                    ("Verzehr_ID", "Bewegung_ID", "Charge_ID"), ("Verzehr_ID",))
    batch_ids = {batch_id for (batch_id,) in batches}
    movement_batches = {move_id: batch_id for move_id, batch_id, _ in movements}
    if not set(movement_batches.values()) <= batch_ids:
        raise ValueError("Bewegungen.Charge_ID: unresolved source batch")
    backlinks = {move_id: consumption_id for move_id, _, consumption_id in movements if consumption_id}
    consumption_movements = {}
    for consumption_id, move_id, batch_id in consumptions:
        if move_id not in movement_batches or batch_id not in batch_ids:
            raise ValueError("Verzehr.Bewegung_ID,Charge_ID: unresolved movement or batch")
        if movement_batches[move_id] != batch_id:
            raise ValueError("Verzehr.Charge_ID: the linked movement names a different source batch")
        if move_id in backlinks and backlinks[move_id] != consumption_id:
            raise ValueError("Bewegungen.Verzehr_ID: consumption reference is not reciprocal")
        consumption_movements[consumption_id] = move_id
    if any(consumption_movements.get(consumption_id) != move_id for move_id, consumption_id in backlinks.items()):
        raise ValueError("Bewegungen.Verzehr_ID: no reciprocal source consumption reference")
    return {
        "batches": len(batches), "movements": len(movements), "matched_consumptions": len(consumptions),
        "explicit_movement_backlinks": len(backlinks),
        "uninterpreted_nonempty_cells": {"Chargen": unused_batches, "Bewegungen": unused_movements,
                                       "Verzehr": unused_consumptions},
    }


def example_stock_sheets(headers):
    records = {
        "Chargen": [{"Charge_ID": "synthetic-lot-A"}, {"Charge_ID": "synthetic-lot-B"}],
        "Bewegungen": [{"Bewegung_ID": "synthetic-move", "Charge_ID": "synthetic-lot-B",
                        "Verzehr_ID": "synthetic-consumption"}],
        "Verzehr": [{"Verzehr_ID": "synthetic-consumption", "Bewegung_ID": "synthetic-move",
                     "Charge_ID": "synthetic-lot-B"}],
    }
    return {name: {"headers": headers[name], "rows": [[row.get(k) for k in headers[name]] for row in rows]}
            for name, rows in records.items()}
