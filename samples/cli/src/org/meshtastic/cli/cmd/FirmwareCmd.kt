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
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.path
import com.juul.kable.Peripheral
import com.juul.kable.PeripheralBuilder
import com.juul.kable.ScannerBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.meshtastic.cli.BaseCommand
import org.meshtastic.cli.TransportOptions
import org.meshtastic.cli.internal.ExitCodes
import org.meshtastic.cli.internal.JsonObjectBuilder
import org.meshtastic.sdk.firmwareupdate.FirmwareImage
import org.meshtastic.sdk.firmwareupdate.FirmwareImageException
import org.meshtastic.sdk.firmwareupdate.FirmwareUpdater
import org.meshtastic.sdk.firmwareupdate.MeshLink
import org.meshtastic.sdk.firmwareupdate.RadioClientMeshLink
import org.meshtastic.sdk.firmwareupdate.UpdateEvent
import org.meshtastic.sdk.firmwareupdate.createKableFirmwareUpdater
import org.meshtastic.sdk.firmwareupdate.link.kable.KableLinkSetup
import org.meshtastic.sdk.firmwareupdate.link.kable.ScanStartReason
import org.meshtastic.sdk.transport.ble.BleScanner
import org.meshtastic.sdk.transport.ble.BleTransport
import org.meshtastic.sdk.transport.ble.findAddress
import java.net.Inet6Address
import java.net.InetAddress
import java.nio.file.Path
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlin.io.path.extension
import kotlin.io.path.readBytes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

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
        help = "Where the update reaches the radio: its Bluetooth MAC or the BlueZ path `scan ble` prints, a macOS " +
            "Bluetooth id for an nRF52, or an ESP32's Wi-Fi host.",
        metavar = "ADDRESS",
    ).required()
    private val noReconnect by option(
        "--no-reconnect",
        help = "On Linux, skip connecting once to an updated nRF52 so BlueZ forgets the bootloader's services.",
    ).flag()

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
        val esp32 = firmware is FirmwareImage.Esp32
        val target = firmwareAddress(address, esp32) ?: throw UsageError(
            when {
                esp32 && APPLE_ID.matches(address) ->
                    "an ESP32 updates over Bluetooth only by its MAC, which macOS hides: pass its Wi-Fi host"

                esp32 -> "--address must be a Bluetooth MAC, a BlueZ path or a Wi-Fi host, not '$address'"

                else -> "--address must be a Bluetooth MAC, a BlueZ path or a macOS Bluetooth id, not '$address'"
            },
        )
        val reconnectAt = target.takeIf {
            !noReconnect && firmware is FirmwareImage.NordicApplication && COLON_MAC.matches(it) && onLinux()
        }
        withSession(tx, "firmware") { session ->
            val updater = createKableFirmwareUpdater(CliKableLinkSetup, Dispatchers.IO)
            install(updater, firmware, target, RadioClientMeshLink(session.client), reconnectAt)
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
private val BLUEZ_DEVICE = Regex("""/dev_([0-9A-Fa-f]{2}(_[0-9A-Fa-f]{2}){5})""")
private val OTHER_MAC = Regex("[0-9A-Fa-f]{2}([-_.]?[0-9A-Fa-f]{2}){5}")
private val APPLE_ID = Regex("[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}")
private val HOST_NAME = Regex("""[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?(\.[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?)*""")

/**
 * [raw] as the updater's address, or null when the update cannot reach the radio there. A BlueZ path becomes its MAC,
 * which the ESP32 updater needs to choose Bluetooth over Wi-Fi; `scan ble` prints it wrapped, as Kable does. A macOS
 * id finds an nRF52's bootloader by its name but cannot reach an ESP32. A host name is an ESP32's Wi-Fi host, unless
 * it is a MAC in another spelling, which the ESP32 would restart into its loader for and never be reached at.
 */
internal fun firmwareAddress(raw: String, esp32: Boolean): String? {
    val mac = BLUEZ_DEVICE.find(raw)?.groupValues?.get(1)?.replace('_', ':') ?: raw
    return when {
        COLON_MAC.matches(mac) -> mac.uppercase()

        APPLE_ID.matches(raw) -> raw.takeUnless { esp32 }

        !esp32 -> null

        OTHER_MAC.matches(raw) -> null

        HOST_NAME.matches(raw) -> raw

        // A literal with a colon is parsed, never looked up.
        raw.contains(':') && runCatching { InetAddress.getByName(raw) is Inet6Address }.getOrDefault(false) -> raw

        else -> null
    }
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

/**
 * Runs one update to its end, one `firmware` envelope per step; a failure exits 1 after an `error` naming it. After a
 * success, [reconnectAt] is a MAC to connect to once (see [awaitRadioBack]).
 */
internal suspend fun BaseCommand.install(
    updater: FirmwareUpdater,
    firmware: FirmwareImage,
    address: String,
    mesh: MeshLink,
    reconnectAt: String? = null,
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
                out.emit("firmware") {
                    put("event", event::class.simpleName ?: "?")
                    when (event) {
                        is UpdateEvent.Connecting -> attempts(event.attempt, event.attempts)

                        is UpdateEvent.RetryScheduled -> attempts(event.attempt, event.attempts)

                        is UpdateEvent.Streaming -> {
                            put("image", event.image.name)
                            put("lowSpeed", event.lowSpeed)
                        }

                        is UpdateEvent.Completed -> put("lowSpeed", event.lowSpeed)

                        else -> Unit
                    }
                }
            }
        }
    }
    when (val last = end) {
        is UpdateEvent.Completed -> {
            reconnectAt?.let { awaitRadioBack(it) }
            out.done("ok", ExitCodes.OK)
        }

        is UpdateEvent.Failed -> {
            out.error(
                "firmware",
                last.failure.toString(),
                "failure" to (last.failure::class.simpleName ?: "?"),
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

/** The app has taken 53-111 s to advertise after a RAK4631 update. */
private val RECONNECT_BOUND = 120.seconds
private val RECONNECT_SCAN = 5.seconds
private val RECONNECT_RETRY = 5.seconds

private fun onLinux(): Boolean = System.getProperty("os.name").orEmpty().startsWith("Linux", ignoreCase = true)

/**
 * Connects once to the updated radio at [mac], then lets it go, within [RECONNECT_BOUND]. Until something connects,
 * BlueZ keeps the DFU bootloader's services for that address and a scan for Meshtastic radios misses it. The outcome is
 * reported, never the exit code.
 */
private suspend fun BaseCommand.awaitRadioBack(mac: String) {
    out.human("Waiting for the radio to come back (up to ${RECONNECT_BOUND.inWholeSeconds} s)")
    val start = TimeSource.Monotonic.markNow()
    val back = withTimeoutOrNull(RECONNECT_BOUND) {
        while (!connectOnce(mac)) delay(RECONNECT_RETRY)
    } != null
    val seconds = start.elapsedNow().inWholeSeconds
    if (back) {
        out.human("Radio is back after $seconds s")
    } else {
        out.humanErr(
            "The update finished, but the radio did not reconnect within ${RECONNECT_BOUND.inWholeSeconds} s. " +
                "Until it connects once, this host finds it by address only: --transport=ble:$mac",
        )
    }
    out.emit("firmware") {
        put("event", if (back) "Reconnected" else "ReconnectTimedOut")
        put("seconds", seconds)
    }
}

/** True once a connection to the app at [mac] opened; a bootloader still advertising there is left alone. */
private suspend fun BaseCommand.connectOnce(mac: String): Boolean {
    val radio = BleScanner.findAddress(mac, RECONNECT_SCAN) ?: return false
    // Connecting to the bootloader (`<board>_DFU`, `AdaDFU`) would cache its services again.
    if (radio.name?.endsWith("DFU", ignoreCase = true) == true) return false
    val transport = BleTransport(radio)
    return try {
        transport.connect()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        out.diag("reconnect attempt failed: $e")
        false
    } finally {
        withContext(NonCancellable) { runCatching { transport.disconnect() } }
        transport.shutdown()
    }
}

/** The CLI keeps no Kable state of its own, so the updater's link builds its scanners and peripherals as they are. */
private object CliKableLinkSetup : KableLinkSetup {
    override fun configureScanner(builder: ScannerBuilder) = Unit

    override fun configurePeripheral(builder: PeripheralBuilder, address: String, autoConnect: () -> Boolean) = Unit

    override fun connectionOpened(peripheral: Peripheral, address: String) = Unit

    override fun connectionClosed(peripheral: Peripheral) = Unit

    override fun scanStartCause(reason: ScanStartReason, cause: Throwable, retryAfterMillis: Long?): Throwable = cause

    override fun bluetoothUnsupported(error: IllegalStateException): Throwable? = null
}

private fun JsonObjectBuilder.attempts(attempt: Int, attempts: Int) {
    put("attempt", attempt)
    put("attempts", attempts)
}
