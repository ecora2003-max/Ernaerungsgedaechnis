#!/usr/bin/env python3
"""Check coverage of the original product plan and the repository links in its acceptance matrix."""
from pathlib import Path
import re


ROOT = Path(__file__).resolve().parents[1]
MATRIX = Path("docs/QUALITY_MATRIX.md")
PLAN = Path("docs/product/Gesamtplanung-2026-10-30.txt")
EXTENSIONS = {
    "A1", "B1", "P0", "P1-N4", "P1-N3", "P1-CL", "L-PIC", "L-KNU",
    "F-W4", "F-HC", "K01", "K02", "K03", "K04",
}
STATES = {"TEIL", "OFFEN", "DEFERRED", "VORGABE", "KONTEXT", "ABGENOMMEN"}
LINK = re.compile(r"\[[^\]]+\]\(([^)]+)\)")
GITHUB = "https://github.com/ecora2003-max/Ernaerungsgedaechnis/"
EVIDENCE = {
    "Commit": re.compile(r"commit/[0-9a-f]{40}"),
    "Actions-Lauf": re.compile(r"actions/runs/[1-9]\d*(?:/attempts/[1-9]\d*)?"),
    "Review": re.compile(r"pull/[1-9]\d*#(?:pullrequestreview-|issuecomment-|discussion_r)[1-9]\d*"),
}
CONTENTS_ENTRY = re.compile(r"^(\d+)\. (.+?)\s+(?:\.\s+){2,}\d+\s*$", re.MULTILINE)


def check(root: Path, source: str, matrix: str) -> None:
    chapters = {f"{int(number):02}": title for number, title in CONTENTS_ENTRY.findall(source)}
    if set(chapters) != {f"{number:02}" for number in range(1, 34)}:
        raise ValueError("Inhaltsverzeichnis des Originalplans: 33 Kapitel erwartet")

    seen = set()
    for line in matrix.splitlines():
        if not line.startswith("|") or line.startswith(("| ID |", "|---")):
            continue
        fields = [field.strip() for field in line.strip("|").split("|")]
        if len(fields) != 5 or not all(fields):
            raise ValueError(f"Ungültige Matrixzeile: {line}")
        entry, title, state, _, anchors = fields
        if entry in seen:
            raise ValueError(f"{entry}: doppelte ID")
        seen.add(entry)
        if entry in chapters and title != chapters[entry]:
            raise ValueError(f"{entry}: Kapiteltitel weicht vom Originalplan ab")
        if state not in STATES:
            raise ValueError(f"{entry}: unbekannter Stand {state}")
        targets = LINK.findall(anchors)
        if not any(not target.startswith("https://") for target in targets):
            raise ValueError(f"{entry}: kein lokaler Prüfanker")
        if state == "ABGENOMMEN":
            evidence = [target[len(GITHUB):] for target in targets if target.startswith(GITHUB)]
            for kind, pattern in EVIDENCE.items():
                if not any(pattern.fullmatch(path) for path in evidence):
                    raise ValueError(f"{entry}: Beleg für {kind} fehlt")

    expected = set(chapters) | EXTENSIONS
    if seen != expected:
        raise ValueError(f"Matrix-IDs: fehlend {sorted(expected - seen)}, unerwartet {sorted(seen - expected)}")

    for target in LINK.findall(matrix):
        if target.startswith("https://"):
            continue
        linked = ((root / MATRIX).parent / target).resolve()
        if not linked.is_relative_to(root) or not linked.is_file():
            raise ValueError(f"Lokaler Prüfanker fehlt oder liegt außerhalb des Repositories: {target}")


if __name__ == "__main__":
    try:
        check(ROOT, (ROOT / PLAN).read_text(encoding="utf-8"), (ROOT / MATRIX).read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        raise SystemExit(f"QUALITY_MATRIX_FAIL: {error}") from error
    print(f"QUALITY_MATRIX_PASS: 33 Produktkapitel und {len(EXTENSIONS)} Erweiterungen mit Prüfankern")
