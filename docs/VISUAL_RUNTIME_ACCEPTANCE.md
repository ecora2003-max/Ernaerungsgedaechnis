# Visuelle Laufzeitabnahme auf Android

Diese Prüfung gilt für die tatsächlich installierte App, die aufgezeichneten Interaktionen und die verwendete Anzeigegröße. Die Bedienziele stammen aus §3 des [Produktplans](product/Gesamtplanung-2026-10-30.txt). Der normale Einstieg ist [LocalWorkspaceApp](../app/src/main/java/de/ernaehrung/demo/LocalWorkspaceApp.kt). Die gesondert anwählbare Designdemo zählt als anderer Einstieg.

**Offene Benennung in Kapitel 03.** Der zweite Hauptbereich heißt im Plan §3.2 **Bestände**, in der App **Lager**. Beide Bezeichnungen meinen denselben Navigationseinstieg. Über den endgültigen Wortlaut ist gesondert zu entscheiden.

## Referenzablauf

Auf einem isolierten Emulator den normalen Startbildschirm öffnen. Nur synthetische Eingaben verwenden. Für jede Zeile sind sichtbarer Anfang, Bedienhandlung und Ergebnis einander zuzuordnen.

| Handlung | Beobachtbares Soll |
| --- | --- |
| Start ansehen und **Mehr** antippen | Start, Lager, Scan, Planung und Mehr sind erreichbar. Nach dem Tippen sind **Mehr** und „Deine Arbeitsbereiche“ erkennbar. Nur der zum erreichten Bildschirm gehörende Tab bleibt ausgewählt. Die Sichtprüfung der fünf Tabs belegt allein ihre Anzeige. |
| Unter **Mehr** zum Trainingsjournal wischen, dann zurück zum Katalog | Zeilen verschieben sich in der erwarteten Richtung. Das Trainingsjournal wird sichtbar; beim Zurückwischen wird der Katalog wieder erreichbar. Die feste Navigation bleibt bedienbar. Nach dem Auslaufen springt die Liste ohne weitere Eingabe nicht zurück. |
| **Katalog** aus Mehr öffnen | Titel und Inhalt gehören zum Katalog. Der ausgewählte Haupttab wechselt auf **Lager**, denn dort ist der Katalog fachlich eingeordnet. Ein kurzer gleichzeitiger Anblick der aus- und eingeblendeten Seiten während des Übergangs ist zulässig. Im erreichten Zustand ist der alte Inhalt verschwunden. |
| Suchfeld antippen und `EGVISUAL4711` eingeben | Fokus und Bildschirmtastatur erscheinen am richtigen Feld. Text ist lesbar und vollständig eingegeben. Bei geöffnetem Keyboard bleibt der Inhalt durch Verschieben oder Scrollen bedienbar. Systemleisten und App-Navigation überdecken keine benötigte Aktion dauerhaft. |
| Einmal System-Zurück auslösen | Die Tastatur schließt sich; die App bleibt im Katalog. Der Suchtext bleibt sichtbar. Ohne passenden Artikel erscheint „Keine passenden Produkte im lokalen Katalog.“ Es entsteht keine Produkt- oder Kaufbuchung durch die Suche. |
| App-Zurück, dann System-Zurück | Erst erscheint wieder **Mehr**, danach **Start**. Kein zweiter Tap ist erforderlich. Keine bleibende Tastatur, veraltete Katalogansicht oder unerwartete Zwischenroute. |

Ein eingeräumter Tastatur-Inset und ein fokussierter Accessibility-Knoten stützen den Funktionstest. Im Bild muss zusätzlich erkennbar sein, ob Feld, Beschriftung und Ziel lesbar blieben. Der fachliche Nachweis ausbleibender Datenänderungen erfolgt, falls beansprucht, getrennt am Datenbestand. Dieser Ablauf enthält keinen Dialog, keine Drehung und keinen Prozessneustart.

## Aufnahme und Zeitbezug

Das Originalvideo muss den tatsächlich untersuchten Weg einschließlich der Scroll- und Tastaturphasen enthalten. Den Quellstand, CI-Lauf/Versuch, installierte App-/Test-APK, Android-API, Emulatorprofil, Displaygröße, Dichte und Schriftfaktor zum Ergebnis festhalten. Für den normalen Animationslauf die drei wirksamen Android-Einstellungen `window_animation_scale`, `transition_animation_scale` und `animator_duration_scale` auf **1×** prüfen. Wiedergegebene Animation setzt außerdem reale Fortschritte der App und des Compositors während der Aufnahme voraus. Bei fehlender Aufnahme oder deaktivierten Animationen bleibt die Bewegungsbeurteilung offen.

- Zu jedem untersuchten Übergang den letzten Ausgangsframe, einen Zwischenframe (sofern erfasst) und den ersten stabilen Zielframe mit ihren **tatsächlichen Videozeitstempeln** festhalten. Zur Prüfung auf Flackern oder verdeckte Inhalte den Abschnitt in Originalgeschwindigkeit und bei Bedarf bildweise ansehen. Ein Kontaktbogen mit Stichproben hilft bei der Orientierung.
- Für eine Zeitangabe Start und Ende benennen, etwa „Eingabe ausgelöst → Katalog über UI erkannt“ oder „erster erkennbarer Bildwechsel → stabiles Zielbild“. Interaktionsmarken derselben monotonen Uhr vergleichen. Ein UI-Warteaufruf kann Polling- und Synchronisationszeit enthalten. Video und Ereignislog nur mit nachgewiesener Zeitzuordnung kombinieren; andernfalls getrennte Intervalle mit Messauflösung berichten.
- Auf schwarze/weiße Zwischenflächen, doppelt stehen bleibende Bedienelemente, unerwartete Sprünge bei IME/Zurück und sichtbare Eingaben ohne Rückmeldung achten. Bei auffälliger Pause Zeitpunkt, Dauer, betroffene Handlung und beobachteten Zustand nennen. An derselben Stelle nachstellen; ein einzelner pausierter Frame oder eine langsame CI-Umgebung reicht nicht zur Ursachenbestimmung.
- Profil und Aufnahmepipeline beeinflussen die Messung. Eine nominelle Video-Bildrate, Wiederholungsbilder oder ein einzelner Lauf belegen keine allgemeine Framerate oder Reaktionszeit der App. Aussagen über ausgelassene Renderfristen erfordern dafür geeignete Renderdaten. Aussagen zur typischen Reaktionszeit erfordern vergleichbare Wiederholungen. Ein fachlicher Timeout kennzeichnet ein ausgebliebenes Ziel im Prüflauf.

## Entscheidung im Review

Pro Handlung den Git-Stand und Originallauf, Videozeitbereich, erwarteten und beobachteten Zustand sowie **bestanden**, **Abweichung** oder **offen** angeben. Benennen, welche Funktionen die Instrumentation prüfte, welche Beobachtung direkt aus dem Bild stammt und welche Zeitgröße ermittelt wurde. Sichtbare Abweichungen mit Zeitmarke, Frame und Wiederholbarkeit belegen; fehlende Belege dürfen keine bestandene Sichtprüfung ergeben.

Der Geltungsbereich endet beim aufgenommenen API-/Größen-/Schriftprofil. Wurde die Anpassung an schmale Anzeigen oder größere Schrift geändert oder eine Überdeckung beobachtet, denselben betroffenen Schritt mit der betreffenden Konfiguration erneut ausführen und den tatsächlichen Wert protokollieren. Andere Profile und die übrigen Fachansichten behalten ihren eigenen Nachweis.


## Automatisierter Referenzvergleich

Das Werkzeug [visual_reference](../tools/visual_reference/compare.py) vergleicht ausschließlich den unabhängig gesichteten Ausschnitt der drei unterscheidbaren stabilen Tabzustände Start, Mehr und Lager. Es verwendet zusätzliche, unabhängige Kontrollframes statt Referenzframes mit sich selbst zu vergleichen. Zuordnung, Profilgleichheit, Video-, Frame- und Referenzprüfsummen werden kontrolliert. Abstände und Eindeutigkeit bemessen sich an den echten Referenzbildern, nicht an einem universellen Prozentwert.

Erst nach unabhängiger Sichtung von stabilen Frames und Profilwerten eine Referenz mit `enroll` und dem dokumentierten Navigationsausschnitt anlegen; Referenz und Originalbeleg nachvollziehbar in Git versionieren. Ein separates `compare` prüft die Kontrollframes weiterer Aufnahmen. Die CI meldet vor Freigabe einer Referenz ausdrücklich `BASELINE_NOT_ENROLLED`; bei Abweichung, fehlender Eindeutigkeit oder inkompatiblem Profil nach Freigabe schlägt die Vergleichsstufe fehl. Der begrenzte Ausschnittvergleich ersetzt weder die vollständige Sichtung des Ablaufs noch eine Renderzeitmessung.


## Erste echte Aufnahme (29.11.2026)

[PR 319, Run 46316528940/1](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46316528940), Head `38fe4792cd4d2cc064081bee529d4a1fa97baf75`, Original-ZIP `15332164162`, SHA256 `7dc57b654d5cf8b1b9b10d5897b5abe5e2020d30557ebf598c2d1b897c32c975`. API35, 1080×2400, 420dpi, drei Animationsskalen 1×. 38,054 s, 165 Originalframes, 19/20 monotonen Markern. Unabhängige Sichtung: Start Frame 63 (15,402s), Mehr 71 (17,792s), Trainingsjournal 85/86, Rückscrollen Katalog 107, Katalogseite 113 (26,380s), Fokus und einfahrende IME 117–127, nach Absenken 147–152 sichtbarer Suchtext und Leermeldung. App-Zurück 159→160, System-Zurück 162→163 (36,825→37,524s), 164 zeigt weiterhin Start. Vor dem erneuten Startzustands-Assertion brach der Test bei `UiDevice.pressBack()`-Boolean ab. Damit kein kompletter PASS und keine Referenzfreigabe. Der eine Eingabevorgang wird im Folgelauf am beobachteten Zielzustand und ausgewählten Tab verifiziert; keine zusätzliche Eingabe. Zwischen zwei aufgenommenen Rückkehrframes liegen 699ms, darin ist der Verlauf unbewertbar; daraus keine Renderfristen oder allgemeine App-Reaktionszeit ableiten. Folgeläufe ergänzen Original-HWUI-Framedumps und gemessenes Schrift-/Themeprofil.


## Zweiter echter Lauf: Funktion nachgewiesen, zeitliches Ende offen

[#320, Run 46317747295/1](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46317747295), Head `43911b5879d69fc2a689d57e3f7a3293c1aa845c`, ZIP `15333375726`, SHA256 `96de29b493ed6330c1a3478a39cc830cbf5e4c7166a2fef20c7e475247b82858`. 1/1 echte Instrumentation PASS, alle 20 Marker (1×-Skalen; Schrift 1,0, hell; 1080×2400/420dpi), 177 Frames / 39,426 s. Frame 175/176 zeigt Start. `home_restored` liegt 131,233 ms hinter dem letzten codierten Frame; Winscope-Zeitspur selbst stimmt, die Aufnahme umfasst aber nicht den abschließenden Marker. `RECORDED_WITHOUT_EVENT_ALIGNMENT`; keine Referenzfreigabe. Für künftige Aufnahmen sichtbaren Nachlauf nach Endzustandsmarke erzeugen, ohne Marker zu verschieben. Cleanup-Frames sind keine Referenz des Endzustands.

Unabhängige Sichtung: Frames 88–97 weißer Start (16,883–18,788 s), 98 Startüberschrift+Spinner (19,392 s), 100 Kennzahlenpanel (19,918 s) und sichtbarer Sprung der Hauptaktionen nach unten. Ursache im Start-UI: Spinner und geladenes Panel haben verschiedene Größen. Korrigierter Aufbau muss den Lade-/Datenplatz stabil halten; auf neuem echten Video erneut prüfen. Mehr/Scroll 121/129, Fokus und IME 143–163, 164 Suchtext + Leermeldung, 167→168 App-Zurück, 174→175 System-Zurück; 176 sichtbarer Endzustand. In-Activity-HWUI: 189 gerenderte Frames, 183 verpasste Fristen (96,83%), P50 65ms/P95 350ms und 120 detaillierte Framezeilen. Das gilt für den Debug-Emulator mit SwiftShader und Videoaufnahme; Ursache und reale Geräteperformance sind nicht daraus ableitbar. Vergleichslauf ohne Aufzeichnung bei weiter aktiven Animationen zur Trennung des Aufnahmeeinflusses erforderlich.

Künftige Szenariojobs: Katalog (20 Marker) und Sicherungsvorschau (16 Marker) in getrennten frischen AVDs mit getrennten APK-/Video-/Zeitbelegen, 30 Tage Artefaktfrist. Das Katalog-Referenzmodell darf nur Katalogframes verwenden. Fehlende oder unvollständige Zeitzuordnung sichert Teilbelege, lässt die Zeitabnahme aber fehlschlagen.
