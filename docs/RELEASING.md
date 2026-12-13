# Manuelle Firebase-Verteilung

Uploads zu Firebase App Distribution bleiben auf Wunsch des Eigentümers manuell. GitHub-Releases lösen keinen automatischen Upload aus. Es gibt kein GitHub-Servicekonto, keinen Workload-Identity-Provider und keine in GitHub gespeicherten Firebase-Anmeldedaten für diesen Ablauf.

Version 0.1.6 (Versionscode 7) wurde am 13. November 2026 manuell hochgeladen und an den konfigurierten Tester verteilt. Firebase-Release-ID: `5f82flfumt73g`.

Das manuelle Werkzeug verteilt die signierte APK aus dem GitHub-Release unverändert und übernimmt dessen Release-Notizen.

## Ein Release verteilen

Nach Veröffentlichung des GitHub-Releases im Projektverzeichnis ausführen:

```bash
bash scripts/distribute_firebase_release.sh v0.1.6
```

Für eine neue Version den Tag entsprechend ersetzen. Voraussetzungen sind Python 3, Node.js 20 oder neuer, die GitHub-CLI und eine gültige lokale Firebase-Anmeldung. Bei Bedarf anmelden:

```bash
gh auth login
npx -y firebase-tools@latest login
```

Die Firebase-Anmeldung bleibt in der lokalen CLI-Konfiguration außerhalb des Repositorys. Das Skript benötigt keine privaten Servicekonto-Schlüssel. Temporäre APK- und Notizdateien werden nach dem Lauf entfernt.

## GitHub-Release vorbereiten

1. Android-Version (`versionName`, `versionCode`) erhöhen, prüfen und die Release-APK mit demselben Schlüssel bauen.
2. Code nach GitHub pushen.
3. Release mit Tag `v<version>` und diesen beiden Dateien veröffentlichen:
   - `laufklar-v<version>.apk`
   - `SHA256SUMS` mit genau einer Zeile: `<sha256>  laufklar-v<version>.apk`
4. Den manuellen Verteilungsbefehl mit diesem Tag ausführen.

Das Werkzeug prüft SHA-256, Dateiname, Dateigröße und den GitHub-Asset-Digest, soweit vorhanden. Entwürfe, fehlende Dateien oder abweichende Prüfsummen werden nicht verteilt. Bei verspäteten Assets wartet es bis zu einer Minute. Ein zweiter Build ist nicht erforderlich; das Update behält die vorhandene Signatur.

Eine interne Vorschau kann direkt aus dem geprüften, signierten PR-Build an Firebase App Distribution gehen. Dazu die APK-Version und den Signaturfingerabdruck mit `apksigner` prüfen, einen SHA-256-Hash protokollieren und `firebase appdistribution:distribute` mit der vorhandenen App-ID, den Release-Notizen und `--testers-file .firebase-testers` aufrufen. So bleibt der Download auf die eingeladenen Tester beschränkt.

## Empfänger

Ein Upload wird nur auf ausdrückliche Anweisung des Eigentümers ausgeführt.

Die lokale, nicht getrackte Datei `.firebase-testers` enthält die ausgewählten Tester-E-Mail-Adressen. Sie wird nicht nach GitHub übertragen. Der Empfänger wird erst beim ausdrücklich angeforderten Upload an Firebase übergeben.

Alternativ lassen sich Empfänger für einen einzelnen manuellen Aufruf über die Umgebungsvariablen `FIREBASE_TESTERS` und optional `FIREBASE_GROUPS` angeben. Mehrere E-Mail-Adressen oder Firebase-Gruppen-Aliase mit Kommas trennen. Ohne Empfänger bricht das Skript ab, statt unbemerkt nur die APK hochzuladen.

Tester müssen die Firebase-Einladung annehmen. Der Befehl zeigt nach erfolgreicher Verteilung Links zur Firebase-Konsole und zur Installation. Eine identische APK wird bei erneutem Upload dem bestehenden Firebase-Release zugeordnet.

## Firebase-Ziel und Konfigurationsdatei

- Projekt: `peter-heise-website-2026` (`166111565018`)
- Android-Paket: `de.laufklar.app`
- Firebase App-ID: `1:166111565018:android:bb37d20790d50bbbe581e3`

Diese Kennungen sind keine Zugangsdaten. Die bereitgestellte `google-services.json` wurde nur zur Zuordnung dieser Kennungen gelesen und nicht in das Repository kopiert. Für App Distribution allein reichen die Registrierung und die signierte APK; der Google-Services-Gradle-Plugin und Firebase-Runtime-SDKs sind dafür nicht erforderlich.

`.gitignore` schließt Google-Services-Dateien, lokale Umgebungsdateien, private Schlüssel und Zertifikatscontainer, typische Servicekonto-/Anmeldedateien, Firebase-Debuglogs und generierte GitHub-OIDC-Anmeldedateien aus. Zugangsdaten unter abweichenden Namen müssen ebenfalls vor jedem Commit geprüft werden; `.gitignore` entfernt keine bereits getrackten Dateien.

## Quellen

- [Firebase: APKs mit der CLI verteilen](https://firebase.google.com/docs/app-distribution/android/distribute-cli)
- [Firebase: Servicekonto und Zugangsdaten](https://firebase.google.com/docs/app-distribution/authenticate-service-account?platform=android)

## Community-Hosting und AT Protocol

Der Onepager und die OAuth-Dateien liegen in `community-hosting/public`. Deployments gehen ausschließlich an die Site `laufklar-community`.

```bash
npm ci --prefix community-hosting
npm run --prefix community-hosting build
firebase deploy --config community-hosting/firebase.json --only hosting --project peter-heise-website-2026
```

- `laufklar.apps.pheise.de` verweist per CNAME auf `laufklar-community.web.app`.
- `_lexicon.laufklar.apps.pheise.de` enthält `did=did:plc:cwjkpii2bsumw4tk3iypqy6d`. Das ist das öffentliche Konto für die fünf Schemas, keine Anmeldung und kein Zugriff auf Laufdaten.
- Nach dem Hosting-Deployment die Schemas als Kontoinhaber in [Laufklar-Datenformate](https://laufklar-community.web.app/schema-publisher.html) veröffentlichen. Bei Änderungen der Space-Typen diesen Schritt wiederholen. Den [Mitglieder-Space für Läufer München](https://laufklar-community.web.app/club-setup.html) nur bei der Ersteinrichtung als Gruppenadmin anlegen.
- Vor der ersten App-Version mit [for-my.space](https://tangled.org/larakin.systems/for-my) prüfen, dass die veröffentlichten Typen `friendRuns` und `clubRuns` jeweils `space.for-my.activity` und `de.pheise.apps.laufklar.activity` enthalten. Die [Space-Berechtigungen](https://atproto.com/specs/permission) verwenden die Collections der Typdeklaration. Laufklar veröffentlicht nur seine eigenen fünf Schemas. Das externe Aktivitätsformat wird referenziert.
- Mit Testkonten einen neuen Lauf für beide Empfängergruppen teilen, die Distanz korrigieren und die Freigabe je Ziel einzeln zurückziehen. Feed und Rangliste auch mit einem älteren Beitrag prüfen. Alte App-Versionen lesen nur das bisherige Format.
- Für einen neuen Signaturschlüssel den Fingerabdruck in `public/.well-known/assetlinks.json` aktualisieren und die bestätigten App-Links auf Android erneut prüfen.
