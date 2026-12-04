# Nano 4 Fast auf dem Pixel abnehmen

Der Test verwendet den normalen Launcher und den normalen Rezeptablauf. Dieses isolierte Profil entstand in `aa3cf470b8cafae39a6b04c1ca873f24c4851120` auf dem vorherigen Beta-Kandidaten `ecfb06bcc79b2bc14f2120768be854764ce1e554`, ausschließlich mit Debug-Buildprofil, Manifest, Profilprüfer, dessen Tests und diesem Ablauf. Für den tatsächlichen Nachweis den geprüften vollständigen gemeinsamen Kandidaten samt separat integrierten und abgenommenen Arbeitspaketen verwenden; vor dem Build dessen exakten Commit und Tree-SHA festhalten.

## Isoliertes Paar vorbereiten

Den vorhandenen privaten, quellengebundenen Pixel-Build nach Koordination mit dem Hauptagenten verwenden. Der Producer muss das Nano-Overlay ausdrücklich auswählen und die beiden resultierenden Manifeste mit `--nano-recipe` prüfen. Der Standard-Producer für die tägliche Navigation verwendet weiterhin sein eigenes Profil. Das Paar aus dem alten Compact-Modelltest enthält keinen normalen Launcher.

```sh
test "$(git rev-parse HEAD)" = "$EG_APPROVED_SOURCE_SHA"
token="r${GITHUB_RUN_ID}a${GITHUB_RUN_ATTEMPT}"
bash gradlew --no-daemon --max-workers=2 -PegPixelNativeAcceptance="$token" \
  -PegPixelNanoRecipeAcceptance=true :app:assembleDebug :app:assembleDebugAndroidTest
app=app/build/outputs/apk/debug/app-debug.apk
test=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
apkanalyzer manifest print "$app" > "$RUNNER_TEMP/nano-recipe-app.xml"
apkanalyzer manifest print "$test" > "$RUNNER_TEMP/nano-recipe-test.xml"
python3 tools/pixel_acceptance/verify_profile.py "$token" \
  "$RUNNER_TEMP/nano-recipe-app.xml" "$RUNNER_TEMP/nano-recipe-test.xml" --nano-recipe
```

Wie beim bestehenden Profil vor dem Einsatz beide APK-Signaturen und den gemeinsamen Signer prüfen. Quell- und Producer-SHA, Lauf und Versuch, privates Artefakt, ZIP-/Record-/APK-SHA-256 sowie die beiden tatsächlich installierten Paketidentitäten festhalten. Der Name lautet `de.ernaehrung.demo.localrunner.acceptance.<token>`, das Testpaket endet auf `.test`. Das App-Manifest erlaubt genau die beiden bereits im Compact-Profil belegten AICore-/Netzstatusberechtigungen. Beide Pakete sind ohne `INTERNET`. Das Testpaket behält die bestehende Plattforminstrumentierung für Navigation. Die Rezeptabnahme erfolgt durch den Gerätebesitzer an der normalen App.

## Bedienung und erwarteter Befund

1. Im gemeinsamen exklusiven Pixel-Zeitfenster nur das verifizierte Paar auf dem Pixel 9 Pro XL/API 37 verwenden. In der frischen App einen eindeutig synthetischen Katalogartikel mit bestätigter Mengengrundlage und bekannten Allergenen anlegen. Für die Basiszählung `food-local-sandbox.db` ausschließlich im isolierten Paket lesend inspizieren. Android-Build und AICore-Version festhalten. Falls das bereits freigegebene Fast-Modell fehlt, diesen Zustand dokumentieren und den Lauf beenden.
2. `Mehr` → `Rezepte & Küche` → `Rezeptvorschläge und JSON-Import` → `Rezept mit ChatGPT oder anderer KI entwerfen` öffnen. Einen konkreten synthetischen Wunsch mit zwei Portionen, bewusst gewähltem Ausschluss und nur der synthetischen Produktversion einstellen. `Gemini Nano 4 Fast` wählen und die Verfügbarkeit prüfen. `Gewähltes Modell bereit` mit expliziter Fast-Kennung festhalten. Eine allgemeine Nano-4-Kennung reicht nicht.
3. Im kontrollierten Offline-Testbereich des Besitzers ohne Internetzugang arbeiten. Das Generierfenster mit Uhrzeit und Netzbeobachtung gemäß [Direkter Rezept-KI](DIREKTE_REZEPT_KI.md) belegen. App-Manifest, Offline-Bedingung und separat zurechenbarer AICore-Verkehr sind eigenständige Beobachtungen. System- oder Sperreinstellungen im Rahmen dieses Ablaufs unverändert lassen. Die Anfrage lokal vorbereiten und einmal auf `Mit ausgewähltem Modell direkt generieren` tippen. Dieselbe Fast-Kennung bei `Direkte Antwort von …`, den vollständigen v1-Entwurf mit zwei Portionen und den wirksamen Ausschluss festhalten. Importfehler, andere Modellkennung, Netzbefund ohne eindeutige Zuordnung oder fehlende Antwort bleiben als konkrete offene Befunde erhalten. Keine ungeprüfte Wiederholung.
4. Vor jeder Bestätigung den Entwurf und die unveränderten Datenbankzählungen dokumentieren. Jede Zutat unabhängig gegen die angezeigte Produktversion, Menge und RAW-/COOKED-Grundlage prüfen. Die separate Zutatenprüfung in der App bestätigen. Der Gerätebesitzer führt die anschließend verlangte System-Anmeldung persönlich am bestehenden lokalen Anmeldedialog aus. Keine Automatisierung, Erfassung oder Änderung der Geräteanmeldedaten. Die App muss nun die protokollierte Bestätigung und den noch fehlenden Speicherschritt anzeigen.
5. `Geprüfte Rezeptversion jetzt speichern` separat antippen. Die sichtbare gespeicherte Rezeptversion und den Eintrag in der Rezeptbibliothek prüfen, danach die Datenbank erneut lesend inspizieren. Kein Herstellen oder Verzehren in diesem Lauf. Ein erfolgreicher Rezept-Nachweis setzt die Schritte bis zum gespeicherten Rezept voraus. Ist der Besitzer für die Anmeldung nicht verfügbar, endet der Nachweis bei der zuletzt tatsächlich beobachteten Stufe.

Für den synthetischen Datensatz nur Zählungen und die Zuordnung der gespeicherten Rezeptversion sichern. Vor Bestätigung bleiben alle Werte gegenüber der Ausgangsprobe unverändert. Nach Gerätebestätigung und Speichern kommen genau eine Operation `RECIPE_DRAFT_ATTESTED_CONSENT_V1`, eine zugehörige `RECIPE`-Operation und eine Rezeptversion hinzu. `batches`, `stock_movements` und `consumption_events` bleiben in allen Phasen unverändert.

```sql
SELECT kind, COUNT(*) FROM operations GROUP BY kind ORDER BY kind;
SELECT COUNT(*) FROM recipe_versions;
SELECT COUNT(*) FROM batches;
SELECT COUNT(*) FROM stock_movements;
SELECT COUNT(*) FROM consumption_events;
```

Das Ergebnis umfasst ausschließlich den isolierten Test, die Paket- und Modellidentitäten, belegte Phasen und redigierte Befunde. Keine Geräteanmeldedaten, persönlichen Daten, vollständigen Prompts oder Antwortprotokolle aufzeichnen.
