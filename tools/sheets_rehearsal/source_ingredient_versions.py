"""Check the two version references of synthetic ingredient rows under the reviewed source headers."""

import json

if __package__:
    from .rehearse import load_source_headers
    from .source_event_links import source_keys
else:
    from rehearse import load_source_headers
    from source_event_links import source_keys


def check_source_ingredient_versions(sheets):
    headers = load_source_headers()
    recipes, unused_recipes = source_keys(
        sheets, headers, "Rezepte", ("Rezept_Version_ID",), ("Rezept_Version_ID",))
    articles, unused_articles = source_keys(
        sheets, headers, "Artikel", ("Artikel_Version_ID",), ("Artikel_Version_ID",))
    ingredients, unused_ingredients = source_keys(
        sheets, headers, "Zutaten", ("Zutaten_ID", "Rezept_Version_ID", "Artikel_Version_ID"), ("Zutaten_ID",))
    recipe_versions = {key for (key,) in recipes}
    article_versions = {key for (key,) in articles}
    for _, recipe, article in ingredients:
        if recipe not in recipe_versions:
            raise ValueError("Zutaten.Rezept_Version_ID: reference absent from Rezepte")
        if article not in article_versions:
            raise ValueError("Zutaten.Artikel_Version_ID: reference absent from Artikel")
    return {
        "source_recipe_versions": len(recipes),
        "source_article_versions": len(articles),
        "linked_ingredients": len(ingredients),
        "uninterpreted_nonempty_cells": {"Rezepte": unused_recipes, "Artikel": unused_articles,
                                        "Zutaten": unused_ingredients},
    }


def example_ingredient_versions():
    headers = load_source_headers()
    rows = {
        "Rezepte": [{"Rezept_Version_ID": "01"}, {"Rezept_Version_ID": "shared"}],
        "Artikel": [{"Artikel_Version_ID": "1"}, {"Artikel_Version_ID": "shared"}],
        "Zutaten": [{"Zutaten_ID": "synthetic-line-1", "Rezept_Version_ID": "01", "Artikel_Version_ID": "1"},
                    {"Zutaten_ID": "synthetic-line-2", "Rezept_Version_ID": "shared", "Artikel_Version_ID": "shared"}],
    }
    return {sheet: {"headers": headers[sheet], "rows": [[row.get(k) for k in headers[sheet]] for row in records]}
            for sheet, records in rows.items()}


if __name__ == "__main__":
    print(json.dumps(check_source_ingredient_versions(example_ingredient_versions()), ensure_ascii=False, indent=2))
