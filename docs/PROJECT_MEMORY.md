# Projektgedächtnis

Hier nach Kapitel, Fachbegriff oder Fehlerbild suchen. [NOW](NOW.md) enthält den aktuellen Arbeitsstand. Die [Gesamtplanung](product/Gesamtplanung-2026-10-30.txt) definiert 33 Kapitel. [Kapitel-Prüfmatrix](QUALITY_MATRIX.md) und [Arbeitsgraph](DEVELOPMENT_WORK_GRAPH.md) verknüpfen die zugehörige Abnahme und Entwicklungsreihenfolge. Die folgenden Referenzen helfen beim Auffinden der konkreten Anforderung, Entscheidung und ausführbaren Prüfung.

## Zuständigkeiten und Abhängigkeiten

| Frage | Primärquelle | Android-Grenze oder Test |
| --- | --- | --- |
| Welcher Austauschvertrag gilt? | [EG-Architecture, Schema v1](https://github.com/ecora2003-max/EG-Architecture/blob/7f372f63e692e842444eea700540e9b585f7a5b8/contracts/v1/contract.schema.json), Blob `bedde4677342817fe6b883962c8dfbbd60100072`. | [Eingebettetes Schema](../app/src/main/resources/integration/recipe-contract-v1.json), [Schema-/Fixtureprüfung](../tools/check_recipe_runtime_schema_reference.py). Der Entwurf v1.1 ist separat. |
| Welche Preise/Filialen kann ein Adapter belegen? | [EG-Preisdaten, gepinnte Parser](https://github.com/ecora2003-max/EG-Preisdaten/tree/5c52bf708a3bfa91e5bfd309bbddc308b3d6766a/adapters) · [Quellenregel](RETAILER_PUBLIC_SOURCE_POLICY_2026-11-16.md). | [Releaseprofile](../app/src/main/assets/reviewed-live-offer-sources.v1.json), [Parserparität](../tools/check_published_source_reference.py), [echter Android-Abruf](../app/src/androidTest/java/de/ernaehrung/demo/PublicRetailerLiveOnDeviceTest.kt). |
| Was verbindet Bon, Produktversion und historischen Bezahlpreis? | [EG-Produktdaten, Offline-Referenz](https://github.com/ecora2003-max/EG-Produktdaten/blob/1f85b17ad5a112e8aa9cc91c13b0dff4064f5f37/eg_productdaten/core.py). | [Bonklassifikation](../app/src/main/java/de/ernaehrung/demo/data/integration/ProductReceiptClassifier.kt), [historische Preisfälle](../tools/check_product_price_memory_reference.py). Eine bestätigte Bezahlpreisbeobachtung ist an Beleg und Zeitpunkt gebunden. |
| Wie entstehen vergleichbare Preise und Einkaufsbedarf? | [EG-Einkaufsintelligenz, reine Funktionen](https://github.com/ecora2003-max/EG-Einkaufsintelligenz/blob/a3e13b147124ad7c25698a695e2ab42d7299a58a/eg_shopping/engine.py). | [Hostvergleich](../app/src/main/java/de/ernaehrung/demo/data/integration/ShoppingPriceComparisonGate.kt), [synthetische Vergleichsvektoren](../tools/check_shopping_full_compare_reference.py). Istbuchungen ausschließlich bestätigt über [FoodStore](../app/src/main/java/de/ernaehrung/demo/data/local/FoodStore.kt). |
| Welche Rezeptlogik wurde übernommen? | [EG-Rezept-KI, Quellstand](https://github.com/ecora2003-max/EG-Rezept-KI/tree/6581eabd5c9c38e387fb0b73f4c9747b75d323e3), [App-Manifest mit Prüfsummen](../tools/recipe_reference_v1_manifest.json). | [Quellprüfung und Android-Anpassung](../tools/check_recipe_reference_sources.py), [direkte Modelle](../app/src/main/java/de/ernaehrung/demo/data/ai/DirectRecipeModels.kt), [Geräteprüfung](../app/src/androidTest/java/de/ernaehrung/demo/DirectRecipeAiOnDeviceTest.kt). Eine verfügbare Laufzeit und eine echte gültige Modellantwort sind getrennte Befunde. |
| Wann sind Lieferdienste relevant? | [piknik, Recherchearchiv für Picnic und Knuspr](https://github.com/ecora2003-max/piknik/blob/d6319a87fd13fd762500c199d7ca7832d59bdd26/README.md). | [Produktauftrag](PICNIC_KNUSPR_INTEGRATION.md). Beide Anbieter sind zurückgestellt. Das Archiv belegt weder Zugang noch Bestellung. |

Visuelle und zeitliche Prüfungen: [Abnahmekriterien und Evidenzgrenzen](VISUAL_RUNTIME_ACCEPTANCE.md). Die bisherigen statischen/semantischen Instrumentationsergebnisse sind kein Nachweis korrekt ausgeführter Animationen. Anwendungsabläufe mit aktivierten Animationen aufzeichnen und auf Basis des Originalvideos sowie der Ereignis-/Frame-Zeitstempel beurteilen.

Die Prüfpins für Fachmodule stehen im [Host-Workflow](../.github/workflows/android-demo.yml) und im Rezeptmanifest. Vor einer Übernahme den dort tatsächlich verwendeten Commit mit der benötigten Änderung abgleichen. Ein neuer Fachrepo-Head allein ändert die App nicht.

## Wiederkehrende Entscheidungen und Fehler

| Stichwort | Entscheidung und Grund | Wann neu prüfen |
| --- | --- | --- |
| Händlerzugang · 16.11.2026 | Die pauschale schriftliche Händlergenehmigung führte zu unbegründeten Sperren. Die [aktuelle Quellenregel](RETAILER_PUBLIC_SOURCE_POLICY_2026-11-16.md) verlangt je Quelle zulässigen Zugriff, Herkunft und Scope. Vergleich benötigt zusätzlich belegte Artikel- und Gebindeidentität. | Bei neuen Bedingungen, tatsächlichem Ablauf-/Zugangsfehler oder anderem Markt/Endpoint. Jede Quelle separat bewerten. |
| P0/P1 · 16.11.2026 | Das Warten auf alle acht externen Freischaltungen hielt unabhängige Entwicklung auf. [Fortsetzungsentscheidung](https://github.com/ecora2003-max/Ernaerungsgedaechnis/blob/601c2c6952620950c1fe0bdac39bd70751141409/docs/CODEX_CONTINUATION_2026-11-16.md) priorisiert umsetzbare Händlerarbeit, dann Rezept-KI, danach andere unabhängige Ziele. | Pro offener Funktion die interne Lücke oder die konkret fehlende externe Voraussetzung festhalten. |
| REWE · Android HTTP 403 | Der nationale Parser las neun Preise. Im [Gerätelauf](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/45935790446) scheiterte der nationale Abruf. [#316](https://github.com/ecora2003-max/Ernaerungsgedaechnis/pull/316) behält die Parserregression und lässt dieses Profil deaktiviert. Die gezielte Berliner Filialsuche hat einen eigenen Nachweis. | Ein neuer zulässiger Geräteabruf für denselben Scope kann den Befund ändern. |
| Bonpreis · nachträgliche Zuordnung | [#315](https://github.com/ecora2003-max/Ernaerungsgedaechnis/pull/315) trennt Kaufzahlung, bestätigten Lagerzugang und die private Preisfreigabe. Das Storno des Zugangs beendet die Wirksamkeit des davon abhängigen Preises. Der historische Beleg bleibt auditierbar. | Bei Änderungen an Zuordnung, Chargenhistorie oder Storno den betroffenen Persistenzablauf samt Wiederöffnung prüfen. |

| PENNY · bedingter Preis | Ein Ab- oder Mehrkaufbetrag belegt keinen exakten Einzelgebindepreis; Betrag/Bedingung als Herkunftsinformation behalten, Vergleich und Bedarfsrechnung fail-closed. Echte Null bleibt möglich. | Quellenantwort oder expliziter Mehrkaufvertrag mit belegter Packungs-/Preisgrundlage, keine Änderung der Livefreigabe ohne Gerätebeleg. |
| Plan · Berliner Mitternacht | Tagesabhängige Bedarfsberechnung schließt vergangene Termine korrekt aus. Lang laufende synthetische Tests benötigen ein explizites zukünftiges Planfenster statt einer implizit stabilen aktuellen Uhr; Ist-Buchungen behalten ihren tatsächlichen Tag. | Änderung an Planung, Uhr oder Sichtfenster, konkrete Vorher-/Nachher-Grenzprobe. |
| KI · Datenfrische | Bestands- und Bedarfsangaben hängen neben dem Alter am Berliner Kalendertag. Vorbereitung, Weitergabe und Rückgabeprüfung müssen bei verändertem Geltungstag neu erfolgen; kontextfreie Rezepte nicht unnötig sperren. | Bei Änderung der Gültigkeitsbasis, Zeitzone oder Austauschformate. |
| FEFO · ausgeschlossener Rest | Über frühere Termine bereits verplante Mengen nicht erneut als später ausgeschlossenen Bestand melden; der physische Ausgangsbestand und die tatsächliche Bestandsbuchung bleiben unberührt. | Konkurrierende Termine, Ausschnitt und vollständige Vorauszuteilung testen. |
| Fitness · Zeitabdeckung | Aktive Intervalle anhand tatsächlicher lokaler Tagesgrenzen vereinigen, Überlappung innerhalb und zwischen Quellen getrennt zählen. Zeitabdeckung bedeutet keine vollständige Energieerfassung; keine Addition von überlappenden kcal und keine Zieländerung. | Zeitumstellung, Revisionen, Widerruf und unabhängige Referenzprüfung. |

## Gezielt nachschlagen

```sh
rg -n '^14\. Intelligenter Bedarfsabgleich' docs/product/Gesamtplanung-2026-10-30.txt
rg -n -m 4 '^## .*ALDI' docs/STATUS.md
git log -5 --oneline -- app/src/main/java/de/ernaehrung/demo/data/offers
```

Bei geändertem Verhalten die bestehende Themenzeile mit Grund, verworfenem Ansatz und Originalbeleg aktualisieren. Eine neue Zeile braucht nur ein neues Thema. Datierte Befunde gelten für den bezeichneten Code, Markt, Test oder Gerätetyp.
