package dev.dmigrate.driver.postgresql

import dev.dmigrate.core.model.ColumnDefinition
import dev.dmigrate.core.model.ConstraintDefinition
import dev.dmigrate.core.model.ConstraintType
import dev.dmigrate.core.model.CustomTypeDefinition
import dev.dmigrate.driver.renderKey
import dev.dmigrate.core.model.IndexDefinition
import dev.dmigrate.core.model.IndexType
import dev.dmigrate.core.model.NeutralType
import dev.dmigrate.core.model.ReferentialAction
import dev.dmigrate.core.model.SequenceDefinition
import dev.dmigrate.core.model.ViewDefinition
import dev.dmigrate.driver.DatabaseDialect
import dev.dmigrate.driver.PostgresServerVersion
import dev.dmigrate.driver.ReferentialActions
import dev.dmigrate.driver.SqlIdentifiers
import dev.dmigrate.driver.metadata.ComputedColumnClause
import dev.dmigrate.driver.metadata.EnumValueCheck
import dev.dmigrate.driver.metadata.NamedUniqueConstraints

/**
 * Stateless SQL fragment builders for the PostgreSQL diff renderer.
 * Owns identifier quoting, column-line composition, constraint
 * rendering, index/view/enum SQL templates, and the safe-implicit-
 * cast allow-list. Kept separate from the operation dispatch so the
 * dispatcher (`PostgresDiffDdlGenerator`) and per-category renderers
 * stay below Detekt's `TooManyFunctions` threshold.
 */
internal class PostgresDiffSqlBuilders(private val typeMapper: PostgresTypeMapper) {

    fun quote(name: String): String = SqlIdentifiers.quoteIdentifier(name, DatabaseDialect.POSTGRESQL)

    fun columnLine(name: String, col: ColumnDefinition, serverVersion: PostgresServerVersion? = null): String {
        // Dieselbe Form wie im generate-Pfad: eine berechnete Spalte traegt
        // weder NOT NULL noch DEFAULT noch UNIQUE. Die Speicherform haengt an
        // der Serverversion (siehe PostgresComputedStorage).
        ComputedColumnClause.of(col)?.let { computed ->
            return listOf(
                quote(name),
                typeMapper.toSql(col.type),
                ComputedColumnClause.clause(computed, PostgresComputedStorage.suffix(computed, serverVersion)),
            ).joinToString(" ")
        }
        // Enum-Degradations-Slice (AP2): a `refType` enum references its native
        // PostgreSQL type (created by the CreateCustomType op → `CREATE TYPE … AS
        // ENUM`) instead of degrading to bare TEXT — mirrors the generate path
        // (PostgresColumnConstraintHelper). Only the type NAME is needed, so no
        // schema lookup.
        // Review F3: only take this fast path with no inline FK — otherwise fall
        // through to the generic body so the `REFERENCES …` clause is preserved
        // (the ENUM type degrades to TEXT there rather than dropping the FK).
        (col.type as? NeutralType.Enum)?.refType?.takeIf { col.references == null }?.let { refType ->
            val refParts = mutableListOf(quote(name), quote(refType))
            if (col.required) refParts += "NOT NULL"
            col.default?.let { refParts += "DEFAULT ${typeMapper.toDefaultSql(it, col.type)}" }
            if (NamedUniqueConstraints.rendersInline(col)) refParts += "UNIQUE"
            return refParts.joinToString(" ")
        }
        val parts = mutableListOf<String>()
        parts += quote(name)
        parts += typeMapper.toSql(col.type)
        if (col.required) parts += "NOT NULL"
        if (NamedUniqueConstraints.rendersInline(col)) parts += "UNIQUE"
        col.default?.let { parts += "DEFAULT ${typeMapper.toDefaultSql(it, col.type)}" }
        // Der Wertevorrat eines Inline-Enums wird durchgesetzt, wie ihn auch
        // `schema generate` schreibt. Ohne ihn traegt das Ziel den Vorrat
        // nirgends, und der Vergleich meldet nach jedem Lauf Drift.
        EnumValueCheck.inlineValues(col.type)?.let { parts += EnumValueCheck.clauseNamedIfSet(col.type, name, it, ::quote) }
        col.references?.let { ref ->
            val actions = referentialActionClauses(ref.onDelete, ref.onUpdate)
            parts += "REFERENCES ${quote(ref.table)}(${quote(ref.column)})$actions"
        }
        return parts.joinToString(" ")
    }

    fun constraintLine(c: ConstraintDefinition): String? = when (c.type) {
        ConstraintType.UNIQUE -> {
            val cols = c.columns?.joinToString(", ") { quote(it) } ?: return null
            "CONSTRAINT ${quote(c.name)} UNIQUE ($cols)"
        }
        ConstraintType.FOREIGN_KEY -> {
            val cols = c.columns?.joinToString(", ") { quote(it) } ?: return null
            val ref = c.references ?: return null
            val refCols = ref.columns.joinToString(", ") { quote(it) }
            val actions = referentialActionClauses(ref.onDelete, ref.onUpdate)
            "CONSTRAINT ${quote(c.name)} FOREIGN KEY ($cols) REFERENCES ${quote(ref.table)}($refCols)$actions"
        }
        // F.5 Sub-Slice B (2026-05-19): PostgreSQL native CHECK
        // rendering. The expression is interpolated as-is — see the
        // `expression` field doc in ConstraintDefinition: trusted
        // input authored by the schema owner, sanitisation is out
        // of scope at the renderer.
        ConstraintType.CHECK -> {
            val expression = c.expression?.takeIf { it.isNotBlank() } ?: return null
            "CONSTRAINT ${quote(c.name)} CHECK ($expression)"
        }
        // F.5 Sub-Slice B: PostgreSQL native EXCLUDE rendering. The
        // expression carries the element list (`col WITH op, …`); the
        // renderer wraps it with the standard `USING gist (…)` form.
        // Custom operator classes and WHERE predicates are §3.2
        // out-of-scope for the first F.5 tranche — operators who
        // need them block (or embed them inline; behaviour is
        // pinned by Sub-Slice F's tests once the reversibility
        // contract lands).
        ConstraintType.EXCLUDE -> {
            val expression = c.expression?.takeIf { it.isNotBlank() } ?: return null
            "CONSTRAINT ${quote(c.name)} EXCLUDE USING gist ($expression)"
        }
    }

    /**
     * `null`, wenn es nichts auszufuehren gibt — ein FULLTEXT-Index ohne die
     * `tsvector`-Spalte, ueber der er entstuende. Der Aufrufer bucht die
     * Operation dann als erledigt und legt die Begruendung in die Diagnosen;
     * ein SQL-Kommentar an dieser Stelle ginge als Anweisung an die Datenbank.
     */
    fun createIndexSql(table: String, idx: IndexDefinition, concurrently: Boolean = false): String? {
        if (idx.type == IndexType.EQUALITY) {
            return PostgresEqualityIndex.createSql(quote(table), quote(effectiveIndexName(table, idx)), idx, ::quote, concurrently)
        }
        val unique = if (idx.unique) "UNIQUE " else ""
        val concurrent = if (concurrently) "CONCURRENTLY " else ""
        // ADR 0025: a neutral FULLTEXT index expands to a GiST index over the precomputed
        // `tsvector` column (recorded in fullTextVectorColumn); `columns` holds the human
        // source columns that MySQL/SQLite index. The caller's FULLTEXT guard resolves /
        // blocks the vector column, so it is normally present here.
        if (idx.type == IndexType.FULLTEXT) {
            val vec = idx.fullTextVectorColumn ?: return null
            // ADR 0025: restore the recorded access method, clamped to GIN/GiST.
            val method = pgFullTextAccessMethod(idx.fullTextAccessMethod).name
            return "CREATE ${unique}INDEX $concurrent${quote(effectiveIndexName(table, idx))} " +
                "ON ${quote(table)} USING $method (${quote(vec)});"
        }
        // VA3: der neutrale räumliche Index (SPATIAL) wird in PostGIS als GIST-
        // Zugriffsmethode emittiert (PostgreSQL kennt kein `USING SPATIAL`).
        val using = pgUsingClause(idx.type)
        val cols = idx.columns.joinToString(", ") { col ->
            col.renderKey(::quote) + (col.direction?.let { " ${it.name}" } ?: "")
        }
        val name = effectiveIndexName(table, idx)
        val includeClause = PostgresIndexClauses.include(idx, ::quote)
        val whereClause = idx.where?.let { " WHERE $it" } ?: ""
        return "CREATE ${unique}INDEX $concurrent${quote(name)} " +
            "ON ${quote(table)}$using ($cols)$includeClause$whereClause;"
    }

    /**
     * `DROP INDEX`, wahlweise nebenlaeufig und/oder nachsichtig.
     *
     * `IF EXISTS` braucht der Aufraeumschritt vor einem nebenlaeufigen
     * Anlegen: ein abgebrochener Lauf hinterlaesst einen ungueltigen Index
     * unter demselben Namen, und ohne das Aufraeumen scheiterte der naechste
     * Lauf daran. Auf einem nicht vorhandenen Index ist die Anweisung ein
     * `NOTICE` und sonst nichts (live gemessen).
     */
    fun dropIndexSql(
        table: String,
        idx: IndexDefinition,
        concurrently: Boolean = false,
        ifExists: Boolean = false,
    ): String {
        if (idx.type == IndexType.EQUALITY && idx.unique) {
            return "ALTER TABLE ${quote(table)} DROP CONSTRAINT ${quote(effectiveIndexName(table, idx))};"
        }
        val concurrent = if (concurrently) "CONCURRENTLY " else ""
        val lenient = if (ifExists) "IF EXISTS " else ""
        return "DROP INDEX $concurrent$lenient${quote(effectiveIndexName(table, idx))};"
    }

    /**
     * Single source of truth for the index name across CREATE/DROP
     * paths so the up-side `CREATE INDEX <name>` and the down-side
     * `DROP INDEX <name>` cannot drift if [anonIndexName] ever evolves.
     */
    fun effectiveIndexName(table: String, idx: IndexDefinition): String =
        idx.name ?: anonIndexName(table, idx)

    fun createEnumTypeSql(name: String, t: CustomTypeDefinition): String {
        val values = t.values?.joinToString(", ") { "'${it.replace("'", "''")}'" }.orEmpty()
        return "CREATE TYPE ${quote(name)} AS ENUM ($values);"
    }

    fun createSequenceSql(name: String, seq: SequenceDefinition): String =
        buildString {
            append("CREATE SEQUENCE ${quote(name)}")
            appendSequenceAttributes(seq)
            append(";")
        }

    fun alterSequenceSql(name: String, seq: SequenceDefinition): String =
        buildString {
            append("ALTER SEQUENCE ${quote(name)}")
            appendSequenceAttributes(seq)
            append(";")
        }

    fun createViewSql(name: String, v: ViewDefinition): String {
        val materialized = if (v.materialized) "MATERIALIZED " else ""
        return "CREATE ${materialized}VIEW ${quote(name)} AS ${v.query?.trimEnd(';')};"
    }

    fun replaceViewSql(name: String, v: ViewDefinition): String =
        "CREATE OR REPLACE VIEW ${quote(name)} AS ${v.query?.trimEnd(';')};"

    private fun referentialActionClauses(onDelete: ReferentialAction?, onUpdate: ReferentialAction?): String =
        buildString {
            onDelete?.let { append(" ON DELETE ").append(ReferentialActions.sql(it)) }
            onUpdate?.let { append(" ON UPDATE ").append(ReferentialActions.sql(it)) }
        }

    fun anonIndexName(table: String, idx: IndexDefinition): String =
        "${table}_${idx.keyLabels.joinToString("_")}_idx"

    fun toSql(type: NeutralType): String = typeMapper.toSql(type)

    fun toDefaultSql(default: dev.dmigrate.core.model.DefaultValue, type: NeutralType): String =
        typeMapper.toDefaultSql(default, type)

    private fun StringBuilder.appendSequenceAttributes(seq: SequenceDefinition) {
        append(" START WITH ${seq.start}")
        append(" INCREMENT BY ${seq.increment}")
        append(seq.minValue?.let { " MINVALUE $it" } ?: " NO MINVALUE")
        append(seq.maxValue?.let { " MAXVALUE $it" } ?: " NO MAXVALUE")
        append(if (seq.cycle) " CYCLE" else " NO CYCLE")
        seq.cache?.let { append(" CACHE $it") }
    }

    /**
     * Allow-list of implicit casts that PostgreSQL accepts without a
     * `USING` clause and without data loss. Anything else surfaces as
     * `DIALECT_UNSUPPORTED_OPERATION`.
     */
    fun isSafeImplicitCast(before: NeutralType, after: NeutralType): Boolean {
        if (before == after) return true
        return when {
            before is NeutralType.Text && after is NeutralType.Text -> {
                val b = before.maxLength
                val a = after.maxLength
                a == null || (b != null && a >= b)
            }
            before is NeutralType.SmallInt && after is NeutralType.Integer -> true
            before is NeutralType.SmallInt && after is NeutralType.BigInteger -> true
            before is NeutralType.Integer && after is NeutralType.BigInteger -> true
            // Issue #79: eine Erweiterung verliert keinen Wert, wenn weder Nachkomma-
            // (`scale`) noch Vorkommastellen (`precision - scale`) schrumpfen. PostgreSQL
            // castet `numeric(p,s)` auf `numeric(p',s')` ohne `USING`. Jede Verengung
            // bleibt beim Overlay: dort koennte ein Wert gerundet werden oder ueberlaufen.
            before is NeutralType.Decimal && after is NeutralType.Decimal ->
                after.scale >= before.scale &&
                    after.precision - after.scale >= before.precision - before.scale
            else -> false
        }
    }
}
