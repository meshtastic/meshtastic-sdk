/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.obj
import com.github.ajalt.clikt.core.parse
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.ByteString
import org.meshtastic.cli.cmd.endStream
import org.meshtastic.cli.cmd.install
import org.meshtastic.cli.cmd.withSession
import org.meshtastic.cli.internal.ExitCodes
import org.meshtastic.cli.internal.Output
import org.meshtastic.cli.internal.SessionHandle
import org.meshtastic.cli.internal.SessionResult
import org.meshtastic.cli.internal.StreamEnd
import org.meshtastic.sdk.InMemoryStorageProvider
import org.meshtastic.sdk.RadioClient
import org.meshtastic.sdk.TransportIdentity
import org.meshtastic.sdk.firmwareupdate.FirmwareImage
import org.meshtastic.sdk.firmwareupdate.FirmwareUpdater
import org.meshtastic.sdk.firmwareupdate.MeshLink
import org.meshtastic.sdk.firmwareupdate.RadioClientMeshLink
import org.meshtastic.sdk.firmwareupdate.UpdateEvent
import org.meshtastic.sdk.firmwareupdate.UpdateFailure
import org.meshtastic.sdk.testing.FakeRadioTransport
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Runs [block] and returns its result with what it printed on stdout. */
internal inline fun <T> capturingStdout(block: () -> T): Pair<T, String> {
    val real = System.out
    val captured = ByteArrayOutputStream()
    System.setOut(PrintStream(captured, true))
    val result = try {
        block()
    } finally {
        System.setOut(real)
    }
    return result to captured.toString()
}

/** Runs [block] and returns its result with the envelopes it printed on stdout. */
internal inline fun <T> capturingEnvelopes(block: () -> T): Pair<T, List<JsonObject>> {
    val (result, stdout) = capturingStdout(block)
    return result to stdout.lines().filter { it.isNotBlank() }.map { Json.parseToJsonElement(it).jsonObject }
}

internal fun JsonObject.type(): String = getValue("type").jsonPrimitive.content
internal fun JsonObject.data(key: String): String = getValue("data").jsonObject.getValue(key).jsonPrimitive.content

/** The exit codes of `ExitCodes` and the README's table, at the entry point every invocation goes through. */
class CliExitTest {
    @Test
    fun `a usage error exits 2`() {
        assertEquals(ExitCodes.USAGE, runCli(arrayOf("send", "text")))
        assertEquals(ExitCodes.USAGE, runCli(arrayOf("info", "--transport", "wat")))
        assertEquals(
            ExitCodes.USAGE,
            runCli(arrayOf("packets", "--transport", "tcp:127.0.0.1:1", "--filter", "form=1")),
        )
    }

    @Test
    fun `probe all skips a blank target`() {
        // The README's example passes an empty string for each transport that is not wired up.
        val (code, envelopes) = capturingEnvelopes {
            runCli(arrayOf("--json", "probe", "all", "--serial", "", "--tcp", "", "--runs", "1"))
        }
        assertEquals(ExitCodes.USAGE, code)
        assertEquals(listOf("error", "done"), envelopes.map { it.type() })
    }

    @Test
    fun `help exits 0`() {
        val (code, _) = capturingStdout { runCli(arrayOf("send", "text", "--help")) }
        assertEquals(ExitCodes.OK, code)
    }

    @Test
    fun `a usage error under --json ends with error and done envelopes`() {
        val (code, envelopes) = capturingEnvelopes { runCli(arrayOf("--json", "send", "text")) }
        assertEquals(ExitCodes.USAGE, code)
        assertEquals(listOf("error", "done"), envelopes.map { it.type() })
        assertEquals("usage", envelopes[0].data("code"))
        // Two options are missing at once, and the message still names them.
        assertTrue("--message" in envelopes[0].data("message"))
        assertEquals(ExitCodes.USAGE, envelopes[1].getValue("data").jsonObject.getValue("exit").jsonPrimitive.int)
    }

    @Test
    fun `a missing subcommand is a usage error`() {
        val (code, envelopes) = capturingEnvelopes { runCli(arrayOf("--json", "send")) }
        assertEquals(ExitCodes.USAGE, code)
        assertEquals(listOf("error", "done"), envelopes.map { it.type() })
        assertEquals("usage", envelopes[0].data("code"))
    }

    @Test
    fun `under --json a library's print goes to stderr and stdout holds only envelopes`() {
        val (code, envelopes) = capturingEnvelopes {
            val stdout = System.out
            runCli(arrayOf("--json", "prints"), Root().subcommands(Prints())).also { assertSame(stdout, System.out) }
        }
        assertEquals(ExitCodes.OK, code)
        assertEquals(listOf("info"), envelopes.map { it.type() })
    }

    private class Root : CliktCommand(name = "root") {
        private val json by option("--json").flag()

        override fun run() {
            currentContext.obj = CliConfig(out = Output(json = json))
        }
    }

    private fun session(): SessionResult {
        val client = RadioClient.Builder()
            .transport(FakeRadioTransport(identity = TransportIdentity("fake:cli")))
            .storage(InMemoryStorageProvider())
            .build()
        return SessionResult.Ready(SessionHandle(client, "fake"))
    }

    private inner class TimesOut : BaseCommand(name = "times-out") {
        override fun run() = runBlocking {
            withSession(session(), "send") {
                out.done("timeout", ExitCodes.TIMEOUT)
                exit(ExitCodes.TIMEOUT)
            }
        }
    }

    private class Prints : BaseCommand(name = "prints") {
        override fun run() {
            // Kable logs this way on the JVM.
            println("[W/Kable/Scanner]: Unable to deliver advertisement event")
            out.emit("info") { put("nodeCount", 1) }
        }
    }

    private inner class Throws : BaseCommand(name = "throws") {
        override fun run() = runBlocking {
            withSession(session(), "send") { error("boom") }
        }
    }

    private inner class Drops : BaseCommand(name = "drops") {
        override fun run() = runBlocking {
            withSession(session(), "packets") { endStream(StreamEnd.DISCONNECT) }
        }
    }

    private inner class UpdateFails : BaseCommand(name = "update-fails") {
        override fun run() = runBlocking {
            val refused = UpdateEvent.Failed(UpdateFailure.DeviceRefused("busy"), nothingWritten = true)
            val updater = object : FirmwareUpdater {
                override fun update(image: FirmwareImage, address: String, mesh: MeshLink) =
                    flowOf(UpdateEvent.Connecting(attempt = 1, attempts = 3), refused)
            }
            val client = (session() as SessionResult.Ready).session.client
            install(updater, FirmwareImage.Esp32(ByteString.EMPTY), "AA:BB:CC:DD:EE:FF", RadioClientMeshLink(client))
        }
    }

    private class Dies : BaseCommand(name = "dies") {
        override fun run(): Unit = error("boom")
    }

    @Test
    fun `an exit a session command already reported keeps its code and its one done envelope`() {
        val (thrown, envelopes) = capturingEnvelopes {
            assertFailsWith<ProgramResult> { Root().subcommands(TimesOut()).parse(arrayOf("--json", "times-out")) }
        }
        assertEquals(ExitCodes.TIMEOUT, thrown.statusCode)
        assertEquals(listOf("done"), envelopes.map { it.type() })
    }

    @Test
    fun `a failure inside a session command is reported once and exits 1`() {
        val (thrown, envelopes) = capturingEnvelopes {
            assertFailsWith<ProgramResult> { Root().subcommands(Throws()).parse(arrayOf("--json", "throws")) }
        }
        assertEquals(ExitCodes.FAILURE, thrown.statusCode)
        assertEquals(listOf("error", "done"), envelopes.map { it.type() })
        assertEquals("send", envelopes[0].data("code"))
    }

    @Test
    fun `a stream whose radio link went down exits 1 after error and done envelopes`() {
        val (thrown, envelopes) = capturingEnvelopes {
            assertFailsWith<ProgramResult> { Root().subcommands(Drops()).parse(arrayOf("--json", "drops")) }
        }
        assertEquals(ExitCodes.FAILURE, thrown.statusCode)
        assertEquals(listOf("error", "done"), envelopes.map { it.type() })
        assertEquals("disconnect", envelopes[1].data("reason"))
    }

    @Test
    fun `a failed firmware update exits 1 after an error saying whether anything was written`() {
        val (thrown, envelopes) = capturingEnvelopes {
            assertFailsWith<ProgramResult> {
                Root().subcommands(UpdateFails()).parse(arrayOf("--json", "update-fails"))
            }
        }
        assertEquals(ExitCodes.FAILURE, thrown.statusCode)
        assertEquals(listOf("firmware", "error", "done"), envelopes.map { it.type() })
        assertEquals("firmware", envelopes[1].data("code"))
        assertEquals("true", envelopes[1].data("nothingWritten"))
        assertEquals("Connecting", envelopes[0].data("event"))
        assertEquals("1", envelopes[0].data("attempt"))
        assertEquals("DeviceRefused", envelopes[1].data("failure"))
    }

    @Test
    fun `a command that dies under --json still ends with error and done envelopes`() {
        val (code, envelopes) = capturingEnvelopes { runCli(arrayOf("--json", "dies"), Root().subcommands(Dies())) }
        assertEquals(ExitCodes.FAILURE, code)
        assertEquals(listOf("error", "done"), envelopes.map { it.type() })
    }
}
