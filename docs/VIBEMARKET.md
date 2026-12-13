# Laufklar auf Android mit VibeMarket 0.3.0

Das [Kotlin-SDK](https://github.com/aPeterHeise/vibemarket-sdk/releases/tag/v0.3.0) liegt mit MIT-Lizenz in `app/libs`. Die geprüfte SHA-256-Summe des JAR ist `eceec535f3444a247b3c8ab962e93f6924b2d6e8ae35f309e8a44c1a9849e6a8`. Für den lokalen Build mit Tests im Projektstamm `./gradlew testDebugUnitTest assembleDebug lintDebug` ausführen. Die Integrationstests verwenden einen lokalen Testserver.

## Konfiguration

[CommunityModels.kt](../app/src/main/java/de/laufklar/app/community/CommunityModels.kt) enthält Registrierungslink, Verzeichnis, Gruppenhost und OAuth-Client-ID. Beim Wechsel von Grain die Club-DID und ihren Kontoserver prüfen. Gradle übernimmt den OAuth-Scope direkt aus der veröffentlichten Konfiguration im Repository. Für die echte Anmeldung muss [oauth-client.json](../community-hosting/public/oauth-client.json) unter der Client-ID als JSON erreichbar sein. Android verarbeitet die Rückkehr über `de.pheise.apps.laufklar:/oauth`. Für neue Space-Rechte erneut anmelden.

## Daten

Nach der [Vibe-ID-Registrierung mit Google](https://vibemarket.pheise.de/account) zurück zu Laufklar wechseln und den vollständigen Handle eingeben. Die öffentliche Personensuche und Handle-Auflösung gehen standardmäßig an `https://public.api.bsky.app`. Prüfe vor dem Speichern die DID. Ein privater Kontakt erhält keine Nachricht oder Leserechte.

[openLibrary](https://github.com/aPeterHeise/vibemarket-sdk/blob/v0.3.0/docs/people.md) lädt zunächst je eine Seite der Mitgliedschaften, Kontakte und Aktivitäten. Weitere Seiten lädt Laufklar auf Abruf. Nur wenn der Anbieter einen fehlenden Space meldet, bietet die App dessen Einrichtung an.

Der persönliche Space enthält Kontakte und Läufe im Format `space.for-my.activity`. Laufklar übergibt Lauftag, Meter und aktive Sekunden. Das SDK ergänzt den Speicherzeitpunkt. Der Anbieter und autorisierte Apps können diese Daten lesen. Nach einer unterbrochenen Speicherung die Liste vor dem nächsten Versuch aktualisieren. Laufklar merkt sich bestätigte Laufkopien je DID und lokaler Lauf-ID. Freundesfeed und Clubfreigaben bleiben getrennt.
