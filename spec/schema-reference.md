# Schema-YAML-Referenz

Kurzreferenz fuer das neutrale Schema-Format von d-migrate.
Vollstaendige Spezifikation: [neutral-model-spec.md](./neutral-model-spec.md)

---

## Dateistruktur

```yaml
# ── Metadaten (Pflicht) ───────────────────
schema_format: "1.0"          # Format-Version (immer "1.0")
name: "Mein Schema"           # Schema-Name
version: "1.0.0"              # Anwendungs-Schema-Version

# ── Metadaten (optional) ──────────────────
description: "Beschreibung"   # Freitext
encoding: "utf-8"             # Standard-Encoding
locale: "de_DE"               # Standard-Locale

# ── Objekte ───────────────────────────────
custom_types: {}               # Benutzerdefinierte Typen
tables: {}                     # Tabellen
procedures: {}                 # Stored Procedures
functions: {}                  # User-Defined Functions
views: {}                      # Views
triggers: {}                   # Trigger
sequences: {}                  # Sequenzen
```

### Textwerte in YAML

Ein Feld, das Text erwartet (Namen, `version`, `values`, `ref_type`, Ausdrücke …), liest den Wert als
genau den Text, der in der Datei steht. Liest YAML einen ungequoteten Wert als Wahrheitswert, Zahl
oder leer und ergibt sich daraus ein anderer Text (`OFF` → `false`, `010` → `8`, `1.10` → `1.1`,
`1e3` → `1000.0`, `~` → `null`), ist die Datei ungültig. Das Lesen bricht ab und nennt Pfad,
geschriebenen Wert und Abhilfe (in Anführungszeichen setzen). Ein Eintrag `null` in einer Liste ist
ebenfalls ungültig. Liest sich der Wert unverändert zurück (`1`, `10`, `1.0`), ist er erlaubt. Felder
mit Typ (`required`, `precision`, …) lesen den Wert nach seinem Typ; `required: yes` bleibt `true`.
JSON kennt die Mehrdeutigkeit nicht.

---

## Typsystem

18 neutrale Typen, die pro Zieldatenbank automatisch uebersetzt werden:

| Typ | Attribute | Beschreibung |
|---|---|---|
| `identifier` | `auto_increment: true/false` | Auto-Increment Primaerschluessel |
| `text` | `max_length: <n>` | Variabler Text (VARCHAR/TEXT) |
| `char` | `length: <n>` **(Pflicht)** | Feste Laenge |
| `integer` | — | Ganzzahl |
| `smallint` | — | Kleine Ganzzahl |
| `biginteger` | — | Grosse Ganzzahl |
| `float` | `float_precision: single/double` | Gleitkommazahl |
| `decimal` | `precision: <p>`, `scale: <s>` **(Pflicht)** | Dezimalzahl |
| `boolean` | — | Wahrheitswert |
| `datetime` | `timezone: true/false` | Datum und Uhrzeit |
| `date` | — | Nur Datum |
| `time` | — | Nur Uhrzeit |
| `uuid` | — | Universelle ID |
| `json` | — | JSON-Daten |
| `xml` | — | XML-Daten |
| `binary` | — | Binaerdaten (BLOB/BYTEA) |
| `email` | — | E-Mail (VARCHAR(254), Laenge fest) |
| `enum` | `values: [...]` oder `ref_type: <name>` | Aufzaehlungstyp |
| `array` | `element_type: <typ>` **(Pflicht)** | Array |

---

## Spalten-Definition

```yaml
columns:
  <spaltenname>:
    type: <typ>                # Pflicht: einer der 18 neutralen Typen
    ordinal: 1                 # physische Spaltenposition (1-basiert); optional
    required: true             # NOT NULL (Default: false)
    unique: true               # UNIQUE-Constraint (Default: false); kein Index — der steht unter `indices` mit `unique: true`
    default: <wert>            # Default-Wert (Literal, Zahl, Boolean oder Funktion)

    # Typ-spezifische Attribute (siehe Typsystem-Tabelle oben)
    max_length: 255            # nur bei text
    length: 2                  # nur bei char (Pflicht)
    precision: 10              # nur bei decimal (Pflicht)
    scale: 2                   # nur bei decimal (Pflicht)
    timezone: true             # nur bei datetime
    float_precision: single    # nur bei float (Default: double)
    auto_increment: true       # nur bei identifier
    values: [a, b, c]          # nur bei enum (inline)
    ref_type: order_status     # nur bei enum (Verweis auf custom_types)
    values_constraint: ck_state  # nur bei enum mit values: Name des CHECK, der den Wertevorrat durchsetzt
    element_type: text         # nur bei array (Pflicht)

    # Generation (optional): woher der Wert kommt, wenn nicht durch Schreiben
    generation:
      type: identity           # identity | computed
      mode: by_default         # nur bei identity: by_default | always
      sequence_name: users_id_seq
      legacy_serial_syntax: true

    generation:
      type: computed           # berechnete Spalte
      expression: "menge * einzelpreis"   # Pflicht
      stored: true             # optional, Default false (virtuell)

    # Foreign Key (optional)
    references:
      table: <tabellenname>
      column: <spaltenname>
      on_delete: restrict      # restrict | cascade | set_null | set_default | no_action
      on_update: cascade       # (gleiche Optionen)
```

`ordinal` ist die 1-basierte physische Spaltenposition der Quelle. Reverse befuellt
es; Serialisierung und DDL-Generierung emittieren Spalten in dieser Reihenfolge, sodass
die Quell-Spaltenreihenfolge ueber den Round-Trip erhalten bleibt. In hand-authored
Schemata ist `ordinal` optional — fehlt es, gilt die Reihenfolge der Spalten im Dokument.
`ordinal` ist bewusst **kein** Bestandteil von `schema compare` (eine reine Umsortierung
ist kein Migrationsschritt).

**`required` an einer Schluesselspalte ist redundant, nie falsch.** Eine Spalte
im `primary_key` ist auf keinem der fuenf Dialekte nullable — die Server setzen
`NOT NULL` von sich aus, und wo einer es nicht tut (SQLite), schreibt d-migrate
es hin. Der Vergleich rechnet das auf **beiden** Seiten ein: ob `required: true`
dasteht oder fehlt, ergibt dasselbe Ergebnis. Dasselbe gilt fuer `unique`.

Der Reverse schreibt es an solchen Spalten deshalb **nicht** aus: was der
Primaerschluessel schon sagt, sagt er nicht ein zweites Mal.

`generation` ist mit `default` gegenseitig ausgeschlossen. Ein
`generation.sequence_name` beschreibt eine an die Spalte gebundene
owned/implizite Sequence; dieselbe Sequence darf nicht zusaetzlich unter
`sequences:` als eigenstaendige Business-Sequence definiert werden.

`type: identity` gilt nur fuer `integer` und `biginteger`.

`type: computed` traegt eine berechnete Spalte. `expression` ist roher
SQL-Text und wird nicht uebersetzt — er muss auf dem Zieldialekt gueltig sein.
Was der Zieldialekt nicht parsen kann (PostgreSQLs `::`-Cast oder sein interner
`~~`-Operator, MySQLs Backticks), wird **nicht** weitergereicht: die Spalte
entsteht dann als gewoehnliche, und der Lauf meldet `E053`. Dieselbe Regel wie
bei einem CHECK-Ausdruck — es ist dasselbe Wesen.
Geprueft wird, was ohne SQL-Parser entscheidbar ist: dass ein Ausdruck
dasteht, dass er sich nicht auf die Spalte bezieht, die er berechnet, und dass
die genannten Spalten existieren.

`stored` unterscheidet die gespeicherte von der virtuellen Form. Nicht jeder
Dialekt kennt beide: **PostgreSQL kennt nur die gespeicherte** — dort wird der
Wert unabhaengig von der Angabe gespeichert, und der Vergleich rechnet das ein,
damit ein Round-Trip nicht als Aenderung erscheint.

**Wie der Ausdruck verglichen wird.** Er wird **nur dann** verglichen, wenn zwei
gleichartige Formen gegeneinanderstehen: ueber ein `raw-text-provenance`-Overlay
(zwei Autorentexte) oder ueber den Sandkasten (`migrate.raw_sql_sandbox`, zwei
Serverformen). Ohne das ist die Frage nicht entscheidbar — die Autorenform und
die Form, die der Server fuehrt, stimmen nie woertlich ueberein — und
`schema migrate` plant dann nichts, meldet aber `W137`: eine Aenderung waere
nicht migriert worden. Steht eine Aenderung dagegen fest, blockt der Lauf mit
`E137`; das Aendern eines Berechnungsausdrucks schreibt die Tabelle unter
exklusiver Sperre neu, und auf manchen Servern fuehrt der einzige Weg dorthin
ueber das Loesen der Spalte — samt ihren Indizes.

Das ist die eine Ausnahme von der sonstigen Regel fuer rohen SQL-Text, wo ohne
Herkunft konservativ **geplant** wird: dort kostet ein Fehlalarm ein
`CREATE OR REPLACE`, hier eine Neuschreibung.

### Default-Werte

```yaml
default: "active"              # String-Literal
default: 42                    # Zahl
default: true                  # Boolean
default: current_timestamp     # DB-Funktion (pro Dialekt uebersetzt)
default: gen_uuid              # UUID-Generierung (pro Dialekt uebersetzt)
default:                       # Sequence-basierter Default
  sequence_nextval: invoice_seq  # Referenziert schema.sequences
```

Hinweis: `sequence_nextval` ist eine Objektform und nur fuer numerische/Identifier-Spalten
zulaessig. Alte `nextval(...)`-Textnotationen werden mit E122 abgelehnt.

**Ein Funktions-Default ist ein Name, kein Ausdruck.** Jeder Dialekt uebersetzt
die Namen, die er kennt. Was ein Reverse nicht erkennt, legt er als Servertext
in demselben Feld ab — ein PostgreSQL-Default kann dort also
`ARRAY['NEW'::order_status]` heissen. Beim Erzeugen fuer einen **anderen**
Dialekt wird solcher Text nicht weitergereicht: der Default entfaellt, und der
Lauf meldet `E053`. Nur auf dem Dialekt, aus dem er stammt, bleibt er stehen.

---

## Tabellen-Definition

```yaml
tables:
  <tabellenname>:
    description: "..."         # Optional
    columns: {}                # Pflicht (mindestens eine Spalte)
    primary_key: [id]          # Pflicht (einfach oder composite: [col1, col2])

    # Indizes (optional)
    indices:
      - name: idx_name
        columns:
          - col1
          - name: col2
            direction: desc   # Optional: asc | desc
        type: btree            # btree | hash | gin | gist | brin | spgist | spatial | fulltext | bitmap | equality
        unique: false          # Default: false; eindeutiger Index, kein UNIQUE-Constraint (SQLite liest ihn als Index zurueck)
        where: "col2 IS NOT NULL" # Optionales Partial-Index-Praedikat (Raw-SQL)

    # Constraints (optional)
    constraints:
      - name: chk_name
        type: check            # check | unique | foreign_key
        expression: "col > 0"  # nur bei check
        columns: [col1]        # bei unique und foreign_key

      # Composite Foreign Key als Constraint
      - name: fk_composite
        type: foreign_key
        columns: [col_a, col_b]
        references:
          table: andere_tabelle
          columns: [id_a, id_b]
          on_delete: cascade

    # Partitionierung (optional)
    partitioning:
      type: range              # range | hash | list
      key: [spalte]
      # Partitionierung ist vergleichs- und fingerprint-relevant: `schema compare`
      # meldet Unterschiede in Strategie, Schlüssel und Kind-Partitionen (kindweise
      # als Menge — die Reihenfolge der Kinder ist nicht signifikant).
      partitions:
        # RANGE: from/to als Bound-Tupel (Sentinels MINVALUE/MAXVALUE);
        # HASH: modulus/remainder; LIST: values; DEFAULT-Partition: default: true
        # Literale tragen ihr SQL-Quoting (`'2025-01-01'`) — identisch für alle Ziel-Dialekte.
        - name: part_2025
          from: ["'2025-01-01'"]
          to: ["'2026-01-01'"]
          # Kind-lokale Indizes (nur direkt auf der Partition definierte; vom
          # Parent propagierte Indizes/Constraints/FKs bleiben am Parent).
          indices:
            - name: idx_part_2025_col
              columns: [col]
```

---

## Gleichheitsindex

Ein Index mit `type: equality` beschreibt Gleichheit über den vollständigen
Schlüssel. `columns` nennt zuerst die Geltungsbereichsspalte und dann die
Wertspalte. Beide sind einfache, unterschiedliche Spalten ohne Sortierung,
Präfix, Ausdruck oder weitere Indexoptionen. Mit `unique: true` darf ein
Schlüssel höchstens einmal vorkommen. Eine Zeile mit SQL-`NULL` in einer der
beiden Spalten nimmt an dieser Regel nicht teil. Ein JSON-Wert `null` zählt
dagegen zum Schlüssel.

```yaml
indices:
  - name: one_value_per_tenant
    type: equality
    columns: [tenant_id, value]
    unique: true
```

PostgreSQL ab Version 16 unterstützt Text, UUID und Ganzzahlen für den
Geltungsbereich und `text` oder `json` für den Wert. Andere Zieldialekte
sowie partitionierte PostgreSQL-Tabellen melden die fehlende Unterstützung.

---

## Custom Types

### Enum

```yaml
custom_types:
  order_status:
    kind: enum
    values: [pending, processing, shipped, delivered]
    description: "..."         # Optional
```

Verwendung in Spalten: `type: enum` + `ref_type: order_status`

### Composite

```yaml
custom_types:
  address:
    kind: composite
    fields:
      street: { type: text, max_length: 200 }
      city:   { type: text, max_length: 100 }
```

### Domain

```yaml
custom_types:
  positive_amount:
    kind: domain
    base_type: decimal
    precision: 10
    scale: 2
    check: "VALUE >= 0"
    default: 0                 # Optional — Standardwert der Domain (wie `default` einer Spalte)
    not_null: true             # Optional — Domain verbietet NULL (Standard: false)
    collation: "C"             # Optional — Kollation, die vom Basistyp abweicht
```

`base_type` darf Länge und Array tragen: `varchar(50)`, `char(5)`, `timestamp(3)`, `integer[]`,
`varchar(50)[]`. Ein Basistyp mit Länge ist ein anderer Typ als derselbe ohne Länge
(`varchar(50)` gegen `varchar`, das unbegrenzt ist); `char` ohne Länge ist `char(1)`. `precision`/`scale`
gelten nur bei `decimal`. Ein Array-Basistyp ist nur auf PostgreSQL abbildbar. Regeln und Grenzen:
`ddl-generation-rules.md` §6.3.

`default`, `not_null` und `collation` gelten nur für `kind: domain` und nur auf **PostgreSQL**:
dort rendert `schema generate` sie in `CREATE DOMAIN` (`COLLATE`, `DEFAULT`, `NOT NULL`,
`CHECK`), liest der Reverse sie aus dem Katalog und vergleicht `schema migrate` sie. MySQL, SQLite,
SQL Server und Oracle haben keine Domain — sie rendern Basistyp und `check` an der Spalte
und ignorieren die drei Felder (`NOT NULL` und `DEFAULT` steuert dort die Spalte selbst).

Verwendung in Spalten: `type: enum` + `ref_type: positive_amount` (wie bei der Enum). Je Dialekt:
PostgreSQL erzeugt eine Spalte vom Typ der Domain (`"price" "positive_amount"`); MySQL, SQLite,
SQL Server und Oracle erzeugen eine Spalte vom Basistyp mit dem `check` der Domain. `schema reverse`
schreibt eine PostgreSQL-Spalte vom Typ einer Domain in dieser Form: `type: enum` und
`ref_type: <Domain>`, nicht den Basistyp der Domain. Der Name verweist auf einen Eintrag in
`custom_types`; eine Domain, die der Reverse nicht in `custom_types` führt, steht als Basistyp.

* `default` hat dieselben Formen wie `default` einer Spalte (Skalar, `{ function: … }`,
  `{ sequence_nextval: … }`).
* `not_null` gehört der Domain, nicht der Spalte: eine Spalte vom Typ der Domain trägt
  `required` nur, wenn die Spalte selbst `NOT NULL` ist.
* `collation` ist der Name der Kollation, als **ein** Bezeichner: `C`, `en_US.utf8` und `de_DE.UTF-8`
  sind je ein Name (der Punkt gehört dazu); Anführungszeichen sind optional (`C` und `"C"` sind
  dieselbe). Eine Kollation außerhalb von `pg_catalog` schreiben Sie Schema-qualifiziert und
  **gequotet**: `"app"."ci"`. Die Groß-/Kleinschreibung zählt. Ein bloßes `app.ci` ist der
  eine Name `app.ci`, keine Qualifizierung. `COLLATE "default"` gleich der Kollation des
  Basistyps ist von einer fehlenden Kollation nicht zu unterscheiden.

---

## Procedures und Functions

```yaml
procedures:
  update_status:
    description: "..."
    parameters:
      - name: p_id
        type: integer
        direction: in          # in | out | inout
    language: plpgsql          # Quell-Sprache
    body: |
      BEGIN
          UPDATE orders SET status = 'done' WHERE id = p_id;
      END;
    dependencies:
      tables: [orders]
      columns:
        orders: [id, status]
    source_dialect: postgresql

functions:
  calc_total:
    parameters:
      - { name: p_id, type: integer, direction: in }
    returns:
      type: decimal
      precision: 10
      scale: 2
    language: plpgsql
    deterministic: false       # Fuer MySQL: DETERMINISTIC / NOT DETERMINISTIC
    volatility: immutable      # PostgreSQL: immutable | stable | volatile
    strict: true               # PostgreSQL: STRICT / RETURNS NULL ON NULL INPUT
    body: |
      BEGIN RETURN 0; END;
    dependencies:
      tables: [orders]
    source_dialect: postgresql
```

---

## Views

```yaml
views:
  active_orders:
    description: "..."
    materialized: false        # true fuer Materialized Views
    refresh: on_demand         # on_demand | on_commit (nur materialized, nur PG)
    query: |
      SELECT * FROM orders WHERE status != 'delivered'
    columns:
      - name: id
        type: integer
    dependencies:
      tables: [orders]
      table_projection_status: complete
      column_projection_status: complete
      routine_projection_status: empty_verified
    source_dialect: postgresql
```

`dependencies.tables` listet bei Views die Basistabellen. Optionale
Abhaengigkeiten auf andere Views werden in `dependencies.views`
aufgefuehrt. Generatoren duerfen zusaetzliche View-Abhaengigkeiten best
effort aus `query` ableiten.

`columns` ist optional und beschreibt die sichtbare View-Signatur in
Ausgabereihenfolge. PostgreSQL-Diff-Migrationen rendern `CREATE OR REPLACE
VIEW` nur, wenn diese Signatur fuer Vorher- und Nachher-Zustand bekannt und
kompatibel ist. Projection-Status-Felder in `dependencies` nutzen die Werte
`complete`, `empty_verified`, `incomplete_privilege`,
`incomplete_object_missing` oder `unknown`.

---

## Triggers

```yaml
triggers:
  trg_updated_at:
    table: orders              # Pflicht: Zieltabelle
    event: update              # insert | update | delete (Skalar) …
    # … oder Liste für Multi-Event-Trigger (PostgreSQL INSERT OR UPDATE):
    # event: [insert, update]
    timing: before             # before | after | instead_of
    for_each: row              # row | statement
    condition: "OLD.x != NEW.x"  # Optional: WHEN-Bedingung
    body: |
      NEW.updated_at = CURRENT_TIMESTAMP;
    dependencies:
      tables: [orders]
      columns:
        orders: [updated_at]
    source_dialect: postgresql
```

---

## Sequences

```yaml
sequences:
  invoice_seq:
    description: "..."
    start: 10000               # Startwert
    increment: 1               # Schrittweite
    min_value: 10000           # Minimum
    max_value: 99999999        # Maximum
    cycle: false               # Neustart nach max_value?
    cache: 20                  # Vorausberechnete Werte
```

---

## Minimalbeispiel

```yaml
schema_format: "1.0"
name: "Minimal"
version: "1.0.0"

tables:
  users:
    columns:
      id:
        type: identifier
        auto_increment: true
      name:
        type: text
        max_length: 100
    primary_key: [id]
```

---

## Verwandte Dokumentation

- [Neutrale-Modell-Spezifikation](./neutral-model-spec.md) — Vollstaendige Spezifikation
- [DDL-Generierungsregeln](./ddl-generation-rules.md) — Wie das Schema in DDL uebersetzt wird
- [Schnellstart-Anleitung](../docs/user/guide.md) — Erste Schritte mit d-migrate
