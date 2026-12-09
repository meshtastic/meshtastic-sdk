/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.link.kable

import com.juul.kable.GattStatusException
import com.juul.kable.NotConnectedException
import com.juul.kable.State
import kotlinx.coroutines.test.TestScope
import org.meshtastic.sdk.firmwareupdate.link.LinkFailureKind
import org.meshtastic.sdk.firmwareupdate.link.LinkState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

internal class KableLinkMappingTest {
    @Test
    fun connectingConnectedAndDisconnectingStatesMapToTheirLinkStates() {
        assertEquals(LinkState.Connecting, State.Connecting.Bluetooth.toLinkState(hasStartedConnecting = false))
        assertEquals(LinkState.Connected, State.Connected(TestScope()).toLinkState(hasStartedConnecting = true))
        assertEquals(LinkState.Disconnecting, State.Disconnecting.toLinkState(hasStartedConnecting = true))
    }

    @Test
    fun theDisconnectedAStateFlowEmitsOnSubscriptionIsIgnoredUntilAConnectStarts() {
        assertNull(State.Disconnected(status = null).toLinkState(hasStartedConnecting = false))
    }

    @Test
    fun aDisconnectAfterConnectingStartedCarriesItsReasonText() {
        assertEquals(
            LinkState.Disconnected("Timeout"),
            State.Disconnected(State.Disconnected.Status.Timeout).toLinkState(hasStartedConnecting = true),
        )
    }

    @Test
    fun eachDisconnectStatusReadsAsTheReasonTextTheEngineLogs() {
        val reasons =
            mapOf(
                null to "Unknown",
                State.Disconnected.Status.CentralDisconnected to "LocalDisconnect",
                State.Disconnected.Status.PeripheralDisconnected to "RemoteDisconnect",
                State.Disconnected.Status.Failed to "ConnectionFailed",
                State.Disconnected.Status.L2CapFailure to "ConnectionFailed",
                State.Disconnected.Status.ConnectionLimitReached to "ConnectionFailed",
                State.Disconnected.Status.UnknownDevice to "ConnectionFailed",
                State.Disconnected.Status.Timeout to "Timeout",
                State.Disconnected.Status.LinkManagerProtocolTimeout to "Timeout",
                State.Disconnected.Status.Cancelled to "Cancelled",
                State.Disconnected.Status.EncryptionTimedOut to "EncryptionFailed",
                State.Disconnected.Status.Unknown(status = 42) to "PlatformSpecific(code=42)",
            )

        reasons.forEach { (status, text) -> assertEquals(text, status.toDisconnectReasonText(), "$status") }
    }

    @Test
    fun aLostLinkIsALinkLoss() {
        assertEquals(LinkFailureKind.LinkLost, classifyLinkFailure(NotConnectedException("link gone")))
    }

    @Test
    fun aFailureThatSaysNothingAboutTheLinkIsNotALinkLoss() {
        assertEquals(LinkFailureKind.Other, classifyLinkFailure(IllegalStateException("write refused")))
    }

    @Test
    fun gATTLinkTerminationsAreLinkLosses() {
        listOf(19, 22, 34).forEach { status ->
            assertEquals(
                LinkFailureKind.LinkLost,
                classifyLinkFailure(GattStatusException(message = "link", status = status)),
                "status $status",
            )
        }
    }

    @Test
    fun aGATTStatusThatIsNotALinkTerminationIsNotALinkLoss() {
        listOf(5, 8, 15, 62, 133, 137, 147).forEach { status ->
            assertEquals(
                LinkFailureKind.Other,
                classifyLinkFailure(GattStatusException(message = "link", status = status)),
                "status $status",
            )
        }
    }

    @Test
    fun aSupervisionTimeoutDeeperInTheChainOutranksALinkLoss() {
        val outOfRange = GattStatusException(message = "supervision", status = 8)

        assertEquals(
            LinkFailureKind.Other,
            classifyLinkFailure(GattStatusException(message = "dropped", cause = outOfRange, status = 19)),
        )
    }

    @Test
    fun aLinkLossWrappedInAnUnrelatedFailureIsStillALinkLoss() {
        val wrapped = RuntimeException("write failed", NotConnectedException("link gone"))

        assertEquals(LinkFailureKind.LinkLost, classifyLinkFailure(wrapped))
    }

    @Test
    fun aMissingBluetoothAdapterOutranksALinkLoss() {
        val unsupported = IllegalStateException("Bluetooth not supported", NotConnectedException("link gone"))

        assertEquals(LinkFailureKind.Other, classifyLinkFailure(unsupported))
    }
}
