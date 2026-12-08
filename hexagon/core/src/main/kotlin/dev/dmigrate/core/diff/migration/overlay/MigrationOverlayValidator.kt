package dev.dmigrate.core.diff.migration.overlay

import java.util.Locale

data class MigrationOverlayValidationContext(
    val expectedSourceFingerprint: String,
    val expectedTargetFingerprint: String,
    val expectedDialect: String,
    /**
     * Der Abdruck des Schemas, das ein **Darstellungs**-Overlay beschreiben
     * muss — `null`, wenn dieser Aufrufer keine solchen Overlays annehmen
     * kann.
     *
     * Anders als ein nullables Feld am Dokument (das der Bindungs-Trennung
     * gerade gewichen ist) haengt hier keine Bedeutung an einem
     * Geschwisterfeld: das ist eine Erwartung des Aufrufers, keine Aussage
     * ueber die Welt. Wer sie nicht setzt, sagt „ich pruefe keine Darstellung"
     * — und ein Darstellungs-Dokument wird dann abgelehnt, nicht geraten.
     */
    val expectedRepresentationFingerprint: String? = null,
    val supportedFormatVersions: Set<String> = MigrationOverlay.SUPPORTED_FORMAT_VERSIONS,
    val supportedOverlayKinds: Set<String> = setOf(
        MigrationOverlayKinds.USING_EXPRESSION,
        MigrationOverlayKinds.TYPE_CONVERSION,
        MigrationOverlayKinds.RENAME_MAPPING,
        MigrationOverlayKinds.PARTITION_MAPPING,
        MigrationOverlayKinds.RAW_TEXT_PROVENANCE,
    ),
    val supportedRequiredFeatures: Set<String> = emptySet(),
    /**
     * F.4 rename-mapping-invalid-enum slice: the set of `objectType`
     * values the current build accepts on a `rename-mapping` entry.
     * F.4 Sub-Slice A.1 (2026-05-18) widens the default from the
     * original `{table, column}` to also accept the five
     * View-/Trigger-/Routine-/Sequence-rename kinds; the Mapper-
     * /Planner-phase `ObjectRenamePolicy` then decides whether the
     * specific (dialect, kind, body-state) combination is `Native`,
     * `DropCreateFallback`, or `Blocked`.
     *
     * `materialized_view` is intentionally **not** in the default
     * whitelist: a separate D.3b materialized-view rename contract
     * has to ship first. The schemafree pre-plan gate cannot tell
     * regular vs. materialized views apart, so a syntactically valid
     * `objectType = view` entry passes the validator here and the
     * schema-aware Mapper/Planner blocks `ViewDefinition.materialized = true`
     * cases with `OBJECT_RENAME_UNSUPPORTED`.
     *
     * Any `objectType` outside this set still blocks pre-plan with
     * [MigrationOverlayDiagnostics.UNKNOWN_ENTRY_KIND] (tagged with
     * the offending `renameObjectType`) so the operator has to edit
     * the overlay rather than silently skip a stale entry.
     */
    val supportedRenameObjectTypes: Set<String> = setOf(
        "table",
        "column",
        "view",
        "trigger",
        "function",
        "procedure",
        "sequence",
    ),
)

data class MigrationOverlayValidationResult(
    val source: String,
    val overlayHash: String,
    val diagnostics: List<MigrationOverlayDiagnostic>,
    /**
     * F.4 cli-inline-overlay slice §3.4: entries that passed
     * per-entry validation without a BLOCKER finding referencing
     * their `entryId`. The report layer turns each into an
     * `OVERLAY_ACCEPTED` INFO provenance row so successful inline-
     * overlay entries are visible in the migrate report. Entries
     * with a blank id and entries the validator could not even
     * type-match are excluded.
     */
    val acceptedEntries: List<MigrationOverlayEntry> = emptyList(),
) {
    val hasBlockers: Boolean
        get() = diagnostics.any { it.severity == MigrationOverlayDiagnostic.Severity.BLOCKER }
}

/**
 * Structured overlay finding. Beyond [code] / [message] / [severity]
 * / [entryId] / [overlayHash], the diagnostic carries optional
 * provenance fields so the F.4 reason-classifier
 * ([dev.dmigrate.cli.commands.MigrationOverlayPreflight.buildFailureResult])
 * can decide between `RENAME_MAPPING_INVALID` and
 * `MANUAL_ACTION_REQUIRED` without parsing free-form messages or
 * entry-ID naming patterns.
 *
 * - [entryKind] is the [MigrationOverlayEntry.kind] (e.g.
 *   `"rename-mapping"`, `"using-expression"`) for entry-scoped findings;
 *   `null` for document-level findings such as
 *   `OVERLAY_STALE_SOURCE_FINGERPRINT` or `OVERLAY_HASH_MISMATCH`.
 * - [renameObjectType] is the offending `objectType` value when an
 *   `OVERLAY_UNKNOWN_ENTRY_KIND` (or other rename-mapping-bound
 *   blocker) originates from a `rename-mapping` entry; `null` for
 *   other entry kinds and for document-level findings. This is the
 *   sole structured tag the classifier reads to attribute an
 *   `OVERLAY_UNKNOWN_ENTRY_KIND` to a rename-mapping objectType
 *   outside the current `{table, column}` whitelist.
 */
data class MigrationOverlayDiagnostic(
    val code: String,
    val message: String,
    val severity: Severity = Severity.BLOCKER,
    val entryId: String? = null,
    val overlayHash: String,
    val entryKind: String? = null,
    val renameObjectType: String? = null,
) {
    enum class Severity {
        INFO,
        WARNING,
        BLOCKER,
    }
}

object MigrationOverlayDiagnostics {
    const val STALE_SOURCE_FINGERPRINT: String = "OVERLAY_STALE_SOURCE_FINGERPRINT"
    const val STALE_TARGET_FINGERPRINT: String = "OVERLAY_STALE_TARGET_FINGERPRINT"
    const val DIALECT_MISMATCH: String = "OVERLAY_DIALECT_MISMATCH"
    const val UNKNOWN_FORMAT_VERSION: String = "OVERLAY_UNKNOWN_FORMAT_VERSION"
    const val UNKNOWN_OVERLAY_KIND: String = "OVERLAY_UNKNOWN_KIND"
    const val HASH_MISSING: String = "OVERLAY_HASH_MISSING"
    const val HASH_MISMATCH: String = "OVERLAY_HASH_MISMATCH"
    const val REQUIRED_FIELD_MISSING: String = "OVERLAY_REQUIRED_FIELD_MISSING"
    const val FIELD_TYPE_MISMATCH: String = "OVERLAY_FIELD_TYPE_MISMATCH"
    const val UNKNOWN_REQUIRED_FIELD: String = "OVERLAY_UNKNOWN_REQUIRED_FIELD"
    const val UNKNOWN_ENTRY_KIND: String = "OVERLAY_UNKNOWN_ENTRY_KIND"
    const val ENTRY_KIND_MISMATCH: String = "OVERLAY_ENTRY_KIND_MISMATCH"
    const val UNKNOWN_REQUIRED_FEATURE: String = "OVERLAY_UNKNOWN_REQUIRED_FEATURE"
    const val RESERVED_OPTIONAL_FIELD: String = "OVERLAY_RESERVED_OPTIONAL_FIELD"
    const val SECRET_BEARING_FIELD: String = "OVERLAY_SECRET_BEARING_FIELD"
    const val SECRET_BEARING_PRODUCER_METADATA: String = "OVERLAY_SECRET_BEARING_PRODUCER_METADATA"
    const val USER_REVIEW_REQUIRED: String = "OVERLAY_USER_REVIEW_REQUIRED"
    const val RENAME_MAPPING_STALE_FINGERPRINT: String = "OVERLAY_RENAME_MAPPING_STALE_FINGERPRINT"
    const val RENAME_MAPPING_AMBIGUOUS: String = "OVERLAY_RENAME_MAPPING_AMBIGUOUS"
    const val RENAME_MAPPING_CASE_CONFLICT: String = "OVERLAY_RENAME_MAPPING_CASE_CONFLICT"
    const val RENAME_MAPPING_CHAIN_UNSUPPORTED: String = "OVERLAY_RENAME_MAPPING_CHAIN_UNSUPPORTED"
    const val RENAME_MAPPING_DUPLICATE: String = "OVERLAY_RENAME_MAPPING_DUPLICATE"

    /** Eine LIST-nach-RANGE-Zuordnung wuerde Zeilen falsch routen oder ist nicht ausdrueckbar. */
    const val PARTITION_MAPPING_INVALID: String = "OVERLAY_PARTITION_MAPPING_INVALID"

    /** Ein `partition-mapping`-Eintrag beschreibt weder einen Namen noch eine Grenze. */
    const val PARTITION_MAPPING_INCOMPLETE: String = "OVERLAY_PARTITION_MAPPING_INCOMPLETE"

    /** Die Bindungsart des Dokuments passt nicht zu seiner Overlay-Art. */
    const val BINDING_MISMATCH: String = "OVERLAY_BINDING_MISMATCH"

    /** Eine Darstellungs-Bindung in einem Dokument, dessen Formatversion sie nicht kennt. */
    const val BINDING_NOT_IN_FORMAT_VERSION: String = "OVERLAY_BINDING_NOT_IN_FORMAT_VERSION"

    /** Der Abdruck einer Darstellungs-Bindung passt nicht zum beschriebenen Schema. */
    const val STALE_SCHEMA_FINGERPRINT: String = "OVERLAY_STALE_SCHEMA_FINGERPRINT"

    /** Ein Darstellungs-Dokument dort, wo der Aufrufer keine Darstellung pruefen kann. */
    const val REPRESENTATION_NOT_APPLICABLE: String = "OVERLAY_REPRESENTATION_NOT_APPLICABLE"

    /**
     * F.4 cli-inline-overlay slice §3.4 INFO-severity provenance
     * row: an overlay entry passed every per-entry contract check
     * without producing a BLOCKER finding. Used purely so report
     * consumers can attribute valid `cli-inline` entries back to
     * their flag slot; never appears in `MigrationOverlayPreflightResult.diagnostics`.
     */
    const val OVERLAY_ACCEPTED: String = "OVERLAY_ACCEPTED"
}

object MigrationOverlayValidator {

    fun validate(
        overlay: MigrationOverlay,
        context: MigrationOverlayValidationContext,
        source: String,
    ): MigrationOverlayValidationResult {
        val actualHash = MigrationOverlayCanonicalJson.computeHash(overlay)
        val reportHash = overlay.overlayHash ?: actualHash
        val diagnostics = mutableListOf<MigrationOverlayDiagnostic>()

        fun block(
            code: String,
            message: String,
            entryId: String? = null,
            entryKind: String? = null,
            renameObjectType: String? = null,
        ) {
            diagnostics += MigrationOverlayDiagnostic(
                code = code,
                message = message,
                entryId = entryId,
                entryKind = entryKind,
                renameObjectType = renameObjectType,
                overlayHash = reportHash,
            )
        }

        fun blockEntry(code: String, message: String, entry: MigrationOverlayEntry) {
            block(
                code = code,
                message = message,
                entryId = entry.id,
                entryKind = entry.kind,
                renameObjectType = (entry as? RenameMappingOverlayEntry)?.objectType,
            )
        }

        if (overlay.formatVersion.isBlank()) {
            block(MigrationOverlayDiagnostics.REQUIRED_FIELD_MISSING, "formatVersion is required")
        } else if (overlay.formatVersion !in context.supportedFormatVersions) {
            block(
                MigrationOverlayDiagnostics.UNKNOWN_FORMAT_VERSION,
                "Unsupported overlay formatVersion '${overlay.formatVersion}'",
            )
        }

        if (overlay.overlayKind.isBlank()) {
            block(MigrationOverlayDiagnostics.REQUIRED_FIELD_MISSING, "overlayKind is required")
        } else if (overlay.overlayKind !in context.supportedOverlayKinds) {
            block(MigrationOverlayDiagnostics.UNKNOWN_OVERLAY_KIND, "Unsupported overlayKind '${overlay.overlayKind}'")
        }

        val blockDocument: (String, String) -> Unit = { c, m -> block(c, m) }
        requireNonBlank("dialect", overlay.dialect, blockDocument)
        requireNonBlank("createdAt", overlay.createdAt, blockDocument)
        requireNonBlank("createdByVersion", overlay.createdByVersion, blockDocument)
        validateBinding(overlay, context, blockDocument)

        if (overlay.dialect != context.expectedDialect) {
            block(MigrationOverlayDiagnostics.DIALECT_MISMATCH, "Overlay dialect '${overlay.dialect}' is not applicable")
        }

        // Der Abdruck ist eine Inhaltssumme, kein Geheimnis: wer die Datei hat,
        // kann ihn ausrechnen. Ihn zu nennen ist deshalb kein Verlust — und
        // ohne ihn ist ein von Hand geschriebenes Overlay nicht abzugeben,
        // weil der Autor keine Moeglichkeit hat, an den Wert zu kommen.
        if (overlay.overlayHash.isNullOrBlank()) {
            block(
                MigrationOverlayDiagnostics.HASH_MISSING,
                "overlayHash is required; the canonical hash of this document is '$actualHash'",
            )
        } else if (overlay.overlayHash != actualHash) {
            block(
                MigrationOverlayDiagnostics.HASH_MISMATCH,
                "overlayHash does not match canonical overlay content; expected '$actualHash'",
            )
        }

        for (entry in overlay.entries) {
            if (entry.id.isBlank()) {
                blockEntry(MigrationOverlayDiagnostics.REQUIRED_FIELD_MISSING, "entry id is required", entry)
            }
            validateEntryRequiredFields(entry, context, ::blockEntry)
            if (entry.kind != overlay.overlayKind) {
                blockEntry(
                    MigrationOverlayDiagnostics.ENTRY_KIND_MISMATCH,
                    "Entry kind '${entry.kind}' is not valid for overlayKind '${overlay.overlayKind}'",
                    entry,
                )
            }
            val unknownFeatures = entry.requiredFeatures - context.supportedRequiredFeatures
            if (unknownFeatures.isNotEmpty()) {
                blockEntry(
                    MigrationOverlayDiagnostics.UNKNOWN_REQUIRED_FEATURE,
                    "Entry requires unsupported feature '${unknownFeatures.sorted().first()}'",
                    entry,
                )
            }
        }
        validateRenameMappings(overlay, context, ::blockEntry)
        validatePartitionMappings(overlay, ::blockEntry)

        for (key in overlay.producerMetadata.keys) {
            if (key.isReservedExecutionField()) {
                block(
                    MigrationOverlayDiagnostics.RESERVED_OPTIONAL_FIELD,
                    "Optional producerMetadata field '$key' requires a versioned contract",
                )
            }
        }
        val secretBearingMetadata = overlay.producerMetadata.entries.sortedBy { it.key }.firstOrNull {
            it.key.containsSecretMarker() || it.value.containsSecretMarker()
        }
        if (secretBearingMetadata != null) {
            block(
                MigrationOverlayDiagnostics.SECRET_BEARING_PRODUCER_METADATA,
                "Producer metadata field '${secretBearingMetadata.key}' may contain secret-bearing material",
            )
        }

        // F.4 cli-inline-overlay review fix: suppress OVERLAY_ACCEPTED
        // provenance whenever the document itself is rejected.
        // Otherwise an operator reading the report sees an
        // "ACCEPTED" row next to a doc-level HASH_MISSING /
        // STALE_*_FINGERPRINT / DIALECT_MISMATCH BLOCKER for the
        // same source and might think the entry will still be
        // applied — it won't, because the whole document gates out.
        // The provenance is only meaningful when no BLOCKER (entry-
        // scoped OR doc-level) is present.
        val anyBlocker = diagnostics.any { it.severity == MigrationOverlayDiagnostic.Severity.BLOCKER }
        val accepted = if (anyBlocker) {
            emptyList()
        } else {
            overlay.entries.filter { it.id.isNotBlank() }
        }

        return MigrationOverlayValidationResult(
            source = source,
            overlayHash = reportHash,
            diagnostics = diagnostics,
            acceptedEntries = accepted,
        )
    }

    /**
     * Die Bindung: die richtige Art fuer diese Overlay-Art, in einer
     * Formatversion, die sie kennt, mit Abdruecken, die zum Lauf passen.
     *
     * Die Reihenfolge ist Absicht — passt die Art nicht, sagen die
     * Abdruck-Meldungen nichts Sinnvolles mehr, weil sie ueber verschiedene
     * Dinge sprechen.
     */
    private fun validateBinding(
        overlay: MigrationOverlay,
        context: MigrationOverlayValidationContext,
        block: (String, String) -> Unit,
    ) {
        val required = MigrationOverlay.requiredBindingFor(overlay.overlayKind)
        val actual = overlay.binding.kindOf
        if (required != null && required != actual) {
            block(
                MigrationOverlayDiagnostics.BINDING_MISMATCH,
                "Overlay kind '${overlay.overlayKind}' requires a $required binding, but the document " +
                    "carries a $actual binding",
            )
            return
        }
        when (val binding = overlay.binding) {
            is MigrationOverlayBinding.Transition -> {
                requireNonBlank("sourceFingerprint", binding.sourceFingerprint, block)
                requireNonBlank("targetFingerprint", binding.targetFingerprint, block)
                if (binding.sourceFingerprint != context.expectedSourceFingerprint) {
                    block(
                        MigrationOverlayDiagnostics.STALE_SOURCE_FINGERPRINT,
                        "Overlay sourceFingerprint does not match the current schema fingerprint",
                    )
                }
                if (binding.targetFingerprint != context.expectedTargetFingerprint) {
                    block(
                        MigrationOverlayDiagnostics.STALE_TARGET_FINGERPRINT,
                        "Overlay targetFingerprint does not match the desired schema fingerprint",
                    )
                }
            }

            is MigrationOverlayBinding.Representation -> {
                if (overlay.formatVersion == MigrationOverlay.FORMAT_VERSION_V1) {
                    block(
                        MigrationOverlayDiagnostics.BINDING_NOT_IN_FORMAT_VERSION,
                        "A representation binding requires formatVersion " +
                            "'${MigrationOverlay.FORMAT_VERSION_V2}'",
                    )
                }
                requireNonBlank("schemaFingerprint", binding.schemaFingerprint, block)
                val expected = context.expectedRepresentationFingerprint
                if (expected == null) {
                    block(
                        MigrationOverlayDiagnostics.REPRESENTATION_NOT_APPLICABLE,
                        "This command does not accept representation-bound overlays",
                    )
                } else if (binding.schemaFingerprint != expected) {
                    block(
                        MigrationOverlayDiagnostics.STALE_SCHEMA_FINGERPRINT,
                        "Overlay schemaFingerprint does not match the schema it describes",
                    )
                }
            }
        }
    }

    private fun requireNonBlank(
        fieldName: String,
        value: String,
        block: (String, String) -> Unit,
    ) {
        if (value.isBlank()) {
            block(MigrationOverlayDiagnostics.REQUIRED_FIELD_MISSING, "$fieldName is required")
        }
    }

    /**
     * Ein Herkunfts-Eintrag sagt, WELCHES Feld welchen Objekts gemeint ist.
     * Beide Texte duerfen leer sein — ein Feld kann zuvor ungesetzt gewesen
     * sein —, die Zuordnung nicht: ein Eintrag, den niemand zuordnen kann,
     * ist ein stiller Platzhalter.
     */
    private fun validateProvenanceEntry(
        entry: RawTextProvenanceOverlayEntry,
        block: (String, String, MigrationOverlayEntry) -> Unit,
    ) {
        if (entry.objectType.isBlank()) {
            block(MigrationOverlayDiagnostics.REQUIRED_FIELD_MISSING, "objectType is required", entry)
        }
        if (entry.field.isBlank()) {
            block(MigrationOverlayDiagnostics.REQUIRED_FIELD_MISSING, "field is required", entry)
        } else if (entry.field !in RawTextProvenanceFields.ALL) {
            block(
                MigrationOverlayDiagnostics.REQUIRED_FIELD_MISSING,
                "field '${entry.field}' is not one of the four raw-SQL fields " +
                    "(${RawTextProvenanceFields.ALL.sorted().joinToString(", ")})",
                entry,
            )
        }
        if (entry.objectPath.isEmpty() || entry.objectPath.any { it.isBlank() }) {
            block(
                MigrationOverlayDiagnostics.REQUIRED_FIELD_MISSING,
                "objectPath is required and must not contain blank segments",
                entry,
            )
        }
        if (entry.field == RawTextProvenanceFields.INDEX_KEY_EXPRESSION && entry.keyPosition == null) {
            block(
                MigrationOverlayDiagnostics.REQUIRED_FIELD_MISSING,
                "keyPosition is required for a key-expression entry: the key order of an index is " +
                    "part of its meaning, so the expression alone does not identify the key",
                entry,
            )
        }
    }

    private fun validateEntryRequiredFields(
        entry: MigrationOverlayEntry,
        context: MigrationOverlayValidationContext,
        block: (String, String, MigrationOverlayEntry) -> Unit,
    ) {
        fun requireEntryNonBlank(fieldName: String, value: String) {
            if (value.isBlank()) {
                block(MigrationOverlayDiagnostics.REQUIRED_FIELD_MISSING, "$fieldName is required", entry)
            }
        }

        when (entry) {
            is UsingExpressionOverlayEntry -> {
                requireEntryNonBlank("table", entry.table)
                requireEntryNonBlank("column", entry.column)
                requireEntryNonBlank("sourceType", entry.sourceType)
                requireEntryNonBlank("targetType", entry.targetType)
                requireEntryNonBlank("upUsingExpression.value", entry.upUsingExpression.value)
                entry.downUsingExpression?.let { requireEntryNonBlank("downUsingExpression.value", it.value) }
                if (entry.upUsingExpression.secret) {
                    block(
                        MigrationOverlayDiagnostics.SECRET_BEARING_FIELD,
                        "upUsingExpression is marked secret and cannot be embedded in migration overlays",
                        entry,
                    )
                }
                if (entry.downUsingExpression?.secret == true) {
                    block(
                        MigrationOverlayDiagnostics.SECRET_BEARING_FIELD,
                        "downUsingExpression is marked secret and cannot be embedded in migration overlays",
                        entry,
                    )
                }
                requireEntryNonBlank("expressionSource", entry.expressionSource)
                if (!entry.reviewedByUser) {
                    block(
                        MigrationOverlayDiagnostics.USER_REVIEW_REQUIRED,
                        "reviewedByUser must be true for using-expression entries",
                        entry,
                    )
                }
            }

            is TypeConversionOverlayEntry -> {
                requireEntryNonBlank("table", entry.table)
                requireEntryNonBlank("column", entry.column)
                if (!entry.reviewedByUser) {
                    block(
                        MigrationOverlayDiagnostics.USER_REVIEW_REQUIRED,
                        "reviewedByUser must be true for type-conversion entries",
                        entry,
                    )
                }
                if (context.expectedDialect != "postgresql") {
                    block(
                        MigrationOverlayDiagnostics.DIALECT_MISMATCH,
                        "Conversion '${entry.conversion.wireName}' is unsupported on ${context.expectedDialect}",
                        entry,
                    )
                }
            }

            is PartitionMappingOverlayEntry -> {
                requireEntryNonBlank("table", entry.table)
                requireEntryNonBlank("sourcePartition", entry.sourcePartition)
                entry.targetPartition?.let { requireEntryNonBlank("targetPartition", it) }
                entry.rangeUpperBound?.let { requireEntryNonBlank("rangeUpperBound", it) }
                // Ein Eintrag, der weder einen Zielbezeichner noch eine Grenze
                // nennt, sagt nichts — er waere ein stiller Platzhalter.
                if (entry.targetPartition == null && entry.rangeUpperBound == null) {
                    block(
                        MigrationOverlayDiagnostics.PARTITION_MAPPING_INCOMPLETE,
                        "Partition mapping for '${entry.table}.${entry.sourcePartition}' names neither a target " +
                            "partition identifier nor a RANGE upper bound",
                        entry,
                    )
                }
                // Wertemenge und Grenze gehoeren zusammen: die eine ohne die
                // andere liesse sich nicht nachpruefen.
                if ((entry.values != null) != (entry.rangeUpperBound != null)) {
                    block(
                        MigrationOverlayDiagnostics.PARTITION_MAPPING_INCOMPLETE,
                        "Partition mapping for '${entry.table}.${entry.sourcePartition}' carries only one of " +
                            "`values` and `rangeUpperBound`; a LIST-to-RANGE mapping needs both to be verifiable",
                        entry,
                    )
                }
            }

            is RawTextProvenanceOverlayEntry -> validateProvenanceEntry(entry, block)

            is RenameMappingOverlayEntry -> {
                requireEntryNonBlank("objectType", entry.objectType)
                requireEntryNonBlank("fromName", entry.fromName)
                requireEntryNonBlank("toName", entry.toName)
                entry.fromStructureFingerprint?.let { requireEntryNonBlank("fromStructureFingerprint", it) }
                entry.toStructureFingerprint?.let { requireEntryNonBlank("toStructureFingerprint", it) }
                if (entry.objectType.isNotBlank() &&
                    context.supportedRenameObjectTypes.none { it.caseFold() == entry.objectType.caseFold() }
                ) {
                    // Case-fold both sides because the rest of the rename validator
                    // (sourceKey/targetKey/groupBy) already case-folds; treating the
                    // whitelist asymmetrically would surprise operators who type
                    // `TABLE` instead of `table`. The diagnostic message keeps the
                    // operator-supplied value so they see what they wrote.
                    block(
                        MigrationOverlayDiagnostics.UNKNOWN_ENTRY_KIND,
                        "Rename mapping objectType '${entry.objectType}' is not supported in this build " +
                            "(supported: ${context.supportedRenameObjectTypes.sorted().joinToString(", ")}).",
                        entry,
                    )
                }
            }
        }

        if (entry.requiredFeatures.any { it.isBlank() }) {
            block(MigrationOverlayDiagnostics.REQUIRED_FIELD_MISSING, "requiredFeatures entries must be non-blank", entry)
        }
    }

    /**
     * Die LIST-nach-RANGE-Zuordnung wird **nachgeprueft**, nicht geglaubt —
     * je Tabelle, denn nur innerhalb einer Partitionierung muessen sich die
     * Mengen vertragen.
     *
     * Der Befund haengt an allen Eintraegen der Tabelle, nicht an einem: die
     * Verschraenkung ist eine Eigenschaft des Satzes, und einen einzelnen
     * herauszugreifen legte dem Anwender eine Ursache nahe, die es nicht gibt.
     */
    private fun validatePartitionMappings(
        overlay: MigrationOverlay,
        block: (String, String, MigrationOverlayEntry) -> Unit,
    ) {
        val entries = overlay.entries.filterIsInstance<PartitionMappingOverlayEntry>()
        if (entries.isEmpty()) return
        for ((table, group) in entries.groupBy { it.table }) {
            val listCase = group.filter { it.values != null && it.rangeUpperBound != null }
            if (listCase.isEmpty()) continue
            val result = PartitionMappingVerifier.verify(
                listCase.map {
                    PartitionMappingVerifier.Mapping(
                        partition = it.sourcePartition,
                        values = it.values.orEmpty(),
                        upperBound = it.rangeUpperBound.orEmpty(),
                    )
                },
            )
            if (result is PartitionMappingVerifier.Result.Invalid) {
                listCase.forEach { entry ->
                    block(
                        MigrationOverlayDiagnostics.PARTITION_MAPPING_INVALID,
                        "Partition mapping for table '$table' is not expressible as RANGE bounds: ${result.reason}",
                        entry,
                    )
                }
            }
        }
    }

    private fun validateRenameMappings(
        overlay: MigrationOverlay,
        context: MigrationOverlayValidationContext,
        block: (String, String, MigrationOverlayEntry) -> Unit,
    ) {
        val entries = overlay.entries.filterIsInstance<RenameMappingOverlayEntry>()
        if (entries.isEmpty()) return
        // `rename-mapping` verlangt eine Uebergangs-Bindung; eine andere hat
        // `validateBinding` bereits benannt abgelehnt, und ein Abdruck-Befund
        // obendrauf sagte nichts.
        val binding = overlay.binding as? MigrationOverlayBinding.Transition ?: return
        if (binding.sourceFingerprint != context.expectedSourceFingerprint ||
            binding.targetFingerprint != context.expectedTargetFingerprint
        ) {
            entries.forEach { entry ->
                block(
                    MigrationOverlayDiagnostics.RENAME_MAPPING_STALE_FINGERPRINT,
                    "Rename mapping is stale for the current source/target fingerprints",
                    entry,
                )
            }
        }
        validateRenameDuplicates(entries, block)
        validateRenameUniqueness(entries, block)
        validateRenameChains(entries, block)
    }

    /**
     * Two entries with identical `(objectType, fromName, toName)` —
     * after case folding — describe the same rename. The mapper would
     * happily emit one [DiffOperation.RenameTable]/[RenameColumn] per
     * entry, which violates the F.4 plan ("genau ein … Rename-Op").
     * Block in the overlay layer so the duplication is rejected
     * before render.
     */
    private fun validateRenameDuplicates(
        entries: List<RenameMappingOverlayEntry>,
        block: (String, String, MigrationOverlayEntry) -> Unit,
    ) {
        val groups = entries.groupBy { Triple(it.objectType.caseFold(), it.fromName.caseFold(), it.toName.caseFold()) }
        for ((_, group) in groups) {
            if (group.size < 2) continue
            for (entry in group) {
                block(
                    MigrationOverlayDiagnostics.RENAME_MAPPING_DUPLICATE,
                    "Rename mapping '${entry.fromName}' -> '${entry.toName}' is duplicated " +
                        "(${group.size} entries describe the same rename).",
                    entry,
                )
            }
        }
    }

    private fun validateRenameUniqueness(
        entries: List<RenameMappingOverlayEntry>,
        block: (String, String, MigrationOverlayEntry) -> Unit,
    ) {
        val sources = entries.groupBy { it.sourceKey() }
        val targets = entries.groupBy { it.targetKey() }
        val sourceConflict = sources.values.firstOrNull { group ->
            group.map { it.toName.caseFold() }.distinct().size > 1 || group.map { it.fromName }.distinct().size > 1
        }
        val targetConflict = targets.values.firstOrNull { group ->
            group.map { it.fromName.caseFold() }.distinct().size > 1 || group.map { it.toName }.distinct().size > 1
        }
        sourceConflict?.forEach { entry ->
            block(
                MigrationOverlayDiagnostics.RENAME_MAPPING_AMBIGUOUS,
                "Rename mapping source '${entry.fromName}' is ambiguous",
                entry,
            )
        }
        targetConflict?.forEach { entry ->
            block(
                MigrationOverlayDiagnostics.RENAME_MAPPING_AMBIGUOUS,
                "Rename mapping target '${entry.toName}' is ambiguous",
                entry,
            )
        }
        val caseConflict = (sources.values + targets.values).firstOrNull { group ->
            group.map { it.fromName }.distinct().size > 1 || group.map { it.toName }.distinct().size > 1
        }
        caseConflict?.forEach { entry ->
            block(
                MigrationOverlayDiagnostics.RENAME_MAPPING_CASE_CONFLICT,
                "Rename mapping '${entry.fromName}' -> '${entry.toName}' conflicts after case folding",
                entry,
            )
        }
    }

    private fun validateRenameChains(
        entries: List<RenameMappingOverlayEntry>,
        block: (String, String, MigrationOverlayEntry) -> Unit,
    ) {
        val sources = entries.map { it.sourceKey() }.toSet()
        entries.filter { it.targetKey() in sources }.forEach { entry ->
            block(
                MigrationOverlayDiagnostics.RENAME_MAPPING_CHAIN_UNSUPPORTED,
                "Rename mapping '${entry.fromName}' -> '${entry.toName}' forms an unsupported chain",
                entry,
            )
        }
    }

    private fun RenameMappingOverlayEntry.sourceKey(): RenameMappingKey =
        RenameMappingKey(objectType.caseFold(), fromName.caseFold())

    private fun RenameMappingOverlayEntry.targetKey(): RenameMappingKey =
        RenameMappingKey(objectType.caseFold(), toName.caseFold())

    private data class RenameMappingKey(
        val objectType: String,
        val name: String,
    )

    private fun String.isReservedExecutionField(): Boolean =
        startsWith("execution.") ||
            startsWith("risk.") ||
            startsWith("rollback.") ||
            startsWith("dependencies.") ||
            startsWith("preflights.") ||
            startsWith("secrets.")

    private fun String.containsSecretMarker(): Boolean {
        val normalized = lowercase(Locale.ROOT)
        val compact = normalized.filter(Char::isLetterOrDigit)
        return secretMarkers.any { marker ->
            normalized.contains(marker) || compact.contains(marker.filter(Char::isLetterOrDigit))
        }
    }

    private val secretMarkers: Set<String> = setOf(
        "connection string",
        "connectionstring",
        "credential",
        "jdbc:",
        "mysql://",
        "passwd",
        "password",
        "postgres://",
        "postgresql://",
        "pwd",
        "secret",
        "token",
    )

    private fun String.caseFold(): String = lowercase(Locale.ROOT)
}
