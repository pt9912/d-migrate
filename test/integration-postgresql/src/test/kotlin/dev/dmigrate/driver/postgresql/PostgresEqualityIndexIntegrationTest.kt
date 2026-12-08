package dev.dmigrate.driver.postgresql

import dev.dmigrate.core.diff.SchemaComparator
import dev.dmigrate.core.diff.migration.DiffPlanner
import dev.dmigrate.core.model.ColumnDefinition
import dev.dmigrate.core.model.IndexColumn
import dev.dmigrate.core.model.IndexDefinition
import dev.dmigrate.core.model.IndexType
import dev.dmigrate.core.model.NeutralType
import dev.dmigrate.core.model.SchemaDefinition
import dev.dmigrate.core.model.TableDefinition
import dev.dmigrate.driver.DdlGenerationOptions
import dev.dmigrate.driver.SchemaReadOptions
import dev.dmigrate.test.images.TestImages
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.HexFormat
import java.util.Random
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PostgresEqualityIndexIntegrationTest : FunSpec({
    val postgres = PostgreSQLContainer(TestImages.POSTGRESQL)
    beforeSpec { postgres.start() }
    afterSpec { postgres.stop() }

    fun connect(): Connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)

    test("generate and reverse preserve both equality index variants and give the planner an indexable lookup") {
        val schema = equalitySchema("fresh", listOf(lookupIndex, uniqueIndex))
        val ddl = PostgresDdlGenerator().generate(schema)
        ddl.skippedObjects shouldBe emptyList()
        connect().use { connection ->
            connection.executeAll(ddl.statements.map { it.sql }.filter(String::isNotBlank))
            val reversed = PostgresSchemaReader().read(connection, SchemaReadOptions()).schema
            reversed.tables.getValue("fresh").indices.toSet() shouldBe setOf(lookupIndex, uniqueIndex)
            connection.executeAll(listOf("ALTER TABLE fresh DROP CONSTRAINT unique_pair", "SET enable_seqscan = off"))
            val query = """
                EXPLAIN (COSTS OFF) SELECT * FROM fresh
                WHERE tenant_id IS NOT NULL AND value IS NOT NULL
                  AND JSON_ARRAY(tenant_id, value NULL ON NULL RETURNING jsonb) =
                      JSON_ARRAY(1, '[1,2]'::jsonb NULL ON NULL RETURNING jsonb)
            """.trimIndent()
            connection.createStatement().use { statement ->
                statement.executeQuery(query).use { rows ->
                    val explain = buildList { while (rows.next()) add(rows.getString(1)) }
                    explain.joinToString("\n").shouldContain("lookup_pair")
                }
            }
        }
    }

    test("migration indexes a long existing value and rechecks collisions and concurrent writes exactly") {
        val old = equalitySchema("upgraded", emptyList())
        val desired = equalitySchema("upgraded", listOf(uniqueIndex))
        val planner = DiffPlanner()
        val plan = planner.plan(old, desired, SchemaComparator().compare(old, desired))
        val migration = PostgresDiffDdlGenerator().generateUp(plan, DdlGenerationOptions())
        migration.isBlocked shouldBe false
        val longValue = HexFormat.of().formatHex(ByteArray(20_000).also { Random(93).nextBytes(it) })
        connect().use { connection ->
            connection.executeAll(PostgresDdlGenerator().generate(old).statements.map { it.sql }.filter(String::isNotBlank))
            connection.putString(1, longValue)
            connection.executeAll(migration.statements.map { it.sql })
            connection.putString(2, longValue)
            connection.putString(1, null)
            connection.putString(1, null)
            shouldThrow<SQLException> { connection.putString(1, longValue) }.sqlState shouldBe "23P01"

            val (first, second) = nativeCollision(connection)
            connection.putString(1, first)
            connection.putString(1, second)
            connection.executeAll(listOf("INSERT INTO upgraded VALUES (1, '1'::jsonb)"))
            shouldThrow<SQLException> {
                connection.executeAll(listOf("INSERT INTO upgraded VALUES (1, '1.0'::jsonb)"))
            }.sqlState shouldBe "23P01"

            val reversed = PostgresSchemaReader().read(connection, SchemaReadOptions()).schema
            reversed.tables.getValue("upgraded").indices shouldBe listOf(uniqueIndex)
        }
        connect().use { owner ->
            connect().use { contender -> verifyConcurrentDuplicate(owner, contender) }
        }
    }

    test("a combined upgrade drops the obsolete B-tree before rewriting the value column") {
        val index = uniqueIndex.copy(name = "combined_pair")
        val before = equalitySchema("combined", listOf(index.copy(type = IndexType.BTREE)), NeutralType.Text(4096))
        val after = equalitySchema("combined", listOf(index))
        val diff = DiffPlanner().plan(before, after, SchemaComparator().compare(before, after)).withTextAsJson("combined", "value")
        val migration = PostgresDiffDdlGenerator().generateUp(diff, DdlGenerationOptions())
        migration.isBlocked shouldBe false
        val sql = migration.statements.map { it.sql }
        sql.map { it.substringBefore(' ') } shouldBe listOf("DROP", "ALTER", "ALTER")
        sql[1].shouldContain("pg_catalog.to_jsonb")
        sql[2].shouldContain("EXCLUDE USING hash")
        connect().use { connection ->
            connection.executeAll(PostgresDdlGenerator().generate(before).statements.map { it.sql }.filter(String::isNotBlank))
            val seed = "left(string_agg(md5(n::text), '' ORDER BY n), 2600)"
            connection.executeAll(listOf("INSERT INTO combined SELECT 1, $seed FROM generate_series(1, 1200) AS n"))
            connection.executeAll(sql)
            val query = "SELECT jsonb_typeof(value), length(value #>> '{}') FROM combined"
            connection.createStatement().use { statement ->
                statement.executeQuery(query).use { rows ->
                    rows.next() shouldBe true
                    rows.getString(1) shouldBe "string"
                    rows.getInt(2) shouldBe 2600
                }
            }
        }
    }
})

private val lookupIndex = IndexDefinition(
    name = "lookup_pair", columns = listOf(IndexColumn("tenant_id"), IndexColumn("value")), type = IndexType.EQUALITY,
)
private val uniqueIndex = lookupIndex.copy(name = "unique_pair", unique = true)

private fun equalitySchema(table: String, indexes: List<IndexDefinition>, valueType: NeutralType = NeutralType.Json): SchemaDefinition =
    SchemaDefinition(
        name = "repro", version = "1.0.0",
        tables = mapOf(
            table to TableDefinition(
                columns = linkedMapOf(
                    "tenant_id" to ColumnDefinition(NeutralType.Integer),
                    "value" to ColumnDefinition(valueType),
                ),
                indices = indexes,
            ),
        ),
    )

private fun Connection.executeAll(statements: List<String>) =
    createStatement().use { statement -> statements.forEach { statement.execute(it) } }

private fun Connection.putString(tenant: Int, value: String?) {
    prepareStatement("INSERT INTO upgraded VALUES (?, pg_catalog.to_jsonb(?::text))").use { insert ->
        insert.setInt(1, tenant)
        insert.setString(2, value)
        insert.executeUpdate()
    }
}

private fun nativeCollision(connection: Connection): Pair<String, String> {
    val query = """
        WITH hashed AS (
            SELECT n, pg_catalog.jsonb_hash(JSON_ARRAY(1, to_jsonb(n::text) NULL ON NULL RETURNING jsonb)) AS hash
            FROM generate_series(1, 200000) AS n
        )
        SELECT min(n), max(n) FROM hashed GROUP BY hash HAVING min(n) <> max(n) LIMIT 1
    """.trimIndent()
    return connection.createStatement().use { statement ->
        statement.executeQuery(query).use { rows ->
            rows.next() shouldBe true
            rows.getString(1) to rows.getString(2)
        }
    }
}

private fun verifyConcurrentDuplicate(owner: Connection, contender: Connection) {
    val backend = contender.createStatement().use { statement ->
        statement.executeQuery("SELECT pg_backend_pid()").use { rows -> rows.next(); rows.getInt(1) }
    }
    contender.executeAll(listOf("SET statement_timeout = '10s'"))
    owner.autoCommit = false
    owner.putString(93, "concurrent value")
    Executors.newSingleThreadExecutor().use { executor ->
        val second = executor.submit<String> {
            shouldThrow<SQLException> { contender.putString(93, "concurrent value") }.sqlState
        }
        try {
            awaitBlockedBackend(owner, backend)
        } finally {
            owner.commit()
        }
        second.get(5, TimeUnit.SECONDS) shouldBe "23P01"
    }
}

private fun awaitBlockedBackend(connection: Connection, backend: Int) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    connection.createStatement().use { statement ->
        while (System.nanoTime() < deadline) {
            val waiting = statement.executeQuery("SELECT cardinality(pg_blocking_pids($backend)) > 0").use { rows ->
                rows.next() && rows.getBoolean(1)
            }
            if (waiting) return
            Thread.sleep(20)
        }
    }
    error("The second insertion did not wait for the first transaction")
}
