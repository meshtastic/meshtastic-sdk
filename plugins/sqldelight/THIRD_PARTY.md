# Third-party code

`src/app/cash/sqldelight/core/` is copied unchanged from SQLDelight 2.4.1
(`sqldelight-gradle-plugin/src/main/kotlin/app/cash/sqldelight/core/`, Copyright Square, Inc.), under the Apache
License 2.0 in `LICENSE-APACHE-2.0`. It is the compiler's command-line environment, which SQLDelight ships only inside
its Gradle plugin artifact; depending on that artifact would put Gradle's own dependencies on this plugin's classpath.

Copy both files again from the same path at the new tag whenever the catalog's `sqldelight` version moves.

The rest of this plugin is GPL-3.0-or-later.
