# Abhängigkeiten und nächste Arbeitspakete

Die Kapitel des [Produktplans](product/Gesamtplanung-2026-10-30.txt) sind Anforderungen unterschiedlicher Art. Die Kapitel 28–33 enthalten unter anderem Infrastruktur, einen historischen Ausgangsstand, Ausschlüsse und offene Entscheidungen. Die Kapitelzuordnung und Prüfpfade stehen in der [Qualitätsmatrix](QUALITY_MATRIX.md). Die fachliche Abnahme der App richtet sich nach den [konkreten Prüfkriterien](ACCEPTANCE.md) und den [aktiven Nutzerentscheidungen](../AGENTS.md).

## Was wovon abhängt

| Arbeitspaket | Verwendet | Liefert den nächsten nachprüfbaren Schritt |
| --- | --- | --- |
| Produktidentität, Einheiten und Chargen (§§4–8, 22–23, 26) | Historische Artikelversion, Mengenbasis, Quelle und bestätigte FoodStore-Aktion | Geprüfte Artikelzuordnung und sichere Bestandsdaten für Einkauf, Rezept und Ernährung. Erhaltende Migrationen, Korrektur und Neustart am selben Bestand prüfen. |
| Acht stationäre Händler und Einkauf (§§8–9, 13–15) | Zulässiges öffentliches Quellenprofil, reale Filiale oder Region, Abrufzeit und Artikelprüfung. Bedarf benötigt zusätzlich bestätigte Mengen im Plan und nutzbaren Bestand. | Pro Profil Datum, Geltung und echten Android-Abruf belegen. Abgerufenes Angebot über geprüfte Gebinde in den Preisvergleich und die Einkaufsliste führen. Kauf und Lagerzugang jeweils eigens bestätigen. |
| Rezept-KI und tatsächliche Ernährung (§§10–13, 16, 21, 27) | Verfügbarer aktueller lokaler Kontext und gepinnter v1-Vertrag. Cloud zusätzlich mit Freigabe der konkreten Vorschau. | Nano 4 Fast, Nano 3 und Cloud einzeln bis zur tatsächlichen Modellantwort prüfen. Entwurf validieren. Rezeptspeichern, Kochen und Verzehr sind getrennte Aktionen. |
| Körperverlauf und Energieanalyse (§§16–20, Fitness K01–K04) | Für K03 aktuelle Korrekturfassungen mit vergleichbaren Quellen, Methoden und Bedingungen. Für K04 zusätzlich bestätigte vollständige Aufnahme und eindeutig zugeordnete Aktivität. | Zuerst reproduzierbare Trendpunkte mit Stichprobe und sichtbaren Lücken auf Android prüfen. Erst mit hinreichender Datenlage das spätere Energiebedarfsmodell prüfen. Keine automatische Zieländerung. |
| Backup, Import und Datenqualität (§§21–26) | Versioniertes Schema, Bestandsinvarianten, getrennte Zustimmungen und anonymisierte Beispieldaten | Wiederherstellung und kontrollierte Importvorschau samt Wiederholungs- und Konfliktfällen. Persönliche Migration erfordert eigene Bestätigung. |
| Domänenübergreifende Abnahme (§§1–3, 27–33) | Nachgewiesene Teilketten mit gleichem Code-/Teststand | Normalen UI-Einstieg, Prozessneustart, Offlinezustand und Nicht-Buchung ungeprüfter Vorschläge testen. Realgerät, Emulator, Quelle und Modell getrennt ausweisen. |

## Ausgangspunkt und Reihenfolge

- **P0-Angebote.** Main-Basis [PR 315](https://github.com/ecora2003-max/Ernaerungsgedaechnis/pull/315) hatte acht positive Profile bei sieben Händlern und die bestätigte Android-Zugriffsgrenze von Netto Weimar. Die [Live-Prüfung](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/45933105054) unterscheidet die einzelnen Quellen. Weitere Filialen und allgemeine Marktbestpreise brauchen eigene Belege. Bei bisher gesperrten Endpoints eine substantiell neue Quelle oder geänderte Zugangslage einzeln prüfen.
- **P1-Rezept-KI.** [PR 316](https://github.com/ecora2003-max/Ernaerungsgedaechnis/pull/316) bündelt die konkrete Vorschau, Fehlerbehandlung und die Grenze für nationale REWE-Angebote. Die regionale REWE-Suche bleibt separat. Die bestehende Arbeit und ihre Android-Prüfungen zuerst integrieren. Externe Händlergrenzen lassen Modellintegration und unabhängige Facharbeit weiterlaufen.
- **Fitness.** [Auftrag 253](https://github.com/ecora2003-max/Ernaerungsgedaechnis/issues/253) verlangt eigene Nachweise für neue Watch-4-Schritte und Workout über Samsung Health und Health Connect. Parallel lassen sich K03-Methodik, Quellenwechsel, Streuung und Lücken synthetisch und im Android-UI prüfen. K04 hängt zusätzlich von bestätigter Ernährung, Aktivenergie-Semantik und nachvollziehbaren Unsicherheitsgrenzen ab. Der K03-Verlauf allein ergibt keine belastbare Energiebedarfsschätzung.
- **Spätere Anschlüsse.** Picnic und Knuspr bleiben gemäß [Anbieterauftrag](PICNIC_KNUSPR_INTEGRATION.md) langfristige Ziele; für die aktuelle Priorität gilt die [aktive Fortsetzungsregel](../AGENTS.md). Persönliche Zugangsdaten, reale Cloudantworten und physische Watch-Quellen werden nur in ihren eigenen Prüfungen benötigt.

## Neu zuordnen

Nach einem grünen oder fehlgeschlagenen Lauf zuerst feststellen, welcher fachliche Ausgang wieder verwendbar ist. Ein API-Downloadfehler vor Teststart verlangt die erneute Ausführung des betroffenen Geräteschritts. Eine Händlerablehnung bestätigt ausschließlich den Zugriffsstatus dieser Quelle. Ohne passenden Modell- oder Gerätenachweis bleibt der entsprechende Fall offen. Sobald die interne P0-Arbeit ausgeschöpft ist, folgt P1. Die übrigen verfügbaren Pakete können unabhängig davon weiterlaufen. Quellen, je ein Verantwortlicher je Änderung und ein zentraler Integrator verhindern konkurrierende Änderungen an denselben Dateien.

## Dynamische Arbeitsverteilung

Bei jedem erledigten Paket, relevanten Fehler, neuen Abhängigkeitsbefund oder frei werdenden Platz prüft der Hauptagent die ausführbaren nächsten Aufgaben. Priorisiere kritischen Pfad, konkrete offene Abnahme, Sicherheits-/Datenintegritätsrisiko und verifizierten Nutzerwert vor reinen Verbesserungsanalysen. Ein neuer Ultra-Agent ist sinnvoll, wenn sein disjunkter Auftrag einen belastbaren Beitrag liefert und die Integrationskosten nicht überwiegen. Andernfalls bleibt der Platz frei. Agenten schlagen nächste Schritte eigenständig vor, stimmen Befunde ab und legen ein prüfbares Paket vor; der Hauptagent entscheidet über Reihenfolge, Zuordnung, gemeinsame Basis, unabhängiges Review und Integration.

Bei UI-relevanter Arbeit [visuelle Echtlauf-Abnahme](VISUAL_RUNTIME_ACCEPTANCE.md) ergänzen: reale Bedienabläufe, aktivierte Animationen, Video-/Frame-/Zeitevidenz, überprüfbare Kriterien und Regression; keine Behauptung eines dynamischen PASS aus Standbildern.
