# Synthetische Sheets-Migrationsprobe

Aufruf vom Repository-Stamm mit Python 3 und der Standardbibliothek.

```sh
python3 tools/sheets_rehearsal/rehearse.py
python3 tools/sheets_rehearsal/rehearse.py --source-event-links
python3 tools/sheets_rehearsal/rehearse.py --source-plan-links
python3 tools/sheets_rehearsal/rehearse.py --source-stock-links
python3 tools/sheets_rehearsal/rehearse.py --source-budget
python3 tools/sheets_rehearsal/source_shopping_prices.py
python3 tools/sheets_rehearsal/source_shopping_prices.py --with-article-versions
python3 tools/sheets_rehearsal/source_ingredient_versions.py
python3 -m unittest discover -s tools/sheets_rehearsal
```

[§25 der Gesamtplanung](../../docs/product/Gesamtplanung-2026-10-30.txt) belegt die Quellversion 1.1.0 und 23 Blattnamen. Die Datenzeilen sind vollständig synthetisch. Format 2 nutzt für Lager die zehn belegten Überschriften aus dem [Quellspaltenvertrag](../../docs/SHEETS_SOURCE_CONTRACT.md); die fünf übrigen Projektionen verwenden eigene Testspalten. Der Probelauf liest die lokale Fixture und das [aktuell exportierte Room-21-Schema](../../app/schemas/de.ernaehrung.demo.data.local.FoodDatabase/21.json). Mit `--room-schema 20` wird der unveränderte historische [Export](../../app/schemas/de.ernaehrung.demo.data.local.FoodDatabase/20.json) verwendet. SQLite führt die tatsächlichen Tabellen-, Index- und Fremdschlüsseldefinitionen im Arbeitsspeicher aus; Quell- und Zielprojektion, Wiederholung und Rollback werden für beide Versionen getrennt geprüft.

| Blatt in der Testfixture | Erprobte Zuordnung |
| --- | --- |
| Artikel | Produktschlüssel und Versionsschlüssel bleiben getrennt. Gleiche Namen können verschiedene Produkte bezeichnen. Revision, Änderungsgrund, Zeit, Einheit, Mengenbasis und historische Packungsgröße bleiben je Fassung erhalten. |
| Produktalias | Alias-ID und Produktschlüssel bleiben erhalten. Ein optionaler Versionsschlüssel muss zu genau diesem Produkt gehören. Barcodes bleiben Zeichenketten. |
| Preise | Die Probe gleicht für jede Beobachtungs-ID den Versionsschlüssel, das Beobachtungsdatum, die Währung und den Betrag mit der projizierten Zeile ab. EUR-Cents sind ganzzahlig. Ein unbekannter Betrag bleibt NULL. Die Summe der bekannten Testbeträge dient zusätzlich der technischen Abstimmung. |
| Rezepte | Rezeptidentität, historische Fassungen, Ertrag, Zubereitung und bekannte oder unbekannte Zeitangaben werden ohne Produktion oder Buchung abgebildet. |
| Zutaten | Jede Zeile bindet die genaue Rezept- und Produktversion, Position, Einheit, bekannte positive Menge oder unbekannten Wert. Spätere Produktversionen und verwaiste Referenzen werden abgelehnt. Produkt-/Rezepthistorien verlangen lückenlose Revisionen und stabile Produktbasiseinheiten; Rezeptfolgefassungen werden nicht rückdatiert. |
| Lager | `Lager_ID` und `Name` werden unverändert einem unbestätigten Ort zugeordnet. Der Bericht nennt für jede der acht übrigen Spalten die Zahl belegter Zellen. Bei belegtem `Status` oder `Konflikt` bricht die Probe ab, weil die Wertebedeutung ungeklärt ist. Bestätigungen, Kapazität, Temperatur und Lagerprüfungen werden nicht aus Restfeldern abgeleitet. |
| Vorgaenge, Bonpositionen | Format 3 prüft die Referenzen innerhalb synthetischer Quelldaten. Beide Blätter erscheinen im Bericht mit ihrer ursprünglichen Zeilenzahl und `mapped: false`. |
| Plan, Bedarf | Format 4 prüft die Zuordnung jeder synthetischen Bedarfszeile zur exakten Planfassung. Beide Quellblätter bleiben ohne Zielprojektion. |
| Chargen, Bewegungen, Verzehr | Format 5 vergleicht die beiden ausdrücklichen Chargenverweise je verknüpfter Verzehrzeile. Alle drei Blätter bleiben ohne Zielprojektion. |
| Budget | Format 6 übernimmt ausschließlich synthetische Budget-IDs und Zeiträume als ungeklärte Einträge ohne Obergrenze. |
| Übrige 9 Blätter | Nur im Inventar enthalten. Bei befüllten Zeilen bricht die Probe ab. |

Die Probe vergleicht Quell- und Zielanzahlen, Fremdschlüssel, bekannte Cent-Summe, Zahl der fehlenden Preise und jede historische Zutatenzeile. Beim zweiten Durchlauf müssen alle projizierten Felder identisch sein und die Zahl der SQLite-Schreibvorgänge darf sich nicht erhöhen. Die Formate 1–5 erlauben Änderungen in acht Zieltabellen. Format 6 erlaubt zusätzlich Änderungen in `budgets`. Jede Änderung außerhalb der Zieltabellen führt zum Fehler. Auch im Erfolgsfall macht die Probe die gesamte Projektion rückgängig und vergleicht anschließend alle Tabellen mit dem Ausgangsstand.

Mit `--source-event-links` führt der Befehl Format 3 mit einem festen Beispiel aus. Zwei Bonpositionen verweisen auf denselben der zwei Quellvorgänge. Die Spaltenfolgen beider Blätter stammen aus dem [geprüften Quellkopf](source_headers.json). Der Bericht enthält dessen vollständigen SHA-256-Fingerabdruck, Anzahlen der verknüpften Positionen und Vorgänge sowie je übriger Spalte die Zahl belegter Testzellen. Schlüsselwerte und Freitext verbleiben in der Eingabe.

Die synthetischen Regeln verlangen je Blatt eindeutige Textschlüssel und für jede `Bonpositionen.Vorgang_ID` ein Gegenstück in `Vorgaenge.Vorgang_ID`. Die Reihenfolge der Zeilen ist beliebig. Fehlende oder doppelte Schlüssel und verwaiste Verweise brechen die Probe vor der ersten Datenbankschreiboperation ab. Dasselbe gilt für befüllte Vorgangsfelder `Typ`, `Status`, `Wirksam`, `Duplikat`, `Bezug_ID` sowie Positionsfelder `Zuordnung_Status`, `Buchungsstatus`, `Belegdatum_Status`, `Konflikt`, `Bewegung_ID`. Die tatsächliche Semantik dieser Felder ist offen. Für die beiden Quellblätter entstehen keine Room-Buchungen. Formate 1 und 2 weisen weiterhin befüllte Vorgangs- und Bonpositionsblätter zurück.

`--source-plan-links` ergänzt die Vorgangsprüfung um `Bedarf.(Plan_ID, Plan_Version)` und `Plan.(Plan_ID, Version)`. Die Testdaten dürfen mehrere Fassungen desselben Plans und mehrere Bedarfszeilen je Fassung enthalten. Die Schlüssel `01` und `1` bleiben getrennt. Eine Bedarfszeile mit einzeln bekannten Schlüsselteilen, deren Kombination in `Plan` fehlt, bricht die Probe vor der ersten Datenbankschreiboperation ab. Der Bericht enthält nur Anzahlen. Mengen, Datumswerte, Status, Konflikte und alle übrigen Zellen werden ausschließlich als belegt oder leer gezählt. Die tatsächliche Eindeutigkeit, Datentypen und Verknüpfungsregeln der Quelle bleiben offen. Einkauf und Budget gehen nur als Blattnamen ein.

`--source-stock-links` ergänzt das synthetische Beispiel um drei Quellblätter. Die Probe umfasst Verzehrzeilen mit ausdrücklicher `Bewegung_ID` und `Charge_ID` sowie Bewegungszeilen mit ausdrücklicher `Charge_ID`. Jede dieser Chargen muss im Testblatt `Chargen` vorkommen, und die Verzehrzeile muss auf dieselbe Charge verweisen wie ihre Bewegung. Bei einem ausgefüllten `Bewegungen.Verzehr_ID` prüft die Probe zusätzlich den Rückverweis. Die Zahlen im Bericht betreffen nur diese künstlichen Schlüsselbeziehungen. Die Bedeutung von Mengen, Wirksamkeitsfeldern, Vorzeichen und Datumswerten bleibt offen. Es entstehen weder Verbrauchs- noch Bestandsbuchungen.

`--source-budget` ergänzt Format 5 um eine feste synthetische Budgetzeile. Format 6 verwendet die zehn geprüften Überschriften in ihrer ursprünglichen Reihenfolge. Es übernimmt `Budget_ID`, `Von` und `Bis` als eindeutigen Textschlüssel und ISO-Kalenderzeitraum mit Beginn vor oder am Ende. Die Zeile erhält `UNKNOWN`. Betrag, Währung, Vorgangsbezug und alle weiteren optionalen Room-Felder bleiben `NULL`. Jede belegte Zelle in den übrigen sieben Quellspalten bricht die Probe ab, einschließlich einer Null oder eines falschen Wahrheitswerts. Die Probe gleicht jede Zielzeile ab, wiederholt die Projektion ohne weitere Schreibvorgänge und nimmt sie vollständig zurück. Die Werteformate und fachlichen Regeln der echten Budgetzeilen bleiben offen.

Der bisherige Probelauf mit Format 1 bleibt für ältere synthetische Eingaben verfügbar und erhält keinen Nachweis für die Lager-Kopfzeile. Offen bleiben Wertetypen und Schlüsselregeln der Quelle, der Abgleich der fachlichen Daten sowie eine separat bestätigte Produktivübernahme mit geprüftem Rückweg. Die Probe überträgt keine Daten an Sheets oder an eine App-Datenbank.

`source_shopping_prices.py` prüft ein eigenständiges synthetisches Beispiel mit den belegten Kopfzeilen von `Einkauf` und `Preise`. Verweist eine Position auf eine `Preis_ID`, müssen Preiszeile und Position dieselbe `Artikel_Version_ID` haben. Im Gegenbeispiel gehört der gewählte Preis zur Fassung `01`, die Einkaufsposition aber zur Fassung `1`. Beide Fassungen kommen vor. Eine leere Preisreferenz wird gesondert gezählt, auch wenn es einen Preis zur gleichen Fassung gibt. Die Probe vergleicht Textschlüssel, zählt die übrigen belegten Felder und gibt ausschließlich Anzahlen aus. Mit `--with-article-versions` muss jede Versions-ID aus beiden Blättern im synthetischen Artikelblatt genau einmal vorkommen. Das gilt auch für Preise ohne Einkaufsposition und für Einkaufspositionen ohne Preis-ID. Das Beispiel enthält die beiden Fassungen `01` und `1` desselben Produkts. Die tatsächlichen Schlüsselregeln der Quelle bleiben offen. Die Prüfung liest weder Quelldaten noch Preise aus einer Datenbank und erzeugt keine Einkaufs- oder Budgetbuchung.

`source_ingredient_versions.py` prüft synthetische Zutatenzeilen mit den belegten Kopfzeilen von `Zutaten`, `Rezepte` und `Artikel`. Jede `Rezept_Version_ID` muss im Rezeptblatt, jede `Artikel_Version_ID` im Artikelblatt vorkommen. Derselbe Textschlüssel darf in beiden Blättern stehen. Mehrere Zutatenzeilen dürfen dasselbe Paar referenzieren. Gleichlautende Namen, die Zeilenreihenfolge und eine geplante Menge liefern keine Versionsidentität. Der Bericht enthält nur Anzahlen. Die Probe ordnet keine Room-Zutatenpositionen zu und erzeugt keine Rezept-, Bestands- oder Verzehrbuchungen.
