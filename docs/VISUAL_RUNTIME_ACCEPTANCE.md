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
