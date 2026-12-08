package dev.dmigrate.test.matrix

import dev.dmigrate.core.diff.SchemaComparator
import dev.dmigrate.core.diff.migration.DiffPlanner
import dev.dmigrate.driver.DdlDialectContext
import dev.dmigrate.driver.DdlGenerationOptions
import dev.dmigrate.driver.PostgresServerVersion
import dev.dmigrate.driver.mssql.MssqlDdlGenerator
import dev.dmigrate.driver.mssql.MssqlDiffDdlGenerator
import dev.dmigrate.driver.mysql.MysqlDdlGenerator
import dev.dmigrate.driver.mysql.MysqlDiffDdlGenerator
import dev.dmigrate.driver.oracle.OracleDdlGenerator
import dev.dmigrate.driver.oracle.OracleDiffDdlGenerator
import dev.dmigrate.driver.postgresql.PostgresDdlGenerator
import dev.dmigrate.driver.postgresql.PostgresDiffDdlGenerator
import dev.dmigrate.driver.sqlite.SqliteDdlGenerator
import dev.dmigrate.driver.sqlite.SqliteDiffDdlGenerator
import dev.dmigrate.format.yaml.YamlSchemaCodec
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class EqualityIndexPortabilityTest : FunSpec({
    val schema = YamlSchemaCodec().read(
        """
        schema_format: "1.0"
        name: scoped-values
        version: "1.0.0"
        tables:
          attributes:
            columns:
              tenant_id: { type: integer }
              value: { type: json }
            indices:
              - name: one_value_per_tenant
                type: equality
                columns: [tenant_id, value]
                unique: true
        """.trimIndent().byteInputStream(),
    )
    val old = schema.copy(tables = schema.tables.mapValues { (_, table) -> table.copy(indices = emptyList()) })
    val plan = DiffPlanner().plan(old, schema, SchemaComparator().compare(old, schema))
    val options = DdlGenerationOptions()
    val targets = listOf(
        MysqlDdlGenerator() to MysqlDiffDdlGenerator(),
        SqliteDdlGenerator() to SqliteDiffDdlGenerator(),
        MssqlDdlGenerator() to MssqlDiffDdlGenerator(),
        OracleDdlGenerator() to OracleDiffDdlGenerator(),
    )

    for ((generator, renderer) in targets) {
        test("${generator.dialect} reports unsupported exact equality instead of weakening it") {
            val ddl = generator.generate(schema, options)
            ddl.skippedObjects.single { it.code == "E057" }.name shouldBe "attributes.one_value_per_tenant"
            ddl.statements.none { "one_value_per_tenant" in it.sql } shouldBe true

            val migration = renderer.generateUp(plan, options)
            migration.isBlocked shouldBe true
            migration.statements shouldBe emptyList()
            migration.diagnostics.single().code shouldBe "EQUALITY_INDEX_UNSUPPORTED"
        }
    }

    test("PostgreSQL 15 cannot create the declared equality index") {
        val postgres15 = DdlGenerationOptions(
            dialectContext = DdlDialectContext.Postgres(serverVersion = PostgresServerVersion(15, 0)),
        )
        PostgresDdlGenerator().generate(schema, postgres15).skippedObjects.single { it.code == "E057" }.reason shouldBe
            "Exact equality indexes require PostgreSQL 16 or newer."
        val migration = PostgresDiffDdlGenerator().generateUp(plan, postgres15)
        migration.isBlocked shouldBe true
        migration.diagnostics.single().code shouldBe "EQUALITY_INDEX_UNSUPPORTED"
    }
})
