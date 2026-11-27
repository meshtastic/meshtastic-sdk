package org.meshtastic.sqd

import app.cash.sqldelight.core.SqlDelightCompilationUnit
import app.cash.sqldelight.core.SqlDelightDatabaseName
import app.cash.sqldelight.core.SqlDelightDatabaseOptions
import app.cash.sqldelight.core.SqlDelightEnvironment
import app.cash.sqldelight.core.SqlDelightSourceFolder
import app.cash.sqldelight.dialects.sqlite_3_18.SqliteDialect
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.io.File
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively

private data class Options(
    override val packageName: String,
    override val className: String,
    override val dependencies: List<SqlDelightDatabaseName> = emptyList(),
    override val deriveSchemaFromMigrations: Boolean = false,
    override val treatNullAsUnknownForEquality: Boolean = false,
    override val generateAsync: Boolean = false,
    override val expandSelectStar: Boolean = true,
    override val codegenExcludedColumns: Set<String> = emptySet(),
) : SqlDelightDatabaseOptions

private data class Folder(override val folder: File, override val dependency: Boolean = false) : SqlDelightSourceFolder

private data class Unit(
    override val name: String,
    override val sourceFolders: Set<SqlDelightSourceFolder>,
    override val outputDirectoryFile: File,
) : SqlDelightCompilationUnit

/** Mirrors meshtastic-sdk storage-sqldelight's `MeshDatabase`: default sqlite dialect, generateAsync. */
@OptIn(ExperimentalPathApi::class)
@TaskAction
fun generateSqlDelight(@Input sqlDir: Path, @Output out: Path) {
    out.deleteRecursively(); out.createDirectories()
    val env = SqlDelightEnvironment(
        properties = Options(
            packageName = "org.meshtastic.sdk.storage.sqldelight.internal",
            className = "MeshDatabase",
            generateAsync = true,
        ),
        compilationUnit = Unit("commonMain", setOf(Folder(sqlDir.toFile())), out.toFile()),
        verifyMigrations = false,
        dialect = SqliteDialect(),
        moduleName = "storage-sqldelight",
    )
    val status = env.generateSqlDelightFiles { println(it) }
    if (status is SqlDelightEnvironment.CompilationStatus.Failure) error("SQLDelight failed: ${status.errors}")
}
