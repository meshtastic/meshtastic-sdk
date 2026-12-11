/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.cmd

import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.groups.provideDelegate
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.path
import com.juul.kable.Peripheral
import com.juul.kable.PeripheralBuilder
import com.juul.kable.ScannerBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.meshtastic.cli.BaseCommand
import org.meshtastic.cli.TransportOptions
import org.meshtastic.cli.internal.ExitCodes
import org.meshtastic.sdk.firmwareupdate.FirmwareImage
import org.meshtastic.sdk.firmwareupdate.FirmwareImageException
import org.meshtastic.sdk.firmwareupdate.FirmwareUpdater
import org.meshtastic.sdk.firmwareupdate.MeshLink
import org.meshtastic.sdk.firmwareupdate.RadioClientMeshLink
import org.meshtastic.sdk.firmwareupdate.UpdateEvent
import org.meshtastic.sdk.firmwareupdate.createKableFirmwareUpdater
import org.meshtastic.sdk.firmwareupdate.link.kable.KableLinkSetup
import org.meshtastic.sdk.firmwareupdate.link.kable.ScanStartReason
import java.net.Inet6Address
import java.net.InetAddress
import java.nio.file.Path
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlin.io.path.extension
import kotlin.io.path.readBytes

/** `cli firmware …` — firmware tools. */
internal class FirmwareCmd : BaseCommand(name = "firmware") {
    init {
        subcommands(FirmwareUpdateCmd())
    }

    override fun help(context: Context) = "Firmware tools."

    override fun run() = Unit
}

/** `cli firmware update --transport=… --image FILE --address MAC|IP` — install firmware on a connected radio. */
internal class FirmwareUpdateCmd : BaseCommand(name = "update") {
    private val tx by TransportOptions()
    private val image by option("--image", help = "An ESP32 firmware .bin or an nRF52 DFU .zip.", metavar = "FILE")
        .path(mustExist = true, canBeDir = false, mustBeReadable = true)
        .required()
    private val address by option(
        "--address",
        help = "The radio's Bluetooth MAC (AA:BB:CC:DD:EE:FF), or for an ESP32 its IP address for Wi-Fi OTA.",
        metavar = "MAC|IP",
    ).required()

    override fun help(context: Context) =
        "Install firmware over Bluetooth or Wi-Fi. The radio restarts into its loader for the update; " +
            "a Nordic bootloader is never upgraded."

    override fun run() = runBlocking {
        val firmware = try {
            loadImage(image)
        } catch (e: FirmwareImageException) {
            badImage(e)
        } catch (e: ZipException) {
            badImage(e)
        }
        val target = firmwareAddress(address, esp32 = firmware is FirmwareImage.Esp32) ?: throw UsageError(
            if (firmware is FirmwareImage.Esp32) {
                "--address must be a Bluetooth MAC like AA:BB:CC:DD:EE:FF or an IP address, not '$address'"
            } else {
                "--address must be a Bluetooth MAC like AA:BB:CC:DD:EE:FF for an nRF52, not '$address'"
            },
        )
        withSession(tx, "firmware") { session ->
            val updater = createKableFirmwareUpdater(CliKableLinkSetup, Dispatchers.IO)
            install(updater, firmware, target, RadioClientMeshLink(session.client))
        }
    }

    private fun badImage(e: Exception): Nothing {
        out.diag(e.stackTraceToString())
        out.error("usage", "--image is not an nRF52 application package: ${e.message}")
        out.done("usage", ExitCodes.USAGE)
        exit(ExitCodes.USAGE)
    }
}

private val COLON_MAC = Regex("[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}")
private val IPV4 = Regex("""((25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(25[0-5]|2[0-4]\d|1?\d?\d)""")

/**
 * [raw] as the updater's address, or null. The updater takes a colon MAC for Bluetooth and reads anything else as
 * an ESP32's Wi-Fi host, so a CoreBluetooth UUID or a BlueZ object path is refused here instead.
 */
internal fun firmwareAddress(raw: String, esp32: Boolean): String? = when {
    COLON_MAC.matches(raw) -> raw.uppercase()

    !esp32 -> null

    IPV4.matches(raw) -> raw

    // A literal with a colon is parsed, never looked up.
    raw.contains(':') && runCatching { InetAddress.getByName(raw) is Inet6Address }.getOrDefault(false) -> raw

    else -> null
}

/**
 * The image at [path]: an ESP32 `.bin`, or the application in an nRF52 DFU `.zip`.
 *
 * @throws FirmwareImageException or [ZipException] when a `.zip` is not an application package.
 */
internal fun loadImage(path: Path): FirmwareImage = when (path.extension.lowercase()) {
    "bin" -> FirmwareImage.Esp32(path.readBytes().toByteString())
    "zip" -> FirmwareImage.NordicApplication.fromZipEntries(zipEntries(path))
    else -> throw UsageError("--image must be an ESP32 .bin or an nRF52 DFU .zip")
}

private fun zipEntries(path: Path): Map<String, ByteString> = ZipFile(path.toFile()).use { zip ->
    zip.entries().asSequence().filterNot { it.isDirectory }.associate { entry ->
        entry.name to zip.getInputStream(entry).use { it.readBytes().toByteString() }
    }
}

/** Runs one update to its end, one `firmware` envelope per step; a failure exits 1 after an `error` naming it. */
internal suspend fun BaseCommand.install(
    updater: FirmwareUpdater,
    firmware: FirmwareImage,
    address: String,
    mesh: MeshLink,
) {
    var tenth = -1
    var end: UpdateEvent? = null
    updater.update(firmware, address, mesh).collect { event ->
        end = event
        when (event) {
            is UpdateEvent.Progress -> {
                val now = (event.fraction * TENTHS).toInt()
                if (now == tenth) return@collect
                tenth = now
                out.human("  ${now * PERCENT_PER_TENTH}% of ${event.totalBytes} bytes")
                out.emit("firmware") {
                    put("event", "Progress")
                    put("fraction", event.fraction)
                    put("totalBytes", event.totalBytes)
                }
            }

            is UpdateEvent.Failed -> Unit

            else -> {
                out.human("• $event")
                out.emit("firmware") { put("event", event.toString()) }
            }
        }
    }
    when (val last = end) {
        is UpdateEvent.Completed -> out.done("ok", ExitCodes.OK)

        is UpdateEvent.Failed -> {
            out.error(
                "firmware",
                last.failure.toString(),
                "nothingWritten" to last.nothingWritten,
                "writeStarted" to last.writeStarted,
                "firmwareReinstalled" to last.firmwareReinstalled,
                "notInUpdateMode" to last.notInUpdateMode,
                "leftInLoader" to last.leftInLoader,
            )
            if (last.leftInLoader) out.humanErr("The radio may still be in its loader: run the update again.")
            out.done("firmware", ExitCodes.FAILURE)
            exit(ExitCodes.FAILURE)
        }

        else -> {
            out.error("firmware", "the update ended without a result")
            out.done("firmware", ExitCodes.FAILURE)
            exit(ExitCodes.FAILURE)
        }
    }
}

private const val TENTHS = 10
private const val PERCENT_PER_TENTH = 10

/** The CLI keeps no Kable state of its own, so the updater's link builds its scanners and peripherals as they are. */
private object CliKableLinkSetup : KableLinkSetup {
    override fun configureScanner(builder: ScannerBuilder) = Unit

    override fun configurePeripheral(builder: PeripheralBuilder, address: String, autoConnect: () -> Boolean) = Unit

    override fun connectionOpened(peripheral: Peripheral, address: String) = Unit

    override fun connectionClosed(peripheral: Peripheral) = Unit

    override fun scanStartCause(reason: ScanStartReason, cause: Throwable, retryAfterMillis: Long?): Throwable = cause

    override fun bluetoothUnsupported(error: IllegalStateException): Throwable? = null
}
