package dev.dmigrate.cli.commands

import dev.dmigrate.core.model.SchemaDefinition
import dev.dmigrate.core.validation.ValidationError
import dev.dmigrate.core.validation.ValidationResult
import dev.dmigrate.core.validation.ValidationWarning
import dev.dmigrate.core.version.VersionInfo
import dev.dmigrate.driver.DatabaseDialect
import dev.dmigrate.driver.DdlGenerator
import dev.dmigrate.driver.DdlResult
import dev.dmigrate.driver.DdlStatement
import dev.dmigrate.driver.NoteType
import dev.dmigrate.driver.PreGenerationValidator
import dev.dmigrate.driver.SkippedObject
import dev.dmigrate.driver.TransformationNote
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import dev.dmigrate.format.SchemaFileRead
import java.nio.file.Path

class SchemaGenerateRunnerErrorTest : FunSpec({

    val defaultSchema = SchemaDefinition(name = "TestApp", version = "1.0.0")

    class FakeGenerator(
        override val dialect: DatabaseDialect = DatabaseDialect.POSTGRESQL,
        val generateResult: DdlResult = DdlResult(
            statements = listOf(DdlStatement("CREATE TABLE users (id INT);")),
        ),
        val rollbackResult: DdlResult = DdlResult(
            statements = listOf(DdlStatement("DROP TABLE users;")),
        ),
    ) : DdlGenerator {
        var generateCalls = 0
        var rollbackCalls = 0
        var generateOptions: dev.dmigrate.driver.DdlGenerationOptions? = null
        var rollbackOptions: dev.dmigrate.driver.DdlGenerationOptions? = null
        val lastOptions: dev.dmigrate.driver.DdlGenerationOptions?
            get() = rollbackOptions ?: generateOptions
        override fun generate(
            schema: SchemaDefinition,
            options: dev.dmigrate.driver.DdlGenerationOptions,
        ): DdlResult {
            generateCalls++
            generateOptions = options
            return generateResult
        }
        override fun generateRollback(
            schema: SchemaDefinition,
            options: dev.dmigrate.driver.DdlGenerationOptions,
        ): DdlResult {
            rollbackCalls++
            rollbackOptions = options
            return rollbackResult
        }
    }

    fun request(
        source: Path = Path.of("/tmp/schema.yaml"),
        target: String = "postgresql",
        spatialProfile: String? = null,
        output: Path? = null,
        report: Path? = null,
        generateRollback: Boolean = false,
        outputFormat: String = "plain",
        verbose: Boolean = false,
        quiet: Boolean = false,
        splitMode: SplitMode = SplitMode.SINGLE,
        mysqlNamedSequences: String? = null,
        sqliteNamedSequences: String? = null,
        targetVersion: String? = null,
        deterministic: Boolean = false,
    ) = SchemaGenerateRequest(
        source = source, target = target,
        spatialProfile = spatialProfile, output = output,
        report = report, generateRollback = generateRollback,
        outputFormat = outputFormat, verbose = verbose,
        quiet = quiet, splitMode = splitMode,
        mysqlNamedSequences = mysqlNamedSequences,
        sqliteNamedSequences = sqliteNamedSequences,
        targetVersion = targetVersion,
        deterministic = deterministic,
    )

    class StdoutCapture {
        val lines = mutableListOf<String>()
        val sink: (String) -> Unit = { lines += it }
        fun joined(): String = lines.joinToString("\n")
    }

    class StderrCapture {
        val lines = mutableListOf<String>()
        val sink: (String) -> Unit = { lines += it }
        fun joined(): String = lines.joinToString("\n")
    }

    class WriteRecord(val path: Path, val content: String)
    class ReportRecord(
        val path: Path,
        val result: DdlResult,
        val schema: SchemaDefinition,
        val dialect: String,
        val source: Path,
        val options: dev.dmigrate.driver.DdlGenerationOptions,
    )

    class RunnerHarness {
        val stdout = StdoutCapture()
        val stderr = StderrCapture()
        val fileWrites = mutableListOf<WriteRecord>()
        val reportWrites = mutableListOf<ReportRecord>()

        var schemaReader: (Path) -> SchemaFileRead = { SchemaFileRead(defaultSchema) }
        var validator: (SchemaDefinition) -> ValidationResult =
            { ValidationResult() }
        var generator: FakeGenerator = FakeGenerator()
        var preGenerationValidator: PreGenerationValidator = PreGenerationValidator.NoOp

        fun runner(env: Map<String, String> = emptyMap()): SchemaGenerateRunner = SchemaGenerateRunner(
            schemaReader = schemaReader,
            validator = validator,
            generatorLookup = { generator },
            preGenerationValidatorLookup = { preGenerationValidator },
            reportWriter = { path, result, schema, dialect, source, _, options ->
                reportWrites += ReportRecord(path, result, schema, dialect, source, options)
            },
            fileWriter = { path, content ->
                fileWrites += WriteRecord(path, content)
            },
            formatJsonOutput = SchemaGenerateHelpers::formatJsonOutput,
            sidecarPath = SchemaGenerateHelpers::sidecarPath,
            rollbackPath = SchemaGenerateHelpers::rollbackPath,
            splitPath = SchemaGenerateHelpers::splitPath,
            printError = { msg, _ -> stderr.sink("Error: $msg") },
            printValidationResult = { _, _, _ -> },
            stdout = stdout.sink,
            stderr = stderr.sink,
            getenv = env::get,
        )

        fun runnerWithEnv(vararg pairs: Pair<String, String>): SchemaGenerateRunner = runner(mapOf(*pairs))
    }

    val harness = { RunnerHarness() }

    // ─── Exit 2: bad dialect ─────────────────────────────────────

    test("Exit 2: unknown --target dialect") {
        val h = harness()
        h.runner().execute(request(target = "db2")) shouldBe 2
        h.stderr.joined() shouldContain "db2"
        h.generator.generateCalls shouldBe 0
    }

    // ─── Exit 3: validation failure ──────────────────────────────

    test("Exit 3: validator returns errors") {
        val h = harness()
        h.validator = {
            ValidationResult(
                errors = listOf(ValidationError("E001", "missing PK", "tables.users")),
            )
        }
        h.runner().execute(request()) shouldBe 3
        h.generator.generateCalls shouldBe 0
        h.fileWrites.shouldBeEmpty()
        h.reportWrites.shouldBeEmpty()
    }

    test("Exit 3: validation warnings alone do NOT trigger exit 3") {
        val h = harness()
        h.validator = {
            ValidationResult(
                warnings = listOf(ValidationWarning("W100", "style", "tables.users"))
            )
        }
        h.runner().execute(request()) shouldBe 0
        h.generator.generateCalls shouldBe 1
    }

    // ─── Exit 3: driver-supplied PreGenerationValidator ──────────

    test("Exit 3: PreGenerationValidator returns errors → exit 3, generator never invoked") {
        val h = harness()
        h.preGenerationValidator = object : PreGenerationValidator {
            override fun validate(
                schema: SchemaDefinition,
                options: dev.dmigrate.driver.DdlGenerationOptions,
            ) = listOf(
                ValidationError("E059", "PK + SequenceNextVal", "tables.orders.columns.id"),
            )
        }
        h.runner().execute(request()) shouldBe 3
        h.generator.generateCalls shouldBe 0
        h.fileWrites.shouldBeEmpty()
        h.reportWrites.shouldBeEmpty()
    }

    test("PreGenerationValidator NoOp lets generation proceed") {
        val h = harness()
        // preGenerationValidator stays at its default NoOp.
        h.runner().execute(request()) shouldBe 0
        h.generator.generateCalls shouldBe 1
    }

    test("PreGenerationValidator runs AFTER the dialect-agnostic validator (validator-failure short-circuits)") {
        val h = harness()
        h.validator = {
            ValidationResult(
                errors = listOf(ValidationError("E001", "structural", "tables.users")),
            )
        }
        var preGenCalls = 0
        h.preGenerationValidator = object : PreGenerationValidator {
            override fun validate(
                schema: SchemaDefinition,
                options: dev.dmigrate.driver.DdlGenerationOptions,
            ): List<ValidationError> {
                preGenCalls++
                return emptyList()
            }
        }
        h.runner().execute(request()) shouldBe 3
        preGenCalls shouldBe 0
        h.generator.generateCalls shouldBe 0
    }

    // ─── Exit 7: schema parse failure ────────────────────────────

    test("Exit 7: schemaReader throws → exit 7 and no further work") {
        val h = harness()
        h.schemaReader = { throw RuntimeException("invalid yaml: line 42") }
        h.runner().execute(request()) shouldBe 7
        h.stderr.joined() shouldContain "Failed to parse schema file"
        h.stderr.joined() shouldContain "invalid yaml"
        h.generator.generateCalls shouldBe 0
    }

    test("Exit 7: schemaReader throws with null message still produces a useful error") {
        val h = harness()
        h.schemaReader = { throw RuntimeException() }
        h.runner().execute(request()) shouldBe 7
        h.stderr.joined() shouldContain "Failed to parse schema file"
    }

    test("Exit 2: invalid SOURCE_DATE_EPOCH prevents generation") {
        val h = harness()
        h.runnerWithEnv("SOURCE_DATE_EPOCH" to "not-an-epoch").execute(request()) shouldBe 2
        h.stderr.joined() shouldContain "Invalid SOURCE_DATE_EPOCH"
        h.generator.generateCalls shouldBe 0
    }

    // ─── Sidecar + rollback path derivation ──────────────────────

    test("sidecar path is computed from the --output file name") {
        val h = harness()
        h.runner().execute(
            request(output = Path.of("/tmp/myapp.v2.sql"))
        ) shouldBe 0
        h.reportWrites[0].path shouldBe Path.of("/tmp/myapp.v2.report.yaml")
    }

    test("rollback path is computed from the --output file name with multiple dots") {
        val h = harness()
        h.runner().execute(
            request(output = Path.of("/tmp/myapp.v2.sql"), generateRollback = true)
        ) shouldBe 0
        h.fileWrites.map { it.path.toString() } shouldContain "/tmp/myapp.v2.rollback.sql"
    }

    // ─── Generator receives the correct dialect ──────────────────

    test("generatorLookup is called with the parsed dialect") {
        var observedDialect: DatabaseDialect? = null
        val h = harness()
        val runner = SchemaGenerateRunner(
            schemaReader = { SchemaFileRead(defaultSchema) },
            validator = { ValidationResult() },
            generatorLookup = { dialect ->
                observedDialect = dialect
                FakeGenerator(dialect = dialect)
            },
            reportWriter = { _, _, _, _, _, _, _ -> },
            fileWriter = { _, _ -> },
            formatJsonOutput = SchemaGenerateHelpers::formatJsonOutput,
            sidecarPath = SchemaGenerateHelpers::sidecarPath,
            rollbackPath = SchemaGenerateHelpers::rollbackPath,
            splitPath = SchemaGenerateHelpers::splitPath,
            printError = { _, _ -> },
            printValidationResult = { _, _, _ -> },
            stdout = { },
            stderr = { },
        )
        runner.execute(request(target = "mysql")) shouldBe 0
        observedDialect shouldBe DatabaseDialect.MYSQL
    }

    test("generatorLookup receives SQLITE for --target sqlite") {
        var observedDialect: DatabaseDialect? = null
        val runner = SchemaGenerateRunner(
            schemaReader = { SchemaFileRead(defaultSchema) },
            validator = { ValidationResult() },
            generatorLookup = { dialect ->
                observedDialect = dialect
                FakeGenerator(dialect = dialect)
            },
            reportWriter = { _, _, _, _, _, _, _ -> },
            fileWriter = { _, _ -> },
            formatJsonOutput = SchemaGenerateHelpers::formatJsonOutput,
            sidecarPath = SchemaGenerateHelpers::sidecarPath,
            rollbackPath = SchemaGenerateHelpers::rollbackPath,
            splitPath = SchemaGenerateHelpers::splitPath,
            printError = { _, _ -> },
            printValidationResult = { _, _, _ -> },
            stdout = { },
            stderr = { },
        )
        runner.execute(request(target = "sqlite")) shouldBe 0
        observedDialect shouldBe DatabaseDialect.SQLITE
    }

    // ─── Report writer argument propagation ──────────────────────

    test("reportWriter receives the correct schema, dialect name and source path") {
        val h = harness()
        val sourcePath = Path.of("/tmp/my-input.yaml")
        h.runner().execute(
            request(source = sourcePath, output = Path.of("/tmp/out.sql"), target = "mysql")
        ) shouldBe 0
        val rec = h.reportWrites.single()
        rec.schema shouldBe defaultSchema
        rec.dialect shouldBe "mysql"
        rec.source shouldBe sourcePath
    }

    // ─── Spatial Profile ─────────────────────────────────────────

    test("Exit 0: default spatial profile for postgresql is postgis") {
        val h = harness()
        h.runner().execute(request(target = "postgresql")) shouldBe 0
        h.generator.lastOptions!!.spatialProfile shouldBe dev.dmigrate.driver.SpatialProfile.POSTGIS
    }

    test("Exit 0: default spatial profile for mysql is native") {
        val h = harness()
        h.runner().execute(request(target = "mysql")) shouldBe 0
        h.generator.lastOptions!!.spatialProfile shouldBe dev.dmigrate.driver.SpatialProfile.NATIVE
    }

    test("Exit 0: default spatial profile for sqlite is none") {
        val h = harness()
        h.runner().execute(request(target = "sqlite")) shouldBe 0
        h.generator.lastOptions!!.spatialProfile shouldBe dev.dmigrate.driver.SpatialProfile.NONE
    }

    test("Exit 2: unknown spatial profile") {
        val h = harness()
        h.runner().execute(request(spatialProfile = "bogus")) shouldBe 2
        h.stderr.joined() shouldContain "Unknown spatial profile"
    }

    test("Exit 2: invalid profile/dialect combination") {
        val h = harness()
        h.runner().execute(request(target = "mysql", spatialProfile = "spatialite")) shouldBe 2
        h.stderr.joined() shouldContain "not allowed"
    }

    test("Exit 0: same options passed to generate and generateRollback") {
        val h = harness()
        h.runner().execute(
            request(target = "postgresql", spatialProfile = "none", generateRollback = true)
        ) shouldBe 0
        h.generator.generateOptions!!.spatialProfile shouldBe dev.dmigrate.driver.SpatialProfile.NONE
        h.generator.rollbackOptions!!.spatialProfile shouldBe dev.dmigrate.driver.SpatialProfile.NONE
        h.generator.generateOptions shouldBe h.generator.rollbackOptions
    }

    test("Exit 0: mysql + none is allowed and blocks spatial tables via E052") {
        val h = harness()
        h.runner().execute(request(target = "mysql", spatialProfile = "none")) shouldBe 0
        h.generator.generateOptions!!.spatialProfile shouldBe dev.dmigrate.driver.SpatialProfile.NONE
    }

    // ─── Split-mode preflight ────────────────────────────────────

    test("default splitMode is SINGLE") {
        SchemaGenerateRequest(
            source = Path.of("/tmp/schema.yaml"),
            target = "postgresql",
            output = null, report = null,
            generateRollback = false,
            outputFormat = "plain",
            verbose = false, quiet = false,
        ).splitMode shouldBe SplitMode.SINGLE
    }

    test("--split single behaves identically to no --split") {
        val h = harness()
        h.runner().execute(request(splitMode = SplitMode.SINGLE)) shouldBe 0
        h.stdout.joined() shouldContain "CREATE TABLE"
    }

    test("--split pre-post without --output and without json exits 2") {
        val h = harness()
        val exit = h.runner().execute(request(splitMode = SplitMode.PRE_POST))
        exit shouldBe 2
        h.stderr.joined() shouldContain "`--split pre-post` requires `--output`"
    }

    test("--split pre-post with --output passes preflight") {
        val h = harness()
        h.runner().execute(request(
            splitMode = SplitMode.PRE_POST,
            output = Path.of("/tmp/out.sql"),
        )) shouldBe 0
    }

    test("--split pre-post with --output-format json passes preflight without --output") {
        val h = harness()
        h.runner().execute(request(
            splitMode = SplitMode.PRE_POST,
            outputFormat = "json",
        )) shouldBe 0
    }

    test("--split pre-post with --generate-rollback exits 2") {
        val h = harness()
        val exit = h.runner().execute(request(
            splitMode = SplitMode.PRE_POST,
            output = Path.of("/tmp/out.sql"),
            generateRollback = true,
        ))
        exit shouldBe 2
        h.stderr.joined() shouldContain "--generate-rollback"
    }

    test("--split pre-post rollback check runs before output check") {
        val h = harness()
        val exit = h.runner().execute(request(
            splitMode = SplitMode.PRE_POST,
            generateRollback = true,
        ))
        exit shouldBe 2
        h.stderr.joined() shouldContain "--generate-rollback"
    }

    // ─── Split E060 diagnostic ───────────────────────────────────

    test("E060 globalNote with PRE_POST exits 2") {
        val h = harness()
        h.generator = FakeGenerator(
            generateResult = DdlResult(
                statements = listOf(DdlStatement("CREATE TABLE t (id INT);")),
                globalNotes = listOf(TransformationNote(
                    type = NoteType.ACTION_REQUIRED,
                    code = "E060",
                    objectName = "v_unclear",
                    message = "View 'v_unclear' phase not determinable.",
                    hint = "Add dependencies.functions.",
                )),
            )
        )
        val exit = h.runner().execute(request(
            splitMode = SplitMode.PRE_POST,
            output = Path.of("/tmp/out.sql"),
        ))
        exit shouldBe 2
        h.stderr.joined() shouldContain "E060"
        h.stderr.joined() shouldContain "v_unclear"
    }

    test("E060 globalNote with SINGLE does not exit 2") {
        val h = harness()
        h.generator = FakeGenerator(
            generateResult = DdlResult(
                statements = listOf(DdlStatement("CREATE TABLE t (id INT);")),
                globalNotes = listOf(TransformationNote(
                    type = NoteType.ACTION_REQUIRED,
                    code = "E060",
                    objectName = "v_unclear",
                    message = "View 'v_unclear' phase not determinable.",
                )),
            )
        )
        h.runner().execute(request(splitMode = SplitMode.SINGLE)) shouldBe 0
    }

    // ─── Split output ────────────────────────────────────────────

    test("--split pre-post --output writes two SQL files") {
        val h = harness()
        h.runner().execute(request(
            splitMode = SplitMode.PRE_POST,
            output = Path.of("/tmp/schema.sql"),
        )) shouldBe 0
        h.fileWrites.any { it.path.toString().contains("pre-data") } shouldBe true
        h.fileWrites.any { it.path.toString().contains("post-data") } shouldBe true
        h.fileWrites.none { it.path == Path.of("/tmp/schema.sql") } shouldBe true
    }

    test("--split pre-post --output-format json contains ddl_parts") {
        val h = harness()
        h.runner().execute(request(
            splitMode = SplitMode.PRE_POST,
            outputFormat = "json",
        )) shouldBe 0
        val json = h.stdout.joined()
        json shouldContain "\"split_mode\": \"pre-post\""
        json shouldContain "\"ddl_parts\""
        json shouldContain "\"pre_data\""
        json shouldContain "\"post_data\""
    }

    test("--split pre-post json does not contain legacy ddl field") {
        val h = harness()
        h.runner().execute(request(
            splitMode = SplitMode.PRE_POST,
            outputFormat = "json",
        ))
        val json = h.stdout.joined()
        json shouldContain "ddl_parts"
        val lines = json.lines()
        lines.none { it.trimStart().startsWith("\"ddl\":") } shouldBe true
    }

    test("single json still contains legacy ddl field") {
        val h = harness()
        h.runner().execute(request(outputFormat = "json"))
        val json = h.stdout.joined()
        json shouldContain "\"ddl\":"
        lines@ for (line in json.lines()) {
            if (line.trimStart().startsWith("\"split_mode\"")) {
                error("split_mode should not appear in single JSON")
            }
        }
    }

    test("--split pre-post --output + --output-format json writes files AND outputs json") {
        val h = harness()
        h.runner().execute(request(
            splitMode = SplitMode.PRE_POST,
            output = Path.of("/tmp/schema.sql"),
            outputFormat = "json",
        )) shouldBe 0
        h.fileWrites.any { it.path.toString().contains("pre-data") } shouldBe true
        h.stdout.joined() shouldContain "ddl_parts"
    }

    // ─── --mysql-named-sequences ─────────────────────────────────

    test("Exit 0: --mysql-named-sequences helper_table with --target mysql sets mode") {
        val h = harness()
        h.generator = FakeGenerator(dialect = DatabaseDialect.MYSQL)
        h.runner().execute(
            request(target = "mysql", mysqlNamedSequences = "helper_table")
        ) shouldBe 0
    }

    test("Exit 0: --target mysql without --mysql-named-sequences defaults to action_required") {
        val h = harness()
        h.generator = FakeGenerator(dialect = DatabaseDialect.MYSQL)
        h.runner().execute(request(target = "mysql")) shouldBe 0
    }

    test("Exit 2: --mysql-named-sequences with --target postgresql") {
        val h = harness()
        h.runner().execute(
            request(target = "postgresql", mysqlNamedSequences = "helper_table")
        ) shouldBe 2
        h.stderr.joined() shouldContain "--mysql-named-sequences is only valid with --target mysql"
        h.stderr.joined() shouldContain "Allowed values"
    }

    test("Exit 2: --mysql-named-sequences with --target sqlite") {
        val h = harness()
        h.generator = FakeGenerator(dialect = DatabaseDialect.SQLITE)
        h.runner().execute(
            request(target = "sqlite", mysqlNamedSequences = "action_required")
        ) shouldBe 2
        h.stderr.joined() shouldContain "--mysql-named-sequences is only valid with --target mysql"
    }

    test("JSON output for MySQL includes mysql_named_sequences field") {
        val h = harness()
        h.generator = FakeGenerator(dialect = DatabaseDialect.MYSQL)
        h.runner().execute(
            request(target = "mysql", outputFormat = "json", mysqlNamedSequences = "helper_table")
        ) shouldBe 0
        h.stdout.joined() shouldContain "\"mysql_named_sequences\": \"helper_table\""
    }

    test("JSON output for PostgreSQL does NOT include mysql_named_sequences field") {
        val h = harness()
        h.runner().execute(request(target = "postgresql", outputFormat = "json")) shouldBe 0
        h.stdout.joined() shouldNotContain "mysql_named_sequences"
    }

    // ── Phase B.1: SQLite named-sequences plumbing ──────────────

    test("Exit 0: --target sqlite without --sqlite-named-sequences defaults to action_required") {
        val h = harness()
        h.generator = FakeGenerator(dialect = DatabaseDialect.SQLITE)
        h.runner().execute(request(target = "sqlite")) shouldBe 0
    }

    test("Exit 0: --target sqlite --sqlite-named-sequences helper_table accepted") {
        val h = harness()
        h.generator = FakeGenerator(dialect = DatabaseDialect.SQLITE)
        h.runner().execute(
            request(target = "sqlite", sqliteNamedSequences = "helper_table")
        ) shouldBe 0
    }

    test("Exit 2: --sqlite-named-sequences with --target postgresql") {
        val h = harness()
        h.runner().execute(
            request(target = "postgresql", sqliteNamedSequences = "helper_table")
        ) shouldBe 2
        h.stderr.joined() shouldContain "--sqlite-named-sequences is only valid with --target sqlite"
        h.stderr.joined() shouldContain "Allowed values"
    }

    test("Exit 2: --sqlite-named-sequences with --target mysql") {
        val h = harness()
        h.generator = FakeGenerator(dialect = DatabaseDialect.MYSQL)
        h.runner().execute(
            request(target = "mysql", sqliteNamedSequences = "action_required")
        ) shouldBe 2
        h.stderr.joined() shouldContain "--sqlite-named-sequences is only valid with --target sqlite"
    }

    test("Exit 2: --sqlite-named-sequences with unknown value") {
        val h = harness()
        h.generator = FakeGenerator(dialect = DatabaseDialect.SQLITE)
        h.runner().execute(
            request(target = "sqlite", sqliteNamedSequences = "foobar")
        ) shouldBe 2
        h.stderr.joined() shouldContain "Unknown --sqlite-named-sequences value 'foobar'"
        h.stderr.joined() shouldContain "action_required"
        h.stderr.joined() shouldContain "helper_table"
    }

    test("JSON output for SQLite includes sqlite_named_sequences field") {
        val h = harness()
        h.generator = FakeGenerator(dialect = DatabaseDialect.SQLITE)
        h.runner().execute(
            request(target = "sqlite", outputFormat = "json", sqliteNamedSequences = "helper_table")
        ) shouldBe 0
        h.stdout.joined() shouldContain "\"sqlite_named_sequences\": \"helper_table\""
    }

    test("JSON output for SQLite default emits sqlite_named_sequences=action_required") {
        val h = harness()
        h.generator = FakeGenerator(dialect = DatabaseDialect.SQLITE)
        h.runner().execute(request(target = "sqlite", outputFormat = "json")) shouldBe 0
        h.stdout.joined() shouldContain "\"sqlite_named_sequences\": \"action_required\""
    }

    test("JSON output for non-SQLite does NOT include sqlite_named_sequences field") {
        val h = harness()
        h.runner().execute(request(target = "postgresql", outputFormat = "json")) shouldBe 0
        h.stdout.joined() shouldNotContain "sqlite_named_sequences"
    }

    test("JSON output includes the current d-migrate generator version") {
        val h = harness()
        h.runner().execute(request(outputFormat = "json")) shouldBe 0
        h.stdout.joined() shouldContain "\"generator\": \"d-migrate ${VersionInfo.PRODUCT_VERSION}\""
    }

    // ── `--target-version` ────────────────────────────────────────
    //
    // Ohne Angabe antwortet die Faehigkeitstabelle fuer die aktuellste
    // gemessene Version. Wer bewusst fuer einen aelteren Server erzeugt,
    // braucht einen Weg, das zu sagen — und einen klaren Fehler, wenn die
    // Angabe nicht zu lesen ist.

    test("a target version reaches the dialect context") {
        val h = harness()

        val exit = h.runner().execute(request(target = "postgresql", targetVersion = "16.4"))

        exit shouldBe 0
        val context = h.generator.generateOptions?.dialectContext
        (context as? dev.dmigrate.driver.DdlDialectContext.Postgres)?.serverVersion shouldBe
            dev.dmigrate.driver.PostgresServerVersion(16, 4)
    }

    test("a bare major is enough for PostgreSQL") {
        val h = harness()

        h.runner().execute(request(target = "postgresql", targetVersion = "16")) shouldBe 0

        val context = h.generator.generateOptions?.dialectContext
        (context as? dev.dmigrate.driver.DdlDialectContext.Postgres)?.serverVersion shouldBe
            dev.dmigrate.driver.PostgresServerVersion(16, 0)
    }

    test("an unreadable target version is a config error, and the message says what was expected") {
        val h = harness()

        val exit = h.runner().execute(request(target = "postgresql", targetVersion = "latest"))

        exit shouldBe 2
        h.stderr.joined() shouldContain "Invalid --target-version 'latest'"
        h.stderr.joined() shouldContain "major.minor"
        h.generator.generateCalls shouldBe 0
    }

    test("a dialect without a version type says so instead of guessing") {
        val h = harness()

        val exit = h.runner().execute(request(target = "sqlite", targetVersion = "3.45"))

        exit shouldBe 2
        h.stderr.joined() shouldContain "not supported for sqlite"
        h.generator.generateCalls shouldBe 0
    }

    test("without the option nothing is claimed about the version") {
        val h = harness()

        h.runner().execute(request(target = "postgresql")) shouldBe 0

        val context = h.generator.generateOptions?.dialectContext
        (context as? dev.dmigrate.driver.DdlDialectContext.Postgres)?.serverVersion.shouldBeNull()
    }
})
