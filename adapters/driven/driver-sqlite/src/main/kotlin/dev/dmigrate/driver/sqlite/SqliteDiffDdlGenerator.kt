package dev.dmigrate.driver.sqlite

import dev.dmigrate.core.diff.migration.DiffOperation
import dev.dmigrate.core.diff.migration.DiffResult
import dev.dmigrate.core.diff.migration.Reversibility
import dev.dmigrate.core.model.ColumnGeneration
import dev.dmigrate.core.model.ConstraintType
import dev.dmigrate.core.model.TableDefinition
import dev.dmigrate.driver.CheckPreflightGate
import dev.dmigrate.driver.DatabaseDialect
import dev.dmigrate.driver.DdlGenerationOptions
import dev.dmigrate.driver.EqualityIndexPortability
import dev.dmigrate.driver.migration.DiffDdlGenerator
import dev.dmigrate.driver.migration.MigrationBlockedReason
import dev.dmigrate.driver.sqliteContext
import dev.dmigrate.driver.migration.MigrationDdlResult
import dev.dmigrate.driver.migration.PlannerBlockerClassifier

/**
 * SQLite-flavoured renderer for the migration pipeline.
 *
 * Phase D.4.a (slice 1): simple ops — Create/DropTable, Add/DropColumn,
 * Add/DropIndex, Create/Replace/DropView. Rebuild-required ops were
 * deferred to MANUAL_ACTION_REQUIRED.
 *
 * Phase D.4.b (this slice): full RebuildTable pipeline per Plan §6.4
 * for ops that SQLite cannot ALTER in place (column-type/nullability/
 * default change, PK reshape, constraint reshape). The rebuild
 * absorbs Add/Drop column ops on the same table since the desired
 * schema already reflects them.
 *
 * Pipeline:
 *
 * 1. [SqliteRebuildPlanner] classifies operations into rebuild
 *    buckets (per table) plus the residual simple ops.
 * 2. Rebuild buckets render via [SqliteRebuildRenderer], which
 *    emits the canonical 10-statement sequence
 *    (`PRAGMA foreign_keys = OFF; BEGIN IMMEDIATE; CREATE temp;
 *    INSERT-SELECT; DROP original; RENAME temp; CREATE INDEX...;
 *    PRAGMA foreign_key_check; COMMIT; PRAGMA foreign_keys = ON;`)
 *    and computes the column mapping (CAST for type changes,
 *    DEFAULT/NULL fill for new columns, BLOCKER for unfillable
 *    NOT NULL).
 * 3. Simple ops render through [SqliteDiffSimpleOps] as before.
 *
 * Down-direction: NOT_REVERSIBLE for rebuild buckets in D.4.b
 * (ROLLBACK_NOT_POSSIBLE blocker); D.5 will add the inverse-rebuild
 * support.
 *
 * Op routing (Stand 0.9.7 F2):
 * - Triggers via [SqliteTriggerDdlHelper] (`OpCategory.TRIGGER`).
 * - Sequences (Create/Alter/Drop/Rename/AlterCurrentValue) via
 *   [SqliteDiffSequenceOps] (`OpCategory.SEQUENCE`); gated on
 *   `--sqlite-named-sequences helper_table`.
 * - Routines (functions, procedures) und einige
 *   Rename-Pfade (View/Trigger/Function/Procedure) bleiben
 *   `DIALECT_UNSUPPORTED_OPERATION`. Materialized Views haben einen
 *   dedizierten Blocker (`MATERIALIZED_VIEW_NOT_SUPPORTED_BY_DIALECT`).
 */
class SqliteDiffDdlGenerator : DiffDdlGenerator {

    override val dialect: DatabaseDialect = DatabaseDialect.SQLITE

    private val sql = SqliteDiffSqlBuilders()
    private val rebuildRenderer = SqliteRebuildRenderer(sql)

    override fun generateUp(diff: DiffResult, options: DdlGenerationOptions): MigrationDdlResult =
        render(diff, options, direction = SqliteRenderDirection.UP)

    override fun generateDown(diff: DiffResult, options: DdlGenerationOptions): MigrationDdlResult =
        render(diff, options, direction = SqliteRenderDirection.DOWN)

    private fun render(
        diff: DiffResult,
        options: DdlGenerationOptions,
        direction: SqliteRenderDirection,
    ): MigrationDdlResult {
        EqualityIndexPortability.refuseMigration(diff, direction == SqliteRenderDirection.DOWN)?.let { return it }
        val ctx = SqliteDiffRenderContext(
            direction = direction,
            sql = sql,
            options = options,
            currentSchema = diff.currentSchema,
            desiredSchema = diff.desiredSchema,
        )
        val ops = if (direction == SqliteRenderDirection.UP) diff.operations else diff.operations.reversed()

        // Der Rueckwaertsgang einer geaenderten ENUM ist gesperrt
        // ([SqliteDiffCustomTypeOps.renderAlterCustomType]); nur UP baut die
        // nutzenden Tabellen neu.
        val customTypeUsers = if (direction == SqliteRenderDirection.UP) {
            SqliteDiffCustomTypeOps.rebuildUsers(ops, diff.currentSchema, diff.desiredSchema)
        } else {
            emptyMap()
        }
        val classification = SqliteRebuildPlanner.classify(ops, customTypeUsers, diff.currentSchema, diff.desiredSchema)

        // Render rebuild buckets first (they belong to TABLES phase),
        // then the rest in original (already topo-sorted) order.
        for ((table, bucket) in classification.rebuildBuckets) {
            renderRebuildBucket(table, bucket, diff, ctx)
        }
        for (op in classification.simpleOps) renderSimpleOp(op, ctx)

        return ctx.toResult(diff)
    }

    private fun renderRebuildBucket(
        table: String,
        bucket: List<DiffOperation>,
        diff: DiffResult,
        ctx: SqliteDiffRenderContext,
    ) {
        val current = diff.currentSchema?.tables?.get(table)
        val desired = diff.desiredSchema?.tables?.get(table)
        if (current == null || desired == null) {
            for (op in bucket) {
                ctx.skip(
                    op,
                    "RebuildTable for `$table` requires both current and desired SchemaDefinition; " +
                        "the planner did not propagate them. This typically means the DiffResult " +
                        "was deserialised from an artefact rather than freshly produced.",
                    code = "SQLITE_REBUILD_MISSING_SOURCES",
                )
                ctx.addBlocker(MigrationBlockedReason.MANUAL_ACTION_REQUIRED, operationIds = setOf(op.id))
            }
            return
        }
        if (!SqliteDiffSimpleOps.checkAbsorbedIndexOps(bucket, ctx)) return
        if (blockExcludeConstraintsInRebuild(table, bucket, current, desired, ctx)) return
        if (blockCheckPreflightFailures(bucket, ctx)) return
        if (ctx.direction == SqliteRenderDirection.DOWN) {
            // Any NOT_REVERSIBLE op in the bucket (notably DropColumn — the
            // dropped data is gone) prevents the inverse-rebuild from
            // succeeding. Short-circuit before invoking the renderer.
            val nonReversible = bucket.filter { it.reversibility == Reversibility.NOT_REVERSIBLE }
            if (nonReversible.isNotEmpty()) {
                for (op in nonReversible) {
                    ctx.skip(
                        op,
                        "Rebuild bucket for `$table` contains NOT_REVERSIBLE operation ${op.id}; " +
                            "down-rebuild cannot reconstruct the dropped data.",
                        code = "SQLITE_REBUILD_NOT_REVERSIBLE",
                    )
                }
                ctx.addBlocker(
                    MigrationBlockedReason.ROLLBACK_NOT_POSSIBLE,
                    operationIds = bucket.map { it.id }.toSet(),
                )
                return
            }
            // Swap schemas: the down-rebuild copies from desired (= post-up
            // state) into a target shaped like the original current.
            // Phase H.3a: sourceSchema/targetSchema follow the same
            // direction-aware swap (drop from current-of-the-direction,
            // recreate into target-of-the-direction).
            // Plan-2 §A.2: down path renders against the desired→current
            // direction. The DOWN catalog comes from `currentSchema` (the
            // target the down-rebuild reconstructs). A live SQLite probe
            // is meaningful only for the UP path's actual target DB; the
            // down artefact is generated for later external use, so no
            // live probe is unioned here.
            val downCatalog = diff.currentSchema?.let { SqliteCatalogSnapshot.fromSchema(it) }
                ?: SqliteCatalogSnapshot.EMPTY
            val downPlan = SqliteRebuildPlanner.planRebuild(
                table = table,
                bucket = bucket,
                sides = SqliteRebuildSides(
                    source = desired,
                    target = current,
                    sourceSchema = diff.desiredSchema,
                    targetSchema = diff.currentSchema,
                    direction = SqliteRenderDirection.DOWN,
                ),
                bucketRisk = ctx.bucketRisk(bucket),
                sql = sql,
                catalog = downCatalog,
            ).copy(emissionMode = emissionModeFor(ctx.options))
            rebuildRenderer.render(downPlan, ctx)
            return
        }
        // Phase H.2 + Plan-2 §A.2: synthesise the temp-name collision-
        // probe catalog from the current-schema snapshot, and union
        // with the live `sqlite_master` snapshot when the runner has
        // wired one through `DdlGenerationOptions.liveSqliteCatalog`
        // (SQLite + --execute path). The renderer remains pure
        // consumption: `newTableTempName` is frozen in the plan and
        // never re-resolved during SQL emission.
        val schemaCatalog = diff.currentSchema?.let { SqliteCatalogSnapshot.fromSchema(it) }
            ?: SqliteCatalogSnapshot.EMPTY
        val upCatalog = ctx.options.sqliteContext?.liveCatalog
            ?.let { schemaCatalog.union(SqliteCatalogSnapshot.fromLiveCatalog(it)) }
            ?: schemaCatalog
        val upPlan = SqliteRebuildPlanner.planRebuild(
            table = table,
            bucket = bucket,
            sides = SqliteRebuildSides(
                source = current,
                target = desired,
                sourceSchema = diff.currentSchema,
                targetSchema = diff.desiredSchema,
            ),
            bucketRisk = ctx.bucketRisk(bucket),
            sql = sql,
            catalog = upCatalog,
        ).copy(emissionMode = emissionModeFor(ctx.options))
        rebuildRenderer.render(upPlan, ctx)
    }

    /**
     * Phase H.3b: map the dialect-agnostic
     * [dev.dmigrate.driver.ExecutionMode] from
     * [dev.dmigrate.driver.DdlGenerationOptions] to the SQLite-internal
     * [SqliteRebuildEmissionMode]. Default `STANDALONE` keeps the
     * pauschal `PRAGMA foreign_keys = ON;` at the rebuild tail; EXECUTE
     * activates the runner-hook markers consumed by
     * `JdbcMigrationExecutor.runStreamOwnedTransaction`.
     */
    private fun emissionModeFor(options: dev.dmigrate.driver.DdlGenerationOptions): SqliteRebuildEmissionMode =
        when (options.executionMode) {
            dev.dmigrate.driver.ExecutionMode.STANDALONE -> SqliteRebuildEmissionMode.STANDALONE
            dev.dmigrate.driver.ExecutionMode.EXECUTE -> SqliteRebuildEmissionMode.EXECUTE
        }

    private fun renderSimpleOp(op: DiffOperation, ctx: SqliteDiffRenderContext) {
        if (ctx.direction == SqliteRenderDirection.DOWN && op.reversibility == Reversibility.NOT_REVERSIBLE) {
            ctx.skip(op, "Operation ${op.id} is NOT_REVERSIBLE; cannot render down direction.")
            ctx.addBlocker(MigrationBlockedReason.ROLLBACK_NOT_POSSIBLE, operationIds = setOf(op.id))
            return
        }
        when (categorize(op)) {
            OpCategory.SIMPLE -> renderInlineSimpleOp(op, ctx)
            OpCategory.REBUILD -> ctx.deferToRebuild(op)
            OpCategory.TRIGGER -> renderTriggerOp(op, ctx)
            OpCategory.SEQUENCE -> renderSequenceOp(op, ctx)
            OpCategory.MATERIALIZED_VIEW -> blockMaterializedView(op, ctx)
            OpCategory.PARTITION -> blockPartitioning(op, ctx)
            OpCategory.CUSTOM_TYPE -> renderCustomTypeOp(op, ctx)
            OpCategory.UNSUPPORTED -> markUnsupported(op, ctx)
        }
    }

    private fun renderCustomTypeOp(op: DiffOperation, ctx: SqliteDiffRenderContext) {
        when (op) {
            is DiffOperation.CreateCustomType -> SqliteDiffCustomTypeOps.renderCreateCustomType(op, ctx)
            is DiffOperation.AlterCustomType -> SqliteDiffCustomTypeOps.renderAlterCustomType(op, ctx)
            is DiffOperation.DropCustomType -> SqliteDiffCustomTypeOps.renderDropCustomType(op, ctx)
            else -> error("Op ${op::class.simpleName} is categorised CUSTOM_TYPE but renderCustomTypeOp does not handle it")
        }
    }

    private fun renderSequenceOp(op: DiffOperation, ctx: SqliteDiffRenderContext) {
        when (op) {
            is DiffOperation.CreateSequence -> SqliteDiffSequenceOps.renderCreateSequence(op, ctx)
            is DiffOperation.AlterSequence -> SqliteDiffSequenceOps.renderAlterSequence(op, ctx)
            is DiffOperation.DropSequence -> SqliteDiffSequenceOps.renderDropSequence(op, ctx)
            is DiffOperation.RenameSequence -> SqliteDiffSequenceOps.renderRenameSequence(op, ctx)
            is DiffOperation.AlterSequenceCurrentValue ->
                SqliteDiffSequenceOps.renderAlterSequenceCurrentValue(op, ctx)
            else -> error("Op ${op::class.simpleName} is categorised SEQUENCE but renderSequenceOp does not handle it")
        }
    }

    /**
     * Compile-time exhaustiveness guard: every [DiffOperation] subtype
     * must be triaged here. When a new subtype is added to the sealed
     * hierarchy, this `when` will fail to compile until the new case
     * is categorised. `REBUILD` covers operations that
     * [SqliteRebuildPlanner.classify] should have absorbed into a
     * rebuild bucket — they only reach the simple-op renderer when the
     * planner could not locate the table's current/desired schema.
     */
    private fun categorize(op: DiffOperation): OpCategory = when (op) {
        // SQLite kennt kein `ALTER COLUMN` — der Weg ist der Tabellen-Neubau,
        // den dieser Dialekt ohnehin geht. Die neue Tabelle traegt den neuen
        // Ausdruck, und die Spalte bleibt aus dem `INSERT` heraus: SQLite
        // rechnet sie aus, sie laesst sich nicht beschreiben. Die Identity ist
        // der Gegenfall: sie steckt hier im Spaltentyp, nicht in `generation`
        // ([SqliteGenerationTransitions]).
        is DiffOperation.AlterColumnGeneration ->
            if (SqliteGenerationTransitions.isIdentityMatter(op)) OpCategory.UNSUPPORTED else OpCategory.REBUILD

        // Eine gespeicherte berechnete Spalte laesst sich nicht anhaengen
        // (gemessen: auf der gefuellten Tabelle scheitert es) — sie geht ueber
        // den Neubau, wie `SqliteRebuildPlanner.classify` sie auch einsortiert.
        is DiffOperation.AddColumn ->
            if ((op.column.generation as? ColumnGeneration.Computed)?.stored == true) {
                OpCategory.REBUILD
            } else {
                OpCategory.SIMPLE
            }

        is DiffOperation.CreateTable,
        is DiffOperation.DropTable,
        is DiffOperation.RenameTable,
        is DiffOperation.DropColumn,
        is DiffOperation.RenameColumn,
        is DiffOperation.AddIndex,
        is DiffOperation.DropIndex,
        is DiffOperation.CreateView,
        is DiffOperation.ReplaceView,
        is DiffOperation.DropView,
        -> OpCategory.SIMPLE

        is DiffOperation.AlterColumnType,
        is DiffOperation.AlterColumnNullability,
        is DiffOperation.AlterColumnDefault,
        is DiffOperation.AddPrimaryKey,
        is DiffOperation.DropPrimaryKey,
        is DiffOperation.AddConstraint,
        is DiffOperation.DropConstraint,
        -> OpCategory.REBUILD

        is DiffOperation.CreateMaterializedView,
        is DiffOperation.ReplaceMaterializedView,
        is DiffOperation.DropMaterializedView,
        -> OpCategory.MATERIALIZED_VIEW

        is DiffOperation.AlterTablePartitions,
        -> OpCategory.PARTITION

        is DiffOperation.CreateTrigger,
        is DiffOperation.ReplaceTrigger,
        is DiffOperation.DropTrigger,
        -> OpCategory.TRIGGER

        // F.4 Sub-Slice C: `SqliteObjectRenamePolicy` returns
        // `DropCreateFallback` for views and triggers (when both body
        // hashes are known and equal) and `Blocked` for every other
        // kind. The Mapper therefore emits `Drop*`+`Create*` with
        // `renameProvenance` for views/triggers, or an
        // `OBJECT_RENAME_UNSUPPORTED` blocker for routines/sequences/
        // materialized views — no `Rename*` subtype ever reaches this
        // renderer under the contract. The defensive `UNSUPPORTED`
        // routing exists so a future planner regression that lets one
        // through surfaces as `DIALECT_UNSUPPORTED_OPERATION` instead
        // of being silently emitted as garbled SQL.
        is DiffOperation.CreateFunction,
        is DiffOperation.ReplaceFunction,
        is DiffOperation.DropFunction,
        is DiffOperation.CreateProcedure,
        is DiffOperation.ReplaceProcedure,
        is DiffOperation.DropProcedure,
        is DiffOperation.RenameView,
        is DiffOperation.RenameTrigger,
        is DiffOperation.RenameFunction,
        is DiffOperation.RenameProcedure,
        -> OpCategory.UNSUPPORTED

        // Benannte Typen: eine ENUM lebt in SQLite an den Spalten (TEXT + CHECK),
        // COMPOSITE/DOMAIN bleiben blockiert -- siehe [SqliteDiffCustomTypeOps].
        is DiffOperation.CreateCustomType,
        is DiffOperation.AlterCustomType,
        is DiffOperation.DropCustomType,
        -> OpCategory.CUSTOM_TYPE

        // 0.9.7 Phase F2: SQLite-helper_table sequence diff-migration.
        // Routes via SqliteDiffSequenceOps; gated on
        // `--sqlite-named-sequences helper_table` (action_required
        // mode hits the SQLITE_NAMED_SEQUENCES_OPT_IN_REQUIRED blocker).
        is DiffOperation.CreateSequence,
        is DiffOperation.AlterSequence,
        is DiffOperation.DropSequence,
        is DiffOperation.RenameSequence,
        is DiffOperation.AlterSequenceCurrentValue,
        -> OpCategory.SEQUENCE
    }

    private fun renderTriggerOp(op: DiffOperation, ctx: SqliteDiffRenderContext) {
        when (op) {
            is DiffOperation.CreateTrigger -> SqliteTriggerDdlHelper.renderCreateTrigger(op, ctx)
            is DiffOperation.ReplaceTrigger -> SqliteTriggerDdlHelper.renderReplaceTrigger(op, ctx)
            is DiffOperation.DropTrigger -> SqliteTriggerDdlHelper.renderDropTrigger(op, ctx)
            else -> error("Op ${op::class.simpleName} is categorised TRIGGER but renderTriggerOp does not handle it")
        }
    }

    private fun renderInlineSimpleOp(op: DiffOperation, ctx: SqliteDiffRenderContext) {
        when (op) {
            is DiffOperation.CreateTable -> SqliteDiffSimpleOps.renderCreateTable(op, ctx)
            is DiffOperation.DropTable -> SqliteDiffSimpleOps.renderDropTable(op, ctx)
            is DiffOperation.RenameTable -> SqliteDiffSimpleOps.renderRenameTable(op, ctx)
            is DiffOperation.AddColumn -> SqliteDiffSimpleOps.renderAddColumn(op, ctx)
            is DiffOperation.DropColumn -> SqliteDiffSimpleOps.renderDropColumn(op, ctx)
            is DiffOperation.RenameColumn -> SqliteDiffSimpleOps.renderRenameColumn(op, ctx)
            is DiffOperation.AddIndex -> SqliteDiffSimpleOps.renderAddIndex(op, ctx)
            is DiffOperation.DropIndex -> SqliteDiffSimpleOps.renderDropIndex(op, ctx)
            is DiffOperation.CreateView -> SqliteDiffSimpleOps.renderCreateView(op, ctx)
            is DiffOperation.ReplaceView -> SqliteDiffSimpleOps.renderReplaceView(op, ctx)
            is DiffOperation.DropView -> SqliteDiffSimpleOps.renderDropView(op, ctx)
            else -> error("Op ${op::class.simpleName} is categorised SIMPLE but renderInlineSimpleOp does not handle it")
        }
    }

    /**
     * SQLite partitioniert nicht. Der Grund gehoert in die Meldung: die
     * allgemeine „nicht in der ersten Matrix"-Ablehnung liesse offen, ob das
     * ein Schnitt ist oder eine Eigenschaft der Datenbank.
     */
    private fun blockPartitioning(op: DiffOperation, ctx: SqliteDiffRenderContext) {
        ctx.skip(
            op,
            "Operation ${op.id} changes the partitions of table '${op.objectRef.rootName}'. " +
                "SQLite has no table partitioning at all, so there is nothing to change.",
            code = "PARTITIONING_NOT_SUPPORTED_BY_DIALECT",
        )
        ctx.addBlocker(MigrationBlockedReason.DIALECT_UNSUPPORTED_OPERATION, operationIds = setOf(op.id))
    }

    /**
     * Plan-2 §8 D.3b Sub-Slice A: SQLite has no native materialized-view
     * support and §2 explicitly rules out an emulation strategy. The
     * dispatcher blocks any [DiffOperation.CreateMaterializedView] /
     * [DiffOperation.DropMaterializedView] with a dialect-specific
     * diagnostic and an operation blocker.
     */
    private fun blockMaterializedView(op: DiffOperation, ctx: SqliteDiffRenderContext) {
        val name = op.objectRef.rootName
        ctx.skip(
            op,
            "Operation ${op.id} targets materialized view '$name'. SQLite does not natively support " +
                "materialized views; D.3b explicitly carves out an emulation strategy.",
            code = "MATERIALIZED_VIEW_NOT_SUPPORTED_BY_DIALECT",
        )
        ctx.addBlocker(MigrationBlockedReason.DIALECT_UNSUPPORTED_OPERATION, operationIds = setOf(op.id))
    }

    /** Die Identity steckt auf SQLite im Spaltentyp, nicht in `generation`. */
    private companion object {
        const val IDENTITY_IS_PART_OF_THE_TYPE = "SQLITE_IDENTITY_IS_PART_OF_THE_TYPE"
    }

    private fun markUnsupported(op: DiffOperation, ctx: SqliteDiffRenderContext) {
        if (SqliteGenerationTransitions.isIdentityMatter(op)) {
            val (table, column) = op.objectRef.path[0] to op.objectRef.path[1]
            ctx.skip(
                op,
                "Operation ${op.id} changes the identity of `$table`.`$column`. On SQLite the identity is " +
                    "part of the column TYPE (`identifier`, rendered as `INTEGER PRIMARY KEY AUTOINCREMENT`) " +
                    "and never of `generation` — the reverse does not report it there. A table rebuild would " +
                    "copy the table without changing anything and the run would end in post-execute drift " +
                    "(measured); express the transition through the column type instead.",
                code = IDENTITY_IS_PART_OF_THE_TYPE,
            )
            ctx.addBlocker(MigrationBlockedReason.MANUAL_ACTION_REQUIRED, operationIds = setOf(op.id))
            return
        }
        ctx.skip(op, "Operation ${op::class.simpleName} is not in the first SQLite matrix.")
        ctx.addBlocker(MigrationBlockedReason.DIALECT_UNSUPPORTED_OPERATION, operationIds = setOf(op.id))
    }

    /**
     * F.5 Sub-Slice D: SQLite has no syntactic equivalent for an
     * `EXCLUDE` constraint. A rebuild bucket that touches one — either
     * by mutating it (Add/Drop EXCLUDE in the op list) or by carrying
     * one through silently (EXCLUDE present in current or desired
     * table, no op mentioning it) — would otherwise drop the
     * constraint without notice because `constraintLine` returns null
     * for EXCLUDE.
     *
     * The dispatcher blocks the entire bucket with
     * `EXCLUDE_NOT_SUPPORTED_BY_DIALECT` /
     * `DIALECT_UNSUPPORTED_OPERATION` before invoking the rebuild
     * renderer. Returns `true` when the bucket was blocked.
     */
    private fun blockExcludeConstraintsInRebuild(
        table: String,
        bucket: List<DiffOperation>,
        current: TableDefinition,
        desired: TableDefinition,
        ctx: SqliteDiffRenderContext,
    ): Boolean {
        val opSources = bucket
            .mapNotNull { op ->
                when (op) {
                    is DiffOperation.AddConstraint -> op.constraint.takeIf { it.type == ConstraintType.EXCLUDE }?.let { op to it }
                    is DiffOperation.DropConstraint -> op.constraint.takeIf { it.type == ConstraintType.EXCLUDE }?.let { op to it }
                    else -> null
                }
            }
        val schemaExcludes = (current.constraints + desired.constraints)
            .filter { it.type == ConstraintType.EXCLUDE }
            .map { it.name }
            .distinct()
        if (opSources.isEmpty() && schemaExcludes.isEmpty()) return false

        val message = buildString {
            append("SQLite has no EXCLUDE constraint syntax (PostgreSQL-only feature); ")
            append("the rebuild for `").append(table).append("` cannot preserve or apply it. ")
            if (schemaExcludes.isNotEmpty()) {
                append("Existing EXCLUDE constraint(s) on the table: ")
                append(schemaExcludes.joinToString(", "))
                append(". ")
            }
            append("Re-model the invariant via UNIQUE + CHECK, or move it into the application.")
        }
        for (op in bucket) {
            ctx.skip(op, message, code = PlannerBlockerClassifier.EXCLUDE_NOT_SUPPORTED_BY_DIALECT_CODE)
        }
        ctx.addBlocker(
            MigrationBlockedReason.DIALECT_UNSUPPORTED_OPERATION,
            operationIds = bucket.map { it.id }.toSet(),
        )
        return true
    }

    /**
     * F.5 Sub-Slice E.3 (2026-05-19): block the whole rebuild bucket
     * when any `AddConstraint(CHECK)` op in it has a FAILED or
     * PROBE_RUNTIME_ERROR preflight declaration in
     * `options.checkPreflights`. Returns `true` when the bucket was
     * blocked.
     *
     * SQLite's rebuild is all-or-nothing: the new CHECK clause lands
     * in `CREATE TABLE <temp>` and the INSERT-SELECT fires immediately
     * against the source rows. There's no per-op render path, so the
     * gate has to deny the whole bucket — same shape as the
     * EXCLUDE block. Op-by-op skipping with bucket-level blocker
     * mirrors that contract.
     */
    private fun blockCheckPreflightFailures(
        bucket: List<DiffOperation>,
        ctx: SqliteDiffRenderContext,
    ): Boolean {
        if (ctx.options.checkPreflights.isEmpty()) return false
        // Ein `AlterColumnType` traegt eine Sonde, wenn sein neuer Typ ein
        // `ref_type`-Enum ist (siehe CheckPreflightPlanner); ohne Deklaration
        // entscheidet [CheckPreflightGate.decide] auf "weiter".
        val preflightCandidates = bucket.filter { op ->
            (op is DiffOperation.AddConstraint && op.constraint.type == ConstraintType.CHECK) ||
                op is DiffOperation.AlterColumnType
        }
        if (preflightCandidates.isEmpty()) return false
        val blockingDecisions = preflightCandidates.mapNotNull { op ->
            when (val decision = CheckPreflightGate.decide(op.id, ctx.options.checkPreflights)) {
                CheckPreflightGate.Decision.Proceed -> null
                is CheckPreflightGate.Decision.Block -> op to decision
            }
        }
        if (blockingDecisions.isEmpty()) return false
        for (op in bucket) {
            // Surface the most specific message: prefer the decision
            // for this op's own id, fall back to the first blocking
            // decision in the bucket so non-CHECK ops carry a clear
            // diagnostic too.
            val ownDecision = blockingDecisions.firstOrNull { it.first.id == op.id }?.second
                ?: blockingDecisions.first().second
            ctx.skip(op, ownDecision.message, code = ownDecision.code)
        }
        ctx.addBlocker(
            blockingDecisions.first().second.reason,
            operationIds = bucket.map { it.id }.toSet(),
        )
        return true
    }

    private enum class OpCategory { SIMPLE, REBUILD, TRIGGER, SEQUENCE, MATERIALIZED_VIEW, PARTITION, CUSTOM_TYPE, UNSUPPORTED }
}
