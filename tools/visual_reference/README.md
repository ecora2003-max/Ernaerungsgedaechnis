# Vergleich der ausgewählten Navigationsbeschriftung

`reviewed-five-tab-labels-rgb-l1-v2` vergleicht den begutachteten Beschriftungsstreifen im aufgezeichneten API-35-Katalogablauf. Die drei Originalbilder und ihr v1-Manifest bleiben die Quelle. Die Methodenkennung steht im neuen Ergebnis. Der Streifen umfasst die ganze Bildschirmbreite und wird in die fünf gleich breiten Positionen Start, Lager, Scan, Planung und Mehr geteilt. Der Vergleich trifft eine Aussage über die Beschriftungen innerhalb dieses Streifens.

Für Start, Lager und Mehr zeigt jeweils ein Referenzbild die ausgewählte Beschriftung, die beiden anderen zeigen sie inaktiv. Pro Position wird der kleinste RGB-L1-Abstand zwischen der aktiven und einer inaktiven Referenz bestimmt. Ein Kontrollbild kann nur dann einer der beiden Klassen zugeordnet werden, wenn sein Abstand zur nächsten Referenz kleiner als die Hälfte dieser Trennung ist. Ein Treffer verlangt genau einen aktiven Tab an der erwarteten Position und zwei nachgewiesene inaktive Tabs.

Für Scan und Planung liegen ausschließlich inaktive Referenzen vor. Jede dieser beiden Beschriftungen muss in allen drei Aufnahmen und im Kontrollbild nicht einfarbig sein. Ihr Kontrollbild muss zu **jeder** ihrer drei inaktiven Referenzen innerhalb der offenen halben kleinsten Aktiv/Inaktiv-Trennung der drei belegten Tabs liegen. Größere Abweichungen führen zu `INCONCLUSIVE`. Eine verifizierte Auswahl von Scan oder Planung erfordert zusätzliche begutachtete aktive Referenzen.

## Nachprüfung mit den Originalen

Die festgelegten Kontrollereignisse sind `home_restored`, `more_restored` und `empty_result_ready`. Die Aufnahme zum Referenzaufbau verwendet dafür andere Frames als zur Einschreibung. Vergleichsläufe verwenden dasselbe Geräteprofil und ein anderes Video. Prüfsummen, Ereigniszuordnung und Quellidentität prüft `compare.py`. Auf einem entpackten Originalartefakt lässt sich der neue Vergleich mit folgendem Befehl ausführen.

```sh
python3 tools/visual_reference/compare.py compare "$capture" tools/visual_reference/baseline
```

| Original | Kontrollframes Start, Mehr, Lager | Ergebnis der neuen Methode |
| --- | --- | --- |
| [#322](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46320198694/artifacts/15333588191) | 142, 129, 109 | 3 Treffer |
| [#323](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46322800973/artifacts/15335335279) | 200, 188, 177 | 3 Treffer |
| [#324](https://github.com/ecora2003-max/Ernaerungsgedaechnis/actions/runs/46322933137/artifacts/15334877881) | 140, 126, 115 | 3 Treffer |

Die sechs verwendeten Quell- und Kontrollframes je Lauf wurden aus den drei MP4-Originalen erneut dekodiert und stimmten pixelgenau mit den archivierten PNGs überein. #324 war Anlass für die Methodenänderung. Das damalige Ergebnis des Gesamtstreifenvergleichs lautete für Frame 115 `INCONCLUSIVE`. Ein weiterer eigenständiger Lauf prüft die Übertragbarkeit der neuen Methode.

Die synthetischen Tests prüfen unter anderem fehlende, falsche und doppelte Auswahl, veränderte Scan-/Planungsbeschriftungen sowie Werte genau auf der offenen Distanzgrenze.
