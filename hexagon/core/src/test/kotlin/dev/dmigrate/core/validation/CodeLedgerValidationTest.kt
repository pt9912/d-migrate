package dev.dmigrate.core.validation

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain as shouldContainElement
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import java.io.File

/**
 * Validates the error-code and warn-code ledger YAML files against
 * structural ledger rules.
 *
 * Validates: code uniqueness, completeness (E001-E121), test_path existence,
 * evidence_paths presence, path_type values, level values, entry_type
 * constraints, and rest_path mandatory fields.
 */
class CodeLedgerValidationTest : FunSpec({

    val repoRoot = run {
        var dir = File(System.getProperty("user.dir"))
        while (dir.parentFile != null) {
            if (File(dir, "settings.gradle.kts").exists()) return@run dir
            dir = dir.parentFile
        }
        File(System.getProperty("user.dir"))
    }

    fun readLedger(name: String): String {
        val f = File(repoRoot, "ledger/$name")
        if (!f.exists()) return ""
        return f.readText()
    }

    /** Extract all top-level code values from a ledger YAML. */
    fun extractCodes(content: String): List<String> =
        Regex("""code:\s+"?(E\d{3}|W\d{3})"?""", RegexOption.MULTILINE)
            .findAll(content)
            .map { it.groupValues[1] }
            .toList()

    /** Extract a named field value from the block starting at a given code. */
    fun extractField(content: String, code: String, field: String): String? {
        val codeIdx = content.indexOf("code: $code")
        if (codeIdx < 0) return null
        val nextEntryIdx = content.indexOf("\n  - code:", codeIdx + 1).let { if (it < 0) content.length else it }
        val block = content.substring(codeIdx, nextEntryIdx)
        val match = Regex("""$field:\s+"?([^"\n]+)"?""").find(block)
        return match?.groupValues?.get(1)?.trim()
    }

    /** Check if evidence_paths block exists for a code. */
    fun hasEvidencePaths(content: String, code: String): Boolean {
        val codeIdx = content.indexOf("code: $code")
        if (codeIdx < 0) return false
        val nextEntryIdx = content.indexOf("\n  - code:", codeIdx + 1).let { if (it < 0) content.length else it }
        val block = content.substring(codeIdx, nextEntryIdx)
        return block.contains("evidence_paths:")
    }

    /** Extract all path_type values from the evidence_paths block for a code. */
    fun extractPathTypes(content: String, code: String): List<String> {
        val codeIdx = content.indexOf("code: $code")
        if (codeIdx < 0) return emptyList()
        val nextEntryIdx = content.indexOf("\n  - code:", codeIdx + 1).let { if (it < 0) content.length else it }
        val block = content.substring(codeIdx, nextEntryIdx)
        return Regex("""path_type:\s+"?(\w+)"?""").findAll(block).map { it.groupValues[1] }.toList()
    }

    /** Extract all source values from evidence_paths for a code. */
    fun extractEvidenceSources(content: String, code: String): List<String> {
        val codeIdx = content.indexOf("code: $code")
        if (codeIdx < 0) return emptyList()
        val nextEntryIdx = content.indexOf("\n  - code:", codeIdx + 1).let { if (it < 0) content.length else it }
        val block = content.substring(codeIdx, nextEntryIdx)
        return Regex("""source:\s+"([^"]+)"""").findAll(block).map { it.groupValues[1] }.toList()
    }

    // Allowed values derived from the JSON Schema contract
    val allowedPathTypes = setOf("production", "test", "documentation")
    val allowedLevels = setOf("error", "warning")
    val allowedEntryTypes = setOf("standard", "rest_path")
    val allowedStatuses = setOf("active", "not_applicable", "reserved")

    // ─── Schema contract validation ─────────────────────────────

    test("JSON Schema contract file exists") {
        File(repoRoot, "ledger/code-ledger-0.9.2.schema.json").exists() shouldBe true
    }

    test("0.9.2 JSON Schema defines expected enum values for level, entry_type, status, path_type") {
        val schema = File(repoRoot, "ledger/code-ledger-0.9.2.schema.json").readText()
        val v092Statuses = setOf("active", "not_applicable")
        for (level in allowedLevels) schema shouldContain "\"$level\""
        for (et in allowedEntryTypes) schema shouldContain "\"$et\""
        for (st in v092Statuses) schema shouldContain "\"$st\""
        for (pt in allowedPathTypes) schema shouldContain "\"$pt\""
    }

    // ─── Error Ledger ────────────────────────────────────────────

    test("error ledger exists and has version 0.9.2") {
        val content = readLedger("error-code-ledger-0.9.2.yaml")
        content.length shouldNotBe 0
        content.contains("version: \"0.9.2\"") shouldBe true
    }

    test("error ledger covers all codes E001-E020 (except E004)") {
        val content = readLedger("error-code-ledger-0.9.2.yaml")
        val codes = extractCodes(content).toSet()
        val expected = (1..20).filter { it != 4 }.map { "E${it.toString().padStart(3, '0')}" }
        val missing = expected - codes
        missing.shouldBeEmpty()
    }

    test("error ledger covers E052-E056, E060, E120-E121") {
        val content = readLedger("error-code-ledger-0.9.2.yaml")
        val codes = extractCodes(content).toSet()
        val missing = listOf("E052", "E053", "E054", "E055", "E056", "E060", "E120", "E121") - codes
        missing.shouldBeEmpty()
    }

    test("error ledger E004 is not_applicable") {
        val content = readLedger("error-code-ledger-0.9.2.yaml")
        extractField(content, "E004", "status") shouldBe "not_applicable"
    }

    test("error ledger has no duplicate codes") {
        val content = readLedger("error-code-ledger-0.9.2.yaml")
        val codes = extractCodes(content)
        codes.size shouldBe codes.toSet().size
    }

    test("error ledger: every entry has valid level") {
        val content = readLedger("error-code-ledger-0.9.2.yaml")
        val invalid = extractCodes(content).filter { code ->
            val level = extractField(content, code, "level")
            level == null || level !in allowedLevels
        }
        invalid.shouldBeEmpty()
    }

    test("error ledger: every entry has valid entry_type") {
        val content = readLedger("error-code-ledger-0.9.2.yaml")
        val invalid = extractCodes(content).filter { code ->
            val entryType = extractField(content, code, "entry_type")
            entryType == null || entryType !in allowedEntryTypes
        }
        invalid.shouldBeEmpty()
    }

    test("error ledger: every entry has valid status") {
        val content = readLedger("error-code-ledger-0.9.2.yaml")
        val invalid = extractCodes(content).filter { code ->
            val status = extractField(content, code, "status")
            status == null || status !in allowedStatuses
        }
        invalid.shouldBeEmpty()
    }

    test("error ledger: standard active entries have test_path") {
        val content = readLedger("error-code-ledger-0.9.2.yaml")
        val missing = extractCodes(content).filter { code ->
            extractField(content, code, "entry_type") == "standard" &&
                extractField(content, code, "status") == "active" &&
                extractField(content, code, "test_path") == null
        }
        missing.shouldBeEmpty()
    }

    test("error ledger: standard test_paths reference existing files") {
        val content = readLedger("error-code-ledger-0.9.2.yaml")
        val badPaths = extractCodes(content).mapNotNull { code ->
            if (extractField(content, code, "entry_type") != "standard") return@mapNotNull null
            val testPath = extractField(content, code, "test_path") ?: return@mapNotNull null
            if (!File(repoRoot, testPath).exists()) "$code -> $testPath" else null
        }
        badPaths.shouldBeEmpty()
    }

    test("error ledger: every active entry has evidence_paths") {
        val content = readLedger("error-code-ledger-0.9.2.yaml")
        val missing = extractCodes(content).filter { code ->
            extractField(content, code, "status") == "active" && !hasEvidencePaths(content, code)
        }
        missing.shouldBeEmpty()
    }

    test("error ledger: evidence_paths have valid path_type") {
        val content = readLedger("error-code-ledger-0.9.2.yaml")
        val invalid = extractCodes(content).flatMap { code ->
            extractPathTypes(content, code).filter { it !in allowedPathTypes }.map { "$code: $it" }
        }
        invalid.shouldBeEmpty()
    }

    test("error ledger: evidence_paths have non-empty source") {
        val content = readLedger("error-code-ledger-0.9.2.yaml")
        val missing = extractCodes(content).filter { code ->
            hasEvidencePaths(content, code) && extractEvidenceSources(content, code).isEmpty()
        }
        missing.shouldBeEmpty()
    }

    test("error ledger: evidence source files exist") {
        val content = readLedger("error-code-ledger-0.9.2.yaml")
        val badPaths = extractCodes(content).flatMap { code ->
            extractEvidenceSources(content, code).mapNotNull { source ->
                if (!File(repoRoot, source).exists()) "$code -> $source" else null
            }
        }
        badPaths.shouldBeEmpty()
    }

    test("error ledger: rest_path entries have mandatory fields") {
        val content = readLedger("error-code-ledger-0.9.2.yaml")
        val restPathCodes = extractCodes(content).filter { code ->
            extractField(content, code, "entry_type") == "rest_path"
        }
        val missingFields = restPathCodes.flatMap { code ->
            val missing = mutableListOf<String>()
            if (extractField(content, code, "why_not_automated") == null) missing += "$code: why_not_automated"
            if (extractField(content, code, "evidence_owner") == null) missing += "$code: evidence_owner"
            if (extractField(content, code, "priority") == null) missing += "$code: priority"
            if (extractField(content, code, "planned_remediation") == null) missing += "$code: planned_remediation"
            missing
        }
        missingFields.shouldBeEmpty()
    }

    // ─── Warn Ledger ─────────────────────────────────────────────

    test("warn ledger exists and covers W113 and W120") {
        val content = readLedger("warn-code-ledger-0.9.2.yaml")
        content shouldNotBe ""
        val codes = extractCodes(content).toSet()
        codes.contains("W113") shouldBe true
        codes.contains("W120") shouldBe true
    }

    test("warn ledger has no duplicate codes") {
        val content = readLedger("warn-code-ledger-0.9.2.yaml")
        val codes = extractCodes(content)
        codes.size shouldBe codes.toSet().size
    }

    test("warn ledger: every entry has valid level") {
        val content = readLedger("warn-code-ledger-0.9.2.yaml")
        val invalid = extractCodes(content).filter { code ->
            extractField(content, code, "level") !in allowedLevels
        }
        invalid.shouldBeEmpty()
    }

    test("warn ledger: every entry has evidence_paths with valid path_type") {
        val content = readLedger("warn-code-ledger-0.9.2.yaml")
        val invalid = extractCodes(content).flatMap { code ->
            extractPathTypes(content, code).filter { it !in allowedPathTypes }.map { "$code: $it" }
        }
        invalid.shouldBeEmpty()
    }

    test("warn ledger: test_paths reference existing files") {
        val content = readLedger("warn-code-ledger-0.9.2.yaml")
        val badPaths = extractCodes(content).mapNotNull { code ->
            val testPath = extractField(content, code, "test_path") ?: return@mapNotNull null
            if (!File(repoRoot, testPath).exists()) "$code -> $testPath" else null
        }
        badPaths.shouldBeEmpty()
    }

    test("warn ledger: evidence source files exist") {
        val content = readLedger("warn-code-ledger-0.9.2.yaml")
        val badPaths = extractCodes(content).flatMap { code ->
            extractEvidenceSources(content, code).mapNotNull { source ->
                if (!File(repoRoot, source).exists()) "$code -> $source" else null
            }
        }
        badPaths.shouldBeEmpty()
    }

    // ─── 0.9.3 Ledger Validation ────────────────────────────────

    test("0.9.3 JSON Schema contract file exists") {
        File(repoRoot, "ledger/code-ledger-0.9.3.schema.json").exists() shouldBe true
    }

    test("0.9.3 JSON Schema allows 'reserved' status") {
        val schema = File(repoRoot, "ledger/code-ledger-0.9.3.schema.json").readText()
        schema shouldContain "\"reserved\""
    }

    test("0.9.3 warn ledger exists and contains W114-W117") {
        val content = readLedger("warn-code-ledger-0.9.3.yaml")
        content shouldNotBe ""
        val codes = extractCodes(content).toSet()
        for (code in listOf("W114", "W115", "W116", "W117")) {
            codes.contains(code) shouldBe true
        }
    }

    test("0.9.3 warn ledger has no duplicate codes") {
        val content = readLedger("warn-code-ledger-0.9.3.yaml")
        val codes = extractCodes(content)
        codes.size shouldBe codes.toSet().size
    }

    test("0.9.3 warn ledger: every entry has valid level and entry_type") {
        val content = readLedger("warn-code-ledger-0.9.3.yaml")
        val invalid = extractCodes(content).filter { code ->
            extractField(content, code, "level") !in allowedLevels ||
                extractField(content, code, "entry_type") !in allowedEntryTypes
        }
        invalid.shouldBeEmpty()
    }

    test("0.9.3 warn ledger: W114, W115, W117 are active with test_path") {
        val content = readLedger("warn-code-ledger-0.9.3.yaml")
        for (code in listOf("W114", "W115", "W117")) {
            extractField(content, code, "status") shouldBe "active"
            extractField(content, code, "test_path") shouldNotBe null
            hasEvidencePaths(content, code) shouldBe true
        }
    }

    test("0.9.3 warn ledger: W116 remains reserved") {
        val content = readLedger("warn-code-ledger-0.9.3.yaml")
        extractField(content, "W116", "status") shouldBe "reserved"
    }

    test("0.9.3 error ledger exists with version 0.9.3") {
        val content = readLedger("error-code-ledger-0.9.3.yaml")
        content shouldNotBe ""
        content shouldContain "version: \"0.9.3\""
    }

    test("0.9.3 error ledger contains E122, E123, E124 as active") {
        val content = readLedger("error-code-ledger-0.9.3.yaml")
        val codes = extractCodes(content).toSet()
        for (code in listOf("E122", "E123", "E124")) {
            codes.contains(code) shouldBe true
            extractField(content, code, "status") shouldBe "active"
        }
    }

    test("0.9.3 error ledger: active entries have test_path and evidence_paths") {
        val content = readLedger("error-code-ledger-0.9.3.yaml")
        val activeCodes = extractCodes(content).filter { code ->
            extractField(content, code, "status") == "active"
        }
        val missing = activeCodes.filter { code ->
            extractField(content, code, "test_path") == null || !hasEvidencePaths(content, code)
        }
        missing.shouldBeEmpty()
    }

    // ─── 0.9.7 Ledger Validation ────────────────────────────────

    test("0.9.7 error ledger exists with version 0.9.7") {
        val content = readLedger("error-code-ledger-0.9.7.yaml")
        content shouldNotBe ""
        content shouldContain "version: \"0.9.7\""
    }

    test("0.9.7 error ledger contains E125 as active") {
        val content = readLedger("error-code-ledger-0.9.7.yaml")
        val codes = extractCodes(content).toSet()
        codes.contains("E125") shouldBe true
        extractField(content, "E125", "status") shouldBe "active"
    }

    test("0.9.7 error ledger contains E059 as active (SQLite helper-table PK rule)") {
        val content = readLedger("error-code-ledger-0.9.7.yaml")
        val codes = extractCodes(content).toSet()
        codes.contains("E059") shouldBe true
        extractField(content, "E059", "status") shouldBe "active"
    }

    test("0.9.7 error ledger: every entry has valid level, entry_type, and status") {
        val content = readLedger("error-code-ledger-0.9.7.yaml")
        val invalid = extractCodes(content).filter { code ->
            extractField(content, code, "level") !in allowedLevels ||
                extractField(content, code, "entry_type") !in allowedEntryTypes ||
                extractField(content, code, "status") !in allowedStatuses
        }
        invalid.shouldBeEmpty()
    }

    test("0.9.7 error ledger has no duplicate codes") {
        val content = readLedger("error-code-ledger-0.9.7.yaml")
        val codes = extractCodes(content)
        codes.size shouldBe codes.toSet().size
    }

    test("0.9.7 error ledger: active entries have test_path + evidence_paths and the referenced files exist") {
        val content = readLedger("error-code-ledger-0.9.7.yaml")
        val activeCodes = extractCodes(content).filter { code ->
            extractField(content, code, "status") == "active"
        }
        for (code in activeCodes) {
            val testPath = extractField(content, code, "test_path")
            testPath shouldNotBe null
            File(repoRoot, testPath!!).exists() shouldBe true
            hasEvidencePaths(content, code) shouldBe true
            for (src in extractEvidenceSources(content, code)) {
                File(repoRoot, src).exists() shouldBe true
            }
            for (pt in extractPathTypes(content, code)) {
                (pt in allowedPathTypes) shouldBe true
            }
        }
    }

    // ─── 0.9.7 Warning Ledger Validation ────────────────────────

    test("0.9.7 warning ledger exists with version 0.9.7") {
        val content = readLedger("warn-code-ledger-0.9.7.yaml")
        content shouldNotBe ""
        content shouldContain "version: \"0.9.7\""
    }

    test("0.9.7 warning ledger covers the new SQLite helper_table codes") {
        val content = readLedger("warn-code-ledger-0.9.7.yaml")
        val codes = extractCodes(content).toSet()
        // SQLite helper_table additions.
        codes.shouldContainElement("W119")
        codes.shouldContainElement("W120")
        codes.shouldContainElement("W121")
        codes.shouldContainElement("W122")
        codes.shouldContainElement("W124")
    }

    test("0.9.7 warning ledger: every entry has valid level, entry_type, and status") {
        val content = readLedger("warn-code-ledger-0.9.7.yaml")
        val invalid = extractCodes(content).filter { code ->
            extractField(content, code, "level") !in allowedLevels ||
                extractField(content, code, "entry_type") !in allowedEntryTypes ||
                extractField(content, code, "status") !in allowedStatuses
        }
        invalid.shouldBeEmpty()
    }

    test("0.9.7 warning ledger has no duplicate codes") {
        val content = readLedger("warn-code-ledger-0.9.7.yaml")
        val codes = extractCodes(content)
        codes.size shouldBe codes.toSet().size
    }

    test("0.9.7 warning ledger: active entries have test_path + evidence_paths and the referenced files exist") {
        val content = readLedger("warn-code-ledger-0.9.7.yaml")
        val activeCodes = extractCodes(content).filter { code ->
            extractField(content, code, "status") == "active"
        }
        for (code in activeCodes) {
            val testPath = extractField(content, code, "test_path")
            testPath shouldNotBe null
            File(repoRoot, testPath!!).exists() shouldBe true
            hasEvidencePaths(content, code) shouldBe true
            for (src in extractEvidenceSources(content, code)) {
                File(repoRoot, src).exists() shouldBe true
            }
            for (pt in extractPathTypes(content, code)) {
                (pt in allowedPathTypes) shouldBe true
            }
        }
    }

    // ─── 0.9.9 Warning Ledger Validation ────────────────────────

    test("0.9.9 warning ledger exists with version 0.9.9") {
        val content = readLedger("warn-code-ledger-0.9.9.yaml")
        content shouldNotBe ""
        content shouldContain "version: \"0.9.9\""
    }

    test("0.9.9 warning ledger covers the backfilled partition/index/prefix codes") {
        val content = readLedger("warn-code-ledger-0.9.9.yaml")
        val codes = extractCodes(content).toSet()
        for (code in listOf("W112", "W118", "W123", "W125", "W126")) {
            codes.contains(code) shouldBe true
        }
    }

    test("0.9.9 warning ledger has no duplicate codes") {
        val content = readLedger("warn-code-ledger-0.9.9.yaml")
        val codes = extractCodes(content)
        codes.size shouldBe codes.toSet().size
    }

    test("0.9.9 warning ledger: every entry has valid level, entry_type, and status") {
        val content = readLedger("warn-code-ledger-0.9.9.yaml")
        val invalid = extractCodes(content).filter { code ->
            extractField(content, code, "level") !in allowedLevels ||
                extractField(content, code, "entry_type") !in allowedEntryTypes ||
                extractField(content, code, "status") !in allowedStatuses
        }
        invalid.shouldBeEmpty()
    }

    test("0.9.9 warning ledger: active entries have test_path + evidence_paths and the referenced files exist") {
        val content = readLedger("warn-code-ledger-0.9.9.yaml")
        val activeCodes = extractCodes(content).filter { code ->
            extractField(content, code, "status") == "active"
        }
        for (code in activeCodes) {
            val testPath = extractField(content, code, "test_path")
            testPath shouldNotBe null
            File(repoRoot, testPath!!).exists() shouldBe true
            hasEvidencePaths(content, code) shouldBe true
            for (src in extractEvidenceSources(content, code)) {
                File(repoRoot, src).exists() shouldBe true
            }
            for (pt in extractPathTypes(content, code)) {
                (pt in allowedPathTypes) shouldBe true
            }
        }
    }

    // ─── 1.1.0 Error Ledger Validation ──────────────────────────

    test("1.1.0 error ledger exists with version 1.1.0") {
        val content = readLedger("error-code-ledger-1.1.0.yaml")
        content shouldNotBe ""
        content shouldContain "version: \"1.1.0\""
    }

    test("1.1.0 error ledger carries the 0.9.7 codes forward and adds the clustered-conflict code") {
        val previous = extractCodes(readLedger("error-code-ledger-0.9.7.yaml")).toSet()
        val current = extractCodes(readLedger("error-code-ledger-1.1.0.yaml")).toSet()
        current.containsAll(previous) shouldBe true
        current.contains("E066") shouldBe true
    }

    test("1.1.0 error ledger: active entries have test_path + evidence_paths and the referenced files exist") {
        val content = readLedger("error-code-ledger-1.1.0.yaml")
        val activeCodes = extractCodes(content).filter { code ->
            extractField(content, code, "status") == "active"
        }
        for (code in activeCodes) {
            val testPath = extractField(content, code, "test_path")
            testPath shouldNotBe null
            File(repoRoot, testPath!!).exists() shouldBe true
            hasEvidencePaths(content, code) shouldBe true
            for (src in extractEvidenceSources(content, code)) {
                File(repoRoot, src).exists() shouldBe true
            }
        }
    }

    test("1.17.0 error ledger records the Oracle E057 test and evidence") {
        val content = readLedger("error-code-ledger-1.17.0.yaml")
        val code = "E057"
        content shouldContain "version: \"1.17.0\""
        extractCodes(content).count { it == code } shouldBe 1
        extractField(content, code, "status") shouldBe "active"
        extractField(content, code, "level") shouldBe "error"
        extractField(content, code, "entry_type") shouldBe "standard"

        val testPath = requireNotNull(extractField(content, code, "test_path"))
        File(repoRoot, testPath).isFile shouldBe true
        File(repoRoot, testPath).readText() shouldContain "ORA-22848"
        val sources = extractEvidenceSources(content, code)
        sources.shouldNotBeEmpty()
        sources.all { File(repoRoot, it).isFile } shouldBe true
        extractPathTypes(content, code).toSet() shouldBe setOf("production", "test")
    }

    test("1.18.0 error ledger records unsupported exact equality indexes") {
        val content = readLedger("error-code-ledger-1.18.0.yaml")
        val code = "E057"
        content shouldContain "version: \"1.18.0\""
        extractCodes(content).count { it == code } shouldBe 1
        extractField(content, code, "status") shouldBe "active"
        val testPath = requireNotNull(extractField(content, code, "test_path"))
        File(repoRoot, testPath).readText() shouldContain "EQUALITY_INDEX_UNSUPPORTED"
        val evidence = extractEvidenceSources(content, code)
        evidence.shouldNotBeEmpty()
        evidence.all { File(repoRoot, it).isFile } shouldBe true
    }

    // ─── 1.1.0 Warning Ledger Validation ────────────────────────

    test("1.1.0 warning ledger exists with version 1.1.0") {
        val content = readLedger("warn-code-ledger-1.1.0.yaml")
        content shouldNotBe ""
        content shouldContain "version: \"1.1.0\""
    }

    test("1.1.0 warning ledger carries the 0.9.9 codes forward and adds the covering-index codes") {
        // Die Datei einer aelteren Version wird nicht mehr veraendert
        // (spec/ledger.md); die neue traegt deshalb den ganzen Stand.
        val previous = extractCodes(readLedger("warn-code-ledger-0.9.9.yaml")).toSet()
        val current = extractCodes(readLedger("warn-code-ledger-1.1.0.yaml")).toSet()
        current.containsAll(previous) shouldBe true
        current.contains("W142") shouldBe true
        current.contains("W143") shouldBe true
    }

    test("1.1.0 warning ledger has no duplicate codes") {
        val codes = extractCodes(readLedger("warn-code-ledger-1.1.0.yaml"))
        codes.size shouldBe codes.toSet().size
    }

    test("1.1.0 warning ledger: every entry has valid level, entry_type, and status") {
        val content = readLedger("warn-code-ledger-1.1.0.yaml")
        val invalid = extractCodes(content).filter { code ->
            extractField(content, code, "level") !in allowedLevels ||
                extractField(content, code, "entry_type") !in allowedEntryTypes ||
                extractField(content, code, "status") !in allowedStatuses
        }
        invalid.shouldBeEmpty()
    }

    test("1.1.0 warning ledger: active entries have test_path + evidence_paths and the referenced files exist") {
        val content = readLedger("warn-code-ledger-1.1.0.yaml")
        val activeCodes = extractCodes(content).filter { code ->
            extractField(content, code, "status") == "active"
        }
        for (code in activeCodes) {
            val testPath = extractField(content, code, "test_path")
            testPath shouldNotBe null
            File(repoRoot, testPath!!).exists() shouldBe true
            hasEvidencePaths(content, code) shouldBe true
            for (src in extractEvidenceSources(content, code)) {
                File(repoRoot, src).exists() shouldBe true
            }
            for (pt in extractPathTypes(content, code)) {
                (pt in allowedPathTypes) shouldBe true
            }
        }
    }
})
