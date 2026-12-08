package dev.dmigrate.cli

import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.parse
import com.github.ajalt.clikt.core.subcommands
import dev.dmigrate.cli.commands.SchemaCommand
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.io.path.exists
import kotlin.io.path.createTempDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText

class CliUnknownSchemaKeysTest : FunSpec({
    beforeSpec { registerDrivers() }

    fun run(vararg args: String): Int = try {
        DMigrate().subcommands(SchemaCommand()).parse(args.toList())
        0
    } catch (e: ProgramResult) {
        e.statusCode
    }

    val clean = """
        name: demo
        schema_format: "1.0"
        version: "1.0.0"
        tables:
          item:
            columns:
              id: { type: uuid, required: true }
              label: { type: text, max_length: 10 }
            primary_key: [id]
    """.trimIndent()
    val unknown = clean.replace("max_length: 10", "max_length: 10, future_column_option: true") +
        "\n    future_table_option: {anything: 1}\nfuture_top_level_key: 1\n"
    val unknownPaths = listOf(
        "tables.item.columns.label.future_column_option",
        "tables.item.future_table_option",
        "future_top_level_key",
    )

    test("validate reports every unknown key and strict mode returns exit 3") {
        val source = createTempDirectory("d-migrate-cli").resolve("schema.yaml").apply { writeText(unknown) }
        val errors = ByteArrayOutputStream()
        val previous = System.err
        PrintStream(errors).use { capture ->
            System.setErr(capture)
            try {
                run("schema", "validate", "--source", source.toString()) shouldBe 0
                unknownPaths.forEach { errors.toString() shouldContain it }
                errors.reset()
                run("schema", "validate", "--strict", "--source", source.toString()) shouldBe 3
                unknownPaths.forEach { errors.toString() shouldContain it }
            } finally {
                System.setErr(previous)
            }
        }
        source.writeText(clean)
        run("schema", "validate", "--strict", "--source", source.toString()) shouldBe 0
    }

    test("generate writes unknown keys into the report and strict mode prevents SQL output") {
        val dir = createTempDirectory("d-migrate-cli")
        val source = dir.resolve("schema.yaml").apply { writeText(unknown) }
        val sql = dir.resolve("out.sql")
        val report = dir.resolve("out.report.yaml")
        val args = arrayOf(
            "schema", "generate", "--source", source.toString(), "--target", "postgresql",
            "--output", sql.toString(), "--report", report.toString(),
        )
        run(*args, "--strict") shouldBe 3
        sql.exists() shouldBe false
        run(*args) shouldBe 0
        val reportText = report.readText()
        reportText shouldContain "warnings: 3"
        unknownPaths.forEach { reportText shouldContain it }
        reportText shouldNotContain "future_table_option.anything"
    }

    test("migrate reports unknown keys on both operands even for a no-op") {
        val dir = createTempDirectory("d-migrate-cli")
        val source = dir.resolve("desired.yaml").apply { writeText(unknown) }
        val target = dir.resolve("current.json").apply {
            writeText("""{"name":"demo","version":"1.0.0","tables":{"item":{"columns":{"id":{"type":"uuid",
                "required":true},"label":{"type":"text","max_length":10}},"primary_key":["id"]}},"future_json":true}""")
        }
        val sql = dir.resolve("out.sql")
        val report = dir.resolve("out.yaml")
        val args = arrayOf(
            "schema", "migrate", "--source", source.toString(), "--target", "file:$target",
            "--dialect", "postgresql", "--output", sql.toString(), "--report", report.toString(),
            "--report-format", "yaml",
        )
        run(*args, "--strict") shouldBe 3
        sql.exists() shouldBe false
        report.readText() shouldContain "severity: ERROR"

        run(*args) shouldBe 0
        val reportText = report.readText()
        reportText shouldContain "status: no_op"
        reportText shouldContain "severity: WARNING"
        unknownPaths.forEach { reportText shouldContain "source: Unknown schema key at $it" }
        reportText shouldContain "target: Unknown schema key at future_json"
    }
})
