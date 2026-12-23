# d-migrate

**Datenbankunabhängiges Werkzeug für Schema-Migration und Datenmanagement.**

**Deutsch** | [English](README.md)

![Build](https://github.com/pt9912/d-migrate/actions/workflows/build.yml/badge.svg)
![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4.10-purple.svg)

📖 **Dokumentation**: [Anwenderhandbuch](docs/user/anwenderhandbuch.md)
(aufgabenorientiertes Nutzerhandbuch) · [Administrationshandbuch](docs/user/administrationshandbuch.md)
(Betrieb/Deployment) · [CLI-Spezifikation](spec/cli-spec.md) ·
[MCP-Server-Spezifikation](spec/mcp-server.md) — vollständiger Index:
[docs/user/README.md](docs/user/README.md). Vollständige Liste unter
["Dokumentation"](#dokumentation) weiter unten.

d-migrate ist ein datenbankunabhängiges Werkzeug für Schema-Migration
und Datenmanagement — bedienbar als CLI **und** als MCP-Server
(`mcp serve --transport stdio|http`, MCP 2025-11-25). Du definierst
dein Schema einmalig in einem neutralen YAML-Format und kannst es
gegen PostgreSQL, MySQL, SQLite, SQL Server und Oracle validieren,
vergleichen, als DDL generieren und als Live-Diff-Migration
ausführen. Darüber hinaus unterstützt d-migrate Reverse-Engineering
bestehender Datenbanken, streaming-basierten
Daten-Export/-Import/-Transfer zwischen Datenbanken und den Export in
bestehende Migrations-Toolchains (Flyway, Liquibase, Django, Knex).

## Für wen ist es?

d-migrate adressiert Datenbankadministratoren, Plattform-Engineers,
Datenteams und Integratoren, die:

- ein **dialekt-agnostisches** Schema-Artefakt brauchen
  (PostgreSQL / MySQL / SQLite / SQL Server / Oracle aus derselben
  YAML-Quelle)
- **reproduzierbare, signierte Migrationspläne** mit expliziten
  Rollback-Verträgen, Drift-Checks und Per-Statement-Metadaten
  wollen
- Schema- und Datenoperationen gegen bestehende Datenbanken
  ausführen — Reverse-Engineering, Vergleich, Transfer und
  inkrementeller Export — **ohne sich an ein einziges
  Hersteller-Toolchain zu binden**
- einen **KI-Agenten-aufrufbaren MCP-Server** für read-only
  Schema-Discovery (validate / compare / generate / reverse) plus
  policy-gated Job-Worker für Datenimport / -transfer / -profiling
  brauchen

Es ist (noch) keine ETL-Plattform, keine Streaming-CDC-Pipeline und
kein Ersatz für handgetunte dialekt-spezifische Migrationen — aber
es deckt die Schema- und Daten-Arbeit ab, die über diese Stacks
hinweg gemeinsam ist.

## Was kann ich heute laufen lassen?

d-migrate ist ein produktiv nutzbares Werkzeug in Version
**1.18.1** (stabil, [veröffentlicht 2026-12-23](https://github.com/pt9912/d-migrate/releases/tag/v1.18.1)).

Die aktuellen Fähigkeiten:

- **Schema-Modell**: neutrales YAML-Schema mit 19 Typen +
  Spatial-Geometry; Validator mit 35+ Fehlercodes.
- **Schema-Operationen**: `validate`, `generate`, `compare`,
  `reverse`, `migrate`, `rollback` für jeden Dialekt aus
  [Unterstützte Datenbanken](#unterstützte-datenbanken) — file/file,
  file/db, db/db.
- **Diff-Migrationen**: Tabellen, Spalten, Indizes, Constraints
  inkl. CHECK/EXCLUDE mit Live-Data-Preflight, Foreign Keys,
  Sequenzen, Views, Materialized Views (PG), Trigger,
  Functions/Procedures; signiertes `migration-plan.v1`-Artefakt
  via `--plan-artefact`.
- **Renames** für Tabellen, Spalten, Views, Trigger, Functions,
  Procedures, Sequenzen — natives `RENAME`-DDL oder
  Drop+Create-Fallback je nach Dialekt; CLI-Shortcuts
  (`--rename-table`, `--rename-column`) oder File-Overlay
  (`--migration-overlay`).
- **Sequenz-Pipeline**: MySQL-Helper-Table-Emulation
  (`dmg_sequences`) mit Live-Drift-Check; opt-in
  `preserveCurrentValue` auf allen fünf Dialekten — Probe + Restore in
  einem Fenster unter einem Per-Dialekt-Lock (`pg_advisory_xact_lock` /
  `SELECT FOR UPDATE` / `BEGIN IMMEDIATE` / `sp_getapplock` /
  `DBMS_LOCK`). Auf Oracle ist dieses Fenster serialisiert statt atomar
  und sagt das auch (`W159`); SQLite-Sequence-Emulation via
  `--sqlite-named-sequences helper_table`.
- **Spatial-DDL auf allen fünf Dialekten**: PostGIS unter PostgreSQL,
  native räumliche Typen unter MySQL, SQL Server und Oracle, SpatiaLite
  unter SQLite (`--spatial-profile`); View-Query-Transformation über
  Dialekte hinweg.
- **Daten-Operationen**: streaming `data export` / `import` /
  `transfer` (JSON / YAML / CSV / Parquet) mit benannten
  Verbindungen, UPSERT, Truncate, Trigger-Handling, Reseeding,
  inkrementellem Export (`--since-column` / `--since`);
  `data profile` für Datenstatistiken.
- **Parquet & Object-Storage**: `data export` / `import
  --format parquet` für Bundle- (Multi-Table + `manifest.yaml`) und
  Single-File-Layout (Footer-KV) mit Checkpoint/Resume und
  `--table-order`; S3-kompatibler `ArtifactStore`
  (`artifacts.store: s3`, AWS SDK v2) für Server-Mode-Artefakte.
- **Integrationen**: `d-migrate export flyway|liquibase|django|knex`.
- **MCP-Server** (`mcp serve --transport stdio|http`, MCP
  2025-11-25): read-only Tool-Oberfläche (`schema_validate`,
  `schema_compare`, `schema_generate`, `schema_reverse_start`)
  plus policy-gated Job-Worker (`data_import_start`,
  `data_transfer_start`, `data_profile_start`,
  `procedure_transform_*`, `testdata_*`) mit Idempotency und
  JDBC-Backed-State; Auth via JWT-JWKS / RFC-7662-Introspection /
  stdio-Token-Registry.
- **CLI-UX**: i18n EN/DE mit ICU4J, explizite
  Zeitzonen-/Temporal-Policy, CSV-/BOM-Encoding-Vertrag,
  phasenbezogene DDL via `--split pre-post`.
- **OCI-Image** auf `ghcr.io/pt9912/d-migrate:<version>` und
  `:latest`, gespiegelt nach Docker Hub als `pt9912/d-migrate`. Zu
  jedem Release erscheint zusätzlich eine `<version>-native`-Variante
  aus dem GraalVM-Binary — ohne JVM, startet in Millisekunden.

Der einfachste Weg, das Tool auszuprobieren, ist das veröffentlichte
OCI-Image:

```bash
docker run --rm -v $(pwd):/work ghcr.io/pt9912/d-migrate:latest \
  schema validate --source /work/schema.yaml
```

Siehe [Schnellstart](#schnellstart) weiter unten für mehr konkrete
Rezepte.

## Was macht es vertrauenswürdig?

- **≥ 90 % Line-Coverage pro Modul**, durchgesetzt von Kover
  (`minBound(90)` in der `build.gradle.kts` jedes Moduls). Der
  CI-Build bricht ab, wenn ein Modul darunter fällt.
- **Doc-Check-Gate**: Markdown-Link-Ziele in [`docs/`](docs/),
  [`spec/`](spec/) und Root-Markdown-Dateien (einschließlich beider
  READMEs und [`CHANGELOG.md`](CHANGELOG.md)) werden in jedem CI-Lauf
  gegen das Dateisystem geprüft via
  [d-check](https://github.com/pt9912/d-check) (digest-gepinntes
  Container-Image, Konfiguration in [`.d-check.yml`](.d-check.yml));
  kaputte interne Links und Anker brechen den Build.
- **Static-Analysis-Gate**: Detekt plus ein
  SOLID-Suppression-Gate
  ([`scripts/solid-suppression-gate.sh`](scripts/solid-suppression-gate.sh))
  — `@Suppress("LargeClass")` und Verwandte werden in einem
  Ledger geführt und erfordern strukturelle Fixes, keine
  Inline-Waivers.
- **Cross-Dialekt-Testmatrix**:
  [`test/cross-dialect-matrix`](test/cross-dialect-matrix) sweept
  jede Workstream × Dialekt × Test-Kind-Zelle, mit einer
  Carve-Out-Registry (`carve-outs.yaml`), die für jede
  nicht-gepinnte Zelle Reason + Plan-Doc-Referenz fordert; stille
  Carve-Outs werden beim Laden abgelehnt.
- **Live-DB-Integrationstests** gegen Testcontainers PostgreSQL,
  MySQL, SQL Server, Oracle und file-backed SQLite — jede Diff-,
  Rename-, Sequence- und Atomic-Preserve-Pipeline läuft gegen echte
  Engines via
  [`scripts/test-integration-docker.sh`](scripts/test-integration-docker.sh).
- **Reproduzierbare Builds**: `--deterministic` plus
  `SOURCE_DATE_EPOCH` erzeugen byte-identische DDL über
  Timestamps und OS-Umgebungen hinweg.
- **Signierte Migrationspläne**: `--plan-artefact` schreibt ein
  kanonisches, signiertes `migration-plan.v1`-JSON mit stabilen
  Fingerprints, Statement-IDs und Rollback-Metadaten; manipulierte
  Artefakte werden vom `MigrationPlanArtifactValidator` abgelehnt.
- **Hexagonale Architektur**: pure-Domain
  [`hexagon:core`](hexagon/core/) plus
  `hexagon:ports-{common,read,write,execute}` mit Driving-Adaptern
  (CLI, MCP) und Driven-Adaptern (Treiber, Formate, Persistenz),
  isoliert durch explizite Interfaces. Architekturentscheidungen
  leben als ADRs in [`docs/adr/`](docs/adr/).
- **CI spiegelt local**: jedes Gate, das `make ci` lokal ausführt,
  läuft bei jedem Push auch in GitHub Actions
  ([`.github/workflows/build.yml`](.github/workflows/build.yml)).

## Status

Die vollständige Release-History steht in
[`CHANGELOG.md`](CHANGELOG.md).

- **Aktuelles Stable** · **1.18.1** (2026-12-23) — das, was `:latest`, Homebrew und
  ein `docker pull` ohne Tag liefern. Die Container-Images enthalten die
  verfügbaren Ubuntu-Sicherheitsupdates (Issue #95).
  1.18.0 (2026-12-09) — PostgreSQL-Migrationen übernehmen Text
  werttreu als JSON-Strings (#94) und sichern lange Werte exakt je Mandant ab (#93).
  1.17.0 (2026-12-08) — Die Schema-Befehle melden
  unbekannte Schlüssel und unterstützen `--strict`. PostgreSQL-Migrationen erhalten
  Referenzaktionen, und Oracle-Generate meldet nicht darstellbare CHECK-Vergleiche
  auf LOB-Spalten.
  1.16.1 (2026-11-27) — **Natives Image: Die
  MCP-Pagination funktioniert (Issue #88).** Der Server lehnte die Cursor ab, die
  er selbst ausgegeben hatte: Listen endeten nach der ersten Seite,
  `resources/list` fiel bei mehr als 50 Ressourcen aus, und große Artefakte waren
  nach dem ersten Chunk nicht weiter lesbar. Das JVM-Image war nicht betroffen.
  1.16.0 (2026-11-27) — **MCP: `diff_list` und
  `profile_list` nennen die Job-Ergebnisse, und `job_input`-Uploads lassen sich
  importieren (Issue #87).** Beide Listen blieben leer, und das Eingabeschema von
  `artifact_upload_init` wies die Felder eines Daten-Uploads ab. **Mit
  `server.state` vor dem Update prüfen:** Die Migration
  `V3__diff_profile_indexes.sql` legt zwei Tabellen an; ohne
  `server.state.migrations.auto` muss sie vorher laufen, sonst endet der Server
  mit Exit 2.
  1.15.1 (2026-11-27) — **MCP mit `server.state`: Ein
  hochgeladenes Schema ist wieder auffindbar (Issue #85).** Die
  Upload-Finalisierung schrieb weiter in die In-Memory-Stores, die `server.state`
  ersetzt; der gelieferte `schemaRef` führte ins Leere (seit 1.2.0; solche Schemas
  neu hochladen). `job_list` setzt das Artefakt-Präfix nicht mehr doppelt in
  `artifactUris` (Issue #86).
  1.15.0 (2026-11-27) — **`mcp serve` mit
  `server.state` verlangt einen persistenten Byte-Store – vor dem Update prüfen.**
  Die Datensätze überlebten Neustarts in der Datenbank, die Artefakt-Bytes lagen
  ohne `--mcp-state-dir` aber in einem temporären Verzeichnis, das beim Stoppen
  gelöscht wird. Der Server endet jetzt mit Exit 2, wenn weder `artifacts.store:
  s3` gesetzt ist noch `--mcp-state-dir` (oder `DMIGRATE_MCP_STATE_DIR`) ein
  bestehendes Verzeichnis nennt; im Container ein Volume einhängen, beschreibbar
  für uid 10001.
  1.14.1 (2026-11-27) — **Das native Image fährt
  `mcp serve` mit `server.state` (Issue #84):** Die mitgelieferten Migrationen
  werden gefunden und die Datensatzklassen sind registriert; auch
  `connections/list` antwortet nativ. Außerdem meldet der MCP-Handshake die
  Produktversion statt `0.0.0`, die Ursache eines `INTERNAL_AGENT_ERROR` steht mit
  maskierten Zugangsdaten auf ERROR im Serverlog, und das native Binary muss die
  MCP-End-to-End-Matrizen bestehen, bevor es ausgeliefert wird.
  1.14.0 (2026-11-25) — **Eine Inline-Enum kann ihren
  Wertevorrat-`CHECK` benennen: `values_constraint` (ADR 0069).** `state: { type:
  enum, values: [ACTIVE, DISABLED], values_constraint: ck_state }` ersetzt den
  rohen `CHECK … IN (…)`, den Konsumenten für einen festen Namen schrieben.
  PostgreSQL, SQLite, SQL Server und Oracle legen den `CHECK` unter diesem Namen
  an; MySQL rendert ein natives `ENUM` und meldet `W165`. Eine geänderte Liste oder
  ein geänderter Name löst den alten `CHECK` unter seinem Namen und legt den neuen
  an, für eine benannte Enum auch Datei gegen Datei (Issue #81). Außerdem: Oracle
  und SQL Server lösen den alten Wertevorrat-`CHECK` unter dem Namen, den die
  Seite wirklich führt, `spec/schema.json` kennt `unique_constraint`, der
  Release-Preflight startet die ZIP gegen alle fünf Dialekte, und **das Fat-JAR
  wird nicht mehr ausgeliefert** (es lief nur mit PostgreSQL; bitte die ZIP oder
  TAR nehmen).
  1.13.0 (2026-11-24) — **`schema compare` und
  `schema migrate` sind sich bei Wertelisten-`CHECK`s einig.** Ein `CHECK`, der
  dieselben Werte in anderer Schreibweise aufzählt (`IN`, PostgreSQLs `= ANY
  (ARRAY[…])`, auch mit `::text[]` an einer `varchar`-Spalte, die `OR`-Kette von SQL
  Server), ist keine Änderung mehr (ADR 0067, ADR 0068). Vorher plante `schema
  migrate` an einer `varchar`-Spalte bei jedem Lauf `DROP`/`ADD`. Eine geänderte
  Werteliste einer Inline-Enum endet unter PostgreSQL Datei gegen Datei mit Exit 8,
  statt den alten `CHECK` stehen zu lassen (Issue #81). Eine verlustfreie
  `decimal`-Erweiterung braucht kein `USING`-Overlay mehr (Issue #79). Ein
  ungequoteter YAML-Wert, den YAML als etwas anderes liest (`[OFF, ON]` → `false,
  true`), bricht mit Pfad und Abhilfe ab, statt sich still zu ändern. Das native
  Image verpackt
  das veröffentlichte Binary, statt zweimal zu kompilieren. **Der
  Fingerabdruck-Tag steigt auf `schema-fingerprint-v25`:** Plan- und
  Rücknahme-Artefakte aus früheren Versionen sind neu zu erzeugen.
  1.12.2 (2026-11-23) — **PostgreSQL: gleichnamige
  `CHECK`s verschiedener Tabellen werden nicht mehr vertauscht (Issue #77).** Der
  Reader gab jeder Tabelle die Ausdrücke aller `CHECK`s dieses Namens, so dass
  `schema compare` den Ausdruck einer anderen Tabelle meldete und `schema migrate
  --target db:` bei jedem Lauf `DROP`/`ADD CONSTRAINT` plante (Exit 0, keine
  Diagnose). Außerdem: `schema migrate` schreibt die Werkzeugversion in seine
  Rücknahme- und Plan-Artefakte statt `d-migrate (dev)` (Issue #78), und die im
  Parquet-Pfad geshadeten Kopien von Jackson und Guava sind auf behobene Versionen
  gehoben (parquet-java 1.18.2, hadoop-shaded-guava 1.6.0).
  1.12.1 (2026-11-23) — **Ein benannter
  Wertelisten-`CHECK` an einer Textspalte geht in `schema migrate` nicht mehr
  verloren (Issue #76).** Führte das Schema die erlaubten Werte einer Spalte als
  eigenen `CHECK` (`a_state IN (…)`) statt als `enum`, wurde eine geänderte Liste
  als Spaltenänderung ohne Werte geplant: Exit 0, keine Diagnose, und PostgreSQL
  sowie Oracle lösten den `CHECK`, ohne den neuen anzulegen, während MySQL und
  SQL Server den alten stehen ließen. Der `CHECK` ist dort jetzt ein gewöhnlicher
  Constraint, in allen Dialekten unter seinem Namen gelöst und angelegt, mit
  passendem Rollback. Außerdem: die MySQL-Diagnose
  `MYSQL_CHECK_ENFORCEMENT_UNKNOWN` nennt `--target-version` statt eines
  Schalters, den es nicht gibt, und Abhängigkeits-Updates.
  1.12.0 (2026-10-27) — **Eine PostgreSQL-Domain-Spalte
  ist nicht mehr bei jedem `schema migrate` eine Änderung (Issue #68).** Eine
  Spalte vom Domain-Typ plante ein `AlterColumnType` und endete mit Exit 8
  (`PG_USING_OVERLAY_MISSING`), und `schema reverse` verlor die Domain an der
  Spalte. `schema reverse` schreibt jetzt `type: enum` mit `ref_type: <Domain>`
  (neues `reverse`-Format; eine ältere Datei mit dem Basistyp bleibt bei Exit 0),
  und `schema migrate` plant für die unveränderte Spalte nichts. `schema validate`
  prüft `default` und Fremdschlüssel einer Domain-Spalte gegen den Basistyp,
  `data seed` erzeugt Werte des Basistyps unter dem `CHECK` der Domain, und
  `data import --schema` sowie `data transfer` behandeln die Spalte als Basistyp.
  Der Fingerabdruck-Tag bleibt `schema-fingerprint-v24`. Außerdem auf SQLite: ein
  Tabellenneubau behält das `WITHOUT ROWID` der Datenbank (`W164` bei abweichender
  Datei), und ein Neubau neben einem `FULLTEXT`-Index derselben Tabelle läuft mit
  `--execute` statt mit Exit 8. Abhängigkeits-Updates, darunter `icu4j` 79.1
  (Unicode-Normalisierung des Fingerabdrucks; Tests grün).
  1.11.1 (2026-10-26) — **Zwei Folge-Fixes zu 1.11.0.**
  Auf SQLite behalten ein Tabellenneubau und `schema generate` `WITHOUT ROWID`
  (der Neubau ließ es fallen, und `schema generate` schrieb es nie). Auf
  PostgreSQL lässt eine Tabelle mit zwei Wertelisten-`CHECK`s an einer Spalte
  `schema migrate --execute` nicht mehr mit Exit 5 scheitern; mit
  `--generate-rollback` endet der Lauf mit Exit 8, weil der Name des neuen
  `CHECK`s nicht sicher ist.
  1.11.0 (2026-10-26) — **Weitere Objekte, die Datei und
  Datenbank gleich führen, gelten nicht mehr als geändert, und eine
  PostgreSQL-Domain trägt mehr von ihrer Definition.** Auf SQLite planen ein
  Ausdrucks-Index (`lower(a)`) und eine Domain-Spalte über `integer`, `boolean`,
  `decimal`, … nicht mehr bei jedem Lauf eine Änderung, und ein Tabellenneubau
  übernimmt die Index-Operationen seiner Tabelle, sodass `unique: true` gegen
  einen `CREATE UNIQUE INDEX` mit Exit 0 läuft. Auf PostgreSQL liest der Reader
  alle `CHECK`s einer Domain, Länge und Array ihres Basistyps sowie `DEFAULT`,
  `NOT NULL` und Kollation (neu `default`, `not_null` und `collation` an einer
  Domain); eine Änderung daran endet mit Exit 8, weil es kein `ALTER DOMAIN`
  gibt. `schema rollback` nach einer geänderten Werteliste einer Inline-Enum
  stellt den `CHECK` wieder her oder endet mit Exit 8 (Datei gegen Datei: Exit 8
  statt eines fehlerhaften Rollback-Skripts). Auf MySQL weist `schema generate`
  einen Domain-Basistyp ohne Gegenstück als E053 aus, statt ihn roh zu
  schreiben. Rollback-Artefakte einer früheren Version sind neu zu erzeugen
  (ADR 0064–0066).
  1.10.0 (2026-10-25) — **`schema migrate` meldet
  keine Objekte mehr als geändert, die Datei und Datenbank gleich führen.** Auf
  SQLite bleibt ein eindeutiger Index ein Index (er erscheint nicht mehr als
  Constraint, der gelöscht und neu angelegt wird), ein Zahlen- oder
  `boolean`-Default ist keine Änderung, wenn nur die Darstellung abweicht, und
  ein Tabellenneubau blockiert nicht mehr an einer Spalte, die SQLite gröber
  ablegt als die Datei (`text(n)`, `uuid`, `boolean`, `decimal`, …). Auf
  PostgreSQL plant eine Domain, die Datei und Datenbank gleich führen, kein
  `AlterCustomType` mehr: der Reader gibt ihren `CHECK` in der Schreibweise eines
  Autors zurück, der Basistyp zählt in Neutralform, und `schema reverse` schreibt
  keine `precision`/`scale` mehr an eine `integer`-Domain. `data seed` hält eine
  Spalte eindeutig, die nur über einen einspaltigen Constraint oder Index
  eindeutig ist, und der SQLite-Reader meldet einen nicht auflösbaren Index
  (`R206`). Rollback-Artefakte einer früheren Version sind neu zu erzeugen
  (ADR 0061–0063). 1.9.1 (2026-10-25) behob **zwei Blocker von `schema migrate`
  aus Konsumentenläufen.** Auf SQLite scheitert ein
  Tabellen-Neubau nicht mehr, wenn eine Sicht an der Tabelle hängt: der Neubau
  löscht und legt jede Sicht neu an, deren Text die Tabelle nennt (auch über
  andere Sichten), mit oder ohne deklarierte `dependencies`; eine Sicht, deren
  `AS` ein Zeilenumbruch folgt, gilt nicht mehr bei jedem Lauf als geändert
  (Issue #50). Auf PostgreSQL plant ein benannter Typ (`custom_types`), den
  Datei und Datenbank gleich führen, kein `AlterCustomType` mehr und endet
  bei einer rein additiven Änderung nicht mehr mit Exit 8 (Issue #51). Eine
  echte Änderung eines benannten Typs blockiert auf PostgreSQL weiter. 1.9.0
  (2026-10-24) machte **SQLite für benannte Typen verständlich.** `schema migrate` gegen eine echte SQLite-Datenbank bleibt
  nicht mehr an `custom_types` hängen: eine Enum mit `ref_type` ist eine
  `TEXT`-Spalte mit CHECK, eine geänderte Werteliste wird erkannt und die
  Tabelle neu aufgebaut (die Zeilen bleiben; ein entfernter Wert, den Zeilen
  noch tragen, wird vor dem Apply gemeldet). Eine Domain behält in `schema
  generate` und `schema migrate` Basistyp und CHECK, und `schema rollback
  --execute` bricht bei einem Schema mit `custom_types` nicht mehr mit Exit 8
  ab. Der Fingerabdruck steht auf `schema-fingerprint-v18`; ein
  Rollback-Artefakt einer früheren Version ist neu zu erzeugen. 1.8.1
  (2026-10-24) behob `schema rollback` bei Schemata mit rohem SQL-Text: nach
  `schema migrate --execute --generate-rollback` endete der Rollback mit
  Exit 8 (`TARGET_STATE_MISMATCH`), sobald das Schema einen CHECK-Ausdruck
  oder ein Index-Prädikat trug, obwohl niemand die Datenbank angefasst hatte.
  Die Linie darunter ist unverändert: **Reader und `schema compare`
  sagen jetzt, was sie verlieren.** Der Reverse benennt Verluste,
  die er bisher verschwieg (PostGIS-`geography`, Array- und
  `mode: always`-Verlust, Identity-Modi, verlorene SRIDs); eine berechnete
  SQL-Server-Spalte behält ihren deklarierten Typ; `schema_compare`-Funde
  nennen ihr Vorher und Nachher und folgen in CLI und MCP einer Semantik;
  die MCP-Lese-Jobs legen den Reverse-Report ab. Der Fingerabdruck steht auf
  `schema-fingerprint-v17`, und das Image liefert kein `jackson-databind`
  unterhalb des Fixes für CVE-2026-68497 mehr aus. Der SDKMAN-Kanal
  entfällt. 1.7.1 (2026-09-16) schloss die Befunde eines Konsumenten gegen
  1.7.0: Oracle zählt jetzt die Objekte, die es
  wegwirft — ein UNIQUE oder PRIMARY KEY auf einer LOB-Spalte (`E057`, die
  Lücke, die SQL Server in 1.5.1 geschlossen hat) und seine Index-Verluste
  (`W152`, `E052`) —, und der Ausgang folgt: ein Lauf, der still eine
  Constraint verlor, meldet keinen Erfolg mehr. Ein `schemaRef` braucht kein
  `format` mehr, der Reader erkennt die Kodierung des Artefakts. `schema
  compare` nennt eine Sicht nicht mehr geändert, wenn nur die Spalten
  ungleich gelesen werden oder ihr Rumpf auf einem servergesetzten Semikolon
  endet, benennt das Feld, wenn sie sich wirklich geändert hat, und
  kanonisiert CHECK-Ausdrücke auch im Identifier-Quoting. Der MySQL-Reader
  trägt die Index-Art `FULLTEXT`, statt sie zu einem gewöhnlichen Index zu
  degradieren. Die Linie darunter ist unverändert: **die verbliebenen Lücken
  beim Ändern der Erzeugungsart einer Spalte sind geschlossen.** PostgreSQL
  macht jetzt aus einer gewöhnlichen Spalte eine Identity-Spalte (`SET NOT
  NULL` + `ADD GENERATED … AS IDENTITY` + ein `setval`-Nachzug über den
  Bestand hinaus, leere Tabellen und negative Werte eingeschlossen). MySQL,
  Oracle und SQL Server ändern jetzt die Erzeugungsart einer Spalte
  (gewöhnlich ↔ berechnet) — keiner der drei kennt dafür einen In-Place-Weg,
  also läuft es über einen Spaltentausch statt einer benannten Ablehnung: kein
  Kopieren nötig in Richtung gewöhnlich → berechnet, eine Übernahme des
  eingefrorenen Werts über eine Zwischenspalte in der Gegenrichtung. Beide
  Richtungen sind destruktiv markiert und brauchen `--allow-destructive`; der
  Tausch bleibt benannt aus, wenn die Spalte Primärschlüssel, `UNIQUE`, einen
  Index oder einen Fremdschlüssel-Bezug trägt. `schema generate` bricht jetzt
  mit Exit `8` ab, sobald ein Objekt tatsächlich übersprungen wird, nicht erst
  bei einer bloßen Notiz — eine CHECK-Constraint oder berechnete Spalte mit
  nicht portablem Ausdruck, ein EXCLUDE-Constraint oder COMPOSITE-Typ ohne
  diese Form auf dem Ziel, ein Partial Index auf MySQL, ein Fremdschlüssel auf
  einer partitionierten MySQL-Tabelle; `--allow-incomplete` erhält das
  bisherige Exit-`0`-Verhalten. `--inline-foreign-keys auto|always|never` und
  `ddl.include_comments: false` legen zwei Schalter direkt offen, die es
  schon gab, aber nur indirekt erreichbar waren. `ddl.postgresql.default_schema`
  qualifiziert jedes erzeugte Objekt mit einem anderen Schema als `public`.
  1.5.1 schließt zwei weitere Objektverluste, die der Exit-`8`-Fix oben noch
  nicht abdeckte: ein UNIQUE- oder PRIMARY-KEY-Constraint auf einer
  LOB-Spalte auf SQL Server (E057) und ein verworfener Rohtext-Funktions-
  DEFAULT, der auf dem Zieldialekt nicht gilt (E053) — beide melden sich
  jetzt als übersprungenes Objekt und treiben Exit `8`, wie schon die sechs
  Stellen oben. 1.5.2 schließt eine weitere Lücke im selben Bereich:
  `schema compare` (und der MCP-Tool-Call `schema_compare`) melden jetzt
  `W137`, wenn eine Änderung am Berechnungsausdruck einer Spalte nicht
  entscheidbar war — der Vergleich faltet diesen Fall seit jeher auf
  Gleichheit (ein Fehlalarm könnte eine teure Tabellen-Neuschreibung
  auslösen), sagte darüber aber bislang nichts; zwei Schemas mit
  inhaltlich unterschiedlicher Formel liefen bisher ohne jede Meldung als
  identisch durch. 1.7.0 schließt den Rest eines Konsumenten-Audits: `schema
  compare` kanonisiert die Dialekt-Schreibweise roher Ausdrücke (CHECK und
  View-Rümpfe — Quoting, Whitespace), ohne ihre Bedeutung anzutasten; MySQL
  behält `ON DELETE RESTRICT`, statt es wegzufalten; eine SQL-Server-Sicht
  trägt ihre Spalten; und erzeugte DDL, die MySQL ablehnen würde, wird
  übersprungen und benannt (eine `UNIQUE` auf einer unbegrenzten
  `TEXT`-Spalte). 1.6.0 trägt das in den MCP-Server: Der Tool-Call
  `schema_generate` meldet jetzt `status` (`complete`/`incomplete`) und
  `skippedCount`, ein Agent erfährt also aus einem Feld, dass Objekte
  fehlen, statt einen Freitext-`summary` zu parsen oder Findings nach
  `severity` zu filtern — additiv zum Wire-Vertrag, und der Aufruf bleibt
  ein Erfolg (`isError=false`), denn ein fehlgeschlagener Aufruf würde die
  Antwort ersetzen und damit genau die `findings` und die DDL verlieren, um
  die es geht. Das Container-Image läuft als **non-root** (`uid 10001`);
  Schreiben in einen Bind-Mount braucht daher `--user "$(id -u):$(id -g)"`.
  Native Binaries gibt es für `linux-x64` und `windows-x64`; unter macOS
  führen Homebrew, die JVM-Artefakte oder das Container-Image zum Ziel.

Für Per-Milestone-Tasktabellen und ADR-Verweise siehe die
kanonische Roadmap unter
[`docs/planning/in-progress/roadmap.md`](docs/planning/in-progress/roadmap.md).
ADRs leben unter [`docs/adr/`](docs/adr/); der kanonische Index ist
[`docs/adr/README.md`](docs/adr/README.md).

Alle Releases und Details:
[`CHANGELOG.md`](CHANGELOG.md) |
[GitHub Releases](https://github.com/pt9912/d-migrate/releases).

## Build, Test, Lint

Einzelne Gates für schnelle Feedback-Schleifen:

```bash
make help              # alle verfügbaren Targets anzeigen
make ci                # Docker-CI-Build + docs-check (volles lokales Gate)
make gates             # Docker check, Coverage, Docs und semgrep-Gates
make docker-build      # Runtime-Image bauen
make docker-check      # Gradle check in der Dockerfile-Build-Stage
make docker-test       # Gradle test in der Dockerfile-Build-Stage
make docker-detekt     # Detekt-Statische-Analyse
make docker-coverage-gate  # Kover ≥ 90 % pro Modul
make docs-check        # Markdown-Link-Ziele + Kover-Excludes-Ledger prüfen
make semgrep           # hermetischer semgrep-Scan mit gepinnten Regeln
make integration       # Testcontainers-Integrationssuite
make docker-full-gates # docker-gates plus Docker-gestützte Integrationstests
make docker-oci-build  # das zu publizierende OCI-Image bauen (runtime-Stage)
make release-assets    # ZIP, TAR, SHA256 Release-Assets bauen
```

Gezielte Modul-Läufe:

```bash
make docker-check MODULES=":hexagon:core :adapters:driven:driver-postgresql"
make docker-test  MODULES=":adapters:driving:mcp"
```

## Schnellstart

### Voraussetzungen

- Docker
- Optional für lokale Entwicklung ohne Container: **JDK 21** oder
  neuer

### Veröffentlichtes OCI-Image nutzen

Kein lokales JDK erforderlich — Image ziehen und ausführen:

```bash
# Validierung
docker run --rm -v $(pwd):/work ghcr.io/pt9912/d-migrate:latest \
  schema validate --source /work/schema.yaml

# Compare (file/file)
docker run --rm -v $(pwd):/work ghcr.io/pt9912/d-migrate:latest \
  schema compare --source file:/work/schema.yaml --target file:/work/schema-new.yaml

# DDL generieren
docker run --rm -v $(pwd):/work ghcr.io/pt9912/d-migrate:latest \
  schema generate --source /work/schema.yaml --target postgresql

# Reverse-Engineering
docker run --rm -v $(pwd):/work ghcr.io/pt9912/d-migrate:latest \
  --config /work/.d-migrate.yaml schema reverse --source mydb --output /work/reverse.yaml

# DB-zu-DB-Datentransfer
docker run --rm -v $(pwd):/work ghcr.io/pt9912/d-migrate:latest \
  data transfer --source sourcedb --target targetdb --tables users,orders
```

#### Docker / Volumes — Ausführung als Nicht-Root

Das veröffentlichte Image läuft als **Nicht-Root**-User (`uid 10001`).
Nur lesende Befehle (`validate`, `compare`) funktionieren wie oben gezeigt.
Befehle, die in ein bind-gemountetes Host-Verzeichnis **schreiben**
(`reverse --output`, `generate` in eine Datei, `data transfer` zu Datei-Targets),
benötigen ein Mount, das für den Container-User schreibbar ist. Ergänze
`--user "$(id -u):$(id -g)"`, damit Ausgabedateien mit deiner Host-Ownership
angelegt werden:

```bash
docker run --rm --user "$(id -u):$(id -g)" -v $(pwd):/work \
  ghcr.io/pt9912/d-migrate:latest \
  schema reverse --source mydb --output /work/reverse.yaml
```

### GitHub Release Assets

Veröffentlichte Releases liefern ZIP, TAR und **native
Binaries**, die kein Java brauchen, auf der
[Releases-Seite](https://github.com/pt9912/d-migrate/releases).

```bash
# Launcher-basierte Distribution
tar -xf d-migrate-<version>.tar
./d-migrate-<version>/bin/d-migrate --help

# Oder das native Binary — ohne JVM, startet in ~15 ms
chmod +x d-migrate-<version>-linux-x64
./d-migrate-<version>-linux-x64 --help
```

Native Binaries erscheinen für `linux-x64` und `windows-x64` (je mit
`.sha256`); `linux-x64` ist pro Release garantiert, `windows-x64` ist
Best-Effort. **Für macOS gibt es kein natives Binary** — dort führen
Homebrew, die JVM-Artefakte oder das Container-Image zum Ziel
([ADR 0044](docs/adr/0044-kein-macos-native-binary.md)). Sie sind dynamisch
gegen glibc gelinkt — unter Alpine/musl bleiben die JVM-Artefakte oder
das Container-Image der Weg.

### Homebrew (macOS und Linux)

d-migrate liegt in einem eigenen Tap, nicht in homebrew-core — `brew
install d-migrate` allein findet es deshalb nicht. Aktuelle
Homebrew-Versionen verweigern zusätzlich das Laden von Formulae aus nicht
vertrauten Fremd-Taps. Es braucht also alle drei Schritte:

```bash
brew tap pt9912/d-migrate
brew trust pt9912/d-migrate
brew install d-migrate
```

`openjdk@21` kommt als Abhängigkeit mit. Der Tap folgt ausschließlich
**stabilen** Releases — Release Candidates bewegen ihn nie.

Unter macOS ist das der empfohlene Weg, weil es dort kein natives Binary
gibt ([ADR 0044](docs/adr/0044-kein-macos-native-binary.md)).

Die Formula entsteht bei jedem stabilen Release für den Tap und wird
anschließend aus dem publizierten Tap heraus installiert und geprüft — gegen
die Version, die der Tag nennt, nicht gegen eine irgendwo notierte.

### Aus Quellcode bauen

```bash
make ci-build
```

### Minimales Schema-Beispiel

Lege eine Datei `schema.yaml` an:

```yaml
schema_format: "1.0"
name: "My App"
version: "1.0.0"

tables:
  users:
    columns:
      id:
        type: identifier
        auto_increment: true
      email:
        type: text
        max_length: 254
        required: true
        unique: true
      created_at:
        type: datetime
        default: current_timestamp
    primary_key: [id]
```

Dann validierst du es so:

```bash
make docker-build
docker run --rm -v $(pwd):/work d-migrate:dev schema validate --source /work/schema.yaml
```

Und vergleichst zwei Versionen so:

```bash
docker run --rm -v $(pwd):/work d-migrate:dev \
  schema compare --source /work/schema.yaml --target /work/schema-v2.yaml
```

### Lokal bauen und testen mit dem Dockerfile

Das Repository liefert ein Multi-Stage-[`Dockerfile`](Dockerfile),
das das Projekt im Container baut und testet und danach die
CLI-Distribution in ein schlankes JRE-Laufzeitimage verpackt. Das
ist der einfachste Weg, den vollständigen Build ohne lokale
JDK-Installation auszuführen.

<details>
<summary>Dockerfile-Stages — Überblick</summary>

- **`deps`**: Gradle-Dependency-Pre-Warm.
- **`build`**: Build, Tests, Coverage-Gate, Distribution. Mit
  `--target build --build-arg GRADLE_TASKS="..."` auf eine
  bestimmte Task-Liste einschränken.
- **`detekt`**: Detekt-Statische-Analyse.
- **`coverage`**: aggregierter Kover-HTML-Report auf Port 8080.
  `docker build --target coverage -t d-migrate:coverage .` +
  `docker run --rm -p 8080:8080 d-migrate:coverage`.
- **`coverage-json`**: Kover-JSON nach stdout via `ENTRYPOINT`.
- **`coverage-verify`**: hartes `koverVerify` (≥ 90 % pro Modul).
- **`release-assets`**: ZIP / TAR / SHA256 (Target von
  `make release-assets`).
- **`runtime`** (Default): das **publizierte** Image — schlankes
  `eclipse-temurin:21-jre-noble`, non-root (`uid 10001`), mit
  `mod_spatialite`. Target von `make docker-oci-build`
  ([ADR 0041](docs/adr/0041-oci-image-aus-dockerfile-runtime-statt-jib.md)).

</details>

<details>
<summary>Häufige Dockerfile-Rezepte</summary>

```bash
# Vollständiger Build inkl. Tests und Coverage-Validierung
docker build -t d-migrate:dev .

# Erzwungener vollständiger Test/Coverage-Lauf (Docker-Layer-Cache UND Gradle-Cache werden umgangen)
docker build --no-cache --progress=plain \
  --build-arg GRADLE_TASKS="build :adapters:driving:cli:installDist --rerun-tasks" \
  -t d-migrate:dev .

# Tests überspringen — nur CLI-Distribution bauen
docker build --build-arg GRADLE_TASKS="assemble :adapters:driving:cli:installDist" \
  -t d-migrate:dev .

# Nur Teil der Build-Stage laufen lassen, ohne finales Runtime-Image
docker build --target build \
  --build-arg GRADLE_TASKS=":hexagon:core:test :adapters:driven:driver-common:test" \
  -t d-migrate:phase-a .

# Lokal gebaute CLI ausführen
docker run --rm -v $(pwd):/work d-migrate:dev schema validate --source /work/schema.yaml

# Testcontainers-Integrationssuite ausführen
./scripts/test-integration-docker.sh

# Oder Teilmenge der Integrationstests
./scripts/test-integration-docker.sh :adapters:driven:driver-postgresql:test
```

</details>

## Unterstützte Datenbanken

Alle fünf tragen denselben Kern: Reverse-Engineering, DDL-Generierung,
Vergleich, Schema-Migration, den Datenpfad (Export/Import/Transfer),
Tool-Export und Profiling. Die Tabelle sagt, was je Dialekt eigen ist.

| Datenbank  | Dialekt-Eigenheiten                                                  |
| ---------- | -------------------------------------------------------------------- |
| PostgreSQL | PostGIS, Materialized Views, Partitionierung, Ausdrucks-Indizes, berechnete Spalten, `CREATE INDEX CONCURRENTLY` |
| MySQL      | Sequenz-Emulation über `dmg_sequences`, native Geometrie-Typen        |
| SQLite     | Sequenz-Emulation, SpatiaLite, FTS5                                   |
| SQL Server | Volltextsuche, Partitionierung, Import über `SQLServerBulkCopy` ([ADR 0047](docs/adr/0047-mssql-vierter-dialekt-scoping.md)) |
| Oracle     | `SDO_GEOMETRY`, Oracle Text, Bitmap-Indizes, Partitionierung, Materialized Views ([ADR 0052](docs/adr/0052-oracle-fuenfter-dialekt-scoping.md)) |

## Projektstruktur

```text
.
├── .github/workflows/             ← GitHub Actions: Build, Integration, Demo/Sample-DB, Release
├── CHANGELOG.md
├── Dockerfile                     ← Multi-Stage (deps, build, detekt, coverage, runtime, release-assets)
├── Makefile                       ← Build-/Test-Gates pro Dockerfile-Stage
├── README.md                      ← Englische Hauptversion
├── README.de.md                   ← Deutsche Version (dieses Dokument)
├── build.gradle.kts               ← Root-Build-Config + Modul-Aggregation
├── settings.gradle.kts            ← Gradle-Multi-Modul-Deklaration
├── gradle.properties              ← gepinnte Dependency-Versionen
├── config/                        ← detekt- und semgrep-Konfiguration
├── hexagon/                       ← Pure Domain + Ports (keine Treiber-Dependencies)
│   ├── core/                      ← Neutrales Schema-Modell, Diff-Kern, Validatoren
│   ├── ports-common/              ← Übergreifende Port-Verträge
│   ├── ports-read/                ← Read-Seite-Ports (DDL-Generierung, Reverse, Capabilities)
│   ├── ports-write/               ← Write-Seite-Ports (Datenimport / -transfer)
│   ├── ports-execute/             ← Atomare-Execute-Ports (Preserve-Lock-Verträge)
│   ├── ports/                     ← Driver-Registry-Port (DatabaseDriver, DatabaseDriverRegistry, PreGenerationValidator) + Facade-Re-Export von ports-{common,read,write,execute}
│   ├── application/               ← Use-Case-Orchestrierung + Stage-Pipelines
│   └── profiling/                 ← Perf-Measurement-Infrastruktur
├── adapters/
│   ├── driven/                    ← Outbound: driver-postgresql/-mysql/-sqlite (+ -profiling),
│   │                                formats + formats-parquet, integrations
│   │                                (Flyway/Liquibase/Django/Knex), persistence-jdbc,
│   │                                storage-file/-s3, streaming, text-icu,
│   │                                audit-logging, connection-config
│   └── driving/                   ← Inbound: cli, mcp
├── examples/
│   ├── bi-demo/                   ← Compose-Demo für Parquet-/S3-/BI-Flows
│   └── sample-db/                 ← On-Demand-Sample-DB-Harness
├── test/
│   ├── consumer-read-probe/       ← Read-only-Consumer-Surface-Verifikation
│   ├── cross-dialect-matrix/      ← Workstream × Dialekt × Kind-Sweep + Carve-Out-Registry
│   ├── integration-postgresql/    ← Testcontainers-PG-Live-DB-Tests
│   ├── integration-mysql/         ← Testcontainers-MySQL-Live-DB-Tests
│   ├── integration-sqlite/        ← file-backed SQLite-Live-DB-Tests
│   ├── integration-mssql/         ← Testcontainers-SQL-Server-Live-DB-Tests
│   ├── integration-oracle/        ← Testcontainers-Oracle-Live-DB-Tests
│   ├── integration-concurrency/   ← Race-Condition-Reproducer (Sequence-Preserve, Atomic-Locks)
│   ├── integration-integrations/  ← Export-Integrations-Contract-Tests
│   ├── integration-persistence-jdbc/ ← JDBC-Store + Migration-Runner-ITs
│   ├── integration-server-state/  ← MCP-Server-State-Machine-ITs
│   ├── integration-storage-s3/    ← S3-kompatible ArtifactStore-ITs
│   ├── e2e-cli/                   ← End-to-End-CLI + MCP-Harness-Szenarien
│   ├── test-images/               ← die Container-Images, eine Stelle je Dialekt
│   ├── perf-data-path/            ← Datenpfad-Durchsatz-Skalen
│   └── perf-large-schema/         ← N = 100 / 1000 / 10000 Perf-Skalen
├── scripts/                       ← verify-doc-refs.sh, solid-suppression-gate.sh,
│                                    test-integration-docker.sh, Kover-Utilities
├── ledger/                        ← Suppression- und Quality-Ledger
├── spec/                          ← normative Spezifikationen (deutsch): lastenheft, architecture,
│                                    design, cli-spec, neutral-model-spec,
│                                    ddl-generation-rules, mcp-server, schema-reference,
│                                    connection-config-spec
└── docs/
    ├── adr/                       ← Architecture Decision Records + Index
    ├── planning/
    │   ├── open/                  ← Trigger-Watch + offene Follow-ups
    │   ├── next/                  ← geplant aber noch nicht aktiv
    │   ├── in-progress/           ← aktive Roadmap + Slice-Pläne
    │   └── done/                  ← abgeschlossene Slices + Closure-Notizen
    └── user/                      ← Nutzer-/Operator-orientiert (guide.md, releasing.md)
```

**Hinweis:** Die verlinkten ADRs, Slice-Pläne und Planungsdokumente
unter [`docs/`](docs/) und [`spec/`](spec/) sind auf Deutsch. Die
englische [`README.md`](README.md) spiegelt Struktur und Kernfakten;
für Detail-Inhalte bleiben die deutschen Quelldokumente
maßgeblich.

## Dokumentation

Detaillierte Dokumentation findest du in [`docs/`](docs/) und
[`spec/`](spec/):

- [Dokumentationsübersicht](docs/user/README.md)
  - [Anwenderhandbuch](docs/user/anwenderhandbuch.md)
  - [Administrationshandbuch](docs/user/administrationshandbuch.md)
  - [Migrations-Leitfaden](docs/user/migrations-leitfaden.md)
  - [API-Referenz (CLI + MCP)](docs/user/api-referenz.md)
- [Quick Start Guide (Deutsch)](docs/user/guide.md)
- [Architektur](spec/architecture.md)
- [Schema-YAML-Referenz](spec/schema-reference.md)
- [Neutrale Modell-Spezifikation](spec/neutral-model-spec.md)
- [CLI-Spezifikation](spec/cli-spec.md)
- [MCP-Server](spec/mcp-server.md)
- [DDL-Generierungsregeln](spec/ddl-generation-rules.md)
- [Verbindungs- und Konfigurationsspezifikation](spec/connection-config-spec.md)
- [Roadmap](docs/planning/in-progress/roadmap.md)
- [Release-Leitfaden](docs/user/releasing.md)
- [Lastenheft](spec/lastenheft-d-migrate.md)

## Mitmachen

Beiträge sind willkommen! Bitte öffne ein Issue oder einen Pull
Request auf [GitHub](https://github.com/pt9912/d-migrate).

1. Forke das Repository
2. Erstelle einen Feature-Branch von `main`
3. Schreibe Tests für deine Änderungen (≥ 90 % Kover-Gate pro
   Modul gilt)
4. Stelle sicher, dass die Docker-CI-Gates grün sind (`make ci`)
5. Reiche einen Pull Request gegen `main` ein

## Lizenz

Dieses Projekt steht unter der [MIT-Lizenz](LICENSE).
