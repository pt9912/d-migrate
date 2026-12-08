package dev.dmigrate.driver.postgresql

import dev.dmigrate.core.diff.SchemaComparator
import dev.dmigrate.core.diff.migration.DiffPlanner
import dev.dmigrate.core.diff.migration.DiffResult
import dev.dmigrate.core.diff.migration.overlay.MigrationOverlay
import dev.dmigrate.core.diff.migration.overlay.MigrationOverlayBinding
import dev.dmigrate.core.diff.migration.overlay.MigrationOverlayDocument
import dev.dmigrate.core.diff.migration.overlay.MigrationOverlayKinds
import dev.dmigrate.core.diff.migration.overlay.TypeConversion
import dev.dmigrate.core.diff.migration.overlay.TypeConversionOverlayEntry
import dev.dmigrate.core.model.ColumnDefinition
import dev.dmigrate.core.model.DefaultValue
import dev.dmigrate.core.model.NeutralType
import dev.dmigrate.core.model.SchemaDefinition
import dev.dmigrate.core.model.TableDefinition
import dev.dmigrate.driver.DdlGenerationOptions
import dev.dmigrate.test.images.TestImages
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

class PostgresTypeConversionIntegrationTest : FunSpec({
    val postgres = PostgreSQLContainer(TestImages.POSTGRESQL)
    beforeSpec { postgres.start() }
    afterSpec { postgres.stop() }

    test("declared text-to-json-string preserves text, varchar and SQL NULL and rolls back a failed transaction") {
        val source = conversionSchema(
            NeutralType.Text(), NeutralType.Text(maxLength = 4096), DefaultValue.StringLiteral("old default"),
        )
        val target = conversionSchema(NeutralType.Json, NeutralType.Json, DefaultValue.StringLiteral("\"new default\""))
        val plan = DiffPlanner().plan(source, target, SchemaComparator().compare(source, target))
        val approved = plan.withTextAsJson("probe", "unbounded", "bounded")
        approved.isFullyReversible shouldBe false
        val renderer = PostgresDiffDdlGenerator()
        val options = DdlGenerationOptions()
        renderer.generateUp(plan, options).diagnostics.map { it.code }.shouldContain("PG_USING_OVERLAY_MISSING")
        val rendered = renderer.generateUp(approved, options)
        rendered.isBlocked shouldBe false
        val up = rendered.statements.map { it.sql }
        up.size shouldBe 4
        val down = renderer.generateDown(approved, options)
        down.isBlocked shouldBe true
        down.statements.none { " TYPE " in it.sql } shouldBe true
        down.diagnostics.map { it.code }.shouldContain("PG_TYPE_CONVERSION_DOWN_MANUAL")

        val values = listOf(null, "", "null", """{"looks":"like JSON"}""", "Grüße \" ☃ \\ tab\tline\n", "a".repeat(4096))
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { connection ->
            connection.createStatement().use {
                it.execute(
                    "CREATE TABLE probe (id integer PRIMARY KEY, unbounded text, bounded varchar(4096) DEFAULT 'old default')",
                )
            }
            connection.prepareStatement("INSERT INTO probe VALUES (?, ?, ?)").use { insert ->
                for ((id, value) in values.withIndex()) {
                    insert.setInt(1, id)
                    insert.setString(2, value)
                    insert.setString(3, value)
                    insert.addBatch()
                }
                insert.executeBatch()
            }

            connection.autoCommit = false
            connection.createStatement().use { statement ->
                up.forEach { statement.execute(it) }
                shouldThrow<SQLException> { statement.execute("ALTER TABLE probe ADD COLUMN id text") }
            }
            connection.rollback()
            readConversionValues(connection, json = false) shouldBe values.map { value ->
                listOf("text", "character varying", value, value)
            }

            connection.createStatement().use { statement -> up.forEach { statement.execute(it) } }
            connection.commit()
            readConversionValues(connection, json = true) shouldBe values.map { value ->
                val jsonKind = value?.let { "string" }
                listOf("jsonb", "jsonb", value, value, jsonKind, jsonKind)
            }
            connection.createStatement().use { statement ->
                statement.executeQuery("INSERT INTO probe (id) VALUES (10) RETURNING bounded #>> '{}'").use { rows ->
                    rows.next() shouldBe true
                    rows.getString(1) shouldBe "new default"
                }
            }
        }
    }
})

internal fun DiffResult.withTextAsJson(table: String, vararg columns: String): DiffResult {
    val overlay = MigrationOverlay(
        overlayKind = MigrationOverlayKinds.TYPE_CONVERSION,
        binding = MigrationOverlayBinding.Transition(requireNotNull(current.fingerprint), requireNotNull(desired.fingerprint)),
        dialect = "postgresql",
        entries = columns.map { column ->
            TypeConversionOverlayEntry(
                id = column, table = table, column = column,
                conversion = TypeConversion.TEXT_TO_JSON_STRING, reviewedByUser = true,
            )
        },
        createdAt = "2026-12-08T00:00:00Z",
        createdByVersion = "handwritten",
    ).withComputedHash()
    return DiffPlanner().plan(
        requireNotNull(currentSchema), requireNotNull(desiredSchema), schemaDiff,
        migrationOverlays = listOf(MigrationOverlayDocument("conversion.json", overlay)),
    )
}

private fun conversionSchema(unbounded: NeutralType, bounded: NeutralType, boundedDefault: DefaultValue): SchemaDefinition =
    SchemaDefinition(
        name = "repro",
        version = "1.0.0",
        tables = mapOf(
            "probe" to TableDefinition(
                columns = linkedMapOf(
                    "id" to ColumnDefinition(NeutralType.Integer, required = true),
                    "unbounded" to ColumnDefinition(unbounded),
                    "bounded" to ColumnDefinition(bounded, default = boundedDefault),
                ),
                primaryKey = listOf("id"),
            ),
        ),
    )

private fun readConversionValues(connection: Connection, json: Boolean): List<List<String?>> {
    val values = if (json) {
        "unbounded #>> '{}', bounded #>> '{}', jsonb_typeof(unbounded), jsonb_typeof(bounded)"
    } else {
        "unbounded, bounded"
    }
    return connection.createStatement().use { statement ->
        val types = "pg_typeof(unbounded)::text, pg_typeof(bounded)::text"
        statement.executeQuery("SELECT $types, $values FROM probe ORDER BY id").use { rows ->
            buildList {
                while (rows.next()) add((1..rows.metaData.columnCount).map(rows::getString))
            }
        }
    }
}
