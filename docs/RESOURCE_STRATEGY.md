# Ressourcennutzung und nachweisbare Laufzeitevidenz

Ziel ist der kürzere kritische Pfad zur [vollständigen Abnahme](QUALITY_MATRIX.md), nicht maximale Agentenauslastung. [AGENTS](../AGENTS.md), [Arbeitsgraph](DEVELOPMENT_WORK_GRAPH.md) und [manuelle Wiederaufnahme](INTEGRATION_IDLE_RECOVERY.md) gelten unverändert.

## Beobachteter Ausgangsstand am 30.11.2026

| Messung | Ist-Beobachtung |
| --- | --- |
| Lokaler Executor | 9 zugewiesene logische CPUs; 9,73 GiB RAM, bei erster Engpassmessung 2,52 GiB verfügbar, kein Swap; /workspace 1,67 GB und /tmp 1,38 GB frei; gemeinsame Entwicklungsumgebung 4,54 GB. Cgroup nicht gemountet, keine vollständige globale Prozess-/Lockansicht. |
| Tatsächlicher #325-Visualrun | Drei getrennte APK-Builds dauerten 4:34, 3:29, 4:37 Minuten; Emulatorstart bis Aufnahme ca. 72–84 s; Hostanalyse 1,47–4,79 s. Original-ZIPs 11.348.034 B Katalog, 24.236.223 B Backup, 4.548.191 B Fitness; keine Aussagen über nicht gemessene Runner-CPU-Peaks. |
| Selektive Sichtung #325 Katalog | Vollständige Prüfung des ZIP und seiner internen Hash-/Zeitbezüge 103,3 ms; Backup 263,1 ms; Fitness 26,0 ms bleibt NOT_EVIDENCED. Danach vier benötigte Dateien zusammen 40.441 B / 53.248 B allokiert / 0,64 ms, gegenüber Vollkopie 12.035.260 B / 12.132.352 B / 49,48 ms (ein gepaarter Versuch auf tmpfs). |
| Kontrolllauf #322 | Mit/ohne Aufzeichnung, gleiches APK-Paar, Profil und Commit: 179/193 bzw. 175/209 als janky gemeldete HWUI-Frames; P50 65/53 ms, P95 200/150 ms; Ereignisabfolge 22,457/19,280 s. Je 120 Rohzeilen, unterschiedliche Zahl gerenderter Frames. Beobachtung, **kein** kausaler FPS- oder Overhead-Beweis. |

Quellen: [#325 animierter Originallauf](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46324284609), [#322 animierter und Renderkontrolllauf](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46320198694). #326 führt seine vier Szenarien und einmaligen Renderkontrolllauf am eigenen Head durch; kein neuer PASS, bevor Originale ausgewertet sind.

### Zweite gemessene Renderkontrolle

[#326 (6b8c0650)](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46326733996) verglich dasselbe Katalog-APK-Paar und Emulatorprofil mit und ohne Aufnahme. HWUI meldet 181/194 bzw. 238/288 janky Frames (93,30 % / 82,64 %), je 120 Framestats-Rohzeilen; Markerzeit 23,024/22,516 s. Verschiedene absolute Framezahlen, zweite Beobachtung ebenfalls kein kausales Ergebnis und keine nachträglich durchgeführte FPS-Schätzung. Originale: Katalog 255 Frames/20 Marker, Backup 601/16, Fitness 198/14, IME/Scrollen 234/14. Alle vier Szenarien RECORDED_AND_ALIGNED. Die Sichtprüfung ist getrennt von diesem Status zu dokumentieren.


## Zentrale Ressourcenzuteilung

- Vor größeren Builds/Videoanalysen lokalen freien RAM, Dateisysteme, bereits zugewiesene Gradle-Homes, Worktrees und gegebenenfalls Prozesse prüfen. Nicht beobachtbare globale Locks oder Cloud-Runner-Spitzen als unbekannt behandeln.
- Ein schreibbares Gradle-Home hat genau einen Build-Besitzer. Hauptagent reserviert kurzfristig KSP-/Gradle-Fenster mit konkreten Tasks und beendet die Reservierung nach dem Lauf. Vor schwerem Lauf erneut messen; aktuell bei weniger als 2 GiB MemAvailable keinen neuen gezielten JVM/Compose-Lauf starten. Spitzenbedarf plus Reserve berücksichtigen, statt universelle Kapazität anzunehmen. Keine Cachekopie allein für Auslastung.
- Kompilierte echte Abhängigkeiten für fokussierte Gegenproben verwenden, wobei Host, Compiler, Robotest und echtes Gerät getrennt ausgewiesen werden. Geänderte Room-DAO mit echtem KSP verarbeiten. Vor vollem Build Integrationsstand einfrieren; CI auf frischen getrennten Emulatoren bevorzugen. Gezielt nur fehlgeschlagene oder neue Teststrecken wiederholen, bereits gültige Belege nur bei nachgewiesen gleicher Basis und unverändertem Kriterium übernehmen.
- Größter identifizierter Workflowgewinn: APK-Paar je exaktem Visual-Workflow-Head einmal bauen, mit Commit, beiden SHA-256, Artifact-ID und Producer-/Consumer-Attempt binden; Szenarien laden das verifizierte Paar herunter, installieren es getrennt und prüfen weiterhin die installierten Bytes. Bei fehlendem, falschem oder abgelaufenem Bundle vor Emulatorstart abbrechen. Kein Verzicht auf native Instrumentierung oder Animationen. Der Build-once-Umbau ist lokal implementiert und mit 7/7 Provenienztests, der lokalen Visual-Suite (7/7) und actionlint geprüft. Ein GitHub-Lauf mit identischem installiertem APK-Paar pro Szenario und gemessenen Build-, Download- und Analysezeiten steht noch aus; keine geschätzte Einsparung als Messwert ausgeben.
- Aufzeichnung endet im Emulatorjob. Offline Frame-/Zeit-/Referenzanalyse aus demselben Original getrennt ausführen und Originalzeitreihe erhalten. Kein zusätzlicher CI-Job allein zum Auslagern einer wenige Sekunden dauernden Analyse. [Visuelle Abnahme](VISUAL_RUNTIME_ACCEPTANCE.md) und vorhandene Aufzeichnung/Renderkontrolle bleiben verbindlich; bei zeitlicher Änderung kontrolliert mit/ohne Aufzeichnung wiederholen.

## Speicher und Aufbewahrung

| Ort | Zweck | Regel |
| --- | --- | --- |
| Git | Quellcode, Tests, kleine unabhängig geprüfte Referenzen, Entscheidungs-/Belegindex | Keine großen mehrfachen APK-/Video-ZIPs in die reguläre Historie. |
| GitHub Actions | Ursprüngliche commit-/APK-gebundene Testausgabe | Tatsächliche Artifact-ID, SHA-256, Run/Attempt, Ergebnis und Ablaufdatum festhalten. Geräte-/Hostarchive von #323 laufen am 06.12.2026 ab, die beiden Visualarchive am 29.12.2026. |
| Privater Google-Drive-Projektordner | Ausgewählte dauerhafte byteidentische eigene Testoriginale mit Ablauf- oder Verlustgefahr | Unter Ernährungsgedächtnis / Entwicklung – Testnachweise nach PR und Commit ablegen; keine bestehende Freigabe ändern. Vor Ablage Herkunft, Inventar, Hash und synthetische Daten/keine Zugangsdaten prüfen. Fremdgeschützte oder personenbezogene Inhalte nicht unautorisiert veröffentlichen. |
| Lokaler Scratch | Flüchtige gezielte Kopien und aktuelle Entwicklungs-/Compilerartefakte | Nur nachvollziehbar entbehrliche eigene temporäre Extrakte freigeben; kein fremder Arbeitsstand, keine benötigte Buildumgebung. Vor Löschung Besitzer/Abhängigkeiten, Quelle, exakte Hashes, erneuten Abruf und verbliebenen Speicher prüfen. |

**Verifizierte erste Auslagerung:** [#323](https://github.com/ecora2003-max/Ernaerungsgedaechnis/pull/323) Head `38e30b98d34cd0445eb09b8544fa1b8b96b82f67` (Baum `b7921d8cdec68077e05af52ae2c9e2dc04e9c188`), Main-Merge `bbf6d2434fd6f3ee59bc4c9e0c6691e51ebebeb4`. Die fünf lokalen ZIPs wurden anhand des jeweiligen GitHub-Digests, CRC, Inventars und einer gezielten Prüfung auf starke Schlüsselindikatoren kontrolliert, unverändert in den privaten Drive-Unterordner `PR-323 – 38e30b98 – geprüfter Main-Baum` kopiert und alle fünf erneut vollständig gelesen. Alle SHA-256 stimmen. Die Zielablage ist nicht freigegeben; persönliche Ernährungsdaten wurden nicht gelesen. Der gleichfalls byteverifiziert zurückgelesene private Index `PR-323-38e30b98-archive-index.json` verbindet beide Ablagen (SHA-256 `8790a841c0b72ad6eec387e906f918b3fc4d0927413fd3829ab25636d53876a5`). Drive-IDs werden nicht in öffentlichen Projektdokumenten verteilt.

| GitHub-Original | Artifact-ID | SHA-256 |
| --- | --- | --- |
| Host | 15334094066 | `dc91919f3f35b9da5f6b05aa3e3fbb00b3feb5a0d2acd04e99c45afb54a2761b` |
| API26 | 15334608778 | `4a7f39354111c635bd3ba0cfeff7ceefa6ce4f9fef9f8ad7321aa396893fcdbe` |
| API35 | 15335288423 | `1527bacb99613922550727bb792d523d2f128611a40f93aa2eb39bcc3807eddb` |
| Katalog | 15335335279 | `7fa17c67fa66690b092d9f5b78f8c4baa067e55bd9df6f9a472ad83f4800aaa5` |
| Backup | 15335186285 | `babcd3e1fe081d141150354c1eab6e5febd109438a9685a4f6a97e3275d8b993` |

Diese Sicherung gilt für die beschriebenen Originale (38.301.521 B zusammen), nicht für zusätzliche ungeprüfte Tests oder allgemeine Händlerfreigaben. Es wurden keine aktiven lokalen Originale oder Caches gelöscht. Nach expliziter Abstimmung aller fünf anderen Spezialisten wurde ausschließlich der saubere, nachweislich ungenutzte Worktree `eg-shopping-midnight` ohne Force entfernt. Sein vollständig lesbarer Branch-/Git-Anker `81d73082a0e733215438ee08dde02e24954f6b30` blieb erhalten. Kein ignorierter Inhalt oder Harnesspfad; `du` 415.600.640 B, `df` frei 1.586.401.280 → 2.001.915.904 B (+415.514.624 B). Vier lokale synthetische Körper-Host-XML wurden separat byteidentisch gesichert (10 Fälle, kein Fehler/Skip, 2.873 XML-Bytes; Zuordnung über Worktree, kein eingebetteter Commit-Nachweis). Andere Worktrees, Originale und Caches blieben unverändert. Bei neuen Ergebnissen nur relevante Originale archivieren, vorhandene Hashes deduplizieren, Kapazität und Schutzbedarf prüfen. Keine Hintergrundautomation einrichten oder reaktivieren.

## Tatsächlich implementiertes lokales Werkzeug

[resource_evidence.py](../tools/resource_evidence.py) liest ein Original-ZIP standardmäßig ohne Extraktion, verifiziert unabhängigen Archivdigest, Eintragsinventar, interne Hashes, Commit/APK/Profil/Szene, tatsächliche Ereignisse und gespeicherte Videozeitbezüge. Der Ergebnisstatus wird **nicht** umgedeutet. Der Prüfer muss weiterhin dynamische sichtbare Kriterien und Originalframes unabhängig beurteilen.

```sh
python3 tools/resource_evidence.py ORIGINAL.zip --sha256 GITHUB_SHA256 --commit HEAD_SHA --scenario catalog
# optional nur benötigte Bestandteile materialisieren:
python3 tools/resource_evidence.py ORIGINAL.zip --sha256 GITHUB_SHA256 --commit HEAD_SHA --scenario catalog --extract capture.json --extract visual-result.json
# --cache VERZEICHNIS plant, --apply löscht nur unveränderte durch dieses Werkzeug erzeugte Kopien
# während externer Sichtung: flock -s CACHE_VERZEICHNIS ANALYSEBEFEHL
python3 -m unittest discover -s tools -p 'test_resource_evidence.py'
```

Für Belege aus dem Build-once-Workflow zusätzlich `--require-shared-build` verwenden. Das Werkzeug verknüpft beide archivierten Hersteller-/Verbrauchernachweise mit dem ZIP-Inventar, Capture-Hash, tatsächlichen APK-Hashes und Producer-/Consumer-Attempt. Ohne erforderliche oder bei inkonsistenter Provenienz wird keine Wiederverwendung oder Extraktion freigegeben. Fünf Hosttests (inkl. falscher oder fehlender APK-Provenienz), ältere unveränderte #326-Originale weiterhin lesbar. Der Originalpfad bleibt schreibgeschützt. Symlinks, Pfadflucht, unregistrierte/geänderte Dateien und aktive Lesesperren sind Löschhindernisse. Der Hauptagent gibt echte Bereinigung erst nach Bestandsabgleich frei. Diese Regeln gelten auch bei einer technischen Unterbrechung.

### Weitere kontrollierte Freigaben am selben Tag

Bei nur ca. 236 MiB freiem tmpfs keine zusätzlichen großen Testprozesse gestartet. Nach Eigentümer-/Harnessabgleich und tatsächlicher Lesbarkeit der Git-Objekte ausschließlich folgende weitere entbehrliche Kopien freigegeben:

| Kopie | Erhaltener Anker | Gemessener zusätzlicher freier Platz |
|---|---|---:|
| Visual-Build-once-Worktree | `5389ba2d1`, integriert; nur zwei reproduzierbare .pyc | 415.387.648 B |
| Receipt-Metric-Worktree | `122cf0891`, vier referenzierte Quellen zuvor byteidentisch gepinnt (43.659 B), 282 Scratch-Harnessdateien geprüft, keine offenen CWD/FD; fünf Nichtnutzungsbestätigungen | 415.318.016 B |
| Sechs historische Visual-Extraktordner | 213 Dateien mit ursprünglichen ZIPs bytegenau abgeglichen; Index SHA256 `aeb9a0f48e247c55889894f451ecadc4d004e91529a14cc08980bf3bc7ce352d`; Original-ZIPs danach erneut verifiziert | 106.528.768 B |

Zusammen mit dem ersten Worktree rund 1,35 GB zusätzlicher freier Speicher in getrennt gemessenen Fenstern. Aktive Worktrees werden für Folgepakete wiederverwendet; weder Buildcache noch ursprüngliche Nachweise oder Nutzerdateien gelöscht. /tmp um 01:23 wieder 1.393.831.936 B frei; Werte können durch laufende Prozesse schwanken. Die Zahlen sind tatsächlich gemessene Differenzen, keine Garantie für zukünftige Kapazität.

### Offline-Werkzeugprüfung ohne erneuten Download

Der integratorische Tooltest verlangt unter anderem einen echten Gradle-Prozess für fünf UTP-Fixture-Modi. Im netzbeschränkten Executor scheiterte der ungeänderte Wrapper am Distributionsdownload. Mit `EG_TEST_GRADLE` auf der vorhandenen Gradle-8.13-Distribution, vorhandener JDK-17-Installation und exklusiv reserviertem gemeinsamem Gradle-Home wurden die Tests tatsächlich erneut ausgeführt: 53/53 Tooltests in 11,627 s, Sheets 28/28, Visualanalyse 7/7, unabhängige Referenzen 8/8. Keine neuen Cachekopien. Der erste negative Lauf bleibt als Infrastrukturfehler eingeordnet.


### Zweites abgeschlossenes privates Originalarchiv

Für [#326](https://github.com/ecora2003-max/Ernaerungsgedaechnis/pull/326) (`6b8c0650bcea3cc30ed8d1a24e6e2efcc5e640ce`, integrierter Baum `dece43d4ea9922e18cdf81939de8982bf5b87bed`) wurden 9 GitHub-ZIPs (Host, API26/35, vier animierte Szenarien, Renderkontrolle, Live) mit 61.673.962 B in einen eigenen privaten Drive-Unterordner kopiert. Alle Originale und der 5.446 B große Index vollständig zurückgelesen und bytegenau verifiziert; alle neun SHA256 stimmen mit GitHub überein. Index SHA256 `6a05d77adf25febc48a3279fa2f04745418f01cd0f2450fd3ae3279630d03f80`. Eigentümer-only laut tatsächlicher Berechtigungsrücklesung. Keine Freigabeänderung, keine lokalen Löschungen, keine produktiven Nutzerdaten. Beleg für Netto bleibt HTTP403/0, nicht durch Sicherung umgewertet.

### Phasenbezogene Runner-Beobachtung

Die neue [runner_resource_observation.py](../tools/runner_resource_observation.py) umhüllt genau einen echten Build-, Capture-, Analyse- bzw. Renderkontrollaufruf. Linux-Gesamt-CPU-Zähler (Benutzer-/Systemticks ohne doppelte Guest-Ticks, Idle einschließlich IO-Wait), MemAvailable, freie Bytes auf Workspace und temporärem Dateisystem werden beim Start, alle zwei Sekunden und am Ende gelesen. Rohmessungen und Zeitbezug bleiben erhalten. Der Prozess bleibt synchron; keine Dauerausführung, kein Argument-/Umgebungsdump. Die Ausgabe ist separat vom Kernnachweis und erhält Git-Head, Run/Attempt, Szenario sowie APK-Artefakt-ID, Manifest-Hash und Producer-Attempt; die Build-Messung wird nach Upload an den echten Producer-Manifesthash gebunden. Fehlende Samples sind INCOMPLETE; sie fälschen weder den App-Exitcode noch einen Leistungsnachweis. Aufzeichnen und Renderkontrolle bleiben separate frische AVDs mit 1×-Animationen.

Vier lokale Tests prüfen reale Childprozess-Exitcodes, Linux-Zählerberechnung, fehlende Messwerte und unmögliche Tickdifferenz; actionlint grün. Der tatsächliche lokale Kurzlauf (2,115 s, 3 Samples, 9 logische CPUs, 79,003 % beobachtete Host-CPU, 3.922.972.672 B minimal verfügbarer RAM, 1.380.655.104 B minimaler tmpfs-Freiraum) fand parallel zu weiterer Entwicklung statt; das ist **keine** isolierte Build- oder Renderleistungsmessung und kein Kausalbeweis. Erste tatsächliche GitHub-Runner-Messung wird am später publizierten Folgehead geprüft; es ändern sich keine fachlichen Abnahmeschwellen. Samplerwerte bleiben hostweit und diskret, keine Prozessspitzen oder Emulator-FPS.


### Erste reale Build-once-Messung

[Original-Visualrun #327](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46330218861), Head `a4a76077f3c90a1130c51e1215ffb5897429e009`: Produzent [15337129518](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46330218861/artifacts/15337129518) lieferte 69.795.015 B, SHA256 `3b746f76b49a42a720910c01e72c8fefbf415082c42839ae5a766ef30e295a66` (vollständig aus Original geprüft). App `150bcbfeeefd35ccb81b06962f7562bb5ba450c5a797c5529a580b7bc56b1da1`, Instrumentierung `0e497984327a4e9680108a5431b087dbe6513ea34818658e3854b7056cc4cfea`, Producer-Manifest `6823a495a5bd7529f5659418f6fd7380a5f90008629f7a7ea7e9bdd6ca15a471`. Alle sechs Konsumenten haben das tatsächlich installierte Paar mit Original-ZIP, 1× Animationen, Geräteuhr und insgesamt 114/114 Markern verifiziert; Katalogreferenz MATCH. Zu jeder Sichtabnahme eigenes Review.

| Tatsächliche Beobachtung aus Logs | #326 | #327 |
| --- | ---: | ---: |
| Gradle APK-Builds | 4 | 1 |
| Summierte Gradle-Buildzeit | 826 s | 191 s |
| Summe von erster bis letzter Logzeile der Jobs | 1.845,1 s | 1.712,2 s |
| Früheste bis späteste Logzeile | 489,2 s | 612,8 s |
| Szenarien | 4 | 6 |
| APK-Downloadzeit über Konsumenten | nicht vergleichbar | 23,7 s |

635 s bzw. 76,9 % weniger summierte Buildzeit; 132,9 s weniger summierte Log-Jobzeit bei zwei weiteren Szenarien, aber 123,7 s mehr verstrichene Logspanne. Keine Abrechnungs-, Wallclock-kritischer-Pfad- oder CPU-Kausalbehauptung. Renderkontrolle [15338370937](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46330218861/artifacts/15338370937) SHA256 `973e80865335fd07683da2c843df85abbef024d93bed305d20f567273ea3259a` bei demselben Paar/Profil: 247/259 janky mit Aufzeichnung vs. 185/193 ohne, 95,37 % vs 95,85 %, P95 300/350 ms, je 120 HWUI-Zeilen, 20 Marker. Hohe beobachtete Jankwerte auch ohne Video; **kein** Nachweis flüssiger Animationen und kein isolierter Video-Overhead-Beweis. Weitere kritische Prüfung erforderlich; Qualitätsgates bleiben.


### Abgeschlossenes #327-Originalarchiv und nächste unabhängige Messung

Der exakte #327-Head ist im geprüften Main-Baum integriert. Zwölf originale CI-ZIPs (177.849.242 Byte einschließlich des gemeinsam gebauten Debug-/Test-APK-Paars) wurden einzeln vollständig in das private Projektarchiv übertragen, aus Drive zurückgelesen und byteweise sowie per SHA256 bestätigt; der separate Provenienzindex ist ebenfalls rückgelesen. Keine Öffentlichkeit, privaten Daten, produktiven Käufe oder Release-Artefakte. Lokale Kopien erst nach ausdrücklichem Besitzer-/Abhängigkeitscheck freigeben; die Liste zusätzlicher Freigabekandidaten bleibt beim Hauptagenten.

Der neue optionale, vom Video getrennte Startlauf auf API35 soll mit dem gleichen APK-Paar jeweils die sichtbare Startüberschrift und den aufgelösten Produktzähler erfassen: zwei Kaltstarts und ein Warmstart, Launcher-Timing und separate optionale Trace-Wiederholung. Die Pixeltests erkannten die untersuchten echten #327-Start-, Launcher- und Menüframes korrekt; 17 Visual-Hosttests auf neuem Register bestanden. Keine verlässliche Performance-Schwelle aus einem Einzelprofil ableiten. Telemetrie und Proben können selbst Aufwand erzeugen, weshalb separate kontrollierte Läufe erforderlich bleiben.


**Dritte kontrollierte Freigabe (30.11., 02:13 MEZ):** Drei vollständig rekonstruierbare Robolectric-Nativeruntime-Extraktionen (714 eigenständige Dateien) wurden einzeln gegen das erhaltene Original-JAR SHA256 `2f4e879b00eed634d0e43353ecff80db4d5ce24b3b213d1e6053cb21b0ced10f` bytegeprüft. Nach explizitem Agenten-Handoff, geschlossenem JVM-Fenster und wiederholter Prozess-/FD-/maps-Prüfung wurden genau diese Kopien entfernt. Belegte Dateiblöcke 626.577.408 B; gemessener Netto-Freiraum im veränderlichen tmpfs 734.744.576 → 1.180.745.728 B (+446.001.152 B). Anschließend zwei aus Original-ZIPs hashverifizierte Videorepliken mittels existierendem Werkzeug sowie 44 abgeleitete Kontaktbilder nach beidseitiger Freigabe gelöscht: während dieser Stufe 1.180.499.968 → 1.208.569.856 B (+28.069.888 B). Keine Originale, Logs, aktiven Build-Artefakte oder produktiven Daten entfernt; Quell-JAR und sämtliche ZIPs bleiben abrufbar.

Unabhängige Startdiagnose-Gegenprobe: Der alte globale Pixelvergleich akzeptierte ein echtes #327-Referenzlabel auch nach gezieltem Entfernen seiner Schlussziffer. Die endgültige Diagnose isoliert die Ziffer aus der verifizierten Referenz separat und erfordert exakte Pixel für diese Region; Titelkriterium bleibt unverändert. Originalframes 68/69 positiv, Launcher 44/Mehr 78 negativ, manipulierte Ziffer negativ, 8/8 gezielte Hosttests. Endgültige Messung nur am nativen API35-Run; keine pauschale Ursachenzuschreibung: fünf #327-Videofälle hatten die Datenbank bereits vor dem sichtbaren Start eröffnet.


### Weitere gemessene Freigabe und exakter #329-Zwischenbefund (02:30 MEZ)

Ein vierter reproduzierbarer Robolectric-Extrakt (238 Dateien, unverändertes Quell-JAR) wurde nach erneuter Besitzer-/FD-/maps-Prüfung entfernt: 208.859.136 allokierte B, tmpfs netto 770.777.088→937.754.624 B; verfügbarer RAM blieb in diesem kurzen Messintervall unter der 2-GiB-JVM-Schwelle. Erst die danach kontrollierte Entfernung des nicht mehr benutzten, völlig sauberen Worktrees `/tmp/eg-sheets-header-contract` gab die notwendige Kapazität frei. Alle fünf Spezialisten bestätigten fehlende Abhängigkeiten, alle 678 Dateien (414.288.452 Nutzbytes) wurden vollständig gegen Git-Blobs und Dateimodi abgeglichen, keine ignorierten/untracked Dateien. Ausschließlich normales `git worktree remove` ohne Force; Branch `codex/receipt-reviewed-pack-20261130` / `62d58ecde79c2daeb4b96ada19557eb983558dc6` erhalten. tmpfs 908.648.448→1.324.269.568 B (+415.621.120 B); MemAvailable danach 2.582.832 kB, zuvor blockiertes Native-K2-Fenster gestartet und kompiliert.

Neue Originale auf ausreichend freier Workspace-Platte statt tmpfs ablegen; bereits aktive Dateien nicht unkoordiniert verschieben. Das gemessene Replikatproblem ist gerade bei alten Git-Arbeitskopien groß: sechs versionierte historische APKs belegen je Checkout zusammen etwa 384 MiB. Für reine Quell-/Fokustestarbeit nach Besitzer-/Abhängigkeitstest einen reversiblen **worktree-lokalen** Sparse-Ausschluss ausschließlich dieser APK-Dateien prüfen; die Original-Git-Blobs, Manifest-JSON, geprüfter Hauptcheckout und Release-Verweise bleiben vollständig erhalten. Vorher/Nachher-Status, Git-Blobhashes, wirkliche Platzersparnis, Wiederherstellung und gegebenenfalls notwendige volle Testassets belegen. Kein Entfernen von Git-Objekten oder Repository-Historie.

#329 Head `95a79ae8217cd5fc2d77e44e6c28d98328bc5f8b`: korrigierter Plan grün, Host 1081/1081 inkl. 19 Migrationen. [Visualrun 46333897373](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46333897373): gemeinsamer Producer `15339686035` (ZIP 69.879.599 B, SHA256 `496a7b81d4fc9733844b818e0431bec3de1a3f249b0d169a92c1ccace47fa00c`), Build-Observation 115 Samples, 227,326 s, 81,432 % hostweite CPU und min 11.673.018.368 B verfügbarer RAM. Alle sieben Originalaufnahmen und 152 Marker sind CI-/APK-gebunden; dennoch **Visualworkflow rot**: Launcher-Diagnose in einem Fall Startbaseline schon App (Original zeigt noch vorherige App, obwohl Launcher resumed), und Katalog-Kontrollpaar besitzt verschiedene rohe MCC/MNC-Qualifikatoren. Beide fehlerhaften Originale als solche erhalten. Keine Wiederholung ohne Ursachenreparatur, keine Lockerung von Profil- oder Sichtkriterien. Frisch-/Warmstart Android-Displayed 6.255/1.918 ms, beobachtete Titel/Zahl im selben Sample, keine isolierte Titel→Zahl-Latenz. Physische Performance und optionale unvollständige Perfetto-Spur bleiben offen.


**Tatsächliche Sparse-Maßnahme:** Der Visual-Quellworktree `/tmp/eg-fitness-coverage-ui` war nach Besitzerfreigabe für diesen Fokuscompile ohne historische Release-APKs nutzbar. Genau sechs Git-Blob-bytegeprüfte APK-Dateien (401.893.516 B) wurden durch **worktree-lokales** Sparse-Checkout ausgelassen. Alle Manifest-/übrigen Dateien, vorhandene untracked/ignored Inhalte sowie andere Worktree-Konfigurationen und APKs blieben identisch. tmpfs 1.322.741.760→1.724.538.880 B (+401.797.120 B); reversible Wiederherstellung bei Bedarf `git -C /tmp/eg-fitness-coverage-ui sparse-checkout disable`. Dies verändert keine getrackten Dateien, keine Branchhistorie und keine CI-/APK-Abnahmeregel. Für spätere vollständige veröffentlichte APK-/Download-Assetprüfungen den vollständigen Integrator verwenden, nicht diesen eingeschränkten Quellworktree.

**Zweite bestätigte Sparse-Maßnahme:** P0-Quellworktree `/tmp/eg-p0-deposit`, gleiche sechs Git-Blob-geprüfte historische APKs, 401.893.516 Nutzbytes; tmpfs netto +401.797.120 B. Ausschluss ausschließlich worktree-lokal, bei Bedarf `git -C /tmp/eg-p0-deposit sparse-checkout disable`. Alle übrigen Dateien und die vollständige Integrator-Kopie erhalten. Nach Neustart beide Worktrees weiterhin vorhanden, verfügbarer RAM 4,7 GiB, tmpfs 2,0 GiB frei (Momentaufnahmen).


### Erweiterte Messung der echten Geräte- und Händlerjobs (02:44 MEZ)

Die vorhandene Linux-Phasenmessung um die bestehenden API26-/API35-Build- und Suitekommandos, isolierten Prozessneustart, getrennten Backup-Reinstall und Händler-Live-Gradlelauf erweitert, ohne zusätzlichen Job, zusätzlichen Build oder APK-Download. Rohsamples bleiben im vorhandenen Originalarchiv unter `runner-resource/`, kein verschobener ZIP-Wurzelpfad. Jede Beobachtung bindet exakten ausgecheckten Commit, Run/Attempt, Workload und Phase; APK-Identität aus dem zugehörigen Suite-/Installationsnachweis, keine hochgestufte Hostmessung als Geräte-PASS. Messfehler ändern nicht die Kindprozess-Exitcodes; inkonsistente angeforderte Commitidentität wird abgelehnt. Keine Commandline-/Environment-Dumps, keine eigenen Gesundheitsdaten. Sechs Telemetrietests inklusive echter kurzer Prozesse, 66 nicht-Gradle-Tooltests (65 bestanden, 1 bekannter SDK-abhängiger Skip), actionlint grün. Nach lokalem Wrapper-Netzfehler die tatsächliche vorhandene Gradle-8.13-Distribution/JDK und exklusives vorhandenes Gradle-Home verwendet; fünf UTP-Fixture-Modi im separaten Test grün (8,552 s). Ein echter Geräte-/Live-Lauf mit dieser erweiterten Messung steht aus.

#329 API26 Original 15339099216 SHA256 `3fdcb472163aae761499703150d7263c38d751b7230e5253ef869c0193ff8117` (852.451 B): 39/40, alle alten IDs erhalten; neuer nativer Zähler-/Einzelpreis-/Zeilenpreis-ML-Kit-Fall einzig fehlgeschlagen (leere Warenzeilenliste). Gegensicht: OCR ausgeführt, genaue damalige Rohtextabweichung nicht überliefert. Folgestand verwendet festes eigenes synthetisches Druckbild, zusätzliche genaue Rohtextausgabe bei Abweichung und unveränderte fachliche Assertions. Native Klasse kompiliert, Tesseract-Kontrolllesung ist **kein** ML-Kit-PASS. Privates Archiv einschließlich Fehloriginal 21 ZIPs/216.869.739 B vollständig rückgelesen, Zwischenindex ebenfalls. Keine lokale Originallöschung.

**Diagnostik-Nachschärfung:** Stabile fokussierte HOME mit sichtbarem Launcher-Workspace/Hotseat und zwei zusammenpassenden Bildproben vor Startdispatch (alte Fehlerbildfolge erst am fünften Frame akzeptiert). Katalogpaar erfordert auf beiden AVDs zweimal komplettes originales Referenzprofil inkl. SIM und realen Offlinezustand vor Messung, erste Nachprobe muss exakt passen; kein Normalisieren von MCC/MNC. 26/26 Visual-Hosttests, 7/7 APK-Provenienztests, unabhängige 36 Profilmutationen abgelehnt. Neue echte Vergleichsläufe bleiben ausstehend.


### Historische Kopien nach erneutem vollständigem Privataufruf freigegeben (02:48 MEZ)

26 lokale historische GitHub-Originalkopien (#323 fünf, #326 neun, #327 zwölf ZIPs; zusammen 277.824.725 B) wurden **erneut** vollständig aus bereits privaten Drive-Ordnern zurückgelesen: jeder Byteblock und SHA-256 identisch. Vor Freigabe bestätigten alle fünf Spezialisten und Hauptagent keine aktive lokale Abhängigkeit. Direkt vor Entfernen erneut Pfad, Größe, Dateiblöcke, SHA, device/inode/nlink und Prozessargumente/FDs/Memory Maps geprüft (0 Referenzen). Keine aktiven #329-Originale, Metadaten/Referenzframes oder ID-JSONs entfernt. `/tmp` frei 2.129.010.688 → 2.406.891.520 B, +277.880.832 B exakt; hostweites MemAvailable +284.295.168 B (Momentaufnahmen). Alle 26 privaten Originale und Indizes anschließend unverändert vorhanden. Private Pfad-/Messliste im kontrollierten Sitzungsstand; öffentliche Dokumentation enthält keine Drive-Datei-IDs. Kein globaler Cache, Git-Blob oder produktive Datei gelöscht.

**Weitere reversibel entlastete Worktrees:** Nach zentraler Besitzer-/Slotabstimmung `eg-stock-cause` und `eg-governance` jeweils sechs historische APK-Dateien/401.893.516 B exakt gegen Git-Blobs geprüft, nur isolierte Sparse-Arbeitskopien angepasst. Messung je +401.801.216 B auf Workspace, gesamt +803.602.432 B. Alle übrigen geänderten/ungeänderten Pfade und Configs erhalten. `eg-ime-scroll` bereits sparse, unverändert; kompletter Integrator vollständig.

### Unabhängiger Telemetrie-Audit ohne Extraktion

`tools/check_runner_resource_observation.py` recomputiert die veröffentlichten Ressourcenaggregate aus den Originalsamples, prüft Original-ZIP-SHA, exakt ein JSON-Mitglied, Repo/Commit/Run/Attempt/Phase und Szenario oder Workload; bei gemeinsamer Visual-APK-Produktion auch Artifact-ID/Manifest-SHA/Producer-Attempt. Keine zusätzlichen Video-/APK-Kopien. Format/Clock, Werte, Anzahl, Status und Exit werden geprüft; `SAMPLED` ist kein App-PASS. Fünf gezielte Hosttests einschließlich manipulierter IDs/Aggregatwerte, fehlender Visual-APK-Identität und rückläufigem CPU-Gesamtzähler. Am tatsächlich publizierten [#329 Katalog-Ressourcenarchiv 15339158070](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46333897373/artifacts/15339158070), SHA256 `452e95ba661bcf89141ea80d25dcf89774c69a3b5c325c209642d785016aa612`, alle drei JSONs ohne Extraktion rückgerechnet:

| Phase | Dauer | Host CPU | Min MemAvailable | Exit |
| --- | ---: | ---: | ---: | ---: |
| Aufnahme | 54,638 s | 80,752 % | 11.275.534.336 B | 0 |
| Nachanalyse | 2,001 s | 59,184 % | 15.358.226.432 B | 0 |
| Ohne Aufnahme (Profilprüfung rot) | 50,736 s | 80,083 % | 11.576.565.760 B | 1 |

Unterschiedliches Rohprofil und fehlgeschlagenes Kontrollgate: Zahlen sind getrennte Ressourcenbeobachtungen, **kein** gültiger Video-Overhead-Vergleich. Neuer API35-Paarnachweis erforderlich.

### #330: erstmals gültiger Ressourcenvergleich mit exaktem Katalogprofil (03:05 MEZ)

[Original-Renderpaar](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46336910023), Head `6d61689a2b79e61a5fe5feac416d1e71939d0878`, APK-Produzent 15340542586 / Manifest `7f959d481361b2de2fb5136fe9f732d743611251d2e7100588a7c4c40578c2ac`. Originale 15340722437 (Video) / 15340722746 (Kontrolle) und [Telemetrie 15340563013](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46336910023/artifacts/15340563013), SHA256 `d71ef813cdec1608f2043b94f3dc1dd97fd9825aa4f749c36ea4aae2dab02a8e`. Alle drei unveränderten JSONs aus dem ZIP zusätzlich unabhängig aus Rohzählern nachgerechnet; exakte Profile einschließlich roher SIM/MCC/MNC 310260, offline, 1× Animationen. Je 20 Marker, 120 aktuelle HWUI-Zeilen. Kein lokaler neuer Originaldownload durch die Reviewer.

| Phase | Gesamtdauer | Host CPU | Min MemAvailable | Samples |
| --- | ---: | ---: | ---: | ---: |
| Aufnahme | 72,395 s | 81,209 % | 11.509.534.720 B | 38 |
| Nachanalyse | 3,373 s | 58,453 % | 15.576.657.920 B | 3 |
| Ohne Aufnahme | 69,855 s | 77,922 % | 11.955.707.904 B | 36 |

Alle drei Exit 0. Markerfolge 31,976 s mit vs. 23,892 s ohne Video (+8,084 s); Scrollfenster gemeinsam +5,057 s. Von 241/201 gerenderten Frames 231 (95,85 %)/193 (96,02 %) janky, P50 65/69 ms, P95 300/250 ms. Unterschiedliche Wartefenster vor getrennten AVDs; ein Paar nicht randomisiert, daher keine kausale Overheadschätzung. DisplayPresentTime in allen 240 Rohzeilen 0: keine abgeleitete Display-FPS-Angabe. Die Nachanalyse ist ohne Emulator möglich; für dieses kleine Video tatsächlich nur 3,373 s. Ein separater Runner-Transfer würde hier zusätzliches Setup benötigen, also nicht pauschal trennen. Beide Renderbefunde bleiben **NOT_ASSESSED** hinsichtlich Flüssigkeit/physischer Geräte. 1×, alle Marker und funktionale Kriterien bleiben verbindlich. Visueller gemeinsamer Build 234,939 s, 119 Samples, CPU 84,203 %, min. MemAvailable 11.590.463.488 B, Original 15341175634; insgesamt neun echte Szenen 214/214 Marker aus demselben APK-Paar.

### Einordnung von [Issue #328](https://github.com/ecora2003-max/Ernaerungsgedaechnis/issues/328)

Die dort belegte OIDC-Transferprobe des separaten Apple-TV-Tests umfasst eine private synthetische 50-Byte-Datei, SHA/Größe, KVM-Verfügbarkeit und 9 s Workflowdauer; kein Geräte- oder APK-PASS. Die Google-Vertrauensregel ist ausschließlich an dieses andere Repo und seinen Workflow gebunden. Kein Übernehmen von fremden Credentials, Scope-Erweitern oder Hintergrunddispatcher. Im Ernährungsgedächtnis liefern Artifacts den gemeinsamen APK-Produzenten an isolierte AVDs bereits nachweisbar über exakte IDs/Digests; langfristige, byteidentisch rückgelesene eigene Testoriginale bleiben privat in Drive. Keine Umleitung aktueller Builds durch Drive ohne gemessenen Vorteil. Bei tatsächlich erforderlichem Transfer eines privaten großen Inputs separat kleinsten projektbezogenen read-only GitHub-OIDC-Scope und explizite Freigabe vorschlagen; kein permanent gespeicherter Schlüssel oder Wiederverwendung des Apple-Scopes.

**Tatsächliche bestehende Transfergeschwindigkeit #330:** Aus zehn Original-Joblogs für denselben 69.956.195-B-Producer (neun Video-Consumers, Startdiagnose) Zeitfenster „Starting download“ → „Artifact download completed“ 0,575–6,740 s, Median 1,290 s. Gesamter Action-Aufruf bis fertig 0,957–7,731 s. Keine Hochrechnung der 50-Byte-Probe auf APK-Größe. [Rückmeldung in Issue #328](https://github.com/ecora2003-max/Ernaerungsgedaechnis/issues/328#issuecomment-7266719706).

**Vier weitere reversible Workspace-Entlastungen:** `eg-body-windows`, `eg-live-apk-evidence`, `eg-nav-labels`, `eg-restore` nach expliziter zentraler Freigabe; alle anderen aktiven Besitzer meldeten keine Abhängigkeit, keine Prozess-cwd/argv/fd/maps-Referenzen, jeweils sechs reguläre unverändert git-byteverifizierte historische APKs (401.893.516 B). Lokale gemessene pro Worktree +401.809.408 / +401.805.312 / +401.793.024 / +401.809.408 B; gesamte lokale Freiraumdifferenz +1.602.514.944 B inkl. paralleler Aktivität. Alle 24 Git-Blobs erhalten, alle anderen Quell-/Fremd-/ignorierten Inhalte hashgeprüft unverändert; jedes Sparse einzeln durch `git sparse-checkout disable` reversibel. Vollständiger Integrator bleibt unverändert.

**Tatsächliche API26-Phasen #330:** Original 15340698315, SHA256 `15e5751d9cbe381b8382b4da4c26b034b63c9c00172bff8b118ed757e2957520`, 339.241 B, 40/40 echte Androidfälle, 13 Offline-Restartchecks, archiviert und vollständig privat zurückgelesen. Rohprüfung aus dem Original: Build 321,065 s (162 Samples), Gerätephase 723,606 s, Restart 14,219 s (9 Samples), alle Exit 0; XML-Gerätezeit 673,849 s. Keine reine JVM-Simulation. 25/25 bisher publizierte private Original-ZIPs 273.434.816 B vollständig gesichert; Index SHA256 `0f3d2859af1de2827780a55b1aa386239f4054927de498479802f0ff743ba5c4`. API35 ausstehend.

**Tatsächlicher API35-Lauf #330:** Original 15341209777 (3.264.624 B), SHA256 `358197c23eb5ec6c29c9f55fd2fe83079409d5ff0ee9b2adc996e5877604bf29`. Build Exit0 396,273 s/200 Samples, Gerätephase Exit1 1.351,269 s/677 Samples, Original-XML 1297,36 s, 72/73. Ein konkreter JUnit-Fehler Rezept-Checkpoint-Latch, kein Suite-Timeout. OCR auf beiden APIs nun grün; keine Restart-/Neuinstallationsphase auf API35. Eine mechanische Klassenpartition aus #329 (73 Methoden, 1.188,047 s reine Methodenzeit) ergäbe geschätzt 593,907/594,140 s, nicht tatsächliche Beschleunigung. Isolierte AVDs würden zusätzliche Einrichtung/Build/Runnerminuten und einen vollständigen aggregierten Gate-Vertrag erfordern; vorhandene Klassenfilter überspringen die ungeteilten Zusatzprüfungen. Nicht ohne einen separaten realen Vergleich ersetzen.

**#331 konkrete EG-Option nachträglich eingereicht:** Der Nutzer hat eine eigene EG-spezifische WIF-Identität und separate 49-Byte-Synthesefixture im bestehenden Cloudprojekt eingerichtet. Unabhängig gelesen: PR-Head `6cd63ad7285c39d36902d211afaa275e61f5a406`, ausschließlich 44 Zeilen `.github/workflows/drive-transfer.yml`, nur manueller Dispatch auf main, 300s read-only OAuth, keine gespeicherte Credentialsdatei, kein Upload oder automatischer Trigger. Fixture vollständig privat rückgelesen, Owner + dedizierter EG-Reader, keine offene Freigabe. Servicekonto akzeptiert prinzipiell alle ihm zugänglichen Drive-Dateien, nicht eine magische Einzeldateigrenze; keine weiteren Dateien freigeben ohne konkrete Aufgabe. Der Probe fehlt noch ein tatsächlicher EG-OIDC-Lauf. [Zentrale Entscheidung](https://github.com/ecora2003-max/Ernaerungsgedaechnis/pull/331#issuecomment-7266984131): nicht in eingefrorenen #332 mischen. Separaten einmaligen Proof nach dessen Abnahmeentscheidung prüfen; bis dahin bestehende Artifacts/Privatarchive verwenden. Kein Leistungsversprechen aus 49 B, kein permanent laufender Dispatcher.
