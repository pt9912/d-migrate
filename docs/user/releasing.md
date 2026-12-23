# Release Guide

> Anleitung für das Veröffentlichen einer neuen `d-migrate`-Version.
> Dieses Dokument beschreibt Voraussetzungen, Pre-Release-Checks, den
> Schritt-für-Schritt-Ablauf für GitHub-Release-Assets, OCI und Homebrew
> sowie Rollback-Szenarien.
>
> Hinweis: Ein öffentlicher Library-Publish-Vertrag ist bewusst noch nicht Teil
> dieses Dokuments. Das Publishing steht seit
> [ADR 0037](../adr/0037-database-agnostic-first-staffelung.md) (2026-07-17) **hinter dem
> Treiber-Port-Umbau** (Milestone: Langfristige Vision) und **nicht** mehr bei 1.0.0: Der Umbau bricht
> Port-Signaturen, eine Stabilitätszusage mit 1.0.0 träfe also genau die Module, deren Bruch
> bereits beschlossen ist. **1.0.0 liefert CLI, OCI-Image und MCP — keine Library-Artefakte.**
> Als Kanal ist seit [ADR 0036](../adr/0036-library-artefakte-github-packages.md) **GitHub
> Packages** gesetzt, nicht das ursprünglich geplante Maven-Central-Portal; die
> Artefaktklassifikation unten bleibt gültig.
>
> **1.0.0-Artefaktklassifikation** — welche Module als Library veröffentlicht werden,
> wenn der Publish-Workflow ([ADR 0036](../adr/0036-library-artefakte-github-packages.md):
> GitHub Packages) gebaut wird. Angelegt in 0.9.1 Phase G, **aktualisiert 2026-07-17**
> gegen den tatsächlichen Modulschnitt (die Erstfassung kannte den Port-Split noch nicht
> und ließ 9 Module unerfasst).
>
> | Gruppe | Module | Publish-Ziel |
> |--------|--------|-------------|
> | Foundation | `hexagon:core` | Kernartefakt |
> | Ports | `hexagon:ports-common`, `hexagon:ports-read`, `hexagon:ports-write`, `hexagon:ports-execute` | Kernartefakt |
> | Ports (Umbrella) | `hexagon:ports` | Kernartefakt — **Vorbehalt**, s. u. |
> | Driver Runtime | `driver-common`, `driver-postgresql`, `driver-mysql`, `driver-sqlite`, `driver-mssql`, `driver-oracle` | Kernartefakt |
> | Optional Extensions | `hexagon:profiling`, `driver-postgresql-profiling`, `driver-mysql-profiling`, `driver-sqlite-profiling`, `formats`, `streaming` | Zusatzartefakt |
> | Optional Extensions | `formats-parquet` | Zusatzartefakt — **Vorbehalt**, s. u. |
> | Anwendung | `hexagon:application`, `adapters:driving:cli`, `adapters:driving:mcp`, `integrations`, `connection-config`, `persistence-jdbc`, `audit-logging`, `storage-file`, `storage-s3`, `text-icu`, `test:*` | nicht publiziert |
>
> **Leitlinie**: Publiziert wird, was ein einbettender Fremd-Consumer braucht, um d-migrate
> als Bibliothek zu *benutzen* — Domänenmodell, Port-Contracts, Treiber-Runtime, austauschbare
> Codecs. Nicht publiziert wird, was *diese* Anwendung verdrahtet.
>
> Der Umkehrschluss „hängt nur an `ports-common`, also wiederverwendbar" trägt **nicht**:
> `audit-logging`, `connection-config`, `storage-file`, `storage-s3` und `text-icu` haben ein
> technisch makelloses Library-Profil (schmale Fläche, kaum Fremdlast), bedienen aber Ports mit
> d-migrate-eigener Server-Semantik (Upload-Segmente, Artefakt-Content, `.d-migrate.yaml`-Schema).
> Der Hexagon-Schnitt macht sie **austauschbar, nicht wiederverwendbar** — ein Fremd-Consumer
> implementiert diese Ports selbst; genau dafür sind sie da.
>
> Die Lesefläche ist bereits ausführbar festgenagelt:
> [`test/consumer-read-probe`](../../test/consumer-read-probe/build.gradle.kts) kompiliert gegen
> `ports-read`, `ports-common`, `core`, `driver-common`, `formats` — „if this module compiles,
> external read consumers can integrate".
>
> **Vorbehalte vor dem Publish** (beide sind Bedingungen, keine Blocker der Klassifikation):
>
> - `hexagon:ports` ist kein reiner Umbrella: es trägt zusätzlich `DatabaseDriver`,
>   `DatabaseDriverRegistry` (globales, veränderliches Singleton) und `PreGenerationValidator`.
>   Wer die Umbrella-Bequemlichkeit zieht, bekommt das Registry zwangsweise mit. Vor einem
>   Publish klären, ob diese Typen nach `ports-common` (oder ein eigenes Modul) gehören.
> - `formats-parquet` manipuliert den Dependency-Graphen (`constraints { rejectAll() }` auf
>   parquet-avro/-protobuf/avro, `configurations.all { exclude … }` für snappy/zstd). Solche
>   Footprint-Entscheidungen werden in die Gradle-Metadata publiziert und **schlagen auf den
>   Consumer durch** — sie können den Graphen eines Consumers brechen, der Avro oder Snappy aus
>   anderen Gründen braucht. Vor einem Publish aus dem publizierten Scope nehmen.

---

## 1. Branching-Modell

`d-migrate` arbeitet seit v1.0.1 mit **einem** Branch
([ADR 0045](../adr/0045-ein-branch-main-statt-develop-main.md)):

- **`main`** — Entwicklung, Integration **und** Releases. Der Default-Branch ist
  damit zugleich das, was GitHub fuer Repo-Automatisierung liest
  (`dependabot.yml`, `schedule:`, `workflow_dispatch`) — die Cherry-Pick-Rituale
  des frueheren Modells entfallen.
- **Tags** `vX.Y.Z` markieren Releases direkt auf `main`; die Release-Historie
  liefern die Tags, nicht ein separater Branch.
- **Versionierung** folgt [SemVer 2.0](https://semver.org/spec/v2.0.0.html);
  zwischen Releases traegt [`build.gradle.kts`](../../build.gradle.kts) ein
  `-SNAPSHOT`-Suffix.

Beispiel:

```
main:  ... -> "Release X.Y.Z"  <- tag vX.Y.Z -> (Bump X.Y.(Z+1)-SNAPSHOT) -> ...
```

---

## 2. Voraussetzungen

| Voraussetzung                                 | Prüfung                                                                       |
| --------------------------------------------- | ----------------------------------------------------------------------------- |
| Sauberer Working-Tree auf `main`              | `git status` zeigt keine Änderungen                                           |
| `main` ist auf dem aktuellen Stand            | `git pull --ff-only origin main`                                              |
| Docker verfügbar (lokaler Pre-Release-Build)  | `docker version`                                                              |
| `gh` CLI authentifiziert                      | `gh auth status`                                                              |
| `brew` verfügbar auf einem Verifikations-Host | `brew --version`                                                              |
| Schreibrechte auf `main` und Tags im Remote   | —                                                                             |
| Alle PRs für den Release sind gemerged        | GitHub-Milestone leer                                                         |
| `HOMEBREW_TAP_GITHUB_TOKEN` nicht abgelaufen  | `gh secret list --repo pt9912/d-migrate` (Update-Datum prüfen) — fine-grained PATs laufen ab; ein abgelaufener Token lässt den Tag-Publish mit `401` scheitern (nur der Homebrew-Tap-Push, nicht der GitHub-Release) |
| `DOCKERHUB_TOKEN` vorhanden und nicht abgelaufen | `gh secret list --repo pt9912/d-migrate` (Update-Datum prüfen) — Docker-Hub-PATs können ablaufen. **Fehlt** das Secret, wird der Docker-Hub-Push **still übersprungen** (grüner Build, kein Image, s. [4.3.1](#431-docker-hub-spiegel)); ist es **abgelaufen**, scheitert der Login und der Tag-Build wird rot |

---

## 3. Pre-Release-Checks

**Alle Punkte müssen grün sein, bevor der Release-Commit erstellt wird.**

### 3.1 Vollständiger Build & Test im Docker-Container

```bash
docker build --target runtime -t d-migrate:pre-release . 2>&1 | tee /tmp/build.log
```

Der `runtime`-Stage kopiert aus dem `build`-Stage, dessen Default-Tasks
`build :adapters:driving:cli:installDist` sind — dieser eine Build läuft
daher **alle Tests aller Module** *und* erzeugt das Smoke-Image
`d-migrate:pre-release`, gegen das die Smokes in §3.3 laufen. Erwartetes
Ergebnis: `BUILD SUCCESSFUL`.

> **Wichtig:** **nicht** `make docker-build` benutzen. Es baut zwar dieselbe
> `runtime`-Stage, aber mit einer Task-Liste, die nur **packt**
> (`assemble` + `installDist`): die Modul-Tests laufen dort nicht, und das
> Ergebnis heißt `$(IMAGE):$(IMAGE_TAG)`, nicht `d-migrate:pre-release`.
> Geprüft wird an anderer Stelle — `build.yml` fährt `make ci-build`, und für
> diesen Vorab-Check ist genau der obige direkte Aufruf gedacht, der die
> Default-Tasks der `build`-Stage nimmt.
>
> Ein blankes `docker build .` **ohne** `--target` baut wiederum die **letzte**
> Dockerfile-Stage (`ast-grep`, eigene Node-Base) und liefert überhaupt kein
> Runtime-Image.
>
> Nach einer Quelländerung zusätzlich `--no-cache-filter compile,build`
> anhängen, sonst liefert der gecachte `compile`-Layer alten Code.

Das separate Coverage-Gate (`koverVerify`) läuft in der CI über
`make ci-build`; lokal kann es mit
`docker build --target build --build-arg GRADLE_TASKS="build koverVerify --no-build-cache" .`
mitgeprüft werden.

Für eine garantiert frische Test-Ausführung ohne Build-Cache (Spezialfall,
deshalb direkter Docker-Aufruf statt `make docker-test` — letzteres
nutzt den Cache):

```bash
docker build --no-cache --target build \
  --build-arg GRADLE_TASKS="build --no-build-cache --rerun-tasks" \
  -t d-migrate:fresh-test .
```

`--no-cache` umgeht den Docker-Layer-Cache, `--no-build-cache` und
`--rerun-tasks` den Gradle-Build-Cache. Der Lauf bleibt im Container; im
Arbeitsbaum entstehen keine Build-Artefakte.

### 3.2 Lokaler Preflight der Release-Assets

```bash
make release-assets 2>&1 | tee /tmp/release-assets.log

ls -1 adapters/driving/cli/build/release
cat adapters/driving/cli/build/release/*.sha256
```

`make release-assets` baut das `release-assets`-Stage-Image
(Default-Tag `d-migrate:release-assets`), erzeugt im Container die
ZIP-/TAR-/SHA256-Assets sowie `THIRD-PARTY-NOTICES.md` über
`:adapters:driving:cli:assembleReleaseAssets` und extrahiert sie via
`docker run … | tar xf -` nach `adapters/driving/cli/build/release/` <!-- d-check:ignore (Build-Ausgabe, entsteht zur Build-Zeit; ADR 0011) -->
(der `release-assets`-Stage tart genau dieses Verzeichnis).

`assembleReleaseAssets` prüft dabei mit, dass **jedes** Archiv die
Drittanbieter-Hinweise trägt (`verifyThirdPartyNotices`): der ausgelieferte
Bundle enthält `ojdbc11` unter den Oracle Free Use Terms and Conditions, und
die Pflicht trifft die Weiterverbreitung — eine Datei im Repository erfüllt
sie für niemanden, der ein ZIP herunterlädt. Für das Runtime-Image prüft es
`make docker-smoke`.

Außerdem startet `assembleReleaseAssets` die ZIP-Distribution gegen alle fünf
Dialekte (`smokeReleaseZip`), ohne dass dort ein Server läuft: `schema generate`
je Ziel prüft das Dialekt-Register, `schema reverse` gegen eine unerreichbare
Quelle prüft JDBC-Treiber und Namensauflösung und muss mit dem gewöhnlichen
Verbindungsfehler enden (Exit 4). `--help` leistet das nicht. Deshalb blieb
unbemerkt, dass das bis 1.13.0 ausgelieferte Fat-JAR nur den PostgreSQL-Treiber
registrierte und jede Namensauflösung abbrach. Das Fat-JAR gibt es seit 1.14.0
nicht mehr.

Wichtig:

- `adapters/driving/cli/build/release` ist nur der lokale Preflight-Ordner <!-- d-check:ignore (Build-Ausgabe, entsteht zur Build-Zeit; ADR 0011) -->
- die Dateien am GitHub-Release baut `release-homebrew.yml` beim Tag-Push selbst,
  siehe [4.4](#44-release-assets-aus-dem-grünen-tag-build-beziehen) und
  [4.5](#45-github-release-erstellen)

### 3.3 Smoke-Test der CLI gegen die Fixture-Schemas

Voraussetzung: Die folgenden Fixture-Dateien müssen unter
`adapters/driven/formats/src/test/resources/fixtures/schemas/` existieren:
`minimal.yaml`, `e-commerce.yaml`.

```bash
docker run --rm -v "$(pwd)/adapters/driven/formats/src/test/resources/fixtures/schemas:/work" \
  d-migrate:pre-release schema generate --source /work/minimal.yaml --target postgresql

docker run --rm -v "$(pwd)/adapters/driven/formats/src/test/resources/fixtures/schemas:/work" \
  d-migrate:pre-release schema generate --source /work/e-commerce.yaml --target sqlite --generate-rollback
```

#### Schema Compare (file/file)

```bash
docker run --rm -v "$(pwd)/adapters/driven/formats/src/test/resources/fixtures/schemas:/work" \
  d-migrate:pre-release schema compare --source file:/work/minimal.yaml --target file:/work/e-commerce.yaml
```

#### DB-basierte Smokes (Reverse, Compare, Transfer)

Lokales Docker-Netzwerk mit PostgreSQL und MySQL aufsetzen:

```bash
SMOKE_DIR="$(mktemp -d)"; chmod 777 "${SMOKE_DIR}"
mkdir -p "${SMOKE_DIR}/out"; chmod 777 "${SMOKE_DIR}/out"
# Das Runtime-Image läuft als uid 10001; ein `mktemp -d` gehört der Host-UID
# mit Mode 700 → der Container kann sonst nicht in gemountete Out-Dirs
# schreiben (reverse/transfer-Ausgabe scheitert mit "Failed to write").

cat > "${SMOKE_DIR}/d-migrate.yaml" <<'YAML'
database:
  connections:
    smoke_pg: "postgresql://dmigrate:dmigrate@d-migrate-smoke-pg:5432/dmigrate"
    smoke_mysql: "mysql://dmigrate:dmigrate@d-migrate-smoke-mysql:3306/dmigrate"
YAML

docker network inspect d-migrate-smoke >/dev/null 2>&1 || \
  docker network create d-migrate-smoke
```

> Die Versionen entsprechen der Matrix, gegen die auch die Suiten laufen. Die
> verbindliche, per Digest gepinnte Liste steht an einer Stelle:
> [`test/test-images`](../../test/test-images/src/main/kotlin/dev/dmigrate/test/images/TestImages.kt).
> Wer sie hebt, hebt sie dort — und zieht diesen Abschnitt mit.

```bash

docker run -d --rm --name d-migrate-smoke-pg --network d-migrate-smoke \
  -e POSTGRES_USER=dmigrate \
  -e POSTGRES_PASSWORD=dmigrate \
  -e POSTGRES_DB=dmigrate \
  postgres:18-alpine

docker run -d --rm --name d-migrate-smoke-mysql --network d-migrate-smoke \
  -e MYSQL_DATABASE=dmigrate \
  -e MYSQL_USER=dmigrate \
  -e MYSQL_PASSWORD=dmigrate \
  -e MYSQL_ROOT_PASSWORD=dmigrate \
  mysql:9.7.2

docker run --rm --network d-migrate-smoke \
  -e PGPASSWORD=dmigrate \
  -v "$(pwd)/adapters/driven/formats/src/test/resources/fixtures/ddl:/fixtures:ro" \
  postgres:18-alpine sh -lc '
    until pg_isready -h d-migrate-smoke-pg -U dmigrate >/dev/null 2>&1; do sleep 1; done
    psql -h d-migrate-smoke-pg -U dmigrate -d dmigrate -f /fixtures/minimal.postgresql.sql
    psql -h d-migrate-smoke-pg -U dmigrate -d dmigrate -c "INSERT INTO users(name) VALUES (\$\$smoke user\$\$);"
  '

docker run --rm --network d-migrate-smoke \
  -v "$(pwd)/adapters/driven/formats/src/test/resources/fixtures/ddl:/fixtures:ro" \
  mysql:9.7.2 sh -lc '
    until mysqladmin ping -h d-migrate-smoke-mysql -u dmigrate -pdmigrate --silent; do sleep 1; done
    mysql -h d-migrate-smoke-mysql -u dmigrate -pdmigrate dmigrate < /fixtures/minimal.mysql.sql
  '
```

Schema Reverse:

```bash
docker run --rm --network d-migrate-smoke \
  -v "${SMOKE_DIR}:/smoke" \
  d-migrate:pre-release \
  --config /smoke/d-migrate.yaml \
  schema reverse --source smoke_pg --output /smoke/out/reverse.yaml --report /smoke/out/reverse.report.yaml
```

Schema Compare (file/db und db/db):

```bash
docker run --rm --network d-migrate-smoke \
  -v "${SMOKE_DIR}:/smoke" \
  -v "$(pwd):/repo:ro" \
  d-migrate:pre-release \
  --config /smoke/d-migrate.yaml \
  schema compare --source file:/repo/adapters/driven/formats/src/test/resources/fixtures/schemas/minimal.yaml --target db:smoke_pg

docker run --rm --network d-migrate-smoke \
  -v "${SMOKE_DIR}:/smoke" \
  d-migrate:pre-release \
  --config /smoke/d-migrate.yaml \
  schema compare --source db:smoke_pg --target db:smoke_mysql
```

Data Transfer:

```bash
docker run --rm --network d-migrate-smoke \
  -v "${SMOKE_DIR}:/smoke" \
  d-migrate:pre-release \
  --config /smoke/d-migrate.yaml \
  data transfer --source smoke_pg --target smoke_mysql --tables users
```

Aufräumen:

```bash
docker stop d-migrate-smoke-pg d-migrate-smoke-mysql 2>/dev/null
docker network rm d-migrate-smoke 2>/dev/null
rm -rf "${SMOKE_DIR}"
```

#### Tool-Export-Smoke

Fixture-Schema: `test/integration-integrations/src/test/resources/fixtures/export-test-schema.yaml`

```bash
SMOKE_OUT="$(mktemp -d)"; chmod 777 "${SMOKE_OUT}"
# uid-10001-Container muss in das gemountete /out schreiben können (s. §3.3
# oben); ohne `chmod 777` scheitern die Tool-Exports mit `EXIT=7 Failed to write`.
# Die erzeugten Dateien gehören danach uid 10001 — zum Aufräumen ggf.
# `docker run --rm -v "${SMOKE_OUT}":/o --entrypoint sh d-migrate:pre-release -c 'rm -rf /o/*'`.

# Flyway
docker run --rm \
  -v "$(pwd)/test/integration-integrations/src/test/resources/fixtures:/work:ro" \
  -v "${SMOKE_OUT}:/out" \
  d-migrate:pre-release \
  export flyway --source /work/export-test-schema.yaml --target postgresql --version 1 --output /out/flyway
# Erwartete Artefakte: /out/flyway/V1__export_test.sql

# Flyway mit Rollback
docker run --rm \
  -v "$(pwd)/test/integration-integrations/src/test/resources/fixtures:/work:ro" \
  -v "${SMOKE_OUT}:/out" \
  d-migrate:pre-release \
  export flyway --source /work/export-test-schema.yaml --target postgresql --version 2 --output /out/flyway-rb --generate-rollback
# Erwartete Artefakte: /out/flyway-rb/V2__export_test.sql, /out/flyway-rb/U2__export_test.sql

# Liquibase
docker run --rm \
  -v "$(pwd)/test/integration-integrations/src/test/resources/fixtures:/work:ro" \
  -v "${SMOKE_OUT}:/out" \
  d-migrate:pre-release \
  export liquibase --source /work/export-test-schema.yaml --target mysql --version 1.0 --output /out/liquibase --generate-rollback
# Erwartete Artefakte: /out/liquibase/changelog-1.0-export_test.xml

# Django
docker run --rm \
  -v "$(pwd)/test/integration-integrations/src/test/resources/fixtures:/work:ro" \
  -v "${SMOKE_OUT}:/out" \
  d-migrate:pre-release \
  export django --source /work/export-test-schema.yaml --target sqlite --version 0001 --output /out/django
# Erwartete Artefakte: /out/django/0001.py

# Knex
docker run --rm \
  -v "$(pwd)/test/integration-integrations/src/test/resources/fixtures:/work:ro" \
  -v "${SMOKE_OUT}:/out" \
  d-migrate:pre-release \
  export knex --source /work/export-test-schema.yaml --target sqlite --version 20260414120000 --output /out/knex
# Erwartete Artefakte: /out/knex/20260414120000.js

# Prüfen, dass alle Artefakte existieren
ls -la "${SMOKE_OUT}"/flyway/ "${SMOKE_OUT}"/flyway-rb/ "${SMOKE_OUT}"/liquibase/ "${SMOKE_OUT}"/django/ "${SMOKE_OUT}"/knex/

rm -rf "${SMOKE_OUT}"
find . -type d -name "build" -prune -exec rm -rf {} + 
```

Hinweis: Diese Smokes prüfen nur, dass die CLI die erwarteten Artefakte
erzeugt. Die echte Tool-Runtime-Validierung (Flyway→PostgreSQL,
Liquibase→PostgreSQL, Django→SQLite, Knex→SQLite) wird über
`scripts/test-integration-docker.sh` als Integrations-Test-Matrix
ausgeführt. Flyway-Undo erfordert Flyway Teams/Enterprise und ist in den
Smokes nur als Dateierzeugung, nicht als Runtime-Ausführung validiert.

### 3.4 CHANGELOG-Review

- `[Unreleased]`-Block **gegen den Commit-Bereich** abgleichen, nicht aus dem Gedächtnis:

  ```bash
  LAST=$(git describe --tags --abbrev=0)
  git log --oneline "${LAST}..HEAD" | wc -l                      # wie viele Commits?
  git log --oneline "${LAST}..HEAD" --grep='^feat\|^fix' | cat   # was davon ist nutzersichtbar?
  ```

  Jeder `feat:`/`fix:`-Commit muss sich im Block wiederfinden **oder** bewusst nicht
  (rein interne Refactorings, Test-Infrastruktur). Beim `1.0.0-RC2`-Cut standen drei
  Einträge im Block, während 102 Commits aufgelaufen waren — die gesamte
  Native-Distribution, das Docker-Hub-Spiegeln und das Security-Vollaudit fehlten und
  mussten am Cut-Tag nachgeschrieben werden. **Besser: den Eintrag mit dem Feature
  committen**, dann ist dieser Abgleich nur noch eine Kontrolle.
- Sind die Einträge nach `Added / Changed / Fixed / Deprecated / Removed / Security`
  gegliedert (Keep-a-Changelog)?
- Stimmen die Test- und Coverage-Zahlen mit dem aktuellen Stand?

### 3.5 Coverage- und Workflow-Abgleich

Zwei CI-Workflows tragen den Release:

- [`.github/workflows/build.yml`](../../.github/workflows/build.yml) — Build, Tests, Coverage-Verify,
  Release-Asset-Upload als Workflow-Artefakt
- [`.github/workflows/release-homebrew.yml`](../../.github/workflows/release-homebrew.yml) — GitHub-Release-Publikation,
  `homebrew-releaser`-Push in den Tap `pt9912/homebrew-d-migrate`,
  macOS-Smoke über `verify-homebrew`

Vor jedem Release prüfen:

- deckt `koverVerify` weiterhin alle aktuellen JVM-Module ab?
- baut der Tag-Workflow `:adapters:driving:cli:assembleReleaseAssets`?
- lädt der Tag-Workflow das Artefakt `release-assets` hoch?
- ist der `verify-homebrew`-Job in [`release-homebrew.yml`](../../.github/workflows/release-homebrew.yml)
  unverändert einsatzbereit?

```bash
# Achtung: `koverVerify` und `assembleReleaseAssets` stehen NICHT woertlich in
# build.yml — der Workflow ruft `make`-Ziele auf, die Tasks stecken in
# CI_BUILD_TASKS bzw. in der release-assets-Stage des Dockerfiles. Ein Grep nur
# auf build.yml findet sie nicht und sieht wie ein Befund aus, obwohl alles in
# Ordnung ist.
rg -n "release-assets|make ci-build" .github/workflows/build.yml
rg -n "koverVerify|CI_BUILD_TASKS" Makefile
rg -n "assembleReleaseAssets" Dockerfile
rg -n "verify-homebrew|homebrew-releaser" .github/workflows/release-homebrew.yml
```

**Publish-Pfad proben statt hoffen.** Die Fragen oben werden gelesen; die folgende
wird ausgeführt. Der Probelauf baut das OCI-Image und meldet sich an beiden
Registries an, veröffentlicht aber nichts:

```bash
gh workflow run build.yml --ref main -f rehearse_publish=true
gh run watch "$(gh run list --workflow build.yml --event workflow_dispatch \
  --limit 1 --json databaseId --jq '.[0].databaseId')"
```

Grün heißt: Credentials gültig, beide Registries erreichbar, die Action-Pins
funktionsfähig, und `packaging/dockerhub/overview.md` trägt noch den
`__VERSION__`-Platzhalter samt gültiger Kurzbeschreibung. Rot heißt: derselbe
Fehler wäre sonst erst am Tag aufgeschlagen — mit einem halb veröffentlichten
Release als Ausgangslage.

Ungeprobt bleibt der Push selbst, weil er die Registry verändert, und das
native Container-Image, weil es das native Release-Binary braucht. Das baut der
eigene Workflow `native-container-image.yml` ([4.3.3](#433-natives-container-image)),
dessen Logins Wort für Wort dieselben sind wie im `docker`-Job.

> **Nicht auf einem Tag-Ref dispatchen.** Nötig ist es nie — der Probelauf
> gehört vor den Tag. Die Push-Schritte verlangen zusätzlich `event_name == 'push'`
> und fielen deshalb auch dort nicht an; verlassen sollte man sich nicht darauf.

Coverage-Breakdown auf Paketebene prüfen — Pakete unter 90% Line-Coverage
identifizieren. Befehle und jq-Filter: siehe
[`quality.md`](quality.md).

### 3.6 Dokumentations- und Packaging-Konsistenz

> **Beide Sprachfassungen, immer.** Jede Änderung an [`README.md`](../../README.md) gehört
> **im selben Commit** nach [`README.de.md`](../../README.de.md) und umgekehrt. Beim
> `1.0.0-RC2`-Cut wurde nur die englische gepflegt; die deutsche nannte danach noch
> Version 0.9.8 und führte 0.9.9 als „Geplant" — sechs Releases Rückstand, sichtbar auf
> der Startseite. `docs-check` prüft Links, **nicht** Gleichstand.

- [`README.md`](../../README.md) **und** [`README.de.md`](../../README.de.md): „Status"-Block
  (aktuelles Stable / aktuelle Vorabversion / als Nächstes) und die Versionsangabe im Abschnitt
  „What can I run today?" / „Was kann ich heute laufen lassen?" umstellen — **in beiden Dateien**
- [`docs/planning/in-progress/roadmap.md`](../planning/in-progress/roadmap.md) Milestone als ✅ markieren, Footer-Stand aktualisieren
- [`docs/user/guide.md`](guide.md) auf den aktuellen Funktionsumfang prüfen und ggf. aktualisieren
  (Modulliste, Beispielausgaben, neue CLI-Kommandos/Optionen)
- [`docs/user/anwenderhandbuch.md`](anwenderhandbuch.md): neue **Aufgaben** und neue
  Aufzählungsglieder (z. B. ein drittes `credentialRef`-Schema) einarbeiten, Befehlsreferenz
  (Anhang A) um neue Kommandos ergänzen
- [`docs/user/administrationshandbuch.md`](administrationshandbuch.md): neue **Distributionswege**
  und Betriebs-Schalter in die Deployment-Tabelle. Achtung: das Anwenderhandbuch delegiert
  „weitere Installationswege" hierher — fehlt der Eintrag, läuft der Verweis ins Leere
- [`packaging/dockerhub/`](../../packaging/dockerhub/README.md): `description.txt` und
  `overview.md` prüfen, wenn sich Tags, Nutzung oder Image-Eigenschaften geändert haben
- [`version.md`](../../version.md): „Aktuell"-Zeile, neue Verlaufs-Zeile **und** den
  `<a id>`-Anker auf die neue Version verschieben. Die bisherige Zeile verliert ihn — das
  ist beabsichtigt: feste Links auf die alte Version brechen dann als `anchor-missing`,
  und ein vergessener Bump fällt auf
- [`spec/cli-spec.md`](../../spec/cli-spec.md), [`spec/architecture.md`](../../spec/architecture.md) und [`docs/user/releasing.md`](releasing.md) auf den
  tatsächlichen Vertrag prüfen
- Seit der Versions-Quelle-Zentralisierung (2026-06-03) liest der
  gesamte Produktiv- und Test-Pfad seine Version über
  `dev.dmigrate.core.version.VersionInfo.PRODUCT_VERSION` aus
  [`hexagon/core/src/main/resources/dmigrate-version.properties`](../../hexagon/core/src/main/resources/dmigrate-version.properties).
  Diese Datei wird zur Build-Zeit aus [`build.gradle.kts`](../../build.gradle.kts)
  (`defaultProjectVersion`) befüllt — Hardcodes in
  `AbstractDdlGenerator`, `SchemaGenerateHelpers`,
  `TransformationReportWriter` und `NoOpAiProvider` gibt es nicht mehr.

### 3.7 Image-Scan vor dem Tag

Der Nightly [`image-scan.yml`](../../.github/workflows/image-scan.yml) prüft nur, was schon
veröffentlicht ist. Vor dem Tag deshalb beide Runtime-Images lokal bauen und prüfen. `--pull` und
`--no-cache-filter` sind nötig: aus dem Layer-Cache käme ein alter Paketstand.

```bash
make docker-oci-build DOCKER_OCI_IMAGE=d-migrate:pre-release \
  DOCKER_BUILD_FLAGS="--pull --no-cache-filter runtime"

# Das Binary des letzten Releases genügt, geprüft werden die OS-Pakete.
gh release download vA.B.C -p 'd-migrate-A.B.C-linux-x64' -D /tmp/d-migrate-native
make native-runtime-from-binary NATIVE_RUNTIME_TAG=d-migrate:native-pre-release \
  NATIVE_BINARY=/tmp/d-migrate-native/d-migrate-A.B.C-linux-x64 \
  DOCKER_BUILD_FLAGS="--pull --no-cache-filter native-runtime-base"

make image-scan-local
```

Rot wird der Lauf nur bei CRITICAL-/HIGH-Befunden, für die es einen Fix gibt; ein gescheiterter Scan
endet ebenfalls rot und sagt das. Der Schritt ist bewusst kein CI-Gate: eine neu veröffentlichte CVE
soll keinen laufenden Tag-Build stoppen.

---

## 4. Release-Ablauf

### 4.1 Version-Bump auf `main`

```bash
git checkout main
git pull --ff-only origin main
```

Alle folgenden Dateien anpassen:

| Datei                                                                            | Änderung                                                                                                          |
| -------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------- |
| [`build.gradle.kts`](../../build.gradle.kts)                                                               | `version = "X.Y.Z-SNAPSHOT"` → `"X.Y.Z"`                                                                          |
| [`CHANGELOG.md`](../../CHANGELOG.md)                                             | `[Unreleased]` und neue Sektion `[X.Y.Z] - YYYY-MM-DD` einfügen, alle Einträge unter den neuen Header verschieben |
| [`README.md`](../../README.md)                                                                      | „Current Status"-Block: alte SNAPSHOT-Notiz durch released-Eintrag mit Link auf den GitHub-Tag ersetzen           |
| [`README.de.md`](../../README.de.md)                                             | dieselbe Änderung wie in `README.md` (Versionsangabe und „Status"-Block) — im selben Commit, s. [3.6](#36-dokumentations--und-packaging-konsistenz) |
| [`version.md`](../../version.md)                                                 | „Aktuell"-Zeile, Docker-Tag, neue Verlaufs-Zeile **und** `<a id>`-Anker auf die neue Version verschieben          |
| [`compare-matrix.env`](../../examples/mcp-e2e/expected/compare-matrix.env)      | `EXPECT_VERSION` auf dieselbe Version wie `build.gradle.kts`; die MCP-E2E-Compare-Matrix vergleicht dagegen       |
| Versions-Pins in `docs/`                                                         | `make docs-check` nach dem Bump fahren: das Modul `versions` meldet `version-stale` für jeden Pin, der noch die alte Version trägt (z. B. ein `ghcr.io/pt9912/d-migrate:X.Y.Z` in einem Repro-Kommando) — nachziehen |
| [`docs/user/guide.md`](guide.md), [`spec/cli-spec.md`](../../spec/cli-spec.md), [`spec/architecture.md`](../../spec/architecture.md), [`docs/user/releasing.md`](releasing.md) | falls der Release neue Kommandos, Flags, Distributionen oder Packaging-Schritte dokumentiert                      |
| [`docs/planning/in-progress/roadmap.md`](../planning/in-progress/roadmap.md)                                                                | Milestone-Datum aktualisieren, Footer `**Stand**:` und `**Status**:` bumpen                                       |

Hinweis: Kein einziger Kotlin-Pfad muss manuell angepasst werden —
sowohl CLI als auch alle Produktiv-Konsumenten (`AbstractDdlGenerator`,
`SchemaGenerateHelpers`, `TransformationReportWriter`,
`NoOpAiProvider`) lesen ihre Version über
`VersionInfo.PRODUCT_VERSION` aus dem zur Build-Zeit befüllten
`dmigrate-version.properties` in `:hexagon:core`. Einzige zu pflegende
Versions-Quelle ist [`build.gradle.kts`](../../build.gradle.kts) /
`defaultProjectVersion`.

### 4.2 Release-Commit auf `main`

```bash
git add build.gradle.kts CHANGELOG.md README.md README.de.md version.md docs/planning/in-progress/roadmap.md \
  examples/mcp-e2e/expected/compare-matrix.env
git add docs/user/guide.md spec/cli-spec.md spec/architecture.md docs/user/releasing.md
git commit -m "Release X.Y.Z"
git push origin main
```

Auf grünen CI-Build warten (`gh run watch` oder GitHub-UI).

### 4.3 Tag setzen und pushen

```bash
git checkout main
git pull --ff-only origin main
git tag -a vX.Y.Z -m "Release X.Y.Z"
git push origin vX.Y.Z
```

**Was die CI beim Tag-Push automatisch tut**
([`.github/workflows/build.yml`](../../.github/workflows/build.yml)):

1. Build + Tests gegen den Tag-Commit
2. Coverage-Verify
3. Build der Release-Assets über `:adapters:driving:cli:assembleReleaseAssets`
4. Upload des Workflow-Artefakts `release-assets`
5. `make docker-oci-build` baut das OCI-Image lokal aus der Dockerfile-`runtime`-Stage
   ([ADR 0041](../adr/0041-oci-image-aus-dockerfile-runtime-statt-jib.md)) — kein Jib mehr
6. Login zu `ghcr.io` mit `GITHUB_TOKEN`
7. Push zu `ghcr.io/pt9912/d-migrate:X.Y.Z` und `ghcr.io/pt9912/d-migrate:latest`
8. Login zu Docker Hub und derselbe Image-Push nach `pt9912/d-migrate:X.Y.Z`
   (plus `:latest` bei Stable) — s. [4.3.1](#431-docker-hub-spiegel). Fehlt das
   Secret `DOCKERHUB_TOKEN`, werden diese Schritte still übersprungen und der
   Tag-Build bleibt grün.
9. Nach `native-image.yml` (das `linux-x64`-Binary hängt am Release) verpackt
   `native-container-image.yml` genau dieses Binary als **natives Container-Image**
   und pusht `…:X.Y.Z-native` (+ `:native` bei Stable) nach GHCR und Docker Hub — s.
   [4.3.3](#433-natives-container-image).
10. Ebenfalls parallel legt `release-homebrew.yml` den GitHub-Release mit eigenen,
    neu gebauten Assets an und aktualisiert den Homebrew-Tap; der Job `verify-homebrew`
    installiert danach aus dem Tap. Siehe [4.5](#45-github-release-erstellen).

Auf den grünen Tag-Build warten, **bevor** der GitHub-Release veröffentlicht
wird:

```bash
gh run watch
```

#### 4.3.1 Docker-Hub-Spiegel

Docker Hub ist ein **Spiegel**, keine zweite Build-Quelle: gepusht wird exakt
dasselbe lokal gebaute Image, das auch nach GHCR geht. `ghcr.io` bleibt die
Referenz-Registry, auf die README und Handbücher verweisen. Die `:latest`-Regel
ist identisch zu GHCR: Prerelease-Tags (Version enthält ein `-`, etwa
`v1.0.0-RC1`) aktualisieren `:latest` **nicht**.

**Eingerichtet** (2026-07-17): Ziel-Repository ist das öffentliche
[`pt9912/d-migrate`](https://hub.docker.com/r/pt9912/d-migrate); die Secrets
liegen im GitHub-Repository. Es ist **keine Handarbeit pro Release nötig** — der
Tag-Build pusht von allein.

Der Push ist an die Präsenz des Secrets `DOCKERHUB_TOKEN` gekoppelt. Ist es nicht
gesetzt (Fork, abgelaufenes oder rotiertes Token), überspringt der Tag-Build die
Docker-Hub-Schritte mit einer Notice, statt rot zu werden — ein Zusatzkanal soll
keinen Release blockieren. Kehrseite: **ein stillschweigend übersprungener Push
fällt nicht auf**, deshalb steht der Docker-Hub-Pull fest in der
Verifikationsliste ([4.6](#46-verifikation-des-releases)).

Einrichtung von Grund auf — nur nötig, falls Konto, Repository oder Token neu
aufgesetzt werden müssen:

1. Auf [hub.docker.com](https://hub.docker.com) anmelden und das Repository
   `pt9912/d-migrate` anlegen (Public).
2. Unter *Account Settings → Personal access tokens* ein Token mit dem Scope
   **Read & Write** erzeugen.
3. Im GitHub-Repository unter *Settings → Secrets and variables → Actions*
   hinterlegen:
   - Secret `DOCKERHUB_USERNAME` — der Docker-Hub-Benutzername
   - Secret `DOCKERHUB_TOKEN` — das Token aus Schritt 2
4. Optional Variable `DOCKERHUB_IMAGE`, falls das Ziel-Repository von
   `pt9912/d-migrate` abweichen soll (z. B. nach Umzug in eine Organisation).

#### 4.3.2 Native-Image-Binaries

Der Tag-Push löst zusätzlich
[`.github/workflows/native-image.yml`](../../.github/workflows/native-image.yml)
aus. Der Workflow baut mit GraalVM je Betriebssystem ein eigenständiges
Binary — native-image kompiliert nicht cross, jedes OS baut auf seinem
eigenen Runner — und hängt die Ergebnisse an den GitHub-Release.

Die Assets tragen Plattform und Version im Namen, jeweils mit
Prüfsummen-Datei:

| Asset | Runner |
| --- | --- |
| `d-migrate-X.Y.Z-linux-x64` + `.sha256` | `ubuntu-latest` |
| `d-migrate-X.Y.Z-windows-x64.exe` + `.sha256` | `windows-latest` |

Plattform und Architektur werden im Workflow zur Laufzeit aus `uname`
abgeleitet, nicht in der Matrix hinterlegt — wechselt GitHub die
Runner-Architektur, ändert sich der Asset-Name mit, statt still falsch zu
werden.

Zur Einordnung:

- Das Native-Binary ist eine **zusätzliche** Distributionsklasse. Es ersetzt
  weder ZIP/TAR noch OCI-Image noch Homebrew; alle bisherigen Kanäle bleiben
  unverändert.
- Es deckt die **volle CLI** ab (`schema`, `reverse`, `compare`, `migrate`,
  `data`, `export`, `mcp` …) und braucht keine JVM. Bis Phase F.1 war der
  native Entrypoint auf ein Core-Subset (`schema validate`/`generate`)
  reduziert; seither ist der volle `MainKt` der einzige native Entrypoint.
- Jedes OS-Leg smoked sein eigenes Binary (`--help`, `schema validate --source`,
  `schema generate --source`), bevor es hochgeladen wird. Der Smoke bleibt
  DB-frei (der Runner stellt keine Datenbank); Windows ist lokal nicht nachbaubar,
  deshalb ist dieser Smoke dort die einzige Selbstvalidierung.
- Der Anhänge-Job erstellt **kein** Release, er lädt nur hoch. Das Release
  selbst kommt aus
  [`release-homebrew.yml`](../../.github/workflows/release-homebrew.yml),
  damit Titel, Notes und Prerelease-Flag in einer Hand bleiben. Findet der
  Job kein Release, wartet er in zehn Versuchen à 30 s und wird danach rot.
- **Nur das Linux-Leg ist ein Release-Gate** (Native-Slice Frage 6 = Hybrid): fehlt das
  `linux-x64`-Asset, wird der `attach-release`-Job **rot** und der Release ist **nicht** zu
  finalisieren. **Windows bleibt best-effort** — `fail-fast` ist aus, ein rotes Windows-Leg bricht
  das andere nicht ab, sein fehlendes Asset ist zulässig und der Release selbst bleibt gültig.
  Für macOS gibt es kein Native-Leg mehr ([ADR 0044](../adr/0044-kein-macos-native-binary.md)). Deshalb steht die Asset-Liste in der Verifikation
  ([4.6](#46-verifikation-des-releases)).
- **Das Linux-Binary besteht die MCP-E2E-Matrizen, bevor es angehängt wird.** Der Job `mcp-e2e-native` verpackt das
  `linux-x64`-Binary dieses Laufs in das Native-Runtime-Image (ohne zweiten Compile) und fährt dagegen die
  Scope-Matrix, den Dialekt-Roundtrip, die Compare-Matrix und `server.state` mit PostgreSQL
  (`make mcp-e2e-smoke`, `-roundtrip`, `-compare-matrix`, `-server-state`). Warum: Ein natives Binary scheitert an
  reflektiven Zugriffen (Gson-/Jackson-DTOs, Flyway-Scan) erst am Aufrufort; `--version` und `schema validate`
  sehen das nicht. Ist der Job rot, hängt `attach-release` nichts an und das native Image entsteht nicht. Der
  Dispatch-Lauf vor dem Tag zeigt es also schon vor dem Release.

Der Workflow lässt sich auch ohne Tag starten (`workflow_dispatch`), etwa um
das Rezept gegen `main` zu prüfen. Solche Läufe hängen nichts an ein
Release; ihre Binaries tragen statt der Version die Commit-Kurz-SHA und
liegen nur als Workflow-Artefakt vor.

Der Job `attach-release` läuft dabei mit, endet aber nach dem Einsammeln und
dem Linux-Gate. Das ist Absicht: Sonst wären das Zusammenführen der Artefakte
aus beiden OS-Legs und die Gate-Logik ausschließlich am Tag zu erleben — also
nur dann, wenn sie zählen. `os_scope: all` prüft dabei mehr als `linux`, weil
das Zusammenführen erst mit zwei Artefakten etwas zu tun bekommt.

```bash
gh workflow run native-image.yml --ref main
gh run watch
```

#### 4.3.3 Natives Container-Image

Zusätzlich zum JVM-OCI-Image (oben) und den rohen Native-Binaries
([4.3.2](#432-native-image-binaries)) publiziert der Tag-Build ein **natives
Container-Image**: dieselbe volle CLI als GraalVM-Binary, verpackt in ein
Runtime-Image (Entrypoint = Binary, Workdir `/work`, non-root, `mod_spatialite`).
Gebaut vom Workflow
[`native-container-image.yml`](../../.github/workflows/native-container-image.yml)
über `make native-runtime-from-binary`
(Stage `native-runtime-prebuilt` in
[`docker/native-image.Dockerfile`](../../docker/native-image.Dockerfile)).
**Kompiliert wird dabei nichts:** Verpackt wird das `linux-x64`-Release-Asset, das
[`native-image.yml`](../../.github/workflows/native-image.yml) gebaut, gesmoked
und angehängt hat, nach `sha256sum -c` gegen seine veröffentlichte Prüfsumme. Im
Image steckt also byte-genau das Binary vom Release. Der lokale Weg
`make native-runtime-build` (Stage `native-runtime`) kompiliert weiterhin selbst.

- **Tags:** `ghcr.io/pt9912/d-migrate:X.Y.Z-native` (versioniert) plus das
  bewegliche `:native`. `:native` bewegt sich nur, wenn der Tag die **höchste
  Stable-Version** aller `v*`-Tags ist: Prereleases fassen es nie an, und eine
  Nachlieferung für eine ältere Version dreht es nicht zurück. Docker-Hub-Spiegel
  `pt9912/d-migrate:X.Y.Z-native` unter derselben `DOCKERHUB_TOKEN`-Bedingung wie
  das JVM-Image ([4.3.1](#431-docker-hub-spiegel)).
- **Architektur:** nur `linux/amd64` — wie das JVM-Image.
- **Vor dem Push** wird das Image DB-frei gesmoked (`--version`, `--help`,
  `schema validate --source`); ein kaputtes Image blockiert den Push, nicht den
  Release.
- **Speicher:** Den einzigen Compile fährt `native-image.yml`. Dessen Step-Summary
  setzt den Peak-RSS-Wert ins Verhältnis zur Heap-Grenze des Builders und warnt ab
  90 %. Gemessen an v1.12.2: Linux 86 %, Windows 80 %.
- **Trigger:** Am Tag-Push ruft `native-image.yml` diesen Workflow als Job
  `native-container-image` auf, sobald `attach-release` grün ist (veröffentlicht).
  Ein rotes Windows-Leg verhindert das Image nicht. Außerdem per
  `workflow_dispatch` mit den Eingaben `tag` und `publish` (Default `false` = nur
  bauen und smoken).

**Nachliefern für einen bestehenden Tag** (z. B. wenn der Push in eine Registry
scheiterte; ein Tag lässt sich nicht erneut auslösen, und es braucht keine neue
Versionsnummer). Erst ohne `publish` probebauen, dann veröffentlichen.
Scheiterte dagegen der native **Compile**, fehlt das Asset: Dann den roten Lauf
von `native-image.yml` neu starten (`gh run rerun <run-id> --failed`). Er hängt
das Binary an und ruft das Image danach selbst auf.

```bash
gh workflow run native-container-image.yml -f tag=vX.Y.Z
gh workflow run native-container-image.yml -f tag=vX.Y.Z -f publish=true
```

Der Tag muss existieren und auf `^v[0-9]+\.[0-9]+\.[0-9]+` passen, und am Release
muss das `linux-x64`-Asset hängen. Ausgecheckt wird der Stand des Workflows,
nicht der Tag. Er braucht nur Dockerfile und Makefile, und ein älterer Tag kennt
das Verpacken eines fertigen Binarys noch nicht. `:native` bleibt unberührt, wenn
eine höhere Stable-Version existiert.

Das native Image ist eine **zusätzliche** Distributionsklasse — es ersetzt weder
das JVM-OCI-Image noch die rohen Binaries.

```bash
docker pull ghcr.io/pt9912/d-migrate:X.Y.Z-native
docker run --rm ghcr.io/pt9912/d-migrate:X.Y.Z-native --help
```

### 4.4 Release-Assets aus dem grünen Tag-Build beziehen

**Veröffentlicht werden diese Dateien nicht.** Die Assets am GitHub-Release baut
[`release-homebrew.yml`](../../.github/workflows/release-homebrew.yml) beim Tag-Push selbst
(`make release-assets`). Das Workflow-Artefakt `release-assets` aus
[`build.yml`](../../.github/workflows/build.yml) ist ein zweiter, eigener Bau desselben Tags.
Der Build ist nicht byte-reproduzierbar: Beide Fassungen sind in sich konsistent und passen
jeweils zu ihrer eigenen `.sha256`, sie sind aber nicht byte-gleich. Das Artefakt dient zum
lokalen Prüfen; der Fallback in [4.5](#45-github-release-erstellen) braucht es nicht.

```bash
# Tag-Run anhand des Refs identifizieren (filtert Branch-/PR-Runs heraus):
TAG="vX.Y.Z"
RUN_ID=$(gh run list --workflow build.yml --branch "${TAG}" --event push \
  --json databaseId,conclusion --jq '.[] | select(.conclusion=="success") | .databaseId' \
  | head -1)
echo "Tag-Run: ${RUN_ID}"

gh run download "${RUN_ID}" -n release-assets -D ./release-assets
ls -1 ./release-assets
cat ./release-assets/d-migrate-X.Y.Z.sha256
```

Wichtig:

- `adapters/driving/cli/build/release` aus Abschnitt 3.2 bleibt lokaler Preflight und ist nicht die <!-- d-check:ignore (Build-Ausgabe, entsteht zur Build-Zeit; ADR 0011) -->
  Publish-Quelle
- `./release-assets/*` wird **nicht** an den Release hochgeladen, siehe 4.5

### 4.5 GitHub-Release erstellen

Den Release legt [`release-homebrew.yml`](../../.github/workflows/release-homebrew.yml)
beim Tag-Push an (Job `publish`). Er lädt die eigenen Assets hoch, dazu
`d-migrate-X.Y.Z-homebrew.tar.gz`, setzt automatisch erzeugte Notes und
schreibt die Formula in den Tap. Die Formula pinnt die `sha256` dieses Tarballs.
Von Hand bleibt nur, die Notes durch die CHANGELOG-Sektion zu ersetzen.

**Kein `gh release upload --clobber`.** Damit würden Dateien ersetzt, die schon
ausgeliefert sind: mit ihrer veröffentlichten `.sha256` und von
`verify-homebrew` geprüft. Die neuen Bytes kämen aus einem anderen Bau
(siehe 4.4). Wer die Dateien schon heruntergeladen und ihre Prüfsumme notiert
hat, fände dann eine andere vor. Außerdem stammten `.tar` und
Homebrew-Tarball danach aus zwei verschiedenen Builds.

CHANGELOG-Inhalt für die Release-Notes extrahieren:

```bash
# CHANGELOG-Sektion für X.Y.Z extrahieren (alles bis zur nächsten ##-Sektion).
# Hinweis: Das awk-Pattern mit geschachteltem exit ist fragil und hat in der
# Vergangenheit wiederholt leere oder unvollständige Release-Notes erzeugt.
# Das folgende sed-Kommando ist robuster. Die Version wird per Variable
# eingesetzt, damit kein manuelles Backslash-Escaping nötig ist:
VER="X.Y.Z"
VER_ESC=$(printf '%s' "$VER" | sed 's/\./\\./g')
sed -n "/^## \\[$VER_ESC\\]/,/^## \\[/{/^## \\[$VER_ESC\\]/!{/^## \\[/!p}}" \
  CHANGELOG.md > /tmp/release-notes.md

# Prüfen, dass die Datei nicht leer ist UND eine sinnvolle Mindestlänge hat.
# Ein reines `test -s` fängt nur leere Dateien ab, nicht versehentlich
# abgeschnittene Fragmente. Die Schwelle von 5 Zeilen ist konservativ —
# selbst ein Release mit nur einem Eintrag hat mindestens "### Added" +
# Leerzeilen + Eintrag + Leerzeile.
LINES=$(wc -l < /tmp/release-notes.md)
echo "Release notes: ${LINES} lines"
cat /tmp/release-notes.md
if [ "$LINES" -lt 5 ]; then
  echo "ERROR: release notes too short (${LINES} lines) — check CHANGELOG.md extraction"
  exit 1
fi
```

Notes setzen und die veröffentlichten Assets gegen ihre eigene Prüfsumme prüfen:

```bash
gh release view vX.Y.Z >/dev/null || { echo "Release fehlt — siehe unten"; exit 1; }
gh release edit vX.Y.Z --notes-file /tmp/release-notes.md

# Geprüft wird, was veröffentlicht ist, nicht das build.yml-Artefakt:
CHK="$(mktemp -d)"
gh release download vX.Y.Z -D "${CHK}" \
  -p 'd-migrate-X.Y.Z.sha256' -p 'd-migrate-X.Y.Z.zip' -p 'd-migrate-X.Y.Z.tar' \
  -p 'THIRD-PARTY-NOTICES.md'
(cd "${CHK}" && sha256sum -c d-migrate-X.Y.Z.sha256)   # erwartet: jede Zeile OK
```

**Release fehlt** (Job `publish` von `release-homebrew.yml` ist rot): Den Job mit
`gh run rerun <run-id> --failed` neu starten, **nicht** von Hand `gh release create` mit
`./release-assets/*` anlegen. Einem so angelegten Release fehlt der Homebrew-Tarball, und
der Tap bliebe auf der alten Version. Ein erneuter Lauf baut neu. Existiert der Release
inzwischen, ersetzt er die Assets per `--clobber`. Das ist in Ordnung: Assets, `.sha256`,
Homebrew-Tarball und die `sha256` der Formula kommen dann wieder aus einem einzigen Bau.
Danach die Notes wie oben setzen.

### 4.6 Verifikation des Releases

- [ ] GitHub-Release ist sichtbar unter `https://github.com/pt9912/d-migrate/releases/tag/vX.Y.Z`
- [ ] GitHub-Release enthält ZIP, TAR und SHA256
- [ ] Launcher-Distribution startet mit `bin/d-migrate --help`
- [ ] Image existiert: `docker pull ghcr.io/pt9912/d-migrate:X.Y.Z`
- [ ] Image-Smoke-Test:
  ```bash
  docker run --rm ghcr.io/pt9912/d-migrate:X.Y.Z --help
  ```
- [ ] Natives Container-Image ([4.3.3](#433-natives-container-image)):
      `docker pull ghcr.io/pt9912/d-migrate:X.Y.Z-native` und
      `docker run --rm ghcr.io/pt9912/d-migrate:X.Y.Z-native --help`.
- [ ] Docker-Hub-Spiegel ([4.3.1](#431-docker-hub-spiegel)) trägt dieselbe Version:
      `docker pull pt9912/d-migrate:X.Y.Z` und `docker run --rm pt9912/d-migrate:X.Y.Z --help`.
      Schlägt der Pull fehl, wurde der Push still übersprungen (Secret) — Tag-Build-Log
      auf die Notice prüfen
- [ ] `verify-homebrew`-Job des Tag-Builds grün — er installiert aus dem publizierten
      Tap und smoked gegen die **Tag**-Version
- [ ] **`linux-x64`-Native-Asset ([4.3.2](#432-native-image-binaries)) hängt am Release** (Gate,
      Frage 6 = Hybrid) — **fehlt es, den Release NICHT finalisieren** (`attach-release`-Job ist rot).
      Windows ist best-effort, je mit `.sha256`:
  ```bash
  gh release view vX.Y.Z --json assets --jq '.assets[].name' | grep -E 'linux-x64|windows-x64'
  ```
      Fehlt `windows-x64`, ist nur dessen Matrix-Leg rot (`fail-fast` ist aus) — der
      Release bleibt gültig; Lauf von `native-image.yml` für den Tag prüfen
- [ ] Native-Binary der eigenen Plattform startet: heruntergeladen, `chmod +x`,
      `./d-migrate-X.Y.Z-<plattform> schema validate <schema.yaml>`
- [ ] **Runtime-Eigenschaften am publizierten Image** ([ADR 0041](../adr/0041-oci-image-aus-dockerfile-runtime-statt-jib.md)):
      non-root und `mod_spatialite` — für **beide** Image-Klassen. Bis `1.0.0-RC2` lief das
      JVM-Image als root und ohne SpatiaLite, weil publiziert wurde, was **nicht** geprüft war;
      dieser Schritt prüft deshalb das Artefakt, nicht das Dockerfile:
  ```bash
  for t in X.Y.Z X.Y.Z-native; do
    echo "--- ${t}"
    docker run --rm --entrypoint sh "ghcr.io/pt9912/d-migrate:${t}" -c \
      'id -u; ls /usr/lib/*/mod_spatialite* >/dev/null 2>&1 && echo spatialite-ok || echo SPATIALITE-FEHLT'
  done
  # erwartet je Image: 10001 und spatialite-ok — eine 0 bedeutet root
  ```
- [ ] CI ist auf `main` und auf dem Tag grün

### 4.7 Vorabversionen (Release Candidates / Prereleases)

Ein Release Candidate (z. B. `1.0.0-RC1` vor `1.0.0`) durchläuft denselben Ablauf
(4.1–4.5, 4.7), aber die Pipeline behandelt ihn **automatisch** als Prerelease.
Erkannt wird das an der SemVer-Regel „die Version enthält ein `-`" (Tag `vX.Y.Z-RCn`).

**Versionierung.** In [`build.gradle.kts`](../../build.gradle.kts) (`defaultProjectVersion`):
`X.Y.Z-RC-SNAPSHOT` → `X.Y.Z-RCn` für den Release-Commit (§4.2), Tag `vX.Y.Z-RCn`.
Post-Release (§5) zurück auf die nächste Vorab-Entwicklungsversion, z. B.
`X.Y.Z-RC(n+1)-SNAPSHOT`; erst der finale Stable-Cut bumpt auf `X.Y.Z`.

**Was die Pipeline für Prerelease-Tags abweichend tut** (automatisch, keine Handarbeit):

- **Kein `:latest`, in keiner Registry** — [`build.yml`](../../.github/workflows/build.yml) pusht
  nur das versionierte Tag; `:latest` bleibt auf GHCR **und** auf dem
  [Docker-Hub-Spiegel](#431-docker-hub-spiegel) auf dem letzten **Stable**.
- **GitHub-Release als `--prerelease`** markiert
  ([`release-homebrew.yml`](../../.github/workflows/release-homebrew.yml)) — erscheint nicht
  als „Latest release".
- **Kein Homebrew-Tap-Update** und **kein `verify-homebrew`** — Homebrew trackt nur Stable.

**Folge:** Der Homebrew-Punkt der Verifikation (4.6) **entfaellt** beim RC. Dort die
**versionierten** Image-Tags ziehen (nicht `:latest`) — GHCR und Docker Hub —, den Homebrew-Punkt
überspringen und prüfen, dass der GitHub-Release als Prerelease markiert ist. RC-Nutzer beziehen
die Vorabversion über das versionierte GHCR-Tag bzw. den GitHub-Prerelease.

---

## 5. Post-Release

Direkt nach dem erfolgreichen Release den nächsten
Entwicklungszyklus öffnen:

```bash
git checkout main
git pull --ff-only origin main
```

Danach:

| Datei                             | Änderung                                                                                                                             |
| --------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------ |
| [`build.gradle.kts`](../../build.gradle.kts)                | `version = "X.Y.Z"` → nächste Entwicklungsversion, z.B. `"X.(Y+1).0-SNAPSHOT"`                                                       |
| [`compare-matrix.env`](../../examples/mcp-e2e/expected/compare-matrix.env) | `EXPECT_VERSION` auf dieselbe SNAPSHOT-Version |
| [`CHANGELOG.md`](../../CHANGELOG.md)                    | Neuen leeren `## [Unreleased]`-Block einfügen                                                                                        |
| [`docs/planning/in-progress/roadmap.md`](../planning/in-progress/roadmap.md)                 | Falls bereits geplant: nächsten Milestone als „in Arbeit" markieren                                                                  |
| `docs/implementation-plan-<version>.md` | Optional: neuen Plan für nächste Minor-Version anlegen                                                                               |

```bash
git add build.gradle.kts CHANGELOG.md docs/planning/in-progress/roadmap.md \
  examples/mcp-e2e/expected/compare-matrix.env
git commit -m "Bump version to X.(Y+1).0-SNAPSHOT for next development cycle"
git push origin main
```

---

## 6. Rollback-Szenarien

### 6.1 Tag falsch gesetzt (nur lokal, noch nicht gepusht)

```bash
git tag -d vX.Y.Z
```

### 6.2 Tag bereits gepusht, Release noch nicht veröffentlicht

```bash
git push --delete origin vX.Y.Z
git tag -d vX.Y.Z
# Korrigieren, neu taggen, neu pushen
```

Achtung: Der CI-Workflow hat ggf. bereits ein Image gepusht — siehe 6.4.

### 6.3 GitHub-Release zurückziehen

```bash
gh release delete vX.Y.Z --yes
# danach 6.2 ausführen, falls auch der Tag weg soll
```

### 6.4 Image überschreiben oder löschen (GHCR **und** Docker Hub)

Ein fehlerhaftes Image liegt in **zwei** Registries — beide müssen bereinigt
werden. Ein erneuter Tag-Push erledigt beide auf einmal, weil derselbe Job
([`build.yml`](../../.github/workflows/build.yml)) in beide pusht:

```bash
# Alternative 1: Tag neu pushen — die CI baut und überschreibt in BEIDEN Registries
git push --delete origin vX.Y.Z
git push origin vX.Y.Z   # frischer Tag-Push triggert den Workflow
```

Alternative 2 — manuell löschen, dann **je Registry einzeln**:

- **GHCR**: Web-UI → Packages → `d-migrate` → Versions → Delete
- **Docker Hub**: Web-UI → [`pt9912/d-migrate`](https://hub.docker.com/r/pt9912/d-migrate)
  → Tags → Delete

`:latest` wird beim nächsten Tag-Push in beiden Registries automatisch
überschrieben — falls der korrupte Tag der jüngste war, sollte schnell ein
Hotfix-Tag folgen. Achtung: Ist der Docker-Hub-Push wegen eines fehlenden
Secrets übersprungen worden ([4.3.1](#431-docker-hub-spiegel)), liegt das
korrupte Image dort gar nicht — dann ist nur GHCR zu bereinigen.

### 6.5 Build nach Release fehlschlägt (rote CI auf `main`)

1. **Nicht** den Tag verschieben — das verändert die Identität des Releases
2. Hotfix-Branch von `main` aus erstellen, Fix mergen
3. Neuen Patch-Release `X.Y.(Z+1)` erstellen (Schritte 4.1 – 4.5 wiederholen)
4. Im GitHub-Release-Body von `vX.Y.Z` einen Hinweis auf den Hotfix ergänzen
5. Prüfen, ob `homebrew-releaser` bereits die fehlerhafte Version in den
   Tap `pt9912/homebrew-d-migrate` gepusht hat — falls ja, wird der
   Hotfix-Release die Formula automatisch überschreiben; bis dahin ggf.
   manuell im Tap revertieren

### 6.6 `verify-homebrew`-Job eines Tags bleibt rot

Ein `verify-homebrew`-Job, der auf einem bereits gepushten Tag scheitert,
lässt sich **nicht** durch einen Workflow-Fix auf `main`
retroaktiv grün machen: Ein Re-Run nutzt den Workflow-Stand **des
Tag-Commits**, nicht den aktuellen. Da der Tag nicht verschoben werden darf
(§6.5 Punkt 1), gilt:

- War der **`publish`-Job grün** (GitHub-Release + Tap-Push erfolgreich), ist
  die Distribution live; ein rein am `verify-homebrew`-Smoke gescheiterter Lauf
  ist **kosmetisch** — der Workflow-Fix greift ab dem nächsten Tag.
- Zur *manuellen* Bestätigung, dass die publizierte Version wirklich
  installierbar ist, lokal aus dem **publizierten** Tap installieren:
  `brew tap pt9912/d-migrate`, `brew trust pt9912/d-migrate`,
  `brew install d-migrate`, dann `d-migrate --version` gegen die Tag-Version
  halten — derselbe Weg, den der Job selbst geht.

---

## 7. Release-Checkliste

Für jeden Release abhaken:

**Vorbereitung**
- [ ] `main` auf Remote-Stand
- [ ] Working-Tree sauber
- [ ] Alle Milestone-PRs gemerged
- [ ] `docker build --target runtime -t d-migrate:pre-release .` grün (alle Tests + Smoke-Image; **nicht** `make docker-build`, s. §3.1)
- [ ] lokaler Asset-Preflight für `assembleReleaseAssets` grün
- [ ] `adapters/driving/cli/build/release` enthält ZIP, TAR und SHA256 <!-- d-check:ignore (Build-Ausgabe, entsteht zur Build-Zeit; ADR 0011) -->
- [ ] `smokeReleaseZip` ist im lokalen Preflight grün (alle fünf Dialekte, s. 3.2)
- [ ] Smoke-Tests gegen Fixture-Schemas grün (generate, compare file/file)
- [ ] DB-basierte Smoke-Tests grün (reverse, compare file/db + db/db, transfer)
- [ ] `make image-scan-local` grün für beide Runtime-Images (s. 3.7)
- [ ] CHANGELOG `[Unreleased]` reviewed
- [ ] [`docs/user/guide.md`](guide.md), [`spec/cli-spec.md`](../../spec/cli-spec.md), [`spec/architecture.md`](../../spec/architecture.md) und [`docs/user/releasing.md`](releasing.md) auf aktuellem Funktionsstand
- [ ] `koverVerify`, `assembleReleaseAssets` und `release-assets` sind im Workflow korrekt verdrahtet
- [ ] `verify-homebrew` (in [`release-homebrew.yml`](../../.github/workflows/release-homebrew.yml)) ist unverändert verdrahtet
- [ ] `VersionInfo.PRODUCT_VERSION` liefert die neue Version (kein
      `getVersion()`-Hardcode mehr; das `processResources`-Filtering
      in [`hexagon/core/build.gradle.kts`](../../hexagon/core/build.gradle.kts)
      ist intakt)

**Version-Bump auf `main`**
- [ ] [`build.gradle.kts`](../../build.gradle.kts) Version
- [ ] [`CHANGELOG.md`](../../CHANGELOG.md) Sektion + Datum
- [ ] [`README.md`](../../README.md) **und** [`README.de.md`](../../README.de.md) Current-Status-Block
- [ ] [`version.md`](../../version.md) Aktuell-Zeile, Docker-Tag, Verlaufs-Zeile und Anker
- [ ] `EXPECT_VERSION` in [`compare-matrix.env`](../../examples/mcp-e2e/expected/compare-matrix.env)
- [ ] `make docs-check` grün (meldet übersehene Versions-Pins als `version-stale`)
- [ ] [`docs/user/guide.md`](guide.md), [`spec/cli-spec.md`](../../spec/cli-spec.md), [`spec/architecture.md`](../../spec/architecture.md), [`docs/user/releasing.md`](releasing.md) falls nötig angepasst
- [ ] [`docs/planning/in-progress/roadmap.md`](../planning/in-progress/roadmap.md) Milestone-Status + Footer
- [ ] Commit `Release X.Y.Z` gepusht
- [ ] CI auf `main` grün

**Tag**
- [ ] Tag `vX.Y.Z` auf den Release-Commit gesetzt und gepusht
- [ ] CI für Tag grün
- [ ] Workflow-Artefakt `release-assets` des grünen Tag-Builds verfügbar
- [ ] Image auf `ghcr.io/pt9912/d-migrate:X.Y.Z` und `:latest` verfügbar
- [ ] Image auf dem Docker-Hub-Spiegel `pt9912/d-migrate:X.Y.Z` verfügbar (`:latest` nur bei Stable)
- [ ] Natives Container-Image `ghcr.io/pt9912/d-migrate:X.Y.Z-native` verfügbar (`:native` nur bei Stable), Docker-Hub-Spiegel dito
- [ ] [`native-image.yml`](../../.github/workflows/native-image.yml) für den Tag: **Linux-Leg + `attach-release` grün** (Gate, Frage 6 = Hybrid); Windows best-effort (rotes Leg = kein Asset, Release bleibt gültig)

**Veröffentlichung**
- [ ] Release von `release-homebrew.yml` angelegt (`gh release view vX.Y.Z`); fehlt er, Job `publish` neu starten, nicht von Hand anlegen ([4.5](#45-github-release-erstellen))
- [ ] Notes per `gh release edit --notes-file` aus dem CHANGELOG gesetzt; **kein** `upload --clobber`
- [ ] Release enthält ZIP, TAR, SHA256 und den Homebrew-Tarball; `sha256sum -c` gegen die veröffentlichten Dateien ok
- [ ] Release enthält das `linux-x64`-Native-Binary mit `.sha256` (**Pflicht/Gate**); `windows-x64.exe` best-effort (mit `.sha256`, sofern sein Leg grün war). Kein `macos-arm64` — [ADR 0044](../adr/0044-kein-macos-native-binary.md)
- [ ] Native-Binary der eigenen Plattform lokal gesmoked (`schema validate`)
- [ ] Image-Smoke-Test gegen `ghcr.io/pt9912/d-migrate:X.Y.Z` ok
- [ ] Image-Smoke-Test gegen `pt9912/d-migrate:X.Y.Z` (Docker Hub) ok
- [ ] Natives Image-Smoke-Test gegen `ghcr.io/pt9912/d-migrate:X.Y.Z-native` ok (`--help`, `schema validate --source`)
- [ ] **Runtime-Eigenschaften am PUBLIZIERTEN Image geprüft** ([4.6](#46-verifikation-des-releases)) — non-root und `mod_spatialite`, für JVM- **und** natives Image
- [ ] `verify-homebrew`-Job des Tag-Builds grün (macOS-Install aus dem Tap)

**Post-Release**
- [ ] [`build.gradle.kts`](../../build.gradle.kts) zurück auf nächste SNAPSHOT-Version (z.B. `X.(Y+1).0-SNAPSHOT`); `EXPECT_VERSION` in [`compare-matrix.env`](../../examples/mcp-e2e/expected/compare-matrix.env) mitziehen
- [ ] Neuer leerer `[Unreleased]`-Block in CHANGELOG
- [ ] Formula-Änderung als Repo-Stand nachgezogen, falls sie erst nach Publish finalisiert wurde
- [ ] Commit `Bump version to X.(Y+1).0-SNAPSHOT for next development cycle` gepusht

---

## 8. Referenzen

- [`CHANGELOG.md`](../../CHANGELOG.md) — Keep-a-Changelog Format
- [`docs/planning/in-progress/roadmap.md`](../planning/in-progress/roadmap.md) — Milestone-Übersicht
- [`.github/workflows/build.yml`](../../.github/workflows/build.yml) — Build/Test/Coverage/Release-Assets-CI
- [`.github/workflows/release-homebrew.yml`](../../.github/workflows/release-homebrew.yml) — GitHub-Release + Homebrew-Tap-Publikation + macOS-Verify
- [Keep a Changelog](https://keepachangelog.com/en/1.1.0/)
- [Semantic Versioning 2.0](https://semver.org/spec/v2.0.0.html)
