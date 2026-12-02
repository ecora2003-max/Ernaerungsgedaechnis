"""Check explicit article-version and storage references on synthetic batch rows."""

import json

if __package__:
    from .rehearse import load_source_headers
    from .source_event_links import source_keys
else:
    from rehearse import load_source_headers
    from source_event_links import source_keys


def check_source_batch_references(sheets):
    headers = load_source_headers()
    articles, unused_articles = source_keys(
        sheets, headers, "Artikel", ("Artikel_Version_ID",), ("Artikel_Version_ID",))
    locations, unused_locations = source_keys(sheets, headers, "Lager", ("Lager_ID",), ("Lager_ID",))
    batches, unused_batches = source_keys(
        sheets, headers, "Chargen", ("Charge_ID", "Artikel_Version_ID", "Lager_ID"), ("Charge_ID",),
        optional_keys=("Artikel_Version_ID", "Lager_ID"))

    article_versions = {key for (key,) in articles}
    location_ids = {key for (key,) in locations}
    article_links = [article for _, article, _ in batches if article]
    location_links = [location for _, _, location in batches if location]
    if not set(article_links) <= article_versions:
        raise ValueError("Chargen.Artikel_Version_ID: reference absent from Artikel")
    if not set(location_links) <= location_ids:
        raise ValueError("Chargen.Lager_ID: reference absent from Lager")
    return {
        "source_article_versions": len(articles),
        "source_storage_locations": len(locations),
        "source_batches": len(batches),
        "batches_with_article_reference": len(article_links),
        "blank_article_references": len(batches) - len(article_links),
        "batches_with_storage_reference": len(location_links),
        "blank_storage_references": len(batches) - len(location_links),
        "uninterpreted_nonempty_cells": {
            "Artikel": unused_articles, "Lager": unused_locations, "Chargen": unused_batches,
        },
    }


def example_batch_references():
    headers = load_source_headers()
    rows = {
        "Artikel": [{"Artikel_Version_ID": "01", "Name": "synthetic article"},
                    {"Artikel_Version_ID": "1", "Name": "synthetic article"}],
        "Lager": [{"Lager_ID": "1", "Name": "synthetic location"},
                  {"Lager_ID": "001", "Name": "synthetic location"}],
        "Chargen": [{"Charge_ID": "synthetic-batch-a", "Artikel_Version_ID": "01", "Lager_ID": "001"},
                    {"Charge_ID": "synthetic-batch-b", "Artikel_Version_ID": "1", "Lager_ID": "1"},
                    {"Charge_ID": "synthetic-batch-c", "Artikel_Version_ID": "01", "Lager_ID": ""},
                    {"Charge_ID": "synthetic-batch-d", "Lager_ID": "001", "Bestand": 0, "Freigabe": False}],
    }
    return {sheet: {"headers": headers[sheet], "rows": [[row.get(key) for key in headers[sheet]] for row in records]}
            for sheet, records in rows.items()}


if __name__ == "__main__":
    print(json.dumps(check_source_batch_references(example_batch_references()), ensure_ascii=False, indent=2))
