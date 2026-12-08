package dev.dmigrate.cli

import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.parse
import com.github.ajalt.clikt.core.subcommands
import dev.dmigrate.cli.commands.SchemaCommand
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.io.path.createTempDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText

class CliPostgresForeignKeyActionsTest : FunSpec({
    val parent = """
        name: demo
        schema_format: "1.0"
        version: "1.0.0"
        tables:
          parent:
            columns:
              id: { required: true, type: uuid }
            primary_key: [id]
    """.trimIndent()
    val child = """

          child:
            columns:
              id: { required: true, type: uuid }
              parent_id: { type: uuid }
            primary_key: [id]
    """.trimIndent().prependIndent("  ")
    val constraint = """

            constraints:
              - name: fk_child_parent
                type: foreign_key
                columns: [parent_id]
                references: { table: parent, columns: [id], on_delete: restrict, on_update: set_null }
    """.trimIndent().prependIndent("    ")

    for ((description, currentSchema) in listOf(
        "CREATE TABLE" to parent,
        "ALTER TABLE" to "$parent\n$child",
    )) {
        test("PostgreSQL migrate preserves both foreign key actions in $description") {
            val dir = createTempDirectory("d-migrate-cli")
            val current = dir.resolve("current.yaml").apply { writeText(currentSchema) }
            val desired = dir.resolve("desired.yaml").apply { writeText("$parent\n$child\n$constraint\n") }
            val sql = dir.resolve("out.sql")
            val args = listOf(
                "schema", "migrate", "--source", desired.toString(), "--target", "file:$current",
                "--dialect", "postgresql", "--output", sql.toString(),
            )
            val exit = try {
                DMigrate().subcommands(SchemaCommand()).parse(args)
                0
            } catch (e: ProgramResult) {
                e.statusCode
            }

            exit shouldBe 0
            val ddl = sql.readText()
            ddl shouldContain "$description \"child\""
            ddl shouldContain """REFERENCES "parent"("id") ON DELETE RESTRICT ON UPDATE SET NULL"""
        }
    }
})
