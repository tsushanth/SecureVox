package com.securevox.app.data.local

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM guard (no device, no Robolectric) that keeps a schema change from ever wiping a user's recordings.
 * Rules and how to add a migration: docs/room-migrations.md.
 *
 * What it proves, from the files Room generates at build time and the production sources:
 *  - schema export is on, the current version's JSON is committed and matches the declared version
 *  - every shipped version's frozen baseline (src/test/resources/schema-baseline) still equals the schema Room
 *    generates for that version (so an entity edit without a version bump fails here)
 *  - a Migration chain reaches the current version from every supported version
 *  - no destructive fallback exists anywhere in production code, and the database is opened in one place only
 * It does NOT run a migration against real SQLite data: RoomMigrationFromSchemaTest (Robolectric, runs in
 * :app:testDebugUnitTest) and SecureVoxMigrationTest (instrumented, needs a device) do that.
 */
class RoomSafetyNetTest {

    private val projectDir = File(System.getProperty("securevox.projectDir") ?: "app").also {
        require(it.isDirectory) { "securevox.projectDir not found: $it" }
    }
    private val schemaDir = File(projectDir, "schemas/com.securevox.app.data.local.SecureVoxDatabase")
    private val baselineDir = File(projectDir, "src/test/resources/schema-baseline")
    private val mainSources = File(projectDir, "src/main/java")
    private val databaseSource = File(mainSources, "com/securevox/app/data/local/SecureVoxDatabase.kt")

    /**
     * Schema versions that reached users or are about to (current): each needs a committed JSON and a frozen baseline.
     * 2 = versionCode 2..32, 3 = 33..34, 5 = 35..43. Version 4 never left a development build (1.4.1 (34) was 3,
     * 1.5.0 (35) was 5) and version 1 (versionCode 1) predates every registered migration: see docs/room-migrations.md.
     */
    private val shippedVersions = listOf(2, 3, 5)

    private fun versionsIn(dir: File): List<Int> =
        dir.listFiles { f -> f.isFile && Regex("""\d+\.json""").matches(f.name) }
            .orEmpty().map { it.name.removeSuffix(".json").toInt() }.sorted()

    private fun declaredVersion(): Int =
        Regex("""version\s*=\s*(\d+)""").find(databaseSource.readText())?.groupValues?.get(1)?.toInt()
            ?: error("No `version = N` found in ${databaseSource.name}")

    @Test
    fun schemaExportIsEnabled() {
        assertTrue(
            "@Database must keep exportSchema = true",
            Regex("""exportSchema\s*=\s*true""").containsMatchIn(databaseSource.readText())
        )
    }

    @Test
    fun currentVersionHasCommittedSchemaJson() {
        val version = declaredVersion()
        val json = File(schemaDir, "$version.json")
        assertTrue("Missing committed schema ${json.path}. Build the app once and commit app/schemas.", json.isFile)
        val inFile = Regex(""""version"\s*:\s*(\d+)""").find(json.readText())?.groupValues?.get(1)?.toInt()
        assertEquals("Schema JSON version does not match the @Database version", version, inFile)
        assertEquals(
            "No schema JSON may be newer than the declared version $version (version moved backwards?)",
            version, versionsIn(schemaDir).max()
        )
    }

    @Test
    fun everyShippedVersionAndTheCurrentOneHaveSchemaAndFrozenBaseline() {
        for (v in shippedVersions + declaredVersion()) {
            assertTrue("Missing app/schemas/.../$v.json", File(schemaDir, "$v.json").isFile)
            assertTrue(
                "Missing src/test/resources/schema-baseline/$v.json (copy it in with the migration)",
                File(baselineDir, "$v.json").isFile
            )
        }
    }

    @Test
    fun generatedSchemaMatchesFrozenBaselineForEveryVersion() {
        val baselines = versionsIn(baselineDir)
        assertTrue("No frozen baselines found in $baselineDir", baselines.isNotEmpty())
        for (v in baselines) {
            val generatedFile = File(schemaDir, "$v.json")
            assertTrue("app/schemas/.../$v.json is missing but a frozen baseline exists", generatedFile.isFile)
            assertEquals(
                "Schema for version $v changed. Do not edit a released schema: bump the @Database " +
                    "version, add a Migration, a new schema JSON and a migration test (docs/room-migrations.md).",
                File(baselineDir, "$v.json").readText().trim(),
                generatedFile.readText().trim()
            )
        }
    }

    @Test
    fun migrationChainReachesCurrentVersionFromEverySupportedVersion() {
        val current = declaredVersion()
        val migrations = SecureVoxDatabase.ALL_MIGRATIONS.toList()
        for (m in migrations) {
            assertTrue("Migration ${m.startVersion}->${m.endVersion} must move forward", m.endVersion > m.startVersion)
            assertTrue("Migration ends past the current version $current", m.endVersion <= current)
        }
        for (start in SecureVoxDatabase.OLDEST_SUPPORTED_VERSION until current) {
            var at = start
            while (at < current) {
                val step = migrations.filter { it.startVersion == at }.maxByOrNull { it.endVersion }
                assertNotNull("No Migration path from version $start to $current (stuck at $at)", step)
                at = step!!.endVersion
            }
        }
        assertTrue(
            "OLDEST_SUPPORTED_VERSION must not be above the oldest shipped version with data to keep",
            SecureVoxDatabase.OLDEST_SUPPORTED_VERSION <= shippedVersions.min()
        )
    }

    @Test
    fun productionCodeHasNoDestructiveFallback() {
        val banned = Regex("""fallbackToDestructiveMigration\w*""")
        val offenders = mainSources.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .flatMap { f ->
                f.readLines().withIndex()
                    .filter { (_, line) ->
                        val t = line.trim()
                        !t.startsWith("//") && !t.startsWith("*") && !t.startsWith("/*") && banned.containsMatchIn(line)
                    }
                    .map { (i, line) -> "${f.relativeTo(projectDir).path}:${i + 1}: ${line.trim()}" }
            }.toList()
        assertTrue(
            "Destructive fallback would wipe user recordings on a missing migration:\n" + offenders.joinToString("\n"),
            offenders.isEmpty()
        )
    }

    @Test
    fun productionBuilderIsTheOnlyRoomDatabaseBuilder() {
        val callers = mainSources.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "SecureVoxDatabase.kt" }
            .filter { Regex("""Room\s*\.\s*(databaseBuilder|inMemoryDatabaseBuilder)""").containsMatchIn(it.readText()) }
            .map { it.name }.toList()
        assertTrue("Open the database only through SecureVoxDatabase.databaseBuilder(): $callers", callers.isEmpty())
    }

    @Test
    fun noRawSqlOutsideTheMigrationFileTouchesSchema() {
        // Manual DDL anywhere else would change the schema without a version bump and without a schema JSON.
        val ddl = Regex("""(?i)\b(ALTER\s+TABLE|CREATE\s+TABLE|DROP\s+TABLE|CREATE\s+INDEX|DROP\s+INDEX)\b""")
        val offenders = mainSources.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "SecureVoxDatabase.kt" }
            .flatMap { f ->
                f.readLines().withIndex()
                    .filter { (_, line) -> line.contains("\"") && ddl.containsMatchIn(line) }
                    .map { (i, line) -> "${f.relativeTo(projectDir).path}:${i + 1}: ${line.trim()}" }
            }.toList()
        assertTrue("Schema-changing SQL outside SecureVoxDatabase.kt:\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }
}
