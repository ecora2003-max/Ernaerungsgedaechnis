# EG – Arbeitsweise für alle Entwicklungsreihen

## Einstieg
- Aktive Reihe und Dokumentationspfad stehen in README.md. Vor jeder Änderung die Architektur und das Changelog dieser Reihe vollständig lesen.
- In deren Changelog den zuletzt ausgelieferten Build, exakten Quellcommit, Paket-ID, versionCode und Signatur prüfen. Den aktuellen Stand von `main` mit diesem Build abgleichen; bereits vorhandene, noch nicht ausgelieferte Änderungen nicht überschreiben.
- Direktes Nutzerfeedback zum zuletzt ausgelieferten Build bestimmt die nächsten Änderungen. Keine Zuliefereraufträge, parallelen Produktlinien, Abnahmematrizen oder automatischen Entwicklungsaufträge.

## Reihendokumentation
- Pro Reihe genau ein Ordner: `docs/<Reihe>-Reihe/`. Darin `ARCHITEKTUR.md` für die aktuelle Codearchitektur, zentrale Fachpfade, Abhängigkeiten, Integritätsgrenzen und weiterhin relevante Entwicklungsentscheidungen; `CHANGELOG.md` für Änderungen je Build und deren exakte Zuordnung zu Releases.
- Nach jeder Änderung beide Dateien bei Bedarf aktualisieren. Überholte Entscheidungen im Architekturtext ersetzen, statt sie zu stapeln. Nur relevante Entscheidungen und tatsächlich umgesetzte Änderungen dokumentieren. Keine zusätzlichen Status-, Übergabe-, Testnachweis- oder Vertragsdokumente.
- Eine neue Reihe beginnt nur auf Nutzeranweisung. Dann ihren eigenen Dokumentationsordner mit den tatsächlich übernommenen Architekturentscheidungen anlegen, den aktiven Verweis in README.md ändern und in Drive `EG/Built-<Reihe>-Reihe` anlegen. Die Dokumentation der abgeschlossenen Reihe bleibt separat und wird nicht überschrieben; keine alten Unterlagen ungeprüft kopieren.

## Build und Veröffentlichung
- Eine APK erst nach ausdrücklicher Nutzerfreigabe bauen, signieren und veröffentlichen. Codeänderungen zuvor nur als Entwicklungsstand dokumentieren.
- Versionsnamen A1, A2, A3 … bzw. B1, B2, B3 … ohne Zusatzkennung; Android-versionCode stets erhöhen. Nutzer testet die APK selbst. Keine automatisierten Funktionstests, CI- oder Geräteprüfserien; nur zur Erstellung des Builds erforderliche Werkzeuge.
- Innerhalb einer Reihe Paket-ID und Signatur unverändert halten. Die richtigen privaten Signierdaten ausschließlich im vorgesehenen Drive-Ordner bzw. privaten lokalen Signierumgebung nutzen. Keine Schlüssel oder Zugangsdaten im Repository.
- APKs als `EG-<Reihe><Nummer>.apk` in den zugehörigen Drive-Buildordner legen. Bei Auslieferung Version, exakten Quellcommit, Quellbaum, APK-Link, APK-SHA-256 und Zertifikatsfingerabdruck im Changelog der Reihe dokumentieren. Nicht ausgelieferte Änderungen ausdrücklich als Entwicklungsstand kennzeichnen.
- Aktive Händlerdienste, Datenbankmigrationen und Integritätsgrenzen nicht bei der Aufräumarbeit entfernen. Keine Preise erfinden, fehlende Preise bleiben unbekannt. Keine Buchung ohne explizite Bestätigung.
