package dev.dmigrate.driver.oracle

import dev.dmigrate.core.model.ConstraintDefinition
import dev.dmigrate.core.model.ConstraintType
import dev.dmigrate.driver.DatabaseDialect
import dev.dmigrate.driver.ManualActionRequired
import dev.dmigrate.driver.RawSqlExpressionPortability
import dev.dmigrate.driver.ViewQueryTokenType
import dev.dmigrate.driver.ViewQueryTokenizer

/** Oracle CHECK constraints cannot use a LOB column directly as a comparison operand. */
internal object OracleLobCheckSupport {
    fun refusal(table: String, constraint: ConstraintDefinition, lobColumns: Set<String>): ManualActionRequired? {
        if (constraint.type != ConstraintType.CHECK || lobColumns.isEmpty()) return null
        val expression = constraint.expression ?: return null
        val column = directComparisonColumn(expression, lobColumns) ?: return null
        // Keep the existing raw-SQL diagnostic for expressions from other dialects.
        if (!RawSqlExpressionPortability.assess(expression, DatabaseDialect.ORACLE).portable) return null
        return ManualActionRequired(
            code = "E057",
            objectType = "constraint",
            objectName = constraint.name,
            reason = "CHECK constraint '${constraint.name}' on '$table' directly compares LOB column '$column', " +
                "which Oracle rejects (ORA-22848).",
            hint = "Use a bounded text type if the data fits, or enforce the comparison separately.",
        )
    }

    private fun directComparisonColumn(expression: String, lobColumns: Set<String>): String? {
        val tokens = ViewQueryTokenizer.tokenizeWithoutComments(expression)
            .filterNot { it.type == ViewQueryTokenType.WS }
        for ((index, token) in tokens.withIndex()) {
            if (token.type != ViewQueryTokenType.WORD) continue
            val column = if (token.text.startsWith('"')) {
                token.text.removeSurrounding("\"").takeIf { it in lobColumns }
            } else {
                lobColumns.firstOrNull { it.equals(token.text, ignoreCase = true) }
            } ?: continue
            val before = tokens.getOrNull(index - 1)?.text
            val after = tokens.getOrNull(index + 1)?.text
            val afterNot = if (after.equals("NOT", ignoreCase = true)) tokens.getOrNull(index + 2)?.text else after
            if (before in comparisonSymbols || after in comparisonSymbols || afterNot?.uppercase() in comparisonWords) {
                return column
            }
        }
        return null
    }

    private val comparisonSymbols = setOf("=", "<", ">", "!")
    private val comparisonWords = setOf("IN", "BETWEEN")
}
