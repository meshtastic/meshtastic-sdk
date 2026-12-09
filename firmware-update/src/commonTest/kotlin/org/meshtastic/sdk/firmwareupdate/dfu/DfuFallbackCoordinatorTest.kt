/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.dfu

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.meshtastic.sdk.LogSink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

internal class DfuFallbackCoordinatorTest {

    @Test
    fun `LegacyObserved tries Legacy first`() = runTest {
        val coordinator = DfuFallbackCoordinator(BootloaderDetection.LegacyObserved, LogSink.Silent)
        val protocols = mutableListOf<DfuProtocolKind>()
        coordinator.execute { protocol, _ ->
            protocols.add(protocol)
            DfuUploadResult.Success
        }
        assertEquals(listOf(DfuProtocolKind.LEGACY), protocols)
    }

    @Test
    fun `SecureObserved tries Secure first`() = runTest {
        val coordinator = DfuFallbackCoordinator(BootloaderDetection.SecureObserved, LogSink.Silent)
        val protocols = mutableListOf<DfuProtocolKind>()
        coordinator.execute { protocol, _ ->
            protocols.add(protocol)
            DfuUploadResult.Success
        }
        assertEquals(listOf(DfuProtocolKind.SECURE), protocols)
    }

    @Test
    fun `Unknown tries Legacy first`() = runTest {
        val coordinator = DfuFallbackCoordinator(BootloaderDetection.Unknown, LogSink.Silent)
        val protocols = mutableListOf<DfuProtocolKind>()
        coordinator.execute { protocol, _ ->
            protocols.add(protocol)
            DfuUploadResult.Success
        }
        assertEquals(listOf(DfuProtocolKind.LEGACY), protocols) // Success on first = no fallback
    }

    @Test
    fun `Unknown falls back from Legacy to Secure on pre-engagement failure`() = runTest {
        val coordinator = DfuFallbackCoordinator(BootloaderDetection.Unknown, LogSink.Silent)
        val protocols = mutableListOf<DfuProtocolKind>()
        val budgets = mutableListOf<DfuAttemptBudget>()
        assertFailsWith<RuntimeException> {
            coordinator.execute { protocol, budget ->
                protocols.add(protocol)
                budgets.add(budget)
                if (protocol == DfuProtocolKind.LEGACY) {
                    DfuUploadResult.Failure(RuntimeException("connect failed"), protocolEngaged = false)
                } else {
                    DfuUploadResult.Failure(RuntimeException("also failed"), protocolEngaged = false)
                }
            }
        }
            .also { thrown ->
                assertEquals("connect failed", thrown.message)
                assertEquals(1, thrown.suppressedExceptions.size, "alternate error should be suppressed on primary")
                assertEquals("also failed", thrown.suppressedExceptions.first().message)
            }
        assertEquals(listOf(DfuProtocolKind.LEGACY, DfuProtocolKind.SECURE), protocols)
        // Unknown Legacy primary budget shape: pre=1 probe, engaged=3; promotion is not exercised because this test
        // fails before engagement. Secure remains 1/1.
        assertEquals(listOf(DfuAttemptBudget(1, 3), DfuAttemptBudget(1, 1)), budgets)
    }

    @Test
    fun `protocolEngaged prevents fallback`() = runTest {
        val coordinator = DfuFallbackCoordinator(BootloaderDetection.Unknown, LogSink.Silent)
        val protocols = mutableListOf<DfuProtocolKind>()
        assertFailsWith<RuntimeException> {
            coordinator.execute { protocol, _ ->
                protocols.add(protocol)
                DfuUploadResult.Failure(RuntimeException("mid-transfer"), protocolEngaged = true)
            }
        }
        assertEquals(listOf(DfuProtocolKind.LEGACY), protocols) // No fallback despite Unknown
    }

    @Test
    fun `LegacyObserved gives Legacy 3 upload attempts`() = runTest {
        val coordinator = DfuFallbackCoordinator(BootloaderDetection.LegacyObserved, LogSink.Silent)
        val budgets = mutableListOf<DfuAttemptBudget>()
        coordinator.execute { _, budget ->
            budgets.add(budget)
            DfuUploadResult.Success
        }
        assertEquals(
            listOf(DfuAttemptBudget(3, 3)),
            budgets,
        ) // LEGACY_SESSION_ATTEMPTS — upload-attempt budget; stale cleanup is separate
    }

    @Test
    fun `LegacyObserved skips Secure fallback when Legacy never engages`() = runTest {
        val coordinator = DfuFallbackCoordinator(BootloaderDetection.LegacyObserved, LogSink.Silent)
        val protocols = mutableListOf<DfuProtocolKind>()
        assertFailsWith<RuntimeException> {
            coordinator.execute { protocol, _ ->
                protocols.add(protocol)
                DfuUploadResult.Failure(RuntimeException("legacy connect failed"), protocolEngaged = false)
            }
        }
            .also { thrown -> assertEquals("legacy connect failed", thrown.message) }
        assertEquals(listOf(DfuProtocolKind.LEGACY), protocols)
    }

    @Test
    fun `LegacyObserved gives Secure fallback budget of 1 upload attempt after Legacy engages`() = runTest {
        val coordinator = DfuFallbackCoordinator(BootloaderDetection.LegacyObserved, LogSink.Silent)
        val budgets = mutableListOf<DfuAttemptBudget>()
        coordinator.execute { protocol, budget ->
            budgets.add(budget)
            if (protocol == DfuProtocolKind.LEGACY) {
                DfuUploadResult.Failure(RuntimeException("legacy protocol failed"), protocolEngaged = true)
            } else {
                DfuUploadResult.Success
            }
        }
        assertEquals(
            listOf(DfuAttemptBudget(3, 3), DfuAttemptBudget(1, 1)),
            budgets,
        ) // Legacy primary=LEGACY_SESSION_ATTEMPTS (upload attempts), Secure fallback=LIMITED_SESSION_ATTEMPTS
    }

    @Test
    fun `Unknown gives Legacy primary a pre-engagement probe budget of 1 with engaged promotion to 3`() = runTest {
        val coordinator = DfuFallbackCoordinator(BootloaderDetection.Unknown, LogSink.Silent)
        val budgets = mutableListOf<DfuAttemptBudget>()
        coordinator.execute { _, budget ->
            budgets.add(budget)
            DfuUploadResult.Success
        }
        assertEquals(
            listOf(DfuAttemptBudget(1, 3)),
            budgets,
        ) // LIMITED_SESSION_ATTEMPTS keeps speculative Unknown probes bounded; engagement promotes to 3
    }

    @Test
    fun `SecureObserved skips Legacy fallback when Secure never engages`() = runTest {
        val coordinator = DfuFallbackCoordinator(BootloaderDetection.SecureObserved, LogSink.Silent)
        val protocols = mutableListOf<DfuProtocolKind>()
        assertFailsWith<RuntimeException> {
            coordinator.execute { protocol, _ ->
                protocols.add(protocol)
                DfuUploadResult.Failure(RuntimeException("secure connect failed"), protocolEngaged = false)
            }
        }
            .also { thrown -> assertEquals("secure connect failed", thrown.message) }
        assertEquals(listOf(DfuProtocolKind.SECURE), protocols)
    }

    @Test
    fun `SecureObserved throws Secure error with Legacy suppressed when both fail`() = runTest {
        val coordinator = DfuFallbackCoordinator(BootloaderDetection.SecureObserved, LogSink.Silent)
        val protocols = mutableListOf<DfuProtocolKind>()
        assertFailsWith<RuntimeException> {
            coordinator.execute { protocol, _ ->
                protocols.add(protocol)
                if (protocol == DfuProtocolKind.SECURE) {
                    DfuUploadResult.Failure(RuntimeException("secure protocol failed"), protocolEngaged = true)
                } else {
                    DfuUploadResult.Failure(RuntimeException("legacy also failed"), protocolEngaged = false)
                }
            }
        }
            .also { thrown ->
                assertEquals("secure protocol failed", thrown.message)
                assertEquals(1, thrown.suppressedExceptions.size, "alternate error should be suppressed on primary")
                assertEquals("legacy also failed", thrown.suppressedExceptions.first().message)
            }
        assertEquals(listOf(DfuProtocolKind.SECURE, DfuProtocolKind.LEGACY), protocols)
    }
}
