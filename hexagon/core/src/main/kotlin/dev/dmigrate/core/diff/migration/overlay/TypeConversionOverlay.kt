package dev.dmigrate.core.diff.migration.overlay

import dev.dmigrate.core.diff.migration.DiffOperation
import dev.dmigrate.core.diff.migration.Reversibility
import dev.dmigrate.core.model.NeutralType

enum class TypeConversion(val wireName: String) {
    TEXT_TO_JSON_STRING("text-to-json-string");

    fun accepts(before: NeutralType, after: NeutralType): Boolean = when (this) {
        TEXT_TO_JSON_STRING -> before is NeutralType.Text && after == NeutralType.Json
    }
}

data class TypeConversionOverlayEntry(
    override val id: String,
    val table: String,
    val column: String,
    val conversion: TypeConversion,
    val reviewedByUser: Boolean,
    override val requiredFeatures: Set<String> = emptySet(),
) : MigrationOverlayEntry {
    override val kind: String = MigrationOverlayKinds.TYPE_CONVERSION
}

internal fun markManualTypeConversionRollback(
    operations: List<DiffOperation>,
    overlays: List<MigrationOverlayDocument>,
): List<DiffOperation> {
    val conversions = overlays.asSequence()
        .filter { it.overlay.overlayKind == MigrationOverlayKinds.TYPE_CONVERSION }
        .flatMap { it.overlay.entries.asSequence().filterIsInstance<TypeConversionOverlayEntry>() }
        .associate { listOf(it.table, it.column) to it.conversion }
    if (conversions.isEmpty()) return operations
    return operations.map { operation ->
        if (operation is DiffOperation.AlterColumnType &&
            conversions[operation.objectRef.path]?.accepts(operation.before, operation.after) == true
        ) {
            operation.copy(reversibility = Reversibility.MANUAL_REQUIRED, risks = operation.risks.copy(down = null))
        } else {
            operation
        }
    }
}
