# Sheets-Quellspalten für Kapitel 25

Am 30.11.2026 wurden die Namen aller 23 Tabellenblätter im nativen Original und die Spaltentitel der 20 Fachblätter geprüft. Alle 20 Fachblätter fixieren die erste Zeile. Der Leseumfang war `Tage!A1:AE1`, `Artikel!A1:AB1` und bei den übrigen 18 Fachblättern jeweils `A1:Z1`. Dashboard, Anleitung und Tests gingen ausschließlich als Blattnamen ein. Die [geordnete Spaltenliste](../tools/sheets_rehearsal/source_headers.json) enthält pro Blatt die benannten Spalten bis zum letzten Titel, insgesamt 337.

Die Produktplanung bezeichnet das System als Version 1.1.0. Diese Versionsangabe stammt aus dem Plan. Geprüft wurden die aktuellen Überschriften. Datentypen, Pflichtwerte, Formeln, Statuscodes, Eindeutigkeit, fachliche Freigaben und Datenqualität sind auf dieser Grundlage offen. [Originalplan, Kapitel 25](product/Gesamtplanung-2026-10-30.txt)

Der SHA-256-Fingerabdruck der Spaltenliste lautet `f3e9c9fa6fbe32ec70f073b8daccba5450f1a5f25c8b03884c4308a59a957d86`. Für die Berechnung werden die Blattnamen im JSON-Objekt sortiert, die Spaltenreihenfolge je Blatt bleibt erhalten. Die Kodierung ist UTF-8 mit den JSON-Trennzeichen Komma und Doppelpunkt ohne Zwischenräume oder Abschlusszeile. Der [lokale Prüftest](../tools/sheets_rehearsal/test_source_headers.py) vergleicht den Stand mit dem Planinventar und erkennt auch ein Vertauschen zweier Spalten. Er liest ausschließlich die versionierte Spaltenliste.

## Sechs Blätter der synthetischen Probe

Die bisherige [Wegwerfprobe](../tools/sheets_rehearsal/README.md) schreibt acht Tabellen des [exportierten Room-Schemas 20](../app/schemas/de.ernaehrung.demo.data.local.FoodDatabase/20.json) und nimmt ihre Änderungen zurück. Fünf ihrer Projektionen verwenden eigens definierte Testfelder. Für Lager prüft Format 2 die exakte Kopfzeile und verarbeitet ausschließlich synthetische Werte. Für die tatsächlichen Überschriften ergibt sich folgender Abgleich.

| Blatt | Im Quellkopf belegt | Ziel und noch benötigte Regel |
| --- | --- | --- |
| Artikel | `Produkt_ID`, `Artikel_Version_ID`, `Name`, `Basiseinheit`, `Naehrwert_Bezugsmenge`, Nährstoffe, `Quelle`, `Stand`, `Freigabe`, `Konflikt` | Identität und Version sind Kandidaten für `products.id` und `product_versions.id`. Revisionsnummer, Erstellungs- und Erfassungszeit sowie Änderungsgrund der Probe sind nicht ausdrücklich vorhanden. Die zeitliche Bedeutung von `Stand` ist offen. Packungsgröße und EAN stehen auf anderen Blättern; dafür ist eine verifizierte Zuordnung nötig. |
| Produktalias | `Alias_ID`, `Produkt_ID`, `Artikel_Version_ID`, `Bezeichnung`, `Haendler`, `EAN`, `Packungsmenge`, `Einheit`, `Zuordnung_Status`, `Vorgang_ID`, `Konflikt` | Kandidat für `product_aliases`. Produkt-/Versionsbezug, EAN als Text und Packungsbasis sind getrennte Felder. Status und Konflikte müssen vor jeder bestätigten Zuordnung geklärt sein. |
| Preise | `Preis_ID`, `Artikel_Version_ID`, `Beobachtet_am`, `Haendler`, `Packungsmenge`, `Einheit`, `Preis_EUR`, `Gueltig_bis`, `EUR_je_Basiseinheit` | Kandidat für `price_observations`. `totalCents` erfordert eine belegte Preisbasis und exakte EUR-Cent-Umrechnung. Den Preis je Basiseinheit getrennt behandeln. Datumstyp, Ganzpackung und fehlende Preise bleiben zu prüfen. |
| Rezepte | `Rezept_Version_ID`, `Name`, `Ergibt_Portionen`, `Aktiv_min`, `Gesamt_min`, `Zubereitung`, `Liter_je_Portion`, `Sicherheitsquelle`, `Freigabe` | `recipe_versions.id` hat einen Kandidaten. Für `recipes.id`, Revision, Zeit und Änderungsgrund fehlt eine ausdrückliche Entsprechung. Gleichnamige Rezepte dürfen erst bei belegter Identität gruppiert werden. Liter je Portion belegen kein Portionsgewicht in Gramm. |
| Zutaten | `Zutaten_ID`, `Rezept_Version_ID`, `Artikel_Version_ID`, `Menge_je_Rezept`, `Einheit`, `Geplante_Menge`, `Konflikt` | Die beiden Versionsreferenzen sind sichtbar. Room verwendet den zusammengesetzten Schlüssel `recipeVersionId, position`, die Quelle eine eigene Zutaten-ID ohne Positionsfeld. Eine konsistente Schlüssel-/Ordnungsregel und die Menge je Rezept müssen geklärt werden. Eine geplante Menge löst keine Buchung aus. |
| Lager | `Lager_ID`, `Name`, `Status`, `Nutzbar_Liter`, `Temperatur_C`, `Belegt_Liter`, `Frei_Liter`, `Chargen_ohne_Volumen`, `Konflikt`, `Quelle_Stand` | Ortsschlüssel und Name sind Kandidaten für `storage_locations.id/name`. Bestätigung und Kapazitätsprüfungen besitzen eigene Regeln und Historien. Volumen braucht belegte Liter-zu-ml-Skalierung. Freies Volumen oder Temperatur begründen allein keine Freigabe. |

Die Zielinvarianten stammen aus den Schreibpfaden für [Produktversionen](../app/src/main/java/de/ernaehrung/demo/data/local/FoodStore.kt), [Rezeptversionen und Zutaten](../app/src/main/java/de/ernaehrung/demo/data/local/KitchenOperations.kt), [Preise](../app/src/main/java/de/ernaehrung/demo/data/local/ShoppingOperations.kt) und [Lagerkapazitäten](../app/src/main/java/de/ernaehrung/demo/data/local/StorageCapacity.kt).

## Weitere Fachblätter

| Blätter | Fachliche Frage vor einer Projektion |
| --- | --- |
| Profil, Tage, Kalibrierung | Profil führt Schlüssel und Wert. Tage enthält Status, Mengen, Schätzbereiche und Fehlindikatoren. Kalibrierung benennt Entscheidungen und Beobachtungsfenster. Herkunft und Berechnung trennen, bevor Werte in Tagesstatus oder Zielverläufe eingehen. |
| Gewicht, Aktivitaet | Eine Gewichtszeile besitzt Spalten für mehrere Messgrößen, Gerät, Methode und Messzeit. Für eine Room-Messreihe je Größe braucht es einen belegten Herkunfts-, Zeit- und Korrekturbezug. Aktivitätsdauer, Schritte und Energieschätzung getrennt erhalten. |
| Verzehr, Chargen, Bewegungen | Die Überschriften nennen Artikelversionen, Chargen, Vorgänge und Bewegungen. Vorzeichen, Gegenbuchung und bereits wirksame Mengen müssen zusammenpassen. Eine Quelle mit Verzehr und zugehöriger Bewegung darf denselben Verbrauch nur einmal ergeben. |
| Plan, Bedarf, Einkauf, Budget | Version, Planpositionen, Fehlmengen, Preise und Budget sind unterscheidbar. Planwerte, berechneter Bedarf, offene Einkäufe und tatsächliche Ausgaben benötigen getrennte Zielrollen. |
| Vorgaenge, Bonpositionen | Quellvorgänge führen Zeitpunkt, Fingerprint, Bezug und Duplikatstatus. Bonpositionen führen eigene Positionen, Beträge, Mengenbasis sowie getrennte Zuordnungs- und Buchungsstatus. Die Wiederverwendung eines Room-Vorgangsschlüssels erfordert eine ausdrückliche Regel. |

## Nachweis für Lager

Die [ausführbare Probe](../tools/sheets_rehearsal/rehearse.py) erwartet im Format 2 die zehn Lagerüberschriften in geprüfter Reihenfolge. Sie projiziert `Lager_ID` und `Name` unverändert als unbestätigten Ort. Der Bericht nennt für jede der acht weiteren Spalten die Zahl belegter Testzellen. Aus diesen Feldern entsteht keine Freigabe, Kapazitätsprüfung, Temperaturannahme oder Buchung. Ein belegtes Status- oder Konfliktfeld hält die Probe an, bis die Wertebedeutung geklärt ist.

Die [Regressionstests](../tools/sheets_rehearsal/test_source_lager.py) prüfen unter anderem führende Nullen, gleiche Namen unter verschiedenen Schlüsseln, defekte Kopfzeilen, kollidierende Schlüssel, ungeklärte Werte, veränderte Zieltatsachen und vollständige Rücknahme. Für den produktiven Bestand bleiben Quellschlüssel, Werteverträge, Konfliktklärung und die getrennte Migrationsabnahme offen.


## Optionale Budgetprobe

Format 6 verwendet die geprüften Überschriften `Budget_ID`, `Von` und `Bis` für synthetische IDs und kanonische Kalendertage. Room 20 und 21 behalten die ID und den geschlossenen Datumszeitraum bei `quality = UNKNOWN`. Betrag, Währung, Vorgangsbezug und Revisionsdaten bleiben `NULL`. Ist eine der sieben übrigen Quellspalten belegt, bricht die Probe vor einem Schreibvorgang ab. Das schließt `0` und `false` ein. Die Probe prüft exakte Zielwerte, einen identischen Wiederholungslauf ohne Schreibvorgänge und vollständige Rücknahme. [Budget-Regressionsprüfung](../tools/sheets_rehearsal/test_source_budget.py)
