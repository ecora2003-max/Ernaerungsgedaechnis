# Visuelle Pixel-Testansicht

Das opt-in-Profil `-PegPixelVisual=true` baut die beiden Debug-APKs
`de.ernaehrung.demo.localrunner.visual` und `de.ernaehrung.demo.localrunner.visual.test`.
Die private MainActivity enthält die normale App-Oberfläche. Jeder Start verwendet einen neuen
Datenbankpfad im Test-Cache und eigene Präferenzen. Vor dem ersten Bild prüft die Instrumentierung
den tatsächlich geöffneten Datenbankpfad und den leeren Buchungsbestand.

Die Windows-Sitzung prüft die APKs und das neu angelegte virtuelle scrcpy-Display, bevor sie die
Instrumentierung startet. Die Test-App verlangt ein entsperrtes Pixel 9 Pro XL mit API 37,
den aktiven Eigentümer, das benannte Präsentationsdisplay und ihr fokussiertes Fenster.
PixelCopy erfasst die Inhaltsfläche genau dieses Fensters. Bilder bleiben im Arbeitsspeicher.
Vor Bild und Eingabe prüft die Sitzung das eingeschaltete physische Standarddisplay und
den Sperrzustand. Ein Screen-off-Ereignis beendet die Freigabe auch während einer
Clientanmeldung. Ebenso endet sie bei Fokusverlust, erkannter Sperre, verschwundenem
Display oder nach 30 Minuten. Die Instrumentierung schließt ihren eigenen Task.

Die fünf Navigationstabs und die Zurück-Schaltfläche bleiben bedienbar. Unter Start sind
Katalog und Küche freigegeben. Unter Mehr lassen sich zusätzlich Körperverlauf und Trainingsjournal
öffnen. In der Küche ist die Rezeptbibliothek durch Scrollen erreichbar. Eine neue Sitzung
zeigt ihren Leerzustand. Für private Rezeptdateien verwendet das Testprofil ein frisches
Verzeichnis pro Prozess.

Die Fitnessübersicht prüft beim Öffnen die Health-Connect-Rechte. Die Eingabeseite für
Körpermessungen erzeugt beim Öffnen einen Datenbankvorgang. Diese beiden Seiten sind gesperrt.
Die Freigabe umfasst ausschließlich die ausdrücklich genannten Navigationsziele im
richtigen Menü. Erfassung, Bearbeitung, externe Dienste und Modellaktionen sind gesperrt.
Ein vertikaler Wisch scrollt ausschließlich die sichtbare App-Seite. Der Empfänger vergleicht
für jede Eingabe den höchstens zwei Sekunden alten Bildbeleg mit der aktuellen
Compose-Geometrie. Andere Bedienelemente reagieren im Browser nicht. Animationsübergänge
können kurzzeitig auf das nächste stabile Bild warten.

Der private Runner übergibt die Argumente `egVisualDisplay`, `egVisualSocket` und
`egVisualKey` nur an die gezielt gestartete Methode
`de.ernaehrung.demo.PixelVisualSessionTest#serveIsolatedDisplay`. Die Instrumentierung prüft
den lokalen ADB-Peer und eine gegenseitige Sitzungsanmeldung. Sie verarbeitet Bildabruf,
Navigation und Sitzungsende. Der Build-Workflow prüft die fertigen APK-Manifeste auf
Paketidentität, private Komponenten und entfernte Android-Berechtigungen.
