"""Check product and optional article-version references in synthetic source aliases."""

import json

if __package__:
    from .rehearse import load_source_headers
    from .source_event_links import source_keys
else:
    from rehearse import load_source_headers
    from source_event_links import source_keys


def check_source_alias_versions(sheets):
    headers = load_source_headers()
    articles, unused_articles = source_keys(
        sheets, headers, "Artikel", ("Artikel_Version_ID", "Produkt_ID"), ("Artikel_Version_ID",))
    aliases, unused_aliases = source_keys(
        sheets, headers, "Produktalias", ("Alias_ID", "Produkt_ID", "Artikel_Version_ID"),
        ("Alias_ID",), optional_keys=("Artikel_Version_ID",))
    product_by_version = dict(articles)
    products = set(product_by_version.values())
    linked = 0
    for _, product, version in aliases:
        if product not in products:
            raise ValueError("Produktalias.Produkt_ID: reference absent from Artikel")
        if version in (None, ""):
            continue
        if product_by_version.get(version) != product:
            raise ValueError("Produktalias.Artikel_Version_ID: no matching version for this product in Artikel")
        linked += 1
    return {
        "source_products": len(products),
        "source_article_versions": len(articles),
        "aliases_with_version_id": linked,
        "aliases_without_version_id": len(aliases) - linked,
        "uninterpreted_nonempty_cells": {"Artikel": unused_articles, "Produktalias": unused_aliases},
    }


def example_alias_versions():
    headers = load_source_headers()
    rows = {
        "Artikel": [
            {"Produkt_ID": "01", "Artikel_Version_ID": "01", "Name": "synthetic-product-name"},
            {"Produkt_ID": "01", "Artikel_Version_ID": "v2", "Name": "synthetic-product-name"},
            {"Produkt_ID": "1", "Artikel_Version_ID": "1", "Name": "synthetic-product-name"},
        ],
        "Produktalias": [
            {"Alias_ID": "synthetic-A", "Produkt_ID": "01", "Artikel_Version_ID": "01"},
            {"Alias_ID": "synthetic-B", "Produkt_ID": "1", "Artikel_Version_ID": "1"},
            {"Alias_ID": "synthetic-C", "Produkt_ID": "1"},
        ],
    }
    return {sheet: {"headers": headers[sheet], "rows": [[row.get(k) for k in headers[sheet]] for row in records]}
            for sheet, records in rows.items()}


if __name__ == "__main__":
    print(json.dumps(check_source_alias_versions(example_alias_versions()), ensure_ascii=False, indent=2))
