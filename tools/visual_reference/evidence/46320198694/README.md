# Sichtprüfung vom 29.11.2026

[PR 322, Lauf 46320198694, Versuch 1](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46320198694), Head `b7b85b3c3efd50f6afdb9027d95897082809e970`. Die beiden Szenarien liefen getrennt auf einem API-35-Pixel-6-AVD, 1080 × 2400, 420 dpi, Schriftfaktor 1,0, hell, alle drei Animationsskalen 1×. Framezahlen zählen ab null. Alle Zeiten sind Präsentationszeitstempel des jeweiligen Videos ab dessen Beginn, gerundet auf Millisekunden.

## Katalog und Tabreferenz

[Originalartefakt 15333588191](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46320198694/artifacts/15333588191), ZIP-SHA256 `0f6bbacf6f5b6d9ae22a5c78ef020af4a850441e6ebb792829292ddc5aeb307d`. [Originalvideo](screen.mp4), [Aufnahmeprofil und APK-Prüfsummen](capture.json), [Gerätemarken](events-logcat.txt). 196 Frames, 20 Ereignisse, ein bestandener Instrumentationstest.

| Handlung | Sichtbarer Verlauf (Frame / Sekunden) | Urteil zum beobachteten Ablauf |
| --- | --- | --- |
| Start laden | 32–39 (7,016–9,241) weiß. 40 (10,111) zeigt bereits die Kennzahlen und darunter „Ernährung“, 41–43 dieselbe Anordnung. | Ladeanzeige → Daten offen. Zwischen 39 und 40 liegen 871 ms. |
| Mehr öffnen | 43 (11,603) Start mit fünf Tabs, 46 (11,747) Tap-Rückmeldung auf Mehr, 50 (12,094) noch Startinhalt, 51 (12,600) „Deine Arbeitsbereiche“, Mehr ausgewählt. | Ziel bestanden. In der 506-ms-Lücke vor 51 ist die Überblendung nicht beurteilbar. |
| Hin- und zurückscrollen | 51 Menü oben, 53 (13,400) Zeilen nach oben versetzt, 55–57 (14,121–14,590) Trainingsjournal sichtbar. 59 (15,228) Zeilen in Gegenrichtung, 61 (15,652) Katalog wieder sichtbar, 63 (16,004) Menü oben. Tabzeile fest. | Beide Scrollrichtungen bestanden. Das sofortige Zurückwischen lässt längeres Nachfedern am unteren Ziel offen. |
| Katalog öffnen | 67 (16,899) gedrückte Katalogaktion unter Mehr, 68 (16,995) Kataloginhalt, 71 (17,702) Katalog mit ausgewähltem Lager und Suchfeld. | Ziel bestanden. |
| Suchfeld, Tastatur und Eingabe | 71 Feld leer, 72 (17,833) Cursor, 86 (19,443) Feld ohne Tastatur, 87 (19,883) Tastatur sichtbar. 89 (20,376) erstes Zeichen, 97 (23,617) vollständig `EGVISUAL4711`. Suchfeld und Tabzeile bleiben sichtbar. Die Zeile „Produkt speichern / neue Version“ ist teilweise verdeckt. | Fokus, Tastatur und Eingabe bestanden. Aktives Scrollen bei geöffneter Tastatur wurde nicht ausgeführt. |
| System-Zurück schließt die Tastatur | 105 (24,703) Tastatur noch sichtbar, 106–107 (24,799–24,827) Tastatur weg und Tabzeile noch angehoben, 108 (25,011) Tabzeile unten, Suchtext und „Keine passenden Produkte im lokalen Katalog.“ lesbar. | Bestanden. |
| Einmal App-Zurück | 114 (25,807) Katalog, 118 (26,038) überblendete Inhalte, 123–124 (26,370–26,428) lesbares Mehr-Menü, 129 (27,219) bestätigt das Ziel. | Bestanden. |
| Einmal System-Zurück | 131 (27,477) Mehr, 134 (27,647) Überblendung, 139 (27,922) Startinhalt, 142–143 (28,029–28,760) Start ausgewählt und Kennzahlen sichtbar. | Bestanden. |

Die separat betrachteten Original-PNGs zeigen in den fünf Tabbeschriftungen jeweils genau einen dunkler hervorgehobenen Namen. Direkt benachbarte Frames zeigen für jede Auswahl dieselbe Beschriftung. Für den Vergleich wurde vor der Einschreibung die vollständige Zeile aller fünf Namen gewählt, x = 0 bis 1079, y = 2250 bis 2299 (`--crop 0 2250 1080 2300`). Der Bereich erfasst den ausgewählten Namen ohne den animierten Hintergrund der Symbole. Zustände anderer Bildschirmteile und die Animation selbst werden weiter am Originalvideo geprüft.

| Tab | Gesichtet und als Referenz gewählt | Separat gesichteter Kontrollframe derselben Aufnahme |
| --- | --- | --- |
| Start | `home_ready`, 43 / 11,603 s | `home_restored`, 142 / 28,029 s |
| Mehr | `more_ready`, 51 / 12,600 s | `more_restored`, 129 / 27,219 s |
| Lager | `catalog_ready`, 71 / 17,702 s | `empty_result_ready`, 109 / 25,548 s |

Der [Vergleich der getrennten Kontrollframes](control-result.json) ordnete Start, Mehr und Lager korrekt zu. Ein Vergleich mit einer neuen Katalogaufnahme ist noch offen. Video und Gerätemarken können vom Repository-Stamm aus erneut dekodiert werden.

```bash
review=$(mktemp -d)
cp tools/visual_reference/evidence/46320198694/{capture.json,screen.mp4,events-logcat.txt} "$review/"
python3 tools/visual_runtime/analyze.py "$review" catalog
python3 tools/visual_reference/compare.py compare "$review" tools/visual_reference/baseline
```

## Sicherungsvorschau

[Originalartefakt 15333104260](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46320198694/artifacts/15333104260), ZIP-SHA256 `83db152aaa378abec423aa8e67377a5166cd7d1214e59e0398f23827fea47112`. 608 Frames, 16 Ereignisse, ein bestandener Instrumentationstest. Dieses Video lieferte keine Katalogreferenz.

- **Start, Ladeübergang offen.** 115 (23,774 s) weiß, 116 (24,054 s) bereits blass sichtbare Daten und Schaltflächen, 117 (24,444 s) Start vollständig sichtbar. Auch hier fehlt ein Bild der Ladeanzeige.
- **Öffnen, Dateiauswahl und Eingabe bestanden.** 139 (26,945 s) Mehr, 153 (28,910 s) „Daten & Sicherungen“ nach Scrollen, 168 (31,073 s) Sicherungsseite. 198 (33,181 s) Dateiauswahlaktion, 241 (38,601 s) Android-Dateidialog mit „EG-Visual-Backup.egbackup“, 249 (38,922 s) Auswahlrückmeldung, 269 (41,118 s) „Datei ausgewählt“. 339 (48,826 s) maskierte Eingabe mit Tastatur, 346 (51,468 s) Passwort maskiert und Prüfung anwählbar.
- **Vorschau und Rückkehr bestanden.** 500 (75,485 s) oberer Vorschautext sichtbar, 521 und 535 (76,687 und 78,935 s) ein Produkt, null historische Chargen, Verzehr- und Kaufereignisse, ausgeschlossene Gesundheits-/Fitnesshistorie, leerer Zielbestand und leeres Bestätigungskästchen. Die Übernahme ist deaktiviert. 542 (79,336 s) noch Vorschau, 545 (79,483 s) Überblendung, 554 (79,972 s) Mehr mit der Aktion „Daten & Sicherungen“. Die Instrumentation prüfte den unveränderten Zielbestand. Eine Wiederherstellung wurde nicht ausgeführt.
