# Code-Ledger-System

Dieses Dokument beschreibt die Konventionen des Error-/Warning-Code-
Ledger-Systems. Fuer die maschinenlesbare Struktur siehe das JSON-Schema
unter `ledger/code-ledger-<version>.schema.json`.

---

## Zweck

Jeder nutzersichtbare Error- oder Warning-Code in d-migrate ist im
Ledger registriert. Das Ledger stellt sicher, dass:

- kein Code ohne Test und Evidence existiert
- Codes versioniert und nachvollziehbar eingefuehrt werden
- Code-Luecken und Statuswechsel explizit dokumentiert sind
- `CodeLedgerValidationTest` die Einhaltung automatisch prueft

---

## Dateikonvention

Alle Ledger-Dateien liegen unter `ledger/`:

| Datei | Zweck |
|-------|-------|
| `error-code-ledger-<version>.yaml` | Alle Error-Codes (E-Serie) fuer eine Version |
| `warn-code-ledger-<version>.yaml` | Alle Warning-Codes (W-Serie) fuer eine Version |
| `code-ledger-<version>.schema.json` | JSON-Schema fuer die YAML-Dateien |
| `ddl-single-exceptions-<version>.yaml` | Dokumentierte Golden-Master-Abweichungen |

Pro Minor-Version existiert ein eigener Satz
Ledger-Dateien. Die Dateien einer aelteren Version werden nicht
veraendert — neue Codes oder Statuswechsel kommen in die Dateien der
neuen Version.

---

## Code-Nummernbereiche

| Bereich | Zuordnung |
|---------|-----------|
| E001 - E020 | Schema-Validierung (SchemaValidator) |
| E052 - E056 | Dialekt-Inkompatibilitaeten (Composite, Routine, Sequence) |
| E057 | Multi-Dialekt action_required: MySQL Partial-Index-Predicate, SQLite-helper_table `WITHOUT ROWID` + `SequenceNextVal`, Oracle LOB-Schlüsselspalte (UNIQUE/PRIMARY KEY, ORA-02329) und direkter LOB-Vergleich in einem CHECK (ORA-22848) + mehrspaltiger Oracle-Volltext-Index (ein Oracle-Text-Index deckt genau eine Spalte, ORA-29851) + Ausdrucks-Index auf SQL Server (T-SQL indiziert nur eine persistierte berechnete Spalte) + exakter Gleichheitsindex auf einem Ziel ohne passende Unterstützung |
| E058 | SQLite-helper_table: externe Objekte referenzieren `dmg_sequences`; Rollback-Preflight bricht ab |
| E059 | SQLite-helper_table: Sequence-backed column im PRIMARY KEY |
| E060 | Split-Diagnostik (Phasenkonflikt); SQLite-helper_table-Rollback zusätzlich: ATTACHed Datenbanken detektiert |
| E061 - E065 | Cross-Dialect-Partitionierung PG↔MySQL↔Oracle: Grenze, die der Zieldialekt nicht exakt ausdrücken kann (Non-UTC-Offset; Oracle zusätzlich Bruchteilsekunden) — jeweils Shift, nicht abbildbarer Schlüsseltyp (Oracle zusätzlich: LOB `ORA-14135`, `TIMESTAMP WITH TIME ZONE` `ORA-03001`), LIST-DEFAULT-Verwurf (Transfer-Verlust), nicht hebbarer UNIQUE-Partition-Index, FK auf partitionierter Tabelle |
| E066 | MSSQL: mehr als ein Index beansprucht die Ablage der Tabelle (SQL Server erlaubt genau einen clustered Index; welcher gemeint ist, ist nicht entscheidbar — `clustered` an den übrigen entfernen) |
| E073 | Oracle: zwei berechnete Spalten derselben Tabelle mit identischem (getrimmten) Ausdruckstext (`ORA-54015`), unabhängig von `VIRTUAL`/`MATERIALIZED` |
| E074 | Oracle: ein Ausdrucks-Index und ein gewöhnlicher Index auf einer berechneten Spalte mit demselben Ausdruck sind derselbe Index (`ORA-01408`) |
| E120 - E121 | Erweiterte Validierung (Trigger, Views) |
| E122 - E123 | Sequence-Default-Validierung |
| E124 | Support-Namenskollision |
| E125 | Sequence-internal-Validierung (Inkrement/Bereich) |
| E130 - E133 | Identity-Generation-Validierung (Typ, Default-Konflikt, `sequence_name`) |
| E134 - E136 | Computed-Generation-Validierung: fehlender Ausdruck, Default-Konflikt, unbekannte oder selbstbezuegliche Spalte im Ausdruck |
| E137 | **Zurückgezogen.** Stand für „der Berechnungsausdruck hat sich belegt geändert, `schema migrate` führt das nicht aus". Die Änderung wird heute als `AlterColumnGeneration` geplant; ob der Zielserver sie ausführen kann, sagt der Renderer, der Dialekt und Version kennt. Die Kennung bleibt vergeben und wird nicht neu belegt — sie stand in ausgelieferten Berichten. |
| W001 | Float-fuer-Geldbetraege-Warnung |
| W100 - W112 | Dialekt-Warnungen (Typ-Mapping, Index-Konvertierung) |
| W113 | Circular-FK-Warnung |
| W114 - W117 | Sequence-Emulation-Warnungen (MySQL, SQLite) |
| W137 | Migrate: der Berechnungsausdruck einer Spalte wurde **nicht verglichen** (weder Herkunft noch Sandkasten konnten entscheiden); eine Änderung daran wäre nicht migriert worden |
| W119 | SQLite-helper_table: NOT-NULL- und CHECK-`IS NOT NULL`-Suppression auf sequence-getragener Spalte |
| W120 | Multi-Dialekt: MySQL SRID-Hinweis, SQLite-helper_table-Reverse Trigger-Body-modifiziert |
| W121 | SQLite-helper_table: Conflict-Gap-INFO |
| W122 | SQLite-helper_table: AFTER-INSERT-Sequence-Trigger feuert UPDATE auf Zieltabelle |
| W123 | SQLite-helper_table-Rollback: ATTACHed Datenbanken detektiert |
| W124 | SQLite-helper_table-Reverse: User-BEFORE-INSERT-Trigger maskiert kanonisches `_bi`-Paar |
| W125 - W126 | Index-Präfixlängen: MySQL-Index auf TEXT/BLOB ohne Präfix übersprungen; PG/SQLite verwerfen eine MySQL-Präfixlänge (Voll-Spalten-Index) |
| W129 - W131 | Cross-Dialect-Partitionierung PG↔MySQL↔Oracle: timestamptz→UTC-Normalisierung, HASH-Platzierungsdivergenz, gehobener Partition-Index umbenannt |
| W132 | Cross-Dialect: `fulltext`-Spalte zu TEXT degradiert (Volltext-Suche nicht erhalten; manueller `FULLTEXT`-Index in MySQL bzw. FTS5-Virtual-Table in SQLite nötig) |
| W133 | PostgreSQL-Generate: `FULLTEXT`-Index ohne `tsvector`-Spalte nicht expandierbar (keine GiST-Volltext-Spalte vorhanden; manuell `tsvector`-Spalte + `tsvector_update_trigger` ergänzen oder MySQL/SQLite als Ziel wählen) |
| W134 | Migrate: `enum`-Spalte als bloßes `TEXT` migriert, Werte nicht durchgesetzt — die Spalte führt weder eigene Werte (die ein `CHECK` durchsetzt) noch einen `ref_type` (den ein eigener Typ trägt) |
| W135 | SQLite-Generate: Identity-/AUTO_INCREMENT-Spalte in zusammengesetztem PRIMARY KEY verliert AUTOINCREMENT (SQLite erlaubt die Form nur als einspaltigen `INTEGER PRIMARY KEY`) |
| W136 - W141 | MSSQL-Generate (SQL Server): Länge > 4000 → `NVARCHAR(MAX)` (W136); JSON/Array → `NVARCHAR(MAX)` (W137); UNIQUE auf NULL-fähiger Spalte — höchstens eine NULL-Zeile (W138); `DECIMAL`-Präzision > 38 gekappt (W139); Identity `BY DEFAULT`/Default auf Identity-Spalte (W140); Index auf LOB-Schlüsselspalte übersprungen (W141) |
| W142 - W143 | Abdeckende und clustered Indizes: INCLUDE-Spalten fallen weg, weil der Dialekt keine abdeckenden Indizes kennt — die Schlüsselspalten werden indiziert, die eingeschlossenen **nicht** angehängt (das änderte bei `unique` die Eindeutigkeit) (W142); der Index wird gewöhnlich statt clustered angelegt, weil der Dialekt die Ablage der Tabelle nicht steuern lässt (W143) |
| W144 | MSSQL: Partition Function und Scheme je Tabelle angelegt (SQL Server teilt diese Objekte datenbankweit; das neutrale Modell traegt Partitionierung je Tabelle, eine geteilte Vorlage wird deshalb zu einem Paar je Tabelle — funktional gleichwertig, physisch mehr Objekte) |
| W145 - W154 | Oracle-Generate: deklarierte Text-/Zeichenlaenge ueber dem VARCHAR2/CHAR-Limit → `CLOB` (W145); `time`-Spalte → `VARCHAR2(8)`-Text, kein natives Zeit-Typ (W146); `date`-Spalte → Oracle `DATE` mit Uhrzeitkomponente, Reverse liefert `datetime` (W147, INFO); `NUMBER`-Praezision > 38 gekappt (W148); `array`-Spalte → `JSON`, kein natives Array (W149); `gen_uuid`-Default → `RAWTOHEX(SYS_GUID())` ohne Bindestriche (W150, INFO); Identity-Generierung bzw. DEFAULT auf Identity-Spalte verworfen (W151); Index auf LOB-Schluesselspalte uebersprungen (W152); `ON DELETE SET DEFAULT` ohne Oracle-Aequivalent verworfen (W153); Text-Search-Konfiguration eines Volltext-Index verworfen — Oracle waehlt den Analyzer ueber eine benannte `CTX_DDL`-Lexer-Preference (W154) |
| W155 | Oracle-Generate: partieller Index als voller Index angelegt (Oracle traegt kein Index-Praedikat) |
| W156 - W157 | LIST-Partitionierung ohne LIST-Dialekt: aus einem `partition-mapping`-Overlay als RANGE gerendert, samt der Weitung, die das mit sich bringt (W156); ohne Overlay der Hinweis, woran ein solches zu binden waere (W157, INFO) |
| W158 | PostgreSQL unter 18: eine virtuelle berechnete Spalte (`stored: false`) wurde als `STORED` gerendert — die virtuelle Form gibt es dort nicht |
| W159 | Das Preserve-Fenster ist auf diesem Ziel serialisiert statt atomar: ein Fehlschlag darin laesst Angewandtes stehen (Oracle — jedes DDL committet implizit) |
| W161 | `data transfer`: eine berechnete Zielspalte wird aus der Übertragung ausgelassen (nirgends schreibbar); das Ziel rechnet sie selbst |
| W162 | Cross-Dialect: `array`-Spalte verliert ihre Array-Eigenschaft — MySQL rendert sie als `JSON`, SQLite als `TEXT`; ein Reverse liest `json` bzw. `text` ohne Elementart zurück |
| W163 | Cross-Dialect: eine Identity-Spalte mit `mode: always` wird auf MySQL und SQLite als Autowert gerendert, der ausdrücklich gesetzte Werte annimmt — der Modus ist am Ziel nicht durchgesetzt (Schwesterfall von `W140` auf SQL Server) |
| W164 | SQLite-Tabellenneubau: die Datei führt `without_rowid: true`, die Datenbank-Tabelle ist eine Rowid-Tabelle — der Neubau behält das Merkmal der Datenbank, die Tabelle bleibt eine Rowid-Tabelle (nur `schema migrate` Up) |

Neue Codes werden am Ende des jeweiligen Bereichs angefuegt.
Luecken (z.B. E021-E051) sind reservierte Bereiche fuer kuenftige
Erweiterungen.

---

## Erlaubte Statuse

| Status | Bedeutung | Pflichtfelder |
|--------|-----------|---------------|
| `active` | Code wird im Produktionscode emittiert | `test_path`, `evidence_paths` |
| `not_applicable` | Code existiert nicht (Luecke) oder ist in dieser Version nicht anwendbar | `note` (empfohlen) |
| `reserved` | Code ist definiert und dokumentiert, aber noch nicht emittiert | `note` mit Verweis auf das Arbeitspaket, das ihn aktiviert |

Die `if/then`-Regel im JSON-Schema erzwingt `test_path` und
`evidence_paths` nur fuer `status: active`.

---

## Entry-Typen

| Typ | Bedeutung |
|-----|-----------|
| `standard` | Regulaerer Code mit Test- und Evidence-Nachweis |
| `rest_path` | Code, dessen Testabdeckung noch nicht automatisiert ist; erfordert zusaetzlich `why_not_automated`, `evidence_owner`, `priority`, `planned_remediation` |

---

## Lebenszyklus eines Codes

```
1. Planung     → Code-Nummer reservieren, im WP-Plan dokumentieren
2. Ledger      → Eintrag mit status: reserved + note: "aktiviert in WP 6.x"
3. Implementierung → Emittierenden Code und Test schreiben
4. Hochstufung → status: active, test_path + evidence_paths ergaenzen
```

Ein Code darf **nicht** als `active` eingetragen werden, solange kein
emittierender Code und kein Test existieren — `CodeLedgerValidationTest`
prueft, dass aktive Eintraege gueltige `test_path`- und
`evidence_paths`-Verweise auf existierende Dateien haben.

---

## Validierung

`CodeLedgerValidationTest` (unter
`hexagon/core/src/test/kotlin/dev/dmigrate/core/validation/`)
prueft pro Version:

- Schema-Datei existiert
- Keine Duplikat-Codes
- Gueltige `level`-, `entry_type`-, `status`-Werte
- `active`-Eintraege haben `test_path` und `evidence_paths`
- Referenzierte Dateien existieren im Repo
- `evidence_paths` haben gueltige `path_type`-Werte
- `rest_path`-Eintraege haben die Pflichtfelder

---

## Evidence-Pfade

Jeder aktive Eintrag verweist ueber `evidence_paths` auf die Dateien,
die den Code belegen:

| `path_type` | Bedeutung |
|-------------|-----------|
| `production` | Produktionscode, der den Code emittiert |
| `test` | Testcode, der den Code ausubt |
| `documentation` | Dokumentation, die den Code beschreibt |
