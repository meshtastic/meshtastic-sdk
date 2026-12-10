/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.dfu

import org.meshtastic.sdk.LogSink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

internal class DfuZipParserTest {

    @Test
    fun parseValidZipEntries() {
        val manifestJson =
            """
            {
              "manifest": {
                "application": {
                  "bin_file": "app.bin",
                  "dat_file": "app.dat"
                }
              }
            }
            """
                .trimIndent()

        val entries =
            mapOf(
                "manifest.json" to manifestJson.encodeToByteArray(),
                "app.bin" to byteArrayOf(0x01, 0x02, 0x03),
                "app.dat" to byteArrayOf(0x04, 0x05),
            )

        val packageResult = parseDfuZipEntries(entries, LogSink.Silent)

        assertTrue(packageResult.firmware.contentEquals(byteArrayOf(0x01, 0x02, 0x03)))
        assertTrue(packageResult.initPacket.contentEquals(byteArrayOf(0x04, 0x05)))
    }

    @Test
    fun failsWhenManifestDeclaresOnlySoftDeviceBootloader() {
        // An OTAFIX bootloader package. imageCount == 1, so it slipped past the multi-image warning and was uploaded
        // with START_DFU's image type hard-coded to APPLICATION and the sd/bl sizes zeroed.
        val manifestJson =
            """
            {
              "manifest": {
                "softdevice_bootloader": {
                  "bin_file": "sd_bl.bin",
                  "dat_file": "sd_bl.dat",
                  "bl_size": 39000,
                  "sd_size": 151016
                }
              }
            }
            """
                .trimIndent()

        val entries =
            mapOf(
                "manifest.json" to manifestJson.encodeToByteArray(),
                "sd_bl.bin" to byteArrayOf(0x01),
                "sd_bl.dat" to byteArrayOf(0x02),
            )

        val ex = assertFailsWith<DfuException.InvalidPackage> { parseDfuZipEntries(entries, LogSink.Silent) }
        assertTrue(
            ex.message?.contains("no 'application' image") == true,
            "Rejection should name the missing application image, was: ${ex.message}",
        )
        assertTrue(ex.message?.contains("sd_bl.bin") == true, "Rejection should name what was found instead")
    }

    @Test
    fun failsWhenManifestDeclaresOnlyBootloader() {
        val manifestJson =
            """
            {
              "manifest": {
                "bootloader": {
                  "bin_file": "bl.bin",
                  "dat_file": "bl.dat"
                }
              }
            }
            """
                .trimIndent()

        val entries = mapOf("manifest.json" to manifestJson.encodeToByteArray())

        val ex = assertFailsWith<DfuException.InvalidPackage> { parseDfuZipEntries(entries, LogSink.Silent) }
        assertTrue(ex.message?.contains("no 'application' image") == true)
    }

    @Test
    fun failsWhenManifestIsMissing() {
        val entries = mapOf("app.bin" to byteArrayOf(), "app.dat" to byteArrayOf())

        val ex = assertFailsWith<DfuException.InvalidPackage> { parseDfuZipEntries(entries, LogSink.Silent) }
        assertEquals("manifest.json not found in DFU zip", ex.message)
    }

    @Test
    fun failsWhenManifestIsInvalid() {
        val entries = mapOf("manifest.json" to "not json".encodeToByteArray())

        val ex = assertFailsWith<DfuException.InvalidPackage> { parseDfuZipEntries(entries, LogSink.Silent) }
        assertTrue(ex.message?.startsWith("Failed to parse manifest.json") == true)
    }

    @Test
    fun failsWhenNoEntryFound() {
        val manifestJson =
            """
            {
              "manifest": {}
            }
            """
                .trimIndent()

        val entries = mapOf("manifest.json" to manifestJson.encodeToByteArray())

        val ex = assertFailsWith<DfuException.InvalidPackage> { parseDfuZipEntries(entries, LogSink.Silent) }
        assertEquals("No firmware entry found in manifest.json", ex.message)
    }

    @Test
    fun failsWhenDatFileNotFound() {
        val manifestJson =
            """
            {
              "manifest": {
                "application": {
                  "bin_file": "app.bin",
                  "dat_file": "app.dat"
                }
              }
            }
            """
                .trimIndent()

        val entries = mapOf("manifest.json" to manifestJson.encodeToByteArray(), "app.bin" to byteArrayOf(0x01))

        val ex = assertFailsWith<DfuException.InvalidPackage> { parseDfuZipEntries(entries, LogSink.Silent) }
        assertEquals("Init packet 'app.dat' not found in zip", ex.message)
    }

    @Test
    fun failsWhenBinFileNotFound() {
        val manifestJson =
            """
            {
              "manifest": {
                "application": {
                  "bin_file": "app.bin",
                  "dat_file": "app.dat"
                }
              }
            }
            """
                .trimIndent()

        val entries = mapOf("manifest.json" to manifestJson.encodeToByteArray(), "app.dat" to byteArrayOf(0x01))

        val ex = assertFailsWith<DfuException.InvalidPackage> { parseDfuZipEntries(entries, LogSink.Silent) }
        assertEquals("Firmware 'app.bin' not found in zip", ex.message)
    }

    @Test
    fun picksPriorityImageWhenMultiplePresent() {
        // Combined packages are unsupported; the parser flashes only the priority (application) image, ignoring the
        // softdevice entry. Guards the multi-image limitation documented in parseDfuZipEntries.
        val manifestJson =
            """
            {
              "manifest": {
                "application": { "bin_file": "app.bin", "dat_file": "app.dat" },
                "softdevice": { "bin_file": "sd.bin", "dat_file": "sd.dat" }
              }
            }
            """
                .trimIndent()

        val entries =
            mapOf(
                "manifest.json" to manifestJson.encodeToByteArray(),
                "app.bin" to byteArrayOf(0x01, 0x02),
                "app.dat" to byteArrayOf(0x03),
                "sd.bin" to byteArrayOf(0x04),
                "sd.dat" to byteArrayOf(0x05),
            )

        val packageResult = parseDfuZipEntries(entries, LogSink.Silent)

        assertTrue(packageResult.firmware.contentEquals(byteArrayOf(0x01, 0x02)))
        assertTrue(packageResult.initPacket.contentEquals(byteArrayOf(0x03)))
    }

    @Test
    fun failsWhenFirmwareOrInitPacketIsEmpty() {
        val manifestJson =
            """{"manifest": {"application": {"bin_file": "app.bin", "dat_file": "app.dat"}}}"""
        val manifest = "manifest.json" to manifestJson.encodeToByteArray()

        val emptyBin = mapOf(manifest, "app.bin" to ByteArray(0), "app.dat" to byteArrayOf(0x01))
        val binEx = assertFailsWith<DfuException.InvalidPackage> { parseDfuZipEntries(emptyBin, LogSink.Silent) }
        assertEquals("'app.bin' is empty", binEx.message)

        val emptyDat = mapOf(manifest, "app.bin" to byteArrayOf(0x01), "app.dat" to ByteArray(0))
        val datEx = assertFailsWith<DfuException.InvalidPackage> { parseDfuZipEntries(emptyDat, LogSink.Silent) }
        assertEquals("'app.dat' is empty", datEx.message)
    }

    @Test
    fun bootloaderParserRefusesAnEmptyInitPacket() {
        val entries = sdBlEntries(sdBlManifest) + ("sd_bl.dat" to ByteArray(0))
        val ex = assertFailsWith<DfuException.InvalidPackage> { parseBootloaderDfuZipEntries(entries) }
        assertEquals("'sd_bl.dat' is empty", ex.message)
    }

    private fun sdBlEntries(manifest: String, bin: ByteArray = ByteArray(10)) = mapOf(
        "manifest.json" to manifest.trimIndent().encodeToByteArray(),
        "sd_bl.bin" to bin,
        "sd_bl.dat" to ByteArray(14),
    )

    private val sdBlManifest =
        """
        {
          "manifest": {
            "dfu_version": 0.5,
            "softdevice_bootloader": {
              "bin_file": "sd_bl.bin",
              "dat_file": "sd_bl.dat",
              "bl_size": 4,
              "sd_size": 6,
              "init_packet_data": { "device_type": 82, "softdevice_req": [65534] }
            }
          }
        }
        """

    @Test
    fun bootloaderParserReadsSoftDeviceAndBootloaderSizes() {
        val pkg = parseBootloaderDfuZipEntries(sdBlEntries(sdBlManifest))

        assertEquals(DfuImage.SoftDeviceBootloader(sdSize = 6, blSize = 4), pkg.image)
        assertEquals(10, pkg.firmware.size)
        assertEquals(14, pkg.initPacket.size)
    }

    @Test
    fun bootloaderParserRefusesSizesThatDoNotAddUpToTheImage() {
        val ex =
            assertFailsWith<DfuException.InvalidPackage> {
                parseBootloaderDfuZipEntries(sdBlEntries(sdBlManifest, bin = ByteArray(11)))
            }
        assertTrue(ex.message?.contains("does not match") == true, ex.message)
    }

    @Test
    fun bootloaderParserRefusesMissingSizes() {
        val noSizes = sdBlManifest.replace("\"bl_size\": 4,", "")
        assertFailsWith<DfuException.InvalidPackage> { parseBootloaderDfuZipEntries(sdBlEntries(noSizes)) }
    }

    @Test
    fun bootloaderParserRefusesAnApplicationPackage() {
        val app =
            """
            { "manifest": { "application": { "bin_file": "sd_bl.bin", "dat_file": "sd_bl.dat" } } }
            """
        assertFailsWith<DfuException.InvalidPackage> { parseBootloaderDfuZipEntries(sdBlEntries(app)) }
    }

    @Test
    fun bootloaderParserRefusesACombinedPackage() {
        val combined =
            sdBlManifest.replace(
                "\"dfu_version\": 0.5,",
                "\"dfu_version\": 0.5, \"application\": { \"bin_file\": \"a.bin\", \"dat_file\": \"a.dat\" },",
            )
        assertFailsWith<DfuException.InvalidPackage> { parseBootloaderDfuZipEntries(sdBlEntries(combined)) }
    }

    @Test
    fun applicationParserStillRefusesTheBootloaderPackage() {
        assertFailsWith<DfuException.InvalidPackage> { parseDfuZipEntries(sdBlEntries(sdBlManifest), LogSink.Silent) }
    }
}
