# Laufender Arbeitsstand

Geprüfter Ausgangspunkt am 29.11.2026 ist Main [`601c2c6`](https://github.com/ecora2003-max/Ernaerungsgedaechnis/commit/601c2c6952620950c1fe0bdac39bd70751141409). Vor der nächsten Änderung Main, [offene PRs](https://github.com/ecora2003-max/Ernaerungsgedaechnis/pulls) und Tests des jeweiligen Heads prüfen.

| Bereich | Beobachtet | Nächster Schritt |
| --- | --- | --- |
| P0 · Angebote und Preise | [#315](https://github.com/ecora2003-max/Ernaerungsgedaechnis/pull/315) integriert. Acht positive Quellenprofile bei sieben Händlern. Die neunte Geräteprüfung bestätigt die Netto-Ablehnung. ALDI-Kettenlisten, Filialangebote und gezielte Produktsuchen haben unterschiedliche Geltungsbereiche. | Pro realem Markt fehlende reguläre Preise, Gültigkeit und bestätigte Artikel-/Gebindezuordnung prüfen. Den jeweils erreichten Umfang anzeigen. |
| P1 · Rezept-KI | Nano 4 Fast, Nano 3 und Gemini Cloud sind in der App wählbar. [#316](https://github.com/ecora2003-max/Ernaerungsgedaechnis/pull/316) bearbeitet Anfragevorschau, Freigabe und Fehlerfälle sowie die REWE-Zugriffsgrenze. | Bestehenden Arbeits-PR fortsetzen und seinen aktuellen Merge-/CI-Stand dort prüfen. Echte gültige Modellantworten pro Modus auf passendem Gerät bzw. mit ausdrücklicher Daten-/Kostenfreigabe abnehmen. |
| Produktumfang und Auslieferung | [33 Kapitel](product/Gesamtplanung-2026-10-30.txt), Fachanforderungen in [REQUIREMENTS](REQUIREMENTS.md). Veröffentlichtes Testpaket [v0.13.0](https://github.com/ecora2003-max/Ernaerungsgedaechnis/releases/tag/watch-test-v0.13.0) stammt vom 19.11.2026 und liegt vor #315. | Nach technisch ausgeschöpftem P0/P1 unabhängige Ziele weiterführen. Physische Watch-/AICore-Abnahme, autorisierte Cloud-Antwort und nicht erreichbare Händler einzeln offen halten. Picnic und Knuspr sind zurückgestellt. |

Zum geprüften #315-Head `e2262ef4a1d7fb9c5f03a4a73f1a36f3b2fe304d` gehören [982 JVM-Fälle und 19 Migrationsfälle](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/45933104970/attempts/2), [35 API-26- und 59 API-35-Fälle](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/45933104974) und [neun Android-Livefälle](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/45933105054). Das beschreibt den geprüften Code und die damaligen Händlerantworten.

Bei einem integrierten Meilenstein hier nur Nutzerwirkung, geprüften Head mit Nachweis, offene Voraussetzung und nächsten Schritt nachziehen. Historische Details gezielt über [Projektgedächtnis](PROJECT_MEMORY.md) und [Chronik](STATUS.md) abrufen.

## Koordinierte Fortsetzung (29.11.2026)

Die fünf spezialisierten Ultra-Arbeitsstränge liefen innerhalb einer integrierenden Sitzung. [Qualitätsmatrix](QUALITY_MATRIX.md), [Arbeitsgraph](DEVELOPMENT_WORK_GRAPH.md) und [Gedächtnis](PROJECT_MEMORY.md) sind auf dem gemeinsamen Integrationsstand vorhanden.

- #316: Host-CI am Head `5ca1653816b27f48d60a563c89a57123ef6eda6f` belegt 985 JVM-Fälle, 19 Migrationen und beide Lints; echte API35- und Händlerprüfung bestanden. API26 scheiterte zunächst vor Testausführung an Maven HTTP 429; gezielte Wiederholung [Geräte-CI](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/45937545274).
- #317: separate Kontrolle der Gültigkeitsfrist direkt vor Cloud-Anfrage und nach Modellmetadatenprüfung; zwei synthetische Regressionen hinzugefügt. Reale Modellantworten separat offen.
- Gemeinsamer Stand: 74 v1-Vektoren (27 Rezeptannahmen/47 Ablehnungen), 6 Infrastruktur-Regressionen, Prüfmatrix 33 Kapitel/14 Erweiterungen, 14 Kotlin/JUnit-K03-Regressionen bestanden in den isolierten lokalen Prüfungen. Der neue echte API35-K03-Bedientest und die neue Emulatorinfrastruktur benötigen frische gemeinsame CI.
- Nächster funktionaler Schritt: Nutzbare geräteinterne Verknüpfung unabhängig bestätigter Angebots-Artikelversionen mit dem lokalen Rezeptgedächtnis; kein ungefragter Export oder Quellen-Cache. Externe Händler-, Modell- und Watch-Nachweise bleiben separat offen.
