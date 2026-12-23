# d-migrate

**Database-agnostic tool for schema migration and data management.**

**English** | [Deutsch](README.de.md)

![Build](https://github.com/pt9912/d-migrate/actions/workflows/build.yml/badge.svg)
![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4.10-purple.svg)

📖 **Documentation** (German): [Anwenderhandbuch](docs/user/anwenderhandbuch.md)
(task-oriented user guide) · [Administrationshandbuch](docs/user/administrationshandbuch.md)
(deployment/ops) · [CLI spec](spec/cli-spec.md) · [MCP server spec](spec/mcp-server.md)
— full index: [docs/user/README.md](docs/user/README.md). See
["Documentation"](#documentation) below for the complete list.

d-migrate is a database-agnostic tool for schema migration and data
management, usable as a CLI **and** as an MCP server
(`mcp serve --transport stdio|http`, MCP 2025-11-25). You define your
schema once in a neutral YAML format and then validate, compare,
generate DDL and execute live diff-based migrations against
PostgreSQL, MySQL, SQLite, SQL Server and Oracle. d-migrate also
covers reverse engineering of existing databases, streaming-based
data export/import/transfer between databases and export to existing
migration toolchains (Flyway, Liquibase, Django, Knex).

## Who is it for?

d-migrate targets database administrators, platform engineers, data
teams and integrators who:

- need a **dialect-agnostic** schema artefact (PostgreSQL / MySQL /
  SQLite / SQL Server / Oracle from the same YAML source)
- want **reproducible, signed migration plans** with explicit rollback
  contracts, drift checks and per-statement metadata
- run schema and data operations against existing databases —
  including reverse engineering, comparison, transfer, and
  incremental export — **without locking into a single vendor's
  tooling**
- need an **AI-agent-callable MCP server** for read-only schema
  discovery (validate / compare / generate / reverse) plus
  policy-gated job workers for data import / transfer / profile

It is not (yet) an ETL platform, a streaming-CDC pipeline or a
replacement for hand-tuned dialect-specific migrations — but it
captures the schema and data work that's common across these
stacks.

## What can I run today?

d-migrate is a working production tool at version **1.18.1**
(stable, [released 2026-12-23](https://github.com/pt9912/d-migrate/releases/tag/v1.18.1)).

The current capabilities:

- **Schema model**: neutral YAML schema with 19 types + Spatial
  Geometry; validator with 35+ error codes.
- **Schema operations**: `validate`, `generate`, `compare`,
  `reverse`, `migrate`, `rollback` for every dialect listed under
  [Supported databases](#supported-databases) — file/file, file/db,
  db/db.
- **Diff migrations**: tables, columns, indexes, constraints incl.
  CHECK/EXCLUDE with live-data preflight, foreign keys, sequences,
  views, materialized views (PG), triggers, functions/procedures;
  signed `migration-plan.v1` artefact via `--plan-artefact`.
- **Renames** for tables, columns, views, triggers, functions,
  procedures, sequences — native `RENAME` DDL or Drop+Create
  fallback per dialect; CLI shortcuts (`--rename-table`,
  `--rename-column`) or file overlay (`--migration-overlay`).
- **Sequence pipeline**: MySQL helper-table emulation
  (`dmg_sequences`) with live drift check; opt-in
  `preserveCurrentValue` on all five dialects — probe + restore folded
  into one window under a per-dialect lock (`pg_advisory_xact_lock` /
  `SELECT FOR UPDATE` / `BEGIN IMMEDIATE` / `sp_getapplock` /
  `DBMS_LOCK`). On Oracle that window is serialized rather than atomic
  and says so (`W159`); SQLite sequence emulation via
  `--sqlite-named-sequences helper_table`.
- **Spatial DDL** on all five dialects: PostGIS on PostgreSQL, native
  spatial types on MySQL, SQL Server and Oracle, SpatiaLite on SQLite
  (`--spatial-profile`); view-query transformation across dialects.
- **Data operations**: streaming `data export` / `import` /
  `transfer` (JSON / YAML / CSV / Parquet) with named connections,
  UPSERT, truncate, trigger handling, reseeding, incremental export
  (`--since-column` / `--since`); `data profile` for data
  statistics.
- **Parquet & object storage**: `data export` / `import
  --format parquet` for bundle (multi-table + `manifest.yaml`) and
  single-file (footer-KV) layouts with checkpoint/resume and
  `--table-order`; S3-compatible `ArtifactStore`
  (`artifacts.store: s3`, AWS SDK v2) for server-mode artefacts.
- **Integrations**: `d-migrate export flyway|liquibase|django|knex`.
- **MCP server** (`mcp serve --transport stdio|http`, MCP
  2025-11-25): read-only tool surface (`schema_validate`,
  `schema_compare`, `schema_generate`, `schema_reverse_start`) plus
  policy-gated job workers (`data_import_start`,
  `data_transfer_start`, `data_profile_start`,
  `procedure_transform_*`, `testdata_*`) with idempotency and
  JDBC-backed state; auth via JWT-JWKS / RFC-7662 introspection /
  stdio token registry.
- **CLI UX**: i18n EN/DE with ICU4J, explicit time-zone / temporal
  policy, CSV / BOM encoding contract, phased DDL via
  `--split pre-post`.
- **OCI image** at `ghcr.io/pt9912/d-migrate:<version>` and
  `:latest`, mirrored to Docker Hub as `pt9912/d-migrate`. Each
  release also ships a `<version>-native` variant built from the
  GraalVM native binary — no JVM inside, starts in milliseconds.

The simplest way to try the tool is the published OCI image:

```bash
docker run --rm -v $(pwd):/work ghcr.io/pt9912/d-migrate:latest \
  schema validate --source /work/schema.yaml
```

See [Quick start](#quick-start) below for more concrete recipes.

## What makes it trustworthy?

- **≥ 90 % line coverage per module**, enforced by Kover
  (`minBound(90)` in every module's `build.gradle.kts`). The CI
  build fails if any module drops below.
- **Doc-check gate**: Markdown link targets in [`docs/`](docs/),
  [`spec/`](spec/) and root Markdown files (including both READMEs
  and [`CHANGELOG.md`](CHANGELOG.md)) are validated against the file
  system on every CI run via
  [d-check](https://github.com/pt9912/d-check) (digest-pinned
  container image, configured in [`.d-check.yml`](.d-check.yml));
  broken internal links and anchors break the build.
- **Static-analysis gate**: Detekt plus a SOLID-suppression-gate
  ([`scripts/solid-suppression-gate.sh`](scripts/solid-suppression-gate.sh))
  — `@Suppress("LargeClass")` and friends are tracked in a ledger
  and require structural fixes, not inline waivers.
- **Cross-dialect test matrix**:
  [`test/cross-dialect-matrix`](test/cross-dialect-matrix) sweeps
  every workstream × dialect × test-kind cell, with a carve-out
  registry (`carve-outs.yaml`) that requires every non-pinned cell
  to declare reason + plan-doc reference; silent carve-outs are
  rejected at load time.
- **Live-DB integration tests** against Testcontainers PostgreSQL,
  MySQL, SQL Server, Oracle and file-backed SQLite — every diff,
  rename, sequence and atomic-preserve pipeline runs against real
  engines via
  [`scripts/test-integration-docker.sh`](scripts/test-integration-docker.sh).
- **Reproducible builds**: `--deterministic` plus `SOURCE_DATE_EPOCH`
  emit byte-identical DDL across timestamps and OS environments.
- **Signed migration plans**: `--plan-artefact` writes a canonical,
  signed `migration-plan.v1` JSON with stable fingerprints,
  statement IDs and rollback metadata; tampered artefacts are
  rejected by the `MigrationPlanArtifactValidator`.
- **Hexagonal architecture**: pure-domain
  [`hexagon:core`](hexagon/core/) plus
  `hexagon:ports-{common,read,write,execute}` with driving adapters
  (CLI, MCP) and driven adapters (drivers, formats, persistence)
  isolated through explicit interfaces. Architectural decisions
  live as ADRs in [`docs/adr/`](docs/adr/).
- **CI mirrors local**: every gate `make ci` runs locally also runs
  in GitHub Actions on every push
  ([`.github/workflows/build.yml`](.github/workflows/build.yml)).

## Status

The full release history lives in [`CHANGELOG.md`](CHANGELOG.md).

- **Current stable** · **1.18.1** (2026-12-23) — what `:latest`, Homebrew and an
  unpinned `docker pull` give you. The container images include the available
  Ubuntu security updates (Issue #95).
  1.18.0 (2026-12-09) — PostgreSQL migrations can preserve text as
  JSON strings (#94) and enforce exact scoped uniqueness for long values (#93).
  1.17.0 (2026-12-08) — Schema commands report unknown
  keys and support `--strict`. PostgreSQL migrations retain foreign-key actions,
  and Oracle generation reports unsupported direct LOB comparisons in checks.
  1.16.1 (2026-11-27) — **Native image: MCP
  pagination works (Issue #88).** The server rejected the cursors it had issued,
  so lists ended after the first page, `resources/list` failed with more than 50
  resources and large artifacts could not be read past the first chunk. The JVM
  image was not affected.
  1.16.0 (2026-11-27) — **MCP: `diff_list` and
  `profile_list` list the job results, and `job_input` uploads can be imported
  (Issue #87).** Both lists stayed empty, and the input schema of
  `artifact_upload_init` rejected the fields a data upload needs. **Check before
  upgrading with `server.state`:** migration `V3__diff_profile_indexes.sql` adds
  two tables; without `server.state.migrations.auto` run it first, or the server
  exits with code 2.
  1.15.1 (2026-11-27) — **MCP with `server.state`: an
  uploaded schema can be found again (Issue #85).** Upload finalisation kept writing
  to the in-memory stores that `server.state` replaces, so the returned `schemaRef`
  led nowhere (since 1.2.0; upload such schemas again). `job_list` no longer puts
  the artifact prefix twice into `artifactUris` (Issue #86).
  1.15.0 (2026-11-27) — **`mcp serve` with
  `server.state` requires a persistent byte store — check before upgrading.**
  Records survived restarts in the database, but without `--mcp-state-dir` the
  artifact bytes sat in a temporary directory that is deleted on stop. The server
  now exits with code 2 unless `artifacts.store: s3` is set or `--mcp-state-dir`
  (or `DMIGRATE_MCP_STATE_DIR`) names an existing directory; in a container, mount
  a volume writable for uid 10001.
  1.14.1 (2026-11-27) — **The native image runs
  `mcp serve` with `server.state` (Issue #84):** the bundled migrations are found
  and the store records are registered; `connections/list` answers natively too.
  Also: the MCP handshake reports the product version instead of `0.0.0`, the
  cause of an `INTERNAL_AGENT_ERROR` is logged at ERROR with credentials masked,
  and the native binary now has to pass the MCP end-to-end matrices before it is
  released.
  1.14.0 (2026-11-25) — **An inline enum can name its
  value `CHECK`: `values_constraint` (ADR 0069).** `state: { type: enum, values:
  [ACTIVE, DISABLED], values_constraint: ck_state }` replaces the raw `CHECK … IN
  (…)` that consumers wrote to get a fixed name. PostgreSQL, SQLite, SQL Server and
  Oracle create the `CHECK` under that name; MySQL renders a native `ENUM` and
  reports `W165`. A changed list or name drops the old `CHECK` under its name and
  adds the new one, and for a named enum this works file against file too (Issue
  #81). Also: Oracle and SQL Server drop the old value `CHECK` under the name the
  side really carries, `spec/schema.json` knows `unique_constraint`, the release
  preflight now starts the ZIP against all five dialects, and **the fat JAR is no
  longer shipped** (it worked for PostgreSQL only; use the ZIP or TAR).
  1.13.0 (2026-11-24) — **`schema compare` and
  `schema migrate` agree on value-list `CHECK`s.** A `CHECK` that lists the same
  values in another notation (`IN`, PostgreSQL's `= ANY (ARRAY[…])`, also with
  `::text[]` at a `varchar` column, SQL Server's `OR` chain) is no longer a change
  (ADR 0067, ADR 0068); before, `schema migrate` planned `DROP`/`ADD` on every run at
  a `varchar` column. A changed inline-enum value list on PostgreSQL file against
  file now stops with exit 8 instead of leaving the old `CHECK` in place (Issue #81),
  a lossless `decimal` widening needs no `USING` overlay (Issue #79), and an
  unquoted YAML value that YAML reads as something else (`[OFF, ON]` → `false,
  true`) now fails with path and fix instead of changing silently. The native
  image packs the released
  binary instead of compiling twice. **The fingerprint tag rises to
  `schema-fingerprint-v25`:** plan and rollback artefacts from earlier versions
  must be regenerated.
  1.12.2 (2026-11-23) — **PostgreSQL: `CHECK`s with
  the same name on different tables are no longer swapped (Issue #77).** The
  reader gave every table the expressions of all `CHECK`s with that name, so
  `schema compare` reported another table's expression and `schema migrate
  --target db:` planned `DROP`/`ADD CONSTRAINT` on every run (exit 0, no
  diagnostic). Also: `schema migrate` writes the tool version into its rollback
  and plan artefacts instead of `d-migrate (dev)` (Issue #78), and the Jackson and
  Guava copies shaded into the Parquet path are lifted to fixed versions
  (parquet-java 1.18.2, hadoop-shaded-guava 1.6.0).
  1.12.1 (2026-11-23) — **A named value-list `CHECK`
  on a text column no longer gets lost in `schema migrate` (Issue #76).** When
  the schema kept a column's allowed values as its own `CHECK` (`a_state IN
  (…)`) instead of an `enum`, a changed list was planned as a column change
  without values: exit 0, no diagnostic, and PostgreSQL and Oracle dropped the
  `CHECK` without adding the new one, while MySQL and SQL Server kept the old
  one. The `CHECK` is now an ordinary constraint there, dropped and added under
  its name in all dialects, with a matching rollback. Also: the MySQL diagnostic
  `MYSQL_CHECK_ENFORCEMENT_UNKNOWN` names `--target-version` instead of an option
  that does not exist, and dependency updates.
  1.12.0 (2026-10-27) — **A PostgreSQL domain column
  is no longer a change on every `schema migrate` (Issue #68).** A column of a
  domain type used to plan an `AlterColumnType` and stop with exit 8
  (`PG_USING_OVERLAY_MISSING`), and `schema reverse` lost the domain at the
  column. `schema reverse` now writes `type: enum` with `ref_type: <domain>` (a
  new `reverse` format; an older file with the base type still exits 0), and
  `schema migrate` plans nothing for the unchanged column. `schema validate`
  checks `default` and foreign keys of a domain column against the base type,
  `data seed` produces values of the base type under the domain's `CHECK`, and
  `data import --schema` and `data transfer` treat the column as its base type.
  The fingerprint tag stays `schema-fingerprint-v24`. Also on SQLite: a table
  rebuild keeps the `WITHOUT ROWID` of the database (`W164` for a differing
  file), and a rebuild next to a `FULLTEXT` index of the same table runs with
  `--execute` instead of exit 8. Dependency updates, among them `icu4j` 79.1
  (Unicode normalisation of the fingerprint; tests green).
  1.11.1 (2026-10-26) — **Two follow-up fixes to
  1.11.0.** On SQLite, a table rebuild and `schema generate` keep `WITHOUT
  ROWID` (the rebuild used to drop it, and `schema generate` never wrote it). On
  PostgreSQL, a table with two value-list `CHECK`s on one column no longer makes
  `schema migrate --execute` fail with exit 5; with `--generate-rollback` the run
  stops with exit 8, since the name of the new `CHECK` is not certain.
  1.11.0 (2026-10-26) — **More objects that file and
  database hold alike are no longer reported as changed, and a PostgreSQL domain
  carries more of its definition.** On SQLite, an expression index (`lower(a)`)
  and a domain column over `integer`, `boolean`, `decimal`, … no longer plan a
  change on every run, and a table rebuild carries the index operations of its
  table, so `unique: true` against a `CREATE UNIQUE INDEX` runs with exit 0. On
  PostgreSQL, the reader returns all `CHECK`s of a domain, the length and array of
  its base type, and its `DEFAULT`, `NOT NULL` and collation (new `default`,
  `not_null` and `collation` on a domain); a change to one of these stops with
  exit 8, since there is no `ALTER DOMAIN` rendering. `schema rollback` after a
  changed value list of an inline enum restores the `CHECK`, or stops with exit 8
  (file against file: exit 8 instead of a faulty rollback script). On MySQL,
  `schema generate` reports a domain base type without a counterpart as E053
  instead of writing it raw. Rollback artefacts made by an earlier version must
  be created again (ADR 0064–0066).
  1.10.0 (2026-10-25) — **`schema migrate` no longer
  reports objects as changed that file and database hold alike.** On SQLite, a
  unique index stays an index (it no longer shows up as a constraint to drop and
  re-create), a numeric or `boolean` default is not a change when only its
  representation differs, and a table rebuild is no longer blocked by a column
  SQLite stores in a coarser type than the file (`text(n)`, `uuid`, `boolean`,
  `decimal`, …). On PostgreSQL, a domain that file and database hold alike no
  longer plans `AlterCustomType`: the reader returns its `CHECK` the way an
  author writes it, the base type counts in its neutral form, and `schema reverse`
  no longer writes `precision`/`scale` on an `integer` domain. `data seed` keeps a
  column unique that is unique only through a single-column constraint or index,
  and the SQLite reader names an index it cannot resolve (`R206`). Rollback
  artefacts made by an earlier version must be created again (ADR 0061–0063).
  1.9.1 (2026-10-25) fixed **two `schema migrate` blockers found in consumer runs.** On SQLite, a table rebuild no
  longer fails when a view depends on the table: the rebuild drops and
  recreates every view whose text names the table (also through other views),
  with or without declared `dependencies`, and a view whose `AS` is followed by
  a line break is no longer read as changed on every run (issue #50). On
  PostgreSQL, a named type (`custom_types`) that file and database hold alike
  no longer plans `AlterCustomType` and stops with exit 8 on a purely additive
  change (issue #51). A real change to a named type still blocks on
  PostgreSQL. 1.9.0 (2026-10-24) made **SQLite handle named
  types.** `schema migrate` against a real SQLite database no longer stops on
  `custom_types`: an enum with `ref_type` is a `TEXT` column with a CHECK, and
  a changed value list is detected and the table rebuilt (rows are kept; a
  removed value that rows still carry is reported before anything is applied).
  A domain keeps its base type and CHECK in `schema generate` and `schema
  migrate`, and `schema rollback --execute` no longer fails with exit 8 on a
  schema that carries `custom_types`. The schema fingerprint moves to
  `schema-fingerprint-v18`, so a rollback artefact made by an earlier version
  must be created again. 1.8.1 (2026-10-24) fixed `schema rollback` on schemas
  that carry raw SQL text: after `schema migrate --execute
  --generate-rollback`, the rollback stopped with exit 8
  (`TARGET_STATE_MISMATCH`) as soon as the schema held a CHECK expression or
  an index predicate, although nobody had touched the database. The lineage
  below is unchanged: **Readers and `schema compare` now say what they lose.** Reverse names losses it used to keep
  quiet (PostGIS `geography`, array and `mode: always` losses, identity
  modes, lost SRIDs); a SQL Server computed column keeps its declared type;
  `schema_compare` findings name their before and after and follow one
  semantics in CLI and MCP; the MCP read jobs store the reverse report. The
  schema fingerprint moves to `schema-fingerprint-v17`, and the image no
  longer ships `jackson-databind` below the CVE-2026-68497 fix. The SDKMAN
  channel is dropped. 1.7.1 (2026-09-16) closed a consumer's findings
  against 1.7.0: Oracle now counts the objects it drops — a UNIQUE
  or PRIMARY KEY on a large-object column (`E057`, the gap SQL Server closed
  in 1.5.1) and its index losses (`W152`, `E052`) — and its exit code follows,
  so a run that quietly lost a constraint no longer reports success. A
  `schemaRef` needs no `format` any more: the reader detects the artifact's
  encoding. `schema compare` no longer calls a view changed whose columns are
  merely read unevenly or whose body ends in a server-added semicolon, it
  names the field when a view really did change, and it canonicalises CHECK
  expressions in their identifier quoting too. The MySQL reader carries the
  `FULLTEXT` index kind instead of degrading it to an ordinary index. The
  lineage below is unchanged: **the remaining gaps in
  column-generation changes are closed.** PostgreSQL can now turn an ordinary
  column into an identity column (`SET NOT NULL` + `ADD GENERATED … AS
  IDENTITY` + a `setval` catch-up past the existing high value, empty tables
  and negative values included). MySQL, Oracle and SQL Server can now change a
  column between ordinary and computed — none of the three has an in-place
  path, so both directions go through a column swap instead of a named
  rejection: no copy needed going ordinary → computed, a frozen-value copy via
  a temporary column going the other way. Both directions are marked
  destructive and need `--allow-destructive`; the swap stays blocked, by name,
  when the column carries a primary key, `UNIQUE`, an index or a foreign-key
  reference. `schema generate` now exits `8` whenever an object is actually
  skipped, not just noted — a CHECK constraint or computed column with a
  non-portable expression, an EXCLUDE constraint or composite type the target
  dialect lacks, a partial index on MySQL, a foreign key on a partitioned
  MySQL table; `--allow-incomplete` keeps the previous exit-`0` behaviour.
  `--inline-foreign-keys auto|always|never` and `ddl.include_comments: false`
  give direct control over two switches that existed but were only reachable
  indirectly. `ddl.postgresql.default_schema` qualifies every generated
  object with a schema other than `public`. 1.5.1 fixes two more object
  losses the exit-`8` fix above did not yet cover: a UNIQUE or PRIMARY KEY
  constraint on a large-object column on SQL Server (E057), and a rejected
  raw-text function DEFAULT not valid on the target dialect (E053) — both
  now report as a skipped object and drive exit `8`, like the six sites
  above already did. 1.5.2 fixes one more gap in the same area: `schema
  compare` (and the MCP `schema_compare` tool call) now report `W137` when
  a change to a computed column's expression could not be decided — the
  comparator has always folded that case to equal (a false alarm there
  could trigger an expensive table rewrite), but said nothing about it
  before; two schemas with a genuinely different formula used to compare
  as identical without any note. 1.7.0 closes the rest of the audit a consumer
  project ran: `schema compare` canonicalises the dialect spelling of raw
  expressions (CHECK and view bodies — quoting, whitespace) without touching
  their meaning, MySQL keeps `ON DELETE RESTRICT` instead of folding it away,
  a SQL Server view carries its columns, and generated DDL that MySQL would
  reject is skipped and named instead (a `UNIQUE` on an unbounded `TEXT`
  column). 1.6.0 carries that into the MCP server: the
  `schema_generate` tool call now reports `status` (`complete`/`incomplete`)
  and `skippedCount`, so an agent learns from a field that objects were
  dropped instead of parsing a free-text summary or filtering findings by
  severity — additive to the wire contract, and the call stays a success
  (`isError=false`), because a failed call would replace the payload and lose
  the very findings and DDL it is about. The container image runs as
  **non-root** (`uid 10001`), so writing into a bind mount needs `--user
  "$(id -u):$(id -g)"`. Native binaries ship for `linux-x64` and
  `windows-x64`; on macOS use Homebrew, the JVM artefacts or the container
  image.

For per-milestone task tables and ADR pointers see the canonical
roadmap at
[`docs/planning/in-progress/roadmap.md`](docs/planning/in-progress/roadmap.md).
ADRs live under [`docs/adr/`](docs/adr/); the canonical index is
[`docs/adr/README.md`](docs/adr/README.md).

All releases and details:
[`CHANGELOG.md`](CHANGELOG.md) |
[GitHub Releases](https://github.com/pt9912/d-migrate/releases).

## Build, Test, Lint

Individual gates for fast feedback loops:

```bash
make help              # list all available targets
make ci                # Docker CI build + docs-check (full local gate)
make gates             # Docker check, coverage, docs and semgrep gates
make docker-build      # build the runtime image
make docker-check      # Gradle check inside the Dockerfile build stage
make docker-test       # Gradle test inside the Dockerfile build stage
make docker-detekt     # Detekt static analysis
make docker-coverage-gate  # Kover ≥ 90 % per module
make docs-check        # validate Markdown link targets + Kover-excludes ledger
make semgrep           # hermetic semgrep scan with pinned rules
make integration       # Testcontainers integration suite
make docker-full-gates # docker-gates plus Docker-backed integration tests
make docker-oci-build  # build the publishable OCI image (runtime stage)
make release-assets    # build ZIP, TAR, SHA256 release assets
```

Targeted module runs:

```bash
make docker-check MODULES=":hexagon:core :adapters:driven:driver-postgresql"
make docker-test  MODULES=":adapters:driving:mcp"
```

## Quick start

### Prerequisites

- Docker
- Optional for local development without containers: **JDK 21** or
  newer

### Use the published OCI image

No local JDK required — pull the image and run it:

```bash
# Validation
docker run --rm -v $(pwd):/work ghcr.io/pt9912/d-migrate:latest \
  schema validate --source /work/schema.yaml

# Compare (file/file)
docker run --rm -v $(pwd):/work ghcr.io/pt9912/d-migrate:latest \
  schema compare --source file:/work/schema.yaml --target file:/work/schema-new.yaml

# Generate DDL
docker run --rm -v $(pwd):/work ghcr.io/pt9912/d-migrate:latest \
  schema generate --source /work/schema.yaml --target postgresql

# Reverse engineering
docker run --rm -v $(pwd):/work ghcr.io/pt9912/d-migrate:latest \
  --config /work/.d-migrate.yaml schema reverse --source mydb --output /work/reverse.yaml

# DB-to-DB data transfer
docker run --rm -v $(pwd):/work ghcr.io/pt9912/d-migrate:latest \
  data transfer --source sourcedb --target targetdb --tables users,orders
```

#### Docker / Volumes — running as non-root

The published image runs as a **non-root** user (`uid 10001`). Read-only commands
(`validate`, `compare`) work as shown above. Commands that **write** into a
bind-mounted host directory (`reverse --output`, `generate` to a file, `data
transfer` to file targets) need the mount to be writable by the container user —
add `--user "$(id -u):$(id -g)"` so output lands with your host ownership:

```bash
docker run --rm --user "$(id -u):$(id -g)" -v $(pwd):/work \
  ghcr.io/pt9912/d-migrate:latest \
  schema reverse --source mydb --output /work/reverse.yaml
```

### GitHub Release assets

Published releases ship ZIP, TAR and **native binaries**
that need no Java, on the
[Releases page](https://github.com/pt9912/d-migrate/releases).

```bash
# Launcher-based distribution
tar -xf d-migrate-<version>.tar
./d-migrate-<version>/bin/d-migrate --help

# Or the native binary — no JVM required, starts in ~15 ms
chmod +x d-migrate-<version>-linux-x64
./d-migrate-<version>-linux-x64 --help
```

Native binaries are published for `linux-x64` and `windows-x64` (each
with a `.sha256`); `linux-x64` is guaranteed per release, `windows-x64`
is best-effort. **There is no native macOS binary** — on macOS use
Homebrew, the JVM artefacts or the container image
([ADR 0044](docs/adr/0044-kein-macos-native-binary.md)). They are dynamically linked
against glibc — on Alpine/musl use the JVM artefacts or the container
image.

### Homebrew (macOS and Linux)

d-migrate lives in its own tap, not in homebrew-core, so `brew install
d-migrate` alone will not find it. Recent Homebrew versions additionally
refuse to load formulae from untrusted third-party taps — you need all
three steps:

```bash
brew tap pt9912/d-migrate
brew trust pt9912/d-migrate
brew install d-migrate
```

`openjdk@21` comes along as a dependency. The tap follows **stable**
releases only — release candidates never move it.

On macOS this is the recommended path, because there is no native macOS
binary ([ADR 0044](docs/adr/0044-kein-macos-native-binary.md)).

The formula is generated for the tap on every stable release and then
verified by installing it from the published tap — against the version the
tag names, not one written down somewhere.

### Build from source

```bash
make ci-build
```

### Minimal schema example

Create a file called `schema.yaml`:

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

Validate it like this:

```bash
make docker-build
docker run --rm -v $(pwd):/work d-migrate:dev schema validate --source /work/schema.yaml
```

And compare two versions like this:

```bash
docker run --rm -v $(pwd):/work d-migrate:dev \
  schema compare --source /work/schema.yaml --target /work/schema-v2.yaml
```

### Build and test locally with the Dockerfile

The repository ships a multi-stage [`Dockerfile`](Dockerfile) that
builds and tests the project inside the container and then packages
the CLI distribution into a slim JRE runtime image. This is the
simplest way to run the full build without installing a local JDK.

<details>
<summary>Dockerfile stages — overview</summary>

- **`deps`**: Gradle dependency pre-warm.
- **`build`**: build, tests, coverage gate, distribution. Use
  `--target build --build-arg GRADLE_TASKS="..."` to scope to a
  specific task list.
- **`detekt`**: Detekt static analysis.
- **`coverage`**: aggregated Kover HTML report on port 8080.
  `docker build --target coverage -t d-migrate:coverage .` +
  `docker run --rm -p 8080:8080 d-migrate:coverage`.
- **`coverage-json`**: Kover JSON to stdout via `ENTRYPOINT`.
- **`coverage-verify`**: hard `koverVerify` (≥ 90 % per module).
- **`release-assets`**: ZIP / TAR / SHA256 (target of
  `make release-assets`).
- **`runtime`** (default): the image that gets **published** — slim
  `eclipse-temurin:21-jre-noble`, non-root (`uid 10001`), `mod_spatialite`
  included. Target of `make docker-oci-build`
  ([ADR 0041](docs/adr/0041-oci-image-aus-dockerfile-runtime-statt-jib.md)).

</details>

<details>
<summary>Common Dockerfile recipes</summary>

```bash
# Full build incl. tests and coverage validation
docker build -t d-migrate:dev .

# Force a full test/coverage run (bypasses both the Docker layer cache and the Gradle cache)
docker build --no-cache --progress=plain \
  --build-arg GRADLE_TASKS="build :adapters:driving:cli:installDist --rerun-tasks" \
  -t d-migrate:dev .

# Skip tests — build only the CLI distribution
docker build --build-arg GRADLE_TASKS="assemble :adapters:driving:cli:installDist" \
  -t d-migrate:dev .

# Run only part of the build stage without producing the final runtime image
docker build --target build \
  --build-arg GRADLE_TASKS=":hexagon:core:test :adapters:driven:driver-common:test" \
  -t d-migrate:phase-a .

# Run the locally built CLI
docker run --rm -v $(pwd):/work d-migrate:dev schema validate --source /work/schema.yaml

# Run the testcontainers integration suite
./scripts/test-integration-docker.sh

# Or a subset of integration tests
./scripts/test-integration-docker.sh :adapters:driven:driver-postgresql:test
```

</details>

## Supported databases

All five carry the same core: reverse engineering, DDL generation,
comparison, schema migration, the data path (export/import/transfer), tool
export and profiling. The table says what is specific to each.

| Database   | Dialect specifics                                                    |
| ---------- | -------------------------------------------------------------------- |
| PostgreSQL | PostGIS, materialized views, partitioning, expression indexes, computed columns, `CREATE INDEX CONCURRENTLY` |
| MySQL      | sequence emulation via `dmg_sequences`, native spatial types          |
| SQLite     | sequence emulation, SpatiaLite, FTS5                                  |
| SQL Server | full-text search, partitioning, import via `SQLServerBulkCopy` ([ADR 0047](docs/adr/0047-mssql-vierter-dialekt-scoping.md)) |
| Oracle     | `SDO_GEOMETRY`, Oracle Text, bitmap indexes, partitioning, materialized views ([ADR 0052](docs/adr/0052-oracle-fuenfter-dialekt-scoping.md)) |

## Project Structure

```text
.
├── .github/workflows/             ← GitHub Actions: build, integration, demo/sample DB, release
├── CHANGELOG.md
├── Dockerfile                     ← multi-stage (deps, build, detekt, coverage, runtime, release-assets)
├── Makefile                       ← build/test gates per Dockerfile stage
├── README.md                      ← English main version (this document)
├── README.de.md                   ← German version
├── build.gradle.kts               ← root build config + module aggregation
├── settings.gradle.kts            ← Gradle multi-module declaration
├── gradle.properties              ← pinned dependency versions
├── config/                        ← detekt and semgrep configuration
├── hexagon/                       ← pure domain + ports (no driver dependencies)
│   ├── core/                      ← neutral schema model, diff core, validators
│   ├── ports-common/              ← cross-cutting port contracts
│   ├── ports-read/                ← read-side ports (DDL generation, reverse, capabilities)
│   ├── ports-write/               ← write-side ports (data import / transfer)
│   ├── ports-execute/             ← atomic-execution ports (preserve, lock contracts)
│   ├── ports/                     ← driver-registry port (DatabaseDriver, DatabaseDriverRegistry, PreGenerationValidator) + facade re-export of ports-{common,read,write,execute}
│   ├── application/               ← use-case orchestration + stage pipelines
│   └── profiling/                 ← perf measurement infrastructure
├── adapters/
│   ├── driven/                    ← outbound: driver-postgresql/-mysql/-sqlite (+ -profiling),
│   │                                formats + formats-parquet, integrations
│   │                                (Flyway/Liquibase/Django/Knex), persistence-jdbc,
│   │                                storage-file/-s3, streaming, text-icu,
│   │                                audit-logging, connection-config
│   └── driving/                   ← inbound: cli, mcp
├── examples/
│   ├── bi-demo/                   ← Compose demo for Parquet/S3/BI flows
│   └── sample-db/                 ← on-demand sample database harness
├── test/
│   ├── consumer-read-probe/       ← read-only consumer surface verification
│   ├── cross-dialect-matrix/      ← workstream × dialect × kind sweep + carve-out registry
│   ├── integration-postgresql/    ← Testcontainers PG live-DB tests
│   ├── integration-mysql/         ← Testcontainers MySQL live-DB tests
│   ├── integration-sqlite/        ← file-backed SQLite live-DB tests
│   ├── integration-mssql/         ← Testcontainers SQL Server live-DB tests
│   ├── integration-oracle/        ← Testcontainers Oracle live-DB tests
│   ├── integration-concurrency/   ← race-condition reproducers (sequence preserve, atomic locks)
│   ├── integration-integrations/  ← export integration contract tests
│   ├── integration-persistence-jdbc/ ← JDBC store + migration runner ITs
│   ├── integration-server-state/  ← MCP server state machine ITs
│   ├── integration-storage-s3/    ← S3-compatible artifact store ITs
│   ├── e2e-cli/                   ← end-to-end CLI + MCP harness scenarios
│   ├── test-images/               ← the container images, one place per dialect
│   ├── perf-data-path/            ← data-path throughput scales
│   └── perf-large-schema/         ← N = 100 / 1000 / 10000 perf scales
├── scripts/                       ← verify-doc-refs.sh, solid-suppression-gate.sh,
│                                    test-integration-docker.sh, kover utilities
├── ledger/                        ← suppression and quality ledgers
├── spec/                          ← normative specs (German): lastenheft, architecture,
│                                    design, cli-spec, neutral-model-spec,
│                                    ddl-generation-rules, mcp-server, schema-reference,
│                                    connection-config-spec
└── docs/
    ├── adr/                       ← Architecture Decision Records + index
    ├── planning/
    │   ├── open/                  ← trigger watch + open follow-ups
    │   ├── next/                  ← planned but not yet active
    │   ├── in-progress/           ← active roadmap + slice plans
    │   └── done/                  ← completed slices + closure notes
    └── user/                      ← user / operator facing (guide.md, releasing.md)
```

**Note:** the linked ADRs, slice plans and planning documents under
[`docs/`](docs/) and [`spec/`](spec/) are written in German. The
English README mirrors the structure and key facts; for deep-dive
content, consult [`README.de.md`](README.de.md) or the German source
documents.

## Documentation

Detailed documentation lives in [`docs/`](docs/) and
[`spec/`](spec/):

- [Documentation overview (German)](docs/user/README.md)
  - [Anwenderhandbuch](docs/user/anwenderhandbuch.md)
  - [Administrationshandbuch](docs/user/administrationshandbuch.md)
  - [Migrations-Leitfaden](docs/user/migrations-leitfaden.md)
  - [API-Referenz (CLI + MCP)](docs/user/api-referenz.md)
  - [Best-Practices-Leitfaden](docs/user/best-practices-leitfaden.md)
  - [Troubleshooting-Leitfaden](docs/user/troubleshooting-leitfaden.md)
- [Quick Start Guide (German)](docs/user/guide.md)
- [Architecture](spec/architecture.md)
- [Schema YAML reference](spec/schema-reference.md)
- [Neutral model specification](spec/neutral-model-spec.md)
- [CLI specification](spec/cli-spec.md)
- [MCP server](spec/mcp-server.md)
- [DDL generation rules](spec/ddl-generation-rules.md)
- [Connection and configuration specification](spec/connection-config-spec.md)
- [Roadmap](docs/planning/in-progress/roadmap.md)
- [Release guide](docs/user/releasing.md)
- [Requirements document (German)](spec/lastenheft-d-migrate.md)

## Contributing

Contributions are welcome! Please open an issue or a pull request on
[GitHub](https://github.com/pt9912/d-migrate).

1. Fork the repository
2. Create a feature branch off `main`
3. Write tests for your changes (≥ 90 % per-module Kover gate
   applies)
4. Make sure the Docker CI gates pass (`make ci`)
5. Submit a pull request against `main`

## License

This project is licensed under the [MIT License](LICENSE).
