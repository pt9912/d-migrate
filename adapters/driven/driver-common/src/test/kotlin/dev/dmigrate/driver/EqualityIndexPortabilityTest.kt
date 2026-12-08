package dev.dmigrate.driver

import dev.dmigrate.core.diff.SchemaComparator
import dev.dmigrate.core.diff.migration.DiffPlanner
import dev.dmigrate.core.model.ColumnDefinition
import dev.dmigrate.core.model.IndexColumn
import dev.dmigrate.core.model.IndexDefinition
import dev.dmigrate.core.model.IndexType
import dev.dmigrate.core.model.NeutralType
import dev.dmigrate.core.model.PartitionConfig
import dev.dmigrate.core.model.PartitionDefinition
import dev.dmigrate.core.model.PartitionType
import dev.dmigrate.core.model.SchemaDefinition
import dev.dmigrate.core.model.TableDefinition
import dev.dmigrate.driver.migration.MigrationBlockedReason
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class EqualityIndexPortabilityTest : FunSpec({
    val equality = IndexDefinition("exact", listOf(IndexColumn("scope"), IndexColumn("value")), IndexType.EQUALITY)
    val ordinary = equality.copy(name = "ordinary", type = IndexType.BTREE)
    val partition = PartitionDefinition("child", isDefault = true, indices = listOf(equality.copy(name = null)))
    val table = TableDefinition(
        columns = mapOf("scope" to ColumnDefinition(NeutralType.Integer), "value" to ColumnDefinition(NeutralType.Json)),
        indices = listOf(ordinary, equality),
        partitioning = PartitionConfig(PartitionType.LIST, listOf("scope"), listOf(partition)),
    )
    val desired = SchemaDefinition(name = "app", version = "1", tables = mapOf("parent" to table, "unaffected" to TableDefinition()))
    val current = desired.copy(tables = mapOf("unaffected" to TableDefinition()))

    test("generation preserves ordinary indexes and names both skipped equality indexes") {
        val notes = mutableListOf<TransformationNote>()
        EqualityIndexPortability.filterForGeneration(desired, DatabaseDialect.POSTGRESQL, notes) shouldBe desired
        EqualityIndexPortability.filterForGeneration(current, DatabaseDialect.SQLITE, notes) shouldBe current
        notes shouldBe emptyList()

        val filtered = EqualityIndexPortability.filterForGeneration(desired, DatabaseDialect.SQLITE, notes)
        val filteredTable = filtered.tables.getValue("parent")
        filteredTable.indices shouldBe listOf(ordinary)
        filteredTable.partitioning?.partitions?.single()?.indices shouldBe emptyList()
        notes.map { it.code to it.objectName } shouldBe listOf("E057" to "parent.exact", "E057" to "child.scope_value")
    }

    test("migration reports unsupported equality with or without a schema snapshot") {
        val planner = DiffPlanner()
        val diff = planner.plan(current, desired, SchemaComparator().compare(current, desired))
        val result = requireNotNull(EqualityIndexPortability.refuseMigration(diff.copy(desiredSchema = null), down = false))
        result.primaryBlockedReason shouldBe MigrationBlockedReason.DIALECT_UNSUPPORTED_OPERATION
        result.operationsSkipped shouldBe diff.operations.map { it.id }.toSet()
        result.statements shouldBe emptyList()

        val reversed = planner.plan(desired, current, SchemaComparator().compare(desired, current))
        EqualityIndexPortability.refuseMigration(reversed, down = true)?.isBlocked shouldBe true
        EqualityIndexPortability.refuseMigration(diff.copy(operations = emptyList()), down = false)?.isBlocked shouldBe true
        EqualityIndexPortability.refuseMigration(diff.copy(operations = emptyList()), down = true) shouldBe null
    }

    test("index operations alone also describe unsupported equality") {
        val indexed = desired.copy(tables = mapOf("parent" to table.copy(partitioning = null)))
        val unindexed = indexed.copy(tables = mapOf("parent" to table.copy(indices = listOf(ordinary), partitioning = null)))
        for ((from, to) in listOf(unindexed to indexed, indexed to unindexed)) {
            val diff = DiffPlanner().plan(from, to, SchemaComparator().compare(from, to))
            val portable = diff.copy(currentSchema = null, desiredSchema = null)
            EqualityIndexPortability.refuseMigration(portable, down = false)?.isBlocked shouldBe true
        }
    }
})
