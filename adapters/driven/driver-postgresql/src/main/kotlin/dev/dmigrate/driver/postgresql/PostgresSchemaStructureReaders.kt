package dev.dmigrate.driver.postgresql

import dev.dmigrate.core.model.*
import dev.dmigrate.driver.SchemaReadNote
import dev.dmigrate.driver.SchemaReadSeverity
import dev.dmigrate.driver.metadata.JdbcOperations
import dev.dmigrate.driver.metadata.SchemaReaderUtils

internal fun readPostgresTables(
    session: JdbcOperations,
    schema: String,
    domainBases: Map<String, NeutralType>,
    notes: MutableList<SchemaReadNote>,
): Map<String, TableDefinition> {
    val tableRefs = PostgresMetadataQueries.listTableRefs(session, schema)
    // Einmal je Lesevorgang: an diesem Schema haengt, ob ein Typ namens
    // `geometry`/`geography` wirklich PostGIS gehoert (siehe
    // [PostgresTableMetadataQueries.postgisSchema]).
    val postgisSchema = PostgresMetadataQueries.postgisSchema(session)
    val result = LinkedHashMap<String, TableDefinition>()
    for (ref in tableRefs) {
        result[ref.name] = readPostgresTable(session, schema, ref.name, ReadContext(postgisSchema, domainBases), notes)
    }
    return result
}

/** Was eine Tabelle ueber ihre Spalten hinaus braucht: die PostGIS-Heimat und die Basistypen der gelesenen Domains. */
private data class ReadContext(val postgisSchema: String?, val domainBases: Map<String, NeutralType>)

/**
 * Die Domains, auf die eine Spalte verweisen darf, mit ihrem neutralen Basistyp: die Domain steht in `custom_types`
 * **und** ihr Basistyp hat ein neutrales Gegenstueck ([DomainBaseTypes.baseTypeOf]). Eine Domain ueber einer Domain
 * oder ueber `real`, `bit(n)`, `numeric` ohne `precision`, einem Array ueber `varchar(n)` bleibt aussen vor: ihre
 * Spalte liest wie ohne Domain-Erkennung.
 */
internal fun domainBasesOf(customTypes: Map<String, CustomTypeDefinition>): Map<String, NeutralType> =
    customTypes.filterValues { it.kind == CustomTypeKind.DOMAIN }
        .mapNotNull { (name, def) -> DomainBaseTypes.baseTypeOf(def)?.let { name to it } }.toMap()

private fun readPostgresTable(
    session: JdbcOperations,
    schema: String,
    tableName: String,
    context: ReadContext,
    notes: MutableList<SchemaReadNote>,
): TableDefinition {
    val postgisSchema = context.postgisSchema
    val columnRows = PostgresMetadataQueries.listColumns(session, schema, tableName)
    val primaryKeyColumns = PostgresMetadataQueries.listPrimaryKeyColumns(session, schema, tableName)
    val foreignKeys = PostgresMetadataQueries.listForeignKeys(session, schema, tableName)
    val uniqueConstraints = PostgresMetadataQueries.listUniqueConstraintColumns(session, schema, tableName)
    val checkConstraints = PostgresMetadataQueries.listCheckConstraints(session, schema, tableName)
    val indexRows = PostgresMetadataQueries.listIndices(session, schema, tableName)

    val singleColumnUnique = SchemaReaderUtils.singleColumnUniqueFromConstraints(uniqueConstraints)
    // Der Name kommt aus `pg_constraint`, nicht aus der Indexliste: nur ein
    // Constraint laesst sich als Constraint abbauen.
    val singleColumnUniqueNames = SchemaReaderUtils.singleColumnUniqueNamesFromConstraints(uniqueConstraints)

    // VA2 (Spatial): PostGIS-Subtyp + SRID je Geometrie- und Geographiespalte
    // (leer ohne PostGIS). srid 0 (= keine SRID) → null, damit das Modell
    // sauber bleibt.
    val postgisScan = PostgresMetadataQueries.listPostgisColumns(session, schema, tableName)
    val postgisColumns = postgisScan.columns
    notePostgisOutOfReach(tableName, columnRows, postgisScan, postgisSchema, notes)

    val columns = LinkedHashMap<String, ColumnDefinition>()
    for (row in columnRows) {
        val columnName = row["column_name"] as String
        val isPrimaryKeyColumn = columnName in primaryKeyColumns
        val isIdentity = (row["is_identity"] as? String) == "YES"
        // Welche der beiden Formen es ist, sagt nur `pg_attribute.attgenerated`
        // (`s` gespeichert, `v` virtuell): `information_schema.is_generated`
        // meldet fuer beide `ALWAYS` (gegen 18.6 gemessen). Bis PostgreSQL 17
        // gibt es nur die gespeicherte Form, ab 18 auch die virtuelle — und
        // sie zur gespeicherten zu erklaeren machte aus einer berechneten
        // Spalte still eine materialisierte.
        val computed = (row["generation_expression"] as? String)
            ?.takeIf { (row["is_generated"] as? String) == "ALWAYS" }
            ?.let {
                ColumnGeneration.Computed(
                    expression = it,
                    stored = (row["generated_kind"] as? String)?.trim() != "v",
                )
            }
        val mapping = PostgresTypeMapping.mapColumn(
            PostgresTypeMapping.ColumnInput(
                dataType = row["data_type"] as String,
                udtName = (row["udt_name"] as? String) ?: (row["data_type"] as String),
                udtSchema = row["udt_schema"] as? String,
                postgisSchema = postgisSchema,
                isPkCol = isPrimaryKeyColumn,
                isIdentity = isIdentity,
                identityGeneration = row["identity_generation"] as? String,
                colDefault = row["column_default"] as? String,
                generatedSequenceName = row["generated_sequence_name"] as? String,
                charMaxLen = (row["character_maximum_length"] as? Number)?.toInt(),
                numPrecision = (row["numeric_precision"] as? Number)?.toInt(),
                numScale = (row["numeric_scale"] as? Number)?.toInt(),
                tableName = tableName,
                colName = columnName,
                geometrySubtype = postgisColumns[columnName]?.subtype,
                geometrySrid = postgisColumns[columnName]?.srid,
            )
        )
        // Eine Spalte vom Typ einer Domain nennt die Domain; `data_type`/`udt_name` tragen nur deren Basistyp.
        // Eine Erzeugungsart (Identity, Serial, berechnet) bleibt beim Basistyp: das Modell traegt sie nur dort.
        val domainType = if (mapping.generation == null && computed == null && mapping.type !is NeutralType.Identifier) {
            domainColumnType(row, schema, context.domainBases, mapping.type)
        } else {
            null
        }
        if (mapping.note != null && domainType == null) notes += mapping.note

        // PK-Spalten folgen der Reverse-Konvention required=false/unique=false —
        // PK impliziert beides (MySQL-Praezedenz, dieselbe Regel in allen fuenf
        // Lesern). `unique` hielt sie hier schon, `required` nicht: PostgreSQL
        // meldete als einziger Leser `required: true`, und ein Vergleich gegen
        // eine Schemadatei, die `required` an der PK-Spalte weglaesst, zeigte
        // deshalb einen Unterschied, den niemand herstellen kann.
        // `column_not_null` ist `pg_attribute.attnotnull`: das NOT NULL einer Domain bleibt an der
        // Domain (Issue #59). Fehlt die Spalte im Ergebnis (Fixture), gilt `is_nullable`.
        val columnNotNull = row["column_not_null"] as? Boolean ?: ((row["is_nullable"] as String) == "NO")
        val required = !isPrimaryKeyColumn && columnNotNull
        val unique = if (isPrimaryKeyColumn) false else columnName in singleColumnUnique
        val colDefault = row["column_default"] as? String
        val defaultValue = when {
            // Serial PK: the autoincrement/identity carries the default.
            isPrimaryKeyColumn && PostgresTypeMapping.isSerialDefault(colDefault) -> null
            // N5: a non-PK `nextval` default is a named-sequence reference, not identity.
            PostgresTypeMapping.isSerialDefault(colDefault) ->
                PostgresTypeMapping.sequenceNameFromNextval(colDefault)?.let { DefaultValue.SequenceNextVal(it) }
            else -> PostgresTypeMapping.parseDefault(colDefault)
        }

        columns[columnName] = ColumnDefinition(
            type = domainType ?: mapping.type,
            required = required,
            unique = unique,
            uniqueConstraintName = if (unique) singleColumnUniqueNames[columnName] else null,
            default = defaultValue,
            generation = computed ?: mapping.generation,
            // information_schema.columns.ordinal_position ist 1-basiert + dicht (Drop-Lücken
            // bereits aufgelöst) — die physische Spaltenreihenfolge der Quelle.
            ordinal = (row["ordinal_position"] as? Number)?.toInt(),
        )
    }

    val constraints = mutableListOf<ConstraintDefinition>()
    constraints += SchemaReaderUtils.buildForeignKeyConstraints(foreignKeys)
    constraints += SchemaReaderUtils.buildMultiColumnUniqueFromConstraints(uniqueConstraints)
    constraints += SchemaReaderUtils.buildCheckConstraints(checkConstraints)

    val indices = mapPostgresIndices(indexRows)

    return TableDefinition(
        columns = columns,
        primaryKey = primaryKeyColumns,
        indices = indices,
        constraints = constraints,
        partitioning = readPostgresPartitioning(session, schema, tableName),
    )
}

private fun mapPostgresIndices(indexRows: List<dev.dmigrate.driver.metadata.IndexProjection>): List<IndexDefinition> =
    indexRows.map { index ->
        IndexDefinition(
            name = index.name,
            columns = index.indexColumns,
            type = when (index.type) {
                "btree" -> IndexType.BTREE
                "hash" -> IndexType.HASH
                "equality" -> IndexType.EQUALITY
                "gin" -> IndexType.GIN
                "gist" -> IndexType.GIST
                "brin" -> IndexType.BRIN
                // VA3: SP-GiST methoden-genau erfassen (vorher → BTREE-Verlust).
                "spgist" -> IndexType.SPGIST
                else -> IndexType.BTREE
            },
            unique = index.isUnique,
            where = index.where,
            includeColumns = index.includeColumns,
        )
    }

private fun readPostgresPartitioning(
    session: JdbcOperations,
    schema: String,
    tableName: String,
): PartitionConfig? {
    val info = PostgresPartitionMetadataQueries.getPartitionInfo(session, schema, tableName)
        ?: return null
    val strategy = when (info["partstrat"] as? String) {
        "r" -> PartitionType.RANGE
        "l" -> PartitionType.LIST
        "h" -> PartitionType.HASH
        else -> return null
    }
    val keyColumns = info["key_columns"]
    val key = when (keyColumns) {
        is java.sql.Array -> (keyColumns.array as Array<*>).map { it.toString() }
        is String -> keyColumns.removeSurrounding("{", "}").split(",")
        else -> emptyList()
    }
    // AP1 (ADR 0019): Kind-Partitionen + Grenzen erfassen; die rohe
    // `FOR VALUES`-Klausel ins strukturierte Modell parsen/normalisieren.
    // AP2a: je Kind die kind-lokalen Indizes mitführen (parent-propagierte raus).
    val partitions = PostgresPartitionMetadataQueries.listPartitionChildren(session, schema, tableName)
        .mapNotNull { row ->
            val name = row["partition_name"] as? String ?: return@mapNotNull null
            val boundExpr = row["bound_expr"] as? String ?: return@mapNotNull null
            PostgresPartitionBoundParser.parse(name, boundExpr, strategy)
                .copy(indices = readPartitionLocalIndices(session, schema, name))
        }
    return PartitionConfig(type = strategy, key = key, partitions = partitions)
}

/**
 * AP2a (ADR 0019): die **kind-lokalen** Indizes einer Partition. [listIndices]
 * schließt PK-/Unique-Constraint-Backings bereits aus; davon ziehen wir die
 * **parent-propagierten** ab (Index-Vererbung via `pg_inherits`), sodass nur
 * Indizes bleiben, die direkt auf dem Kind definiert wurden. Nach Name sortiert
 * für ein deterministisches Encoding (Comparator/Fingerprint vergleichen Mengen).
 */
private fun readPartitionLocalIndices(
    session: JdbcOperations,
    schema: String,
    partitionName: String,
): List<IndexDefinition> {
    val inherited = PostgresPartitionMetadataQueries.listInheritedIndexNames(session, schema, partitionName).toSet()
    val local = PostgresMetadataQueries.listIndices(session, schema, partitionName)
        .filter { it.name !in inherited }
    return mapPostgresIndices(local).sortedBy { it.name ?: "" }
}

/**
 * `R405` — die Tabelle traegt eine PostGIS-Spalte, aber die Registriersichten
 * sind nicht erreichbar.
 *
 * Der haeufige Grund: PostGIS liegt in einem eigenen Schema, das nicht im
 * `search_path` steht. Dann loesen `geometry_columns` und `geography_columns`
 * nicht auf, und jede Spalte kommt als `geometry` **ohne Subtyp und ohne
 * SRID** zurueck. `R401` steht daneben (je `geometry`-Spalte, `INFO`), nennt
 * aber weder Ursache noch Ausweg; ohne diese Note sah eine unerreichbare
 * Sicht aus wie eine Geometrie, die einfach keinen SRID deklariert.
 *
 * Severity `WARNING`: ein SRID geht verloren, und die Folge zeigt sich erst
 * am Ziel (SQL Server waehlt ohne geodaetischen SRID planares `geometry`, und
 * ein raeumlicher Index entfaellt dort mit `E057`).
 *
 * **Eine `geography`-Spalte zaehlt mit.** Ihr Subtyp und ihr SRID stehen in
 * `geography_columns`, also in derselben Extension und hinter derselben
 * Huerde; ohne die Sicht kommt sie genauso ohne beides zurueck.
 *
 * Gezaehlt wird dabei nach Name **und** Schema, wie beim Lesen des Typs
 * selbst: ein Anwendertyp namens `geography` verliert nichts, wenn die
 * Registriersichten fehlen.
 *
 * Eine Tabelle ohne PostGIS-Spalte meldet nichts — dort geht nichts
 * verloren; ohne PostGIS hat eine Datenbank ohnehin keine.
 */
internal fun notePostgisOutOfReach(
    tableName: String,
    columnRows: List<Map<String, Any?>>,
    scan: PostgresTableMetadataQueries.PostgisColumnsScan,
    postgisSchema: String?,
    notes: MutableList<SchemaReadNote>,
) {
    if (scan.reachable) return
    val postgisColumns = columnRows
        .filter {
            PostgresPostgisType.isOwnedByPostgis(
                it["udt_name"] as? String,
                it["udt_schema"] as? String,
                postgisSchema,
            )
        }
        .mapNotNull { it["column_name"] as? String }
    if (postgisColumns.isEmpty()) return
    notes += SchemaReadNote(
        severity = SchemaReadSeverity.WARNING,
        code = "R405",
        objectName = tableName,
        message = "The geometry_columns view is not reachable, so the PostGIS columns of '$tableName' " +
            "(${postgisColumns.joinToString(", ")}) are read as plain geometry — without subtype and " +
            "without SRID.",
        hint = "Add the schema that holds the PostGIS extension to the search_path of the connection " +
            "or of the database (ALTER DATABASE … SET search_path = public, postgis), or declare the " +
            "subtype and SRID on the columns in the schema file.",
    )
}

internal fun readPostgresSequences(
    session: JdbcOperations,
    schema: String,
): Map<String, SequenceDefinition> {
    val rows = PostgresMetadataQueries.listSequences(session, schema)
    val result = LinkedHashMap<String, SequenceDefinition>()
    for (row in rows) {
        val name = row["sequence_name"] as String
        result[name] = SequenceDefinition(
            start = toLongOrNull(row["start_value"]) ?: 1,
            increment = toLongOrNull(row["increment"]) ?: 1,
            minValue = toLongOrNull(row["minimum_value"]),
            maxValue = toLongOrNull(row["maximum_value"]),
            cycle = (row["cycle_option"] as? String) == "YES",
            cache = toLongOrNull(row["cache_size"])?.toInt(),
        )
    }
    return result
}

private fun toLongOrNull(value: Any?): Long? = when (value) {
    is Number -> value.toLong()
    is String -> value.toLongOrNull()
    else -> null
}

internal fun readPostgresCustomTypes(
    session: JdbcOperations,
    schema: String,
    notes: MutableList<SchemaReadNote>,
): Map<String, CustomTypeDefinition> {
    val result = LinkedHashMap<String, CustomTypeDefinition>()

    for ((name, values) in PostgresMetadataQueries.listEnumTypes(session, schema)) {
        result[name] = CustomTypeDefinition(kind = CustomTypeKind.ENUM, values = values)
    }

    val domainRows = PostgresMetadataQueries.listDomainTypes(session, schema)
    for ((name, rows) in domainRows.groupBy { it["typname"] as String }) {
        // Je Constraint eine Zeile; Basistyp, Default, NOT NULL und Kollation wiederholen sich.
        val row = rows.first()
        val base = domainBaseType(row)
        result[name] = CustomTypeDefinition(
            kind = CustomTypeKind.DOMAIN,
            baseType = base.baseType,
            // Genauigkeit und Skala nennt `format_type` nur fuer `numeric(p,s)`; eine Datei schreibt sie
            // nur fuer `decimal` (Issue #52).
            precision = base.precision,
            scale = base.scale,
            check = domainCheckOf(name, rows, notes),
            default = readDomainDefault(row["domain_default"] as? String),
            notNull = row["not_null"] as? Boolean ?: false,
            collation = (row["collation_name"] as? String)?.takeIf { it.isNotEmpty() },
        )
    }

    val compositeRows = PostgresMetadataQueries.listCompositeTypes(session, schema)
    for ((typeName, fieldRows) in compositeRows.groupBy { it["typname"] as String }) {
        val fields = LinkedHashMap<String, ColumnDefinition>()
        // attnum trägt Drop-Lücken — daher 1-basierter Laufindex über die nach attnum
        // sortierten Felder als dichte physische Feldposition.
        for ((fieldIndex, fieldRow) in fieldRows.sortedBy { (it["attnum"] as Number).toInt() }.withIndex()) {
            val fieldName = fieldRow["attname"] as String
            val columnType = fieldRow["column_type"] as? String ?: "text"
            val field = PostgresTypeMapping.compositeField(columnType, "$typeName.$fieldName")
            field.note?.let { notes += it }
            fields[fieldName] = ColumnDefinition(
                type = field.type,
                ordinal = fieldIndex + 1,
            )
        }
        result[typeName] = CustomTypeDefinition(
            kind = CustomTypeKind.COMPOSITE,
            fields = fields,
        )
    }

    return result
}

/**
 * Der Basistyp einer Domain. Ein Typ aus `pg_catalog` kommt aus `format_type` mit Länge und Array
 * ([PostgresDomainBaseType]); eine Domain über einem Typ außerhalb (andere Domain, Erweiterungstyp)
 * behält den unqualifizierten Typnamen, denn `format_type` qualifiziert ihn je nach `search_path`.
 */
private fun domainBaseType(row: Map<String, Any?>): PostgresDomainBaseType.Mapped {
    val formatted = row["base_type_sql"] as? String
    if (formatted != null && row["base_schema"] == "pg_catalog") return PostgresDomainBaseType.map(formatted)
    return PostgresDomainBaseType.Mapped(PostgresTypeMapping.mapParamType(row["base_type"] as? String ?: "text"))
}

/**
 * Der CHECK einer Domain aus ihren Zeilen (je Constraint eine): jedes Prädikat einzeln auf die Autorenform
 * gebracht, danach verbunden ([PostgresDomainCheckForm.conjunction]). Ein `NOT VALID`-Constraint behält sein
 * Prädikat (er prüft Neues weiter); `R407` meldet ihn.
 */
private fun domainCheckOf(
    typeName: String,
    rows: List<Map<String, Any?>>,
    notes: MutableList<SchemaReadNote>,
): String? {
    val predicates = mutableListOf<String>()
    for (row in rows) {
        val raw = row["check_clause"] as? String ?: continue
        if (PostgresDomainCheckForm.isNotValid(raw)) {
            val constraint = row["conname"] as? String ?: "?"
            notes += SchemaReadNote(
                severity = SchemaReadSeverity.WARNING,
                code = "R407",
                objectName = typeName,
                message = "CHECK constraint '$constraint' of domain '$typeName' is NOT VALID; " +
                    "it is read as a regular CHECK.",
                hint = "A NOT VALID constraint still checks new and changed values but not existing rows; " +
                    "the schema file cannot express that difference.",
            )
        }
        normalizeDomainCheck(raw)?.let { predicates += it }
    }
    return PostgresDomainCheckForm.conjunction(predicates)
}

/**
 * Der Katalogtext `domain_default` (`5`, `'x'::text`, `nextval('s'::regclass)`) wie der Default einer
 * Spalte: Literal, bekannte Funktion oder die benannte Sequenz (Issue #59).
 */
internal fun readDomainDefault(raw: String?): DefaultValue? =
    if (PostgresTypeMapping.isSerialDefault(raw)) {
        PostgresTypeMapping.sequenceNameFromNextval(raw)?.let { DefaultValue.SequenceNextVal(it) }
    } else {
        PostgresTypeMapping.parseDefault(raw)
    }

/**
 * `pg_get_constraintdef` liefert den vollständigen Domain-Check inkl. Hülle, z. B.
 * `CHECK ((VALUE > 0))`. Das Modell soll nur das Prädikat halten, damit die
 * Generate-Seite genau einmal `CHECK (...)` wrappt (sonst entsteht
 * `CHECK (CHECK (...))`). Entfernt das führende `CHECK`-Token und bringt das Prädikat
 * auf die Autorenform ([PostgresDomainCheckForm]): überflüssige äußere Klammern und
 * der Cast an Literalen entfallen.
 */
internal fun normalizeDomainCheck(raw: String?): String? {
    if (raw == null) return null
    var s = PostgresDomainCheckForm.withoutNotValid(raw).trim()
    if (s.regionMatches(0, "CHECK", 0, 5, ignoreCase = true)) {
        s = PostgresDomainCheckForm.predicate(s.substring(5).trim())
    }
    return s.ifEmpty { null }
}

/**
 * Der Typ einer Domain-Spalte: `Enum(refType = <Domain>)`, wenn die Spalte eine Domain des gelesenen Schemas
 * traegt, die in [domainBases] steht, **und** der Typ der Spalte ([mapped], aus `information_schema`) derselbe ist wie
 * der Basistyp der Domain; sonst `null` (die Spalte bleibt, was sie ohne Domain-Erkennung ist).
 *
 * Die zweite Bedingung haelt Abdruck und Vergleich genau: die Domain-Spalte faltet im Abdruck auf den Basistyp der
 * Domain, und das muss dieselbe Form sein, die die Spalte vorher hatte (`real`: die Spalte war `Float(SINGLE)`, die
 * Domain schreibt `float`, also ein anderer Typ -- die Spalte bleibt beim Basistyp). `domain_name` gilt vor
 * `udt_name`. Eine Domain aus einem anderen Schema oder einer Erweiterung fuehrt der Reader nicht; ein Verweis ins
 * Leere waere ein ungueltiges Schema. Fehlt `domain_name` in der Zeile, ist die Spalte keine Domain-Spalte.
 */
internal fun domainColumnType(
    row: Map<String, Any?>,
    schema: String,
    domainBases: Map<String, NeutralType>,
    mapped: NeutralType,
): NeutralType.Enum? {
    val name = row["domain_name"] as? String ?: return null
    if (row["domain_schema"] != schema) return null
    val base = domainBases[name] ?: return null
    val same = PostgresNeutralTypeCanonicalizer.canonicalize(base) == PostgresNeutralTypeCanonicalizer.canonicalize(mapped)
    return NeutralType.Enum(refType = name).takeIf { same }
}
