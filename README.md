# Laufklar

Laufklar ist eine native Android-App für Outdoor-Läufe und Laufband mit Bluetooth-Live-Puls, deutschem Audio-Coaching und einem persönlichen Laufziel. Aufzeichnung und Verlauf funktionieren ohne Konto. In der optionalen Community kannst du ausgewählte Läufe mit Freunden und Laufclubs teilen. [Laufklar-Website](https://laufklar.apps.pheise.de/)

## Installieren

Laufklar benötigt Android 14 oder neuer. Öffentliche Vorschau-APKs mit SHA-256-Prüfsumme findest du unter [GitHub Releases](https://github.com/aPeterHeise/laufklar/releases). Eingeladene Tester erhalten die Version **0.1.27** über [Firebase App Distribution](https://appdistribution.firebase.google.com/). Installiere Updates über die bestehende App, damit der lokale Verlauf erhalten bleibt.

1. In **Google Health → Verbindungen → Fitbit Air → Herzfrequenz teilen → Starten** die Übertragung aktivieren.
2. In Laufklar **Pulssensor verbinden**, Bluetooth-Freigaben erteilen, das Air auswählen und gegebenenfalls die Android-Pairingabfrage bestätigen. Warten, bis Live-Puls erscheint.
3. Unter **Profil → Audio-Coach → Ansage testen** die Stimme prüfen. Laufklar erzeugt Ansagen live mit einer installierten deutschen Offline-Stimme. Unter **Offline-Stimme** kannst du eine Stimme und das Sprechtempo wählen, probehören und im Profil speichern. Die automatische Auswahl bevorzugt die höchste verfügbare Sprachqualität.
4. **Profil → Health Connect verbinden** öffnen und die Schreibrechte erteilen. GPS-Routen sind separat optional. Danach können andere freigegebene Apps die Aufzeichnung aus Health Connect lesen.
5. Draußen präzisen Standort erlauben. Am Laufband das Bandtempo in der Live-Ansicht eintragen. Die Steigung beginnt bei 0 %. Passe beide Werte bei Änderungen am Gerät an. Beim Beenden die tatsächliche Enddistanz vom Laufband eintragen oder die Schätzung übernehmen.

Ein **grüner Punkt vor dem Puls** zeigt an, dass die Verbindung steht und ein höchstens zehn Sekunden alter Messwert vorliegt. Bei fehlenden oder veralteten Werten ist der Punkt grau. Auf der Laufstartseite wird das gespeicherte Fitbit direkt verbunden, auch ohne neuen Bluetooth-Suchtreffer. Unter **Pulssensor verbinden → Gespeicherten Sensor verbinden** lässt sich die Verbindung neu aufbauen; **Sensor freigeben** trennt sie ausdrücklich.

Nach dem Lauf bleibt der Bluetooth-Client für eine mögliche 60-Sekunden-Cooldown-Messung aktiv und wird danach freigegeben. Beim Verlassen der App ohne Aufzeichnung oder Cooldown wird er ebenfalls freigegeben. Während einer laufenden oder pausierten Aufzeichnung bleibt die Verbindung auch bei ausgeschaltetem Bildschirm bestehen. Beim erneuten Öffnen der Laufstartseite wird wieder verbunden. Die Herzfrequenz-Freigabe am Fitbit bzw. in Google Health muss weiterhin aktiv sein.

Firebase App Distribution wird [manuell mit einem Release-Befehl](docs/RELEASING.md) bedient und nur auf ausdrückliche Anweisung aktualisiert. GitHub-Releases lösen keinen automatischen Firebase-Upload aus.

## Freunde und Laufclubs

1. Öffne **Community**. Über [Vibe ID erstellen](https://vibemarket.pheise.de/account) bestätigst du deine E-Mail mit Google. Kehre danach zu Laufklar zurück und melde dich per OAuth mit deinem vollständigen Handle an. Das funktioniert auch mit Eurosky, Bluesky und anderen kompatiblen Anbietern.
2. Unter **Freunde** siehst du deine privaten Kontakte, Läufe und öffentlichen Clubmitgliedschaften. Suche nach Namen oder löse einen exakten Handle auf. Das angezeigte öffentliche Verzeichnis erhält deine Eingabe. Wähle eine Person und prüfe ihre DID. **Privat speichern** legt einen Kontakt an. Eine separate Freundschaftsanfrage ermöglicht nach Bestätigung den gemeinsamen Feed und die Wochenrangliste.
3. Unter **Entdecken** findest du „Läufer München“ und kannst den Beitritt in Laufklar anfragen. Das Clubprofil ist öffentlich. Clubfeed und Clubrangliste sind für bestätigte Mitglieder sichtbar.
4. Öffne einen gespeicherten Lauf. **Lauf privat speichern** legt eine Zusammenfassung im persönlichen Space ab. Mit **Zusammenfassung teilen** wählst du separat deine Empfänger. Die Vorschau zeigt Datum, Distanz, aktive Laufzeit, Laufart und Empfänger. Unter **Meine Freigaben** kannst du einen Beitrag auch nach lokalem Löschen des Laufs zurückziehen.

[Android-Einrichtung und lokale Tests für VibeMarket](docs/VIBEMARKET.md)

Neue Freigaben verwenden das Laufdatenformat von [for-my.space](https://www.for-my.space/) im jeweiligen privaten AT-Protocol-Space. Die Empfänger sehen auch, wann du den Beitrag mit Laufklar erstellt hast. Die genaue Startzeit, deine Strecke auf der Karte, Puls und Notizen bleiben privat. Frühere Freigaben kannst du weiterhin ändern und zurückziehen. Andere Apps brauchen Unterstützung für die Laufklar-Spaces und die passenden Zugriffsrechte.

## Ein dauerhaftes Ziel

**Profil → Laufziel entdecken** öffnet den Zielassistenten. Alter und Studien-Vergleichsgruppe auswählen, 5 km / 10 km / Halbmarathon wählen und den Tempofaktor einstellen. **Als dauerhaftes Laufziel übernehmen** speichert es. Beliebige Distanzen von 1 bis 42,2 km und Zielzeiten können auch direkt im Profil eingegeben werden.

- 100 % entspricht der ausgewählten Studien-Referenzgeschwindigkeit.
- 90 % ist entspannter: Pace = Referenzpace / 0,90.
- 110 % ist schneller: Pace = Referenzpace / 1,10.
- Das Startprofil bleibt bei 10 km / 50 Minuten, bis ein anderes Ziel übernommen wird.
- Die Vorschläge verwenden Alters-/Geschlechtsmediane selbstberichteter **Bestpaces über unterschiedliche bevorzugte Distanzen**. Eine gemeinsame Norm für Alter × Geschlecht × Distanz veröffentlicht die verwendete Tabelle nicht. Die Übertragung des Altersankers auf die gewählte Distanz ist ausdrücklich eine App-Entscheidung. Die getrennten Distanzmediane werden als zusätzlicher Vergleich angezeigt.

Quelle: [Thuany et al. (2021), Running Pace Percentile Values for Brazilian Non-Professional Road Runners](https://pmc.ncbi.nlm.nih.gov/articles/PMC8304551/), Tabellen 2–3, [DOI](https://doi.org/10.3390/healthcare9070829). Autorinnen/Autoren: Mabliny Thuany, Beat Knechtle, Lee Hill, Thomas Rosemann, Thayse Natacha Gomes. Original unter **CC BY 4.0**. Ausgewählte Tabellenwerte sind in `ResearchNorms` lokal enthalten; Auswahl, deutsche Darstellung, Faktorsteuerung und Zielübertragung stammen von Laufklar. Für sehr kleine, fehlende oder unzureichend abgesicherte Altersgruppen wird kein präziser Altersvorschlag erzeugt. Manuelle Ziele bleiben möglich.

## Persönlicher Audio-Coach

**Meine Runde** begleitet draußen deine gewohnte Strecke mit dem Auftrag „Ruhige Ausdauer“. Nach dem Aufwärmen wählt der Coach eine passende Aufgabe. Bei guter Tagesform und gleichmäßiger Bewegung können bis zu zwei weitere ruhige Aufgaben folgen, jeweils nach mindestens zwei aktiven Minuten ohne Aufgabe. Auf einer erkannten Runde kann die letzte Aufgabe ein ruhiger Abschluss sein. „Aufgabe überspringen“ beendet die Aufgaben für diese Runde. Du hörst Zwischenstände und das konkrete Ergebnis. Missionspunkte und Abzeichen honorieren die Durchführung. Die vier schnelleren Aufgaben sind Teil einer vor dem Start gewählten Tempoeinheit mit ausreichender Aufwärm- und Erholungszeit.

Die Live-Pace draußen zeigt bis zu 20 Sekunden GPS-Verlauf. Nach einer Pause baut sie sich neu auf. Unter dem Puls steht die geschätzte Schrittfrequenz in Schritten pro Minute. Der Beschleunigungssensor des Handys läuft nur bei aktiver Outdoor-Aufzeichnung. Die App speichert keine Beschleunigungsdaten. Trage das Handy möglichst fest am Körper. Bewegung in der Hand oder einer lockeren Tasche kann den Wert verfälschen. Bei fehlendem oder unregelmäßigem Signal erscheint ein Strich. Die Schrittfrequenz steuert keine Ansagen.

Die 500-Meter-Ansagen bleiben einstellbar. Der Coach erklärt den Puls anhand des heutigen Ziels und prüft eine empfohlene Temporeduktion erneut. Nach der Erholungsmessung folgt eine gespeicherte und erneut abspielbare Zusammenfassung mit Distanz, Zeit, Aufgaben und dem letzten passenden Streckenvergleich. Draußen gibt **Länger laufen** einen unverbindlichen Umfang vor. Das Ende bestimmst du.

## Laufband

- **Frei laufen** ist die Vorauswahl. Du bestimmst Tempo und Dauer. Bei gleichmäßigem Bandtempo und stabiler Steigung bietet Laufklar nach dem Aufwärmen bis zu zwei freiwillige Dreiminutenaufgaben an. Tippe auf die Aufgabe und dann auf „Starten“. Überspringst du das erste Angebot, kann nach frühestens zwei weiteren aktiven Minuten eine andere Aufgabe kommen. „Frei weiterlaufen“ beendet eine bereits gestartete Aufgabe und alle weiteren Angebote. Wenn passende Bewegungsdaten vorliegen, hörst du bei Distanzmeldungen auch den Vorsprung oder Rückstand zur gleichen aktiven Zeit im letzten Laufbandlauf.
- **Grundlage üben** startet nach dem Ankommen eine Aufgabe. Die Live-Ansicht zeigt Zweck, Restzeit und Ende. Mit „Frei weiterlaufen“ kannst du die Aufgabe beenden. Nach einer abgeschlossenen Grundaufgabe kannst du eine passende zweite Aufgabe starten.
- **Tempo üben** bietet kontrolliert zügige Abschnitte mit Erholung. Die App richtet den Vorschlag am Profilziel aus und nennt den Grund, wenn Tempo heute nicht angeboten wird.

Ankommen dauert höchstens fünf aktive Minuten. Wische im Metrikbereich zwischen **Übersicht**, **Puls** und **Vergleich**. Die Höhe passt sich der gewählten Ansicht an. Ein Tap ändert das Bandtempo um 0,1 km/h. Gedrückthalten wiederholt den Schritt. Tippen auf den Wert öffnet die Direkteingabe. Tempovorgaben werden in km/h angesagt. Die gewöhnlichen Distanzansagen nennen die Strecke und, wenn verfügbar, den Puls.

**Vergleich** zeigt deinen persönlichen Rang, deine bisherige Bestmarke und den letzten Laufbandlauf. Die Wertung beginnt ab zehn aktiven Minuten und einem Kilometer. Die erste gewertete Aufzeichnung setzt die Referenz. Für den Rang zählen frühere abgeschlossene Laufbandläufe, außer wiederhergestellten Aufzeichnungen. Bei Punktgleichheit teilen sich Läufe den Rang. Während des Laufs siehst du, wie viele Meter dir bei gleichbleibendem Bandtempo bis zu den nächsten beiden erreichbaren Plätzen fehlen. Der Balken zeigt deinen Punktestand im Verhältnis zum nächsten Platz. Ohne Bandtempo siehst du die fehlenden Punkte. Die Berechnung verwendet die korrigierte oder geschätzte Distanz und die aktive Zeit. Bei 10 km/h bekommst du 100 Punkte pro Kilometer. Die Formel lautet `runden(100 × km × begrenzen(√(Ø km/h / 10), 0,8, 1,2))`.

**Meter pro 100 Herzschläge** zeigen, wie weit du mit derselben Zahl an Herzschlägen gekommen bist. Ab einer Minute und 80 % Pulsabdeckung schätzt die App die Schläge aus zeitgewichtetem Durchschnittspuls × aktiven Minuten. Pausen und Messlücken über zehn Sekunden zählen nicht zur Abdeckung. Steigung und Tagesform können den Wert beeinflussen. Die Punkte bleiben unabhängig vom Sensor.

Die Schlussansage vergleicht die Punkte mit dem letzten Laufbandlauf und nennt einen nächsten Schritt. Ein möglicher 48-Stunden-Hinweis zur nächsten Tempoeinheit setzt 30 aktive Minuten voraus. Die Freigaberegeln für Tempotraining bleiben bestehen.

Nach dem Speichern vergleicht Laufklar jeden Laufbandlauf automatisch mit dem Verlauf, auch einen Lauf im Modus **Frei laufen**. Der Rückblick zeigt Strecke und aktive Zeit des letzten Laufbandlaufs. Falls geeignete Messdaten vorliegen, zeigt er zusätzlich den Puls bei vergleichbarer Bandbelastung.

Die Outdoor-Aufgaben und ihre Auswahl beschreibt der [Coaching-Plan](docs/COACHING_V2_PLAN.md).

## Der Trainer im Alltag

Draußen lernt der Trainer den Pulsrichtwert aus drei Läufen mit gleichmäßigen Abschnitten und ausreichend Pulsdaten. Am Laufband kann er bereits aus drei ruhigen Minuten mit stabilem Tempo und Puls einen vorläufigen Bereich ableiten. Für die Live-Ermittlung braucht die App das Bandtempo und eine stabile Steigung. Prüfe den Startwert von 0 %, wenn das Band geneigt ist. Geeignete Läufe helfen, den Richtwert für spätere Aufgaben anzupassen. Die Pulsansicht zeigt die aktuelle Profilzone mit ihren Pulsgrenzen. Weiß steht für den unteren Bereich, Grün für Zone 2, Gelb für zügige Ausdauer in Zone 3, Orange für intensive Tempoabschnitte in Zone 4 und Rot für Zone 5. [Einordnung der fünf Trainingszonen bei Polar](https://www.polar.com/en/guide/heart-rate-zones) Ein Pulsziel erscheint bei der Aufgabe, für die es gilt.

Es gibt keinen 12-Wochen-Abschluss und keine automatische Zielverschärfung. Empfehlungen werden aus lokal aufgezeichneten Läufen neu berechnet:

- **Kennenlernen:** erste lockere Einheiten; Puls und Tempo aufzeichnen.
- **Aufbau:** Länge und gelegentliche Tempoabschnitte schrittweise anpassen.
- **Erhalt:** dokumentiertes Ziel weiter pflegen; es bleibt dasselbe Ziel.
- **Wiedereinstieg:** nach mindestens 14 Tagen Pause die ersten drei Einheiten kürzen.
- **Erholung:** wiederholte Entlastungshinweise, Müdigkeit und zu schnell gewachsener Umfang führen zu leichteren Vorschlägen.

Die Tagesform lässt sich für Outdoor und Laufband getrennt auswählen. Die zusätzliche Option „Gesundheitlich angeschlagen“ steht beim Outdoor-Start und empfiehlt Erholung. Der Vergleich bei gleicher Bandbelastung berücksichtigt nur gleiche Tagesform. Die persönliche Punktewertung umfasst alle Tagesformen. Angeschlagene oder müde Läufe verändern kein aus erholten Läufen gelerntes Ausgangstempo. Jeder Lauf zählt weiterhin zur Trainingsbelastung. Intensivere Einheiten sind erst nach der im Profil bestätigten Klärung der ärztlichen Rückfrage, mehreren Läufen und ausreichendem Abstand wählbar. Maximal eine Tempoeinheit innerhalb von sieben Tagen. Ein Ziel wird nur mit der **gesamten verstrichenen Zeit einschließlich Pausen** als erreicht erkannt; Outdoor und Laufband werden getrennt betrachtet.

Erfolgreiche, gut verträgliche Tempoaufgaben können später einen kleinen nächsten Schritt ermöglichen. Dafür wertet der Coach die gemessene Ausführung der Aufgabe und den Abstand zur letzten Tempoeinheit aus. Für eine automatische Temposteigerung braucht er verlässliche Messdaten. Dies ist ein nachvollziehbarer lokaler Regelalgorithmus, kein klinisch validierter oder cloudbasierter KI-Trainer.

## Aufzeichnung und Coaching

- GPS-Aufzeichnung in einem Foreground Service bei ausgeschaltetem Bildschirm. Ein weißes Läufer-Symbol in der Statusleiste und die laufende Android-Benachrichtigung bleiben während einer laufenden oder pausierten Aufzeichnung sichtbar; nach Abschluss einer eventuellen Cooldown-Messung oder nach Verwerfen verschwinden sie. Android-Benachrichtigungen müssen erlaubt sein. Der Aufzeichnungskanal bleibt ohne Ton und Vibration; Pause/Fortsetzen ist auch in der Benachrichtigung möglich.
- Die Live-Karte folgt automatisch dem letzten gültigen GPS-Punkt und behält die Zoomstufe bei. Manuelles Verschieben schaltet das Folgen aus; mit dem Positionssymbol oben rechts wird es wieder aktiviert. Gespeicherte Läufe öffnen weiterhin mit einer Übersicht der gesamten Route.
- **Beenden** pausiert die Aufzeichnung für die Abschlussauswahl. **Lauf speichern** bzw. **Schätzung speichern** übernimmt den Lauf, **Nicht speichern** verwirft ihn samt Wiederherstellungspunkt ohne Health-Connect-Export. **Zurück zum Lauf** setzt eine zuvor laufende Aufzeichnung fort; ein bereits pausierter Lauf bleibt pausiert. Die Zeit in der Abschlussauswahl verlängert einen dort gespeicherten Lauf nicht.
- Auto-Pause für Outdoor-Läufe: nach etwa zwei Sekunden verlässlich gemessenem Stillstand pausieren, nach einer Sekunde Bewegung mit Ansage fortsetzen. Nur frische Geschwindigkeitsmessungen lösen einen Wechsel aus; verspätete, doppelte oder gebündelte GPS-Daten spielen keine alten Stopps nach. Kurze Statusansagen kommen als Nächstes nach der laufenden Coach-Ansage; überholte oder mehr als fünf Sekunden wartende Statusmeldungen entfallen. Manuelle Pausen bleiben bestehen; im Profil abschaltbar.
- Die GPS-Linie ist live und im Verlauf nach den damaligen Pulszonen gefärbt. Fehlende aktuelle Pulswerte bleiben grau.
- Ungenaue GPS-Fixes und unrealistische Sprünge werden verworfen. Pausen und lange GPS-Lücken bilden getrennte Kartensegmente. Fehlende Strecke wird nicht erfunden.
- Bluetooth Heart Rate Service 0x180D / Measurement 0x2A37, 8-/16-Bit-Werte, Kontaktstatus, Verbindungsanzeige und begrenzte Wiederverbindungsversuche.
- Pulsglättung: Median der letzten 15 Sekunden, mindestens drei Werte, jüngster Wert maximal zehn Sekunden alt.
- Optionale deutsche Distanzansagen alle 250, 500 oder 1000 m. Draußen können sie die letzte 60-Sekunden-Pace enthalten. Android erzeugt das Audio aus dem Ansagetext während des Laufs. Gezielte, begrenzte Belastungshinweise und Rückmeldung bei gesunkenem Puls; Intervallwechsel nach Zeit. Ansagen werden nacheinander gesprochen, Kilometer ohne unnötige Nachkommanullen. Ohne verlässlichen Puls keine Beschleunigungsaufforderung.
- Laufbandstrecke wird abschnittsweise aus eingegebener Geschwindigkeit × aktiver Zeit berechnet. Tempoänderungen gelten ab ihrer Eingabe, Pausen zählen nicht. Jeder neue Laufbandlauf beginnt bei 0 % Steigung mit leerer Distanz. Die Distanzberechnung beginnt mit deiner Tempoeingabe. Beim Beenden lässt sich die tatsächliche Laufbanddistanz eintragen (0,01–200 km); leer bleibt es bei der Schätzung. Die Korrektur gilt bereits beim ersten Health-Connect-Export und lässt sich später in den Laufdetails ändern. Kein automatischer Zugriff auf das Laufband.
- Aktive Zeit nutzt Androids monotone Uhr. Verschlüsselte Checkpoints alle fünf Sekunden. Bei Prozessabbruch wird beim nächsten Start bis zum letzten Checkpoint gerettet, nicht unsichtbar weitergerechnet. Die App setzt nach einem Neustart den Lauf nicht automatisch fort. Maximale Aufzeichnungsdauer sechs Stunden.
- Historie mit rollierender Wochenübersicht, Karte, Pulskurve, Zonenzeit und Messabdeckung; Notizen, JSON-/GPX-Export, lokales Löschen.

## Entwicklung verstehen

Oben unter **Entwicklung** zeigt „Lauf für Lauf“ die letzten zwölf abgeschlossenen Läufe mit Distanz in einer gemeinsamen Zeitreihe. Kreise stehen für Läufe draußen, Quadrate für das Laufband. Tippe auf eine Spalte oder nutze die Pfeile, um alle drei Werte desselben Laufs abzulesen. Distanz, aktive Zeit und Meter pro 100 Herzschläge haben jeweils eine eigene Skala. Die Effizienz verwendet den zeitgewichteten Puls ab einer aktiven Minute und 80 % Pulsabdeckung. Fehlende Werte bleiben als Lücke sichtbar. Vergleiche möglichst ähnliche Strecken und Bedingungen.

Für den Pulseffizienz-Index braucht Laufklar in beiden Läufen mindestens einen stabilen Drei-Minuten-Abschnitt bei gleichem Bandtempo und vergleichbarer aufgezeichneter Steigung. Die zusammenhängenden Abschnitte brauchen mindestens 80 % Pulsabdeckung. Der Vergleichslauf entspricht Index 100. Ein kürzerer Abschnitt, ein ähnliches Bandtempo oder eine fehlende Steigungsangabe kann einen beschreibenden Vergleich ergeben. Draußen vergleicht Laufklar passende Streckenabschnitte. Das Coaching schätzt die zusätzliche Belastung durch Steigung aus manueller Eingabe am Laufband oder geglätteten GPS-Höhendaten draußen. Die angezeigte Pace und Distanz folgen der Aufzeichnung. [Studie zum Energieaufwand bei Steigung und Gefälle](https://pubmed.ncbi.nlm.nih.gov/12183501/) · [Android-Dokumentation zur GPS-Höhengenauigkeit](https://developer.android.com/reference/android/location/Location#getVerticalAccuracyMeters())

## Cooldown

Nach „Lauf speichern“ wird der Lauf sofort lokal gesichert. Bei frischem Puls oberhalb des hinterlegten Ruhepulses folgt eine 60-Sekunden-Messung; ohne hinterlegten Ruhepuls wird nur der Pulsabfall bestimmt. Start-/Endpuls, Messwerte und Ergebnis bleiben beim Lauf gespeichert. Der persönliche Score beschreibt den in dieser Minute abgebauten Anteil des Abstands zum Ruhepuls (0–100), ohne medizinische Bewertung. Unvollständige oder unterbrochene Messungen erhalten keinen Score. Die zusätzliche Minute verändert weder Strecke noch aktive Zeit.

## Daten und Health Connect

Profil und Laufdateien werden mit AES-GCM und einem gerätegebundenen Android-Keystore-Schlüssel im privaten App-Speicher gespeichert. Android-Cloud-Backup und Gerätetransfer sind ausgeschlossen. Es gibt keine Analytik und keine Werbung.

Die optionale OpenStreetMap-Karte verwendet Internet. Der Kartenanbieter sieht IP-Adresse und angefragte Kacheln; keine Pulswerte oder Laufdateien werden hochgeladen. Karten können im Profil abgeschaltet werden. Die Karte verwendet einen identifizierenden User-Agent, sichtbare Attribution und lokalen Kachelcache; kein Massen-Vorladen.

Geteilte Zusammenfassungen liegen beim Anbieter des jeweiligen AT-Protocol-Kontos. Freunde erhalten Zugriff über einen privaten Space des Läufers. Der Gruppenhost von „Läufer München“ verwaltet das Clubprofil, Mitgliedschaften und Zugriffsrechte. Laufklar ruft die freigegebenen Beiträge direkt von den Datenservern ab und berechnet die Ranglisten auf dem Telefon. Spaces regeln den Zugriff. Freigegebene Empfänger können Kopien behalten. Die vollständige Aufzeichnung mit GPS, Puls, exakter Startzeit, Coaching und Notizen bleibt im lokalen Laufklar-Speicher. [AT-Protocol-Spaces](https://atproto.com/guides/spaces)

Health Connect erhält nach einmaliger Freigabe automatisch Trainingssitzung, Distanz, Herzfrequenz und Geschwindigkeit, optional die Route. Die Automatik lässt sich im Profil abschalten. Nach einem Cooldown werden dessen zusätzliche Pulswerte separat und sein Ergebnis in der Trainingsnotiz übergeben; die Laufdauer bleibt unverändert. Stabile Client-IDs und Versionen erlauben erneutes Teilen und Korrekturen ohne doppelte Einträge. Laufbanddistanz und eingegebene Geschwindigkeiten werden als manuelle Daten markiert. Fehlgeschlagene automatische Exporte bleiben mit Status sichtbar, werden beim nächsten Öffnen erneut versucht und können auch in der Detailansicht wiederholt werden. Die App fordert keine Leserechte für fremde Gesundheitsdaten an.

Health Connect bleibt auf dem Telefon. Andere Apps können nach ihrer eigenen Freigabe Daten lesen und eventuell selbst in eine Cloud übertragen. Ebenso kann die Google-Health-App unabhängig von Laufklar Fitbit-Daten synchronisieren. Das muss in diesen Apps konfiguriert werden.

**Lokales Löschen entfernt keine bereits exportierten Dateien oder Health-Connect-Einträge.** Diese lassen sich im Dateimanager bzw. in Health Connect löschen. JSON-/GPX-Archive sind unverschlüsselt; ein Wiederimport ist in dieser Vorschau nicht enthalten.

## Build und Tests

Für den Build werden JDK 17 und Android SDK 37.1 benötigt. Setze `ANDROID_HOME` oder trage den SDK-Pfad in der lokalen `local.properties` ein.

```sh
./gradlew assembleDebug testDebugUnitTest lintDebug connectedDebugAndroidTest assembleRelease
```

Der aktuelle Quellstand verwendet Gradle 9.9.3 (Wrapper mit SHA-256), Android Gradle Plugin 9.5.3, Kotlin 2.5.0 und Compose BOM 2026.12.00. `targetSdk` ist 36, `minSdk` ist 34. Der persönliche Release-Build ist mit dem lokalen Debug-Schlüssel signiert. Für eine Play-Veröffentlichung sind ein dauerhaft gesicherter Release-Schlüssel, passende Health-/Foreground-Service-Erklärungen und weitere Geräteprüfungen erforderlich.

Siehe `VALIDATION.md` für tatsächlich ausgeführte Prüfungen und `RESEARCH.md` für Forschung und Grenzen. Verbindung mit dem echten Fitbit Air, empfangener Live-Puls und hörbare deutsche Testansage wurden am Pixel bestätigt. GPS-Qualität unter Bewegung, längere Bluetooth-Verbindungen, Kopfhörer mit Musik und Akkulaufzeit bleiben praktische Laufprüfungen.
