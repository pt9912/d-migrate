package dev.dmigrate.driver

import dev.dmigrate.core.diff.migration.DiffDiagnostic
import dev.dmigrate.core.diff.migration.DiffOperation
import dev.dmigrate.core.diff.migration.DiffResult
import dev.dmigrate.core.model.IndexDefinition
import dev.dmigrate.core.model.IndexType
import dev.dmigrate.core.model.SchemaDefinition
import dev.dmigrate.core.model.TableDefinition
import dev.dmigrate.driver.migration.MigrationBlockedReason
import dev.dmigrate.driver.migration.MigrationBlocker
import dev.dmigrate.driver.migration.MigrationDdlResult

object EqualityIndexPortability {
    const val UNSUPPORTED_MESSAGE = "Exact equality indexes require PostgreSQL 16 or newer."

    fun filterForGeneration(
        schema: SchemaDefinition,
        dialect: DatabaseDialect,
        notes: MutableList<TransformationNote>,
    ): SchemaDefinition {
        if (dialect == DatabaseDialect.POSTGRESQL || schema.tables.values.none { it.hasEqualityIndex() }) return schema
        return schema.copy(tables = schema.tables.mapValues { (name, table) ->
            if (!table.hasEqualityIndex()) return@mapValues table
            table.copy(
                indices = omitIndexes(name, table.indices, notes),
                partitioning = table.partitioning?.let { partitioning ->
                    partitioning.copy(partitions = partitioning.partitions.map { partition ->
                        partition.copy(indices = omitIndexes(partition.name, partition.indices, notes))
                    })
                },
            )
        })
    }

    fun refuseMigration(diff: DiffResult, down: Boolean): MigrationDdlResult? {
        val target = if (down) diff.currentSchema else diff.desiredSchema
        val affectedOps = diff.operations.filter { operation ->
            when (operation) {
                is DiffOperation.AddIndex -> operation.index.type == IndexType.EQUALITY
                is DiffOperation.DropIndex -> operation.index.type == IndexType.EQUALITY
                is DiffOperation.CreateTable -> operation.table.hasEqualityIndex()
                is DiffOperation.DropTable -> operation.table.hasEqualityIndex()
                else -> false
            }
        }
        if (affectedOps.isEmpty() && target?.tables?.values.orEmpty().none { it.hasEqualityIndex() }) return null

        val operationIds = affectedOps.map { it.id }.toSet()
        val reason = MigrationBlockedReason.DIALECT_UNSUPPORTED_OPERATION
        val diagnostic = DiffDiagnostic("EQUALITY_INDEX_UNSUPPORTED", UNSUPPORTED_MESSAGE, DiffDiagnostic.Severity.BLOCKER)
        return MigrationDdlResult(
            statements = emptyList(),
            operationsRendered = emptySet(),
            operationsSkipped = diff.operations.map { it.id }.toSet(),
            blockers = listOf(MigrationBlocker(reason, operationIds, listOf(diagnostic))),
            primaryBlockedReason = reason,
            diagnostics = listOf(diagnostic),
        )
    }

    private fun TableDefinition.hasEqualityIndex(): Boolean =
        indices.any { it.type == IndexType.EQUALITY } ||
            partitioning?.partitions.orEmpty().any { partition -> partition.indices.any { it.type == IndexType.EQUALITY } }

    private fun omitIndexes(
        table: String,
        indexes: List<IndexDefinition>,
        notes: MutableList<TransformationNote>,
    ): List<IndexDefinition> =
        indexes.filterNot { index ->
            if (index.type != IndexType.EQUALITY) return@filterNot false
            notes += TransformationNote(
                type = NoteType.ACTION_REQUIRED,
                code = "E057",
                objectName = "$table.${index.name ?: index.keyLabels.joinToString("_")}",
                message = UNSUPPORTED_MESSAGE,
            )
            true
        }
}
