package dev.dmigrate.driver.postgresql

internal object PostgresEqualityIndexReader {
    private const val IDENTIFIER = """(?:"(?:[^"]|"")*"|[\p{L}_][\p{L}\p{M}\p{N}_$]*)"""
    private val key = Regex("""JSON_ARRAY\(($IDENTIFIER), ($IDENTIFIER) NULL ON NULL RETURNING jsonb\)""")

    fun columns(expression: String?, predicate: String?): List<String>? {
        val match = expression?.let(key::matchEntire) ?: return null
        val (scope, value) = match.destructured
        if (scope == value || predicate != "(($scope IS NOT NULL) AND ($value IS NOT NULL))") return null
        return listOf(scope, value).map { it.removeSurrounding("\"").replace("\"\"", "\"") }
    }
}
