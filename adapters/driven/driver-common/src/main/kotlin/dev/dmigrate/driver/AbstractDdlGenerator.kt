package dev.dmigrate.driver

import dev.dmigrate.core.model.*
import dev.dmigrate.core.version.VersionInfo
import java.time.Instant
import dev.dmigrate.driver.metadata.NamedUniqueConstraints

abstract class AbstractDdlGenerator(
    protected val typeMapper: TypeMapper
) : DdlGenerator {

    override fun generate(rawSchema: SchemaDefinition, options: DdlGenerationOptions): DdlResult {
        // Fremder Rohtext in einem Feld, das die Spec als uebersetzten Namen
        // fuehrt, wird hier herausgenommen — vor jedem Renderer und einmal fuer
        // alle fuenf Dialekte (siehe ForeignFunctionDefaultFilter).
        val filtered = ForeignFunctionDefaultFilter.apply(rawSchema, dialect)
        val equalityNotes = mutableListOf<TransformationNote>()
        val schema = EqualityIndexPortability.filterForGeneration(filtered.schema, dialect, equalityNotes)
        val statements = mutableListOf<DdlStatement>()
        val skipped = mutableListOf<SkippedObject>()
        skipped += filtered.skipped
        skipped += equalityNotes.map { SkippedObject.from(it, "index") }
        tagNewSkips(skipped, 0, DdlPhase.PRE_DATA)
        val blockedTables = mutableSetOf<String>()

        // ─── PRE_DATA (default phase) ────────────────────────────
        if (options.includeComments) statements += generateHeader(schema, options)
        statements += generateCustomTypes(schema.customTypes, skipped)

        var preSkipCount = skipped.size
        statements += generateSequences(schema, skipped)
        tagNewSkips(skipped, preSkipCount, DdlPhase.PRE_DATA)

        val (sorted, circularEdges) = topologicalSort(schema.tables)
        val deferredFks = circularEdges
            .filter { it.source == DeferredForeignKeySource.COLUMN }
            .map { it.fromTable to it.fromColumn }
            .toSet()
        val deferredConstraints = circularEdges
            .filter { it.source == DeferredForeignKeySource.CONSTRAINT }
            .map { it.fromTable to it.constraintName }
            .toSet()
        for ((name, table) in sorted) {
            val spatialBlockNote = spatialTableBlockNote(name, table, options)
            if (spatialBlockNote != null) {
                registerBlockedTable(name, spatialBlockNote, blockedTables, skipped)
                statements += DdlStatement("", notes = listOf(spatialBlockNote))
                continue
            }
            val tableStatements = generateTable(name, table, schema, deferredFks, deferredConstraints, options, skipped)
            val blockNote = tableStatements.asSequence()
                .flatMap { it.notes.asSequence() }
                .firstOrNull { it.blocksTable }
            if (blockNote != null) {
                registerBlockedTable(name, blockNote, blockedTables, skipped)
            }
            statements += tableStatements
        }
        for ((name, table) in sorted) {
            if (shouldBlockTable(name, table, options)) continue
            if (name in blockedTables) continue
            statements += generateIndices(name, table, options, skipped)
        }

        preSkipCount = skipped.size
        val deferredSupport = this as? DeferredForeignKeyDdlSupport
        if (options.deferForeignKeys && deferredSupport != null) {
            val generatedTables = sorted
                .filter { (name, _) -> name !in blockedTables }
                .toMap()
            val deferredForeignKeys = DdlGenerationSupport.deferredForeignKeys(generatedTables)
                .filter { fk -> fk.toTable !in schema.tables || fk.toTable in generatedTables }
            statements += deferredSupport
                .generateDeferredForeignKeys(
                    deferredForeignKeys,
                    skipped,
                )
                .withPhase(DdlPhase.POST_DATA)
            tagNewSkips(skipped, preSkipCount, DdlPhase.POST_DATA)
        } else {
            statements += handleCircularReferences(circularEdges, skipped)
            tagNewSkips(skipped, preSkipCount, DdlPhase.PRE_DATA)
        }

        // ─── Views (split into PRE_DATA / POST_DATA) ───────────
        val sortedViews = DdlGenerationSupport.sortViewsByDependencies(schema.views)
        statements += sortedViews.notes.map { DdlStatement("", notes = listOf(it)) }

        val globalNotes = mutableListOf<TransformationNote>()
        globalNotes += filtered.notes
        globalNotes += equalityNotes
        val (preDataViews, postDataViews, viewDiagNotes) = classifyViewsByPhase(
            sortedViews.sorted, schema.functions.keys,
        )
        globalNotes += viewDiagNotes

        preSkipCount = skipped.size
        statements += generateViews(preDataViews, skipped, schema)
        tagNewSkips(skipped, preSkipCount, DdlPhase.PRE_DATA)

        // ─── POST_DATA ───────────────────────────────────────────
        preSkipCount = skipped.size
        // K2: emit functions in call-dependency order (callee before caller)
        // so PostgreSQL's CREATE-time body validation does not hit forward refs.
        val sortedFunctions = DdlGenerationSupport.sortFunctionsByDependencies(schema.functions)
        statements += sortedFunctions.notes.map { DdlStatement("", notes = listOf(it)) }.withPhase(DdlPhase.POST_DATA)
        statements += generateFunctions(sortedFunctions.sorted, skipped).withPhase(DdlPhase.POST_DATA)
        tagNewSkips(skipped, preSkipCount, DdlPhase.POST_DATA)

        preSkipCount = skipped.size
        // N7: user-defined aggregates depend on their transition/final
        // functions, so emit them after the functions block (POST_DATA).
        statements += generateAggregates(schema.aggregates, skipped).withPhase(DdlPhase.POST_DATA)
        tagNewSkips(skipped, preSkipCount, DdlPhase.POST_DATA)

        preSkipCount = skipped.size
        statements += generateProcedures(schema.procedures, skipped).withPhase(DdlPhase.POST_DATA)
        tagNewSkips(skipped, preSkipCount, DdlPhase.POST_DATA)

        // Post-data views are emitted AFTER functions/aggregates/procedures. A view body is
        // validated at CREATE time and commonly references them (e.g. an aggregate
        // like group_concat); emitting the views first made PostgreSQL reject them
        // with "function ... does not exist".
        preSkipCount = skipped.size
        statements += generateViews(postDataViews, skipped, schema).withPhase(DdlPhase.POST_DATA)
        tagNewSkips(skipped, preSkipCount, DdlPhase.POST_DATA)

        preSkipCount = skipped.size
        statements += generateTriggers(schema.triggers, schema.tables, skipped).withPhase(DdlPhase.POST_DATA)
        tagNewSkips(skipped, preSkipCount, DdlPhase.POST_DATA)

        return DdlResult(statements.filter { it.sql.isNotBlank() || it.notes.isNotEmpty() }, skipped, globalNotes)
    }

    override fun generateRollback(schema: SchemaDefinition, options: DdlGenerationOptions): DdlResult {
        val up = generate(schema, options)
        val downStatements = up.statements.reversed().mapNotNull { invertStatement(it, options) }
        return DdlResult(downStatements, emptyList())
    }

    // ── Abstract methods ────────────────────────

    abstract fun quoteIdentifier(name: String): String
    abstract fun generateTable(
        name: String,
        table: TableDefinition,
        schema: SchemaDefinition,
        deferredFks: Set<Pair<String, String>> = emptySet(),
        deferredConstraints: Set<Pair<String, String>> = emptySet(),
        options: DdlGenerationOptions = DdlGenerationOptions(),
        skipped: MutableList<SkippedObject> = mutableListOf(),
    ): List<DdlStatement>
    abstract fun generateCustomTypes(
        types: Map<String, CustomTypeDefinition>,
        skipped: MutableList<SkippedObject> = mutableListOf(),
    ): List<DdlStatement>
    abstract fun generateSequences(schema: SchemaDefinition, skipped: MutableList<SkippedObject>): List<DdlStatement>
    abstract fun generateIndices(
        tableName: String,
        table: TableDefinition,
        options: DdlGenerationOptions = DdlGenerationOptions(),
        skipped: MutableList<SkippedObject> = mutableListOf(),
    ): List<DdlStatement>
    abstract fun handleCircularReferences(edges: List<CircularFkEdge>, skipped: MutableList<SkippedObject>): List<DdlStatement>
    /**
     * @param schema das Schema, aus dem die Sichten stammen. Ein Sichten-Rumpf
     *   ist roher SQL-Text, und wer ihn fuer ein Ziel rendert, muss die
     *   Bezeichner kennen, auf die er verweist — Oracle faltet einen
     *   unquotierten Bezeichner auf GROSSSCHREIBUNG und findet die wortgetreu
     *   angelegte Tabelle sonst nicht. Die uebrigen vier Dialekte brauchen
     *   die Angabe nicht und lassen sie liegen.
     */
    abstract fun generateViews(
        views: Map<String, ViewDefinition>,
        skipped: MutableList<SkippedObject>,
        schema: SchemaDefinition,
    ): List<DdlStatement>
    abstract fun generateFunctions(functions: Map<String, FunctionDefinition>, skipped: MutableList<SkippedObject>): List<DdlStatement>
    abstract fun generateAggregates(aggregates: Map<String, AggregateDefinition>, skipped: MutableList<SkippedObject>): List<DdlStatement>
    abstract fun generateProcedures(procedures: Map<String, ProcedureDefinition>, skipped: MutableList<SkippedObject>): List<DdlStatement>
    abstract fun generateTriggers(
        triggers: Map<String, TriggerDefinition>,
        tables: Map<String, TableDefinition>,
        skipped: MutableList<SkippedObject>,
    ): List<DdlStatement>

    // ── Spatial helpers ──────────────────────────

    protected fun hasGeometryColumns(table: TableDefinition): Boolean =
        table.columns.values.any { it.type is NeutralType.Geometry }

    protected open fun shouldBlockTable(name: String, table: TableDefinition, options: DdlGenerationOptions): Boolean =
        hasGeometryColumns(table) && !canGenerateSpatial(options.spatialProfile)

    protected open fun spatialTableBlockNote(
        name: String,
        table: TableDefinition,
        options: DdlGenerationOptions,
    ): TransformationNote? {
        if (!shouldBlockTable(name, table, options)) return null
        return TransformationNote(
            type = NoteType.ACTION_REQUIRED,
            code = "E052",
            objectName = name,
            message = buildString {
                append("Table '")
                append(name)
                append("' skipped: contains geometry columns incompatible with spatial profile '")
                append(options.spatialProfile.cliName)
                append("'")
            },
            hint = "Use --spatial-profile to enable spatial DDL generation for this dialect",
            blocksTable = true,
        )
    }

    protected open fun canGenerateSpatial(profile: SpatialProfile): Boolean = when (profile) {
        SpatialProfile.POSTGIS, SpatialProfile.NATIVE, SpatialProfile.SPATIALITE -> true
        SpatialProfile.NONE -> false
    }

    // ── Shared logic ────────────────────────────

    protected open fun getVersion(): String = VersionInfo.PRODUCT_VERSION

    protected fun generateHeader(schema: SchemaDefinition, options: DdlGenerationOptions): List<DdlStatement> {
        val header = buildString {
            appendLine("-- Generated by d-migrate ${getVersion()}")
            appendLine("-- Source: neutral schema v${schema.version} \"${schema.name}\"")
            append("-- Target: ${dialect.name.lowercase()}")
            if (!options.deterministic) {
                append(" | Generated: ${options.generatedAt ?: Instant.now()}")
            }
        }
        return listOf(DdlStatement(header))
    }

    protected open fun columnSql(tableName: String, colName: String, col: ColumnDefinition, schema: SchemaDefinition): String {
        val parts = mutableListOf<String>()
        parts += quoteIdentifier(colName)
        parts += typeMapper.toSql(col.type)
        if (col.required) parts += "NOT NULL"
        if (col.default != null) {
            val seqDefault = col.default as? DefaultValue.SequenceNextVal
            if (seqDefault != null) {
                val resolved = resolveSequenceDefault(tableName, colName, col, seqDefault)
                if (resolved != null) parts += resolved
            } else {
                parts += "DEFAULT ${typeMapper.toDefaultSql(col.default!!, col.type)}"
            }
        }
        if (NamedUniqueConstraints.rendersInline(col)) parts += "UNIQUE"
        return parts.joinToString(" ")
    }

    /**
     * Dialect-specific resolution of SequenceNextVal defaults.
     * Returns a complete DEFAULT clause (e.g. "DEFAULT nextval('seq')")
     * or null to suppress the DEFAULT keyword entirely.
     */
    protected open fun resolveSequenceDefault(
        tableName: String,
        colName: String,
        col: ColumnDefinition,
        seqDefault: DefaultValue.SequenceNextVal,
    ): String? = null

    protected fun referentialActionSql(action: ReferentialAction): String = ReferentialActions.sql(action)

    private val inverter = StatementInverter()

    protected open fun invertStatement(
        stmt: DdlStatement,
        options: DdlGenerationOptions,
    ): DdlStatement? = inverter.invert(stmt)

    // ── Topological sort ────────────────────────

    protected fun topologicalSort(tables: Map<String, TableDefinition>): TopologicalSortResult =
        DdlGenerationSupport.topologicalSort(tables)
}
