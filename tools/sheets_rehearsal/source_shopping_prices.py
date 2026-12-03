"""Check synthetic shopping and price links, optionally against the original article-version header."""

import argparse
import json

if __package__:
    from .rehearse import load_source_headers
    from .source_event_links import source_keys
else:
    from rehearse import load_source_headers
    from source_event_links import source_keys


def check_source_shopping_prices(sheets, *, with_article_versions=False):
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
    report = {
        "source_prices": len(prices),
        "linked_positions": linked,
        "positions_without_price_id": len(positions) - linked,
        "uninterpreted_nonempty_cells": {"Preise": unused_prices, "Einkauf": unused_positions},
    }
    if with_article_versions:
        articles, unused_articles = source_keys(
            sheets, headers, "Artikel", ("Artikel_Version_ID",), ("Artikel_Version_ID",))
        versions = {version for (version,) in articles}
        if not versions.issuperset(price_versions.values()):
            raise ValueError("Preise.Artikel_Version_ID: reference absent from Artikel")
        if any(version not in versions for _, _, version in positions):
            raise ValueError("Einkauf.Artikel_Version_ID: reference absent from Artikel")
        report["source_article_versions"] = len(versions)
        report["uninterpreted_nonempty_cells"]["Artikel"] = unused_articles
    return report


def example_shopping_prices(*, with_article_versions=False):
    headers = load_source_headers()
    rows = {
        "Preise": [{"Preis_ID": "synthetic-price-A", "Artikel_Version_ID": "01"},
                   {"Preis_ID": "synthetic-price-B", "Artikel_Version_ID": "1"}],
        "Einkauf": [{"Position_ID": "synthetic-line-1", "Preis_ID": "synthetic-price-A", "Artikel_Version_ID": "01"},
                    {"Position_ID": "synthetic-line-2", "Artikel_Version_ID": "1"}],
    }
    if with_article_versions:
        rows["Artikel"] = [
            {"Artikel_Version_ID": "01", "Produkt_ID": "synthetic-product", "Name": "synthetic-name"},
            {"Artikel_Version_ID": "1", "Produkt_ID": "synthetic-product", "Name": "synthetic-name"},
        ]
    return {sheet: {"headers": headers[sheet], "rows": [[row.get(k) for k in headers[sheet]] for row in records]}
            for sheet, records in rows.items()}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--with-article-versions", action="store_true",
                        help="also check all shopping and price version IDs against the synthetic article sheet")
    args = parser.parse_args()
    sheets = example_shopping_prices(with_article_versions=args.with_article_versions)
    report = check_source_shopping_prices(sheets, with_article_versions=args.with_article_versions)
    print(json.dumps(report, ensure_ascii=False, indent=2))
