// SPDX-License-Identifier: GPL-3.0-or-later
//
// Migration verification and schema snapshots follow VerifyMigrationTask and GenerateSchemaTask of SQLDelight's Gradle
// plugin (Copyright Square, Inc., Apache-2.0), so a module gets the same verdicts from either build. The compiler
// environment under app/cash/sqldelight/core is that plugin's own, copied unchanged: see THIRD_PARTY.md.
package org.meshtastic.toolchain.sqldelight

import app.cash.sqldelight.core.SqlDelightCompilationUnit
import app.cash.sqldelight.core.SqlDelightDatabaseName
import app.cash.sqldelight.core.SqlDelightDatabaseOptions
import app.cash.sqldelight.core.SqlDelightEnvironment
import app.cash.sqldelight.core.SqlDelightSourceFolder
import app.cash.sqldelight.core.lang.SqlDelightQueriesFile
import app.cash.sqldelight.core.lang.util.forInitializationStatements
import app.cash.sqldelight.core.lang.util.rawSqlText
import app.cash.sqldelight.dialect.api.SqlDelightDialect
import app.cash.sqlite.migrations.CatalogDatabase
import app.cash.sqlite.migrations.ObjectDifferDatabaseComparator
import app.cash.sqlite.migrations.findDatabaseFiles
import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.io.File
import java.nio.file.Path
import java.sql.DriverManager
import java.util.ServiceLoader
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.moveTo
import kotlin.io.path.deleteRecursively
import kotlin.io.path.isDirectory

private data class Options(
    override val packageName: String,
    override val className: String,
    override val dependencies: List<SqlDelightDatabaseName>,
    override val deriveSchemaFromMigrations: Boolean,
    override val treatNullAsUnknownForEquality: Boolean,
    override val generateAsync: Boolean,
    override val expandSelectStar: Boolean,
    override val codegenExcludedColumns: Set<String>,
) : SqlDelightDatabaseOptions

private data class Folder(override val folder: File, override val dependency: Boolean = false) : SqlDelightSourceFolder

private data class CompilationUnit(
    override val name: String,
    override val sourceFolders: Set<SqlDelightSourceFolder>,
    override val outputDirectoryFile: File,
) : SqlDelightCompilationUnit

private val pluginClassLoader: ClassLoader = SqlDelightEnvironment::class.java.classLoader

/** The compiler over `<module>/sqldelight`, with the dialect on the plugin's classpath. */
private fun environment(settings: Settings, sqlDir: Path, moduleName: String, out: Path): SqlDelightEnvironment {
    check(settings.databaseName.isNotBlank() && settings.packageName.isNotBlank()) {
        "sqldelight: set `databaseName` and `packageName` under `plugins: sqldelight:` in $moduleName/module.yaml"
    }
    check(sqlDir.isDirectory()) { "sqldelight: $moduleName has no sqldelight/ directory for its .sq files" }
    return SqlDelightEnvironment(
        properties = Options(
            packageName = settings.packageName,
            className = settings.databaseName,
            dependencies = emptyList(),
            deriveSchemaFromMigrations = settings.deriveSchemaFromMigrations,
            treatNullAsUnknownForEquality = settings.treatNullAsUnknownForEquality,
            generateAsync = settings.generateAsync,
            expandSelectStar = settings.expandSelectStar,
            codegenExcludedColumns = settings.codegenExcludedColumns.toSet(),
        ),
        compilationUnit = CompilationUnit("commonMain", setOf(Folder(sqlDir.toFile())), out.toFile()),
        verifyMigrations = settings.verifyMigrations,
        dialect = ServiceLoader.load(SqlDelightDialect::class.java, pluginClassLoader).first(),
        moduleName = moduleName,
    )
}

/** SchemaCrawler narrates every step at INFO; held here because `java.util.logging` keeps loggers weakly. */
private val quietLoggers = listOf("schemacrawler", "us.fatehi").map { Logger.getLogger(it).apply { level = Level.WARNING } }

/** The SQLite JDBC driver registers itself when loaded, and `DriverManager` only serves a caller that can see it. */
private fun loadSqliteDriver() {
    check(quietLoggers.isNotEmpty())
    Class.forName("org.sqlite.JDBC", true, pluginClassLoader)
}

/** Generates the database, query and model classes into [out], which the module compiles as common sources. */
@OptIn(ExperimentalPathApi::class)
@TaskAction
fun generateSqlDelight(settings: Settings, @Input sqlDir: Path, moduleName: String, @Output out: Path) {
    out.deleteRecursively()
    out.createDirectories()
    environment(settings, sqlDir, moduleName, out).use { environment ->
        val status = environment.generateSqlDelightFiles { }
        if (status is SqlDelightEnvironment.CompilationStatus.Failure) {
            error("SQLDelight failed with dialect ${environment.dialect::class.qualifiedName}:\n" + status.errors.joinToString("\n"))
        }
    }
}

/**
 * Applies the migrations to every `.db` snapshot and fails when the result differs from the schema the `.sq` files
 * declare, or when the migration versions have a gap.
 */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun verifySqlDelightMigrations(settings: Settings, @Input sqlDir: Path, moduleName: String, @Output workDir: Path) {
    if (settings.deriveSchemaFromMigrations) {
        println("sqldelight: the schema derives from the migrations, so there is nothing to verify them against; skipped")
        return
    }
    environment(settings, sqlDir, moduleName, workDir.resolve("generated")).use { verify(it, settings, sqlDir, moduleName, workDir) }
}

@OptIn(ExperimentalPathApi::class)
private fun verify(environment: SqlDelightEnvironment, settings: Settings, sqlDir: Path, moduleName: String, workDir: Path) {
    if (!environment.dialect.isSqlite) {
        println("sqldelight: migrations are verified for SQLite dialects only; skipped")
        return
    }
    loadSqliteDriver()
    workDir.deleteRecursively()
    workDir.createDirectories()
    val current = currentSchema(environment)
    val snapshots = sequenceOf(sqlDir.toFile()).findDatabaseFiles().toList()
    check(!settings.verifyMigrations || snapshots.isNotEmpty()) {
        "verifyMigrations needs a .db snapshot under sqldelight/: run `./kotlin do generateSqlDelightSchema -m $moduleName`"
    }
    snapshots.forEach { snapshot ->
        val migrated = migratedSchema(environment, snapshot, workDir)
        val comparator = ObjectDifferDatabaseComparator(
            ignoreDefinitions = !settings.verifyDefinitions,
            circularReferenceExceptionLogger = { },
        )
        val report = buildString(comparator.compare(current, migrated)::printTo)
        check(report.isEmpty()) {
            "Error migrating from ${snapshot.name}, fresh database looks different from migration database:\n$report"
        }
    }
    var last: Long? = null
    environment.forMigrationFiles { migration ->
        val expected = last?.plus(1) ?: migration.version
        check(migration.version == expected) { "Gap in migrations detected. Expected migration $expected, got ${migration.version}." }
        last = migration.version
    }
    println("sqldelight: the migrations bring ${snapshots.size} snapshot(s) of $moduleName to the current schema")
}

/** The schema a fresh database gets from the `.sq` files. */
private fun currentSchema(environment: SqlDelightEnvironment): CatalogDatabase {
    val statements = ArrayList<CatalogDatabase.InitStatement>()
    queryFiles(environment).forInitializationStatements(environment.dialect.allowsReferenceCycles) { sql ->
        statements.add(CatalogDatabase.InitStatement(sql, "Error compiling $sql"))
    }
    return CatalogDatabase.withInitStatements(statements)
}

private fun queryFiles(environment: SqlDelightEnvironment): List<SqlDelightQueriesFile> {
    val files = ArrayList<SqlDelightQueriesFile>()
    environment.forSourceFiles { file -> if (file is SqlDelightQueriesFile) files.add(file) }
    return files
}

/** The schema of [snapshot] after every migration from its version on, run against a copy. */
private fun migratedSchema(environment: SqlDelightEnvironment, snapshot: File, workDir: Path): CatalogDatabase {
    val version = snapshot.nameWithoutExtension.toLong()
    val copy = snapshot.copyTo(workDir.resolve(snapshot.name).toFile(), overwrite = true)
    val statements = ArrayList<CatalogDatabase.InitStatement>()
    environment.forMigrationFiles { migration ->
        check(migration.name.any { it in '0'..'9' }) {
            "Migration files must have an integer value somewhere in their filename but ${migration.name} does not."
        }
        if (version > migration.version) return@forMigrationFiles
        migration.sqlStmtList!!.stmtList.forEach { statement ->
            statements.add(CatalogDatabase.InitStatement(statement.rawSqlText(), "Error compiling ${migration.name}"))
        }
    }
    return CatalogDatabase.fromFile(copy.absolutePath, statements).also { copy.delete() }
}

/** Writes `<version>.db`, the snapshot a later migration is verified against, where version is the newest migration's plus one. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun generateSqlDelightSchema(settings: Settings, @Input sqlDir: Path, moduleName: String, moduleDir: String) {
    check(!settings.deriveSchemaFromMigrations) {
        "generateSqlDelightSchema has nothing to snapshot with deriveSchemaFromMigrations: the migrations are the schema"
    }
    val outDir = Path.of(moduleDir).resolve(settings.schemaOutputDir).normalize()
    environment(settings, sqlDir, moduleName, outDir).use { environment ->
        loadSqliteDriver()
        var version = 1L
        environment.forMigrationFiles { migration -> version = maxOf(version, migration.version + 1) }
        outDir.createDirectories()
        val snapshot = outDir.resolve("$version.db")
        // Written beside the snapshot and moved over it, so a failing statement leaves the committed one alone.
        val draft = outDir.resolve("$version.db.tmp")
        draft.deleteIfExists()
        try {
            DriverManager.getConnection("jdbc:sqlite:$draft").use { connection ->
                queryFiles(environment).forInitializationStatements(environment.dialect.allowsReferenceCycles) { sql ->
                    connection.prepareStatement(sql).use { it.execute() }
                }
            }
            draft.moveTo(snapshot, overwrite = true)
        } finally {
            draft.deleteIfExists()
        }
        println("wrote $snapshot")
    }
}
