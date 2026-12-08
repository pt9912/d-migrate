package dev.dmigrate.format

import dev.dmigrate.format.json.JsonSchemaCodec
import dev.dmigrate.format.yaml.YamlSchemaCodec
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class SchemaKeyDiagnosticsTest : FunSpec({
    test("JSON diagnostics distinguish arbitrary object names, records and array elements") {
        val json = """
            {
              "name": "demo",
              "version": "1.0.0",
              "tables": {
                "sales.item": {
                  "columns": {"item_id": {"type": "uuid"}},
                  "indices": [{
                    "columns": [{"expression": "lower(label)", "directoin": "asc"}]
                  }],
                  "constraints": [{
                    "name": "fk_item",
                    "type": "foreign_key",
                    "columns": ["item_id"],
                    "references": {"table": "parent", "columns": ["id"], "on_deleet": "restrict"}
                  }],
                  "future_option": {"child": true}
                }
              },
              "views": {
                "shown_items": {
                  "dependencies": {"columns": {"sales.item": ["item_id"]}}
                }
              }
            }
        """.trimIndent()
        val codec = JsonSchemaCodec()
        val read = codec.readWithDiagnostics(json.byteInputStream())

        read.schema shouldBe codec.read(json.byteInputStream())
        read.unknownKeyPaths shouldBe listOf(
            """tables["sales.item"].constraints[0].references.on_deleet""",
            """tables["sales.item"].future_option""",
            """tables["sales.item"].indices[0].columns[0].directoin""",
        )
    }

    test("YAML diagnostics follow the active parser branch and preserve the decoded schema") {
        val yaml = """
            name: demo
            version: "1.0.0"
            tables:
              item:
                columns:
                  item_id:
                    type: identifier
                    auto_increment: true
                  label:
                    type: text
                    max_length: 10
                    generation:
                      type: computed
                      expression: "lower('TEXT')"
                      stored: true
                      sequence_name: unused
        """.trimIndent()
        val codec = YamlSchemaCodec()
        val read = codec.readWithDiagnostics(yaml.byteInputStream())

        read.schema shouldBe codec.read(yaml.byteInputStream())
        read.unknownKeyPaths shouldBe listOf("tables.item.columns.label.generation.sequence_name")
        val cleanYaml = yaml.lineSequence().filterNot { "sequence_name:" in it }.joinToString("\n")
        codec.readWithDiagnostics(cleanYaml.byteInputStream()).unknownKeyPaths shouldBe emptyList()
    }
})
