package dev.dmigrate.cli.commands

import dev.dmigrate.core.validation.ValidationResult
import dev.dmigrate.format.UNKNOWN_SCHEMA_KEY

internal fun schemaKeyDiagnostics(
    source: ResolvedSchemaOperand,
    target: ResolvedSchemaOperand,
): List<SchemaMigrateDiagnosticView> =
    source.validation.schemaKeyDiagnostics("source") + target.validation.schemaKeyDiagnostics("target")

private fun ValidationResult.schemaKeyDiagnostics(operand: String): List<SchemaMigrateDiagnosticView> =
    warnings.filter { it.code == UNKNOWN_SCHEMA_KEY }.map {
        SchemaMigrateDiagnosticView(it.code, "WARNING", "$operand: ${it.message}", null)
    } + errors.filter { it.code == UNKNOWN_SCHEMA_KEY }.map {
        SchemaMigrateDiagnosticView(it.code, "ERROR", "$operand: ${it.message}", null)
    }
