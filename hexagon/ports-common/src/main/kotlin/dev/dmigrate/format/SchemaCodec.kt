package dev.dmigrate.format

import dev.dmigrate.core.model.SchemaDefinition
import dev.dmigrate.core.validation.ValidationError
import dev.dmigrate.core.validation.ValidationResult
import dev.dmigrate.core.validation.ValidationWarning
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Path
import kotlin.io.path.inputStream

interface SchemaCodec {
    fun read(input: InputStream): SchemaDefinition
    fun read(path: Path): SchemaDefinition = path.inputStream().use { read(it) }
    fun readWithDiagnostics(input: InputStream): SchemaFileRead = SchemaFileRead(read(input))
    fun readWithDiagnostics(path: Path): SchemaFileRead = path.inputStream().use { readWithDiagnostics(it) }
    fun write(output: OutputStream, schema: SchemaDefinition)
}

const val UNKNOWN_SCHEMA_KEY = "UNKNOWN_SCHEMA_KEY"

data class SchemaFileRead(
    val schema: SchemaDefinition,
    val unknownKeyPaths: List<String> = emptyList(),
) {
    fun withKeyDiagnostics(validation: ValidationResult, strict: Boolean): ValidationResult {
        if (unknownKeyPaths.isEmpty()) return validation
        val warnings = unknownKeyPaths.map { path ->
            ValidationWarning(UNKNOWN_SCHEMA_KEY, "Unknown schema key at $path", path)
        }
        return if (strict) {
            validation.copy(errors = validation.errors + warnings.map { ValidationError(it.code, it.message, it.objectPath) })
        } else {
            validation.copy(warnings = validation.warnings + warnings)
        }
    }
}
