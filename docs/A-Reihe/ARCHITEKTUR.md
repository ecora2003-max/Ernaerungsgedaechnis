# Architektur der A-Reihe

Geltungsbereich: die aktive Codebasis der A-Reihe. Für die Zuordnung zum zuletzt ausgelieferten Build und Änderungen seit diesem Build siehe [CHANGELOG.md](CHANGELOG.md). Allgemeine Arbeitsweise: [AGENTS.md](../../AGENTS.md).

## App und Build
- Android/Kotlin, Jetpack Compose Material 3, Navigation Compose, Room/KSP. Gradle 8.13, AGP 8.13.2, Kotlin 2.0.21, compileSdk 36, targetSdk 35, minSdk 26; Java-Ziel 17. Gradle-Wrapper eingecheckt.
- A1 und A2 haben Paket-ID `de.ernaehrung.demo.c13functional`, Name EG; A1 hat versionCode 24, A2 versionCode 25. Diese Paket-ID darf innerhalb der A-Reihe nicht geändert werden; die alte Bezeichnung im Paket ist keine parallele Produktlinie.
- A1-Quellstand: [6538b47d](https://github.com/ecora2003-max/Ernaerungsgedaechnis/commit/6538b47d6c494bae1d71eb1bbcf1018ccdb22496); damals `./gradlew :app:assembleDebug -PegC09Functional=true`. A2 hat die aktive UX/Paket-ID direkt als Standard, Build mit `./gradlew :app:assembleDebug`. Der exakte A2-Quellstand und die APK-SHA-256 sind im Changelog dokumentiert.
- Nach dem Build mit dem privaten Signierschlüssel der A-Reihe (`Signierschlüssel-A-Reihe` in Drive) signieren und Zertifikatsfingerabdruck mit CHANGELOG abgleichen. Auch alle Split-APKs des EDEKA-Dienstes brauchen die passende Signatur. Keine APKs oder Schlüssel in GitHub.

## Einstieg, Navigation und UI
`app/src/main/java/de/ernaehrung/demo/` ist der Kotlin-Quellstamm (Gradle Android-Namespace `de.ernaehrung.demo`).
- `MainActivity.kt` öffnet die aktuelle Compose-Oberfläche `LocalWorkspaceApp.kt`; Navigation nach Start, Planung, Bestände, Einkauf und Mehr, gemeinsame ViewModels und Aufgabenrouten. Die historische Demo-Tour ist entfernt.
- `ui/c09/design/` enthält das hierarchische Glasdesign, schwebende Navigation, Sheet- und Workspace-Komponenten. Historische Paketnamen wie c09, c13, c14 sind intern und kein Build-/Release-Kanal.
- `ui/c13/C13Planning.kt`: Kalender, Rezepte und Planungsablauf. `ui/c14/EGStock*.kt`: Bestandsverwaltung, Scanner und Dialoge. `ui/c14/C14Shopping.kt` und `C14ShopModel.kt`: Einkaufsliste, Express-Shopping, Preise und Planungshandoff. `ui/c14/EGCooking.kt`, `EGReceipt.kt`, `EGRecipeEditor.kt`, `EGPreferences.kt`: Fachdialoge.
- `ui/c14/C18PricesScreen.kt`, `C18PriceModel.kt`, `A1ArticlePrices.kt`: Preisübersicht und Vergleich. Viele gemeinsame Fachansichten liegen weiterhin in `ui/screens/`; nicht aufgrund historischer Namen löschen. Gemeinsame Gestaltungskomponenten in `ui/Components.kt`.
- Die Glas-UX ist die einzige produktive Oberfläche; der frühere globale C09-Modusschalter samt alternativen Zweigen ist entfernt. Gemeinsame Fachkomponenten bleiben. Der direkt aufrufbare Fachansichten-Testbereich in LocalDataContent ist noch von der produktiven Navigation getrennt und kein zweiter Build-Kanal.

## Persistenz und Geschäftslogik
- `data/local/FoodDatabase.kt`: Room-Datenbank Version 22. Explizite Migrationen 1→22 und exportierte Schemata in `app/schemas/` bleiben erhalten. Keine destruktive Migration.
- `FoodStore` und Fachoperationen: atomare, idempotente bestätigte Buchungen. Lagerorte, Produktversionen, Chargen, Mengen und Ereignisse; Plan → Bedarf → Einkauf → Bestand → Herstellung/Verzehr. Planungen/Angebote/Modellantworten verändern den Ist-Bestand nicht automatisch.
- Geldwerte in Integer-Cents; Mengen in expliziter Basiseinheit. Fehlende Werte nie zu Null umdeuten. Preisvergleich nach Produktversion, Packungsbasis, Gültigkeit, Filiale, Pfand/Konditionen; ungeprüfte Angebote nicht als bestätigte Einkaufskosten ausgeben.
- `data/integration/` enthält inzwischen lokale Fachlogik und DTO-/Validierungsgrenzen (keine externen Zuliefereraufträge). Die Rezept-JSON-Ressource und Validierung bleiben, weil sie aktive Import-/KI-Logik absichern. Sie sind technische Schnittstellen, keine Organisationsverträge. Die nicht angebundene externe Zulieferer-Preisübergabe und die alte Einkaufsoptimierung sind entfernt. Rezeptimporte mit angeforderten Angebots-Snapshots bleiben ohne aktuell autorisierte Quelle gesperrt; Live-Preisvergleich und Bestätigung von Käufen laufen weiterhin über die produktiven Fachpfade.

## Preise und Händler
- `data/offers/`: `LiveOfferRuntime`, `ReviewedOfferSources`, `DynamicRetailerDirectory`, `NearbyOfferDirectory`, händlerspezifische Decoder/Kataloge, HTTP, Standort-/Filialauswahl und Gültigkeit. `ui/LiveOffersViewModel.kt` teilt Abfragen/Ergebnisse mit Einkauf und Preisoberfläche.
- Konfigurierte stationäre Händler: REWE, Lidl, ALDI Nord/Süd, PENNY, Kaufland, EDEKA, Netto Marken-Discount, Netto Schwarz; die Präsenz eines Händlers ist kein Beweis eines aktuellen Preises oder einer funktionierenden Live-Verbindung. Knuspr bleibt zurückgestellt. Quelle, Land, Filiale und Datum sind getrennt zu prüfen. Konkrete Profile in `app/src/main/assets/reviewed-live-offer-sources.v1.json`.
- Einkaufswünsche werden in g, ml oder Portionen gespeichert. Ab A3 (Entwicklungsstand) kann beim Hinzufügen eines Artikels die Eingabeeinheit „Packungen“ gewählt werden: positive ganze Anzahl × Katalog-Packungsinhalt bzw. manuell angegebener Inhalt; Speicherung und Abgleich unverändert in der Basiseinheit.
- A1: je Einkaufsartikel alle gefundenen Filialen, zuerst vergleichbare Gesamtkosten, danach andere verfügbare Preise, unbekannt zuletzt. Zunächst höchstens drei anzeigen, erweiterbar; ohne Preis „–“, Angebote explizit markieren. EAN/Produktversion vorrangig; Namensvergleich muss Artikelattribute erhalten. Anzeige-Schätzwerte nicht als bestätigte Warenkorbpreise behandeln.
- EDEKA Minden-Hannover: `EdekaPriceServiceClient.kt`, `EdekaPriceBridge.kt`, `easy-shopper-markets.v1.json`; eigener, separat installierter Dienst `com.pentlandfirth.whizcart/de.expressshopping.pricebridge.PriceService`. Android AIDL `app/src/main/aidl/de/expressshopping/pricebridge/IPriceService.aidl`: getStatus, searchProducts, getProductByEan, setCurrentLocation, ensureMarketSession, stopService. Client bindet per Signaturberechtigung QUERY_PRODUCTS; Dienst und EG müssen kompatibel signiert sein. Dienst-XAPK liegt im gleichen Drive-Buildordner. Der private Modulbaukasten easy-shopper bleibt bis zur gesicherten Übernahme seiner benötigten Build-Skripte separat; kein privater Quellcode wird in das öffentliche Hauptrepository veröffentlicht.
- Netto Schwarz: `C21NettoSchwarz.kt` und `PublishedOfferHttpSource.kt`. Der separate private Netto-Scan&Go-Prototyp ist keine Gradle-Abhängigkeit dieses Builds. Seine etwaige spätere Anbindung ist unabhängig zu entscheiden.

## KI, Erkennung und persönliche Daten
- `ui/screens/C11RecipeChat.kt`, `data/ai/GeminiCloudClient.kt`, `DirectRecipeModels.kt`: Chat, Kontext und Aufruf; Gemini 3.5 Flash-Lite konfiguriert. Eingaben aus Vorrat/Wunsch/Vorlieben mit Rezeptvalidierung, Speicherung nur bestätigt. Lokale Nano-Option über `nano-runtime` (Java-SDK-Brücke zur Vermeidung inkompatibler Kotlin-Metadaten).
- `data/recognition/`: Barcode, Open Food Facts und Bon-/Bild-OCR (lokales ML Kit). Scan- und Vorschlagsdaten sind kein Buchungsnachweis.
- `data/fitness/`, Health Connect, Körperwerte und Trainingshistorie; private Daten lokal, optionale Berechtigungen. `data/backup/`: expliziter Export/Import. Zugangsdaten und private Gesundheitsdaten niemals im Repository.

## Weitere Entwicklung
Nur Nutzerfeedback zum aktuellen Build umsetzen. Build-Identität, aktuelle Entscheidungen, Migrations-/Schnittstellenanforderungen und reale Händlergrenzen hier pflegen. Keine separaten Zulieferer-, Status- oder Prüfberichtarchive. Nicht genutzte Fallbacks erst entfernen, wenn ihre Abhängigkeiten geprüft sind.
