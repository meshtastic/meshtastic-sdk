package abitool

import org.jetbrains.kotlin.abi.tools.AbiFilters
import org.jetbrains.kotlin.abi.tools.AbiTools
import org.jetbrains.kotlin.abi.tools.KlibTarget
import java.io.File
import kotlin.system.exitProcess

// Usage: abitool <dump|check> <buildDir> <repoRoot> <module>...
// Reads <repoRoot>/<module>/api/jvm/<module>.api, api/android/<module>.api and api/<module>.klib.api (the Gradle layout).
// The Toolchain names klibs <group>:<artifactId> (org.meshtastic:sdk-<module>), Gradle used <group>:<module>; the header line is
// normalized to the committed form here and the real names are compared with `./kotlin tool klib`.
// dump writes them; check compares and exits 1 on drift.
private val internalFilter = AbiFilters(emptySet(), setOf("**.internal.**"), emptySet(), emptySet())

fun main(args: Array<String>) {
    require(args.size >= 4) { "usage: abitool <dump|check> <buildDir> <repoRoot> <module>..." }
    val mode = args[0]
    val tasks = File(args[1], "tasks")
    val root = File(args[2])
    val tools = AbiTools.getInstance()
    var failed = false

    for (module in args.drop(3)) {
        val api = File(root, "$module/api")
        fun jvmDump(taskDir: String): String {
            val jar = File(tasks, "$taskDir/$module-jvm.jar")
            require(jar.exists()) { "missing $jar: run ./kotlin build first" }
            return StringBuilder().also { tools.printJvmDump(it, listOf(jar), internalFilter) }.toString()
        }

        val prefix = "_${module}_compile"
        val klibs = tasks.listFiles()!!
            .filter { it.name.startsWith(prefix) && !it.name.contains("Test") && !it.name.endsWith("Release") }
            .mapNotNull { dir -> File(dir, "$module.klib").takeIf { it.exists() }?.let { dir.name.removePrefix(prefix).removeSuffix("Debug") to it } }
            .filter { (name, _) -> name != "Jvm" && name != "Android" && !name.startsWith("Metadata") }
            .sortedBy { it.first }
        val merged = tools.createKlibDump()
        for ((name, klib) in klibs) {
            merged.merge(tools.extractKlibAbi(klib, KlibTarget(name.replaceFirstChar { it.lowercase() }), internalFilter))
        }

        val outputs = mapOf(
            File(api, "jvm/$module.api") to jvmDump("_${module}_jarJvm"),
            File(api, "android/$module.api") to jvmDump("_${module}_jarAndroidDebug"),
            File(api, "$module.klib.api") to merged.print(StringBuilder()).toString().replace(
                "// Library unique name: <org.meshtastic:sdk-$module>",
                "// Library unique name: <org.meshtastic:$module>",
            ),
        )
        when (mode) {
            "dump" -> outputs.forEach { (file, text) -> file.parentFile.mkdirs(); file.writeText(text) }
            "check" -> {
                val tmp = File.createTempFile("abi", "").also { it.delete(); it.mkdirs() }
                for ((file, text) in outputs) {
                    val actual = File(tmp, file.name).also { it.writeText(text) }
                    val diff = tools.filesDiff(file, actual)
                    if (diff != null) { println("$module: ${file.relativeTo(root)}\n$diff"); failed = true }
                }
                if (!failed) println("ABI check passed for $module (${klibs.size} klib targets)")
            }
            else -> error("unknown mode $mode")
        }
    }
    if (failed) exitProcess(1)
}
