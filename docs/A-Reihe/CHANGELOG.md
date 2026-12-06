# A-Reihe

## A1 — ausgeliefert am 06.12.2026
- [Exakter Quellcommit](https://github.com/ecora2003-max/Ernaerungsgedaechnis/commit/6538b47d6c494bae1d71eb1bbcf1018ccdb22496), Quellbaum `bf9b9c81e2a4659e22691ed22401fac1ac1ab069`.
- [EG-A1.apk](https://drive.google.com/file/d/1WYJx2f6WdJvcvDS-LhA24RMZV8SKyKX4/view), versionCode 24, Paket-ID `de.ernaehrung.demo.c13functional`.
- APK SHA-256 `861fc2bd82a248fe8f05db63af2f1382eb4838f36d9c630d1ca7f24414936e0a`.
- A-Reihe Signierzertifikat: CN=EG A-Reihe, O=Ernaehrungsgedaechtnis, C=DE; SHA-256 `d9beee0a00718a7366cc386430c9dbc29cc6f7b9b92311d8e18d9854b85a832f`.
- [EDEKA-Dienst-XAPK](https://drive.google.com/file/d/12WQjJwnU2V2IOUF7UyE7FLEMH7jMtVMA/view), SHA-256 `ab515d096bc35e3b0a4ec896d82a94c6a16701a8f4f5857991c3385a2465c31d`.
- Artikelpreisvergleich im Einkauf und in Preise: alle Filialen, aufsteigende vergleichbare Preise, zunächst drei Zeilen, aufklappbar, unbekannte Preise am Ende, Angebote gekennzeichnet.
- Neue A-Reihe-Signatur (nicht mit älteren C23-Signaturen verwechseln).

## A2 — ausgeliefert am 06.12.2026
- [Exakter Quellcommit](https://github.com/ecora2003-max/Ernaerungsgedaechnis/commit/ab4443c0a6b4f0de09e5484e7b7aa1e1f13050c3), Quellbaum `b0cf9b5716feb226dbe7fbf5334ae4897133d228`.
- [EG-A2.apk](https://drive.google.com/file/d/18rIDcw2dIERv8Z1HsDCXr4BA-5NF76Qi/view?usp=drivesdk), versionCode 25, Paket-ID `de.ernaehrung.demo.c13functional`.
- APK SHA-256 `d5991791d4d357ff66cde098e87cc9f91774e819de83a22bff00285f87d3ebbe`.
- Signierzertifikat unverändert gegenüber A1: SHA-256 `d9beee0a00718a7366cc386430c9dbc29cc6f7b9b92311d8e18d9854b85a832f`.
- EDEKA-Dienst-XAPK der A-Reihe unverändert; alle Split-APKs besitzen dasselbe Signierzertifikat.
- Organisatorischer Neustart: alte Zulieferer-/Abnahmedokumente, Automations-Workflows, historische Downloads und Prüfhilfen entfernt. Architektur/Changelog ersetzen alte Dokumentationsstruktur.
- Produktive aktuelle UX dauerhaft als einzige Startoberfläche; Demo-Tour und ausschließlich zugehörige Beispieldaten/-screens entfernt. Alte isolierte Build-Profile entfernt, Paket-ID gegenüber A1 unverändert.
- Codebereinigung fortgesetzt: globalen UX-Modusschalter, alte Oberflächenzweige und Startmenü-Hilfen entfernt; nicht angebundene Zulieferer-Preisübergabe und alte Einkaufsoptimierung samt zugehörigen Prüfdateien gelöscht. Aktive Preis-, Bestands-, Gesundheits-, Rezept- und Migrationslogik bleibt erhalten.
- Reihendokumentation in `docs/A-Reihe/` zusammengeführt. Build mit `./gradlew :app:assembleDebug` und anschließender A-Reihe-Signierung. Keine automatisierten Funktionstests durchgeführt.

## A3 — Entwicklungsstand, noch nicht ausgeliefert
- Einkauf → Artikel hinzufügen: Eingabemodus „Packungen“. Packungsanzahl mit hinterlegtem oder manuell angegebenem Packungsinhalt in die Basiseinheit umrechnen; Gesamtmenge anzeigen. Bereits vorgemerkte Mengen werden wie bisher berücksichtigt.
- APK erst nach ausdrücklicher Nutzerfreigabe.
