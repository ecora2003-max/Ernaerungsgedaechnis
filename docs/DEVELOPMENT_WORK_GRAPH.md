# Abhängigkeiten und nächste Arbeitspakete

Die Kapitel des [Produktplans](product/Gesamtplanung-2026-10-30.txt) sind Anforderungen unterschiedlicher Art. Die Kapitel 28–33 enthalten unter anderem Infrastruktur, einen historischen Ausgangsstand, Ausschlüsse und offene Entscheidungen. Die Kapitelzuordnung und Prüfpfade stehen in der [Qualitätsmatrix](QUALITY_MATRIX.md). Die fachliche Abnahme der App richtet sich nach den [konkreten Prüfkriterien](ACCEPTANCE.md) und den [aktiven Nutzerentscheidungen](../AGENTS.md).

## Was wovon abhängt

| Arbeitspaket | Verwendet | Liefert den nächsten nachprüfbaren Schritt |
| --- | --- | --- |
| Produktidentität, Einheiten und Chargen (§§4–8, 22–23, 26) | Historische Artikelversion, Mengenbasis, Quelle und bestätigte FoodStore-Aktion | Geprüfte Artikelzuordnung und sichere Bestandsdaten für Einkauf, Rezept und Ernährung. Erhaltende Migrationen, Korrektur und Neustart am selben Bestand prüfen. |
| Acht stationäre Händler und Einkauf (§§8–9, 13–15) | Zulässiges öffentliches Quellenprofil, reale Filiale oder Region, Abrufzeit und Artikelprüfung. Bedarf benötigt zusätzlich bestätigte Mengen im Plan und nutzbaren Bestand. | Pro Profil Datum, Geltung und echten Android-Abruf belegen. Abgerufenes Angebot über geprüfte Gebinde in den Preisvergleich und die Einkaufsliste führen. Kauf und Lagerzugang jeweils eigens bestätigen. |
| Rezept-KI und tatsächliche Ernährung (§§10–13, 16, 21, 27) | Verfügbarer aktueller lokaler Kontext und gepinnter v1-Vertrag. Cloud zusätzlich mit Freigabe der konkreten Vorschau. | Zunächst Nano 4 Fast bis zur tatsächlich validierten und speicherbaren Rezeptantwort prüfen (Nano 3 zurückgestellt; Cloud später separat). Entwurf und aktuelle Kontextbindung validieren. Rezeptspeichern, Kochen und Verzehr sind getrennte Aktionen. |
| Körperverlauf und Energieanalyse (§§16–20, Fitness K01–K04) | Für K03 aktuelle Korrekturfassungen mit vergleichbaren Quellen, Methoden und Bedingungen. Für K04 zusätzlich bestätigte vollständige Aufnahme und eindeutig zugeordnete Aktivität. | Zuerst reproduzierbare Trendpunkte mit Stichprobe und sichtbaren Lücken auf Android prüfen. Erst mit hinreichender Datenlage das spätere Energiebedarfsmodell prüfen. Keine automatische Zieländerung. |
| Backup, Import und Datenqualität (§§21–26) | Versioniertes Schema, Bestandsinvarianten, getrennte Zustimmungen und anonymisierte Beispieldaten | Wiederherstellung und kontrollierte Importvorschau samt Wiederholungs- und Konfliktfällen. Persönliche Migration erfordert eigene Bestätigung. |
| Domänenübergreifende Abnahme (§§1–3, 27–33) | Nachgewiesene Teilketten mit gleichem Code-/Teststand | Normalen UI-Einstieg, Prozessneustart, Offlinezustand und Nicht-Buchung ungeprüfter Vorschläge testen. Realgerät, Emulator, Quelle und Modell getrennt ausweisen. |

## Aktueller Nutzermeilenstein: nutzbare Pixel-Beta

1. Automatische Angebote und vergleichbare Preise im erreichbaren Berliner Einzugsgebiet (zunächst zwei reale, belegte Märkte; keine vorgetäuschten Quellen).
2. Eine lokale Nano-4-Fast-Option mit echtem Rezeptentwurf und normalem Speichern/Kochen. Nano 3 auf Nutzerwunsch pausieren, zusätzliche Modellvarianten später.
3. Planbedarf, Einkauf, getrennt bestätigte Zahlung/Einlagerung, Rezept/Herstellung und Verzehr mit richtigen Mengen und stabiler Bedienung als zusammenhängende Kette.
4. Körpermessung und Trainingsverlauf im Alltag nachvollziehbar und korrigierbar.

Diese vertikalen Pakete parallel beschleunigen. Keine isolierte Infrastrukturarbeit, sofern sie nicht einen konkreten blockierten Nutzerweg unmittelbar ermöglicht. Gezielte Entwurfsregression und zusammengefasste vollständige Kandidatenabnahme behalten ihren jeweils notwendigen Umfang.

## Belegte Ausgangspunkte und Reihenfolge

- **P0-Angebote.** Main-Basis [PR 315](https://github.com/ecora2003-max/Ernaerungsgedaechnis/pull/315) hatte acht positive Profile bei sieben Händlern und die bestätigte Android-Zugriffsgrenze von Netto Weimar. Die [Live-Prüfung](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/45933105054) unterscheidet die einzelnen Quellen. Weitere Filialen und allgemeine Marktbestpreise brauchen eigene Belege. Bei bisher gesperrten Endpoints eine substantiell neue Quelle oder geänderte Zugangslage einzeln prüfen.
- **P1-Rezept-KI.** [PR 316](https://github.com/ecora2003-max/Ernaerungsgedaechnis/pull/316) bündelt die konkrete Vorschau, Fehlerbehandlung und die Grenze für nationale REWE-Angebote. Die regionale REWE-Suche bleibt separat. Der PR ist integriert. Weitere Änderungen zur Anfragefreigabe benötigen Nachweise für ihren eigenen Teststand. Externe Händlergrenzen lassen Modellintegration und unabhängige Facharbeit weiterlaufen.
- **Fitness.** [Auftrag 253](https://github.com/ecora2003-max/Ernaerungsgedaechnis/issues/253) verlangt eigene Nachweise für neue Watch-4-Schritte und Workout über Samsung Health und Health Connect. Parallel lassen sich K03-Methodik, Quellenwechsel, Streuung und Lücken synthetisch und im Android-UI prüfen. K04 hängt zusätzlich von bestätigter Ernährung, Aktivenergie-Semantik und nachvollziehbaren Unsicherheitsgrenzen ab. Der K03-Verlauf allein ergibt keine belastbare Energiebedarfsschätzung.
- **Spätere Anschlüsse.** Picnic und Knuspr bleiben gemäß [Anbieterauftrag](PICNIC_KNUSPR_INTEGRATION.md) langfristige Ziele; für die aktuelle Priorität gilt die [aktive Fortsetzungsregel](../AGENTS.md). Persönliche Zugangsdaten, reale Cloudantworten und physische Watch-Quellen werden nur in ihren eigenen Prüfungen benötigt.

## Nächstes Paket bestimmen

1. Die betroffene Matrix-ID und die kleinste offene Nutzerfunktion oder Abnahme benennen. Die vier aktuellen Produktprioritäten beachten; abweichende Pakete nur bei tatsächlich unabhängigem Nutzen oder konkreter Blockade. Bei einer externen Sperre Voraussetzung, Scope und bisheriges Original festhalten und an einem ausführbaren Pfad weiterarbeiten.
2. Bei unabhängigem Nutzen ein Ultra-Paket mit Ziel, Besitzer, disjunkten Dateien, Basis und beobachtbarem Ergebnis vergeben. Der Hauptagent koordiniert Schnittstellen und unabhängiges Review. Freie Kapazität nach Fortschritt auf dem Weg zur nutzbaren Beta einsetzen.
3. Für die betroffene Funktion die notwendigen Prüfungen wählen. Den normalen Bedienweg samt Fehler- und Abbruchfall prüfen. Für UI-Änderungen die [animierte Android-Aufzeichnung](VISUAL_RUNTIME_ACCEPTANCE.md) einschließlich Übergängen und Zeitmarken bewerten. Für Buchungen, Import oder Migration historische Daten, Transaktionen, Wiederholbarkeit und Rücknahme prüfen. Bei Schnittstellenänderungen Vertrags-Pin, Produzent/Verbraucher, Schreibgrenze und Einwilligung prüfen. Zum Beleg Ausführungsstufe, SHA, Ergebnis und verbleibende Lücke angeben. Hosttest, real ausgeführter Emulatorfall, physische Hardware, Anbieter und Modellantwort haben jeweils eigenen Prüfumfang.
4. Nach Abschluss oder Fehlschlag den nächsten Schritt anhand des Originals auswählen. Ein Infrastrukturfehler vor dem Start lässt den Gerätetest offen. Ein reproduzierter Funktionsfehler führt zur gezielten Korrektur und erneuten Prüfung. Für unveränderte Pfade vorhandene Belege nach geprüftem Git-Baum oder abgegrenztem Diff nutzen. Entwurfsnachweise, gemeinsame Kandidaten und Beta-Artefakt gemäß [Prüf- und Auslieferungsablauf](BETA_DELIVERY.md) abnehmen.

Dieser Graph beschreibt dauerhafte Abhängigkeiten. Besitzer, laufende PRs und nächster prüfbarer Schritt stehen im jüngsten [Kontrollpunkt in #339](https://github.com/ecora2003-max/Ernaerungsgedaechnis/issues/339). Die [Wiederaufnahme](INTEGRATION_IDLE_RECOVERY.md) verknüpft frühere Nachweise.
