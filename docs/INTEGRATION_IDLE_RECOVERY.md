# Manuelle Wiederaufnahme der Integration

## Aktiver Kontrollpunkt

Den jüngsten [Kommentar zu Issue #339](https://github.com/ecora2003-max/Ernaerungsgedaechnis/issues/339) als operativen Einstieg verwenden; [NOW](NOW.md) gibt den aktuellen nutzbaren Produktmeilenstein an. Ein gespeicherter Branch beweist nur gesicherte Arbeit, nicht deren Abschluss.

1. Main und exakte offene PR-Heads abgleichen; vor einer Zuweisung klären, welcher Agent daran arbeitet.
2. Neue abgeschlossene Originalprüfungen prüfen (Run, Versuch, Artefakt, Digest, exakter Quell-/Workflowstand; beim Gerät auch identische installierte APKs und tatsächlich beobachteter Ablauf).
3. Den nächsten nutzbaren Bedienweg anhand [Qualitätsmatrix](QUALITY_MATRIX.md) und [Prüf- und Auslieferungsablauf](BETA_DELIVERY.md) priorisieren. Unabhängige Arbeit dynamisch parallelisieren, physisches Pixel exklusiv nutzen. Bei Abbruch zuerst die konkrete Ursache beheben, nicht blind volle Läufe wiederholen.
4. Zum Ende den jüngsten Kontrollpunkt in #339 ergänzen: PR/Head, Originalbeleg, aktuelles Hindernis und nächster ausführbarer Schritt. NOW nur für echte Änderungen des Produktmeilensteins aktualisieren.

Das zuletzt vollständig verifizierte eingefrorene App-Kandidatenpaket ist [Beta 7 #387](https://github.com/ecora2003-max/Ernaerungsgedaechnis/pull/387) (83/83 API35 und Neustart; [Original](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/47212075851/artifacts/15781545294)). Private Signierung und konkrete Artefakt-Smoke sind getrennt. Das laufende Projekt wird nach Unterbrechung manuell durch den Nutzer fortgesetzt; keine wieder aktivierten Chat-Zeitsteuerungen.

## Historische Chronik

Die [vollständige bisherige Wiederaufnahme-Chronik](https://github.com/ecora2003-max/Ernaerungsgedaechnis/blob/3921adc8b53e6d32228bf844b9bc8a28a7d13039/docs/INTEGRATION_IDLE_RECOVERY.md) (inklusive exakter Build-/Run-/Artefaktbelege und älterer Kontrollpunkte) bleibt am unveränderlichen Commit erhalten. Diese datierten Einträge sind kein aktiver Auftrag. Folgekontrollpunkte werden in #339 gesichert, statt frühere Chronik bei jeder Wiederaufnahme erneut zu laden.
