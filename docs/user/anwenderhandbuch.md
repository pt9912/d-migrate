# Benutzerhandbuch: d-migrate

**Gültigkeitsbereich:** PostgreSQL, MySQL/MariaDB, SQLite, MS SQL Server, Oracle

Dieses Handbuch zeigt, wie Sie mit d-migrate Ihre Aufgaben erledigen — Schemata
beschreiben, Datenbanken aufbauen, Daten übertragen und Migrationen ausrollen.
Es ist nach Aufgaben gegliedert, nicht nach Funktionen. Die vollständige
Befehls- und Optionsreferenz finden Sie im [Anhang](#8-anhang).

> **Aufrufkonvention:** Die Beispiele verwenden das installierte Kommando
> `d-migrate`. Aus einem Quellcode-Build entspricht das
> `make run ARGS="…"` (nach einmaligem `make docker-build`).

## Inhalt

1. [Einleitung](#1-einleitung)
2. [Erste Schritte](#2-erste-schritte)
3. [Aufgaben](#3-aufgaben)
4. [Konfiguration](#4-konfiguration)
5. [Fehlerbehebung](#5-fehlerbehebung)
6. [Häufige Fragen (FAQ)](#6-häufige-fragen-faq)
7. [Glossar](#7-glossar)
8. [Anhang](#8-anhang)

---

## 1. Einleitung

### Zweck der Software

d-migrate überträgt Datenbankschemata und -inhalte zwischen verschiedenen
Datenbanksystemen. Sie beschreiben Ihr Schema einmal in einem
**neutralen, herstellerunabhängigen Format** und erzeugen daraus das passende
SQL für PostgreSQL, MySQL/MariaDB, SQLite, MS SQL Server oder Oracle. Daten lassen sich
exportieren, importieren und direkt von einer Datenbank in eine andere
übertragen.

### Zielgruppe dieses Handbuchs

Anwenderinnen und Anwender, die d-migrate über die Kommandozeile bedienen —
typischerweise Entwicklerinnen, Datenbank-Verantwortliche und Personen, die
eine Datenmigration durchführen. Vorausgesetzt wird Grundwissen über
Datenbanken und den Umgang mit einem Terminal; Kenntnisse über den internen
Aufbau von d-migrate sind **nicht** nötig.

Betrieb und Deployment werden im
[Administrationshandbuch](administrationshandbuch.md) behandelt, vollständige
Migrationsszenarien im [Migrations-Leitfaden](migrations-leitfaden.md). Wie Sie
d-migrate als MCP-Server bereitstellen, steht in
[Abschnitt 3.15](#315-d-migrate-als-mcp-server-für-ki-agenten-bereitstellen); das
MCP-Protokoll und der Tool-Katalog stehen in der
[API-Referenz](api-referenz.md).

### Voraussetzungen

- **Mit Docker (empfohlen):** eine funktionierende Docker-Installation. Kein
  JDK nötig.
- **Ohne Docker:** Java 21 oder neuer.
- Zugangsdaten (URL, Benutzer, Passwort) zu den beteiligten Datenbanken.

---

## 2. Erste Schritte

### 2.1 Installation

Der schnellste Weg führt über das fertige Container-Image. Stellen Sie sicher,
dass Docker läuft, und prüfen Sie die Installation:

```bash
docker run --rm ghcr.io/pt9912/d-migrate:latest --version
```

Damit Sie kürzere Befehle schreiben können, richten Sie einen Alias ein, der
das aktuelle Verzeichnis in den Container einhängt:

```bash
alias d-migrate='docker run --rm --user "$(id -u):$(id -g)" -v "$(pwd)":/work -w /work ghcr.io/pt9912/d-migrate:latest'
```

Alle weiteren Beispiele in diesem Handbuch verwenden den Befehl `d-migrate`.
Weitere Installationswege (Release-Download, Homebrew, Bauen aus dem Quellcode)
stehen im [Administrationshandbuch](administrationshandbuch.md#2-deployment).

> **Hinweis (Docker und Schreibrechte):** Das Image läuft als **non-root**
> Benutzer. Damit Befehle, die Dateien in Ihr Verzeichnis schreiben
> (`schema generate --output …`, `schema reverse --output …`, `data transfer` in
> Datei-Ziele), die Ausgabe mit Ihrer Benutzer-Kennung ablegen können, enthält
> der Alias oben `--user "$(id -u):$(id -g)"`. Ohne diesen Zusatz schlägt das
> Schreiben in ein eingehängtes Host-Verzeichnis mit „permission denied" fehl.
> Reine Lesebefehle (`schema validate`, `schema compare`) funktionieren auch ohne.

> **Hinweis (Docker und `localhost`):** Innerhalb des Containers verweist
> `localhost` auf den Container selbst, nicht auf Ihren Rechner. Läuft die
> Datenbank lokal auf dem Host, verwenden Sie in der URL
> `host.docker.internal` statt `localhost` (oder starten Sie d-migrate ohne
> Docker). Datenbanken im selben Docker-Netz sprechen Sie über ihren
> Service-Namen an.

### 2.2 Grundkonzept: das neutrale Modell

d-migrate arbeitet nie direkt „von Datenbank A nach Datenbank B". Stattdessen
gibt es eine **Zwischenform** — das neutrale Modell:

```
Quelle  ──►  Neutrales Modell (YAML)  ──►  Ziel
```

Sie beschreiben (oder lesen per Reverse Engineering) Ihr Schema in dieser
neutralen YAML-Form. Daraus erzeugt d-migrate das passende SQL für jedes
Zielsystem. Dadurch müssen Sie die Unterschiede der einzelnen Datenbanken nicht
selbst kennen — d-migrate übersetzt sie für Sie.

### 2.3 Schnelldurchlauf in fünf Minuten

Dieser Durchlauf erzeugt aus einer Schemabeschreibung lauffähiges SQL.

1. Legen Sie eine Datei `mein-schema.yaml` an:

   ```yaml
   schema_format: "1.0"
   name: "Webshop"
   version: "1.0.0"

   tables:
     customers:
       columns:
         id:
           type: identifier
           auto_increment: true
         email:
           type: text
           max_length: 254
           required: true
           unique: true
       primary_key: [id]
   ```

2. Prüfen Sie das Schema:

   ```bash
   d-migrate schema validate --source mein-schema.yaml
   ```

3. Erzeugen Sie PostgreSQL-SQL:

   ```bash
   d-migrate schema generate --source mein-schema.yaml --target postgresql
   ```

**Ergebnis:** Auf dem Bildschirm erscheint das `CREATE TABLE`-Statement für
PostgreSQL. Sie haben aus einer neutralen Beschreibung zielspezifisches SQL
erzeugt — ohne PostgreSQL-Syntax selbst schreiben zu müssen.

> Dies ist bewusst ein Minimal-Einstieg. Ein **vollständiges, realistisches
> Beispiel** — eine komplette Migration einer PostgreSQL-Datenbank nach MySQL —
> finden Sie in [3.13](#313-komplettbeispiel-eine-datenbank-von-postgresql-nach-mysql-migrieren).

### 2.4 So ist die Bedienung aufgebaut

Jeder Aufruf folgt demselben Muster:

```
d-migrate [globale Optionen] <Gruppe> <Befehl> [Befehlsoptionen]
```

- **Gruppen:** `schema` (Struktur), `data` (Inhalte), `export`
  (Migrationsdateien für Fremdwerkzeuge) und `mcp` (Server-Betrieb).
- **Hilfe:** `--help` funktioniert an jeder Stelle, z. B.
  `d-migrate schema generate --help`.
- **Quelle/Ziel angeben:** `--source` und `--target` akzeptieren je nach Befehl
  einen Dateipfad, eine Datenbank-URL oder eine benannte Verbindung (siehe
  [4.1](#41-verbindungen-benennen)); einige Befehle (z. B. `schema validate`)
  akzeptieren `-` für stdin, sodass Sie ein Schema hineinpipen können.
- **Ein- und Ausgabe:** Ergebnisse gehen nach „stdout", Meldungen und Fortschritt
  nach „stderr". So können Sie Ergebnisse weiterleiten (`… > datei`), ohne dass
  Statusmeldungen stören.
- **Erfolg erkennen:** Jeder Befehl liefert einen Rückgabewert (Exit-Code); `0`
  bedeutet Erfolg. Die vollständige Liste steht in
  [Anhang B](#anhang-b--exit-codes).

Wie es weitergeht, zeigt [Abschnitt 3](#3-aufgaben).

---

## 3. Aufgaben

Jede Aufgabe folgt demselben Aufbau: **Ziel**, **Voraussetzungen**,
**Vorgehen** (nummeriert), **Ergebnis** und **Hinweise**. Die vollständigen
Optionen jedes Befehls stehen in [Anhang A](#anhang-a--befehls--und-optionsreferenz).

### 3.1 Ein Schema beschreiben und prüfen

**Ziel:** Ein neues Datenbankschema in neutraler Form erstellen und auf Fehler
prüfen.

**Voraussetzungen:** Ein Texteditor.

**Vorgehen:**

1. Erstellen Sie eine YAML-Datei (z. B. `mein-schema.yaml`) mit Tabellen,
   Spalten und Schlüsseln. Ein vollständiges Beispiel:

   ```yaml
   schema_format: "1.0"
   name: "Webshop"
   version: "1.0.0"

   custom_types:
     order_status:
       kind: enum
       values: [pending, processing, shipped, delivered, cancelled]

   tables:
     customers:
       description: "Kundenstammdaten"
       columns:
         id:           { type: identifier, auto_increment: true }
         email:        { type: text, max_length: 254, required: true, unique: true }
         name:         { type: text, max_length: 100, required: true }
         created_at:   { type: datetime, timezone: true, default: current_timestamp }
       primary_key: [id]
       indices:
         - { name: idx_customers_email, columns: [email], type: btree }

     orders:
       description: "Bestellungen"
       columns:
         id:           { type: identifier, auto_increment: true }
         customer_id:  { type: integer, required: true, references: { table: customers, column: id, on_delete: restrict } }
         total:        { type: decimal, precision: 10, scale: 2 }
         status:       { type: enum, ref_type: order_status, default: "pending" }
         ordered_at:   { type: datetime, required: true }
       primary_key: [id]
   ```

   **Werte, die YAML als etwas anderes liest, in Anführungszeichen setzen.** YAML liest
   `ON`, `OFF`, `yes`, `no`, `true` und `false` ohne Anführungszeichen als Wahrheitswert. `010`
   ist eine Oktalzahl, `1.10` die Zahl `1.1`, und `~` steht für leer. Schreiben Sie solche Werte
   als `values: ["OFF", "ON"]` oder `version: "1.10"`. Ohne Anführungszeichen bricht d-migrate
   das Lesen ab und nennt Feld, gelesenen Wert und Abhilfe. Werte, die sich unverändert
   zurücklesen (`values: [1, 2]`, `version: 1.0`), bleiben erlaubt. Bis 1.12.2 wurden die
   übrigen still umgedeutet, aus `[OFF, ON]` wurde `'false', 'true'`.

2. Prüfen Sie das Schema:

   ```bash
   d-migrate schema validate --source mein-schema.yaml
   ```

**Ergebnis:** Bei einem gültigen Schema sehen Sie:

```
Validating schema 'Webshop' v1.0.0...

  Tables:      2 found
  Columns:     9 found
  Indices:     1 found
  Constraints: 0 found

Results:
  ✓ Validation passed

Validation passed: 0 warning(s)
```

Bei einem Fehler — etwa wenn ein Fremdschlüssel auf eine nicht existierende
Tabelle zeigt — nennt d-migrate Code und Stelle und beendet mit Exit 3:

```
Results:
  ✗ Error [E002]: Foreign key references non-existent table 'payments'
    → tables.orders.columns.customer_id.references.table

Validation failed: 1 error(s), 0 warning(s)
```

**Hinweise:**

- Verfügbare Spaltentypen stehen in [Anhang C](#anhang-c--neutrales-typsystem).
- Die **vollständige** Element-Referenz — Tabellen, Spalten-Attribute, Indizes,
  Constraints, Partitionierung, Custom Types, Views, Trigger, Routinen,
  Sequenzen und Spatial-Typen — steht in
  [Anhang F](#anhang-f--schema-referenz).
- Findet d-migrate einen Fehler, nennt es einen Code (z. B. `E002`) und den Pfad
  zur fehlerhaften Stelle. Die Codes sind in
  [Anhang D](#anhang-d--fehler--und-warnungscodes) erklärt.
- Für maschinenlesbare Ausgabe stellen Sie `--output-format json` voran.

### 3.2 SQL für eine Zieldatenbank erzeugen

**Ziel:** Aus dem neutralen Schema ein `CREATE`-Skript für eine bestimmte
Datenbank erzeugen.

**Voraussetzungen:** Ein geprüftes Schema (siehe [3.1](#31-ein-schema-beschreiben-und-prüfen)).

**Vorgehen:**

1. Erzeugen Sie das SQL und schreiben Sie es in eine Datei:

   ```bash
   d-migrate schema generate --source mein-schema.yaml --target postgresql \
       --output schema.sql
   ```

   Für `--target` sind `postgresql`, `mysql`, `sqlite`, `mssql` und `oracle` möglich.

2. Optional: Erzeugen Sie zusätzlich ein Rücknahme-Skript:

   ```bash
   d-migrate schema generate --source mein-schema.yaml --target postgresql \
       --output schema.sql --generate-rollback
   ```

3. Optional: **reproduzierbare** Ausgabe ohne Laufzeit-Timestamps in DDL und
   Report (z. B. für Diffs/Reviews):

   ```bash
   d-migrate schema generate --source mein-schema.yaml --target postgresql \
       --output schema.sql --deterministic
   ```

**Ergebnis:** Es entstehen `schema.sql` (das `CREATE`-Skript) und
`schema.report.yaml` (ein Bericht über vorgenommene Übersetzungen). Mit
`--generate-rollback` zusätzlich `schema.rollback.sql` mit den passenden
`DROP`-Anweisungen. Ein Auszug aus `schema.sql` (PostgreSQL):

```sql
CREATE TABLE "customers" (
    "id" SERIAL,
    "email" VARCHAR(254) NOT NULL UNIQUE,
    "name" VARCHAR(100) NOT NULL,
    "created_at" TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY ("id")
);
```

**Hinweise:**

- Lassen Sie `--output` weg, erscheint das SQL direkt auf dem Bildschirm.
- Enthält Ihr Schema Trigger oder Funktionen und Sie möchten erst Daten laden,
  bevor diese aktiv werden, teilen Sie die Ausgabe mit `--split pre-post` (siehe
  [3.7, Hinweise](#37-daten-in-eine-datenbank-laden-import)). Das stellt Fremdschlüssel
  auf PostgreSQL/SQL Server/Oracle automatisch zurück (`ALTER TABLE` nach allen
  Tabellen statt inline in `CREATE TABLE`) — unabhängig davon können Sie das mit
  `--inline-foreign-keys always`/`never` auch losgelöst vom Split-Modus erzwingen
  (Default `auto`, folgt `--split` wie bisher). Auf MySQL/SQLite gibt es keine
  zurückgestellte Form; `never` bricht dort ab.
- **Soll das DDL in einem anderen PostgreSQL-Schema als `public` landen?**
  Setzen Sie `ddl.postgresql.default_schema: <name>` in der
  Konfigurationsdatei. Jede Tabelle, View, Funktion, Prozedur, jedes
  Aggregat, jede Sequenz und jeder Custom Type entsteht dann als
  `"<name>"."..."`, samt aller Referenzen darauf (Fremdschlüssel,
  Sequenz-Defaults, ENUM-Spaltentypen, Trigger-Zieltabellen). Kein
  CLI-Flag — der Wert beschreibt das Ziel, nicht den einzelnen Aufruf. Ohne
  den Schlüssel bleibt es unqualifiziert wie bisher (PostgreSQLs eigener
  Server-Default `public` greift). Gilt nur für `schema generate`, nicht
  für `schema migrate`.
- Wenn der Bericht Codes wie `E056` (Sequenzen) oder Warnungen enthält, sehen
  Sie in [3.12](#312-sequenzenautowerte-korrekt-mitnehmen) bzw.
  [Anhang D](#anhang-d--fehler--und-warnungscodes) nach.
- **Array-Spalten auf MySQL oder SQLite?** Beide Ziele haben keinen
  Array-Typ. Die Spalte entsteht dort als `JSON` (MySQL) bzw. `TEXT`
  (SQLite), und der Bericht nennt sie mit `W162`. Ein späteres
  `schema reverse` des Ziels liest `json` bzw. `text` zurück — die Elementart
  steht dann nirgends mehr. Behalten Sie die neutrale Schemadatei als Quelle
  (siehe [Anhang C](#anhang-c--neutrales-typsystem)).

#### Ihre LIST-Partitionierung kennt das Ziel nicht

SQL Server partitioniert ausschließlich nach Bereichen. Eine Tabelle, die nach
Wertemengen partitioniert ist (`list`), entsteht dort deshalb **unpartitioniert**,
und der Bericht sagt das mit `E055`. Oft lässt sie sich trotzdem übertragen —
nämlich dann, wenn die Wertemengen sich sortieren lassen, ohne sich zu
überschneiden: aus `(1,2)` und `(5,6)` werden die Grenzen `3` und `7`.

Welche Menge welcher Grenze entspricht, sagen Sie; geraten wird nichts.

1. Erzeugen Sie einmal **ohne** Overlay. Die `W157`-Meldung nennt den
   Fingerabdruck, an den zu binden ist, und die Felder, die ein Eintrag braucht.

2. Schreiben Sie die Datei — je Partition ein Eintrag mit ihrer Wertemenge und
   der Obergrenze, die sie ablösen soll (`overlayHash` zunächst weglassen, der
   nächste Lauf nennt ihn):

   ```json
   {
     "formatVersion": "migration-overlay.v2",
     "overlayKind": "partition-mapping",
     "schemaFingerprint": "a1b2…",
     "dialect": "mssql",
     "entries": [
       { "kind": "partition-mapping", "id": "w", "table": "sales",
         "sourcePartition": "p_west", "values": ["1", "2"], "rangeUpperBound": "3" },
       { "kind": "partition-mapping", "id": "e", "table": "sales",
         "sourcePartition": "p_east", "values": ["5", "6"], "rangeUpperBound": "7" }
     ],
     "createdAt": "2026-09-08T10:00:00Z",
     "createdByVersion": "handgeschrieben"
   }
   ```

3. Erzeugen Sie erneut, mit der Datei:

   ```bash
   d-migrate schema generate --source mein-schema.yaml --target mssql \
       --output schema.sql --migration-overlay partitions.json
   ```

**Was Sie erwarten können:** gültiges RANGE-DDL statt `E055` — und eine
Partition mehr, als Ihr Schema Wertemengen hat. Das ist kein Versehen: alles
oberhalb der letzten Grenze braucht in einer Bereichspartitionierung eine
Partition, während die Wertemengen solche Zeilen zurückgewiesen hätten. `W156`
sagt es Ihnen. Wenn die Tabelle diese Zeilen weiterhin ablehnen soll, ergänzen
Sie eine CHECK-Bedingung.

Eine Zuordnung, die Zeilen falsch einsortieren würde — überlappende Mengen,
eine Grenze, die in die nächste Menge reicht, eine Partition, die Sie
übergangen haben —, wird **abgelehnt** (Exit 2) und benannt. Es gibt keinen
stillen Rückfall auf „dann eben unpartitioniert".

**Geben Sie dieselbe Datei auch beim Migrieren mit.** `schema migrate` kennt
`--migration-overlay` ebenfalls. Ohne sie beschreiben Ihr Schema und die
Datenbank dieselbe Tabelle verschieden — Ihres nach Wertemengen, die Datenbank
nach Bereichen —, und jeder Lauf hinterlässt dieselbe Warnung mit dem Rat, die
Tabelle von Hand neu zu bauen. Der Rat wäre falsch: die Tabelle ist genau
richtig.

### 3.3 Eine bestehende Datenbank übernehmen (Reverse Engineering)

**Ziel:** Aus einer vorhandenen Datenbank ein neutrales Schema erzeugen, um es
weiterzuverwenden oder auf eine andere Datenbank zu übertragen.

**Voraussetzungen:** Zugang zur Quelldatenbank (URL, Benutzer, Passwort) mit
Leserechten auf die Tabellen und den Systemkatalog der Datenbank.

**Vorgehen:**

1. Lesen Sie die Datenbank aus und schreiben Sie das Schema in eine Datei:

   ```bash
   d-migrate schema reverse --source postgresql://user@localhost/mydb \
       --output reversed-schema.yaml --include-all
   ```

   Statt `--include-all` lassen sich Objekttypen gezielt wählen, und der
   Schemaname/-version überschreiben:

   ```bash
   d-migrate schema reverse --source postgresql://user@localhost/mydb \
       --output reversed-schema.yaml \
       --include-views --include-triggers --include-functions --include-procedures \
       --name Webshop --version 2.0.0
   ```

**Ergebnis:** `reversed-schema.yaml` enthält das neutrale Schema. Reverse-Schemas
tragen einen technischen Namen (Präfix `__dmigrate_reverse__:`) und die Version
`0.0.0-reverse` — so bleiben sie auch ohne Sidecar als reverse-generiert
erkennbar. Auszug aus einem PostgreSQL-Reverse mit Tabelle, Function, View und
Trigger (`--include-all`):

```yaml
schema_format: 1.0
name: __dmigrate_reverse__:postgresql:database=demo;schema=public
version: 0.0.0-reverse
tables:
  customers:
    columns:
      email:
        type: text
        max_length: 254
        required: true
        unique: true
      id:
        type: identifier
        auto_increment: true
        required: true
      name:
        type: text
        max_length: 100
    primary_key:
    - id
functions:
  touch_name():
    returns:
      type: trigger
    language: PLPGSQL
    deterministic: false
    body: ' BEGIN NEW.name = trim(NEW.name); RETURN NEW; END; '
    source_dialect: postgresql
    security: invoker
views:
  active_customers:
    query: |2-
       SELECT id, email FROM customers WHERE name IS NOT NULL;
    # columns / dependencies gekürzt
    source_dialect: postgresql
triggers:
  customers::trg_touch_name:           # kanonischer Key: table::name
    table: customers
    event: update
    timing: before
    body: EXECUTE FUNCTION touch_name()
    dependencies:
      functions:
      - touch_name
    source_dialect: postgresql
```

**Hinweise:**

- **Wichtig:** Ohne `--include-all` werden **nur Tabellen** erfasst. Wollen Sie
  Views, Trigger oder Routinen einzeln, verwenden Sie `--include-views`,
  `--include-procedures`, `--include-functions` bzw. `--include-triggers`.
- Mit `--name` und `--version` können Sie Name und Version im erzeugten Schema
  überschreiben.
- Sequenz-Hilfsobjekte, die d-migrate selbst angelegt hat, werden automatisch
  erkannt und zurückübersetzt (siehe [3.12](#312-sequenzenautowerte-korrekt-mitnehmen)).
- **Namen von SQLite-Constraints:** SQLite führt sie nicht im Katalog, sondern
  nur im gespeicherten `CREATE TABLE`-Text — von dort liest d-migrate sie. Wo
  kein Name steht, bildet es einen aus Tabelle und Spalten
  (`fk_bestellung_kunde_id`, `uq_kunde_code_region`). **Ein gebildeter Name**
  kommt im gelesenen Schema nur einmal vor: er weicht jedem anderen — echten
  wie gebildeten — mit einem Zähler aus, und zwei Reverses **derselben**
  Datenbank liefern dieselben Namen. Ändert sich das Schema (eine Tabelle
  kommt dazu, eine andere Auswahl wird gelesen), kann sich ein solcher Zähler
  verschieben. **Ein Name aus dem Text bleibt, wie er dasteht** — auch wenn
  zwei Tabellen denselben tragen: SQLite erlaubt das, und d-migrate benennt
  hier nicht um. Das Ziel kann ihn dann ablehnen (PostgreSQL und SQL Server
  verlangen Constraint-Namen schemaweit eindeutig). Bis dahin hieß jeder
  Fremdschlüssel jeder Tabelle `fk_0`, und genau daran scheiterte die erzeugte
  DDL. **Folge:** ein Reverse derselben SQLite-Datenbank liefert jetzt andere
  Constraint-Namen als früher; ein Vergleich gegen eine ältere Reverse-Datei
  kann sie melden.
- **Was der Bericht über verlorene Genauigkeit sagt.** Manche Typen haben im
  neutralen Modell keine genaue Entsprechung; der Reverse nimmt dann die
  nächstliegende und **sagt es**:
  - `numeric`/`NUMERIC` **ohne** Präzision wird `float` — auf PostgreSQL mit
    `R404`, auf SQLite mit `R221`. Aus exakter Dezimalarithmetik wird binäre
    Gleitkommarechnung. Geben Sie Präzision und Skala an der Quellspalte an,
    oder tragen Sie sie in der Schemadatei nach.
  - Oracles `NUMBER` ohne Angabe wird `decimal(38,10)` (`R371`): mehr als zehn
    Nachkomma- und mehr als 28 Vorkommastellen gehen auf dem Rückweg verloren.
  - Eine `smallint`-Spalte mit `GENERATED ALWAYS AS IDENTITY` liest als
    `identifier` (`R406`). Das Modell führt eine Erzeugungsangabe nur für
    `integer` und `bigint`; `identifier` rendert als `SERIAL`, und `SERIAL`
    **nimmt** einen ausdrücklich gesetzten Wert an — die Zusicherung `ALWAYS`
    geht damit verloren. Betroffen ist auch PostgreSQL gegen PostgreSQL. Eine
    Breite höher (`integer`) bleibt der Modus erhalten; `BY DEFAULT` verliert
    nichts und meldet deshalb nichts.
  - Eine PostgreSQL-`json`-Spalte kommt als neutrales `json` und entsteht auf
    dem Rückweg als `jsonb` (`R402`). Dabei ändert sich der **gespeicherte
    Text**: `jsonb` normalisiert, verwirft doppelte Schlüssel, ordnet die
    Schlüssel um und entfernt bedeutungslosen Leerraum. Kommt es Ihnen auf den
    genauen Text an, halten Sie die Spalte als Text. `jsonb` selbst verliert
    nichts.
  - Ein Typ, für den es keinen neutralen gibt, wird `text` und bekommt `R301`
    — das gilt auch für die **Elementart eines Arrays** (`date[]` kommt als
    `array` mit `element_type: text` zurück) und für ein **Feld eines
    zusammengesetzten Typs**.
- **SQLite-64-bit-Autowerte:** SQLites `AUTOINCREMENT`-Primärschlüssel ist 64-bit,
  wird aber standardmäßig als 32-bit-`identifier` zurückübersetzt (bei einem Transfer
  nach PostgreSQL/MySQL sonst `SERIAL`/`INT`). Brauchen Sie den vollen 64-bit-Bereich,
  ergänzen Sie `--sqlite-autoincrement-width 64` (auch bei `data transfer`) — dann
  entsteht `biginteger` mit Identity (Ziel `BIGSERIAL`/`BIGINT`). Alternativ dauerhaft
  über die Konfiguration (`reverse.sqlite.autoincrement_width: 64` in `.d-migrate.yaml`).
- **`AUTO_INCREMENT` als IDENTITY lesen:** MySQL speichert nicht, ob eine
  `BIGINT AUTO_INCREMENT`-Spalte als `SERIAL` oder als IDENTITY gemeint war.
  Standardmäßig liest d-migrate sie als `serial` (`legacy_serial_syntax`,
  PostgreSQL erzeugt daraus `BIGSERIAL`). Soll daraus eine IDENTITY-Spalte
  werden — etwa weil das PostgreSQL-Gegenstück eine ist —, ergänzen Sie
  `--mysql-autoincrement-syntax identity`; der Report bestätigt das mit `R205`.
  Für SQLite gilt dasselbe mit `--sqlite-autoincrement-syntax identity`, aber
  nur zusammen mit `--sqlite-autoincrement-width 64`. Damit auch `schema compare`
  mit `db:`-Operanden und der MCP-Server so lesen, tragen Sie es in die
  Konfiguration ein (`reverse.mysql.autoincrement_syntax: identity` bzw.
  `reverse.sqlite.autoincrement_syntax: identity`). Der MCP-Server bestätigt
  sie im Reverse-Report, den seine Lese-Jobs neben dem Ergebnis ablegen. Ein
  Tippfehler im Wert (`identiy`) bricht den Lauf mit Exit 7 ab, `mcp serve`
  startet dann nicht.
- **`schema migrate` gegen MySQL und `generation: identity` ohne
  `legacy_serial_syntax`:** Für eine `BIGINT AUTO_INCREMENT`-Spalte plant
  `schema migrate` dann ein `ALTER TABLE … MODIFY COLUMN … AUTO_INCREMENT`,
  das die Spalte nicht ändert. Das hat zwei Gründe. `schema migrate` liest die
  Datenbank ohne die Präferenz, also mit dem Flag. Und es wertet das Flag auch
  gegen MySQL, obwohl MySQL aus beiden Formen dieselbe Spalte erzeugt.
  - **Soll ist eine mit `identity` zurückgelesene Datei:** Lesen Sie die Datei
    für diesen Weg ohne `identity` zurück; der Plan ist dann leer.
  - **Soll ist handgeschrieben:** Die Präferenz ändert daran nichts, der Plan
    enthält die Operation mit und ohne Deklaration. Setzen Sie das Soll nur
    gegen MySQL ein, tragen Sie `legacy_serial_syntax: true` an der Spalte
    ein; der Plan ist dann leer. MySQL erzeugt aus beiden Formen dieselbe
    Spalte — PostgreSQL erzeugt aus dem Flag allerdings `BIGSERIAL`.

#### Ihre Partitionsnamen gehen beim Auslesen verloren

SQL Server nummeriert Partitionen — die Namen, die Sie vergeben haben, stehen
nicht in der Datenbank. Der Reverse vergibt deshalb `p1`, `p2`, … in
Grenzreihenfolge und sagt das mit `R346`. Wenn Sie die ursprünglichen Namen
brauchen (etwa weil das Soll-Schema sie führt), steuern Sie sie bei — geraten
wird nichts.

1. Lesen Sie einmal **ohne** Overlay. Die `R346`-Meldung nennt den
   Fingerabdruck, an den zu binden ist:

   ```
   INFO [R346] events: SQL Server numbers partitions; … To supply the missing
   partition identity, write a `partition-mapping` overlay bound to
   schemaFingerprint `a1b2…` with one entry per partition (…).
   ```

2. Schreiben Sie die Datei. `targetPartition` ist der Bezeichner, den der
   Reverse vergeben hat, `sourcePartition` der Name, den die Partition tragen
   soll. `overlayHash` lassen Sie zunächst weg — Schritt 3 nennt ihn Ihnen:

   ```json
   {
     "formatVersion": "migration-overlay.v2",
     "overlayKind": "partition-mapping",
     "schemaFingerprint": "a1b2…",
     "dialect": "mssql",
     "entries": [
       { "kind": "partition-mapping", "id": "e1", "table": "events",
         "sourcePartition": "p_before_100", "targetPartition": "p1" },
       { "kind": "partition-mapping", "id": "e2", "table": "events",
         "sourcePartition": "p_100_200", "targetPartition": "p2" }
     ],
     "createdAt": "2026-09-08T10:00:00Z",
     "createdByVersion": "handgeschrieben"
   }
   ```

3. Lesen Sie erneut, diesmal mit der Datei:

   ```bash
   d-migrate schema reverse --source mssql://user@host/db \
       --output reversed-schema.yaml --migration-overlay partitions.json
   ```

   Beim ersten Mal lehnt d-migrate ab und nennt dabei die Prüfsumme des
   Dokuments:

   ```
   [OVERLAY_HASH_MISSING] overlayHash is required; the canonical hash of this
   document is '9f86d0…'
   ```

   Tragen Sie den Wert als `"overlayHash": "9f86d0…"` nach und rufen Sie den
   Befehl erneut auf. Die Prüfsumme ist kein Geheimnis, sondern eine
   Inhaltssumme: sie hält fest, welche Fassung des Dokuments gemeint war.
   Ändern Sie später einen Eintrag, meldet der nächste Lauf dieselbe
   Abweichung — wieder mit dem dann gültigen Wert.

**Was Sie erwarten können:** die Partitionen tragen Ihre Namen, und `R346`
verstummt für jede Tabelle, die das Overlay **vollständig** benennt. Eine halb
benannte behält die Meldung — dort stehen weiterhin geratene Namen.

Passt der Fingerabdruck nicht mehr (das Schema hat sich geändert), bricht der
Lauf mit Exit 2 ab und nennt den Grund, statt stillschweigend falsche Namen zu
setzen. Lesen Sie dann erneut ohne Overlay und übernehmen Sie den neuen
Fingerabdruck aus der Meldung.

### 3.4 Zwei Schemastände vergleichen

**Ziel:** Herausfinden, worin sich zwei Schemata unterscheiden — zwei Dateien,
oder eine Datei gegen eine laufende Datenbank.

**Voraussetzungen:** Zwei Vergleichsoperanden (Dateien und/oder Datenbanken).

**Vorgehen:**

1. Vergleichen Sie die beiden Stände:

   ```bash
   d-migrate schema compare --source mein-schema.yaml --target mein-schema-v2.yaml
   ```

   Statt eines Dateipfads können Sie auch eine Datenbank angeben, z. B.
   `--target db:postgresql://user@localhost/mydb`.

**Ergebnis:** Eine Auflistung der Unterschiede. Der Rückgabewert (Exit-Code) ist
`0`, wenn es keine Unterschiede gibt, und `1`, wenn welche gefunden wurden —
nützlich in Skripten.

**Hinweise:**

- Für eine maschinenlesbare Differenz: `d-migrate --output-format json schema
  compare … --output diff.json`.
- **Sie vergleichen zwei zurückgelesene Schemata aus verschiedenen
  Datenbanksystemen?** Dann meldet der Vergleich nicht, was nur die
  Schreibweise des jeweiligen Systems ist: bei CHECK-Ausdrücken und
  Index-Bedingungen Anführungszeichen um Namen, Leerraum, überflüssige
  Klammern und Casts, die an einem Vergleich nur den Typ der Spalte
  wiederholen (`(status)::text = 'x'::text` gegen `status = 'x'`); beim Rumpf
  einer Sicht Anführungszeichen, Leerraum und abschließende Semikola. Was die
  Datenbank selbst vergibt, zählt ebenfalls nicht: der Name der Sequenz hinter
  einer Identity-Spalte, sobald eine Seite aus PostgreSQL oder Oracle stammt.
  Woher eine Seite stammt, liest d-migrate aus der Markierung, die
  `schema reverse` in `name` und `version` schreibt — lassen Sie beide Felder
  deshalb unverändert.
- **Eine IDENTITY-Spalte aus PostgreSQL erscheint gegen MySQL als geändert
  (`legacy_serial_syntax`)?** Der MySQL-Reverse liest `BIGINT AUTO_INCREMENT`
  standardmäßig als `serial`. Lesen Sie die MySQL-Seite mit
  `--mysql-autoincrement-syntax identity` (bzw. über
  `reverse.mysql.autoincrement_syntax: identity`, das auch `db:`-Operanden
  sehen) — dann entfällt der Unterschied. Unterscheidet sich zusätzlich der
  Modus (`always` gegen `by_default`), bleibt der gemeldet (siehe unten).
- **Eine IDENTITY-Spalte aus SQL Server erscheint gegen andere Dialekte als
  geändert?** Der SQL-Server-Reverse liest `int IDENTITY(1,1)` als `integer`
  mit `generation: identity` (Modus `always`) — dieselbe Lesart wie bei
  `bigint`. Die Gegenseite schreibt dieselbe Spalte häufig als
  `identifier` mit `auto_increment`: das ist **dieselbe** Spalte in zwei
  Schreibweisen, und `schema compare` meldet sie als Typ- und
  Erzeugungsänderung, weil es keine Zielseite hat, an der es die Schreibweise
  ausgleichen könnte. Zusätzlich meldet jedes Ziel, das `ALWAYS` nicht
  ausdrücken kann (MySQL, SQLite), beim Erzeugen `W163`. Prüfen Sie, ob die
  Spalte auf beiden Seiten dieselbe ist — dann ist der Fund ein
  Schreibweise-Unterschied und kein Schema-Unterschied.
- **Ein `CHECK` mit Werteliste gilt als gleich, wenn die Werte gleich sind.**
  PostgreSQL gibt `status IN ('A','B')` als `(status = ANY (ARRAY['A'::text,
  'B'::text]))` zurück, SQL Server als umsortierte Kette `status='B' OR
  status='A'`. Zählen beide Seiten für dieselbe Spalte dieselben Werte auf, meldet
  `schema compare` nichts, gleich in welcher Reihenfolge. Ein anderer Wert, ein
  fehlender oder ein zusätzlicher bleibt ein Fund. Das gilt auch an einer Spalte mit
  `max_length`, die PostgreSQL als `varchar` führt und als `(spalte)::text = ANY
  ((ARRAY[…])::text[])` zurückgibt. An einer `char`-Spalte vergleicht PostgreSQL mit
  Auffüllen; dort meldet `schema compare` den Unterschied weiter. Schreiben Sie eine
  Werteliste am besten gar nicht als rohen `CHECK`, sondern als `type: enum, values:
  [...]`: Dann vergleicht d-migrate den Wertevorrat und nicht SQL-Text.
- **Was trotzdem gemeldet wird:** eine anders formulierte Bedingung, die keine
  reine Werteliste ist (etwa umgestellte `AND`-Glieder oder `NOT IN`), die Groß-
  und Kleinschreibung von Schlüsselwörtern (`like` gegen `LIKE`), ein Cast an
  einer Textspalte ohne Länge (`(name)::text` bei `varchar` ohne Länge — der
  Reverse kann sie nicht von `text` unterscheiden) und der Cast einer
  Dezimalzahl an einer Gleitkommaspalte (`x > (0.5)::double precision`, auch
  bei `real`). Der Identity-Modus bleibt ein Unterschied, wo ein System nur
  eine Form kennt: SQL Server kennt kein `BY DEFAULT` und liest solche
  Spalten als `always`; MySQL (`BIGINT AUTO_INCREMENT`) und SQLite (nur mit
  der Breite `64`, sonst entsteht `identifier`) lesen ihre Autowert-Spalten
  als `by_default`, auch wenn das Gegenstück `always` sagt — beim Erzeugen
  gegen MySQL oder SQLite sagt `W163` das vorher
  ([3.12](#312-sequenzenautowerte-korrekt-mitnehmen)). Enthält ein Ausdruck
  einen Kommentar, Dollar-Quoting oder einen Backslash, vergleicht d-migrate
  ihn wortgleich.
- **Über MCP gilt dasselbe:** `schema_compare` und der Job
  `schema_compare_start` vergleichen wie die CLI. Der Job legt sein Ergebnis
  als Artefakt der Art `COMPARE` ab (`status`, `summary`, alle `findings`);
  dasselbe Artefakt nennt `schema_compare` in `diffArtifactRef`, wenn die
  Antwort nicht alle Funde trägt. Die Präferenz `serial`/`identity` liest der
  MCP-Server einmal beim Start aus seiner Konfigurationsdatei; vergleicht der
  Job eine Verbindung, legt er zusätzlich deren Reverse-Report ab (Art
  `REVERSE_REPORT`; `artifact_list` mit `kind: REVERSE_REPORT` findet alle).
  Bei einem hochgeladenen Schema zählt, womit die Datei erzeugt wurde.
- **Eine Änderung am Berechnungsausdruck einer `computed`-Spalte kann der
  Vergleich nicht immer sehen.** Ohne Herkunfts-Overlay oder Server-Sandkasten
  ist die Frage unentscheidbar — der Vergleich meldet dann bewusst **keinen**
  Unterschied (ein Fehlalarm könnte auf `schema migrate` eine teure
  Tabellen-Neuschreibung auslösen), sagt die offene Frage aber als `W137` im
  `diagnostics`-Feld (bzw. im Plain-Modus auf `stderr` und unter einer eigenen
  „Diagnostics:"-Sektion) — auch dann, wenn der Status sonst `identical` ist.
- Alle Exit-Codes stehen in [Anhang B](#anhang-b--exit-codes).

### 3.5 Eine Schemaänderung ausrollen und zurücknehmen

**Ziel:** Eine bestehende Datenbank an einen geänderten Schemastand angleichen —
und die Änderung bei Bedarf rückgängig machen. Anders als
[3.2](#32-sql-für-eine-zieldatenbank-erzeugen) (komplettes Neu-Erzeugen)
überträgt dieser Weg nur die **Unterschiede**.

**Voraussetzungen:** Ein Soll-Schema als Datei und Zugang zur Zieldatenbank. Für
das Ausführen brauchen Sie Schreibrechte auf der Datenbank.

**Vorgehen:**

1. Sehen Sie sich zuerst gefahrlos an, was passieren würde (Trockenlauf):

   ```bash
   d-migrate schema migrate --source desired.yaml --target db:staging \
       --output up.sql --report plan.yaml --dry-run
   ```

2. Prüfen Sie `plan.yaml` (Risiken) und `up.sql` (die geplanten Anweisungen).
   Beispiel — das Soll-Schema fügt der Tabelle `customers` die Spalte `name`
   hinzu:

   ```sql
   -- up.sql
   ALTER TABLE "customers" ADD COLUMN "name" VARCHAR(100) NOT NULL;
   ```

   ```yaml
   # plan.yaml (Auszug)
   status: ok
   exitCode: 0
   dialect: POSTGRESQL
   summary:
     operationsTotal: 1
     statementsTotal: 1
     destructiveCount: 0
     manualActionCount: 0
     planFullyRollbackable: true
     planRequiresExclusiveAccess: true
   blockers: []
   diagnostics: []
   ```

3. Führen Sie die Migration aus. Ein Bericht ist dabei **Pflicht** (Nachweis):

   ```bash
   d-migrate schema migrate --source desired.yaml --target db:staging \
       --execute --report plan.yaml --generate-rollback --rollback-output down.sql
   ```

4. Müssen Sie die Änderung zurücknehmen, führen Sie das erzeugte Rücknahme-Skript
   aus:

   ```bash
   d-migrate schema rollback --source down.sql --target db:staging --execute
   ```

   Ist das Down-Artefakt bewusst nur **teilweise** (z. B. weil einzelne
   Operationen nicht reversibel sind), verlangt der Lauf zusätzlich
   `--allow-partial-rollback`:

   ```bash
   d-migrate schema rollback --source down.sql --target db:staging \
       --execute --allow-partial-rollback
   ```

**Ergebnis:** Die Datenbank entspricht nach Schritt 3 dem Soll-Schema. Das
Rücknahme-Skript `down.sql` bringt sie bei Bedarf wieder in den vorherigen
Zustand.

**Hinweise:**

- **Schutz vor Datenverlust:** Operationen, die Daten löschen könnten (z. B.
  Spalte entfernen), werden ohne `--allow-destructive` **blockiert** (Exit 8).
  Prüfen Sie solche Fälle bewusst, bevor Sie das Flag setzen.
- Vor dem Rollback prüft d-migrate, ob die Datenbank noch im erwarteten Zustand
  ist; bei Abweichung bricht es ab (Exit 8), statt blind etwas zu zerstören.
- Bei `file:`-Ziel (Datei-gegen-Datei) müssen Sie `--dialect` angeben, und
  `--execute` ist nicht möglich.
- **Oracle, bestehende Spalte zur Auto-Schlüsselspalte machen:** Oracle kann
  das nicht per `ALTER`; d-migrate baut die Tabelle dafür neu (anlegen,
  kopieren, alte löschen, umbenennen). Vorhandene Schlüsselwerte und Daten
  überleben, der Zähler steht danach über dem größten davon, und Indizes,
  Constraints sowie eingehende Fremdschlüssel kommen zurück. Der Lauf gilt
  aber als destruktiv (`--allow-destructive` nötig) und die Tabelle ist
  kurzzeitig nicht vorhanden — planen Sie ihn wie eine Wartung, nicht wie
  eine beiläufige Änderung.

**Weitere Optionen — jeweils mit Beispiel:**

```bash
# Nur Plan/Report ansehen (kein SQL), als YAML, plus signiertes Plan-Artefakt
d-migrate schema migrate --source desired.yaml --target db:staging \
    --plan-only --report-format yaml --report plan.yaml --plan-artefact plan.v1.json

# Datei-gegen-Datei (Ziel ist eine Schema-Datei) — --dialect Pflicht, kein --execute
d-migrate schema migrate --source desired.yaml --target file:current.yaml \
    --dialect postgresql --output up.sql --report plan.yaml

# Umbenennen statt Drop+Create (erhält Daten) — inline …
d-migrate schema migrate --source desired.yaml --target db:staging --report plan.yaml \
    --rename-table kunden:customers --rename-column customers.mail:customers.email
# … oder artefaktstabil per Overlay-Datei
d-migrate schema migrate --source desired.yaml --target db:staging --report plan.yaml \
    --migration-overlay rename-overlay.json

# Destruktive Operationen bewusst zulassen (z. B. Spalte entfernen)
d-migrate schema migrate --source desired.yaml --target db:staging \
    --execute --report plan.yaml --allow-destructive

# PostgreSQL-Extension-Prerequisites rendern lassen (z. B. PostGIS)
d-migrate schema migrate --source desired.yaml --target db:staging \
    --execute --report plan.yaml --allow-extension-install

# Sequenz-Laufwert erhalten: SQLite-Opt-in + Lock-Budget (Atomic-Preserve)
d-migrate schema migrate --source desired.yaml --target db:staging \
    --execute --report plan.yaml \
    --sqlite-named-sequences helper_table --lock-timeout-ms 15000

# Trigger-Replace mit Sichtbarkeitslücke hart blocken statt nur warnen
d-migrate schema migrate --source desired.yaml --target db:staging \
    --report plan.yaml --strict-gap-operations

# Routine-Capability übersteuern und Routine-Bodies im Report sichtbar machen (UNSAFE)
d-migrate schema migrate --source desired.yaml --target db:staging --report plan.yaml \
    --routine-capability "function:enabled=true" --debug-body

# PostgreSQL: Index auf einer großen, benutzten Tabelle anlegen, ohne Schreibzugriffe
# zu sperren
d-migrate schema migrate --source desired.yaml --target db:staging \
    --execute --report plan.yaml --pg-concurrent-indexes
```

**Index ohne Schreibsperre (nur PostgreSQL).** Ein Index auf einer großen,
benutzten Tabelle sperrt sie normalerweise gegen Schreibzugriffe, solange er
gebaut wird. `--pg-concurrent-indexes` legt ihn stattdessen mit `CONCURRENTLY`
an — die Tabelle bleibt schreibbar, der Bau dauert länger.

Der Preis steht im Fehlerfall: die Anweisung läuft **außerhalb jeder
Transaktion** und lässt sich deshalb nicht zurückrollen. Bricht sie ab, bleibt
ein unbrauchbarer Index unter demselben Namen zurück (PostgreSQL nennt ihn
`INVALID`). Der nächste Lauf räumt ihn selbst weg, bevor er es erneut versucht;
wer es von Hand tun will, nimmt:

```bash
psql -c 'DROP INDEX CONCURRENTLY IF EXISTS ix_name'
```

Die Option gilt für den ganzen Lauf und für beide Richtungen — auch das
Zurücknehmen benutzt dann `DROP INDEX CONCURRENTLY`. Sie beschreibt, **wie**
migriert wird, nicht das Schema; im Schema steht dazu nichts.

#### PostgreSQL-Text als JSON-String übernehmen

Ändern Sie die Spalte im Soll-Schema von `text` oder `text` mit `max_length`
zu `json`. Planen Sie den Übergang zuerst. d-migrate nennt dabei die
Fingerabdrücke für das erforderliche Overlay.

```bash
d-migrate schema migrate --source desired.yaml --target db:staging \
    --plan-only --report plan.json
```

Wählen Sie für die Spalte die Konvertierung `text-to-json-string` in einem
[`type-conversion`-Overlay](migrations-leitfaden.md#postgresql-text-als-json-string-übernehmen)
und prüfen Sie den Plan erneut mit `--migration-overlay conversion.json`.
Bei der Ausführung verwenden Sie dieselbe Datei und dasselbe Schemapaar.
Der Text `null` wird zum JSON-String `"null"`, SQL-`NULL` bleibt SQL-`NULL`.
Der Rückweg nach einem erfolgreichen Commit erfordert einen manuellen
Schritt. Prüfen Sie dafür den JSON-Typ aller Werte und die alte Längengrenze.

#### Lange Werte je Mandant eindeutig machen

Deklarieren Sie im Soll-Schema unter `indices` einen Index mit
`type: equality` und `columns: [tenant_id, value]`. Setzen Sie `unique: true`,
wenn jeder Wert innerhalb eines Mandanten nur einmal vorkommen darf.
PostgreSQL 16 und neuer prüfen den vollständigen Schlüssel über einen
Exclusion-Constraint. Verschiedene Werte mit demselben Hash und Zeilen mit
SQL-`NULL` bleiben zulässig. Verwenden Sie für die Installation der
eindeutigen Variante einen Lauf ohne `--pg-concurrent-indexes`. Der
[Migrationsleitfaden](migrations-leitfaden.md#lange-werte-je-mandant-eindeutig-machen)
zeigt die Gleichheitsabfrage, die den Index nutzen kann.

### 3.6 Daten sichern (Export)

**Ziel:** Tabelleninhalte aus einer Datenbank in eine Datei schreiben (JSON,
YAML, CSV oder Parquet).

**Voraussetzungen:** Lesezugang zur Datenbank.

**Vorgehen:**

1. Exportieren Sie die gewünschten Tabellen:

   ```bash
   d-migrate data export --source postgresql://user@localhost/mydb --format csv \
       --tables customers,orders --output ./export --split-files
   ```

**Ergebnis:** Im Ordner `./export` liegt pro Tabelle eine CSV-Datei. <!-- d-check:ignore (Nutzer-CWD-Pfad, kein Repo-Artefakt; ADR 0011) -->

**Hinweise:**

- Ohne `--output` geht die Ausgabe auf den Bildschirm; ohne `--split-files`
  landen mehrere Tabellen in einer Datei.
- Nur bestimmte Zeilen exportieren Sie mit `--filter`, z. B.
  `--filter "status = 'shipped' AND total > 100"`.
- Nur Änderungen seit einem Zeitpunkt: `--since-column updated_at --since
  "2026-04-01T00:00:00"`.
- Für sehr große Tabellen siehe [3.9](#39-sehr-große-datenmengen-übertragen-mit-wiederaufnahme).

**Weitere Optionen — jeweils mit Beispiel:**

```bash
# Nur bestimmte Zeilen (Filter-DSL)
d-migrate data export --source staging --format json --tables orders \
    --filter "status = 'shipped' AND total > 100" --output orders.json

# Nur Änderungen seit einem Zeitpunkt (inkrementell, LF-013)
d-migrate data export --source staging --format json --tables orders \
    --since-column updated_at --since "2026-04-01T00:00:00" --output delta.json

# CSV fein steuern: Trennzeichen, BOM (Excel), ohne Kopfzeile, NULL-Text, Encoding
d-migrate data export --source staging --format csv --tables orders --output orders.csv \
    --csv-delimiter ";" --csv-bom --csv-no-header --null-string "NULL" --encoding utf-8

# Untrusted-Daten, die jemand in Excel/LibreOffice öffnet, gegen Formel-Injection sichern
d-migrate data export --source staging --format csv --tables comments --output comments.csv \
    --csv-formula-guard

# Chunk-Größe für sehr große Tabellen
d-migrate data export --source staging --format json --tables orders \
    --output orders.json --chunk-size 50000

# Parquet-Bundle mit SHA-256 je Tabelle im Manifest
d-migrate data export --source staging --format parquet --tables customers,orders \
    --output ./export-parquet --manifest-sha256
```

> **Formel-Injection (CSV + Tabellenkalkulation):** Ein Textwert aus der Quelle,
> der mit `=`, `+`, `-`, `@`, Tab oder Wagenrücklauf beginnt, wird von Excel und
> LibreOffice beim Öffnen als **Formel** ausgeführt. Standardmäßig exportiert
> d-migrate den Wert **unverändert** (treuer Dump) und meldet betroffene Spalten
> per Warnung `W203`. Wenn Sie **untrusted** Daten exportieren, die jemand in einer
> Tabellenkalkulation öffnet, setzen Sie `--csv-formula-guard`: solche Zellen werden
> dann mit einem `'` vorangestellt (die Formel wird nicht mehr ausgeführt). Das
> **verändert** den exportierten Wert — für einen byte-treuen Roundtrip lassen Sie
> den Guard aus.

### 3.7 Daten in eine Datenbank laden (Import)

**Ziel:** Daten aus einer Datei in eine Datenbank schreiben.

**Voraussetzungen:** Die Zieltabellen existieren bereits (siehe
[3.2](#32-sql-für-eine-zieldatenbank-erzeugen)). Schreibzugang zur Datenbank.

**Vorgehen:**

1. Importieren Sie die Datei:

   ```bash
   d-migrate data import --source customers.json --target postgresql://user@localhost/mydb \
       --schema mein-schema.yaml
   ```

2. Sollen vorhandene Datensätze aktualisiert statt abgelehnt werden, ergänzen Sie
   `--on-conflict update`.

**Ergebnis:** Die Daten stehen in der Zieldatenbank. Bei einem Fehler wird die
betroffene Verarbeitung abgebrochen, sodass keine halben Stände entstehen.

**Hinweise:**

- Das Format wird aus der Dateiendung erkannt; mit `--format` erzwingen Sie es.
- Eine Tabelle vorher leeren: `--truncate`.
- Kein Teil-Import bei einem Fehler (alles-oder-nichts): `--atomic` (zusammen
  mit `--truncate`).
- Trigger stören den Import? Auf PostgreSQL hilft `--trigger-mode disable`, auf
  MySQL/SQLite `--disable-fk-checks`.
- Bricht der Import mit „has computed column(s) …" ab? Diese Spalte berechnet
  die Zieldatenbank selbst — hineinschreiben läßt sich keine davon, auf keinem
  der fünf Ziele. Lassen Sie sie in den Quelldaten weg; die übrigen Spalten
  reichen, der Server rechnet sie neu aus. Bei einem direkten
  `data transfer` ([3.8](#38-daten-direkt-von-datenbank-zu-datenbank-übertragen))
  brauchen Sie das nicht: dort läßt d-migrate eine solche Spalte automatisch
  aus und meldet es (`W161`).
- **Tipp (Trigger/Funktionen):** Erzeugen Sie das Schema mit
  `--split pre-post` ([3.2](#32-sql-für-eine-zieldatenbank-erzeugen)), spielen
  Sie zuerst `schema.pre-data.sql` ein, importieren dann die Daten und aktivieren
  zuletzt mit `schema.post-data.sql` die Trigger und Funktionen.

**Weitere Optionen — jeweils mit Beispiel:**

```bash
# Aus stdin in eine bestimmte Tabelle (Format explizit)
cat orders.json | d-migrate data import --source - --target staging \
    --format json --table orders

# Verzeichnis-Import: nur bestimmte Tabellen, feste Reihenfolge
d-migrate data import --source ./export --target staging --schema mein-schema.yaml \
    --tables customers,orders --table-order customers,orders

# UPSERT + tolerant: Chunk-Fehler protokollieren statt abbrechen
d-migrate data import --source orders.json --target staging --schema mein-schema.yaml \
    --on-conflict update --on-error log

# Zieltabelle leeren, Trigger feuern lassen, größere Chunks
d-migrate data import --source orders.json --target staging --schema mein-schema.yaml \
    --truncate --trigger-mode fire --chunk-size 50000

# MySQL/SQLite: FK-Prüfung aussetzen; Identity/Sequenzen NICHT neu setzen
# (Standard ist --reseed-sequences = an)
d-migrate data import --source orders.csv --target staging --format csv \
    --disable-fk-checks --no-reseed-sequences

# CSV ohne Kopfzeile, eigene NULL-Darstellung, festes Encoding
d-migrate data import --source orders.csv --target staging --format csv --table orders \
    --csv-no-header --csv-null-string "NULL" --encoding iso-8859-1

# Checkpoints für diesen Lauf abschalten
d-migrate data import --source ./export --target staging --schema mein-schema.yaml \
    --no-checkpoint
```

### 3.8 Daten direkt von Datenbank zu Datenbank übertragen

**Ziel:** Daten ohne Umweg über Dateien direkt von einer Datenbank in eine
andere kopieren.

**Voraussetzungen:** Lesezugang zur Quelle, Schreibzugang zum Ziel, und die
**Zieltabellen müssen bereits existieren**.

**Vorgehen:**

1. Übertragen Sie die Daten:

   ```bash
   d-migrate data transfer --source postgresql://localhost/source \
       --target mysql://localhost/target --tables customers,orders
   ```

**Ergebnis:** Die Daten werden direkt von der Quelle ins Ziel gestreamt. Vor dem
ersten Schreiben prüft d-migrate, ob die Zieltabellen passen, und bestimmt die
richtige Reihenfolge anhand der Fremdschlüssel im Ziel.

**Hinweise:**

- `data transfer` braucht **kein** `--format` und **kein** `--schema`.
- Existieren die Zieltabellen noch nicht, erzeugen Sie sie zuerst mit
  [3.2](#32-sql-für-eine-zieldatenbank-erzeugen).
- Optionen wie `--filter`, `--on-conflict` und `--truncate` funktionieren wie
  beim Export/Import.
- **Soll bei einem Fehler kein halber Stand zurückbleiben?** Fügen Sie `--atomic`
  hinzu (zusammen mit `--truncate`): schlägt eine Tabelle fehl, gehen **alle**
  Zieltabellen wieder auf leer.
- **Wollen Sie die Übertragung beweisen?** Hängen Sie `--verify` an — d-migrate
  gleicht danach Quelle und Ziel ab und meldet eine Abweichung mit Exit 3.
- **Die Quelle darf nicht verändert werden?** Das ist der Standard: d-migrate
  öffnet die Quelle schreibgeschützt (bei SQLite ohne `-wal`/`-shm`-Nebendateien);
  das Ziel bleibt schreibend. Brauchen Sie ausnahmsweise ein schreibendes Öffnen
  der Quelle, setzen Sie `--no-read-only`.
- **Eine Zieltabelle trägt eine berechnete Spalte** (`GENERATED ALWAYS AS
  (...)`)? Die läßt `data transfer` automatisch aus der Übertragung aus — sie
  ist auf keinem der fünf Ziele schreibbar, und das Ziel rechnet sie ohnehin
  selbst. Die Meldung dazu (`W161`) steht je Tabelle einmal, kein Fehler.

### 3.9 Sehr große Datenmengen übertragen (mit Wiederaufnahme)

**Ziel:** Einen großen Export oder Import nach einem Abbruch fortsetzen, ohne von
vorn zu beginnen.

**Voraussetzungen:** Ein Export/Import in eine Datei oder einen Ordner (nicht auf
den Bildschirm).

**Vorgehen:**

1. Starten Sie den Lauf mit einem Checkpoint-Verzeichnis:

   ```bash
   d-migrate data export --source staging --format json --tables orders \
       --output ./export --checkpoint-dir ./.d-migrate/checkpoints
   ```

2. Wurde der Lauf unterbrochen, setzen Sie ihn fort:

   ```bash
   d-migrate data export --source staging --format json --tables orders \
       --output ./export --resume <checkpoint-id> \
       --checkpoint-dir ./.d-migrate/checkpoints
   ```

**Ergebnis:** Bereits fertige Tabellen werden übersprungen, teilweise übertragene
Tabellen setzen an der letzten gesicherten Stelle fort.

**Hinweise:**

- Wiederaufnahme funktioniert nicht mit Bildschirmausgabe (`stdout`) oder
  `stdin`.
- Ändern Sie zwischen den Läufen wichtige Optionen, die Tabellenliste oder Pfade,
  bricht d-migrate mit Exit 3 ab, um Inkonsistenzen zu vermeiden.
- **Schneller statt wiederaufnehmbar:** Braucht ein breites Schema oder eine große
  partitionierte Tabelle vor allem Tempo (und keine Wiederaufnahme), übertragen/
  exportieren/importieren Sie mit `--parallel N` — unabhängige Tabellen und die
  Kind-Partitionen einer Tabelle laufen dann nebenläufig (FK-Reihenfolge bleibt
  gewahrt). Halten Sie `N` ≤ der Verbindungspool-Größe (Standard 10). `--parallel`
  schließt `--resume` (und `--atomic`) aus; für SQLite bleibt der Lauf sequenziell.
- **Durchsatz feinjustieren:** `--chunk-size` steuert die Zeilen pro Chunk/
  Transaktion, `--fetch-size` den JDBC-Cursor-Prefetch beim Lesen der Quelle
  (nur `data export`/`data transfer`; Standard dialektspezifisch 1000, SQLite nur
  Hinweis). Größere Werte erhöhen den Durchsatz, aber auch den Speicherbedarf.

### 3.10 Eine Datenbank auf Datenqualität prüfen (Profiling)

**Ziel:** Einen Bericht über Spaltenstatistiken, Datenqualität und Zieltyp-
Eignung einer Datenbank erstellen.

**Voraussetzungen:** Lesezugang zur Datenbank.

**Vorgehen:**

1. Erzeugen Sie den Bericht:

   ```bash
   d-migrate data profile --source meine-db --tables kunden --format yaml \
       --top-n 20 --output kunden-profil.yaml
   ```

**Ergebnis:** `kunden-profil.yaml` enthält pro Tabelle die Zeilenzahl und pro
Spalte Kennzahlen, Top-Werte, Zieltyp-Kompatibilität und Qualitätswarnungen.
Auszug (gekürzt um `targetCompatibility` und weitere Spalten):

```yaml
tables:
  - name: kunden
    rowCount: 10
    columns:
      - name: name
        dbType: text
        logicalType: STRING
        nullable: true
        nonNullCount: 8
        nullCount: 2
        distinctCount: 8
        emptyStringCount: 1
        blankStringCount: 1
        minLength: 0
        maxLength: 4
        topValues:
          - value: ""
            count: 1
            ratio: 0.1
          - value: "   "
            count: 1
            ratio: 0.1
        warnings:
          - code: CONTAINS_EMPTY_STRINGS
            severity: WARN
            message: "Column 'name' contains 1 empty strings"
          - code: CONTAINS_BLANK_STRINGS
            severity: WARN
            message: "Column 'name' contains 1 blank (whitespace-only) strings"

      - name: status
        dbType: text
        logicalType: STRING
        distinctCount: 2
        duplicateValueCount: 8
        topValues:
          - value: aktiv
            count: 7
            ratio: 0.7
          - value: inaktiv
            count: 3
            ratio: 0.3
        warnings:
          - code: LOW_CARDINALITY
            severity: INFO
            message: "Column 'status' has only 2 distinct values — candidate for lookup table or enum"

      - name: umsatz
        dbType: numeric
        logicalType: DECIMAL
        nonNullCount: 9
        nullCount: 1
        numericStats:
          min: -50.0
          max: 1500.0
          avg: 518.5711111111111
          sum: 4667.14
          stddev: 551.794746168143
          zeroCount: 2
          negativeCount: 1
        targetCompatibility:
          - targetType: INTEGER
            checkedValueCount: 9
            compatibleCount: 0
            incompatibleCount: 9
            determinationStatus: FULL_SCAN
        # … weitere targetCompatibility-Einträge (DECIMAL, BOOLEAN, DATE, …)
      # … weitere Spalten: id, email, erstellt
```

**Hinweise:**

- Pro Spalte liefert der Report u. a. `nullCount`/`distinctCount`,
  `topValues` (Häufigkeiten), typabhängige Statistiken (`numericStats`,
  `temporalStats`, `patternStats`, `spatialStats`) sowie `targetCompatibility`:
  Für jeden neutralen Zieltyp (INTEGER, DECIMAL, BOOLEAN, DATE, DATETIME, STRING)
  wird gezählt, wie viele Werte konvertierbar sind.
- **Qualitätswarnungen** erscheinen unter `warnings`, z. B.
  `HIGH_NULL_RATIO`, `CONTAINS_EMPTY_STRINGS`/`CONTAINS_BLANK_STRINGS`,
  `LOW_CARDINALITY`/`HIGH_CARDINALITY`, `DUPLICATE_VALUES`,
  `INVALID_TARGET_TYPE_VALUES` (Severity `INFO`/`WARN`/`ERROR`).
- Der Bericht ist **deterministisch**: gleiche Daten ergeben denselben Bericht
  (stabile Reihenfolge, kein laufzeitvariables `generatedAt`).
- `--top-n` steuert die Zahl der häufigsten Werte je Spalte (Standard 10,
  höchstens 1000); `--schema` gilt nur für PostgreSQL. Alle Optionen:
  [Anhang A.12](#a12-data-profile).
- Profiling **verändert die Quelle nicht**: d-migrate öffnet sie schreibgeschützt
  (bei SQLite ohne `-wal`/`-shm`-Nebendateien), so lassen sich auch
  nicht-schreibbare Datenbanken profilieren. Mit `--no-read-only` erzwingen Sie
  bei Bedarf ein schreibendes Öffnen.

### 3.11 Migrationsdateien für Flyway, Liquibase, Django oder Knex erzeugen

**Ziel:** Aus einem neutralen Schema fertige Migrationsdateien für ein
bestehendes Migrationswerkzeug erzeugen — als vollständigen Anfangsstand
(Baseline), nicht als Diff.

**Voraussetzungen:** Ein geprüftes Schema. Für `django` und `knex` zusätzlich
eine Versionsangabe über `--version`.

**Vorgehen:**

1. Wählen Sie das Werkzeug und erzeugen Sie die Dateien in ein
   Ausgabeverzeichnis:

   ```bash
   d-migrate export flyway    --source schema.yaml --target postgresql --output migrations/
   d-migrate export liquibase --source schema.yaml --target mysql      --output migrations/
   d-migrate export django    --source schema.yaml --target mysql --version 0001 --output app/migrations/
   d-migrate export knex      --source schema.yaml --target sqlite --version 20260615120000 --output migrations/
   ```

2. Übernehmen Sie die erzeugten Dateien in Ihr Projekt und führen Sie sie mit
   dem jeweiligen Werkzeug aus (`flyway migrate`, `liquibase update`,
   `manage.py migrate`, `knex migrate:latest`).

**Ergebnis:** Pro Werkzeug entsteht (mindestens) eine Datei. Der **Dateiname**
leitet sich aus **Version** und **Schemaname** ab: Der Schemaname wird zu einem
„Slug" normalisiert (Kleinschreibung, alles außer `a–z`/`0–9` wird zu `_`), z. B.
`Webshop` → `webshop`. Die folgenden Beispiele gehen vom Webshop-Schema aus
([3.1](#31-ein-schema-beschreiben-und-prüfen): Tabellen `customers` und `orders`,
Enum-Typ `order_status`); die Auszüge zeigen die Tabelle `customers`.

#### Flyway

```
migrations/
└── V1.0.0__webshop.sql          # Up-Migration (mit --generate-rollback zusätzlich U1.0.0__webshop.sql)
```

Inhalt von `V1.0.0__webshop.sql` (`--target postgresql`, Auszug):

```sql
-- Generated by d-migrate
-- Source: neutral schema v1.0.0 "Webshop"
-- Target: postgresql

CREATE TYPE "order_status" AS ENUM ('pending', 'processing', 'shipped', 'delivered', 'cancelled');

CREATE TABLE "customers" (
    "id" SERIAL,
    "email" VARCHAR(254) NOT NULL UNIQUE,
    "name" VARCHAR(100) NOT NULL,
    "created_at" TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY ("id")
);

-- … CREATE TABLE "orders" (…) und CREATE INDEX "idx_customers_email" folgen
```

> Flyways Undo-Migrationen (`U`-Präfix) erfordern Flyway Teams/Enterprise; die
> Community Edition unterstützt sie nicht. d-migrate weist mit dem Hinweis
> `TE-FW-001` darauf hin.

#### Liquibase

```
migrations/
└── changelog-1.0.0-webshop.xml
```

Eine einzelne `<changeSet>` (es wird **kein** Master-Changelog erzeugt oder
verändert). Auszug (`--target mysql`):

```xml
<?xml version="1.0" encoding="UTF-8"?>
<databaseChangeLog
    xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
    xsi:schemaLocation="...">

    <changeSet id="1.0.0-webshop-mysql" author="d-migrate">
        <sql>
            -- [W100] DATETIME with timezone on column 'created_at' mapped to DATETIME in MySQL which does not support time zones.
            CREATE TABLE `customers` (
                `id` INT NOT NULL AUTO_INCREMENT,
                `email` VARCHAR(254) NOT NULL UNIQUE,
                `name` VARCHAR(100) NOT NULL,
                `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
                PRIMARY KEY (`id`)
            )
            ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
            -- … `orders` und der Index folgen im selben <sql>-Block
        </sql>
    </changeSet>

</databaseChangeLog>
```

Mit `--generate-rollback` enthält die `<changeSet>` zusätzlich einen
`<rollback><sql>…</sql></rollback>`-Block.

#### Django

```
app/migrations/
└── 0001.py
```

Inhalt (`--target mysql`):

```python
from django.db import migrations


class Migration(migrations.Migration):

    dependencies = []

    operations = [
        migrations.RunSQL(
            sql="""
CREATE TABLE `customers` (
    `id` INT NOT NULL AUTO_INCREMENT,
    `email` VARCHAR(254) NOT NULL UNIQUE,
    `name` VARCHAR(100) NOT NULL,
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`)
)
ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
-- … `orders` und der Index folgen
""",
        ),
    ]
```

Mit `--generate-rollback` erhält `RunSQL` zusätzlich ein `reverse_sql="""…"""`.

#### Knex

```
migrations/
└── 20260615120000.js
```

Inhalt (`--target sqlite`):

```javascript
/**
 * Migration: 20260615120000 webshop
 * Target: sqlite
 * Generated by d-migrate
 */

exports.up = async function(knex) {
    await knex.raw(`CREATE TABLE "customers" (
    "id" INTEGER PRIMARY KEY AUTOINCREMENT,
    "email" TEXT NOT NULL UNIQUE,
    "name" TEXT NOT NULL,
    "created_at" TEXT DEFAULT (datetime('now'))
);`);
    // … weitere knex.raw(...)-Aufrufe für "orders" und den Index
};
```

Mit `--generate-rollback` zusätzlich eine `exports.down`-Funktion mit den
Rücknahme-Anweisungen.

**Hinweise:**

- Bei `django` und `knex` ist `--version` Pflicht; bei `flyway` und `liquibase`
  optional (sonst wird `schema.version` verwendet, sofern sie zum Werkzeug passt).
- Der Slug ist `migration`, falls der Schemaname nach der Normalisierung leer wäre.
- d-migrate erzeugt **nur die Migrationsdatei(en)** — keine Projekt-/
  Konfigurationsdateien, keinen Abhängigkeitsbaum und kein Master-Changelog.
- Das eingebettete SQL entspricht dem `--target`-Dialekt (PostgreSQL mit
  `"…"`/`SERIAL`, MySQL mit `` `…` ``, SQLite mit `"…"`).
- Dies erzeugt einen vollständigen Anfangsstand, keinen Diff. Für
  diff-basiertes Ausrollen siehe [3.5](#35-eine-schemaänderung-ausrollen-und-zurücknehmen).

### 3.12 Sequenzen/Autowerte korrekt mitnehmen

**Ziel:** Fortlaufende Nummern (Sequenzen) zwischen Datenbanken korrekt
übertragen — auch nach MySQL und SQLite, die keine nativen Sequenzen kennen.

**Voraussetzungen:** Ein Schema mit `sequences` bzw. `sequence_nextval`-Defaults.

**Vorgehen:**

1. Beschreiben Sie die Sequenz im Schema:

   ```yaml
   sequences:
     invoice_seq: { start: 10000, increment: 1 }
   tables:
     orders:
       columns:
         invoice_number: { type: biginteger, default: { sequence_nextval: invoice_seq } }
       primary_key: [id]
   ```

2. Für MySQL oder SQLite aktivieren Sie die Emulation beim Erzeugen:

   ```bash
   d-migrate schema generate --source mein-schema.yaml --target mysql \
       --mysql-named-sequences helper_table
   ```

   (Für SQLite: `--sqlite-named-sequences helper_table`.)

**Ergebnis:** PostgreSQL erhält native Sequenzen; MySQL/SQLite erhalten
Hilfsobjekte, die dasselbe Verhalten nachbilden.

**Hinweise:**

- **Ohne** die `helper_table`-Option werden Sequenzen auf MySQL/SQLite mit dem
  Hinweis `E056` übersprungen.
- Ändern Sie Sequenz-Parameter immer nur im neutralen Schema und erzeugen Sie
  neu — Eingriffe direkt in die Hilfsobjekte führen zu Warnungen (W116/W120/W124)
  und können den nächsten Reverse-Lauf stören.
- Soll der aktuelle Zählerstand beim Migrieren erhalten bleiben
  (`preserve_current_value`), läuft das beim Ausrollen
  ([3.5](#35-eine-schemaänderung-ausrollen-und-zurücknehmen)) automatisch unter
  einer Sperre; auf SQLite müssen Sie zusätzlich
  `--sqlite-named-sequences helper_table` angeben.
- **Haben Sie `generation: { type: identity, mode: always }` geschrieben?**
  MySQL und SQLite kennen keinen Modus. Die Spalte entsteht dort als
  `AUTO_INCREMENT` bzw. `INTEGER PRIMARY KEY AUTOINCREMENT`, und beide nehmen
  einen ausdrücklich gesetzten Wert an — die Zusage „der Server vergibt den
  Wert, niemand sonst" gilt am Ziel also nicht. Der Bericht sagt das mit
  `W163`, beim Erzeugen und beim Ausrollen. `mode: by_default` verliert nichts.
  Wollen Sie den Zwang, muss ihn die Anwendung durchsetzen; SQL Server meldet
  den umgekehrten Fall (`by_default` ohne Entsprechung) mit `W140`.

**Kurzmatrix:**

| Thema | PostgreSQL | MySQL | SQLite |
| ----- | ---------- | ----- | ------ |
| `identifier` / PK-Autowert | native Identity/Serial-Spalte | `AUTO_INCREMENT` | `INTEGER PRIMARY KEY AUTOINCREMENT` |
| benannte `sequences` | native `CREATE SEQUENCE` | `dmg_sequences` + `dmg_nextval`/`dmg_setval` + Trigger, nur mit `--mysql-named-sequences helper_table` | `dmg_sequences` + Trigger-Paar, nur mit `--sqlite-named-sequences helper_table` |
| `sequence_nextval`-Default | `DEFAULT nextval(...)` | `BEFORE INSERT`-Trigger ruft `dmg_nextval(...)` auf | Trigger reserviert und schreibt den nächsten Wert |
| `preserve_current_value` | `setval(...)` beim Ausrollen | `UPDATE dmg_sequences SET next_value = ...` unter Lock | `UPDATE dmg_sequences SET next_value = ...` unter Lock |
| `cache` | native Cache-Semantik | Metadatum, keine Runtime-Preallocation | Metadatum, keine Runtime-Preallocation |

**MS SQL Server** fehlt in dieser Matrix, weil dort nichts emuliert wird:
`identifier` wird zu `INT IDENTITY(1,1)`, benannte Sequenzen zu nativem
`CREATE SEQUENCE`, ein `sequence_nextval`-Default zu `NEXT VALUE FOR …`.
Eine `helper_table`-Option gibt es deshalb nicht.

**Oracle** fehlt aus demselben Grund: `identifier` wird zu
`GENERATED … AS IDENTITY`, benannte Sequenzen zu nativem `CREATE SEQUENCE`,
ein `sequence_nextval`-Default zu `<sequenz>.NEXTVAL`, und `cache` ist dort
echte Laufzeit-Vorwegnahme statt eines Metadatums. `preserve_current_value`
laeuft ueber `ALTER SEQUENCE … RESTART START WITH`. Ein Vorbehalt gilt nur
fuer das Schutzfenster beim Ausrollen: es ist auf Oracle serialisiert statt
atomar — siehe [`guide.md`](guide.md), „preserveCurrentValue".

Die vollständige Attributmatrix steht in der
[Neutralmodell-Spezifikation](../../spec/neutral-model-spec.md#92-cross-dialect-capability-matrix).

### 3.13 Komplettbeispiel: eine Datenbank von PostgreSQL nach MySQL migrieren

Dieses durchgängige Beispiel verbindet die Einzelaufgaben zu einem kompletten
Ablauf: Eine bestehende PostgreSQL-Datenbank „Webshop" (Tabellen, eine Sequenz
und Daten) wird vollständig nach MySQL übertragen.

**Ziel:** Struktur **und** Daten einer PostgreSQL-Datenbank verlustfrei in eine
neue MySQL-Datenbank bringen.

**Voraussetzungen:** Lesezugang zur Quell-PostgreSQL-Datenbank, eine **leere**
Ziel-MySQL-Datenbank mit Schreib- und Struktur-(DDL-)Rechten.

**Vorgehen:**

1. **Verbindungen benennen** (`.d-migrate.yaml`), damit Sie URLs nicht
   wiederholen (siehe [4.1](#41-verbindungen-benennen)):

   ```yaml
   database:
     connections:
       quelle_pg:  "postgresql://app:${PG_PW}@db-alt:5432/webshop"
       ziel_mysql: "mysql://app:${MY_PW}@db-neu:3306/webshop"
   ```

2. **Quell-Schema erfassen** (siehe [3.3](#33-eine-bestehende-datenbank-übernehmen-reverse-engineering)):

   ```bash
   d-migrate schema reverse --source quelle_pg --output webshop.yaml --include-all
   ```

3. **MySQL-DDL erzeugen** — mit Sequenz-Emulation, weil MySQL keine nativen
   Sequenzen kennt (siehe [3.12](#312-sequenzenautowerte-korrekt-mitnehmen)):

   ```bash
   d-migrate schema generate --source webshop.yaml --target mysql \
       --mysql-named-sequences helper_table --output webshop.mysql.sql
   ```

4. **Ziel-Tabellen anlegen**, indem Sie das erzeugte SQL mit Ihrem
   Datenbank-Client einspielen:

   ```bash
   mysql -h db-neu -u app -p webshop < webshop.mysql.sql
   ```

5. **Daten übertragen** — direkt von Quelle zu Ziel, ohne Zwischendateien
   (siehe [3.8](#38-daten-direkt-von-datenbank-zu-datenbank-übertragen)):

   ```bash
   d-migrate data transfer --source quelle_pg --target ziel_mysql
   ```

6. **Ergebnis prüfen** — vergleichen Sie das Soll-Schema gegen die neue
   Datenbank (siehe [3.4](#34-zwei-schemastände-vergleichen)):

   ```bash
   d-migrate schema compare --source file:webshop.yaml --target db:ziel_mysql
   ```

**Ergebnis:** Die MySQL-Datenbank „Webshop" enthält dieselbe Struktur
(einschließlich der emulierten Sequenzen) und dieselben Daten wie die
PostgreSQL-Quelle. `schema compare` meldet keine strukturellen Unterschiede
(Exit 0).

**Hinweise:**

- **Trigger/Funktionen im Schema?** Erzeugen Sie die DDL in Schritt 3 mit
  `--split pre-post` und spielen Sie zuerst `webshop.mysql.pre-data.sql` ein,
  übertragen dann die Daten und aktivieren zuletzt mit
  `webshop.mysql.post-data.sql` die Trigger (siehe
  [3.7, Hinweise](#37-daten-in-eine-datenbank-laden-import)).
- **Sehr große Datenmengen?** Übertragen Sie mit Wiederaufnahme über einen
  Export/Import-Umweg und Checkpoints (siehe
  [3.9](#39-sehr-große-datenmengen-übertragen-mit-wiederaufnahme)).
- `schema compare` zeigt operandseitige Sequenz-Hinweise (z. B. `W116`) als
  Diagnose an; sie beeinflussen den Exit-Code nicht.

### 3.14 Komplettbeispiel: eine Schemaänderung ausrollen und zurücknehmen

Dieses Beispiel zeigt den sicheren Weg, eine Änderung an einer **laufenden**
Datenbank vorzunehmen und sie bei Problemen wieder rückgängig zu machen.

**Ziel:** Ein geändertes Schema kontrolliert auf eine bestehende Datenbank
ausrollen und ein geprüftes Rücknahme-Skript in der Hand haben.

**Voraussetzungen:** Das geänderte Soll-Schema als Datei (`desired.yaml`) und
Zugang zur Zieldatenbank mit Struktur-(DDL-)Rechten. Testen Sie idealerweise
zuerst gegen eine Kopie (Staging).

**Vorgehen:**

1. **Trockenlauf** — ansehen, was passieren würde, ohne etwas zu ändern (siehe
   [3.5](#35-eine-schemaänderung-ausrollen-und-zurücknehmen)):

   ```bash
   d-migrate schema migrate --source desired.yaml --target db:staging \
       --output up.sql --report plan.yaml --dry-run
   ```

   Prüfen Sie `plan.yaml` (Risiken) und `up.sql` (die geplanten Anweisungen).

2. **Ausrollen mit Rücknahme-Skript** — der Report ist Pflicht (Nachweis), das
   Down-Skript ist Ihre Absicherung:

   ```bash
   d-migrate schema migrate --source desired.yaml --target db:staging \
       --execute --report plan.yaml \
       --generate-rollback --rollback-output down.sql
   ```

   Enthält der Plan datenlöschende Schritte, ergänzen Sie nach bewusster Prüfung
   `--allow-destructive`.

3. **Beobachten** — testen Sie die Anwendung gegen das neue Schema.

4. **Zurücknehmen**, falls etwas nicht stimmt. d-migrate prüft vorher, ob die
   Datenbank noch im erwarteten Zustand ist:

   ```bash
   # Erst gefahrlos prüfen
   d-migrate schema rollback --source down.sql --target db:staging --dry-run
   # Dann ausführen
   d-migrate schema rollback --source down.sql --target db:staging --execute
   ```

**Ergebnis:** Nach Schritt 2 entspricht die Datenbank dem neuen Schema. Schlägt
der Test fehl, bringt Schritt 4 den Aufbau, den d-migrate vergleicht, in den
Stand vor der Migration zurück. Was d-migrate nicht vergleicht, nennt der
zweite Hinweis unten.

**Hinweise:**

- **Schutz vor Überraschungen:** Wurde die Datenbank seit dem Ausrollen
  anderweitig verändert, bricht der Rollback mit **Exit 8**
  (`TARGET_STATE_MISMATCH`) ab, statt einen inkonsistenten Zustand zu erzeugen.
  Passt der Dialekt des Artefakts nicht zur Datenbank, ebenfalls Exit 8.
  Rohen SQL-Text (CHECK-`expression`, Index-`where`, Sichten, Ausdrücke)
  vergleicht der Rollback dabei nicht mit: Der Server gibt ihn in eigener
  Schreibweise zurück, und die Prüfung gilt dem Aufbau des Schemas. Eine
  Änderung allein an diesem Text fällt dem Rollback deshalb nicht auf.
- **Die Felder im Kopf des Down-Skripts sind keine Nachprüfung.**
  `rollbackComplete: true` heißt: keine Operation wurde ausgelassen.
  `postUpVerified: true` heißt: d-migrate hat den Stand nach dem Ausrollen
  gelesen und er stimmte mit dem Soll-Schema überein; ohne diesen Abgleich
  steht `false`. Verglichen wird der Aufbau des Schemas, den der Plan kennt
  (Spalten, Indizes, Constraints). Strukturmerkmale wie `WITHOUT ROWID` gehören
  nicht dazu: Diese Felder melden keine Abweichung darin, und ein Plan plant
  dafür keine Operation (nur beim Neubau einer Tabelle warnt er, wenn die
  Datei das Merkmal anders verlangt).
  `schema rollback` prüft nur die Vorbedingung (`TARGET_STATE_MISMATCH`); nach
  der Ausführung vergleicht es nichts.
- **Den Stand nach dem Rollback prüfen Sie selbst.** Erzeugen Sie vor dem
  Ausrollen einen Plan mit derselben Soll-Datei
  (`schema migrate --plan-only --report vorher.json`) und nach dem Rollback
  einen zweiten (`--report nachher.json`). Stimmen die Operationen beider
  Pläne überein, hat die Datenbank wieder denselben Aufbau, soweit der Plan ihn
  vergleicht. Ein Plan vergleicht mit der Soll-Datei, nicht mit dem Stand vor
  dem Lauf; Merkmale wie `WITHOUT ROWID` sehen Sie nur an der Tabellendefinition
  selbst (bei SQLite `SELECT sql FROM sqlite_master WHERE name = 'tabelle'`).
- Nach einem **d-migrate-Update** kann ein älteres Down-Artefakt abgelehnt werden
  (Exit 8, `ROLLBACK_FINGERPRINT_ALGORITHM_MISMATCH`) — erzeugen Sie es dann mit
  der neuen Version neu. Siehe [Fehlerbehebung](#5-fehlerbehebung).
- Ist das Rücknahme-Skript bewusst unvollständig, benötigen Sie zusätzlich
  `--allow-partial-rollback`.
- **Damit ein Lauf konvergiert, geben Sie die Herkunft mit.** Beim Anwenden
  `--provenance-output herkunft.json`, beim nächsten Lauf dieselbe Datei über
  `--migration-overlay herkunft.json` zurück. Ohne sie plant d-migrate
  konservativ und führt die Änderung erneut aus — harmlos, aber endlos. Warum
  das so ist und welcher Weg auf PostgreSQL ohne Herkunft auskommt, steht unter
  [Fehlerbehebung](#5-fehlerbehebung), „Jeder Lauf plant dieselbe Sicht — oder
  denselben CHECK — erneut".
- **Ohne Herkunft geht auf PostgreSQL auch ein Wegwerf-Schema:**
  `migrate.raw_sql_sandbox: true` in der `.d-migrate.yaml`. Der Schalter steht
  bewusst auf `false`, weil er das Recht braucht, ein Schema anzulegen; bei
  Oracle gibt es diesen Weg nicht. Einzelheiten am selben Ort wie oben.
- **Rohes SQL wird nach dem Anwenden nicht gegen Ihren Dateitext geprüft.**
  Eine Sicht, ein CHECK-Ausdruck und der Schlüssel oder das Prädikat eines
  Ausdrucks-Index sind Text, und Server geben ihn nicht wortgleich zurück:
  PostgreSQL druckt ihn aus seinem Parsebaum, aus `age >= 18` wird
  `((age >= 18))`, ein `--`-Kommentar verschwindet dabei ganz. Der Vergleich
  nach `--execute` stellt deshalb zwei Formen **desselben Servers**
  gegeneinander — wie er das Feld vor dem Lauf führte und wie danach — und nur
  an Objekten, die der Lauf nicht angefasst hat. Weicht dort etwas ab, hat
  jemand von Hand am Ziel geschrieben, und der Lauf meldet Drift. `schema
  compare` bleibt davon unberührt: dort ist ein Textunterschied weiterhin ein
  Unterschied.
- Nicht jede Operation ist umkehrbar (z. B. das Ersetzen einer Routine, deren
  alter Inhalt unbekannt ist). In solchen Fällen meldet `--generate-rollback`
  das bereits beim Ausrollen, statt ein trügerisches Down-Skript zu erzeugen.
- **Geänderte Werteliste einer Enum-Spalte auf PostgreSQL.** Ändert das Ausrollen
  die Werteliste einer Enum-Spalte (`values`), nimmt der Rollback sie zurück: er löst
  den neuen CHECK und legt den alten unter seinem alten Namen wieder an. Danach
  lehnt die Datenbank einen Wert ab, den die alte Liste nicht kannte, und nimmt einen
  Wert wieder an, den das Ausrollen entfernt hatte. Dasselbe gilt für eine Textspalte,
  die eine Werteliste erhält (der CHECK entfällt) oder verliert (der CHECK kommt
  zurück). Stehen Zeilen mit einem Wert in der Tabelle, den der alte CHECK nicht
  kennt, bricht der Rollback ab und lässt die Datenbank unverändert; räumen Sie die
  Zeilen vorher auf. Den Namen des beim Ausrollen angelegten CHECKs leitet d-migrate
  nur dort ab, wo PostgreSQL ihn sicher vergibt (`<Tabelle>_<Spalte>_check`). Ist der
  Name von einem anderen Constraint belegt, würde PostgreSQL ihn kürzen, oder gibt es
  keine Datenbank als Ist-Seite (`--target`, Datei gegen Datei; auch mit `--target-version`), meldet `--generate-rollback` den Down
  als nicht möglich: `downBlocked: true`, Blocker `ROLLBACK_NOT_POSSIBLE`, Exit 8, und es
  wird nichts ausgeführt. Ohne `--generate-rollback` läuft das Ausrollen wie sonst. Das
  Feld `planFullyRollbackable` im Report meint dabei nur, dass die Anweisungen des
  Ausrollens transaktional sind, nicht, dass der Down möglich ist; maßgeblich ist
  `downBlocked`.
- **Feste Namen für den CHECK einer Enum: `values_constraint`.** Brauchen Sie den Namen des
  CHECKs, der die Werteliste durchsetzt (Ihre Anwendung liest ihn in der Fehlerbehandlung),
  schreiben Sie ihn an die Enum und nicht als eigenen `CHECK … IN (…)`:
  `state: { type: enum, values: [ACTIVE, DISABLED], values_constraint: ck_state }`. Das Schema
  bleibt neutral, und d-migrate vergleicht den Wertevorrat statt SQL-Text. PostgreSQL, SQLite,
  SQL Server und Oracle legen den CHECK unter diesem Namen an. MySQL hat nur ein natives `ENUM`
  ohne CHECK und meldet `W165`. Ohne `values_constraint` benennt der Dialekt den CHECK selbst.
  Ändern Sie die Liste oder den Namen, löst `schema migrate` den alten CHECK unter seinem Namen
  und legt den neuen an, auch **Datei gegen Datei**. Der Name gilt nur einer Enum mit `values`;
  an einem `ref_type` ist er `E126`.
- **Werteliste einer Enum-Spalte ändern, Datei gegen Datei (PostgreSQL): Exit 8.** Das
  Ausrollen muss den alten CHECK unter dem Namen lösen, den die Datenbank für ihn führt.
  Eine Datei kennt diesen Namen nicht, sie führt die Werte nur an der Spalte. `schema
  migrate --target file:…` blockiert deshalb mit `POSTGRES_ENUM_CHECK_NAME_UNKNOWN`
  (Exit 8) und schreibt kein Skript. Bis 1.12.2 entstand hier still ein Skript, das nur den
  neuen CHECK anlegte. Der alte blieb stehen und wies die neuen Werte weiter ab.
  `--target-version` hilft nicht. Setzen Sie `values_constraint` an der Enum: dann steht der
  Name in der Datei, und der Lauf blockiert nicht. Oder vergleichen Sie gegen die Datenbank
  (`--target db:…`): Dort liest d-migrate den Namen aus dem Katalog, löst den alten CHECK
  und legt den neuen an.
- **Werteliste als eigener, benannter `CHECK` an einer Textspalte.** Führt Ihr Schema
  die Werteliste nicht als `enum`, sondern als `CHECK` neben einer `text`-Spalte
  (`a_state IN ('ACTIVE', 'DISABLED')`), behandelt `schema migrate` eine geänderte Liste
  wie jeden anderen geänderten `CHECK`: Das Ausrollen löst ihn unter seinem Namen und legt
  ihn unter demselben Namen mit der neuen Liste an, der Rollback tut dasselbe mit der alten.
  Das gilt in allen Dialekten, ebenso für einen solchen `CHECK`, der neu hinzukommt oder
  entfällt. Weil der Name im Schema steht, muss d-migrate ihn nicht ableiten, und der
  Rollback wird auch Datei gegen Datei nicht blockiert.
- **Mehrere Wertelisten-`CHECK`s an einer Spalte auf PostgreSQL.** Trägt eine Spalte
  zwei oder mehr `CHECK`s mit einer Werteliste (`"e" IN (…)`), führt `schema migrate`
  gegen die Datenbank beide ab und legt einen einzigen neuen `CHECK` mit der Werteliste
  Ihres Schemas an; der Folgelauf plant nichts mehr. Das gilt auch, wenn die Liste
  gleich bleibt, denn die Datenbank trägt dann zwei `CHECK`s, das Schema keinen. Mit
  `--generate-rollback` meldet `schema migrate` den Down als nicht möglich
  (`downBlocked: true`, Blocker `ROLLBACK_NOT_POSSIBLE`, Diagnose
  `POSTGRES_ENUM_CHECK_ROLLBACK_NAME_UNKNOWN`, Exit 8) und führt nichts aus; ohne
  `--generate-rollback` läuft das Ausrollen. Ein Wertelisten-`CHECK` neben einem
  fachlichen `CHECK` an derselben Spalte (`length("e") > 0`) ist davon nicht betroffen:
  Ausrollen und Rollback stellen beide wieder her.

### 3.15 d-migrate als MCP-Server für KI-Agenten bereitstellen

**Ziel:** d-migrate so starten, dass ein KI-Agent (z. B. ein Desktop-Assistent)
die Schema- und Daten-Operationen über das **MCP-Protokoll** (Model Context
Protocol) nutzen kann — der Agent ruft d-migrate-Werkzeuge auf, statt dass Sie
die CLI selbst bedienen.

**Voraussetzungen:** Ein MCP-fähiger Client. Für HTTP-Betrieb über das eigene
Gerät hinaus zusätzlich ein OIDC-Identity-Provider (JWT). Die Datenbank-
Verbindungen, die der Agent nutzen darf, kommen aus einer Server-YAML
(`--connection-config`, secret-frei über benannte Verbindungen).

**Was der Agent dann nutzen kann.** Der Server bietet dieselben Operationen wie
die CLI an — als MCP-Tool (`tools/call`) oder als eigene Protokoll-Methode:

- **Schema (synchron):** `schema_validate`, `schema_compare`, `schema_generate`
- **Asynchron als Job** (Start über `*_start`, Fortschritt per
  `job_status_get`): `schema_reverse_start`, `schema_compare_start`,
  `data_profile_start`, `data_import_start`, `data_transfer_start`
- **KI-gestützt** (Scope `dmigrate:ai:execute`, synchron, genehmigungspflichtig):
  `testdata_plan`/`testdata_execute` (synthetische Testdaten aus einem
  Schema planen und erzeugen), `procedure_transform_plan`/
  `procedure_transform_execute` (gespeicherte Prozedur in einen anderen
  Dialekt übersetzen) — Vorgehen siehe unten
  ["Beispiel: Testdaten über MCP erzeugen"](#beispiel-testdaten-über-mcp-erzeugen).
- **Jobs und Artefakte:** `job_status_get`, `job_list`, `job_cancel`;
  `artifact_list`, `artifact_chunk_get`. Ein Schema für einen späteren Aufruf
  vorab bereitstellen (statt es inline zu übergeben): `artifact_upload_init`
  mit `uploadIntent: schema_staging_readonly`, dann `artifact_upload`
  (Abbruch über `artifact_upload_abort`)
- **Eine Datei hochladen und importieren:** `artifact_upload_init` mit
  `uploadIntent: job_input`, `approvalKey`, `sizeBytes`, `checksumSha256`,
  `mimeType` (etwa `text/csv`) und `targetTable`, dann `artifact_upload`. Die
  Antwort auf das letzte Segment nennt im Feld `schemaRef` die Artefakt-URI;
  übergeben Sie sie als `sourceArtifactRef` an `data_import_start`. Upload und
  Import brauchen schreibende Scopes und eine Policy-Freigabe.
- **Auflisten:** `capabilities_list`, `schema_list`, `profile_list`,
  `diff_list` sowie `resources/list` und `resources/read`
- **Verbindungen** (Scope `dmigrate:admin`): `connections/list` — die
  konfigurierten Verbindungen auflisten, optional mit echtem
  Erreichbarkeits-Check

Welche Tools ein Aufrufer tatsächlich sieht, hängt von seinen Scopes ab
(read-only vs. schreibend). Den vollständigen Katalog mit Ein-/Ausgabe-Verträgen
beschreibt die [API-Referenz §4 (MCP)](api-referenz.md#4-mcp-server-referenz).

**Vorgehen:** Wählen Sie einen der drei Betriebsmodi (A–C) und starten Sie den
Server entsprechend:

#### Variante A — lokaler Desktop-Client über stdio

stdio ist der primäre lokale Pfad: ein Server-Prozess pro Client, der vom Client
selbst gestartet wird.

1. Hinterlegen Sie ein Zugangstoken (Token-Registry) und testen Sie den Start:

   ```bash
   export DMIGRATE_MCP_STDIO_TOKEN="tok_local_dev"
   d-migrate mcp serve --transport stdio --stdio-token-file ./stdio-tokens.yaml
   ```

2. Tragen Sie **denselben** Startbefehl in die MCP-Konfiguration Ihres Clients
   ein (Format clientabhängig; typisch ein `mcpServers`-Eintrag):

   ```json
   {
     "mcpServers": {
       "d-migrate": {
         "command": "d-migrate",
         "args": ["mcp", "serve", "--transport", "stdio",
                  "--stdio-token-file", "/pfad/stdio-tokens.yaml",
                  "--connection-config", "/pfad/.d-migrate.yaml"],
         "env": { "DMIGRATE_MCP_STDIO_TOKEN": "tok_local_dev" }
       }
     }
   }
   ```

**Ergebnis:** Der Client startet d-migrate als Unterprozess; der Agent sieht die
oben genannten Tools. Der Server blockiert, bis stdin schließt (Client beendet).

#### Variante B — lokaler HTTP-Server zum Ausprobieren

1. Starten Sie den Server auf der Loopback-Adresse, Auth zum Testen aus:

   ```bash
   d-migrate mcp serve --transport http --bind 127.0.0.1 --port 8080 \
       --auth-mode disabled
   ```

**Ergebnis:** Auf stderr erscheint `MCP HTTP server listening on 127.0.0.1:8080`;
der Server läuft bis `Strg+C`. `--auth-mode disabled` ist **strikt** auf
`127.0.0.1`/`::1` beschränkt — ein Nicht-Loopback-`--bind` wird abgelehnt.

#### Variante C — Produktivbetrieb über das Netzwerk (HTTP + JWT)

1. Mit Authentifizierung und öffentlicher HTTPS-Basis-URL starten:

   ```bash
   d-migrate mcp serve --transport http --bind 0.0.0.0 --port 8080 \
       --auth-mode jwt-jwks \
       --issuer https://idp.example.com/ \
       --jwks-url https://idp.example.com/.well-known/jwks.json \
       --audience d-migrate-mcp \
       --public-base-url https://migrate.example.com \
       --connection-config /etc/d-migrate/server.yaml \
       --cursor-keyring-file /etc/d-migrate/cursor-keyring.yaml \
       --approval-grants-file /etc/d-migrate/approval-grants.yaml
   ```

**Ergebnis:** Jeder Request wird per `Authorization: Bearer …` gegen den Issuer
geprüft. Ein Nicht-Loopback-`--bind` **verlangt** eine aktive Auth (sonst
Abweisung). Härtung (Quotas, Rate-Limiting, Audit) im
[Administrationshandbuch](administrationshandbuch.md#6-mcp-server-betrieb).

#### Genehmigungspflichtige Jobs freigeben

Schreibende Operationen können policy-bedingt eine **Freigabe** verlangen: Ein
`*_start`-Tool antwortet dann mit `POLICY_REQUIRED` und nennt
`approvalRequestId`, `payloadFingerprint` und die benötigten Scopes. Ein
Operator stellt daraufhin einen Grant in den Freigabe-Store aus, den `mcp serve`
über `--approval-grants-file` liest:

```bash
d-migrate mcp approval-grant issue \
    --file /etc/d-migrate/approval-grants.yaml \
    --tenant <tenant> --caller <principal-id> --tool data_import_start \
    --approval-request-id <aus POLICY_REQUIRED> \
    --payload-fingerprint <aus POLICY_REQUIRED> \
    --idempotency-key <des wartenden Aufrufs> \
    --scope <geforderter scope>
# Ausgabe: approvalToken=appr_…  /  expiresAt=…
```

Der Client wiederholt den Aufruf mit dem ausgegebenen `approvalToken`. Volle
Flag-Liste: [Anhang A.14](#a14-mcp-approval-grant-issue).

Variante für einen **synchronen** `POLICY_REQUIRED`-Fall — Korrelation über
`--approval-key`, eigenes Token mit fester Ablaufzeit und Audit-Provenienz:

```bash
d-migrate mcp approval-grant issue --file /etc/d-migrate/approval-grants.yaml \
    --tenant <tenant> --caller <principal-id> --tool data_import_start \
    --approval-request-id <id> --payload-fingerprint <fp> \
    --approval-key <des wartenden Aufrufs> --scope <scope> \
    --token appr_eigenes_token --expires-at 2026-07-01T00:00:00Z \
    --issuer-fingerprint ops-team --grant-source manual-review
# statt --expires-at alternativ: --ttl-seconds 600
```

#### Beispiel: Testdaten über MCP erzeugen

**Ziel:** Aus einer bereits konfigurierten Verbindung (`--connection-config`)
automatisiert synthetische Testdaten erzeugen lassen — derselbe Ablauf, den
ein KI-Agent für "erzeuge mir Testdaten für Tabelle X" durchläuft. Fünf
Tool-Aufrufe, in dieser Reihenfolge:

1. **Schema reverse-engineeren** (`schema_reverse_start`, Job-Tool):

   ```json
   {"connectionId": "dmigrate://tenants/default/connections/<name>",
    "idempotencyKey": "seed-run-1"}
   ```

   Liefert `jobId` + `resourceUri`.

2. **Job pollen** (`job_status_get`) mit derselben `jobId`, bis `status`
   `SUCCEEDED` ist. Die Antwort trägt `artifacts[]`: an erster Stelle das
   reverse-engineerte Schema, an zweiter den Reverse-Report mit den Hinweisen
   des Readers (etwa `R202`, `R205`; Artefakt-Art `REVERSE_REPORT`). Nehmen
   Sie Artefakte nur aus einem Job mit `SUCCEEDED`.

3. **Katalogisiertes Schema finden** (`schema_list`). Der Filter `jobId`
   erwartet die **Job-URI** — die `resourceUri` aus Schritt 1, nicht die
   bloße `jobId` (mit ihr bleibt die Liste leer):

   ```json
   {"jobId": "<resourceUri aus Schritt 1>"}
   ```

   Die Antwort trägt `schemas[].resourceUri` — das ist die `schemaRef`,
   die `testdata_plan` erwartet (**nicht** die rohe Artefakt-URI aus
   Schritt 2).

4. **Plan erzeugen** (`testdata_plan`, KI-Tool, Scope `dmigrate:ai:execute`):

   ```json
   {"approvalKey": "seed-run-1", "schemaRef": "<resourceUri aus Schritt 3>",
    "targetDialect": "POSTGRESQL"}
   ```

   Liefert `testdataPlanResourceUri` — ein unveränderliches Plan-Artefakt,
   noch keine Daten.

5. **Plan ausführen** (`testdata_execute`, KI-Tool, Scope `dmigrate:ai:execute`):

   ```json
   {"approvalKey": "seed-run-1", "targetDialect": "POSTGRESQL",
    "planRef": "<testdataPlanResourceUri aus Schritt 4>",
    "targetTable": "<tabelle>", "outputFormat": "csv"}
   ```

   Verlangt die Policy für `testdata_execute` eine Freigabe, kommt
   `POLICY_REQUIRED` mit `approvalRequestId` + `payloadFingerprint` zurück
   — genau der oben beschriebene Fall. Freigabe erteilen (Operator, aus
   einem separaten Terminal mit Zugriff auf `--approval-grants-file`):

   ```bash
   d-migrate mcp approval-grant issue --file /etc/d-migrate/approval-grants.yaml \
       --tenant default --caller <principal-id aus dem Token> \
       --tool testdata_execute \
       --approval-request-id <aus POLICY_REQUIRED> \
       --payload-fingerprint <aus POLICY_REQUIRED> \
       --approval-key seed-run-1 --scope dmigrate:ai:execute
   # Ausgabe: approvalToken=appr_…
   ```

   `testdata_execute` mit demselben `approvalKey` und zusätzlich
   `"approvalToken": "<Ausgabe von oben>"` erneut aufrufen — liefert jetzt
   `testdataArtifactId` + `testdataResourceUri` (das erzeugte Testdaten-
   Artefakt, importierbar z. B. über `data_import_start`).

**Stolperstein bei containerisiertem Betrieb:** Läuft `mcp serve` unter
einer anderen OS-User-ID als der Aufruf von `mcp approval-grant issue`
(typisch: Server im Container, CLI auf dem Host), muss
`--approval-grants-file` für **beide** Prozesse lesbar bleiben — d-migrate
sorgt selbst dafür, dass die Datei nach jedem `issue` für alle lesbar
bleibt (`rw-r--r--`); bei einem manuell abweichend gesetzten Dateimodus
(z. B. über ein Bind-Mount mit restriktiveren Rechten) meldet der Server
`POLICY_REQUIRED`/den Retry weiterhin, aber die Freigabe wird nie
gefunden.

#### Weitere Server-Optionen — mit Beispiel

```bash
# Auth per Token-Introspection (RFC 7662) statt JWKS; Origin-Allowlist;
# persistentes State-Verzeichnis + Aufräum-Retention + Operations-Timeout
d-migrate mcp serve --transport http --bind 0.0.0.0 --port 8080 \
    --auth-mode jwt-introspection \
    --issuer https://idp.example.com/ \
    --introspection-url https://idp.example.com/oauth2/introspect \
    --introspection-client-id d-migrate \
    --introspection-client-secret "$IDP_SECRET" \
    --audience d-migrate-mcp --public-base-url https://migrate.example.com \
    --allow-origin https://app.example.com \
    --mcp-state-dir /var/lib/d-migrate/mcp \
    --mcp-state-orphan-retention 48h \
    --operation-timeout-seconds 120
```

**Hinweise:**

- **Mehrinstanz-HTTP** braucht ein stabiles Cursor-Keyring (für HMAC-versiegelte
  Cursor):

  ```bash
  d-migrate mcp cursor-key generate --kid key-2026 > cursor-keyring.yaml
  d-migrate mcp cursor-key validate --cursor-keyring-file cursor-keyring.yaml
  ```

- **Zustand und Dateien:** `--mcp-state-dir` bestimmt, wo hochgeladene Inhalte
  und Artefakte abgelegt werden; ohne Angabe ein temporäres, beim Stoppen
  gelöschtes Verzeichnis. `--mcp-state-orphan-retention` steuert das Aufräumen
  verwaister Dateien beim Start (Standard 24h). Mit `server.state` müssen Sie ein
  bestehendes Verzeichnis angeben oder S3 nutzen, sonst startet der Server nicht
  ([Administrationshandbuch §6.3](administrationshandbuch.md#63-konfigurations-flags-referenz)).
- **Sicherheit:** `--auth-mode disabled` nur lokal; im Netzbetrieb JWT + HTTPS.
  Verbindungen secret-frei über `--connection-config` referenzieren.
- Alle Server-/Admin-Optionen: [Anhang A.13–A.16](#a13-mcp-serve). MCP-Protokoll,
  Tool-Katalog und Resource-/Auth-Verträge: [API-Referenz §4 (MCP)](api-referenz.md#4-mcp-server-referenz);
  Betrieb und Härtung: [Administrationshandbuch](administrationshandbuch.md#6-mcp-server-betrieb).

### 3.16 Geodaten (Spatial) modellieren und übertragen

**Ziel:** Eine Tabelle mit Geometrie-Spalte beschreiben und passendes
Spatial-DDL für das Zielsystem erzeugen.

**Voraussetzungen:** Ein Zielsystem mit Spatial-Unterstützung (PostGIS,
MySQL Spatial, SpatiaLite, SQL Server, Oracle Spatial).

**Vorgehen:**

1. Beschreiben Sie die `geometry`-Spalten — `geometry_type` legt die Geometrie
   fest (hier `point`, `linestring` und `polygon`):

   ```yaml
   tables:
     places:
       columns:
         id:       { type: identifier, auto_increment: true }
         name:     { type: text, max_length: 100, required: true }
         location: { type: geometry, geometry_type: point, srid: 4326 }
         route:    { type: geometry, geometry_type: linestring, srid: 4326 }
         area:     { type: geometry, geometry_type: polygon, srid: 4326 }
       primary_key: [id]
   ```

2. Erzeugen Sie DDL mit dem passenden Spatial-Profil:

   ```bash
   # PostgreSQL (postgis ist hier Default)
   d-migrate schema generate --source places.yaml --target postgresql

   # SQLite (spatialite muss explizit gewählt werden — Default ist none)
   d-migrate schema generate --source places.yaml --target sqlite \
       --spatial-profile spatialite
   ```

**Ergebnis:** Die Geometrie wird ins zieltypische Format überführt.

**Beim Übertragen von Geodaten nach oder aus SQLite** hängen `data export`,
`data import` und `data transfer` an der Extension: Nur wenn die Verbindung sie
anfordert (`sqlite:///pfad.db?spatialite=true`), liest d-migrate die Geometrie
als WKB und schreibt sie als Geometrie zurück. Ohne den Parameter bewegt es den
rohen Inhalt der Spalte — SpatiaLite führt dort ein eigenes Binärformat, das ein
anderes Zielsystem nicht als Geometrie deuten kann. PostgreSQL, MySQL und SQL
Server brauchen keinen solchen Schalter.

Welche Spalten dabei als Geometrie gelten, entscheidet SpatiaLites
`geometry_columns`, nicht der deklarierte Spaltentyp: SQLite erzwingt keine
Typen, und eine Spalte, die nur `POINT` heißt, bleibt unberührt.

PostgreSQL/PostGIS — die Geometrie-Spalten stehen **inline** in der Tabelle:

```sql
-- Generated by d-migrate
-- Source: neutral schema v1.0.0 "GeoDemo"
-- Target: postgresql

-- [I001] Table 'places' uses PostGIS geometry types. Ensure PostGIS extension is installed on the target database.
CREATE TABLE "places" (
    "id" SERIAL,
    "name" VARCHAR(100) NOT NULL,
    "location" geometry(Point, 4326),
    "route" geometry(LineString, 4326),
    "area" geometry(Polygon, 4326),
    PRIMARY KEY ("id")
);
```

SQLite/SpatiaLite — die Tabelle wird **ohne** Geometrie-Spalten angelegt; diese
kommen anschließend per `AddGeometryColumn()` dazu. Eine Spalte mit
`required: true` bekommt dabei ein sechstes Argument (`1`) und entsteht als
`NOT NULL`:

```sql
-- Generated by d-migrate
-- Source: neutral schema v1.0.0 "GeoDemo"
-- Target: sqlite

CREATE TABLE "places" (
    "id" INTEGER PRIMARY KEY AUTOINCREMENT,
    "name" TEXT NOT NULL
);

SELECT AddGeometryColumn('places', 'location', 4326, 'POINT', 'XY');

SELECT AddGeometryColumn('places', 'route', 4326, 'LINESTRING', 'XY');

SELECT AddGeometryColumn('places', 'area', 4326, 'POLYGON', 'XY');
```

**Hinweise:**

- Das Profil muss zum Ziel passen: `postgresql` → `postgis` (Default),
  `mysql`, `mssql` und `oracle` → `native` (Default), `sqlite` → `spatialite`;
  `none` lässt Geometrie aus. Unzulässige Kombination (z. B. `mysql` +
  `postgis`) → **Exit 2**.
- **Oracle** kennt nur einen Geometrietyp (`SDO_GEOMETRY`) und trägt weder
  Untertyp noch SRID an der Spalte — beides steckt im einzelnen Wert. Ein
  angegebener `geometry_type` oder `srid` wird deshalb mit `[W120]` gemeldet
  und nicht spaltenseitig erzwungen. **Beim Übertragen von Geodaten nach
  Oracle** nimmt `data transfer` die SRID deshalb aus dem Quellschema, wenn
  die Zieltabelle keine führt — sonst kämen die Geometrien ohne
  Koordinatensystem an. Der räumliche Index landet in der
  **post-data**-Phase: Oracle leitet das Koordinatensystem aus den
  vorhandenen Zeilen ab und kann den Index auf einer leeren Tabelle nicht
  anlegen. Erzeugen Sie das DDL deshalb mit `--split pre-post` und spielen Sie
  `pre-data` → Daten → `post-data` in dieser Reihenfolge ein
  ([3.2](#32-sql-für-eine-zieldatenbank-erzeugen)). Scheitert der Index doch,
  räumt er sich selbst ab — die Tabelle bleibt beschreibbar.
- PostGIS benötigt die PostGIS-Erweiterung in der Zieldatenbank (Hinweis
  `[I001]`); die SpatiaLite-`AddGeometryColumn()`-Aufrufe setzen die geladene
  SpatiaLite-Erweiterung voraus.
- **Auf SpatiaLite geht `required: true` an einer Geometriespalte** — sie
  entsteht als `NOT NULL`, und eine Zeile ohne Geometrie wird abgewiesen. Was
  dort **weiterhin** die ganze Tabelle mit `[E052]` blockiert, ist alles, was
  `AddGeometryColumn()` nicht ausdrücken kann:

  | An der Geometriespalte | Grund |
  |---|---|
  | `unique: true` | die Funktion legt keinen Unique-Index an |
  | ein `default` | sie nimmt keinen Default entgegen |
  | ein Fremdschlüssel (`references`) | sie schreibt keine `REFERENCES`-Klausel |
  | die Spalte im `primary_key` | die Spalte entsteht erst **nach** dem `CREATE TABLE` |
  | ein tabellenweiter Constraint auf ihr | dieselbe Ursache |

  Bei `schema migrate` gilt dieselbe Liste — dort blockiert `[E052]` den
  **ganzen** Plan, nicht nur die Tabelle. Zwei Fälle kommen hinzu: eine
  `required`-Geometriespalte an eine **bestehende** Tabelle anzuhängen bleibt
  blockiert (SpatiaLite füllt die vorhandenen Zeilen mit einem Wert, der keine
  gültige Geometrie ist), und jede Änderung, die SQLite über einen
  Tabellen-Neubau erledigt (Nullbarkeit, Typ, Default, Schlüssel,
  Constraints), blockiert an einer Tabelle mit Geometriespalte — der Neubau
  nähme ihr die SpatiaLite-Registrierung. Legen Sie solche Tabellen in diesem
  Fall neu an und übertragen Sie die Daten.
- **Kommt Ihre PostGIS-Spalte beim `schema reverse` ohne Untertyp und ohne
  SRID zurück?** Dann liegt PostGIS wahrscheinlich in einem eigenen Schema,
  das nicht im `search_path` steht: d-migrate liest Untertyp und SRID aus der
  Sicht `geometry_columns`, und die löst dort nicht auf. Der Bericht sagt das
  mit `R405`. Nehmen Sie das PostGIS-Schema in den `search_path` auf — für die
  Verbindung oder dauerhaft für die Datenbank:

  ```sql
  ALTER DATABASE meine_db SET search_path = public, postgis;
  ```

  Oder deklarieren Sie Untertyp und SRID an der Spalte in der Schemadatei.
  Ohne beides entsteht auf dem Ziel eine Geometrie ohne Koordinatensystem —
  auf SQL Server planares `geometry` statt `geography`, und der räumliche
  Index entfällt dort (`E057`).
- **Oracle:** fehlt die Zeile in `USER_SDO_GEOM_METADATA`, meldet der Reverse
  den verlorenen SRID mit `R370` und nennt den Ausweg, der zum Fall passt
  (siehe den Oracle-Abschnitt unter „Warum verliert mein Oracle-Reverse die
  SRID meiner Geometriespalte?").
- **Eine PostGIS-`geography`-Spalte kommt als `geometry` zurück** — mit ihrem
  Untertyp und ihrem SRID aus `geography_columns`, und mit `R403` im Bericht.
  d-migrates Modell kennt nur **eine** Geometrie. Was das für Sie heißt, hängt
  am Ziel:

  | Ziel | Ergebnis |
  |---|---|
  | PostgreSQL | `geometry(Point, 4326)` — Abstände und Flächen rechnen dort **planar**, nicht auf dem Ellipsoid |
  | SQL Server | `geography` — der Typ wird dort über den SRID gewählt (4000–4999 ⇒ geodätisch) |
  | MySQL, SQLite, Oracle | der jeweilige Geometrietyp; keiner der drei unterscheidet planar von geodätisch am Spaltentyp |

  Brauchen Sie auf einem PostgreSQL-Ziel wieder `geography`, ändern Sie den
  Spaltentyp dort nach dem Einspielen von Hand. Die **Werte** überträgt
  `data transfer` in beiden Richtungen: aus einer `geography`-Spalte gelesen
  und in eine `geography`-Spalte geschrieben, mit ihrem SRID.
- Erlaubte `geometry_type`-Werte und die Grenzen stehen in
  [Anhang F.4](#f4-spatial-typen); Profil-Details in
  [Anhang A.4](#a4-schema-generate).

### 3.17 Views und Materialized Views mitnehmen

**Ziel:** (Materialized) Views in die Zieldatenbank übernehmen.

**Voraussetzungen:** Ein Schema mit `views` (aus einer DB per
`schema reverse --include-views` erfassbar).

**Vorgehen:**

1. Beschreiben Sie die View:

   ```yaml
   views:
     active_orders:
       query: "SELECT id FROM orders WHERE status = 'pending'"
     monthly_revenue:
       materialized: true
       refresh: on_demand          # nur PostgreSQL
       query: "SELECT date_trunc('month', ordered_at) AS m, sum(total) FROM orders GROUP BY 1"
   ```

2. Erzeugen Sie das DDL — mit `--split pre-post` landen Views in der
   post-data-Phase:

   ```bash
   d-migrate schema generate --source schema.yaml --target postgresql --split pre-post
   ```

**Ergebnis:** Normale Views werden auf allen Dialekten erzeugt. Materialized
Views sind nativ nur auf PostgreSQL; auf MySQL, SQLite und MS SQL Server werden
sie als normale View erzeugt (Warnung **W103**).

**Hinweise:**

- `refresh: on_demand|on_commit` gilt nur für PostgreSQL.
- In **diff-basierten Migrationen** (`schema migrate`) werden Materialized Views
  blockiert, bis ein eigener Refresh-/Staleness-Vertrag existiert — sie werden
  dort nicht als normale View gerendert.
- **SQLite:** Eine Tabelle, die SQLite nur über einen Neubau ändern kann (Nullbarkeit,
  Typ, Constraints), baut `schema migrate` neu auf. Dabei löscht und legt es jede
  Sicht neu an, die die Tabelle im Abfragetext nennt — auch über andere Sichten und
  auch ohne `dependencies`. Der Text wird nach Bezeichnern durchsucht (Namen in
  Literalen und Kommentaren zählen nicht); im Zweifel wird eine Sicht eher einmal zu
  viel neu angelegt. Grenzen: Bezüge, die nur ein Trigger-Rumpf nennt, erkennt das
  nicht; eine materialisierte Sicht, die die Tabelle im Text nennt, blockiert den
  Neubau (auch bei einem bloß gleichnamigen Spaltennamen); eine **neue** Sicht über
  einer ebenfalls neuen Tabelle wird vor dieser angelegt, wenn zwei weitere Tabellen
  neu gebaut werden — legen Sie die Tabelle in einem eigenen Lauf an. Deklarieren Sie
  `dependencies.tables` an einer Sicht, verlangt eine Spaltenänderung weiterhin auch
  `dependencies.columns` (sonst blockiert `VIEW_DEPENDS_ON_TABLE_LACKS_COLUMN_DEPS`).
- **SQLite, eindeutiger Index:** Ein `CREATE UNIQUE INDEX` liest `schema reverse` als
  **Index** mit `unique: true` zurück, nicht als `unique` an der Spalte; nur ein
  `UNIQUE`-Constraint (`UNIQUE` an der Spalte oder in der Tabelle) wird `unique` bzw.
  Constraint. Ein eindeutiger Index, den Datei und Datenbank gleich beschreiben, erzeugt
  deshalb keine Operation, und `schema migrate --execute` führt eine additive Änderung
  daneben aus. Index und Constraint sind in SQLite verschiedene Objekte; ein Wechsel ist
  ein Tabellenneubau und gilt als Änderung.
  - **Abweichende Schreibweise:** trägt Ihre Datei `unique: true` an einer Spalte, deren
    Datenbank dafür einen `CREATE UNIQUE INDEX` führt, plant `schema migrate` einen Neubau
    der Tabelle (Constraint anlegen, Index löschen). `--execute` führt ihn aus (Exit `0`),
    allein oder neben einer weiteren Änderung an derselben Tabelle: die Tabelle trägt danach
    den `UNIQUE`-Constraint statt des Indexes, ein zweiter Lauf plant nichts, und
    `schema rollback` stellt den Index wieder her. Wollen Sie den Neubau vermeiden, ziehen Sie
    die Datei mit `schema reverse` neu oder schreiben Sie die Spalte als
    `indices: [{ unique: true }]`.
  - **Index neben einem Neubau:** Legt ein Lauf neben einem Tabellenneubau einen Index an
    oder entfernt einen, übernimmt der Neubau das: er legt die Indizes der Zieltabelle selbst
    an, und `--execute` endet mit Exit `0`. Das gilt für gewöhnliche Indizes und für
    `FULLTEXT`-Indizes derselben Tabelle: der Neubau räumt die FTS5-Objekte der Datenbank ab und baut die der
    Datei genau einmal auf. Kann FTS5 für die Tabelle nicht gebaut werden (`WITHOUT ROWID`, Spalte `rank`),
    läuft der Neubau mit Warnung `W132` ohne FTS5, und `--execute` endet mit Exit `5`, weil die Datei einen
    `FULLTEXT`-Index verlangt, den die Tabelle nicht tragen kann. Eine Änderung an einer **anderen** Tabelle neben dem Neubau
    blockiert `--execute` mit Exit `8` (`TRANSACTION_SCOPE_UNSUPPORTED`, die Datenbank bleibt unverändert).
  - **`WITHOUT ROWID`:** ein Tabellenneubau behält das Merkmal der **Datenbank**, im Plan wie im
    erzeugten Rollback: eine Tabelle `WITHOUT ROWID` bleibt es, eine Rowid-Tabelle bleibt eine Rowid-Tabelle.
    `schema migrate` plant das Merkmal selbst nicht: es ändert eine bestehende Tabelle weder hinzu noch weg,
    und die Datei ändert es beim Neubau nicht. Führt die Datei `metadata: { without_rowid: true }` für eine
    Tabelle, die in der Datenbank eine Rowid-Tabelle ist, läuft die Migration weiter (Exit `0`) und meldet
    `W164` im Feld `diagnostics` des Reports (`--report`, auch mit `--plan-only`); eine fehlende oder
    `false`-Angabe der Datei meldet nichts. `schema generate` und das Anlegen einer neuen Tabelle schreiben
    `WITHOUT ROWID`, wenn die Datei es verlangt. Eine Tabelle ohne `PRIMARY KEY` oder mit `AUTOINCREMENT`
    lehnt SQLite dabei selbst ab.
  - **Ausdrucks-Index:** ein Index über einen Ausdruck (`lower(a)`) erzeugt keine Operation, wenn Datei und Datenbank
    ihn gleich ausdrücken. `schema reverse` schreibt den Ausdruck ohne die eine äußere Klammer, die der Generator setzt;
    Klammern, die zum Ausdruck gehören (`(a) || (b)`), bleiben. Eine Datei mit `(lower(a))` gilt gegen die
    Datenbank als geändert: schreiben Sie `lower(a)` oder ziehen Sie die Datei mit `schema reverse` neu.
    `COLLATE` gehört nicht zum Modell: `a COLLATE NOCASE` ist ein Schlüssel auf der Spalte `a`, und `schema reverse`
    lässt ein nachgestelltes `COLLATE` weg. Kommentare im Katalogtext eines Ausdrucks entfallen ebenfalls; ein
    Kommentar im `expression`-Text Ihrer Datei gilt dagegen als Unterschied (`schema migrate` plant `DROP INDEX` +
    `CREATE INDEX`); schreiben Sie den Ausdruck ohne Kommentar. Ein `--`-Kommentar dort bleibt gültiges DDL: der
    Generator setzt die schließende Klammer auf eine neue Zeile.
- **SQLite, Tabellenneubau und Spaltentypen:** SQLite legt viele Typen in derselben Speicherklasse
  ab (`text(n)`, `char`, `date`, `uuid`, `json`, … als `TEXT`, `boolean` als `INTEGER`, `decimal`
  als `REAL`). `schema migrate` plant eine Verengung wie `text(64)` → `text(32)` deshalb nicht als
  Typänderung, und ein Neubau, den ein anderer Grund auslöst, kopiert solche Spalten unverändert;
  ein echter Typwechsel (`integer` → `text`) blockiert weiter. `schema compare` (strikt) meldet die
  Verengung weiterhin.
- **Zahlen-Defaults und `boolean`-Defaults:** Ein `default`, den Datei und Datenbank gleich
  ausdrücken, ist keine Änderung — auf allen Dialekten, wenn nur die Darstellung der
  Zahl abweicht (`0` in der Datei gegen `0` aus dem Katalog, `2.0` gegen `2`, `1e3` gegen
  `1000`), und auf SQLite zusätzlich für `boolean`: SQLite legt `boolean` als `INTEGER` ab,
  `default: false` gilt deshalb gegen `0` in der Datenbank als unverändert. Ein anderer
  Wert, ein hinzugefügter oder ein entfernter Default bleibt eine Änderung. Das gilt auch für
  `schema compare`: ein Zahlen-Default, der nur in der Darstellung abweicht (`0` gegen `0.0`), ist dort keine Differenz. **Grenze:** eine Ganzzahl über der Genauigkeit von
  `double` (etwa `99999999999999999999` als SQLite-Default) liest SQLite als
  Gleitkommazahl zurück und gilt weiter als verschieden; ebenso liefert der PostgreSQL-Reader einen
  negativen oder großen `bigint`-Default als Text, dort greift die Zahlenregel nicht.
- Vollständige View-Felder (inkl. `columns`, `dependencies`): [Anhang F.11](#f11-views).

### 3.18 Trigger, Procedures und Functions mitnehmen

**Ziel:** Programmierbare Objekte (Trigger, Stored Procedures, Functions)
übernehmen.

**Voraussetzungen:** Ein Schema mit `triggers`/`procedures`/`functions` (aus
einer DB per `schema reverse --include-triggers`/`--include-procedures`/
`--include-functions` bzw. `--include-all` erfassbar).

**Vorgehen:**

1. Beschreiben Sie die Objekte — der Rumpf (`body`) steht im Quell-Dialekt,
   den `source_dialect` benennt:

   ```yaml
   functions:
     order_count:
       returns: { type: integer }
       language: sql
       body: "SELECT count(*) FROM orders;"
       source_dialect: postgresql
   procedures:
     touch_order:
       parameters: [ { name: p_id, type: integer, direction: in } ]
       language: sql
       body: "UPDATE orders SET updated_at = CURRENT_TIMESTAMP WHERE id = p_id;"
       source_dialect: postgresql
   triggers:
     trg_orders_touch:
       table: orders
       event: update
       timing: before
       for_each: row
       body: "SET NEW.updated_at = CURRENT_TIMESTAMP;"
       source_dialect: postgresql
   ```

2. Erzeugen Sie das DDL mit `--split pre-post`, damit Trigger/Routinen in die
   post-data-Phase kommen und einen Datenimport nicht stören:

   ```bash
   d-migrate schema generate --source schema.yaml --target postgresql --split pre-post
   ```

**Ergebnis:** `pre-data` (Tabellen) und `post-data` (Trigger/Routinen) sind
getrennt (Import-Reihenfolge: pre-data → Daten → post-data, siehe
[3.7, Hinweise](#37-daten-in-eine-datenbank-laden-import)). Der `source_dialect`
entscheidet, ob ein Objekt sauber rendert oder blockiert.

**PostgreSQL** (`source_dialect: postgresql` → sauber) — `schema.post-data.sql`:

```sql
CREATE OR REPLACE FUNCTION "order_count"() RETURNS INTEGER AS $$
SELECT count(*) FROM orders;
$$ LANGUAGE sql;

CREATE OR REPLACE PROCEDURE "touch_order"("p_id" INTEGER) AS $$
UPDATE orders SET updated_at = CURRENT_TIMESTAMP WHERE id = p_id;
$$ LANGUAGE sql;

-- Trigger = eigene Trigger-Funktion + CREATE TRIGGER
CREATE OR REPLACE FUNCTION "trg_fn_trg_orders_touch"() RETURNS TRIGGER AS $$
SET NEW.updated_at = CURRENT_TIMESTAMP;
$$ LANGUAGE plpgsql;

CREATE TRIGGER "trg_orders_touch"
    BEFORE UPDATE ON "orders"
    FOR EACH ROW
    EXECUTE FUNCTION "trg_fn_trg_orders_touch"();
```

**MySQL** (Objekte mit `source_dialect: mysql`, Body in MySQL-Syntax) — MySQL
kapselt jedes Objekt in `DELIMITER`-Blöcke:

```sql
DELIMITER //
CREATE FUNCTION `order_count`()
RETURNS INTEGER
BEGIN
RETURN (SELECT count(*) FROM orders);
END //
DELIMITER ;

DELIMITER //
CREATE TRIGGER `trg_orders_touch`
    BEFORE UPDATE ON `orders`
    FOR EACH ROW
BEGIN
SET NEW.updated_at = NOW();
END //
DELIMITER ;
```

**SQLite** (`source_dialect: sqlite`) — Trigger werden unterstützt:

```sql
CREATE TRIGGER "trg_orders_touch"
    AFTER UPDATE ON "orders"
    FOR EACH ROW
BEGIN
UPDATE orders SET updated_at = CURRENT_TIMESTAMP WHERE id = NEW.id;
END;
```

Functions und Procedures kennt SQLite **nicht** — sie werden übersprungen und im
Report als **E054** vermerkt:

```sql
-- [E054] Function 'order_count' cannot be created via DDL in SQLite.
-- Hint: Register custom functions programmatically via the SQLite C API or your application's SQLite driver.
-- [E054] Procedure 'touch_order' cannot be created in SQLite.
-- Hint: Implement procedure logic at the application level.
```

**Cross-Dialect** (Body in falschem `source_dialect`, z. B. PostgreSQL-Body →
`--target mysql`): d-migrate übersetzt Routinen-Bodies **nicht** automatisch,
überspringt das Objekt und schreibt einen **E053**-Hinweis statt DDL:

```sql
-- [E053] Trigger 'trg_orders_touch' was written for 'postgresql' and must be manually rewritten for MySQL.
-- Hint: Rewrite the trigger body using MySQL-compatible syntax.
```

**Hinweise:**

- **Body nicht auto-übersetzt:** Nur bei **passendem** `source_dialect` rendert
  d-migrate sauber; sonst **E053** (manuell umschreiben). Einfache Transformationen
  greifen, komplexe Bodies nicht.
- **SQLite:** keine Stored Functions/Procedures (**E054**) — Logik gehört in die
  Anwendung; Trigger sind unterstützt.
- **SQL Server:** T-SQL-Rümpfe rendern als `CREATE OR ALTER`. Was T-SQL nicht
  kennt, bleibt **E053**: `BEFORE`-Trigger, zeilenweise Trigger und eine
  `WHEN`-Bedingung gibt es dort nicht; Triggernamen gelten schemaweit, und
  überladene Routinen gibt es nicht — gleichnamige Objekte überschrieben sich
  sonst gegenseitig. Parametertypen trägt das neutrale Modell ohne Länge; ein
  `varchar(50)` kommt als `NVARCHAR(MAX)` wieder, also weiter, nie enger.
  Beim Zurücklesen übersprungen (mit Meldung) werden Routinen mit einer
  `WITH`-Optionsklausel wie `SCHEMABINDING` oder `EXECUTE AS`, mit einem
  tabellenwertigen Parameter und mehrteilige Tabellenfunktionen: für alle drei
  hat das neutrale Modell kein Feld, und ein Zurückschreiben verlöre sie still.
- **Oracle, Parametertypen:** Eine PL/SQL-Signatur trägt keine Länge, und der
  neutrale Parametertyp ist ein blanker Name. Wird eine gelesene Routine neu
  erzeugt, steht deshalb an manchen Parametern ein anderer Typ als im Original —
  am häufigsten `VARCHAR2` → `CLOB`. Die Richtung ist bewusst die breitere:
  `CLOB` nimmt an, was `VARCHAR2` annimmt, und zusätzlich lange Werte, an denen
  `VARCHAR2` in PL/SQL mit `ORA-06502` scheitert. Kollidieren kann das nicht —
  freistehende Oracle-Routinen lassen sich nicht überladen. Der Reverse meldet
  jeden solchen Parameter als **R368** mit Vorher und Nachher; prüfen Sie
  Aufrufer, wenn der genau deklarierte Typ für Sie zählt.
- **Oracle:** Ein Rumpf, den der Server nicht übersetzen kann, lässt das
  `CREATE OR REPLACE` **gelingen** — die Routine steht danach im Katalog und ist
  nicht aufrufbar. `schema migrate --execute` fragt deshalb nach dem Anwenden
  nach und bricht mit Exit `5` ab, wenn eines der angefassten Objekte nicht
  übersetzt ist; die Meldung nennt Objekt, Zeile, Spalte und den Oracle-Fehler
  (etwa `PLS-00201: identifier … must be declared`). Das DDL ist dann bereits
  angewandt: Sie korrigieren den Rumpf in Ihrer Schemadatei und fahren den Lauf
  erneut. Dass Oracle Abhängige nach einer Tabellenänderung vorübergehend auf
  `INVALID` stellt, ist davon **nicht** betroffen — das übersetzt der Server bei
  der nächsten Benutzung selbst neu und meldet d-migrate nicht.
- Ein Routine-Replace ohne bekannten alten Rumpf kann beim Rollback blockieren
  (siehe [3.5](#35-eine-schemaänderung-ausrollen-und-zurücknehmen)).
- Reverse erfasst diese Objekte nur mit `--include-triggers`/`--include-procedures`/
  `--include-functions` (oder `--include-all`). Vollständige Felder:
  [Anhang F.12](#f12-trigger) / [Anhang F.13](#f13-procedures-und-functions).

### 3.19 Datenintegrität mit Constraints absichern

**Ziel:** CHECK-, UNIQUE-, EXCLUDE- und zusammengesetzte Fremdschlüssel-
Constraints definieren.

**Voraussetzungen:** Ein Schema.

**Vorgehen:**

1. Beschreiben Sie die Constraints auf Tabellen-Ebene:

   ```yaml
   tables:
     orders:
       columns: { id: { type: identifier, auto_increment: true } }
       primary_key: [id]
       constraints:
         - { name: chk_total, type: check, expression: "total >= 0" }
         - { name: uq_cust_date, type: unique, columns: [customer_id, ordered_at] }
   ```

**Ergebnis:** Die Constraints werden im DDL erzeugt; die Validierung prüft die
Spaltenbezüge (z. B. **E012**, wenn eine CHECK-Expression eine unbekannte Spalte
nennt).

**Hinweise:**

- **EXCLUDE**-Constraints sind PostgreSQL-spezifisch und auf MySQL, SQLite und
  MS SQL Server nicht abbildbar (Blocker).
- Einfache Fremdschlüssel formuliert man direkt an der Spalte über `references`
  (siehe [3.1](#31-ein-schema-beschreiben-und-prüfen) /
  [Anhang F.5](#f5-referenzen)); ein Constraint vom Typ `foreign_key` dient
  **zusammengesetzten** Fremdschlüsseln.
- `expression` ist Raw-SQL (Trusted Input) und wird nicht umgeschrieben. Volle
  Felder: [Anhang F.7](#f7-constraints).
- **Aus einem Reverse** kommt der Ausdruck in neutraler Schreibweise: ohne
  MySQLs Zeichensatz-Introducer (`_utf8mb4'…'`) und Backticks, ohne SQL Servers
  `N'…'` und Klammer-Quoting. Die zurückgelesene Datei ist damit gültig — sonst
  läse die Validierung den Introducer als unbekannte Spalte (E012) — und der
  Ausdruck lässt sich auch gegen ein anderes Ziel erzeugen. Beim Erzeugen
  schreibt jeder Dialekt ihn wieder in seine eigene Schreibweise, MySQL etwa
  `"Menge"` als `` `Menge` ``.
- **Heißt eine Spalte wie ein in MySQL reserviertes Wort** (`key`, `order`,
  `mod`, `default`), setzt der MySQL-Generator ihre Backticks beim Erzeugen
  wieder — im neutralen Text steht der Name nackt. Nicht zurückgesetzt werden
  die Wörter, die dort auch am Anfang eines Ausdrucks Syntax sind (`not`,
  `case`, `binary`, `interval`, `distinct`, `null`, `true`, `false`,
  `current_timestamp` …): eine Spalte dieses Namens lehnt MySQL im CHECK ab.
  Für PostgreSQL, SQL Server und Oracle gibt es dieses Zurücksetzen nicht;
  dort entscheidet der Server.

### 3.20 Große Tabellen partitionieren

**Ziel:** Eine Tabelle nach `range`, `hash` oder `list` partitionieren.

**Voraussetzungen:** Ein Zielsystem mit Partitionierungsunterstützung.

**Vorgehen:**

1. Beschreiben Sie die Partitionierung an der Tabelle:

   ```yaml
   tables:
     orders:
       columns: { id: { type: identifier, auto_increment: true } }
       primary_key: [id]
       partitioning:
         type: range
         key: [ordered_at]
         partitions:
           - { name: orders_2025, from: ["'2025-01-01'"], to: ["'2026-01-01'"] }
   ```

**Ergebnis:** Partitionierungs-DDL für Ziele, die das Konzept unterstützen.

**Das gilt für beide Wege** — `schema generate` aus einer Schemadatei **und**
`schema migrate` gegen eine laufende Datenbank. Eine Tabelle, die neu entsteht,
entsteht auf beiden Wegen gleich partitioniert.

**Brauchen Sie eine weitere Partition — oder ist die älteste zu entfernen?**
Tragen Sie sie in der Schemadatei ein bzw. streichen Sie sie dort, und fahren
Sie `schema migrate`. Der Lauf führt die Änderung mit der Anweisung aus, die
Ihr Ziel dafür kennt: PostgreSQL legt die Kindtabelle an bzw. verwirft sie,
MySQL hängt sie an oder teilt die folgende auf (`REORGANIZE`), SQL Server
verschiebt die Grenze der Partition Function (`SPLIT` bzw. `MERGE RANGE`).

Vier Dinge dazu:

- **Eine Partition zu entfernen ist zerstörend** und verlangt
  `--allow-destructive`. Ohne die Option bricht der Lauf ab, ohne etwas
  auszuführen.
- **Eine Partition aufzuteilen oder zwei zusammenzulegen** — die neuen Grenzen
  decken denselben Bereich wie die alte — führen SQL Server und MySQL aus, und
  die Zeilen wandern mit. PostgreSQL meldet den Fall, statt ihn zu rendern:
  dort müsste die Kindtabelle weichen, und ihre Zeilen gingen mit.
- **Der Name einer Partition ist für die Zuordnung unerheblich**, ihre Grenzen
  sind es. SQL Server speichert keine Partitionsnamen; ein Reverse vergibt
  `p1`, `p2`, … in Grenzreihenfolge. Umbenennungen erzeugen deshalb keine
  Operation.
- **Strategie und Schlüssel lassen sich nicht ändern**, und bei `hash` auch
  nicht die Zahl der Eimer: ein anderer Modulus verteilt jede Zeile neu, statt
  eine Grenze zu verschieben. Wer das braucht, baut die Tabelle neu; der Lauf
  meldet es und führt es nicht aus.

**Hinweise:**

- Zielsysteme ohne Partitionierungsunterstützung blockieren mit **E055**
  („Partitioning is not supported in the target dialect").
- **Kann ein Ziel die Partitionierung nicht ausdrücken, bricht `schema migrate`
  ab, statt die Tabelle unpartitioniert anzulegen.** Das betrifft auch
  Definitionen ohne Partitionsgrenzen: PostgreSQL nähme in eine solche Tabelle
  keine einzige Zeile auf, und MySQL weist sie zurück.
- **Bei MySQL schließen Partitionierung und Fremdschlüssel einander aus.** Eine
  partitionierte Tabelle wird ohne ihre Fremdschlüssel angelegt, gemeldet mit
  **E065** — MySQL unterstützt beides nicht gemeinsam.
- **SQL Server partitioniert ausschließlich nach `range` über eine Spalte.**
  `list` blockiert dort mit **E055** — der Grund ist keine Einschränkung des
  Werkzeugs: SQL Server kennt nur RANGE.
- **`hash` lässt sich für SQL Server nachbauen**, mit
  `--mssql-hash-partitions computed_column`. Ohne die Option bleibt es beim
  Abbruch mit **E055**. Der Nachbau legt eine berechnete Spalte
  `dmg_hash_bucket` an und partitioniert nach ihr. Drei Dinge sollten Sie
  vorher wissen:
  - **Die Eimerspalte tritt in jeden eindeutigen Schlüssel der Tabelle** — SQL
    Server verlangt die Partitionsspalte dort. Das ändert die Bedeutung des
    Schlüssels nicht, solange die Hash-Spalte selbst darin vorkommt. Tut sie es
    nicht, bricht der Lauf mit **E067** ab, statt Ihnen einen schwächeren
    Schlüssel unterzuschieben.
  - **Die Zeilen liegen in anderen Partitionen als in der Quelle** (**W145**).
    SQL Server hasht anders. Für getrennte Ablage und Partition Elimination ist
    das gleichwertig; verlassen Sie sich nicht auf eine bestimmte Zuordnung.
  - **Ein Reverse liest die Emulation wieder als `hash`.** d-migrate erkennt
    die Eimerspalte an ihrem Namen und ihrem Ausdruck; sie erscheint nicht im
    zurückgelesenen Schema, und Primärschlüssel und Indizes kommen ohne sie
    zurück. Passt der Ausdruck nicht — etwa nach einer Änderung von Hand —,
    bleibt es beim `range`, und ein Index, der **nur** über der Eimerspalte
    liegt, entfällt mit **R366**.
  - Die Partitionen müssen einen vollständigen Eimersatz bilden: ein `modulus`,
    die `remainder` von `0` bis `modulus − 1` je einmal. Sonst **E068**.
  - Verweist eine andere Tabelle per Fremdschlüssel auf die partitionierte,
    bricht der Lauf mit **E069** ab. SQL Server verlangt für ein Fremdschlüssel-
    Ziel einen eindeutigen Schlüssel über genau den referenzierten Spalten — und
    genau den nimmt die Eimerspalte weg.

  Statt der Option können Sie den Modus auch dauerhaft in Ihre
  Konfigurationsdatei (Abschnitt 4.2) schreiben; er gilt dann für
  `schema generate` **und** `schema migrate`:

  ```yaml
  ddl:
    mssql:
      hash_partitions: computed_column
  ```

  Vorrang hat auch hier die Option vor der Datei. Ein Tippfehler im Wert bricht
  mit Exit 7 ab, statt still beim Abbruchverhalten zu bleiben.
- **Bei SQL Server entstehen zwei zusätzliche Objekte je Tabelle** — eine
  Partition Function und ein Partition Scheme (`pf_<tabelle>`, `ps_<tabelle>`),
  gemeldet mit **W144**. In SQL Server lassen sich diese Objekte zwischen
  Tabellen teilen; aus einem Schema, das die Partitionierung je Tabelle
  beschreibt, ist die Teilung nicht rekonstruierbar. Funktional gleichwertig,
  physisch mehr Objekte — wenn Sie die Teilung brauchen, führen Sie die Schemes
  hinterher zusammen.
- **Getrennte Ablage** verlangt bei SQL Server Filegroups. Ohne Angabe liegen
  alle Partitionen auf `PRIMARY`: die Partitionierung wirkt beim Abfragen
  (Partition Elimination), trennt aber die Ablage nicht. Legen Sie die
  Filegroups an und setzen Sie `--partition-storage <name>`.
- **Damit Sie die Filegroup nicht bei jedem Aufruf wiederholen müssen**, können
  Sie sie stattdessen in Ihre Konfigurationsdatei (Abschnitt 4.2) schreiben:

  ```yaml
  ddl:
    mssql:
      partition_storage: FG_DATA
  ```

  Ein mitgegebenes `--partition-storage` hat Vorrang vor der Datei, die Datei
  vor dem Standardwert. Der Wert gilt nur für `--target mssql`; andere Ziele
  kennen keine Filegroups und lesen ihn nicht. Ein leerer oder ungültiger Wert
  bricht mit Exit 7 ab, statt still auf `PRIMARY` auszuweichen.
- Vollständige Felder: [Anhang F.8](#f8-partitionierung).

**Tabellen-Optionen für MySQL-Ziele.** Erzeugte Tabellen tragen standardmäßig
`ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci`. Weicht Ihre
Datenbank davon ab, schreiben Sie die Werte in die Konfigurationsdatei:

```yaml
ddl:
  mysql:
    engine: MyISAM
    charset: latin1
    collation: latin1_german2_ci
```

Ein CLI-Flag gibt es dafür nicht — die Angaben beschreiben das Ziel, nicht den
einzelnen Aufruf. Sie gelten nur für `--target mysql`. Werte, die keine
Bezeichner sind, brechen mit Exit 7 ab; sie gehen unquotiert in `CREATE TABLE`.

### 3.21 Eigene Datentypen definieren (Enum, Composite, Domain)

**Ziel:** Wiederverwendbare `custom_types` nutzen.

**Voraussetzungen:** Ein Schema.

**Vorgehen:**

1. Definieren Sie die Typen und verweisen Sie aus Spalten darauf
   (Enum über `ref_type`):

   ```yaml
   custom_types:
     order_status: { kind: enum, values: [pending, shipped] }
   tables:
     orders:
       columns:
         id:     { type: identifier, auto_increment: true }
         status: { type: enum, ref_type: order_status }
       primary_key: [id]
   ```

2. Eine **Domain** verwenden Sie in einer Spalte genauso: `type: enum` und
   `ref_type: <Domain>`.

   ```yaml
   custom_types:
     positive_amount:
       kind: domain
       base_type: decimal
       precision: 10
       scale: 2
       check: "VALUE >= 0"
   tables:
     orders:
       columns:
         id:    { type: identifier, auto_increment: true }
         total: { type: enum, ref_type: positive_amount }
       primary_key: [id]
   ```

**Ergebnis:**

- **Enum** → PostgreSQL `CREATE TYPE … ENUM`, MySQL inline `ENUM(…)`,
  SQLite `TEXT` + `CHECK`, MS SQL Server `NVARCHAR(n)` + `CHECK`.
- **Composite** → PostgreSQL nativ (`CREATE TYPE … AS (…)`). MySQL, SQLite und
  MS SQL Server kennen keinen Composite-Typ; er wird übersprungen (**E054**),
  und die Spalten, die ihn nutzen, müssen Sie selbst abbilden (etwa als
  einzelne Spalten oder als JSON). Eine einstellbare Fallback-Strategie gibt
  es nicht.
- **Domain** → PostgreSQL nativ; bei anderen Dialekten nennt der
  Transformations-Report die gewählte Abbildung (SQLite, MySQL, MS SQL Server:
  Basistyp + `CHECK`).
- **Spalte vom Typ einer Domain** → PostgreSQL erzeugt die Spalte mit dem Typ der
  Domain (`"total" "positive_amount"`); MySQL, SQLite und MS SQL Server erzeugen
  die Spalte mit dem Basistyp und dem `CHECK` der Domain. Auf PostgreSQL plant
  `schema migrate` gegen die erzeugte Datenbank nichts, und `schema reverse`
  schreibt die Spalte wieder als `type: enum` mit `ref_type`, sodass `schema
  generate` aus der `reverse`-Datei die Domain-Spalte erhält.
- **Domain auf MySQL (`schema generate`):** Der `base_type` wird auf den MySQL-Typ des
  neutralen Typs abgebildet, auch wenn er ein PostgreSQL-Katalogname ist
  (`int4` → `INT`, `bool` → `TINYINT(1)`, `uuid` → `CHAR(36)`, `jsonb` →
  `JSON`, `bytea` → `BLOB`); `precision` und `scale` der Domain gelten
  (`numeric` mit `precision: 12`, `scale: 4` ergibt `DECIMAL(12,4)`). Ein
  Basistyp ohne Gegenstück (ein Array wie `integer[]`, `bit`, `varbit(n)`,
  `timetz`, `money`, `interval`, `inet` oder `numeric` ohne `precision`)
  erscheint als **E053**, die Spalte wird `TEXT`; Sie müssen den Typ dann selbst
  festlegen. Ein Zeitzonen-Basistyp (`timestamptz`) wird `DATETIME` mit
  Warnung **W100**. Die Nachkommastellen in `timestamptz(3)` oder `time(3)`
  übernimmt d-migrate nicht.

**Hinweise:**

- Vollständige Custom-Type-Felder (inkl. `composite`/`domain`-Beispiele):
  [Anhang F.9](#f9-custom-types).
- **Spalte vom Typ einer Domain auf PostgreSQL:**
  - Eine ältere `reverse`-Datei, die an einer Domain-Spalte den Basistyp führt
    (`type: integer`), gilt gegen die Datenbank als unverändert: `schema migrate`
    plant nichts (Exit 0). Umgekehrt verlangt eine Datei mit `ref_type` die
    Domain-Spalte; steht in der Datenbank an der Spalte der Basistyp, plant
    `schema migrate` ein `AlterColumnType` und endet mit Exit 8. `schema compare`
    zeigt den Unterschied zwischen Domain-Spalte und Basistyp-Spalte immer.
  - `schema reverse` nennt die Domain nur, wenn es sie selbst in `custom_types`
    führt (ein anderes Schema als das gelesene oder eine Erweiterung: die Spalte
    steht als Basistyp) **und** ihr Basistyp ein neutraler Typ ist, den die Spalte
    selbst trägt. Sonst steht die Spalte wie ohne Domain-Erkennung: als Basistyp bei
    einer Domain über `real`, `bit(n)`, `inet`, `interval`, `numeric` ohne
    `precision` oder einem Array über `varchar(n)`, und mit dem Namen der inneren
    Domain bei einer Domain über einer anderen Domain. Eine Datei in dieser Form gilt
    gegen die Datenbank als unverändert. Schreiben Sie für eine Domain über `real`,
    `bit(n)`, `inet`, `interval`, `numeric` ohne `precision`, ein Array über
    `varchar(n)` oder eine andere Domain den Basistyp an die Spalte, nicht
    `ref_type` auf die äußere Domain: `schema migrate` plant sonst bei jedem Lauf ein
    `AlterColumnType` (Exit 8). Löst die Prüfung einen von Hand geschriebenen
    `ref_type` auf, geht sie eine Stufe weit.
  - `schema validate` prüft einen Spalten-`default` und einen Fremdschlüssel einer
    Domain-Spalte gegen den Basistyp der Domain: eine `integer`-Domain nimmt
    `default: 5` und verweist auf eine `integer`-Spalte. `generation: identity`
    ist an einer Domain-Spalte nicht zulässig (**E130**).
  - `data seed` erzeugt für eine Domain-Spalte Werte des Basistyps, die den `CHECK`
    der Domain erfüllen. Verstanden werden Schranken (`VALUE >= 0`,
    `VALUE BETWEEN 1 AND 10`, auch mit `AND` verbunden), `VALUE <> ''`,
    `length(VALUE) > n`, Wertelisten (`VALUE IN ('a', 'b')`) und `VALUE IS NOT NULL`.
    Ein anderer `CHECK` (etwa ein regulärer Ausdruck), ein unerfüllbarer `CHECK` und
    eine Domain über einer Domain beendet den Lauf vor der ersten geschriebenen Zeile mit Exit 3 und einer Meldung, die
    Spalte, Domain und `CHECK` nennt — auch bei einer Spalte ohne `NOT NULL`. Geben
    Sie der Spalte dann mit `--rules` (`values`, `range`, `template`) die Werte vor — eine
    Regel für die Spalte nimmt sie von dieser Prüfung aus —,
    siehe [3.22](#322-testdaten-erzeugen-seed). Führt Ihre Datei die Spalte nur mit dem
    Basistyp (`type: integer`) und die Domain nur unter `custom_types`, kennt
    `data seed` den `CHECK` nicht und die Datenbank kann einen Wert abweisen.
  - `data import --schema` und `data transfer` behandeln die Domain-Spalte als ihren
    Basistyp; der Treiber meldet ebenfalls den Basistyp.
- **`schema migrate` mit Enum- und Domain-Typen auf SQLite:** SQLite hat kein
  Typ-Objekt. Eine Enum steht als `TEXT` + `CHECK` an der Spalte, eine Domain
  als ihr Basistyp + `CHECK` (`VALUE` wird durch die Spalte ersetzt). Der
  `CHECK` ist unbenannt. `CreateCustomType` und `DropCustomType` erzeugen
  deshalb keine Anweisung; der Lauf ist nicht blockiert. Eine Domain-Spalte, die
  Datei und Datenbank gleich ausdrücken, plant keine Typänderung
  (`AlterColumnType`) und löst keinen Tabellenneubau aus — gleich, über welchen
  Basistyp die Domain geht (`integer`, `boolean`, `decimal`, `float`, `binary`,
  `text`, …). Der Plan führt bei jedem Lauf eine `CreateCustomType`-Operation
  für die Domain; sie rendert nichts und löst keinen Neubau aus. Ändern Sie die
  Werte einer Enum oder `base_type`/`check` einer Domain und planen Sie gegen
  ein `file:`-Ziel des bisherigen Schemas, baut `schema migrate` jede Tabelle
  mit einer `ref_type`-Spalte neu auf (neuer `CHECK`, Daten bleiben
  erhalten). Der Rückweg gegen ein `file:`-Ziel ist nicht automatisch möglich
  (`ROLLBACK_NOT_POSSIBLE`).
  Gegen eine **Datenbank** erkennt `schema migrate` eine geänderte **Werteliste
  einer Enum** ebenfalls und baut die Tabelle mit neuem `CHECK` neu auf (Daten
  bleiben erhalten, der Folgelauf ist ohne Drift). Trägt eine Zeile einen Wert,
  den die neue Liste nicht mehr enthält, meldet der Lauf das vor dem Apply
  (`CHECK_PREFLIGHT_VIOLATIONS`) und lässt die Tabelle unverändert. Führen Sie
  das erzeugte SQL-Skript nicht in einer Shell aus, die nach einem Fehler
  weiterläuft: der Neubau würde die Tabelle dann leeren. Für eine Enum ist der
  Rückweg über `schema rollback` möglich.
  Dasselbe gilt für eine **Domain**, deren `CHECK` eine Werteliste ist
  (`VALUE IN ('a', 'b')`). Den `CHECK` einer Domain, der keine Werteliste ist
  (`VALUE >= 0`), meldet SQLite nicht zurück: gegen eine Datenbank bleibt eine
  solche Änderung unerkannt, der Lauf endet mit Exit 0, baut den `CHECK` nicht
  neu und warnt mit `SQLITE_CUSTOM_TYPE_VOCABULARY_UNVERIFIED`.
  Ein von Hand geschriebener, unbenannter Wertelisten-`CHECK` an einer Spalte,
  die Ihr Schema ohne diesen `CHECK` führt, wird beim Angleichen abgelöst — wie
  ein benannter `CHECK`, den das Schema nicht kennt. `composite` bleibt im Diff
  auf SQLite blockiert; `schema generate` überspringt ihn mit **E054**.
- **`schema migrate` mit benannten Typen auf PostgreSQL:** Ein Typ, den Datei
  und Datenbank gleich führen, ist kein Hindernis — auch wenn die Datei ihn
  anders schreibt als der Katalog (leere `fields`, kein `ordinal`, `required`
  oder `unique` an einem Composite-Feld, eine `description` am Typ). Beim
  Vergleich gegen ein Ziel zählt die `description` eines Typs nicht, denn
  keine Datenbank speichert sie. Für eine **Domain** gilt:

  - Der Basistyp zählt in seiner Neutralform: `bigint`, `int8` und `biginteger`
    sind derselbe Typ, ebenso `numeric`/`decimal`, `varchar`/`character varying`,
    `real`/`float`, `jsonb`/`json`, `bytea`/`binary`. `precision` und `scale`
    zählen nur bei `decimal`; eine Datei darf sie am Typ schreiben
    (`numeric(10,2)`) oder als Felder. Eine `precision: 32` an einer
    `integer`-Domain wird ignoriert.
  - Die Länge zählt: `varchar(50)` und `varchar(254)` sind verschieden, ebenso
    `char(n)` und `varchar(n)` und `timestamp(3)` gegen `timestamp`. Ohne Klammer
    gilt der Standard des Typs: `varchar` ist unbegrenzt und damit `text`, `char`
    ist `char(1)`, `timestamp` und `time` sind `(6)`. Das gilt für alle
    Dialekte, auch für `schema compare` zweier Dateien.
  - Ein Array (`integer[]`, `varchar(50)[]`) zählt als eigener Typ; `int4[]` und
    `integer[]` sind gleich. Mehrdimensionale Arrays (`integer[][]`) unterscheidet
    der Katalog nicht von `integer[]`.
  - Der Reader bringt den `check` auf die Schreibweise zurück, die Sie ihm geben
    (`VALUE >= 0` statt `((VALUE >= (0)::numeric))`).
  - `default`, `not_null` und `collation` einer Domain (`DEFAULT`, `NOT NULL`,
    abweichende Kollation) liest `schema reverse` aus dem Katalog, `schema generate`
    schreibt sie in `CREATE DOMAIN`, und `schema migrate` vergleicht sie. Der Standardwert
    zählt wie der einer Spalte (`5` und `5.0` sind gleich); die Kollation ohne
    Anführungszeichen, `C` und `"C"` sind dieselbe; ein Punkt gehört zum Namen
    (`en_US.utf8`), eine Kollation außerhalb von `pg_catalog` steht qualifiziert und
    gequotet (`"app"."ci"`). Eine Kollation `default`, die der des Basistyps gleicht,
    ist von einer fehlenden Kollation nicht zu unterscheiden. Ändert sich einer der drei Werte,
    blockiert der Plan wie jede Domain-Änderung mit Exit 8 — ändern Sie die Domain per
    `ALTER DOMAIN` von Hand (eine Kollation kennt `ALTER DOMAIN` nicht: legen Sie die Domain neu an). Das `NOT NULL` gehört der Domain: eine Spalte vom Typ der
    Domain erscheint in `schema reverse` nur mit `required: true`, wenn die Spalte selbst
    `NOT NULL` trägt. Auf MySQL, SQLite, SQL Server und Oracle, die keine Domain
    kennen, haben die drei Felder keine Wirkung.

  **Grenzen:** was der Server darüber hinaus umschreibt, bleibt in Katalogform
  und gilt als geändert und blockiert: `BETWEEN`, `IN (…)` (der Server macht
  `= ANY (ARRAY[…])` daraus), ein Cast an `VALUE` (etwa bei einer
  `varchar`-Domain), `AND`/`OR` ohne die Klammern, die der Server setzt
  (`(VALUE > 0) AND (VALUE < 10)`), Rechnungen mit Cast und negative Zahlen.
  Eine `schema reverse`-Datei, die für eine `varchar(n)`-, `char(n)`-
  oder Array-Domain nur `text` führt, gilt als geändert und blockiert mit
  Exit 8; ziehen Sie `schema reverse` neu. Gegen MySQL, SQLite und MSSQL
  erzeugt `schema generate` aus `timestamp(3)`/`time(3)` einen Typ ohne Genauigkeit. Ein Array-Basistyp hat auf
  MySQL, SQLite, MSSQL und Oracle kein Gegenstück. MySQL, SQLite und MSSQL
  weisen ihn in `schema generate` als **E053** aus, Oracle schreibt jede Domain
  als `CLOB` mit E053.

  Hat eine Domain mehrere `CHECK`-Constraints, liest `schema migrate` alle und
  fasst sie nach Constraint-Name geordnet zu einem Ausdruck zusammen, jedes
  Prädikat in Klammern: `(VALUE > 0) AND (VALUE < 10)`. Schreiben Sie den
  `check` in der Datei in genau dieser Form, gilt die Domain als unverändert;
  die Namen der Constraints führt das Schema nicht. Bei mehr als zehn
  unbenannten `CHECK`s folgt die Reihenfolge der Namen (`d_check1`, `d_check10`,
  `d_check2`), nicht der Schreibfolge. Ein `NOT VALID`-Constraint
  zählt mit seinem Prädikat, die Meldung `R407` weist ihn aus. Ein
  Wertelisten-`CHECK` (`VALUE IN (…)`) neben einem weiteren `CHECK` gilt nicht
  als Werteliste.
  Eine **echte** Änderung eines benannten Typs
  (andere Werte einer Enum, anderer `base_type` oder `check` einer Domain,
  anderer Typ oder weitere Felder eines Composite) plant `schema migrate` als
  `AlterCustomType`; PostgreSQL rendert sie nicht, der Plan blockiert mit
  Exit 8 (`DIALECT_UNSUPPORTED_OPERATION`). Ändern Sie so einen Typ mit
  passendem DDL von Hand (für eine Enum `ALTER TYPE … ADD VALUE`, für eine
  Domain `ALTER DOMAIN`) und lassen Sie `schema migrate` danach den Rest
  angleichen.

### 3.22 Testdaten erzeugen (Seed)

**Ziel:** Für ein Schema deterministisch reproduzierbare Testdaten
generieren und in eine Zieldatenbank einspielen — ohne eigene INSERT-
Skripte zu schreiben.

**Voraussetzungen:** Eine Zieldatenbank, deren Tabellen bereits gemäß dem
Schema angelegt sind (z. B. per `schema generate`/`schema migrate`).
`data seed` legt keine Tabellen an, es befüllt sie.

**Vorgehen:**

1. Erzeugen und importieren Sie Testdaten:

   ```bash
   d-migrate data seed --schema schema.yaml --target meine-db \
       --count 100 --seed 42 --locale de
   ```

**Ergebnis:** 100 Zeilen je Basistabelle des Schemas, in Fremdschlüssel-
sicherer Reihenfolge eingefügt. `unique`-Spalten enthalten keine
Duplikate, `enum`-Spalten ausschließlich deklarierte Werte. Der Lauf
gibt den verwendeten Seed aus (`Verwendeter Seed: 42`) — auch ohne
`--seed` bleibt ein Lauf damit im Nachhinein reproduzierbar.

**Hinweise:**

- **`--seed`** macht zwei Läufe mit demselben Schema byte-identisch.
  Ohne `--seed` wird ein zufälliger Seed gezogen und ausgegeben.
- **`--locale`** unterstützt aktuell `en` (Default) und `de`; ein anderer
  Wert bricht mit Exit 7 ab, statt still auf Englisch zurückzufallen.
- **Fremdschlüsselwerte referenzieren nur bei spaltenmodellierten FKs**
  (`column.references`) garantiert eine tatsächlich generierte Zeile der
  Zieltabelle. Constraint-modellierte (ggf. mehrspaltige) Fremdschlüssel
  fließen nur in die Tabellenreihenfolge ein — ihre Spalten erhalten
  gewöhnliche, unabhängige Zufallswerte ohne FK-Bezug.
- **Geometry- und Volltext-Spalten** (`tsvector`) werden in dieser Phase
  nicht generiert: nullable Spalten bleiben leer, eine `NOT NULL`-Spalte
  dieses Typs bricht den Lauf mit Exit 3 ab, statt einen falschen Wert
  einzusetzen.
- **`--ai-backend`** (KI-gestützte, kontextrelevante Werte) ist noch kein
  Flag von `data seed` — es kommt mit einer Folgephase des Befehls.

**Eigene Generierungsregeln je Spalte (`--rules`):**

Ohne `--rules` generiert `data seed` für jede Spalte einen typtypischen
Zufallswert. Mit `--rules <pfad>` überschreiben Sie das gezielt für
einzelne Tabelle.Spalte-Kombinationen — z. B. um realistischere
E-Mail-Domänen, einen plausiblen Altersbereich oder ein festes
Namensschema zu erzwingen:

```bash
d-migrate data seed --schema schema.yaml --target meine-db \
    --count 100 --seed 42 --rules rules.yaml
```

```yaml
# rules.yaml
rules:
  - table: users            # optional; weggelassen = gilt für jede Tabelle
    column: email
    values: ["a@example.com", "b@example.com"]
    weights: [0.7, 0.3]     # optional, Default Gleichverteilung
  - column: age
    range:
      min: 18
      max: 65
  - column: handle
    template: "user-{digits:6}"   # {word}, {digits:N}, {uuid}
```

- Genau eine Strategie je Regel: **`values`** (feste Liste, optional mit
  `weights`), **`range`** (numerischer Bereich `min`/`max`) oder
  **`template`** (Text aus `{word}`, `{digits:N}`, `{uuid}` und
  Literaltext).
- Die **erste** in der Datei passende Regel gewinnt. Da Spaltennamen
  (`email`, `status`, `created_at`, …) typischerweise über mehrere
  Tabellen hinweg wiederverwendet werden, stehen tabellenspezifische
  Regeln (`table` gesetzt) **vor** Wildcard-Regeln (`table` weggelassen)
  für denselben Spaltennamen in der Datei — sonst schattiert die
  Wildcard-Regel die spezifischere Regel vollständig.
- Eine Regel auf einer **Fremdschlüsselspalte** greift nicht — dort hat
  referenzielle Integrität Vorrang (Pool-Sampling gegen die Zieltabelle,
  wie ohne `--rules`).
- Passt eine Regel nicht zum Spaltentyp (z. B. `range` auf einer
  Text-Spalte, ein Text-Wert in einer `values`-Liste für eine
  Integer-Spalte), bricht der Lauf mit Exit 3 ab.
- Nach dem Lauf listet `data seed` Regeln auf, die auf keine tatsächlich
  vorhandene Tabelle.Spalte gepasst haben (Tippfehler im Tabellen- oder
  Spaltennamen, FK-Spalte) — das ist kein Fehler, nur ein Hinweis.
- Eine ungültige `--rules`-Datei (kaputtes YAML, unbekannte Strategie,
  fehlende Pflichtfelder, `values`/`weights`-Längen-Mismatch, fehlerhafte
  `template`-Token-Syntax) bricht **vor** jeder Zeilengenerierung mit
  Exit 7 ab.

### 3.23 Eine Spalte aus anderen Spalten berechnen lassen

**Ziel:** Einen Wert nicht schreiben, sondern rechnen lassen — und ihn beim
Zurücklesen wiederfinden.

**Voraussetzungen:** Ein Schema.

**Vorgehen:**

1. Geben Sie der Spalte statt eines `default` eine `generation`:

   ```yaml
   tables:
     order_line:
       columns:
         id:         { type: identifier, auto_increment: true }
         quantity:   { type: integer }
         unit_price: { type: decimal, precision: 12, scale: 2 }
         line_total:
           type: decimal
           precision: 14
           scale: 2
           generation:
             type: computed
             expression: "quantity * unit_price"
             stored: true
       primary_key: [id]
   ```

2. Erzeugen Sie die DDL wie gewohnt (`schema generate --target …`).

**Ergebnis:**

- Jeder der fünf Dialekte legt die Spalte als berechnete an; das Wort für die
  Speicherform setzt d-migrate selbst (PostgreSQL `STORED`, MySQL/SQLite
  `STORED` bzw. `VIRTUAL`, Oracle `MATERIALIZED` bzw. `VIRTUAL`, SQL Server
  `PERSISTED` bzw. ohne Zusatz).
- Ein Reverse liest die Spalte samt Ausdruck und Speicherform zurück. Der
  Ausdruck kommt dabei in der Form, die der **Server** führt (er druckt ihn aus
  seinem Parsebaum), aber ohne dessen Dialekt-Schreibweise: ein
  SQL-Server-Reverse liefert `quantity*unit_price` statt
  `([quantity]*[unit_price])`, ein MySQL-Reverse `concat('x',menge)` statt
  `` concat(_utf8mb4'x',`menge`) ``. Eine Spalte, die Anführungszeichen
  braucht, steht als `"Menge"` da. Damit lässt sich die zurückgelesene Datei
  auch gegen ein anderes Ziel erzeugen.
- **SQL Server behält den deklarierten Typ.** Ohne Zusatz leitet SQL Server
  den Spaltentyp aus dem Ausdruck ab — `decimal(23,2)` für
  `quantity * unit_price` über zwei `decimal(12,2)`-Spalten. Die erzeugte DDL
  hüllt den Ausdruck deshalb in `CAST(… AS DECIMAL(14,2))`, und der Reverse
  führt genau diese Hülle beim Lesen zurück: die Spalte kommt mit dem
  deklarierten Typ zurück, nicht mit dem abgeleiteten. Eine eigene Hülle auf
  einen anderen Typ, ein `CONVERT` mit Stilargument und innere Hüllen bleiben
  von der Rückführung unberührt.

**Hinweise:**

- **`expression` ist roher SQL-Text und wird nicht übersetzt.** Er muss auf
  dem Zieldialekt gültig sein. Geprüft wird, was ohne SQL-Parser entscheidbar
  ist: dass ein Ausdruck dasteht, dass er sich nicht auf die Spalte bezieht,
  die er berechnet, und dass die genannten Spalten existieren.
- **Dasselbe gilt für einen Default, den d-migrate nicht kennt.** Was der
  Reverse nicht als bekannte Funktion erkennt (`current_timestamp`,
  `gen_uuid`, …), legt er als Servertext ab. Beim Erzeugen für ein anderes Ziel
  entfällt ein solcher Default samt **E053**, statt als ungültiges SQL in der
  Datei zu landen.
- **Ein Ausdruck aus einem fremden Dialekt wird nicht durchgereicht.** Wer ein
  PostgreSQL-Schema zurückliest, bekommt dort die Serverform — etwa
  `((quantity)::numeric * unit_price)`. Ein `schema generate --target mysql`
  daraus erzeugt **keine** Spalte mit diesem Ausdruck: `::` gibt es dort nicht.
  Die Spalte entsteht als gewöhnliche, und der Lauf meldet **E053** mit dem
  Grund. Übersetzt wird der Text nicht — dafür bräuchte es einen SQL-Parser je
  Dialekt.
- **Bei `schema migrate` wird stattdessen geblockt.** Dort geht die Anweisung
  sofort an den Server; ihn ablehnen zu lassen hieße, mitten in einer Folge
  bereits angewandter Anweisungen abzubrechen. Der Lauf hält vorher an
  (Exit 8), und es ist nichts angewandt. Dasselbe gilt für einen CHECK, ein
  Index-Prädikat und einen Funktions-Default aus einem fremden Dialekt.
- **`stored: false` braucht auf PostgreSQL Version 18 oder neuer.** Bis 17 gibt
  es die virtuelle Form dort nicht. Kennt d-migrate die Zielversion (also immer,
  wenn es gegen eine Datenbank arbeitet), rendert es die Form, die diese Version
  kann — und sagt **W158**, wenn es dafür `stored: false` zu `STORED` machen
  musste. Ohne bekannte Zielversion, etwa bei `schema generate` in eine Datei,
  gilt die neueste Version, die d-migrate gemessen hat: das Skript läuft dann
  auf einem aktuellen Server und scheitert auf einem alten mit einem klaren
  Syntaxfehler — lautes Scheitern statt stiller Umdeutung. Wer bewusst für einen
  älteren Server erzeugt, sagt es mit `--target-version 16`; dann steht dort
  `STORED` und die Meldung dazu.
- **Die Speicherform nachträglich zu wechseln**, geht auf keinem Dialekt *in
  place*: das ändert, wo der Wert liegt, nicht wie er heißt. Der Lauf blockt mit
  einer Meldung, die beide Formen nennt — **außer auf SQLite**, wo jede
  Spaltenänderung ohnehin über den Tabellen-Neubau läuft und die neue Form
  einfach mitkommt.
- **`generation` und `default` schließen einander aus** — der Wert kommt aus
  dem Ausdruck.
- **Den Ausdruck später zu ändern, geht nicht überall.** Wie bei einer Sicht
  oder einem CHECK gibt kein Server ihn wortgleich zurück; wann d-migrate eine
  Änderung überhaupt erkennt, steht unter
  [„Jeder Lauf plant dieselbe Sicht — oder denselben CHECK — erneut"](#jeder-lauf-plant-dieselbe-sicht--oder-denselben-check--erneut).
  Steht sie fest, hängt der Weg am Server:

  | Ziel | Was passiert |
  | --- | --- |
  | PostgreSQL ab 17 | `SET EXPRESSION` — Index und abhängige Sicht überleben |
  | PostgreSQL 16 | der Lauf blockt: der einzige Weg darunter verlöre den Index |
  | MySQL | `MODIFY COLUMN` |
  | SQLite | die Tabelle wird neu gebaut (Daten bleiben, der Wert wird neu gerechnet) |
  | Oracle | nur bei `stored: false` **und** ohne Index auf der Spalte |
  | SQL Server | der Lauf blockt: T-SQL hat keinen Befehl dafür |

  Wo geblockt wird, nennt die Meldung den Grund samt Fehlernummer des Servers.
  Der Ausweg ist überall derselbe: die Spalte von Hand lösen und neu anlegen —
  bei SQLite tut d-migrate genau das selbst.
- **Oracle, ohne `DBMS_METADATA`:** kann der lesende Benutzer die Tabellen-DDL
  nicht holen, ist eine `MATERIALIZED`-Spalte im Katalog nicht von einer
  gewöhnlichen mit `DEFAULT` zu unterscheiden. d-migrate rät dann nicht,
  sondern meldet **R369** und liest sie als gewöhnliche Spalte.
- **Oracle lehnt zwei berechnete Spalten mit demselben Ausdruckstext ab**
  (`ORA-54015`) — egal ob beide `VIRTUAL`, beide `MATERIALIZED` oder gemischt.
  `schema generate`/`schema migrate` prüfen das vorab (**E073**) und nennen
  beide Spalten, statt erst am Server zu scheitern. Die Prüfung ist bewusst
  nur textuell (getrimmt): vertauschte Operanden, andere Groß-/Kleinschreibung
  bei Funktionsnamen oder zusätzliche Klammern erkennt sie nicht als
  Duplikat, obwohl Oracle selbst sie ablehnt — diese Fälle kommen dann als
  `ORA-54015` vom Server zurück, mit der fehlgeschlagenen Anweisung im
  Bericht. Hängt an der Spalte zusätzlich ein Ausdrucks-Index mit demselben
  Text **und** ein gewöhnlicher Index auf der Spalte selbst, meldet d-migrate
  vorab **E074** (`ORA-01408`) — für Oracle ist das derselbe Index zweimal.
- **Eine berechnete Spalte kann kein Import befüllen** — der Server rechnet sie
  selbst, und alle fünf lehnen einen Wert dafür ab. Bringt eine Übertragung sie
  mit, bricht der Lauf vorher mit Spaltenname und Zielsystem ab, siehe
  [3.7](#37-daten-in-eine-datenbank-laden-import).

**Aus einer berechneten Spalte wieder eine gewöhnliche machen — oder umgekehrt.**
Das ändert, was die Spalte *ist*; entsprechend können es nur zwei Ziele:

| Ziel | berechnet → gewöhnlich | gewöhnlich → berechnet |
| --- | --- | --- |
| PostgreSQL | `DROP EXPRESSION`; der gespeicherte Wert bleibt als Daten stehen | der Lauf blockt |
| SQLite | Tabellen-Neubau; der gerechnete Wert wird übernommen | Tabellen-Neubau; der Server rechnet neu |
| MySQL | Spaltentausch (siehe unten) | Spaltentausch (siehe unten) |
| Oracle | Spaltentausch (siehe unten) | Spaltentausch (siehe unten) |
| SQL Server | Spaltentausch (siehe unten) | Spaltentausch (siehe unten) |

Keinen In-Place-Weg kennen MySQL, Oracle und SQL Server für beide Richtungen;
d-migrate geht dort über einen **Spaltentausch** statt abzulehnen. Gewöhnlich →
berechnet: die Spalte wird unter demselben Namen gelöscht und mit der
`GENERATED`-Form neu angelegt, ohne Wertübernahme — der Wert steht sofort aus
den anderen Spalten fest. Berechnet → gewöhnlich: eine nullbare
Zwischenspalte übernimmt den eingefrorenen Wert per `UPDATE`, dann weicht die
berechnete Spalte einer Umbenennung. Beide Richtungen sind **destruktiv
markiert** und brauchen `--allow-destructive`. Der Tausch bleibt aus — mit
benannter Ablehnung statt eines halbfertigen Laufs —, wenn die Spalte
Primärschlüssel, `UNIQUE`, einen Index oder einen Fremdschlüssel-Bezug trägt
(als Quelle **oder** als Ziel einer Fremdschlüssel-Referenz einer anderen
Tabelle); eine abhängige Sicht erkennt d-migrate dabei nicht — ein Tausch kann
eine Sicht darüber ungeprüft brechen lassen.

**Den Autowert (`generation: identity`) nachträglich ändern.** Auch das hängt am
Server, und die letzte Zeile ist die, auf die es meist ankommt:

| Vorhaben | Was passiert |
| --- | --- |
| Modus `always` ↔ `by_default` | PostgreSQL und Oracle stellen ihn um; MySQL kennt keinen Modus |
| Autowert **entfernen** | PostgreSQL, MySQL (Schlüsselspalte) und Oracle tun es; auf Oracle zieht d-migrate das `NOT NULL` nach, das der Server dabei mitnimmt |
| Autowert **hinzufügen** | PostgreSQL und MySQL (Schlüsselspalte). PostgreSQL setzt zuerst `NOT NULL`, hängt die Identity an und zieht die Sequenz per `setval` auf den Bestand nach — auch bei leerer Tabelle oder ausschließlich negativen Werten. Oracle und SQL Server können es gar nicht |

Auf PostgreSQL, MySQL und SQLite ist der Autowert Teil des **Spaltentyps**
(`identifier` mit `auto_increment`); ein Reverse liefert ihn dort so, und dann ist
die Typangabe der Weg. Nur Oracle führt ihn in `generation` — dort greifen die
Zeilen oben auch für ein zurückgelesenes Schema.

---

## 4. Konfiguration

### 4.1 Verbindungen benennen

Statt jeder Stelle die volle Datenbank-URL zu übergeben, können Sie Verbindungen
in einer Datei `.d-migrate.yaml` benennen:

```yaml
database:
  connections:
    local_pg: "postgresql://dev:dev@localhost:5432/myapp"
    staging:  "postgresql://app:${DB_STAGING_PASSWORD}@staging.example.com/myapp?ssl=require"
```

Danach genügt `--source staging`. Passwörter geben Sie sicher über
Umgebungsvariablen (`${…}`) an.

**Unterstützte URL-Formen** — allgemein
`<dialekt>://[benutzer[:passwort]@]host[:port]/datenbank[?parameter]`:

```yaml
database:
  connections:
    pg:     "postgresql://user:${PG_PW}@host:5432/db"   # Aliase: postgres, pg
    my:     "mysql://user:${MY_PW}@host:3306/db"         # Aliase: maria, mariadb
    lokal:  "sqlite:///pfad/zur/datei.db"                # oder sqlite::memory:
    ms:     "mssql://user:${MS_PW}@host:1433/db"         # Alias: sqlserver; Migrate/Profiling folgen
```

Die vollständige Liste der Parameter (SSL, Timeouts, Zeichensatz, Port-Defaults)
und der Dialekt-Aliase steht im
[Administrationshandbuch](administrationshandbuch.md#41-connection-url-format-und-aliase).

### 4.2 Welche Konfigurationsdatei gilt?

d-migrate verwendet genau **eine** Datei, in dieser Reihenfolge:

1. die Datei aus `--config`
2. der Pfad aus der Umgebungsvariable `D_MIGRATE_CONFIG`
3. die Datei `./.d-migrate.yaml` im aktuellen Verzeichnis <!-- d-check:ignore (Nutzer-CWD-Pfad, kein Repo-Artefakt; ADR 0011) -->

Welche Datei tatsächlich gegriffen hat und was darin steht, zeigt Ihnen:

```bash
d-migrate config show
```

Die Ausgabe ist der Inhalt der **effektiv gewählten** Datei als eingerückter
Abschnittsbaum; mit `--section database` schränken Sie auf einen Abschnitt ein.
Passwörter, Token und `credentialRef`-Werte erscheinen als `***`, Sie können die
Ausgabe also gefahrlos in ein Ticket kopieren. Beachten Sie zwei Grenzen:
`${VAR}`-Platzhalter werden **nicht** aufgelöst (sie erscheinen wörtlich), und
Werte, die Sie gar nicht in die Datei geschrieben haben, tauchen nicht auf —
angezeigt wird die Datei, nicht die Summe aus Datei und Standardwerten. Aktive
`D_MIGRATE_*`-Umgebungsvariablen listet der Befehl namentlich am Ende, ohne ihre
Werte einzurechnen.

Die vollständige Liste aller Konfigurationsfelder steht im
[Administrationshandbuch](administrationshandbuch.md#3-konfiguration).

### 4.3 Globale Optionen

Diese Optionen gelten für alle Befehle und stehen **vor** dem Befehl (z. B.
`d-migrate --output-format json schema validate …`). Die vollständige Tabelle
finden Sie in [Anhang A](#a1-globale-optionen). Die wichtigsten:

- `--lang de|en` — Sprache der Ausgabe.
- `--output-format plain|json|yaml` — Ausgabeformat (Standard: `plain`).
- `-v`/`--verbose`, `-q`/`--quiet` — mehr bzw. nur Fehlerausgabe.
- `-y`/`--yes` — Rückfragen automatisch bestätigen.

### 4.4 Sicherheit und Datenschutz

- **Zugangsdaten** gehören nicht im Klartext in Skripte oder die
  Versionsverwaltung. Sie haben mehrere Möglichkeiten:
  - Platzhalter `${VAR}` in der `.d-migrate.yaml`, den d-migrate aus der
    gleichnamigen Umgebungsvariable ersetzt (`$${VAR}` bleibt literal);
  - die globale Umgebungsvariable `D_MIGRATE_DB_PASSWORD` als Fallback für ein
    fehlendes Passwort;
  - das Passwort **verschlüsselt ablegen**: `d-migrate config credentials set
    --name <verbindung> --user <benutzer>` — es wird beim Verbinden herangezogen;
  - eine Verbindung per `credentialRef` auf eine externe Secret-Quelle zeigen
    lassen: `"file:/pfad"` (z. B. ein k8s-Secret-Mount), `"env:VAR"` oder
    `"keychain:<service>"` (Eintrag im Schlüsselbund Ihres Betriebssystems —
    bequem am Arbeitsplatz, aber ungeeignet für CI und Server, weil dort kein
    Schlüsselbund verfügbar ist).

  Details und die Prioritätsreihenfolge stehen im
  [Administrationshandbuch](administrationshandbuch.md#46-credential-handling).
- **Exportierte Dateien** (JSON/CSV/Parquet) enthalten echte, möglicherweise
  personenbezogene Daten. Behandeln Sie sie wie die Datenbank selbst:
  Zugriffsschutz, sichere Ablage, Löschung nach Gebrauch.
- **CSV-Export für Tabellenkalkulationen:** Öffnet jemand einen CSV-Export mit
  Daten aus einer nicht vertrauenswürdigen Quelle in Excel/LibreOffice, können
  formel-anfällige Textwerte (führendes `=`/`+`/`-`/`@`/Tab/CR) beim Öffnen
  ausgeführt werden. Setzen Sie in diesem Fall `--csv-formula-guard` (siehe
  [3.6](#36-daten-sichern-export)).
- **Geringste Rechte:** Verwenden Sie pro Aufgabe ein Datenbankkonto mit nur den
  nötigen Rechten — Leserechte zum Auslesen/Exportieren, Schreibrechte zum
  Importieren, Struktur-(DDL-)Rechte zum Migrieren.
- Authentifizierung und Netzwerkabsicherung des MCP-Servers behandelt das
  [Administrationshandbuch](administrationshandbuch.md#9-sicherheit).

---

## 5. Fehlerbehebung

Die Einträge folgen dem Muster **Symptom → Ursache → Lösung**. Den Rückgabewert
(Exit-Code) eines fehlgeschlagenen Laufs schlagen Sie in
[Anhang B](#anhang-b--exit-codes) nach.

### „Connection refused: host:port"

**Ursache:** Die Datenbank ist nicht erreichbar (läuft nicht, falscher Host/Port,
Firewall).

**Lösung:** Prüfen Sie, ob die Datenbank läuft, und kontrollieren Sie Host und
Port in der URL.

### „Authentication failed for user 'x'"

**Ursache:** Benutzername oder Passwort sind falsch.

**Lösung:** Prüfen Sie die Zugangsdaten. Enthält das Passwort Sonderzeichen,
müssen diese in der URL kodiert werden (z. B. `@` → `%40`) — oder hinterlegen Sie
das Passwort als `${VAR}` in einer benannten Verbindung der `.d-migrate.yaml`
(wird aus der gleichnamigen Umgebungsvariable ersetzt).

### „Failed to resolve credentialRef for connection '…' (fail-closed)"

**Ursache:** Eine Verbindung verweist per `credentialRef` (`file:`/`env:`/`keychain:`)
auf eine Secret-Quelle, die nicht aufgelöst werden konnte — die Datei fehlt, die
Umgebungsvariable ist nicht gesetzt, der Schlüsselbund-Eintrag existiert nicht oder
das Schema ist unbekannt. d-migrate verbindet dann **bewusst nicht** ohne Secret
(Exit 7), statt still weiterzumachen.

**Lösung:** Prüfen Sie, dass die referenzierte Datei existiert und lesbar ist bzw.
die Umgebungsvariable gesetzt ist, und dass der Datei-Inhalt/Variablenwert die
vollständige Connect-URL enthält. Die Fehlermeldung nennt Pfad bzw. Grund
(`FILE_NOT_FOUND`, `ENV_NOT_SET`, `PROVIDER_MISSING`), nie das Secret selbst.

Tritt der Fehler **nur in CI, im Container oder auf einem Server auf**, während er
am Arbeitsplatz nicht auftrat, prüfen Sie, ob die Verbindung `keychain:` verwendet:
dort gibt es keinen Schlüsselbund, und die Auflösung scheitert bewusst, statt ohne
Secret weiterzumachen. Nutzen Sie in solchen Umgebungen `env:` oder `file:`.

### „Unknown database dialect 'xyz'"

**Ursache:** In der URL steht ein nicht unterstützter Datenbanktyp.

**Lösung:** Verwenden Sie `postgresql`, `mysql`, `sqlite`, `mssql` oder `oracle` (bzw.
deren Aliase wie `pg`, `mariadb` oder `sqlserver`).

### „Database 'x' does not exist"

**Ursache:** Die angegebene Datenbank gibt es (noch) nicht.

**Lösung:** Legen Sie die Datenbank an oder korrigieren Sie den Namen in der URL.

### Reverse Engineering liefert keine Views/Trigger

**Ursache:** Standardmäßig werden nur Tabellen ausgelesen.

**Lösung:** Ergänzen Sie `--include-all` (oder gezielt `--include-views`,
`--include-triggers` usw.). Siehe [3.3](#33-eine-bestehende-datenbank-übernehmen-reverse-engineering).

### Hinweis „E056" — Sequenzen werden übersprungen

**Ursache:** MySQL/SQLite kennen keine nativen Sequenzen; ohne Emulation werden
sie nicht erzeugt.

**Lösung:** Erzeugen Sie mit `--mysql-named-sequences helper_table` bzw.
`--sqlite-named-sequences helper_table`. Siehe
[3.12](#312-sequenzenautowerte-korrekt-mitnehmen).

### Jeder Lauf plant dieselbe Sicht — oder denselben CHECK — erneut

**Ursache:** Rohen SQL-Text gibt kein Server wortgleich zurück. Das betrifft
den Rumpf einer Sicht, einen CHECK-Ausdruck sowie Schlüssel und Prädikat eines
Ausdrucks-Index. PostgreSQL etwa druckt sie aus seinem Parsebaum: aus
`age >= 18` wird `((age >= 18))`, ein `--`-Kommentar verschwindet ganz. Ohne
weitere Angabe vergleicht d-migrate Ihren Dateitext gegen diese Katalogform —
der Unterschied besteht **immer**, und jeder Lauf plant die Änderung erneut.
Schaden richtet das nicht an (bei einer Sicht ist es ein `CREATE OR REPLACE`),
aber es hört nie von selbst auf.

**Lösung:** Geben Sie dem nächsten Lauf mit, was Sie zuletzt angewandt haben:

```bash
# Erster Lauf: Herkunft mitschreiben
d-migrate schema migrate --source schema.yaml --target db:prod --execute \
  --provenance-output herkunft.json

# Jeder weitere Lauf: Herkunft zurückgeben und neu schreiben
d-migrate schema migrate --source schema.yaml --target db:prod --execute \
  --migration-overlay herkunft.json --provenance-output herkunft.json
```

Dann lautet die Frage nicht mehr „unterscheidet sich mein Dateitext von dem,
was der Server führt?", sondern „habe **ich** den Text seit dem letzten
Anwenden geändert?" — zwei Autorentexte, wortgleich vergleichbar. Bewahren Sie
`herkunft.json` neben dem Schema auf; ohne die Datei plant der nächste Lauf
wieder konservativ.

**Auf PostgreSQL geht es auch ohne Herkunft.** Setzen Sie
`migrate.raw_sql_sandbox: true` in der `.d-migrate.yaml`. d-migrate wendet Ihr
Soll dann probeweise in einem eigenen Wegwerf-Schema auf demselben Server an,
liest dort die Katalogform und rollt alles zurück — Ihr Ziel wird nicht
berührt. Der Schalter steht bewusst auf `false`: es braucht das Recht, ein
Schema anzulegen. Bei Oracle geht dieser Weg nicht, dort **ist** ein Schema ein
Benutzer.

`schema compare` nutzt weder Herkunft noch Sandkasten. Es setzt stattdessen
die **Dialekt-Schreibweise** gleich: bei einem CHECK-Ausdruck und einem
Index-Prädikat Quoting, Leerraum, überflüssige Klammern und Casts, die an
einem Vergleich nur den Typ der Spalte wiederholen (`(status)::text = 'x'::text`
gegen `status = 'x'`); beim Rumpf einer Sicht nur Quoting, Leerraum und
abschließende Semikola. Einen `CHECK` mit Werteliste wertet es als gleich, wenn
er für dieselbe Spalte dieselben Werte aufzählt, gleich in welcher Form und
Reihenfolge. Was eine andere Aussage sein könnte — eine sonst umgeschriebene
Bedingung, andere Literale, die Schreibweise von Schlüsselwörtern —, bleibt ein
Unterschied.
Findet `schema compare` nichts, heißt das deshalb nicht, dass
`schema migrate` nichts plant.

### Migration wird blockiert (Exit 8)

**Ursache:** Die Migration enthält eine riskante (z. B. datenlöschende)
Operation, oder eine Anweisung lässt sich für das Ziel nicht erzeugen.

**Lösung:** Sehen Sie sich den Bericht (`--report`) an. Ist die Operation
beabsichtigt, erlauben Sie sie gezielt mit `--allow-destructive`. Siehe
[3.5](#35-eine-schemaänderung-ausrollen-und-zurücknehmen).

### Rollback oder Overlay bricht nach einem d-migrate-Update ab (Exit 8)

**Ursache:** d-migrate erkennt den Zustand einer Datenbank über einen internen
**Fingerabdruck**. Aktualisiert sich d-migrate und ändert dabei das
Fingerabdruck-Verfahren, passen ältere Artefakte nicht mehr — der Lauf bricht
dann **bewusst laut** ab, statt einen falschen Vergleich zu ziehen. Die beiden
Artefaktarten merken das auf verschiedenen Wegen:

- **Rollback:** Das Artefakt trägt die Kennung des Verfahrens. Ein Wechsel fällt
  deshalb **immer** auf — **Exit 8**, `ROLLBACK_FINGERPRINT_ALGORITHM_MISMATCH`.
- **Overlay:** Die Datei trägt keine Kennung, sondern die gepinnten
  Fingerabdrücke selbst. Sie fällt über den **Wertvergleich** auf, also nur,
  wenn sich der Fingerabdruck des betroffenen Schemas tatsächlich ändert —
  **Exit 8**, `OVERLAY_STALE_SOURCE_FINGERPRINT` bzw.
  `OVERLAY_STALE_TARGET_FINGERPRINT`. Ein Verfahrenswechsel, der Ihr Schema
  nicht berührt, lässt ein Overlay unberührt.

**Lösung:** Erzeugen Sie das betroffene Artefakt mit der aktuellen Version neu:
für ein Rücknahme-Skript den `migrate`-Lauf mit `--generate-rollback` erneut
ausführen (das erzeugte Down-Artefakt trägt dann den aktuellen Fingerabdruck);
für ein Overlay die darin gepinnten Soll-/Ist-Fingerabdrücke aus einem frischen
`--plan-artefact`-Lauf übernehmen. Bereits ausgerollte Migrationen sind davon
nicht betroffen — nur die *Artefakte* müssen zum aktuellen Stand passen.

### Wiederaufnahme schlägt mit Exit 3 fehl

**Ursache:** Zwischen dem ursprünglichen und dem fortgesetzten Lauf haben sich
relevante Optionen, die Tabellenliste oder Pfade geändert.

**Lösung:** Starten Sie den Lauf mit unveränderten Parametern erneut, oder
beginnen Sie ohne `--resume` neu.

---

## 6. Häufige Fragen (FAQ)

**Welche Datenbanken unterstützt d-migrate?**
PostgreSQL, MySQL/MariaDB, SQLite, MS SQL Server und Oracle — alle fünf mit
demselben Befehlsumfang. Wo ein Dialekt etwas nicht ausdrücken kann, meldet
d-migrate es, statt es zu umgehen.

Beim Profilieren einer Oracle-Datenbank gibt es drei Besonderheiten, die am
Server liegen und nicht an d-migrate:

- **Ein Leerstring ist dort NULL.** Die Zählung leerer Zeichenketten steht
  deshalb immer auf 0, und die Werte erscheinen unter den NULL-Werten. Eine
  Zeichenkette aus lauter Leerzeichen wird dagegen normal ausgewiesen.
- **Große Objekte werden über ihre ersten 4000 Zeichen verglichen.** Zwei
  CLOB-Werte, die sich erst danach unterscheiden, zählen als einer — Oracle
  lässt `COUNT(DISTINCT)` auf einem LOB nicht zu.
- **`LONG`, `LONG RAW`, `BFILE` und Objektspalten ohne Vergleichsordnung
  lassen sich nicht profilieren.** d-migrate benennt sie und bricht den Lauf
  ab, statt eine Zahl zu melden, die es nicht ermitteln konnte.

`--schema` wird für Oracle groß geschrieben, so wie der Server einen
unquotierten Namen faltet. Wer ein wirklich klein geschriebenes Schema meint,
setzt es in Anführungszeichen.

`schema migrate` blockt für Oracle benannt, statt DDL zu erzeugen, die in
jedem Fall scheitert. Das betrifft drei Fälle: den Versuch, eine bestehende
Spalte nachträglich zur Identity-Spalte zu machen; den Typwechsel einer Spalte
**in** eine Geometrie hinein oder aus ihr heraus (Oracle lässt das auf einem
Objekttyp nicht zu, auch nicht auf einer leeren Tabelle); und einen
räumlichen Index auf einer Tabelle, die dieselbe Migration gerade erst anlegt
— Oracle leitet das Koordinatensystem eines solchen Index aus den Zeilen ab,
und die neue Tabelle hat noch keine. Legen Sie den Index nach dem
Datentransfer an, oder erzeugen Sie das Schema mit
`schema generate --split pre-post` ([3.16](#316-geodaten-spatial-modellieren-und-übertragen)).

**Kann ich partitionierte Tabellen nach Oracle migrieren?**
Ja, für `range`, `list` und `hash`. Zwei Dinge sehen auf Oracle anders aus
als in Ihrer Schemadatei, und beide werden gemeldet: eine **untere**
Bereichsgrenze fällt weg (`W112`) — Oracle leitet sie aus der
vorhergehenden Partition ab, Ihre Partitionen müssen deshalb aufsteigend
geordnet sein —, und bei `hash` verteilt Oracle die Zeilen mit seiner
eigenen Funktion (`W130`): Anzahl und Namen bleiben, eine einzelne Zeile
kann in einer anderen Partition landen.

Abgebrochen wird, wenn die Partitionierung auf Oracle gar nicht ausdrückbar
ist: ohne jede Partition, mit einer Bereichspartition ohne obere Grenze, bei
einer `list`-Partitionierung über mehrere Spalten (`E055`) — oder wenn die
Schlüsselspalte einen Typ hat, den Oracle nicht als Partitionsschlüssel
zulässt: große Objekte und `datetime` **mit** Zeitzone (`E062`). Dann meldet
`schema generate` den Grund und legt die Tabelle flach an; `schema migrate`
führt sie gar nicht erst aus.

**Den Partitionsbestand einer bestehenden Oracle-Tabelle zu ändern, geht
noch nicht.** Eine Tabelle partitioniert neu anzulegen funktioniert; eine
Partition später hinzuzufügen oder zu entfernen bricht `schema migrate`
benannt ab. Für Oracle ist das seit dem Zurücklesen der Partitionierung
überhaupt erst erreichbar — vorher meldete `schema reverse` sie gar nicht.

Beim Zurücklesen mit `schema reverse` gibt es zwei Oracle-Formen, für die
d-migrate keinen Begriff hat: **INTERVAL**-Partitionierung, die neue
Partitionen selbsttätig anlegt (`R355`, gelesen werden nur die vorhandenen),
und **Subpartitionen** (`R356`, nur die oberste Ebene wird gelesen).

**Funktionieren Volltext-Indizes auf Oracle?**
Ja, über Oracle Text. Aus einem Volltext-Index Ihrer Schemadatei entsteht

```sql
CREATE INDEX "ft_docs_body" ON "docs" ("body")
    INDEXTYPE IS CTXSYS.CONTEXT PARAMETERS ('SYNC (ON COMMIT)');
```

Drei Dinge sollten Sie dabei wissen:

- **Der ausführende Nutzer braucht die Rolle `CTXAPP`.** Vergeben Sie sie
  vor der Migration (`GRANT CTXAPP TO <nutzer>`); ohne sie lehnt Oracle das
  Anlegen ab. Fehlt Oracle Text in Ihrer Installation ganz — etwa in
  abgespeckten Container-Abbildern —, meldet der Server `ORA-29833`.
- **Ein Oracle-Text-Index deckt genau eine Spalte.** Ein Volltext-Index über
  mehrere Spalten wird deshalb mit `E057` abgelehnt, statt in mehrere
  Einzelindizes zerlegt zu werden — die fänden nicht dasselbe.
- **Eine Text-Search-Konfiguration** (etwa `english`) lässt sich nicht
  mitgeben; Oracle wählt den Analyzer über ein benanntes Konfigurationsobjekt.
  Der Default der Datenbank greift, und `W154` sagt Ihnen, wo.

`SYNC (ON COMMIT)` setzt d-migrate immer: ohne die Angabe fände der Index
nach dem Einfügen von Daten nichts, bis jemand ihn von Hand synchronisiert.

Beim Zurücklesen erkennt `schema reverse` diese Indizes wieder, und ebenso
die räumlichen (`MDSYS.SPATIAL_INDEX_V2` und den Vorgänger). Ein Domain-Index
einer **anderen** Art — ein selbst definierter Indextyp — wird ausgelassen und
mit `R357` gemeldet, statt als gewöhnlicher Index missdeutet zu werden.

**Funktionieren Materialized Views auf Oracle?**
Ja — mit einer Ausnahme, die gleich als Erstes kommt. `schema reverse` liest
sie mitsamt ihrer Refresh-Einstellung, `schema generate` und `schema migrate`
legen sie wieder an; **außer** wenn die Sicht schnell auffrischt
(`refresh: fast`), dann meldet d-migrate sie und legt sie nicht an (siehe
unten). Die Einstellung schreiben Sie zweiteilig:

```yaml
views:
  monthly_revenue:
    materialized: true
    refresh: "complete on demand"
    query: "SELECT month, SUM(amount) AS total FROM orders GROUP BY month"
```

Erlaubt sind `complete`, `force`, `fast` und `never`, jeweils optional gefolgt
von `on demand` oder `on commit`. Auch der Auslöser allein ist zulässig
(`on commit`) — dann sagen Sie *wann*, nicht *wie*. Lassen Sie die Angabe weg,
gilt die Voreinstellung Ihrer Datenbank — auf Oracle `force on demand`.

d-migrate legt die Angabe **in einer Schreibweise** ab: `on_demand`,
`on demand` und `force on demand` bedeuten dasselbe und werden zur
Voreinstellung zusammengezogen, also zu gar keiner Angabe. Ohne das
verglichen sich zwei gleichbedeutende Sichten als verschieden, und jeder
Migrationslauf hätte die Sicht erneut ersetzt — samt ihres Inhalts.

Vier Dinge sollten Sie wissen:

- **`fast` wird nicht erzeugt.** Ein schneller Refresh verlangt in Oracle ein
  *Materialized View Log* auf jeder Basistabelle; ohne es lehnt der Server ab
  (`ORA-23413`). d-migrate führt kein Log im Schema und rät seine Form nicht,
  sondern meldet die Sicht mit `E053`. Legen Sie das Log von Hand an — oder
  nehmen Sie `force`, das ohne Log auskommt und bei Bedarf auf einen
  vollständigen Refresh zurückfällt.
- **Ersetzen heißt löschen und neu anlegen.** Oracle kennt kein
  `CREATE OR REPLACE MATERIALIZED VIEW`. Beide Schritte stehen einzeln im
  Plan, und der Inhalt der Sicht wird dabei neu aufgebaut: das `CREATE` füllt
  sie sofort, liest also alle Zeilen der Basistabellen. Der Plan weist die
  Operation deshalb als datenverlustfähig aus — zwischen den beiden
  Anweisungen ist die Sicht weg, und Oracle kann das nicht zurückrollen.
- **Aus einer Sicht eine materialisierte zu machen (oder umgekehrt) geht
  nicht** und wird benannt abgelehnt. Löschen und neu anlegen Sie das
  bewusst selbst.
- **Beim Zurücklesen fehlt die Voreinstellung.** Steht Ihre Sicht auf
  `force on demand`, kommt sie ohne `refresh:`-Zeile zurück — das ist
  dieselbe Aussage, nur ohne die Wiederholung des Defaults, und der Vergleich
  behandelt beides gleich.
- **Einen Modus, den d-migrate nicht kennt** — etwa Oracles `on statement` —
  liest `schema reverse` unverändert mit und meldet ihn (`R364`). Erzeugen
  lässt sich die Sicht damit nicht.

**Kann ich Funktionen, Prozeduren und Trigger nach Oracle migrieren?**
Ja, sofern der Rumpf schon PL/SQL ist. `schema reverse` liest sie aus einer
Oracle-Datenbank, `schema generate` und `schema migrate` legen sie als
`CREATE OR REPLACE FUNCTION`/`PROCEDURE`/`TRIGGER` wieder an. Der Rumpf wird
dabei **nicht übersetzt**: stammt er aus PostgreSQL, MySQL oder SQL Server,
meldet d-migrate ihn mit `E053` und Sie schreiben ihn selbst um.

Drei Oracle-Eigenheiten sind dabei zu kennen:

- **Parameter tragen keine Länge.** Aus `varchar(50)` wird in der Signatur
  `VARCHAR2` ohne Angabe, aus `decimal(10,2)` schlicht `NUMBER` — PL/SQL
  lässt einen beschränkten Parameter- oder Rückgabetyp nicht zu.
- **Routinen lassen sich nicht umbenennen.** Ein Umbenennen einer Funktion
  oder Prozedur bricht `schema migrate` benannt ab; Oracle hat dafür keine
  Anweisung. Nur ein Trigger lässt sich umbenennen.
- **Namen gelten schemaweit.** Zwei gleichnamige Trigger auf verschiedenen
  Tabellen oder zwei überladene Funktionen gehen auf Oracle nicht; beides
  wird gemeldet, statt dass die zweite die erste still ersetzt.

In der von `schema generate` erzeugten Datei — und ebenso in einem
`export flyway`/`liquibase`/`django`-Artefakt — steht hinter jedem PL/SQL-Block
ein `/` in eigener Zeile; daran erkennt SQL\*Plus sein Ende. Bei der Ausführung
über `schema migrate --execute` schickt d-migrate den Block **ohne** dieses
Zeichen: mitgesendet meldete Oracle Erfolg und ließe die Routine trotzdem
unbenutzbar zurück.

Die Dateien aus `schema migrate --output` und `--rollback-output` sind davon
ausgenommen: sie zeigen den Plan, statt ihn auszuführen, und tragen deshalb
keinen Trenner. Wer sie von Hand anwenden will, fügt ihn hinter jedem
PL/SQL-Block selbst ein.

**Was liest `schema reverse` von den Oracle-Routinen nicht?**
Alles, was das neutrale Modell nicht ausdrücken kann — jeweils gemeldet,
nie stillschweigend:

| Meldung | Was |
| --- | --- |
| `R358` | Der Rumpf ließ sich nicht von der Signatur trennen |
| `R359` | `PIPELINED`, `AGGREGATE`, ein SQL-Makro oder eine polymorphe Tabellenfunktion — sie werden anders aufgerufen als eine gewöhnliche Routine |
| `R360` | Ein Parameter hat einen `DEFAULT`-Wert |
| `R361` | Ein Trigger, den es so nur in Oracle gibt: Compound-, System- und `CALL`-Trigger, abgeschaltete Trigger, Crossedition-Trigger, eigene `REFERENCING`-Namen |
| `R362` | Ein `UPDATE OF spalte`-Trigger — er wird gelesen, feuert nach dem Wiederanlegen aber bei **jeder** Änderung |
| `R363` | `PARALLEL_ENABLE` oder `RESULT_CACHE`; die Routine wird gelesen, läuft neu erzeugt aber ohne diese Angabe |
| `R368` | Ein Parametertyp, den der neutrale Name nicht unterscheiden kann (`VARCHAR2` → `CLOB`, `DATE` → `TIMESTAMP`, `BINARY_FLOAT` → `BINARY_DOUBLE`, `RAW` → `BLOB`, …); die Notiz nennt Vorher und Nachher je Parameter |

PL/SQL-**Packages** bleiben ganz außen vor (`R342`): das neutrale Modell führt
Routinen einzeln und kennt keine Gruppierung.

**Warum verliert mein Oracle-Reverse die SRID meiner Geometriespalte?**
Oracle führt die SRID nicht an der Spalte, sondern in einer Zeile von
`USER_SDO_GEOM_METADATA` — und schreibt Tabellen- und Spaltenname dort
**immer groß**. Der Bericht sagt Ihnen mit `R370`, welcher Fall vorliegt —
jeder hat seinen eigenen Ausweg:

- **Die Zeile ist da, nennt aber keine SRID.** Das Feld ist nullbar: die
  Ausdehnung der Spalte ist beschrieben, ein Bezugssystem nicht. Setzen Sie die
  SRID in **dieser** Zeile — eine zweite anzulegen hilft nicht.
- **Die Tabelle ist quotiert klein- oder gemischtgeschrieben** (so legt
  d-migrate Tabellen an). Dann kann es zu ihr gar keine Zeile geben; eine mit
  dem großgeschriebenen Namen benennt eine **andere** Tabelle. Fügen Sie die
  Zeile deshalb **nicht** von Hand ein. Zwei Wege führen zum Ziel: die SRID in
  der Schemadatei an der Spalte deklarieren (`srid: 4326` — dann trägt sie
  jedes Ziel, das sie an der Spalte führt), oder die Tabelle großgeschrieben
  anlegen und ihre Zeile registrieren.
- **Tabelle und Spalte sind großgeschrieben, die Zeile fehlt ganz.** Dann ist
  die Zeile in `USER_SDO_GEOM_METADATA` der richtige Weg — oder wieder die
  Deklaration in der Schemadatei.

Ein vierter Fall trägt einen eigenen Code: **`R365`** heißt, dass
`ALL_SDO_GEOM_METADATA` gar nicht lesbar ist (Oracle Spatial fehlt, oder das
Leserecht darauf). Dann kommen **alle** Geometriespalten dieser Tabelle ohne
Koordinatensystem zurück, und über die Zeilen lässt sich nichts sagen — ein
`R370` daneben entstünde ins Blaue und entsteht deshalb nicht. Der Weg ist,
Oracle Spatial zu installieren bzw. das `SELECT`-Recht zu geben, oder die SRID
in der Schemadatei zu deklarieren. `R365` steht nur an Tabellen **mit**
Geometriespalte — anderswo geht keine SRID verloren.

Alle sind Warnungen, kein Abbruch: `schema reverse` nimmt die Spalte samt
Werten mit und endet mit Exit `0`. Übersehen Sie sie, merken Sie den Verlust
erst am Ziel — auf SQL Server wird ohne geodätische SRID planares `geometry`
daraus, und der räumliche Index entfällt (`E057`).

**Kann ich einen Index über einem Ausdruck beschreiben?**
Ja. Ein Indexschlüssel ist entweder eine Spalte oder ein Ausdruck:

```yaml
indices:
  - name: ix_people_upper
    columns:
      - expression: "UPPER(name)"
```

PostgreSQL, MySQL, SQLite und Oracle legen ihn nativ an. Beim Zurücklesen
mit `schema reverse` erkennen ihn **PostgreSQL, Oracle und MySQL**; für
**SQLite** ist das noch offen — dort kommt ein Index über einem Ausdruck
unvollständig zurück, weil der Katalog den Ausdruckstext nicht führt (er
steht nur im ursprünglichen `CREATE`-Text). **SQL Server kann es gar
nicht** — T-SQL
indiziert nur eine persistierte berechnete Spalte, und die anzulegen wäre
eine Änderung an Ihrer Tabelle, nicht am Index. Für SQL Server als Ziel
meldet d-migrate deshalb `E057` und legt den Index nicht an.

Der Ausdruck wird wortgleich übernommen. Er muss also auf dem Ziel gültig
sein: `UPPER(name)` kennen alle vier, eine dialektspezifische Funktion
dagegen nicht. Ein Ausdruck zählt nicht als Spalte — er taucht in
Spaltenlisten nicht auf, und ein `prefix_length` gilt für ihn nicht.

**Was passiert mit Oracle-Bitmap-Indizes?**
Sie bleiben erhalten. `schema reverse` liest sie als eigenen Indextyp, und
`schema generate` legt sie auf einem Oracle-Ziel wieder als
`CREATE BITMAP INDEX` an. Auf einem anderen Ziel entsteht ein gewöhnlicher
Index über denselben Spalten — die Meldung `W102` sagt Ihnen, wo das
geschehen ist.

Ein absteigender Index (`… DESC`) kommt mitsamt seiner Sortierrichtung
zurück, obwohl Oracle ihn intern als Ausdruck führt.

**Brauche ich ein JDK?**
Nein, wenn Sie das Docker-Image verwenden. Für die Installation ohne Docker
benötigen Sie Java 21 oder neuer.

**Wie gebe ich Passwörter sicher an?**
Am einfachsten als `${VAR}`-Platzhalter in einer benannten Verbindung der
`.d-migrate.yaml` — d-migrate ersetzt ihn aus der gleichnamigen Umgebungsvariable
(z. B. `postgresql://app:${DB_PASSWORD}@…`, dann `export DB_PASSWORD=…`).
Alternativ können Sie das Passwort verschlüsselt ablegen
(`d-migrate config credentials set`) oder eine Verbindung per
`credentialRef: "file:/pfad"`/`"env:VAR"`/`"keychain:<service>"` auf eine externe
Secret-Quelle zeigen lassen. Vermeiden Sie Passwörter im Klartext in Skripten; die Übersicht steht im
[Administrationshandbuch](administrationshandbuch.md#46-credential-handling).

**Was ist der Unterschied zwischen `schema generate` und `schema migrate`?**
`generate` erzeugt ein komplettes Schema von Grund auf. `migrate` überträgt nur
die Unterschiede zwischen Soll und Ist auf eine bestehende Datenbank.

**Wie übertrage ich Daten ohne Zwischendateien?**
Mit `data transfer` ([3.8](#38-daten-direkt-von-datenbank-zu-datenbank-übertragen)).
Die Zieltabellen müssen bereits existieren.

**Warum fehlen meine MySQL-/SQLite-Sequenzen?**
Diese Datenbanken haben keine nativen Sequenzen. Aktivieren Sie die Emulation
mit `--mysql-named-sequences helper_table` bzw.
`--sqlite-named-sequences helper_table` ([3.12](#312-sequenzenautowerte-korrekt-mitnehmen)).

**Wie stelle ich die Ausgabesprache um?**
Mit der globalen Option `--lang de` oder `--lang en`.

**Kann ich d-migrate aus einem KI-Agenten heraus nutzen?**
Ja, über den MCP-Server. Wie Sie ihn starten, zeigt
[3.15](#315-d-migrate-als-mcp-server-für-ki-agenten-bereitstellen); das Protokoll
und der Tool-Katalog stehen in der [API-Referenz](api-referenz.md).

---

## 7. Glossar

| Begriff | Bedeutung |
| ------- | --------- |
| **Neutrales Modell / Schema** | Herstellerunabhängige YAML-Beschreibung einer Datenbankstruktur; die Zwischenform zwischen Quelle und Ziel. |
| **Dialekt** | Konkrete Datenbankvariante: PostgreSQL, MySQL, SQLite oder MS SQL Server. |
| **DDL** | „Data Definition Language" — SQL-Anweisungen, die Struktur anlegen (`CREATE TABLE` usw.). |
| **Reverse Engineering** | Das Auslesen einer bestehenden Datenbank in ein neutrales Schema. |
| **Round-Trip** | Hin- und Rückübertragung (z. B. Datenbank → Schema → Datenbank) zur Kontrolle der Verlustfreiheit. |
| **Sequenz** | Quelle fortlaufender Zahlen (z. B. für IDs). |
| **Emulation / `helper_table`** | Nachbildung von Sequenzen in MySQL/SQLite über Hilfsobjekte. |
| **Split-DDL (pre-data/post-data)** | Aufteilung des SQL in „erst Tabellen, dann Trigger/Funktionen", damit der Datenimport dazwischen passt. |
| **Bundle / Manifest** | Beim Parquet-Export ein Ordner mit einer Datei pro Tabelle plus Inhaltsverzeichnis. |
| **Checkpoint / Resume** | Zwischenstand eines langen Laufs, um ihn nach Abbruch fortzusetzen. |
| **Benannte Verbindung** (Named Connection) | Ein in `.d-migrate.yaml` hinterlegter Name für eine Datenbank-URL. |
| **Up-/Down-SQL** | Anweisungen, die eine Migration ausführen (Up) bzw. zurücknehmen (Down). |
| **Exit-Code** | Rückgabewert eines Befehls; `0` bedeutet Erfolg. |

---

## 8. Anhang

### Anhang A — Befehls- und Optionsreferenz

#### A.1 Globale Optionen

| Option | Beschreibung |
| ------ | ------------ |
| `-c`, `--config` | Pfad zu einer Konfigurationsdatei |
| `--lang` | Sprache der Ausgabe (`de`, `en`); Vorrang vor `D_MIGRATE_LANG`, `LC_ALL`/`LANG`, `i18n.default_locale`; ungültige Werte → Exit 2 |
| `--output-format` | `plain` (Standard), `json`, `yaml` |
| `-v`, `--verbose` | Erweiterte Ausgabe (DEBUG) |
| `-q`, `--quiet` | Nur Fehler |
| `--no-color` | Farbausgabe deaktivieren |
| `--no-progress` | Fortschrittsanzeige deaktivieren |
| `-y`, `--yes` | Rückfragen automatisch bestätigen |
| `--version` | Version anzeigen |
| `-h`, `--help` | Hilfe anzeigen |

`--verbose` und `--quiet` schließen sich aus. Ergebnisse gehen nach stdout,
Fortschritt/Warnungen nach stderr.

#### A.2 `schema validate`

| Option | Beschreibung |
| ------ | ------------ |
| `--source` | Schema-Datei (YAML/JSON), Pflicht |
| `--strict` | Bei unbekannten Schlüsseln in Schemadateien mit Exit `3` abbrechen |

Ohne `--strict` meldet d-migrate unbekannte Schlüssel in YAML und JSON mit
ihrem Pfad. Bei `schema generate` und `schema migrate` erscheinen sie
zusätzlich im Report. Beim Migrieren bezeichnet der Report den Dateioperanden
als `source` oder `target`.

#### A.3 `schema compare`

| Option | Beschreibung |
| ------ | ------------ |
| `--source` | Operand: Pfad, `file:<path>` oder `db:<url-or-alias>` (Pflicht) |
| `--target` | Operand: Pfad, `file:<path>` oder `db:<url-or-alias>` (Pflicht) |
| `--output` | Ausgabedatei (Standard: stdout) |

#### A.4 `schema generate`

| Option | Beschreibung |
| ------ | ------------ |
| `--source` | Schema-Datei (Pflicht) |
| `--strict` | Bei unbekannten Schlüsseln in Schemadateien mit Exit `3` abbrechen |
| `--target` | `postgresql`, `mysql`, `sqlite`, `mssql`, `oracle` (Pflicht) |
| `--output` | Ausgabedatei (Standard: stdout) |
| `--report` | Report-Datei (Standard: `<output>.report.yaml`) |
| `--generate-rollback` | Rollback-DDL erzeugen |
| `--deterministic` | Laufzeit-Timestamps weglassen |
| `--split` | `single` (Standard) oder `pre-post` |
| `--mysql-named-sequences` | `action_required` (Standard) oder `helper_table` (nur `--target mysql`) |
| `--sqlite-named-sequences` | `action_required` (Standard) oder `helper_table` (nur `--target sqlite`) |
| `--spatial-profile` | `postgis`, `native`, `spatialite`, `none` |
| `--partition-storage` | Ablageort partitionierter Daten; bei SQL Server der Filegroup-Name (Standard `PRIMARY`) |
| `--mssql-hash-partitions` | `action_required` (Standard) oder `computed_column` für die HASH-Emulation (nur `--target mssql`) |
| `--target-version` | Version des Zielservers (`16` für PostgreSQL, `8.0.16` für MySQL, `23` für Oracle). Ohne die Angabe erzeugt d-migrate für die neueste Version, die es gemessen hat. Bei `schema migrate` gewinnt sie über die Version, die aus der Verbindung gelesen wurde |
| `--migration-overlay` | Overlay-Datei mit den RANGE-Grenzen zu einer LIST-Wertemenge (wiederholbar); siehe [3.2](#ihre-list-partitionierung-kennt-das-ziel-nicht) |

#### A.5 `schema reverse`

| Option | Beschreibung |
| ------ | ------------ |
| `--source` | Datenbank-URL oder benannte Verbindung (Pflicht) |
| `--output` | Ausgabe-Schemadatei (YAML/JSON) |
| `--format` | `yaml` (Standard) oder `json` |
| `--report` | Report-Datei |
| `--include-views` / `--include-procedures` / `--include-functions` / `--include-triggers` | jeweiligen Objekttyp einschließen |
| `--include-all` | alle optionalen Objekttypen |
| `--name` / `--version` | Name bzw. Version im erzeugten Schema überschreiben |
| `--sqlite-autoincrement-width` | `32` (Standard) oder `64` — Breite für SQLites `AUTOINCREMENT`-Primärschlüssel |
| `--sqlite-autoincrement-syntax` | `serial` (Standard) oder `identity` — wie ein unter Breite `64` gelesener `AUTOINCREMENT`-Schlüssel markiert wird |
| `--mysql-autoincrement-syntax` | `serial` (Standard) oder `identity` — wie eine `BIGINT AUTO_INCREMENT`-Spalte markiert wird |
| `--migration-overlay` | Overlay-Datei mit Partitionsnamen, die der Server nicht führt (wiederholbar); siehe [3.3](#ihre-partitionsnamen-gehen-beim-auslesen-verloren) |

> Beispiel einer erzeugten Schema-Datei (Tabelle + Function + View + Trigger):
> siehe [3.3](#33-eine-bestehende-datenbank-übernehmen-reverse-engineering).

#### A.6 `schema migrate`

| Option | Beschreibung |
| ------ | ------------ |
| `--source` | Soll-Schema (Datei, Pflicht) |
| `--strict` | Bei unbekannten Schlüsseln in Schemadateien mit Exit `3` abbrechen |
| `--target` | `db:<url-or-alias>` oder `file:<current.yaml>` (Pflicht) |
| `--dialect` | `postgresql`/`mysql`/`sqlite`/`mssql`/`oracle` (Pflicht bei Datei-Ziel) |
| `--output` | Up-SQL-Ausgabedatei |
| `--rollback-output` | Down-SQL-Ausgabedatei (Pflicht bei `--generate-rollback` ohne `--plan-only`) |
| `--report` | Plan-/Risiko-Report (**Pflicht bei `--execute`**) |
| `--report-format` | `json` (Standard) oder `yaml` |
| `--plan-artefact` | Signierter `migration-plan.v1`-JSON |
| `--plan-only` | Nur Plan/Report, kein SQL |
| `--generate-rollback` | Down-SQL miterzeugen |
| `--execute` | Up-SQL gegen DB-Ziel ausführen (nur DB-Ziel) |
| `--dry-run` | Erzeugen, nichts ausführen (exklusiv zu `--execute`) |
| `--allow-destructive` | Destruktive Up-Operationen erlauben |
| `--allow-extension-install` | PostgreSQL `CREATE EXTENSION` erlauben |
| `--migration-overlay` | Overlay-JSON (wiederholbar) |
| `--rename-table` / `--rename-column` | Inline-Renames (wiederholbar) |
| `--lock-timeout-ms` | Lock-Budget in ms (10–60000, Default 5000) |
| `--sqlite-named-sequences` | `action_required` (Standard) oder `helper_table` |
| `--strict-gap-operations` | Operationen mit Sichtbarkeitslücke blocken |
| `--routine-capability` | Per-Routine-Capability-Override (wiederholbar) |
| `--debug-body` | UNSAFE: unmaskierte Routine-Bodies im Report |

> Beispiel-Ausgaben (`up.sql` + Plan-Report) eines Trockenlaufs: siehe
> [3.5](#35-eine-schemaänderung-ausrollen-und-zurücknehmen).

#### A.7 `schema rollback`

| Option | Beschreibung |
| ------ | ------------ |
| `--source` | Down-SQL-Artefakt (Pflicht) |
| `--target` | Ziel-DB `db:<url-or-alias>` (Pflicht) |
| `--execute` | Down-SQL ausführen (exklusiv zu `--dry-run`) |
| `--allow-destructive` | Destruktive Down-Operationen erlauben |
| `--allow-partial-rollback` | Bewusst partielle Rollback-Artefakte ausführen |
| `--dry-run` | Nur Validierung/Preview |

#### A.8 `export flyway` / `liquibase` / `django` / `knex`

| Option | Beschreibung |
| ------ | ------------ |
| `--source` | Schema-Datei (Pflicht) |
| `--output` | Ausgabeverzeichnis (Pflicht) |
| `--target` | `postgresql`, `mysql`, `sqlite`, `mssql`, `oracle` (Pflicht) |
| `--version` | Pflicht bei `django`/`knex`, optional bei `flyway`/`liquibase` |
| `--generate-rollback` | Down-Artefakt erzeugen |
| `--spatial-profile` | Spatial-Profil (wie `schema generate`) |
| `--report` | Transformationsbericht |

#### A.9 `data export`

| Option | Beschreibung |
| ------ | ------------ |
| `--source` | URL oder benannte Verbindung (Pflicht) |
| `--format` | `json`, `yaml`, `csv`, `parquet` (Pflicht) |
| `-o`, `--output` | Datei oder Verzeichnis (Standard: stdout) |
| `--tables` | Tabellen (kommasepariert; Standard: alle) |
| `--filter` | Filter-DSL-Ausdruck |
| `--since-column` / `--since` | inkrementeller Export |
| `--split-files` | eine Datei pro Tabelle |
| `--chunk-size` | Rows pro Chunk (Standard 10000) |
| `--fetch-size` | JDBC-Cursor-Prefetch beim Lesen der Quelle (Standard: dialektspezifisch 1000); SQLite nur Hinweis |
| `--parallel` | Tabellen/Partitionen nebenläufig (Standard 1); pro-Kind-Datei bei `--split-files`, PostgreSQL |
| `--read-only` / `--no-read-only` | Quelle schreibgeschützt öffnen (Standard an); SQLite ohne `-wal`/`-shm` |
| `--encoding` | Output-Encoding (Standard `utf-8`) |
| `--csv-delimiter` / `--csv-bom` / `--csv-no-header` / `--null-string` | CSV-Optionen |
| `--csv-formula-guard` / `--no-csv-formula-guard` | CSV: formel-anfällige Text-Zellen für Tabellenkalkulationen entschärfen (`'`-Präfix); überschreibt `export.csv.formula_guard`; Standard aus (treuer Dump, meldet `W203`) |
| `--resume` / `--checkpoint-dir` | Wiederaufnahme |
| `--manifest-sha256` | Parquet: SHA-256 je Tabelle ins Manifest |

#### A.10 `data import`

| Option | Beschreibung |
| ------ | ------------ |
| `--source` | Datei, Verzeichnis oder `-` (stdin) (Pflicht) |
| `--target` | URL oder benannte Verbindung (Standard: `database.default_target`) |
| `--format` | `json`/`yaml`/`csv`/`parquet` (sonst auto-erkannt) |
| `--schema` | Schema-Datei für Validierung/Reihenfolge |
| `--table` | Zieltabelle (Pflicht bei stdin/Single-File) |
| `--tables` / `--table-order` | Tabellenliste bzw. -reihenfolge (Verzeichnis) |
| `--on-error` | `abort` (Standard), `skip`, `log` |
| `--on-conflict` | `abort` (Standard), `skip`, `update` |
| `--trigger-mode` | `fire` (Standard), `disable` (nur PostgreSQL), `strict` |
| `--oracle-empty-string` | Oracle-Ziel: `error` (Standard) bricht ab, wenn ein leerer Quell-String in eine `NOT NULL`-Spalte soll; `literal:<text>` setzt diesen Text an seine Stelle. Oracle setzt `''` mit NULL gleich, deshalb gibt es hier keinen stillen Weg. |
| `--truncate` | Zieltabelle vorher leeren |
| `--atomic` | alles-oder-nichts: bei Fehler alle Tabellen auf leer zurück (setzt `--truncate` voraus) |
| `--disable-fk-checks` | FK-Prüfung aussetzen (nur MySQL/SQLite) |
| `--reseed-sequences` / `--no-reseed-sequences` | Identity/Sequenz neu setzen (Standard an) |
| `--encoding` | Eingabe-Encoding (Standard: Auto via BOM) |
| `--csv-no-header` / `--csv-null-string` | CSV-Optionen |
| `--chunk-size` | Datensätze pro Transaktion (Standard 10000) |
| `--parallel` | Tabellen nebenläufig, FK-sicher (Standard 1); ⊥ `--resume`/`--atomic` |
| `--resume` / `--checkpoint-dir` / `--no-checkpoint` | Wiederaufnahme |

#### A.11 `data transfer`

| Option | Beschreibung |
| ------ | ------------ |
| `--source` / `--target` | Quell- bzw. Ziel-DB (Pflicht) |
| `--tables` | Tabellen (Standard: alle) |
| `--filter` | Filter-DSL für die Quelle |
| `--since-column` / `--since` | inkrementeller Transfer |
| `--on-conflict` | `abort` (Standard), `skip`, `update` |
| `--trigger-mode` | `fire` (Standard), `disable`, `strict` |
| `--oracle-empty-string` | Oracle-Ziel: `error` (Standard) bricht ab, wenn ein leerer Quell-String in eine `NOT NULL`-Spalte soll; `literal:<text>` setzt diesen Text an seine Stelle. Oracle setzt `''` mit NULL gleich, deshalb gibt es hier keinen stillen Weg. |
| `--truncate` | Zieltabellen vorher leeren |
| `--atomic` | alles-oder-nichts: bei Fehler alle Zieltabellen auf leer zurück (setzt `--truncate` voraus) |
| `--verify` | nach dem Transfer Quelle↔Ziel per SHA-256 abgleichen (Divergenz → Exit 3) |
| `--chunk-size` | Rows pro Chunk (Standard 10000) |
| `--fetch-size` | JDBC-Cursor-Prefetch beim Lesen der Quelle (Standard: dialektspezifisch 1000); SQLite nur Hinweis; auch der `--verify`-Read-Back nutzt ihn |
| `--parallel` | Tabellen/Partitionen nebenläufig, FK-sicher (Standard 1); ⊥ `--atomic`, SQLite→1 |
| `--read-only` / `--no-read-only` | **Quelle** schreibgeschützt öffnen (Standard an); Ziel bleibt schreibend; SQLite-Quelle ohne `-wal`/`-shm` |

#### A.12 `data profile`

| Option | Beschreibung |
| ------ | ------------ |
| `--source` | URL oder benannte Verbindung (Pflicht) |
| `--tables` | Tabellen (Standard: alle) |
| `--schema` | Datenbankschema — für PostgreSQL (Standard `public`), SQL Server und Oracle; die übrigen Dialekte führen keine Schemata |
| `--top-n` | häufigste Werte je Spalte (Standard 10, Max 1000) |
| `--format` | `json` (Standard) oder `yaml` |
| `--output` | Ausgabedatei (Standard: stdout) |
| `--read-only` / `--no-read-only` | Quelle schreibgeschützt öffnen (Standard an); SQLite ohne `-wal`/`-shm` |

#### A.13 `mcp serve`

| Option | Beschreibung |
| ------ | ------------ |
| `--transport` | `stdio` (Standard, ein Prozess pro Client) oder `http` (Streamable HTTP) |
| `--bind` | HTTP-Bind-Adresse (Standard `127.0.0.1`); Nicht-Loopback verlangt `--auth-mode` ≠ `disabled` |
| `--port` | HTTP-Port (`0` = freier Port) |
| `--public-base-url` | Öffentliche Basis-URL (muss `https` sein); für Nicht-Loopback-Produktivbetrieb erforderlich |
| `--auth-mode` | `jwt-jwks` (Standard), `jwt-introspection` oder `disabled` (nur Loopback) |
| `--issuer` | OIDC-Issuer-URI (für `jwt-*` erforderlich) |
| `--jwks-url` | JWKS-URL (für `jwt-jwks` erforderlich) |
| `--introspection-url` | RFC-7662-Introspection-Endpoint (für `jwt-introspection` erforderlich) |
| `--introspection-client-id` | OAuth-`client_id` für die Introspection (nur zusammen mit `--introspection-client-secret`) |
| `--introspection-client-secret` | OAuth-`client_secret` für die Introspection (nur zusammen mit `--introspection-client-id`) |
| `--audience` | erwarteter `aud`-Claim / Resource Indicator (für `jwt-*` erforderlich) |
| `--stdio-token-file` | Token-Registry (JSON/YAML) für den stdio-Transport |
| `--allow-origin` | Origin-Allowlist-Eintrag (wiederholbar) |
| `--mcp-state-dir` | Verzeichnis für dateibasierte Uploads/Artefakte (Vorrang vor `$DMIGRATE_MCP_STATE_DIR`; sonst temporär). Mit `server.state` muss es bestehen, sofern nicht S3 genutzt wird |
| `--mcp-state-orphan-retention` | Aufbewahrung verwaister Dateien beim Start (`never`, `0`, `<n><ms\|s\|m\|h\|d>` oder ISO-8601; Standard 24h) |
| `--connection-config` | Server-YAML für secret-freie Verbindungsreferenzen (Standard: Root-`--config`) |
| `--cursor-keyring-file` | YAML-Keyring für HMAC-versiegelte Cursor (Mehrinstanz-Betrieb) |
| `--approval-grants-file` | JSON/YAML-Store für Freigaben (mit `mcp approval-grant issue`) |
| `--policy-file` | JSON/YAML mit `Allow`/`Challenge`/`Deny`-Regeln pro Tool/Tenant/Aufrufer; einmal beim Start geladen. Ohne Angabe bleibt die Regelliste leer (fail-closed, siehe [§6.7](administrationshandbuch.md#67-policy-gesteuerte-datenoperationen)) |
| `--operation-timeout-seconds` | Timeout (s) für Upload-Finalisierung und Stale-Sweeper |

#### A.14 `mcp approval-grant issue`

| Option | Beschreibung |
| ------ | ------------ |
| `--file` | Freigabe-Store (JSON/YAML), Pflicht — derselbe wie `mcp serve --approval-grants-file` |
| `--tenant` | Tenant-ID aus der offenen Challenge (Pflicht) |
| `--caller` | Principal-ID, die den Job gestartet hat (Pflicht) |
| `--tool` | Tool-Name, z. B. `schema_reverse_start` (Pflicht) |
| `--approval-request-id` | aus `POLICY_REQUIRED` (Pflicht) |
| `--payload-fingerprint` | aus `POLICY_REQUIRED` (Pflicht) |
| `--scope` | freigegebener Scope (wiederholbar, mindestens einmal) |
| `--idempotency-key` *oder* `--approval-key` | Korrelation der offenen Anfrage (genau eines von beiden) |
| `--issuer-fingerprint` | Issuer-Identität im Grant (Standard `cli-approval-grant`) |
| `--grant-source` | Audit-/Quell-Label im Grant (Standard `cli-admin`) |
| `--expires-at` | RFC-3339-Ablaufzeitpunkt (Vorrang vor `--ttl-seconds`) |
| `--ttl-seconds` | Gültigkeitsdauer, wenn `--expires-at` fehlt (Standard 300) |
| `--token` | auszustellendes Token (Standard: generiert; gespeichert wird nur der Fingerprint) |

#### A.15 `mcp cursor-key generate`

| Option | Beschreibung |
| ------ | ------------ |
| `--kid` | Stabile Key-ID für künftige Cursor-Envelopes (Pflicht) |

Gibt das Keyring-YAML auf stdout aus (z. B. `… > keyring.yaml` umleiten).

#### A.16 `mcp cursor-key validate`

| Option | Beschreibung |
| ------ | ------------ |
| `--cursor-keyring-file` | zu prüfende Keyring-YAML-Datei (Pflicht) |

#### A.17 `config credentials`

Verwaltet den verschlüsselten Zugangsdaten-Speicher (`~/.d-migrate/credentials.enc`).
Das Master-Secret kommt aus `D_MIGRATE_MASTER_PASSWORD` oder einer interaktiven
Abfrage. Details: [Administrationshandbuch](administrationshandbuch.md#46-credential-handling).

| Befehl / Option | Beschreibung |
| ------ | ------------ |
| `config credentials set` | Zugangsdaten unter einem Verbindungsnamen ablegen |
| `--name` | Verbindungsname (Pflicht) |
| `--user` | Benutzername (Pflicht) |
| `--password` | Passwort; ohne Angabe interaktiv abgefragt |
| `config credentials list` | hinterlegte Namen anzeigen (nie Werte/Passwörter) |

#### A.18 `config show`

Zeigt die **effektiv gewählte** Konfigurationsdatei (Auflösung nach
`--config` > `D_MIGRATE_CONFIG` > `./.d-migrate.yaml`) als Abschnittsbaum, plus <!-- d-check:ignore (Nutzer-CWD-Pfad, kein Repo-Artefakt; ADR 0011) -->
die Namen aktiver `D_MIGRATE_*`-Variablen. Siehe [4.2](#42-welche-konfigurationsdatei-gilt).

| Befehl / Option | Beschreibung |
| ------ | ------------ |
| `config show` | effektiv gewählte Konfigurationsdatei anzeigen |
| `--section` | nur einen Abschnitt zeigen (`database`, `pipeline`, `ai`, …); unbekannter Name → Exit 2 |

Sensible Feldnamen (`password`, `secret`, `token`, `credentialRef`) und Passwörter
in URLs erscheinen als `***`. `${VAR}` wird nicht aufgelöst; Standardwerte, die
nicht in der Datei stehen, werden nicht ergänzt.

### Anhang B — Exit-Codes

| Code | Name | Bedeutung |
| ---- | ---- | --------- |
| `0` | SUCCESS | Erfolgreich |
| `1` | ERROR | Allgemeiner Fehler |
| `2` | USAGE_ERROR | Ungültige Argumente/Flags |
| `3` | VALIDATION_ERROR | Validierung fehlgeschlagen / Resume-Inkompatibilität |
| `4` | CONNECTION_ERROR | Datenbankverbindung fehlgeschlagen |
| `5` | MIGRATION_ERROR | Fehler während der Ausführung |
| `6` | AI_ERROR | KI-Provider nicht erreichbar |
| `7` | LOCAL_ERROR | Konfigurations-/Datei-/I/O-Fehler |
| `8` | MIGRATION_BLOCKED | Migration blockiert (Risiko/Dialekt/Drift) |
| `130` | INTERRUPTED | Durch Ctrl+C abgebrochen |

`schema compare` nutzt zusätzlich Exit `1` für „Unterschiede gefunden".

### Anhang C — Neutrales Typsystem

| Neutraler Typ | PostgreSQL | MySQL | SQLite | MS SQL Server |
| ------------- | ---------- | ----- | ------ | ------------- |
| `identifier` | SERIAL | INT AUTO_INCREMENT | INTEGER PRIMARY KEY AUTOINCREMENT | INT IDENTITY(1,1) |
| `text` | VARCHAR(n) / TEXT | VARCHAR(n) / TEXT | TEXT | NVARCHAR(n) / NVARCHAR(MAX) |
| `char` | CHAR(n) | CHAR(n) | TEXT | NCHAR(n) |
| `integer` | INTEGER | INT | INTEGER | INT |
| `smallint` | SMALLINT | SMALLINT | INTEGER | SMALLINT |
| `biginteger` | BIGINT | BIGINT | INTEGER | BIGINT |
| `float` | REAL / DOUBLE PRECISION | FLOAT / DOUBLE | REAL | REAL / FLOAT |
| `decimal` | DECIMAL(p,s) | DECIMAL(p,s) | REAL | DECIMAL(p,s) |
| `boolean` | BOOLEAN | TINYINT(1) | INTEGER | BIT |
| `datetime` | TIMESTAMP | DATETIME | TEXT (ISO 8601) | DATETIME2 / DATETIMEOFFSET (mit Zeitzone) |
| `date` | DATE | DATE | TEXT (ISO 8601) | DATE |
| `time` | TIME | TIME | TEXT (ISO 8601) | TIME |
| `uuid` | UUID | CHAR(36) | TEXT | UNIQUEIDENTIFIER |
| `json` | JSONB | JSON | TEXT | NVARCHAR(MAX) |
| `xml` | XML | TEXT (Fallback) | TEXT | XML |
| `binary` | BYTEA | BLOB | BLOB | VARBINARY(MAX) |
| `email` | VARCHAR(254) | VARCHAR(254) | TEXT | NVARCHAR(254) |
| `enum` | CREATE TYPE … ENUM | ENUM(…) | TEXT + CHECK | NVARCHAR(n) + CHECK |
| `array` | type[] | JSON (**W162**) | TEXT (**W162**) | NVARCHAR(MAX) (JSON, **W137**) |
| `geometry` | geometry(type, srid) | POINT / POLYGON / … | AddGeometryColumn() | geography (SRID 4000–4999) / geometry |

Nur PostgreSQL trägt einen echten Array-Typ. MySQL, SQLite, SQL Server und
Oracle haben keinen: die Spalte wird dort JSON bzw. Text, und ein späteres
`schema reverse` liest `json` bzw. `text` zurück — die Elementart ist dann
weg. Der Bericht sagt das je Spalte (**W162** auf MySQL und SQLite, **W137**
auf SQL Server, **W149** auf Oracle). Zurückholen lässt sich die Array-Art
nicht; wer sie braucht, hält die neutrale Schemadatei als Quelle und erzeugt
das Ziel daraus neu, statt es zurückzulesen.

Auf MS SQL Server tragen `NVARCHAR`/`NCHAR` höchstens 4000 Zeichen und
`DECIMAL` höchstens Präzision 38; darüber weitet d-migrate auf `(MAX)` bzw.
kappt auf 38 und meldet das im Transformationsbericht (**W136**, **W139**).
Ob eine Geometriespalte **auf SQL Server** `geography` oder `geometry` wird,
entscheidet die SRID (siehe
[Typ-Mapping](../../spec/type-mapping.md#64-spatial-geometry-vs-geography)).
Auf PostgreSQL entsteht immer `geometry`, auch bei einer geodätischen SRID.
In der Gegenrichtung liest `schema reverse` eine PostGIS-`geography`-Spalte
als `geometry` mit ihrem Untertyp und ihrer SRID und meldet das mit `R403`
([3.16](#316-geodaten-spatial-modellieren-und-übertragen)).

`identifier` ist der 32-bit-Auto-Increment-Vertrag; SQLites
`INTEGER PRIMARY KEY AUTOINCREMENT` ist dagegen 64-bit — ein Cross-Dialect-
Transfer verengt den Wertebereich (der Reverse merkt das als Note `R202` an).
Für 64-bit-Autowerte: `biginteger` + `generation` ([F.3](#f3-spalte)).

Die autoritative Liste inkl. Attributen steht in der
[Neutrales-Modell-Spezifikation](../../spec/neutral-model-spec.md#3-neutrales-typsystem).

### Anhang D — Fehler- und Warnungscodes

**Validierungsfehler (Auswahl):** `E001` Tabelle ohne Spalten · `E002` FK auf
nicht existierende Tabelle · `E003` FK auf nicht existierende Spalte · `E008`
Tabelle ohne Primärschlüssel · `E056` Sequenz braucht Emulation/manuelle
Behandlung.

**Verbindungsfehler:** `E100` unbekannter Dialekt · `E101` Connection refused ·
`E102` Authentifizierung fehlgeschlagen · `E103` Datenbank existiert nicht ·
`E104` SSL fehlgeschlagen · `E105` Timeout.

**Häufige Warnungen:** `W001` FLOAT statt DECIMAL für Geldbeträge · `W100`
Zeitzone geht bei TIMESTAMP→DATETIME verloren · `W116`/`W120`/`W124`
Sequenz-Hilfsobjekte degradiert/verändert (siehe
[3.12](#312-sequenzenautowerte-korrekt-mitnehmen)).

Die vollständige Liste steht in der
[CLI-Spezifikation](../../spec/cli-spec.md).

### Anhang E — Grenzwerte und Standardwerte

| Wert | Standard / Grenze |
| ---- | ----------------- |
| Chunk-Größe (Export/Import/Transfer) | 10000 Zeilen |
| `--top-n` (Profiling) | Standard 10, Maximum 1000 |
| `--lock-timeout-ms` (Migrate) | Standard 5000 ms, Bereich 10–60000 ms |
| Connection-Pool (außer SQLite) | 10 Verbindungen |
| Connection-Pool (SQLite) | 1 Verbindung |
| Standard-Encoding | UTF-8 |

### Anhang F — Schema-Referenz

Vollständige Übersicht der Elemente einer Schema-YAML-Datei. Maßgeblich ist
[`neutral-model-spec.md`](../../spec/neutral-model-spec.md); die maschinelle
Validierung erfolgt gegen [`schema.json`](../../spec/schema.json).

#### F.1 Top-Level

| Schlüssel | Pflicht | Beschreibung |
| --------- | ------- | ------------ |
| `schema_format` | ja | Formatversion, immer `"1.0"` |
| `name` | ja | Schema-Name |
| `version` | ja | Anwendungs-Schema-Version (z. B. `"1.0.0"`) |
| `description` | nein | Freitext |
| `encoding` | nein | Standard-Encoding (Default `utf-8`) |
| `locale` | nein | Standard-Locale (z. B. `de_DE`) |
| `custom_types` | nein | benutzerdefinierte Typen → [F.9](#f9-custom-types) |
| `tables` | nein | Tabellen → [F.2](#f2-tabelle) |
| `procedures` / `functions` | nein | Routinen → [F.13](#f13-procedures-und-functions) |
| `views` | nein | Views → [F.11](#f11-views) |
| `triggers` | nein | Trigger → [F.12](#f12-trigger) |
| `sequences` | nein | Sequenzen → [F.10](#f10-sequenzen) |

#### F.2 Tabelle

| Feld | Pflicht | Beschreibung |
| ---- | ------- | ------------ |
| `description` | nein | Freitext |
| `columns` | ja | Map Spaltenname → Spalte ([F.3](#f3-spalte)) |
| `primary_key` | ja | Liste der Primärschlüssel-Spalten |
| `indices` | nein | Liste von Indizes ([F.6](#f6-indizes)) |
| `constraints` | nein | Liste von Constraints ([F.7](#f7-constraints)) |
| `partitioning` | nein | Partitionierung ([F.8](#f8-partitionierung)) |
| `metadata` | nein | physische Metadaten: `engine` (MySQL), `without_rowid` (SQLite) — meist reverse-generiert |

#### F.3 Spalte

Gemeinsame Felder: `type` (Pflicht; einer der neutralen Typen, siehe
[Anhang C](#anhang-c--neutrales-typsystem)), `required` (NOT NULL),
`unique`, `default` (String/Zahl/Boolean/Funktionsname), `references`
([F.5](#f5-referenzen)).

Typ-spezifische Attribute:

| Attribut | Nur bei Typ | Beschreibung |
| -------- | ----------- | ------------ |
| `auto_increment` | `identifier` | Auto-Increment |
| `max_length` | `text` | Maximallänge |
| `length` | `char` | feste Länge (Pflicht) |
| `precision`, `scale` | `decimal` | Präzision/Nachkommastellen (Pflicht) |
| `float_precision` | `float` | `single` oder `double` (Default `double`) |
| `timezone` | `datetime` | `true` = WITH TIME ZONE |
| `values` | `enum` | Inline-Werteliste |
| `ref_type` | `enum` | Verweis auf `custom_types` (Enum oder Domain) |
| `element_type` | `array` | Elementtyp (Pflicht) |
| `geometry_type`, `srid` | `geometry` | Spatial → [F.4](#f4-spatial-typen) |
| `generation` | `integer`, `biginteger` | Identity-Spalte: `type: identity`, `mode: by_default`/`always`, optional `sequence_name`, `legacy_serial_syntax` |

`identifier` ist bewusst der **32-bit**-Auto-Increment-Vertrag (PostgreSQL
`SERIAL`, MySQL `INT AUTO_INCREMENT`). 64-bit-Autowerte modelliert man als
`biginteger` plus `generation: {type: identity}` — PostgreSQL rendert daraus
`BIGINT GENERATED … AS IDENTITY`. `generation` schließt `default` auf
derselben Spalte aus; Details in der
[Schema-Referenz](../../spec/schema-reference.md).

#### F.4 Spatial-Typen

Der Typ `geometry` trägt zwei optionale Attribute:

```yaml
columns:
  location:
    type: geometry
    geometry_type: point     # Default: geometry
    srid: 4326               # positive Ganzzahl (z. B. 4326 für WGS 84)
```

Erlaubte `geometry_type`-Werte: `geometry` (Default, beliebig), `point`,
`linestring`, `polygon`, `multipoint`, `multilinestring`, `multipolygon`,
`geometrycollection`.

Wie `geometry`-Spalten in DDL überführt werden, steuert `--spatial-profile`
(`postgis`, `native`, `spatialite`, `none`) bei `schema generate`/`export`
(siehe [Anhang A.4](#a4-schema-generate)).

Nicht unterstützt: `geography`, 3D-(`z`)/Mess-(`m`)-Koordinaten, Spatial-Index
als eigener Typ; `geometry` ist außerdem **nicht** als `array.element_type`
zulässig.

#### F.5 Referenzen

Spalten-Fremdschlüssel über `references`:

| Feld | Pflicht | Werte |
| ---- | ------- | ----- |
| `table`, `column` | ja | Zieltabelle/-spalte |
| `on_delete`, `on_update` | nein | `restrict`, `cascade`, `set_null`, `set_default`, `no_action` |

#### F.6 Indizes

| Feld | Beschreibung |
| ---- | ------------ |
| `name` | Indexname |
| `columns` | Liste aus Spaltennamen **oder** `{ name, direction: asc\|desc, prefix_length: n }` |
| `type` | `btree` (Default), `hash`, `gin`, `gist`, `brin`, `spgist`, `spatial`, `fulltext`, `bitmap`, `equality` |
| `columns[].expression` | SQL-Ausdruck statt eines Spaltennamens; schließt `name` aus, `prefix_length` gilt nicht |
| `unique` | `true` für einen eindeutigen Index. SQLite liest ihn als Index zurück. PostgreSQL setzt `type: equality` mit `unique: true` über einen Exclusion-Constraint durch |
| `where` | Prädikat für Partial-Index (Raw-SQL) |
| `include_columns` | Nicht-Schlüsselspalten eines abdeckenden Index (`INCLUDE`) |
| `clustered` | `true`, wenn dieser Index die Ablage der Tabelle bildet |
| `text_search_config` | Text-Search-Konfiguration eines Volltext-Index (z. B. `english`) |
| `full_text_vector_column` | PostgreSQL: vorberechnete `tsvector`-Spalte des Volltext-Index |
| `full_text_access_method` | PostgreSQL: `gin` oder `gist` |

Ein [Gleichheitsindex](#lange-werte-je-mandant-eindeutig-machen) führt zwei
unterschiedliche Spalten in `columns` und ist ab PostgreSQL 16 verfügbar.

**Volltext bei SQL Server richtet `schema migrate` ein — aber außerhalb seiner
Transaktion.** Der Server verbietet Volltext-DDL innerhalb einer Transaktion,
Anlegen wie Löschen. Der Lauf führt diese Anweisungen deshalb in einem eigenen
Abschnitt aus: was davor steht, ist dann bereits festgeschrieben. Scheitert ein
späterer Schritt, bleibt der Volltext-Teil stehen — auch wenn der gescheiterte
Schritt selbst sauber zurückrollt; der Report weist das als
`PARTIAL_STATE_POSSIBLE` aus. Wenn Sie das nicht wollen, erzeugen Sie das DDL
mit `schema generate --target mssql` und wenden es selbst an.

**Volltext bei SQL Server** verlangt darüber hinaus zwei Dinge, die kein
anderer Dialekt braucht. Ein Volltext-Index entsteht dort zusammen mit einem Katalog
(`ftc_<tabelle>`, gemeldet mit **W146** — SQL Server teilt Kataloge zwischen
Tabellen, das Schema kann diese Teilung nicht ausdrücken), und er hängt an
einem Schlüsselindex, der **einspaltig, eindeutig und nicht nullbar** sein
muss. Hat die Tabelle keinen — etwa weil ihr Primärschlüssel zusammengesetzt
ist — bricht der Lauf mit **E070** ab, statt einen Schlüssel zu raten. Und je
Tabelle ist genau **ein** Volltext-Index zulässig; er darf mehrere Spalten
umfassen, zwei getrennte Indizes melden **E071**.

Nicht jeder Dialekt trägt jedes Feld. Wo eines wegfällt, sagt es der Lauf —
beim Erzeugen wie beim Migrieren: eine `prefix_length` außerhalb von MySQL
meldet **W126**, weggelassene `include_columns` melden **W142**, ein nicht
steuerbares `clustered` meldet **W143**. Welcher Dialekt was kann, steht in
[`neutral-model-spec.md`](../../spec/neutral-model-spec.md).

#### F.7 Constraints

| Feld | Beschreibung |
| ---- | ------------ |
| `name` | Constraint-Name |
| `type` | `check`, `unique`, `exclude`, `foreign_key` |
| `columns` | beteiligte Spalten |
| `expression` | nur bei `check` (Raw-SQL) |
| `references` | nur bei `foreign_key`: `table`, `columns`, `on_delete`, `on_update` |

#### F.8 Partitionierung

| Feld | Beschreibung |
| ---- | ------------ |
| `type` | `range`, `hash`, `list` |
| `key` | Liste der Partitionierungs-Spalten |
| `partitions` | Liste der Kind-Partitionen (Felder unten) |

Je Kind-Partition:

| Feld | Gilt für | Beschreibung |
| ---- | -------- | ------------ |
| `name` | alle | Name der Partition (Pflicht) |
| `from` | `range` | Untere Grenze als Werte-Tupel; `MINVALUE` als Sentinel |
| `to` | `range` | Obere Grenze; `MAXVALUE` als Sentinel. Das Intervall ist halboffen — `to` gehört nicht mehr dazu |
| `values` | `list` | Die Werte, die in diese Partition fallen |
| `modulus` | `hash` | Anzahl der Eimer |
| `remainder` | `hash` | Welcher Eimer diese Partition ist (`0` bis `modulus - 1`) |
| `default` | `range`, `list` | Auffang-Partition für alles, was in keine andere fällt. Schließt `from`/`to`/`values`/`modulus` aus |
| `indices` | alle | Indizes, die nur auf diesem Kind liegen (nicht die vom Elternteil geerbten) |

Beispiel für `hash` — vier Eimer, vier Partitionen:

```yaml
partitioning:
  type: hash
  key: [customer_id]
  partitions:
    - { name: p0, modulus: 4, remainder: 0 }
    - { name: p1, modulus: 4, remainder: 1 }
    - { name: p2, modulus: 4, remainder: 2 }
    - { name: p3, modulus: 4, remainder: 3 }
```

#### F.9 Custom Types

```yaml
custom_types:
  order_status:               # enum
    kind: enum
    values: [pending, shipped]
  address:                    # composite (nur PostgreSQL nativ; sonst E054)
    kind: composite
    fields:
      street: { type: text, max_length: 200 }
      zip:    { type: char, length: 10 }
  positive_amount:            # domain
    kind: domain
    base_type: decimal
    precision: 10
    scale: 2
    check: "VALUE >= 0"
tables:
  orders:
    columns:
      status: { type: enum, ref_type: order_status }      # Spalte vom Typ der Enum
      total:  { type: enum, ref_type: positive_amount }   # Spalte vom Typ der Domain
```

#### F.10 Sequenzen

| Feld | Default | Beschreibung |
| ---- | ------- | ------------ |
| `start` | 1 | Startwert |
| `increment` | 1 | Schrittweite |
| `min_value`, `max_value` | — | Grenzen |
| `cycle` | false | Neustart nach `max_value` |
| `cache` | — | vorausberechnete Werte |
| `preserve_current_value` | false | Laufzeitwert über Migration retten — siehe [3.12](#312-sequenzenautowerte-korrekt-mitnehmen) |

#### F.11 Views

| Feld | Beschreibung |
| ---- | ------------ |
| `materialized` | `true` für Materialized View |
| `refresh` | `on_demand` oder `on_commit` (nur PostgreSQL) |
| `query` | SELECT-Anweisung |
| `columns` | optionale sichtbare Signatur: Liste aus Name **oder** `{ name, type }` |
| `dependencies` | `tables`, `views`, `columns` + Projektionsstatus (`*_projection_status`) |
| `source_dialect` | Quell-Dialekt des Query-Texts |

#### F.12 Trigger

| Feld | Pflicht | Werte |
| ---- | ------- | ----- |
| `table` | ja | Zieltabelle |
| `event` | ja | `insert`, `update`, `delete` |
| `timing` | ja | `before`, `after`, `instead_of` |
| `for_each` | nein | `row` (Default) oder `statement` |
| `condition` | nein | WHEN-Bedingung (oder `null`) |
| `body` | nein | Trigger-Rumpf |
| `dependencies`, `source_dialect` | nein | wie bei Routinen |

#### F.13 Procedures und Functions

| Feld | Procedure | Function | Beschreibung |
| ---- | :-------: | :------: | ------------ |
| `parameters` | ✓ | ✓ | Liste aus `{ name, type, direction: in\|out\|inout }` |
| `returns` | — | ✓ | `{ type, precision, scale }` |
| `deterministic` | — | ✓ | für MySQL DETERMINISTIC |
| `language` | ✓ | ✓ | Quell-Sprache (z. B. `plpgsql`) |
| `body` | ✓ | ✓ | Routinen-Rumpf |
| `dependencies` | ✓ | ✓ | `tables`, `views`, `columns` |
| `source_dialect` | ✓ | ✓ | Quell-DB des Rumpfs |

