"""Read-only synthetic check for selected prices under the original shopping and price headers."""

import json

if __package__:
    from .rehearse import load_source_headers
    from .source_event_links import source_keys
else:
    from rehearse import load_source_headers
    from source_event_links import source_keys


def check_source_shopping_prices(sheets):
    headers = load_source_headers()
    prices, unused_prices = source_keys(
        sheets, headers, "Preise", ("Preis_ID", "Artikel_Version_ID"), ("Preis_ID",))
    positions, unused_positions = source_keys(
        sheets, headers, "Einkauf", ("Position_ID", "Preis_ID", "Artikel_Version_ID"),
        ("Position_ID",), optional_keys=("Preis_ID",))
    price_versions = dict(prices)
    linked = 0
    for _, price_id, version_id in positions:
        if price_id in (None, ""):
            continue
        if price_id not in price_versions:
            raise ValueError("Einkauf.Preis_ID: unresolved source price reference")
        if price_versions[price_id] != version_id:
            raise ValueError("Einkauf.Artikel_Version_ID: selected price belongs to a different version")
        linked += 1
    return {
        "source_prices": len(prices),
        "linked_positions": linked,
        "positions_without_price_id": len(positions) - linked,
        "uninterpreted_nonempty_cells": {"Preise": unused_prices, "Einkauf": unused_positions},
    }


def example_shopping_prices():
    headers = load_source_headers()
    rows = {
        "Preise": [{"Preis_ID": "synthetic-price-A", "Artikel_Version_ID": "01"},
                   {"Preis_ID": "synthetic-price-B", "Artikel_Version_ID": "1"}],
        "Einkauf": [{"Position_ID": "synthetic-line-1", "Preis_ID": "synthetic-price-A", "Artikel_Version_ID": "01"},
                    {"Position_ID": "synthetic-line-2", "Artikel_Version_ID": "1"}],
    }
    return {sheet: {"headers": headers[sheet], "rows": [[row.get(k) for k in headers[sheet]] for row in records]}
            for sheet, records in rows.items()}


if __name__ == "__main__":
    print(json.dumps(check_source_shopping_prices(example_shopping_prices()), ensure_ascii=False, indent=2))
