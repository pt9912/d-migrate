package dev.dmigrate.driver.postgresql

import dev.dmigrate.core.model.*
import dev.dmigrate.driver.*
import dev.dmigrate.driver.renderKey
import dev.dmigrate.driver.SqlIdentifiers
import dev.dmigrate.driver.metadata.NamedUniqueConstraints

class PostgresDdlGenerator : AbstractDdlGenerator(PostgresTypeMapper()), DeferredForeignKeyDdlSupport {

    override val dialect = DatabaseDialect.POSTGRESQL

    override val supportsDeferredForeignKeys: Boolean = true

    private val routineHelper = PostgresRoutineDdlHelper(
        quoteIdentifier = ::quoteIdentifier,
        quoteQualified = ::quoteQualified,
    )
    private val typeSequenceSupport = PostgresTypeSequenceDdlSupport(
        quoteIdentifier = ::quoteIdentifier,
        quoteQualified = ::quoteQualified,
        typeMapper = typeMapper,
    )
    /**
     * Die Zielversion des laufenden `generate`-Aufrufs — bei einem Dateiziel
     * `null`, dann gilt die aktuellste gemessene. Je Lauf gesetzt, wie der
     * Indexnamen-Zaehler daneben auch.
     */
    private var currentServerVersion: PostgresServerVersion? = null

    /**
     * `ddl.postgresql.default_schema` des laufenden `generate`-Aufrufs —
     * `null`, wenn nicht gesetzt (unqualifiziertes Rendern, heutiges
     * Verhalten). Siehe [quoteQualified].
     */
    private var currentDefaultSchema: String? = null

    private val columnConstraintHelper = PostgresColumnConstraintHelper(
        quoteIdentifier = ::quoteIdentifier,
        quoteQualified = ::quoteQualified,
        typeMapper = typeMapper,
        columnSql = ::columnSql,
        referentialActionSql = ::referentialActionSql,
        serverVersion = { currentServerVersion },
    )

    // N8: index names are schema-global in PostgreSQL; the allocator
    // disambiguates cross-table collisions and is reset per generate() run.
    private val indexNameAllocator = PostgresIndexNameAllocator()

    override fun generate(
        schema: SchemaDefinition,
        options: DdlGenerationOptions,
    ): DdlResult {
        indexNameAllocator.reset()
        currentServerVersion = options.postgresContext?.serverVersion
        currentDefaultSchema = options.postgresContext?.defaultSchema
        return super.generate(schema, options)
    }

    // ── Quoting ──────────────────────────────────

    override fun quoteIdentifier(name: String): String = SqlIdentifiers.quoteIdentifier(name, dialect)

    /**
     * postgresql-default-schema-context.md: dasselbe wie [quoteIdentifier],
     * aber fuer schema-gebundene Objekte (Tabellen, Views, Funktionen,
     * Prozeduren, Aggregate, Sequenzen, Custom Types) und Referenzen darauf
     * (FK-Ziele, ENUM-`refType`-Spaltentypen, Trigger-Zieltabellen). Ohne
     * `ddl.postgresql.default_schema` identisch zu [quoteIdentifier]
     * (unqualifiziert, heutiges Verhalten). Spalten-, Index- und
     * Constraint-Namen bleiben immer bei [quoteIdentifier] — PostgreSQL
     * qualifiziert die nie eigenstaendig mit einem Schema.
     */
    private fun quoteQualified(name: String): String {
        val schema = currentDefaultSchema
        return if (schema.isNullOrBlank()) {
            quoteIdentifier(name)
        } else {
            SqlIdentifiers.quoteQualifiedIdentifier("$schema.$name", dialect)
        }
    }

    // ── Custom types (ENUM, COMPOSITE, DOMAIN) ──

    override fun generateCustomTypes(types: Map<String, CustomTypeDefinition>, skipped: MutableList<SkippedObject>): List<DdlStatement> =
        typeSequenceSupport.generateCustomTypes(types)

    // ── Sequences ────────────────────────────────

    override fun generateSequences(
        schema: SchemaDefinition,
        skipped: MutableList<SkippedObject>
    ): List<DdlStatement> = typeSequenceSupport.generateSequences(sequencesForGeneration(schema))

    private fun sequencesForGeneration(schema: SchemaDefinition): Map<String, SequenceDefinition> {
        val ownedSequenceKeys = schema.tables.values
            .asSequence()
            .flatMap { it.columns.values.asSequence() }
            .mapNotNull { (it.generation as? ColumnGeneration.Identity)?.sequenceName }
            .flatMap { sequenceName ->
                sequence {
                    yield(sequenceName)
                    yield(sequenceName.substringAfterLast("."))
                }
            }
            .toSet()
        if (ownedSequenceKeys.isEmpty()) return schema.sequences
        return schema.sequences.filterKeys { it !in ownedSequenceKeys }
    }

    override fun canGenerateSpatial(profile: SpatialProfile): Boolean =
        profile == SpatialProfile.POSTGIS

    // ── Tables ───────────────────────────────────

    /**
     * Die Spaltenzeilen einer Tabelle, in physischer Ordinalreihenfolge (siehe
     * `inOrdinalOrder`) — samt der beiden Meldungen, die nur hier entstehen
     * koennen: die Degradierung einer virtuellen berechneten Spalte auf einem
     * aelteren Server, und die Absage fuer einen Ausdruck, den PostgreSQL gar
     * nicht parsen kann.
     */
    private fun columnLines(
        name: String,
        table: TableDefinition,
        schema: SchemaDefinition,
        notes: MutableList<TransformationNote>,
        skipped: MutableList<SkippedObject>,
    ): List<String> = table.columns.inOrdinalOrder().map { (colName, col) ->
        PostgresComputedStorage.degradedNote(name, colName, col, currentServerVersion)?.let { notes += it }
        PostgresComputedStorage.refusalNote(colName, col)?.let { note ->
            notes += note
            skipped += SkippedObject("computed_expression", colName, note.message, code = note.code)
        }
        generateColumnSql(colName, col, schema, name)
    }

    override fun generateTable(
        name: String,
        table: TableDefinition,
        schema: SchemaDefinition,
        deferredFks: Set<Pair<String, String>>,
        deferredConstraints: Set<Pair<String, String>>,
        options: DdlGenerationOptions,
        skipped: MutableList<SkippedObject>,
    ): List<DdlStatement> {
        val statements = mutableListOf<DdlStatement>()
        val notes = mutableListOf<TransformationNote>()
        val columnLines = mutableListOf<String>()

        // PostGIS dependency info-note
        if (options.spatialProfile == SpatialProfile.POSTGIS && hasGeometryColumns(table)) {
            notes += TransformationNote(
                type = NoteType.INFO, code = "I001", objectName = name,
                message = "Table '$name' uses PostGIS geometry types. Ensure PostGIS extension is installed on the target database.",
            )
        }

        columnLines += columnLines(name, table, schema, notes, skipped)

        // Inline foreign key constraints (non-circular, from column references)
        for ((colName, col) in table.columns.inOrdinalOrder()) {
            val ref = col.references ?: continue
            if (options.deferForeignKeys) continue
            if ((name to colName) in deferredFks) continue
            val fkName = "fk_${name}_${colName}"
            columnLines += buildForeignKeyClause(fkName, listOf(colName), ref.table, listOf(ref.column), ref.onDelete, ref.onUpdate)
        }

        // Ein benannter einspaltiger UNIQUE steht als Tabellen-Constraint, nicht
        // inline: nur so bleibt der Name erhalten (MySQL kennt die inline
        // benannte Form gar nicht, gemessen).
        columnLines += NamedUniqueConstraints.clauses(table, ::quoteIdentifier)

        // Explicit constraints
        for (constraint in table.constraints) {
            if (options.deferForeignKeys && constraint.type == ConstraintType.FOREIGN_KEY) continue
            if ((name to constraint.name) in deferredConstraints) continue
            generateConstraintClause(constraint, notes, skipped)?.let { columnLines += it }
        }

        // Primary key
        if (table.primaryKey.isNotEmpty()) {
            val pkCols = table.primaryKey.joinToString(", ") { quoteIdentifier(it) }
            columnLines += "PRIMARY KEY ($pkCols)"
        }

        // N2: PostgreSQL has no default partition — a `PARTITION BY` parent
        // without child partitions accepts no rows ("no partition of relation
        // found for row"). Emit partitioning only when child partitions exist;
        // otherwise fall back to a plain table and flag it (like MySQL's E055).
        val partitioning = table.partitioning
        val emitPartitioning = PostgresPartitionClauses.isRenderable(partitioning)
        if (partitioning != null && !emitPartitioning) {
            notes += TransformationNote(
                type = NoteType.ACTION_REQUIRED,
                code = "E055",
                objectName = name,
                message = "${partitioning.type.name} partitioning of table '$name' has no child partitions; " +
                    "PostgreSQL would reject every insert. Created as a plain (non-partitioned) table.",
                hint = "Define the partition boundaries (PARTITION OF …) or remove the partitioning configuration.",
            )
        }

        // Build CREATE TABLE
        val tableSql = buildString {
            append("CREATE TABLE ${quoteQualified(name)} (\n")
            append(columnLines.joinToString(",\n") { "    $it" })
            append("\n)")
            if (emitPartitioning) {
                append(PostgresPartitionClauses.partitionByClause(partitioning!!, ::quoteIdentifier))
            }
            append(";")
        }
        statements += DdlStatement(tableSql, notes)

        // Sub-partitions
        if (emitPartitioning) {
            statements += PostgresPartitionClauses
                .childStatements(name, partitioning!!, ::quoteQualified)
                .map { DdlStatement(it) }
        }

        return statements
    }

    private fun generateColumnSql(
        colName: String,
        col: ColumnDefinition,
        schema: SchemaDefinition,
        tableName: String,
    ): String = columnConstraintHelper.generateColumnSql(colName, col, schema, tableName)

    private fun buildForeignKeyClause(
        constraintName: String,
        fromColumns: List<String>,
        toTable: String,
        toColumns: List<String>,
        onDelete: ReferentialAction?,
        onUpdate: ReferentialAction?
    ): String = columnConstraintHelper.buildForeignKeyClause(constraintName, fromColumns, toTable, toColumns, onDelete, onUpdate)

    private fun generateConstraintClause(
        constraint: ConstraintDefinition,
        notes: MutableList<TransformationNote>,
        skipped: MutableList<SkippedObject>? = null,
    ): String? = columnConstraintHelper.generateConstraintClause(constraint, notes, skipped)

    // ── Indices ──────────────────────────────────

    override fun generateIndices(
        tableName: String,
        table: TableDefinition,
        options: DdlGenerationOptions,
        skipped: MutableList<SkippedObject>,
    ): List<DdlStatement> {
        // AP2a: kind-lokale Indizes je Partition — auf der Partitionstabelle
        // erzeugt (Partitionen erben die Spalten des Parents). Im selben
        // Index-Phasenlauf wie die Top-Level-Indizes, damit die Tabellen schon stehen.
        val indexedRelations = listOf(tableName to table.indices) +
            table.partitioning?.partitions.orEmpty().map { it.name to it.indices }
        return indexedRelations.flatMap { (relation, indexes) ->
            val names = indexNameAllocator.namesFor(relation, indexes)
            indexes.mapIndexed { position, index ->
                val name = names[position]
                if (index.type != IndexType.EQUALITY) return@mapIndexed generateIndex(relation, index, name, table.columns)
                val refusal = PostgresEqualityIndex.refusal(index, table, currentServerVersion)
                if (refusal != null) {
                    val note = TransformationNote(NoteType.ACTION_REQUIRED, "E057", "$relation.$name", refusal)
                    skipped += SkippedObject.from(note, "index")
                    return@mapIndexed DdlStatement("", notes = listOf(note))
                }
                DdlStatement(PostgresEqualityIndex.createSql(quoteQualified(relation), quoteIdentifier(name), index, ::quoteIdentifier))
            }
        }
    }

    private fun generateIndex(
        tableName: String,
        index: IndexDefinition,
        indexName: String,
        columns: Map<String, ColumnDefinition>,
    ): DdlStatement {
        // P2 (ADR 0025): the neutral FULLTEXT index over the source text columns is the
        // cross-dialect abstraction of PostgreSQL's tsvector machinery. On PostgreSQL it
        // expands back to a GiST index over the (parameterless) tsvector column — the
        // tsvector column itself and its populating trigger come from the column/trigger
        // model, so only the GiST index is re-derived here. This keeps the PG→PG
        // round-trip at 0 diffs (the reverse reader replaced this very GiST index with a
        // FULLTEXT one in PostgresFullTextIndexSynthesis).
        if (index.type == IndexType.FULLTEXT) {
            return expandFullTextIndex(tableName, index, indexName, columns)
        }
        PostgresIndexOpClass.missingOpClassColumn(index) { columns[it]?.type }?.let { offending ->
            return DdlStatement(
                "",
                listOf(
                    TransformationNote(
                        type = NoteType.WARNING,
                        code = "W123",
                        objectName = indexName,
                        message = "${index.type.name} index '$indexName' on column '$offending' was skipped: " +
                            "the column type has no default ${index.type.name} operator class in PostgreSQL " +
                            "(e.g. a tsvector column degraded to text on reverse).",
                        hint = "Restore the original column type, or add the required operator class " +
                            "(e.g. via the pg_trgm extension) and create the index manually.",
                    )
                )
            )
        }
        RawSqlExpressionPortability.indexRefusal(index, indexName, DatabaseDialect.POSTGRESQL)?.let { return it }
        val cols = index.columns.joinToString(", ") { renderIndexColumn(it) }
        val sql = buildString {
            append("CREATE ")
            if (index.unique) append("UNIQUE ")
            append("INDEX ${quoteIdentifier(indexName)} ON ${quoteQualified(tableName)}")
            append(pgUsingClause(index.type))
            append(" ($cols)")
            // PostgreSQL traegt INCLUDE seit 11 nativ; die Steuerung der Ablage kennt
            // es nicht -- `CLUSTER` ist dort eine einmalige Reorganisation, keine
            // Eigenschaft des Index, und faellt deshalb mit einer Meldung weg.
            append(PostgresIndexClauses.include(index, ::quoteIdentifier))
            if (index.where != null) append(" WHERE ${index.where}")
            append(";")
        }
        val notes = IndexPrefixDropNote.forDialect(index, indexName, "PostgreSQL", "left(col, n)").toMutableList()
        notes += BitmapIndexFallbackNote.forDialect(index, indexName, tableName, "PostgreSQL")
        if (index.clustered) {
            notes += CoveringIndexDropNote.forDialect(
                index.copy(includeColumns = emptyList()), indexName, "PostgreSQL",
            )
        }
        if (index.name != null && index.name != indexName) {
            notes += TransformationNote(
                type = NoteType.WARNING,
                code = "W127",
                objectName = indexName,
                message = "Index '${index.name}' on table '$tableName' was renamed to '$indexName' to keep " +
                    "index names unique within the PostgreSQL schema (MySQL allows the same index name on " +
                    "several tables; PostgreSQL index names are schema-global).",
                hint = "Rename the source index if a specific PostgreSQL name is required.",
            )
        }
        return DdlStatement(sql, notes)
    }

    /**
     * P2 (ADR 0025): expand a neutral [IndexType.FULLTEXT] index into PostgreSQL's
     * native form — a GiST index over the `tsvector` ([NeutralType.FullText]) column the
     * index is built on. The FULLTEXT index lists the *human* source text columns
     * (MySQL/SQLite index those directly); PostgreSQL indexes the precomputed vector
     * column instead. The vector column is read from [IndexDefinition.fullTextVectorColumn]
     * (set on PG reverse — unambiguous even with several tsvector columns per table); for
     * a hand-authored index without it we fall back to the table's sole tsvector column.
     * We delegate to the regular index path, which keeps the `tsvector_ops`
     * default-operator-class handling (so no W123). When no tsvector column can be
     * determined, the full expansion (synthesising the tsvector column + populating
     * trigger) is out of scope — W133 records the manual step.
     */
    private fun expandFullTextIndex(
        tableName: String,
        index: IndexDefinition,
        indexName: String,
        columns: Map<String, ColumnDefinition>,
    ): DdlStatement {
        val tsvectorColumn = index.fullTextVectorColumn?.takeIf { columns[it]?.type is NeutralType.FullText }
            ?: columns.entries.singleOrNull { it.value.type is NeutralType.FullText }?.key
            ?: return DdlStatement(
                "",
                listOf(
                    TransformationNote(
                        type = NoteType.WARNING,
                        code = "W133",
                        objectName = indexName,
                        message = "FULLTEXT index '$indexName' on table '$tableName' could not be " +
                            "expanded for PostgreSQL: no backing tsvector column is recorded and the " +
                            "table has no single unambiguous tsvector column.",
                        hint = "Set the backing tsvector column on the index (PG reverse does this), " +
                            "or target MySQL/SQLite where FULLTEXT maps to a native fulltext index.",
                    ),
                ),
            )
        return generateIndex(
            tableName,
            index.copy(
                // ADR 0025: restore the recorded access method, clamped to GIN/GiST.
                type = pgFullTextAccessMethod(index.fullTextAccessMethod),
                columns = listOf(IndexColumn(tsvectorColumn)),
                textSearchConfig = null,
                fullTextVectorColumn = null,
                fullTextAccessMethod = null,
            ),
            indexName,
            columns,
        )
    }

    private fun renderIndexColumn(column: IndexColumn): String =
        buildString {
            val direction = column.direction
            append(column.renderKey(::quoteIdentifier))
            if (direction != null) append(" ${direction.name}")
        }


    // ── Circular FK references ───────────────────

    override fun handleCircularReferences(
        edges: List<CircularFkEdge>,
        skipped: MutableList<SkippedObject>
    ): List<DdlStatement> {
        return edges.map { edge ->
            val sql = buildString {
                append("ALTER TABLE ${quoteQualified(edge.fromTable)} ADD ")
                append(buildForeignKeyClause(
                    edge.constraintName,
                    edge.fromColumns,
                    edge.toTable,
                    edge.toColumns,
                    edge.onDelete,
                    edge.onUpdate,
                ))
                append(";")
            }
            DdlStatement(sql)
        }
    }

    override fun generateDeferredForeignKeys(
        foreignKeys: List<DeferredForeignKey>,
        skipped: MutableList<SkippedObject>,
    ): List<DdlStatement> =
        foreignKeys.map { fk ->
            val sql = buildString {
                append("ALTER TABLE ${quoteQualified(fk.fromTable)} ADD ")
                append(buildForeignKeyClause(
                    fk.constraintName,
                    fk.fromColumns,
                    fk.toTable,
                    fk.toColumns,
                    fk.onDelete,
                    fk.onUpdate,
                ))
                append(";")
            }
            DdlStatement(sql)
        }

    // ── Views ────────────────────────────────────

    override fun generateViews(
        views: Map<String, ViewDefinition>,
        skipped: MutableList<SkippedObject>,
        schema: SchemaDefinition,
    ): List<DdlStatement> {
        return routineHelper.generateViews(views, skipped)
    }

    // ── Functions ────────────────────────────────

    override fun generateFunctions(
        functions: Map<String, FunctionDefinition>,
        skipped: MutableList<SkippedObject>
    ): List<DdlStatement> {
        return routineHelper.generateFunctions(functions, skipped)
    }

    // ── Aggregates (N7) ──────────────────────────

    override fun generateAggregates(
        aggregates: Map<String, AggregateDefinition>,
        skipped: MutableList<SkippedObject>
    ): List<DdlStatement> {
        return routineHelper.generateAggregates(aggregates, skipped)
    }

    // ── Procedures ───────────────────────────────

    override fun generateProcedures(
        procedures: Map<String, ProcedureDefinition>,
        skipped: MutableList<SkippedObject>
    ): List<DdlStatement> {
        return routineHelper.generateProcedures(procedures, skipped)
    }

    // ── Triggers ─────────────────────────────────

    override fun generateTriggers(
        triggers: Map<String, TriggerDefinition>,
        tables: Map<String, TableDefinition>,
        skipped: MutableList<SkippedObject>
    ): List<DdlStatement> {
        return routineHelper.generateTriggers(triggers, skipped)
    }

    override fun resolveSequenceDefault(
        tableName: String,
        colName: String,
        col: dev.dmigrate.core.model.ColumnDefinition,
        seqDefault: dev.dmigrate.core.model.DefaultValue.SequenceNextVal,
    ): String {
        // Dieselbe Qualifizierung wie beim CREATE SEQUENCE selbst (siehe
        // PostgresTypeSequenceDdlSupport) -- sonst zeigt `nextval(...)` ueber
        // den Suchpfad auf eine andere/nicht existente Sequenz als die, die
        // gerade angelegt wurde.
        val qualifiedName = currentDefaultSchema?.let { "$it.${seqDefault.sequenceName}" } ?: seqDefault.sequenceName
        return "DEFAULT nextval(${SqlIdentifiers.quoteStringLiteral(qualifiedName, DatabaseDialect.POSTGRESQL)})"
    }
}
