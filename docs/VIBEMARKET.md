# Laufklar auf Android mit VibeMarket 0.5.1

Das [Kotlin-SDK](https://github.com/aPeterHeise/vibemarket-sdk/releases/tag/v0.5.1) liegt mit MIT-Lizenz in `app/libs`. Die geprüfte SHA-256-Summe des JAR ist `6e89fb7a7be13065d1240e0d27b10f6f985fbcbd52a01dae7823aa2015f31338`. Für den lokalen Build mit Tests im Projektstamm `./gradlew testDebugUnitTest assembleDebug lintDebug` ausführen. Die Tests verwenden lokale Server und simulierte Antworten.

## Konfiguration

[CommunityModels.kt](../app/src/main/java/de/laufklar/app/community/CommunityModels.kt) enthält Registrierungslink, Verzeichnis, Gruppenhost und OAuth-Client-ID. Beim Wechsel von Grain die Club-DID und ihren Kontoserver prüfen. Gradle übernimmt den OAuth-Scope direkt aus der veröffentlichten Konfiguration im Repository. Für die echte Anmeldung muss [oauth-client.json](../community-hosting/public/oauth-client.json) unter der Client-ID als JSON erreichbar sein. Android verarbeitet die Rückkehr über `de.pheise.apps.laufklar:/oauth`. Für neue Space-Rechte erneut anmelden.

## Daten

Nach der [Vibe-ID-Registrierung mit Google](https://vibemarket.pheise.de/account) zurück zu Laufklar wechseln und den vollständigen Handle eingeben. Die öffentliche Personensuche und Handle-Auflösung gehen standardmäßig an `https://public.api.bsky.app`. Prüfe vor dem Speichern die DID. Ein privater Kontakt erhält keine Nachricht oder Leserechte.

[openLibrary](https://github.com/aPeterHeise/vibemarket-sdk/blob/v0.5.1/docs/people.md) lädt zunächst je eine Seite der Mitgliedschaften, Kontakte und Aktivitäten. Weitere Seiten lädt Laufklar auf Abruf. Nur wenn der Anbieter einen fehlenden Space meldet, bietet die App dessen Einrichtung an.

Der persönliche Space enthält Kontakte und Läufe im Format `space.for-my.activity`. Laufklar übergibt Lauftag, Meter und aktive Sekunden. Das SDK ergänzt den Speicherzeitpunkt. Der Anbieter und autorisierte Apps können diese Daten lesen. Nach einer unterbrochenen Speicherung die Liste vor dem nächsten Versuch aktualisieren. Laufklar merkt sich bestätigte Laufkopien je DID und lokaler Lauf-ID. Freundesfeed und Clubfreigaben bleiben getrennt.

Die [Vault-API](https://github.com/aPeterHeise/vibemarket-sdk/blob/v0.5.1/docs/privacy.md) verwendet eigene Spaces pro Kategorie und eine gesonderte OAuth-Freigabe. Laufklar verwendet den vorhandenen persönlichen Space für bestehende Kontakte und Läufe. Ein späterer Vault-Wechsel würde die ausdrückliche Auswahl und Übernahme der betreffenden Einträge erfordern.

## Geteilte Läufe und Gruppen

Der [SDK-Leser für Android](https://github.com/aPeterHeise/vibemarket-sdk/blob/v0.5.1/docs/android.md#read-a-shared-space) verwendet die persönliche OAuth-Sitzung für Freundesfeed, Posteingang, Clubmitgliedschaft und Clubrangliste. Beim Kontowechsel schließt Laufklar den Leser und verwirft angezeigte Daten. Das öffentlich lesbare Clubprofil bleibt für Gäste über eine anonyme Anfrage bei Grain erreichbar.

In `SocialSchema.trustedOrigins` stehen die zulässigen HTTPS-Adressen von Grain, Vibe ID, Eurosky und Bluesky. Für weitere Anbieter die tatsächlichen PDS-Adressen der Space-Verwalter und Autoren sowie gegebenenfalls die Hosts von `did:web` nach Prüfung ergänzen und neu bauen. Ein Login-Host wie `bsky.social` deckt andere Server des Anbieters nicht automatisch ab. Ein unbekannter Host kann zu unvollständigen oder nicht verfügbaren Feeds führen. Es gibt keinen öffentlichen Ersatzabruf.

Die [Leserechte](https://github.com/aPeterHeise/vibemarket-sdk/blob/v0.5.1/docs/providers.md#read-an-existing-shared-space) gelten für den ganzen jeweiligen Space. Die bestehenden Rechte einschließlich [org.atgrp.authParticipate](https://www.atmospheregroups.org/spec/lexicons/org-atgrp-authParticipate/) reichen aus. Der lokale Filter für das aktuelle und das ältere Laufformat schränkt die übertragenen Daten nicht ein. Die Rangliste verwendet nur den letzten Stand. Kann Laufklar die Moderationsregeln aus dem Mitglieder- oder Lauf-Space nicht vollständig laden, bleiben Clubbeiträge verborgen.
