/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.firmwareupdate.dfu.BootloaderTarget
import org.meshtastic.sdk.firmwareupdate.dfu.DfuException
import org.meshtastic.sdk.firmwareupdate.dfu.DfuZipPackage
import org.meshtastic.sdk.firmwareupdate.dfu.parseBootloaderDfuZipEntries
import org.meshtastic.sdk.firmwareupdate.dfu.parseDfuZipEntries

/** A firmware image a [FirmwareUpdater] can install. Build one from the bytes the host already holds. */
public sealed interface FirmwareImage {
    /** An ESP32 application image, sent over BLE or Wi-Fi OTA. [firmware] is the `-update.bin` the loader accepts. */
    public class Esp32(public val firmware: ByteString) : FirmwareImage

    /**
     * An nRF52 application from a Nordic DFU package. Get one from [fromZipEntries].
     *
     * The SDK takes the package's entries, not the zip, so the host unzips with its own platform code.
     */
    public class NordicApplication internal constructor(internal val pkg: DfuZipPackage) : FirmwareImage {
        public companion object {
            /**
             * Reads the application out of the DFU package [entries] (entry name to bytes), which must hold
             * `manifest.json` and the files it names. [log] receives what the parse notes about the package.
             *
             * @throws FirmwareImageException when the package is not a flashable application.
             */
            @Throws(FirmwareImageException::class)
            public fun fromZipEntries(
                entries: Map<String, ByteString>,
                log: LogSink = LogSink.Silent,
            ): NordicApplication = NordicApplication(
                guardPackage { parseDfuZipEntries(entries.mapValues { it.value.toByteArray() }, log) },
            )
        }
    }

    /**
     * A new bootloader, then the application again, which staging the bootloader erases. Both packages are read
     * before the radio leaves its application, so a bad package fails when it is built.
     *
     * [target] is what the running bootloader must report before the package is written.
     */
    public class NordicBootloaderUpgrade(
        public val application: NordicApplication,
        public val bootloader: NordicBootloader,
        public val target: BootloaderTarget,
    ) : FirmwareImage
}

/** A Meshtastic nRF52 bootloader package, for [FirmwareImage.NordicBootloaderUpgrade]. Get one from [fromZipEntries]. */
public class NordicBootloader internal constructor(internal val pkg: DfuZipPackage) {
    public companion object {
        /**
         * Reads the bootloader out of the DFU package [entries] (entry name to bytes): a `softdevice_bootloader` image
         * whose `sd_size` and `bl_size` add up to its length.
         *
         * @throws FirmwareImageException when the package carries anything else or its sizes do not match.
         */
        @Throws(FirmwareImageException::class)
        public fun fromZipEntries(entries: Map<String, ByteString>): NordicBootloader = NordicBootloader(
            guardPackage {
                parseBootloaderDfuZipEntries(entries.mapValues { it.value.toByteArray() })
            },
        )
    }
}

/** A package the update cannot use. Nothing was written to any device. */
public class FirmwareImageException(message: String, cause: Throwable? = null) : Exception(message, cause)

private inline fun guardPackage(parse: () -> DfuZipPackage): DfuZipPackage = try {
    parse()
} catch (e: DfuException.InvalidPackage) {
    throw FirmwareImageException(e.message.orEmpty(), e)
}
