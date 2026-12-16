/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.MultiUsageError
import com.github.ajalt.clikt.core.PrintHelpMessage
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.obj
import com.github.ajalt.clikt.core.parse
import com.github.ajalt.clikt.core.requireObject
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.output.ParameterFormatter
import com.github.ajalt.clikt.parameters.groups.OptionGroup
import com.github.ajalt.clikt.parameters.options.RawOption
import com.github.ajalt.clikt.parameters.options.convert
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.options.versionOption
import com.github.ajalt.clikt.parameters.types.choice
import org.meshtastic.cli.cmd.ConformanceCmd
import org.meshtastic.cli.cmd.EventsCmd
import org.meshtastic.cli.cmd.FirmwareCmd
import org.meshtastic.cli.cmd.HealthCmd
import org.meshtastic.cli.cmd.InfoCmd
import org.meshtastic.cli.cmd.LogsCmd
import org.meshtastic.cli.cmd.McpCmd
import org.meshtastic.cli.cmd.NodesCmd
import org.meshtastic.cli.cmd.PacketsCmd
import org.meshtastic.cli.cmd.ProbeCmd
import org.meshtastic.cli.cmd.ScanCmd
import org.meshtastic.cli.cmd.SendCmd
import org.meshtastic.cli.cmd.TuiCmd
import org.meshtastic.cli.internal.DEFAULT_CONNECT_TIMEOUT_MS
import org.meshtastic.cli.internal.ExitCodes
import org.meshtastic.cli.internal.Output
import org.meshtastic.cli.internal.SdkLogging
import org.meshtastic.cli.internal.envelopeStream
import org.meshtastic.cli.internal.parseDurationMs
import org.meshtastic.sdk.LogLevel
import org.meshtastic.sdk.TransportTarget
import kotlin.system.exitProcess

/**
 * `cli` — Meshtastic physical test harness. Clikt owns argv parsing and `--help` generation,
 * [runCli] the exit codes; subcommands live in [org.meshtastic.cli.cmd].
 *
 * Pass `--json` at root level to switch every subcommand to line-delimited NDJSON envelopes
 * (see [Output] for the contract). Per-subcommand `--timeout`/`--transport` flags are shared
 * via [TransportOptions] so the spelling never drifts across commands.
 */
internal class CliRoot : CliktCommand(name = "cli") {
    init {
        versionOption(CLI_VERSION)
        subcommands(
            ScanCmd(),
            InfoCmd(),
            NodesCmd(),
            PacketsCmd(),
            EventsCmd(),
            LogsCmd(),
            HealthCmd(),
            SendCmd(),
            ProbeCmd(),
            TuiCmd(),
            ConformanceCmd(),
            FirmwareCmd(),
            McpCmd(),
        )
    }

    override fun help(context: Context) = """
        Meshtastic physical test harness — drive any transport against any device.

        Pass --json at root level to emit line-delimited JSON envelopes instead of human text.
    """.trimIndent()

    val json by option("--json", help = "Emit NDJSON envelopes on stdout instead of human text.").flag()
    val log by option(
        "--log",
        help = "Write the SDK's log lines at this level and above to stderr.",
        metavar = "LEVEL",
    ).choice(
        "verbose" to LogLevel.VERBOSE,
        "debug" to LogLevel.DEBUG,
        "info" to LogLevel.INFO,
        "warn" to LogLevel.WARN,
        "error" to LogLevel.ERROR,
    )
    val protocolLog by option(
        "--protocol-log",
        help = "Write a line to stderr for every frame sent and received: envelope and routing, never payload.",
    ).flag()

    override fun run() {
        currentContext.obj = CliConfig(
            out = Output(json = json, sdkLogging = SdkLogging(log ?: LogLevel.NONE, protocolLog)),
        )
    }
}

/** Per-invocation shared state passed down through Clikt's [Context.obj]. */
internal data class CliConfig(val out: Output)

/** Shared base class: exposes [out] and a tiny [exit] helper for non-zero exit codes. */
internal abstract class BaseCommand(name: String) : CliktCommand(name = name) {
    private val config by requireObject<CliConfig>()
    internal val out: Output get() = config.out
    internal fun exit(code: Int): Nothing = throw ProgramResult(code)
}

/**
 * Shared `--transport`/`--timeout` pair mixed into every session-opening subcommand. Single
 * source of truth for the transport-spec flag eliminates the historical drift between
 * `tui`/`probe`/`info` etc.
 */
internal class TransportOptions : OptionGroup(name = "Transport") {
    val transport by option(
        "--transport",
        help = "ble:NEEDLE | tcp:HOST[:PORT] | serial:PORT[:BAUD]",
        metavar = "SPEC",
    ).convert { spec ->
        TransportTarget.parse(spec) ?: fail(
            "malformed transport '$spec' (expected ble:NEEDLE | tcp:HOST[:PORT] | serial:PORT[:BAUD])",
        )
    }.required()

    val timeoutMs by option(
        "--timeout",
        help = "Connect timeout as 30s / 5m / 2000ms (default ${DEFAULT_CONNECT_TIMEOUT_MS}ms).",
        metavar = "DURATION",
    ).durationMs(DEFAULT_CONNECT_TIMEOUT_MS)
}

/** Extension: parse a duration-literal option into ms, with a compile-time default. */
internal fun RawOption.durationMs(default: Long) =
    convert { raw -> parseDurationMs(raw) ?: fail("bad duration '$raw'") }.default(default)

/** Extension: parse a duration-literal option into ms; null when unset. */
internal fun RawOption.optionalDurationMs() = convert { raw -> parseDurationMs(raw) ?: fail("bad duration '$raw'") }

internal const val CLI_VERSION = "0.2.0-dev"

/**
 * Parses and runs [args] on [root] and returns the process exit code. Clikt exits 1 for its own usage
 * errors and 0 for a missing subcommand; the CLI's contract is [ExitCodes.USAGE], with `error` and `done`
 * envelopes under a root-level `--json`.
 */
internal fun runCli(args: Array<String>, root: CliktCommand = CliRoot()): Int {
    val json = "--json" in args.takeWhile { it.startsWith("-") }
    val stdout = System.out
    if (json) {
        // Envelopes keep stdout; any other print in the process, such as Kable's logs on the JVM, goes to stderr.
        envelopeStream = stdout
        System.setOut(System.err)
    }
    return try {
        root.parse(args)
        ExitCodes.OK
    } catch (e: CliktError) {
        val problem = e.usageProblem()
        if (problem != null && json) {
            val out = Output(json = true)
            out.error("usage", problem)
            out.done("usage", ExitCodes.USAGE)
        } else {
            root.echoFormattedHelp(e)
        }
        if (problem != null) ExitCodes.USAGE else e.statusCode
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        // A command that dies still owes a --json consumer its closing envelopes.
        val out = Output(json)
        out.diag(e.stackTraceToString())
        out.error("internal", "${e::class.simpleName}: ${e.message}")
        out.done("internal", ExitCodes.FAILURE)
        ExitCodes.FAILURE
    } finally {
        if (json) {
            System.setOut(stdout)
            envelopeStream = null
        }
    }
}

/** What the caller got wrong, or null when this is not a usage error. Clikt answers a missing subcommand with help. */
private fun CliktError.usageProblem(): String? = when (this) {
    is MultiUsageError -> errors.joinToString("; ") { it.usageProblem().orEmpty() }

    is UsageError -> context?.let { formatMessage(it.localization, ParameterFormatter.Plain) } ?: message
        ?: "usage error"

    is PrintHelpMessage -> if (error) "missing subcommand" else null

    else -> null
}

/** Executable entry point. */
fun main(args: Array<String>) {
    val code = runCli(args)
    // Kable's threads can outlive the command; nothing they print may follow `done` on a --json stdout.
    if ("--json" in args.takeWhile { it.startsWith("-") }) System.setOut(System.err)
    if (code != ExitCodes.OK) exitProcess(code)
}
