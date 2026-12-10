// SPDX-License-Identifier: GPL-3.0-or-later
package org.meshtastic.toolchain.sqldelight

import org.jetbrains.amper.plugins.Configurable

/** One database per module, with the options of the SQLDelight Gradle plugin's `databases { create(...) }` block. */
@Configurable
interface Settings {
    /** The generated database class, such as `AppDatabase`. Required. */
    val databaseName: String get() = ""

    /** The package of the generated database class; the `.sq` files sit under its path in `sqldelight/`. Required. */
    val packageName: String get() = ""

    /** Generate suspending queries, for drivers that are asynchronous. */
    val generateAsync: Boolean get() = false

    /**
     * Take the schema from the `.sqm` migrations instead of the `CREATE` statements in `.sq` files. The check and
     * `generateSqlDelightSchema` have nothing to compare then, as in the Gradle plugin, which registers neither task.
     */
    val deriveSchemaFromMigrations: Boolean get() = false

    val treatNullAsUnknownForEquality: Boolean get() = false

    val expandSelectStar: Boolean get() = true

    /** Columns left out of generated data classes and `SELECT *` expansions, as `table.column`. */
    val codegenExcludedColumns: List<String> get() = emptyList()

    /**
     * Compile the `.sqm` migrations with the build, so an error in one fails it, and fail the check when no `.db`
     * snapshot exists. The check compares every snapshot it finds whether or not this is set.
     */
    val verifyMigrations: Boolean get() = false

    /** Compare view, trigger and index definitions as well as tables when verifying a migration. */
    val verifyDefinitions: Boolean get() = true

    /** Where `generateSqlDelightSchema` writes `<version>.db`, relative to the module directory. */
    val schemaOutputDir: String get() = "sqldelight/databases"
}
