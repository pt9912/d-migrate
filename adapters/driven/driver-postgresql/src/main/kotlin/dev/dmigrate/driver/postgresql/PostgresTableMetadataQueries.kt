package dev.dmigrate.driver.postgresql

import dev.dmigrate.core.model.IndexSortDirection
import dev.dmigrate.driver.metadata.JdbcOperations
import dev.dmigrate.driver.metadata.ConstraintProjection
import dev.dmigrate.driver.metadata.ForeignKeyProjection
import dev.dmigrate.driver.metadata.IndexProjection
import dev.dmigrate.driver.metadata.TableRef

internal object PostgresTableMetadataQueries {

    fun listTableRefs(session: JdbcOperations, schemaName: String): List<TableRef> {
        return session.queryList(
            """
            SELECT table_name, table_schema, table_type
            FROM information_schema.tables
            WHERE table_schema = ?
              AND table_type = 'BASE TABLE'
              -- 5a: Extension-eigene Tabellen ausschließen (z. B. PostGIS
              -- `spatial_ref_sys`). Sie liegen zwar im User-Schema, gehören
              -- aber der Extension (pg_depend.deptype = 'e') und würden sonst
              -- als User-Tabellen reverse-engineered + im Ziel-DDL kollidieren.
              AND NOT EXISTS (
                SELECT 1 FROM pg_depend d
                WHERE d.deptype = 'e'
                  AND d.objid = to_regclass(quote_ident(table_schema) || '.' || quote_ident(table_name))::oid
              )
              -- AP2 (ADR 0019): Partitionskinder NICHT als Top-Level-Tabelle führen.
              -- Sie werden ausschließlich unter ihrem Parent erfasst
              -- (readPostgresPartitioning → listPartitionChildren); sonst emittiert
              -- Generate den Kind-Namen doppelt (CREATE TABLE … PARTITION OF + plain)
              -- → `relation already exists`, und der Transfer dupliziert die Zeilen.
              AND NOT EXISTS (
                SELECT 1 FROM pg_class pc
                WHERE pc.oid = to_regclass(quote_ident(table_schema) || '.' || quote_ident(table_name))::oid
                  AND pc.relispartition
              )
            ORDER BY table_name
            """.trimIndent(), schemaName,
        ).map { row ->
            TableRef(
                name = row["table_name"] as String,
                schema = row["table_schema"] as? String,
                type = row["table_type"] as? String ?: "BASE TABLE",
            )
        }
    }

    fun listColumns(session: JdbcOperations, schemaName: String, table: String): List<Map<String, Any?>> {
        return session.queryList(
            """
            SELECT column_name, data_type, udt_name, udt_schema, is_nullable,
                   -- `domain_name`/`domain_schema` benennen die Domain einer Domain-Spalte; `data_type` und
                   -- `udt_name` tragen dort deren Basistyp (bei einer Domain ueber einer Domain den inneren Namen).
                   domain_schema, domain_name,
                   column_default, ordinal_position,
                   character_maximum_length, numeric_precision, numeric_scale,
                   is_identity, identity_generation,
                   is_generated, generation_expression,
                   pg_get_serial_sequence(format('%I.%I', table_schema, table_name), column_name)
                       AS generated_sequence_name,
                   -- `information_schema.is_generated` meldet fuer die
                   -- gespeicherte UND die virtuelle Form `ALWAYS` (gegen 18.6
                   -- gemessen) — sie unterscheidet die beiden also nicht. Nur
                   -- `pg_attribute.attgenerated` tut es: `s` gespeichert,
                   -- `v` virtuell (ab PostgreSQL 18), leer sonst.
                   (SELECT a.attgenerated
                      FROM pg_attribute a
                      JOIN pg_class rel ON rel.oid = a.attrelid
                      JOIN pg_namespace ns ON ns.oid = rel.relnamespace
                     WHERE ns.nspname = c.table_schema
                       AND rel.relname = c.table_name
                       AND a.attname = c.column_name) AS generated_kind,
                   -- `is_nullable` rechnet das NOT NULL einer Domain in die Spalte ein; das
                   -- gehoert der Domain (Issue #59). Die Spalte selbst sagt nur `attnotnull`.
                   (SELECT a.attnotnull
                      FROM pg_attribute a
                      JOIN pg_class rel ON rel.oid = a.attrelid
                      JOIN pg_namespace ns ON ns.oid = rel.relnamespace
                     WHERE ns.nspname = c.table_schema
                       AND rel.relname = c.table_name
                       AND a.attname = c.column_name) AS column_not_null
            FROM information_schema.columns c
            WHERE table_schema = ? AND table_name = ?
            ORDER BY ordinal_position
            """.trimIndent(), schemaName, table,
        )
    }

    /** Subtyp und SRID einer PostGIS-Spalte, aus der Registriersicht gelesen. */
    data class PostgisColumn(val column: String, val subtype: String?, val srid: Int?)

    /**
     * Was die PostGIS-Registriersichten zu einer Tabelle sagen — oder dass sie
     * gar nicht erreichbar sind.
     *
     * Der Unterschied traegt eine Meldung: liegt PostGIS in einem eigenen
     * Schema, das **nicht** im `search_path` steht, loesen `geometry_columns`
     * und `geography_columns` nicht auf, und jede PostGIS-Spalte kommt ohne
     * Subtyp und ohne SRID zurueck. Eine leere Liste sah frueher genauso aus
     * wie „diese Tabelle hat keine Geometriespalte" — der Grund war an der
     * Abfrage bekannt und ging dort verloren.
     *
     * **Beide Sichten gehoeren derselben Extension** und entstehen mit ihr;
     * sie sind deshalb gemeinsam erreichbar oder gemeinsam nicht. Der Scan
     * fuehrt trotzdem beide Proben, statt von der einen auf die andere zu
     * schliessen.
     */
    data class PostgisColumnsScan(val reachable: Boolean, val columns: Map<String, PostgisColumn>)

    /**
     * VA2 (Spatial): PostGIS-Spalten der Tabelle mit Subtyp + SRID aus den
     * Registriersichten. Der `to_regclass`-Guard vermeidet das Werfen (das die
     * Lese-Transaktion abbraeche), wenn PostGIS/die Sicht fehlt — und meldet
     * die Unerreichbarkeit statt sie zu verschweigen.
     *
     * `geometry_columns` fuehrt den Subtyp gross (`POINT`),
     * `geography_columns` gemischt (`Point`); beide Schreibweisen faltet
     * [dev.dmigrate.core.model.GeometryType.of]. `geography` **ohne**
     * Typmodifikator steht dort mit SRID `0` und Subtyp `Geometry`
     * (gemessen an PostGIS 3.6) — dieselbe Form, die eine `geometry`-Spalte
     * ohne Modifikator traegt.
     */
    fun listPostgisColumns(session: JdbcOperations, schemaName: String, table: String): PostgisColumnsScan {
        val views = session.queryList(
            "SELECT to_regclass('geometry_columns') AS geom, to_regclass('geography_columns') AS geog",
        ).firstOrNull()
        val reachable = views?.get("geom") != null && views["geog"] != null
        if (!reachable) return PostgisColumnsScan(reachable = false, columns = emptyMap())
        val rows = session.queryList(
            """
            SELECT f_geometry_column AS postgis_column, type, srid
            FROM geometry_columns
            WHERE f_table_schema = ? AND f_table_name = ?
            UNION ALL
            SELECT f_geography_column AS postgis_column, type, srid
            FROM geography_columns
            WHERE f_table_schema = ? AND f_table_name = ?
            """.trimIndent(), schemaName, table, schemaName, table,
        )
        return PostgisColumnsScan(
            reachable = true,
            columns = rows.mapNotNull { row ->
                val name = row["postgis_column"] as? String ?: return@mapNotNull null
                name to PostgisColumn(
                    column = name,
                    subtype = row["type"] as? String,
                    // srid 0 heisst „kein Bezugssystem"; im Modell ist das `null`.
                    srid = (row["srid"] as? Number)?.toInt()?.takeIf { it != 0 },
                )
            }.toMap(),
        )
    }

    /**
     * Das Schema, in dem die PostGIS-Extension liegt — oder `null`, wenn sie
     * nicht installiert ist.
     *
     * Daran haengt die Frage, ob ein benutzerdefinierter Typ namens `geometry`
     * oder `geography` wirklich PostGIS gehoert: `information_schema.columns`
     * fuehrt mit `udt_schema` das Schema des Typs, und ein Anwendertyp
     * gleichen Namens in einem anderen Schema ist kein PostGIS-Typ. Ueber den
     * Namen allein liesse er sich nicht unterscheiden.
     */
    fun postgisSchema(session: JdbcOperations): String? =
        session.queryList(
            """
            SELECT n.nspname AS schema_name
            FROM pg_extension e
            JOIN pg_namespace n ON n.oid = e.extnamespace
            WHERE e.extname = 'postgis'
            """.trimIndent(),
        ).firstOrNull()?.get("schema_name") as? String

    fun listPrimaryKeyColumns(session: JdbcOperations, schemaName: String, table: String): List<String> {
        return session.queryList(
            """
            SELECT a.attname AS column_name
            FROM pg_constraint c
            JOIN pg_class t ON t.oid = c.conrelid
            JOIN pg_namespace n ON n.oid = t.relnamespace
            CROSS JOIN LATERAL unnest(c.conkey) WITH ORDINALITY AS pos(attnum, n)
            JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum = pos.attnum
            WHERE c.contype = 'p'
              AND n.nspname = ? AND t.relname = ?
            ORDER BY pos.n
            """.trimIndent(), schemaName, table,
        ).map { it["column_name"] as String }
    }

    fun listForeignKeys(session: JdbcOperations, schemaName: String, table: String): List<ForeignKeyProjection> {
        val rows = session.queryList(
            """
            SELECT c.conname AS constraint_name,
                   array_agg(sa.attname ORDER BY pos.n) AS columns,
                   tf.relname AS referenced_table,
                   array_agg(ta.attname ORDER BY pos.n) AS referenced_columns,
                   c.confdeltype, c.confupdtype
            FROM pg_constraint c
            JOIN pg_class sf ON sf.oid = c.conrelid
            JOIN pg_class tf ON tf.oid = c.confrelid
            JOIN pg_namespace n ON n.oid = sf.relnamespace
            CROSS JOIN LATERAL unnest(c.conkey, c.confkey) WITH ORDINALITY AS pos(src_attnum, tgt_attnum, n)
            JOIN pg_attribute sa ON sa.attrelid = sf.oid AND sa.attnum = pos.src_attnum
            JOIN pg_attribute ta ON ta.attrelid = tf.oid AND ta.attnum = pos.tgt_attnum
            WHERE c.contype = 'f'
              AND n.nspname = ? AND sf.relname = ?
            GROUP BY c.conname, tf.relname, c.confdeltype, c.confupdtype
            ORDER BY c.conname
            """.trimIndent(), schemaName, table,
        )
        return rows.map { row ->
            ForeignKeyProjection(
                name = row["constraint_name"] as String,
                columns = parseArrayColumn(row["columns"]),
                referencedTable = row["referenced_table"] as String,
                referencedColumns = parseArrayColumn(row["referenced_columns"]),
                onDelete = mapPgAction(row["confdeltype"] as? String),
                onUpdate = mapPgAction(row["confupdtype"] as? String),
            )
        }
    }

    fun listUniqueConstraintColumns(
        session: JdbcOperations,
        schemaName: String,
        table: String,
    ): Map<String, List<String>> {
        val rows = session.queryList(
            """
            SELECT c.conname AS constraint_name,
                   a.attname AS column_name
            FROM pg_constraint c
            JOIN pg_class t ON t.oid = c.conrelid
            JOIN pg_namespace n ON n.oid = t.relnamespace
            CROSS JOIN LATERAL unnest(c.conkey) WITH ORDINALITY AS pos(attnum, n)
            JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum = pos.attnum
            WHERE c.contype = 'u'
              AND n.nspname = ? AND t.relname = ?
            ORDER BY c.conname, pos.n
            """.trimIndent(), schemaName, table,
        )
        return rows.groupBy { it["constraint_name"] as String }
            .mapValues { (_, value) -> value.map { it["column_name"] as String } }
    }

    fun listCheckConstraints(session: JdbcOperations, schemaName: String, table: String): List<ConstraintProjection> {
        return session.queryList(
            """
            -- Ueber `pg_constraint.conrelid`, nicht ueber information_schema:
            -- `check_constraints` fuehrt keine Tabelle, und ein CHECK-Name ist
            -- nur je Tabelle eindeutig. Der Join ueber den Namen gab jeder
            -- Tabelle die Ausdruecke aller gleichnamigen CHECKs im Schema
            -- (Issue #77). Der Text ist derselbe wie `check_clause`:
            -- `pg_get_expr` ueber `conbin`, ohne `CHECK` und ohne die
            -- aeussere Klammer, die `pg_get_constraintdef` zusaetzlich setzt.
            -- NOT-NULL-Constraints (PG 18: `contype = 'n'`) fallen ueber
            -- `contype = 'c'` heraus.
            SELECT c.conname AS constraint_name,
                   pg_get_expr(c.conbin, c.conrelid) AS check_clause
            FROM pg_constraint c
            JOIN pg_class t ON t.oid = c.conrelid
            JOIN pg_namespace n ON n.oid = t.relnamespace
            WHERE c.contype = 'c'
              AND n.nspname = ? AND t.relname = ?
            ORDER BY c.conname
            """.trimIndent(), schemaName, table,
        ).map { row ->
            ConstraintProjection(
                name = row["constraint_name"] as String,
                type = "CHECK",
                expression = row["check_clause"] as? String,
            )
        }
    }

    fun listIndices(session: JdbcOperations, schemaName: String, table: String): List<IndexProjection> {
        return session.queryList(
            """
            SELECT i.relname AS index_name,
                   -- `indkey` fuehrt seit PostgreSQL 11 ALLE Attribute des Index,
                   -- Schluessel- und eingeschlossene. Getrennt werden sie erst
                   -- ueber `indnkeyatts`: die ersten so vielen sind der Schluessel,
                   -- der Rest ist INCLUDE. Ohne den Schnitt kaeme ein
                   -- `(a) INCLUDE (b)` als zusammengesetzter Index `(a, b)`
                   -- zurueck -- bei `unique` mit anderer Aussage darueber, welche
                   -- Zeilen erlaubt sind.
                   -- `indkey` traegt fuer eine AUSDRUCKS-Position eine 0, zu der
                   -- es keine Spalte gibt. Ueber einen INNER JOIN fiel eine solche
                   -- Position still weg -- und ein Index, dessen Schluessel NUR
                   -- ein Ausdruck ist, faellt ganz weg. Der
                   -- Ausdruckstext steht in `pg_get_indexdef` je Position.
                   array_agg(
                       COALESCE(a.attname, pg_get_indexdef(ix.indexrelid, k.n::int, true))
                       ORDER BY k.n
                   ) FILTER (WHERE k.n <= ix.indnkeyatts) AS columns,
                   array_agg(
                       CASE WHEN a.attname IS NULL THEN 'y' ELSE 'n' END ORDER BY k.n
                   ) FILTER (WHERE k.n <= ix.indnkeyatts) AS expression_flags,
                   array_agg(
                       COALESCE(a.attname, pg_get_indexdef(ix.indexrelid, k.n::int, true))
                       ORDER BY k.n
                   ) FILTER (WHERE k.n > ix.indnkeyatts) AS include_columns,
                   array_agg(
                       CASE WHEN (ix.indoption[k.n - 1] & 1) = 1 THEN 'DESC' ELSE NULL END
                       ORDER BY k.n
                   ) FILTER (WHERE k.n <= ix.indnkeyatts) AS directions,
                   ix.indisunique AS is_unique,
                   am.amname AS index_type,
                   pg_get_expr(ix.indpred, ix.indrelid) AS predicate,
                   c.contype::text AS constraint_type,
                   CASE WHEN am.amname = 'hash' AND ix.indnkeyatts = 1 AND ix.indnatts = 1
                         AND ix.indisvalid AND NOT ix.indisunique
                         AND ix.indclass[0] = (
                             SELECT opc.oid FROM pg_opclass opc
                             WHERE opc.opcmethod = am.oid AND opc.opcname = 'jsonb_ops'
                               AND opc.opcnamespace = 'pg_catalog'::regnamespace
                         )
                         AND (c.oid IS NULL OR (NOT c.condeferrable AND
                             c.conexclop[1] = 'pg_catalog.=(jsonb,jsonb)'::regoperator))
                     THEN pg_get_expr(ix.indexprs, ix.indrelid)
                   END AS equality_key
            FROM pg_index ix
            JOIN pg_class t ON t.oid = ix.indrelid
            JOIN pg_class i ON i.oid = ix.indexrelid
            JOIN pg_namespace n ON n.oid = t.relnamespace
            JOIN pg_am am ON am.oid = i.relam
            LEFT JOIN pg_constraint c ON c.conindid = ix.indexrelid AND c.contype IN ('u', 'x')
            CROSS JOIN LATERAL unnest(ix.indkey) WITH ORDINALITY AS k(attnum, n)
            LEFT JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum = k.attnum AND k.attnum <> 0
            WHERE n.nspname = ? AND t.relname = ?
              AND NOT ix.indisprimary
              AND (c.oid IS NULL OR (c.contype = 'x' AND am.amname = 'hash'))
            GROUP BY i.relname, ix.indisunique, am.oid, am.amname, ix.indpred, ix.indrelid, ix.indnkeyatts,
                     ix.indnatts, ix.indisvalid, ix.indclass, ix.indexprs, c.oid, c.contype, c.condeferrable, c.conexclop
            ORDER BY i.relname
            """.trimIndent(), schemaName, table,
        ).mapNotNull { row ->
            val predicate = row["predicate"] as? String
            val constraint = row["constraint_type"] as? String
            val equalityColumns = PostgresEqualityIndexReader.columns(row["equality_key"] as? String, predicate)
            if (equalityColumns != null) {
                return@mapNotNull IndexProjection(
                    name = row["index_name"] as String,
                    columns = equalityColumns,
                    isUnique = constraint == "x",
                    type = "equality",
                )
            }
            if (constraint != null) return@mapNotNull null
            IndexProjection(
                name = row["index_name"] as String,
                columns = parseArrayColumn(row["columns"]),
                isUnique = row["is_unique"] as Boolean,
                type = row["index_type"] as? String,
                directions = parseDirectionArrayColumn(row["directions"]),
                where = predicate,
                includeColumns = parseArrayColumn(row["include_columns"]),
                expressionPositions = parseArrayColumn(row["expression_flags"])
                    .withIndex().filter { it.value == "y" }.map { it.index }.toSet(),
            )
        }
    }

    fun listSequences(session: JdbcOperations, schemaName: String): List<Map<String, Any?>> {
        return session.queryList(
            """
            SELECT s.sequence_name, s.start_value, s.increment, s.minimum_value,
                   s.maximum_value, s.cycle_option,
                   ps.cache_size
            FROM information_schema.sequences s
            LEFT JOIN pg_sequences ps
              ON ps.schemaname = s.sequence_schema AND ps.sequencename = s.sequence_name
            WHERE s.sequence_schema = ?
              AND NOT EXISTS (
                  SELECT 1
                  FROM pg_class seq
                  JOIN pg_namespace seq_ns ON seq_ns.oid = seq.relnamespace
                  JOIN pg_depend dep ON dep.objid = seq.oid
                  WHERE seq.relkind = 'S'
                    AND seq_ns.nspname = s.sequence_schema
                    AND seq.relname = s.sequence_name
                    AND dep.deptype IN ('a', 'i')
              )
            ORDER BY s.sequence_name
            """.trimIndent(), schemaName,
        )
    }

    fun listInstalledExtensions(session: JdbcOperations): List<String> {
        return session.queryList(
            "SELECT extname FROM pg_extension WHERE extname != 'plpgsql' ORDER BY extname"
        ).map { it["extname"] as String }
    }

    private fun parseArrayColumn(value: Any?): List<String> = when (value) {
        is java.sql.Array -> (value.array as Array<*>).map { it.toString() }
        is String -> value.removeSurrounding("{", "}").split(",").map { it.trim() }
        else -> emptyList()
    }

    private fun parseDirectionArrayColumn(value: Any?): List<IndexSortDirection?> = when (value) {
        is java.sql.Array -> (value.array as Array<*>).map { parseIndexSortDirection(it?.toString()) }
        is String -> value.removeSurrounding("{", "}").split(",").map { parseIndexSortDirection(it.trim()) }
        else -> emptyList()
    }

    private fun parseIndexSortDirection(value: String?): IndexSortDirection? =
        if (value.equals("DESC", ignoreCase = true)) IndexSortDirection.DESC else null

    private fun mapPgAction(code: String?): String? = when (code) {
        "c" -> "CASCADE"
        "n" -> "SET NULL"
        "d" -> "SET DEFAULT"
        "r" -> "RESTRICT"
        "a", null -> null
        else -> null
    }
}
