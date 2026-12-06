# EG – Arbeitsweise der A-Reihe

- Direktes Nutzerfeedback zum zuletzt ausgelieferten Build bestimmt die nächsten Änderungen. Keine Zuliefereraufträge, parallelen Produktlinien, überholten Abnahmematrizen oder automatischen Entwicklungsaufträge.
- `main` ist die gemeinsame Entwicklungsbasis; vor Änderungen den zuletzt ausgelieferten Commit in CHANGELOG prüfen.
- Nur tatsächlich relevante Architektur und Entscheidungen in ARCHITEKTUR.md bzw. CHANGELOG.md pflegen. Keine Status-, Übergabe-, Testnachweis- oder Vertragsdokumente.
- A1, A2, A3 …: Version ohne Zusatzkennung; Android-versionCode stets erhöhen. Nutzer testet die APK selbst. Keine automatischen Tests, CI- oder Geräteprüfserien; nur die zur Erstellung des Builds erforderlichen Werkzeuge.
- Für jeden Build identische Paket-ID und dasselbe Zertifikat innerhalb der Reihe; privater Schlüssel ausschließlich im dafür vorgesehenen Drive-Ordner bzw. privaten lokalen Signierumgebung. APKs als EG-A<n>.apk in EG/Built-A-Reihe ablegen. Bei neuer Reihe entsprechend Built-<Reihe>-Reihe anlegen. Exakten Quellcommit und APK-Hash in CHANGELOG dokumentieren.
- Aktive Händlerdienste, Datenbankmigrationen und Integritätsgrenzen nicht bei der Aufräumarbeit entfernen. Keine Preise erfinden, fehlende Preise bleiben unbekannt. Keine Buchung ohne explizite Bestätigung.
