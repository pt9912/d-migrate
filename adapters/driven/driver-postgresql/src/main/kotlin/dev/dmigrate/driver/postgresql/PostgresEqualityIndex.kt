package dev.dmigrate.driver.postgresql

import dev.dmigrate.core.diff.migration.DiffOperation
import dev.dmigrate.core.model.IndexDefinition
import dev.dmigrate.core.model.IndexType
import dev.dmigrate.core.model.NeutralType
import dev.dmigrate.core.model.TableDefinition
import dev.dmigrate.core.model.hasPlainEqualityKey
import dev.dmigrate.driver.EqualityIndexPortability
import dev.dmigrate.driver.PostgresServerVersion
import dev.dmigrate.driver.migration.MigrationBlockedReason
import dev.dmigrate.driver.postgresContext

internal object PostgresEqualityIndex {
    fun guard(
        op: DiffOperation,
        ctx: PostgresDiffRenderContext,
        index: IndexDefinition,
        table: TableDefinition?,
    ): Boolean {
        if (index.type != IndexType.EQUALITY) return true
        val options = ctx.options.postgresContext
        val refusal = refusal(index, table, options?.serverVersion, options?.concurrentIndexes == true) ?: return true
        ctx.skip(op, refusal, "EQUALITY_INDEX_UNSUPPORTED")
        ctx.addBlocker(MigrationBlockedReason.DIALECT_UNSUPPORTED_OPERATION, setOf(op.id))
        return false
    }

    fun refusal(
        index: IndexDefinition,
        table: TableDefinition?,
        version: PostgresServerVersion?,
        concurrently: Boolean = false,
    ): String? {
        if (version != null && version.major < 16) return EqualityIndexPortability.UNSUPPORTED_MESSAGE
        if (!index.hasPlainEqualityKey()) return "Exact equality requires two distinct, unmodified column keys."
        if (table == null) return "The column types of the exact equality index are unknown."
        if (table.partitioning != null) return "Exact equality indexes on partitioned tables are unsupported."
        if (concurrently && index.unique) return "An exact equality constraint cannot be installed concurrently."
        val (scope, value) = index.columnNames.map { table.columns[it]?.type }
        if (!supportsScope(scope) || (value != NeutralType.Json && value !is NeutralType.Text)) {
            return "Exact equality requires a text, UUID or integer scope and a text or JSON value."
        }
        return null
    }

    fun createSql(
        tableSql: String,
        nameSql: String,
        index: IndexDefinition,
        quoteColumn: (String) -> String,
        concurrently: Boolean = false,
    ): String {
        val (scope, value) = index.columnNames.map(quoteColumn)
        // JSON_ARRAY keeps the complete pair, including nested JSON values.
        // PostgreSQL rechecks equality on a hash hit, including for EXCLUDE.
        val key = "JSON_ARRAY($scope, $value NULL ON NULL RETURNING jsonb)"
        val predicate = "WHERE ($scope IS NOT NULL AND $value IS NOT NULL)"
        if (index.unique) {
            return "ALTER TABLE $tableSql ADD CONSTRAINT $nameSql " +
                "EXCLUDE USING hash (($key) WITH pg_catalog.=) $predicate;"
        }
        val concurrent = if (concurrently) "CONCURRENTLY " else ""
        return "CREATE INDEX $concurrent$nameSql ON $tableSql USING hash (($key)) $predicate;"
    }

    private fun supportsScope(type: NeutralType?): Boolean =
        type is NeutralType.Text || type is NeutralType.Identifier ||
            type == NeutralType.Uuid || type == NeutralType.SmallInt ||
            type == NeutralType.Integer || type == NeutralType.BigInteger
}
