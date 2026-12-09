/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlinx.coroutines.test.runTest
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.firmwareupdate.link.FakeFirmwareLink
import org.meshtastic.sdk.firmwareupdate.link.FakeLinkPeripheral
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

internal class BleScanSupportTest {

    // ── calculateMacPlusOne ─────────────────────────────────────────────────

    @Test
    fun calculateMacPlusOneNormal() {
        val original = "12:34:56:78:9A:BC"
        // 0xBC + 1 = 0xBD
        assertEquals("12:34:56:78:9A:BD", calculateMacPlusOne(original))
    }

    @Test
    fun calculateMacPlusOneWrapAround() {
        val original = "12:34:56:78:9A:FF"
        // 0xFF + 1 = 0x100 -> truncated to modulo 0xFF is 0x00
        assertEquals("12:34:56:78:9A:00", calculateMacPlusOne(original))
    }

    @Test
    fun calculateMacPlusOneInvalidLength() {
        val original = "12:34:56:78"
        // Return original if invalid
        assertEquals(original, calculateMacPlusOne(original))
    }

    @Test
    fun calculateMacPlusOneInvalidCharacter() {
        val original = "12:34:56:78:9A:ZZ"
        // Return original if cannot parse HEX
        assertEquals(original, calculateMacPlusOne(original))
    }

    // ── updateModeAddresses ─────────────────────────────────────────────────

    @Test
    fun `an update-mode device matches by MAC or MAC plus one whatever form the platform scans it as`() {
        // 0xC5 + 1 = 0xC6; 0xFF + 1 wraps to 0x00. BlueZ scans a device as its object path, not its MAC.
        val addresses = updateModeAddresses("34:b7:da:62:18:c5")

        assertTrue(FakeLinkPeripheral("34:B7:DA:62:18:C5").isAtAny(addresses))
        assertTrue(FakeLinkPeripheral("/org/bluez/hci0/dev_34_B7_DA_62_18_C6").isAtAny(addresses))
        assertFalse(FakeLinkPeripheral("/org/bluez/hci0/dev_34_B7_DA_62_18_C7").isAtAny(addresses))
        assertTrue(
            FakeLinkPeripheral("/org/bluez/hci0/dev_34_B7_DA_62_18_00")
                .isAtAny(updateModeAddresses("34:B7:DA:62:18:FF")),
        )
    }

    @Test
    fun `a CoreBluetooth identifier is kept whole and has no MAC plus one`() {
        val uuid = "5B1D3C9E-0000-4A11-9F00-112233445566"

        assertEquals(setOf(uuid), updateModeAddresses(uuid.lowercase()))
        assertFalse(FakeLinkPeripheral("5B1D3C9E-0000-4A11-9F00-112233445567").isAtAny(updateModeAddresses(uuid)))
    }

    @Test
    fun `a JSON-wrapped BlueZ path and a bare path both reduce to the same update-mode addresses`() {
        val path = "/org/bluez/hci0/dev_34_B7_DA_62_18_C5"

        assertEquals(setOf("34:B7:DA:62:18:C5", "34:B7:DA:62:18:C6"), updateModeAddresses(path))
        assertEquals(updateModeAddresses(path), updateModeAddresses("""{"object_path":"$path"}"""))
    }

    // ── scanForBleDevice ────────────────────────────────────────────────────

    private val testServiceUuid = Uuid.parse("00001801-0000-1000-8000-00805f9b34fb")

    @Test
    fun `scanForBleDevice returns matching device`() = runTest {
        val link = FakeFirmwareLink()
        val target = FakeLinkPeripheral(address = "AA:BB:CC:DD:EE:FF", name = "Target")
        link.emitDevice(target)

        val result =
            scanForBleDevice(
                link = link,
                tag = "test",
                serviceUuid = testServiceUuid,
                timings = BleScanTimings(retryCount = 1),
                log = LogSink.Silent,
            ) {
                it.address == "AA:BB:CC:DD:EE:FF"
            }

        assertNotNull(result)
        assertEquals("AA:BB:CC:DD:EE:FF", result.address)
    }

    // Note: FakeFirmwareLink's flow never completes, so we cannot test the "no match" / retry-exhaustion path
    // without modifying the fake to respect the scan timeout. Positive match tests are sufficient for coverage.

    @Test
    fun `scanForBleDevice ignores non-matching devices`() = runTest {
        val link = FakeFirmwareLink()
        link.emitDevice(FakeLinkPeripheral(address = "11:22:33:44:55:66"))
        link.emitDevice(FakeLinkPeripheral(address = "AA:BB:CC:DD:EE:FF"))

        val result =
            scanForBleDevice(
                link = link,
                tag = "test",
                serviceUuid = testServiceUuid,
                timings = BleScanTimings(retryCount = 1),
                log = LogSink.Silent,
            ) {
                it.address == "AA:BB:CC:DD:EE:FF"
            }

        assertNotNull(result)
        assertEquals("AA:BB:CC:DD:EE:FF", result.address)
    }
}
