package dev.dmigrate.cli.commands

import dev.dmigrate.cli.CliContext
import dev.dmigrate.cli.config.ConfigResolveException
import dev.dmigrate.cli.config.resolveEffectiveHashPartitions
import dev.dmigrate.cli.config.resolveEffectiveIncludeComments
import dev.dmigrate.cli.config.resolveEffectiveInlineForeignKeys
import dev.dmigrate.cli.config.resolveEffectiveMysqlTableOptions
import dev.dmigrate.cli.config.resolveEffectivePostgresqlDefaultSchema
import dev.dmigrate.driver.MysqlTableOptions
import dev.dmigrate.cli.config.resolveEffectivePartitionStorage
import dev.dmigrate.cli.output.OutputFormatter
import dev.dmigrate.core.model.SchemaDefinition
import dev.dmigrate.core.validation.ValidationResult
import dev.dmigrate.driver.DatabaseDialect
import dev.dmigrate.driver.DatabaseDriverRegistry
import dev.dmigrate.driver.DdlGenerationOptions
import dev.dmigrate.driver.DdlGenerator
import dev.dmigrate.driver.DdlPhase
import dev.dmigrate.driver.DdlResult
import dev.dmigrate.driver.MysqlNamedSequenceMode
import dev.dmigrate.driver.PreGenerationValidator
import dev.dmigrate.driver.SqliteNamedSequenceMode
import dev.dmigrate.driver.mysqlContext
import dev.dmigrate.driver.sqliteContext
import dev.dmigrate.format.SchemaFileRead
import dev.dmigrate.format.SchemaFileResolver
import dev.dmigrate.format.report.TransformationReportWriter
import dev.dmigrate.text.icu.IcuUnicodeTextService
import java.nio.file.Path

internal data class SchemaGenerateOptions(
    val source: Path,
    val target: String,
    val output: Path?,
    val report: Path?,
    val generateRollback: Boolean,
    val deterministic: Boolean,
    val allowIncomplete: Boolean = false,
    val spatialProfile: String?,
    val partitionStorage: String?,
    val split: String,
    val mysqlNamedSequences: String?,
    val sqliteNamedSequences: String?,
    val mssqlHashPartitions: String?,
    val inlineForeignKeys: String? = null,
    val targetVersion: String? = null,
    val migrationOverlays: List<Path> = emptyList(),
    val cliContext: CliContext,
    val configPath: Path? = null,
    val strict: Boolean = false,
)

/** Die aus CLI und Konfigurationsdatei zusammengefuehrten `ddl:`-Werte. */
private data class EffectiveDdlSettings(
    val partitionStorage: String?,
    val hashPartitions: String?,
    val mysqlTableOptions: MysqlTableOptions = MysqlTableOptions(),
    val inlineForeignKeys: String? = null,
    val includeComments: Boolean = true,
    val postgresqlDefaultSchema: String? = null,
)

internal data class SchemaGenerateWiringBundle(
    val schemaReader: (Path) -> SchemaFileRead,
    val generatorLookup: (DatabaseDialect) -> DdlGenerator,
    val preGenerationValidatorLookup: (DatabaseDialect) -> PreGenerationValidator,
    val reportWriter: (Path, DdlResult, SchemaDefinition, String, Path, String?, DdlGenerationOptions) -> Unit,
    val formatJsonOutput: (
        DdlResult,
        SchemaDefinition,
        String,
        SplitMode,
        MysqlNamedSequenceMode?,
        SqliteNamedSequenceMode?,
        Int,
    ) -> String,
    val sidecarPath: (Path, String) -> Path,
    val rollbackPath: (Path) -> Path,
    val splitPath: (Path, DdlPhase) -> Path,
    val printError: (String, String) -> Unit,
    val printValidationResult: (ValidationResult, SchemaDefinition, String) -> Unit,
)

internal fun interface SchemaGenerateWiringFactory {
    fun build(cliContext: CliContext): SchemaGenerateWiringBundle
}

internal object DefaultSchemaGenerateWiringFactory : SchemaGenerateWiringFactory {

    override fun build(cliContext: CliContext): SchemaGenerateWiringBundle {
        val formatter = OutputFormatter(cliContext, IcuUnicodeTextService())
        val reportWriter = TransformationReportWriter()
        return SchemaGenerateWiringBundle(
            schemaReader = { path -> SchemaFileResolver.codecForPath(path).readWithDiagnostics(path) },
            generatorLookup = { DatabaseDriverRegistry.get(it).ddlGenerator() },
            preGenerationValidatorLookup = { DatabaseDriverRegistry.get(it).preGenerationValidator() },
            reportWriter = { path, result, schema, dialect, src, splitModeStr, ddlOptions ->
                reportWriter.write(
                    path,
                    result,
                    schema,
                    dialect,
                    src,
                    splitModeStr,
                    ddlOptions.mysqlContext?.namedSequenceMode,
                    ddlOptions.generatedAt,
                    ddlOptions.deterministic,
                    ddlOptions.sqliteContext?.namedSequenceMode,
                )
            },
            formatJsonOutput = SchemaGenerateHelpers::formatJsonOutput,
            sidecarPath = SchemaGenerateHelpers::sidecarPath,
            rollbackPath = SchemaGenerateHelpers::rollbackPath,
            splitPath = SchemaGenerateHelpers::splitPath,
            printError = { msg, src -> formatter.printError(msg, src) },
            printValidationResult = { result, schema, src ->
                formatter.printValidationResult(result, schema, src)
            },
        )
    }
}

internal object SchemaGenerateWiring {

    fun execute(
        options: SchemaGenerateOptions,
        factory: SchemaGenerateWiringFactory = DefaultSchemaGenerateWiringFactory,
    ): Int {
        val bundle = factory.build(options.cliContext)
        // Der `ddl:`-Block ist nach Dialekt geschachtelt: `ddl.mssql.*` wirkt
        // nur gegen SQL Server, `ddl.mysql.*` nur gegen MySQL. Ein Ziel sieht
        // seinen eigenen Unterblock und sonst nur die CLI-Flags.
        val ddl = try {
            // ddl.inline_foreign_keys ist nicht dialekt-geschachtelt (anders
            // als partition_storage/hash_partitions/mysql.*) — er gilt fuer
            // jedes Ziel gleich, ob der Dialekt ihn umsetzen kann, prueft der
            // Runner (dort ist die Generator-Faehigkeit bekannt).
            val inlineForeignKeys = resolveEffectiveInlineForeignKeys(options.configPath, options.inlineForeignKeys)
            // ddl.include_comments ebenso wenig dialekt-geschachtelt: der
            // Header-Kommentar existiert fuer alle fuenf Dialekte gleich.
            val includeComments = resolveEffectiveIncludeComments(options.configPath)
            when {
                options.target.equals("mssql", ignoreCase = true) -> EffectiveDdlSettings(
                    partitionStorage = resolveEffectivePartitionStorage(
                        options.configPath, options.partitionStorage,
                    ),
                    hashPartitions = resolveEffectiveHashPartitions(
                        options.configPath, options.mssqlHashPartitions,
                    ),
                    inlineForeignKeys = inlineForeignKeys,
                    includeComments = includeComments,
                )
                options.target.equals("mysql", ignoreCase = true) -> EffectiveDdlSettings(
                    partitionStorage = options.partitionStorage,
                    hashPartitions = options.mssqlHashPartitions,
                    mysqlTableOptions = resolveEffectiveMysqlTableOptions(options.configPath),
                    inlineForeignKeys = inlineForeignKeys,
                    includeComments = includeComments,
                )
                options.target.equals("postgresql", ignoreCase = true) -> EffectiveDdlSettings(
                    partitionStorage = options.partitionStorage,
                    hashPartitions = options.mssqlHashPartitions,
                    inlineForeignKeys = inlineForeignKeys,
                    includeComments = includeComments,
                    postgresqlDefaultSchema = resolveEffectivePostgresqlDefaultSchema(options.configPath),
                )
                else -> EffectiveDdlSettings(
                    options.partitionStorage, options.mssqlHashPartitions,
                    inlineForeignKeys = inlineForeignKeys,
                    includeComments = includeComments,
                )
            }
        } catch (e: ConfigResolveException) {
            bundle.printError(e.message ?: "Failed to resolve ddl configuration", "ddl")
            return 7
        }
        val splitMode = if (options.split == "pre-post") SplitMode.PRE_POST else SplitMode.SINGLE
        val request = SchemaGenerateRequest(
            source = options.source,
            strict = options.strict,
            target = options.target,
            spatialProfile = options.spatialProfile,
            partitionStorage = ddl.partitionStorage,
            mysqlTableOptions = ddl.mysqlTableOptions,
            output = options.output,
            report = options.report,
            generateRollback = options.generateRollback,
            allowIncomplete = options.allowIncomplete,
            outputFormat = options.cliContext.outputFormat,
            verbose = options.cliContext.verbose,
            quiet = options.cliContext.quiet,
            splitMode = splitMode,
            mysqlNamedSequences = options.mysqlNamedSequences,
            sqliteNamedSequences = options.sqliteNamedSequences,
            mssqlHashPartitions = ddl.hashPartitions,
            inlineForeignKeys = ddl.inlineForeignKeys,
            includeComments = ddl.includeComments,
            postgresqlDefaultSchema = ddl.postgresqlDefaultSchema,
            targetVersion = options.targetVersion,
            deterministic = options.deterministic,
            migrationOverlays = MigrationOverlayFileLoader.load(options.migrationOverlays),
        )
        val runner = SchemaGenerateRunner(
            schemaReader = bundle.schemaReader,
            generatorLookup = bundle.generatorLookup,
            preGenerationValidatorLookup = bundle.preGenerationValidatorLookup,
            reportWriter = bundle.reportWriter,
            formatJsonOutput = bundle.formatJsonOutput,
            sidecarPath = bundle.sidecarPath,
            rollbackPath = bundle.rollbackPath,
            splitPath = bundle.splitPath,
            printError = bundle.printError,
            printValidationResult = bundle.printValidationResult,
        )
        return runner.execute(request)
    }
}
