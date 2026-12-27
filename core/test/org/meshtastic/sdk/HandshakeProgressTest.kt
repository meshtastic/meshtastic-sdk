/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.meshtastic.proto.Channel
import org.meshtastic.proto.Config
import org.meshtastic.proto.DeviceMetadata
import org.meshtastic.proto.FromRadio
import org.meshtastic.proto.LockdownStatus
import org.meshtastic.proto.ModuleConfig
import org.meshtastic.proto.MyNodeInfo
import org.meshtastic.proto.NodeInfo
import org.meshtastic.sdk.testing.toFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class HandshakeProgressTest {

    @Test
    fun countsEachItemOnceUntilConnected() = runTest {
        val device = ManualDevice()
        val client = connecting(device)
        assertEquals(HandshakeProgress(0, 0, 0, 0, expectedNodes = null), client.handshakeProgress.value)

        // Firmware's nodedb_count includes its own node, which it sends in both stages.
        device.sendStage1(nodeDbCount = 3)
        device.send { config = Config.Builder().also { it.lora = Config.LoRaConfig.Builder().build() }.build() }
        runCurrent()
        assertEquals(HandshakeProgress(2, 1, 2, 1, expectedNodes = 3), client.handshakeProgress.value)

        device.completeStage1()
        advanceTimeBy(SETTLE_WAITS)
        runCurrent()
        device.sendNode(OWN_NODE)
        device.sendNode(PEER_A)
        runCurrent()
        assertEquals(HandshakeProgress(2, 1, 2, 2, expectedNodes = 3), client.handshakeProgress.value)
        device.sendNode(PEER_B)
        runCurrent()
        assertEquals(HandshakeProgress(2, 1, 2, 3, expectedNodes = 3), client.handshakeProgress.value)

        device.send { config_complete_id = NONCE_STAGE2 }
        runCurrent()
        assertEquals(ConnectionState.Connected, client.connection.value)
        assertNull(client.handshakeProgress.value)
    }

    @Test
    fun noExpectedNodesFromFirmwareThatReportsNoCount() = runTest {
        val device = ManualDevice()
        val client = connecting(device)

        device.sendStage1(nodeDbCount = 0)
        runCurrent()

        assertEquals(HandshakeProgress(2, 1, 2, 1, expectedNodes = null), client.handshakeProgress.value)
    }

    @Test
    fun noExpectedNodesWhenTheNodeDbIsSkipped() = runTest {
        val device = ManualDevice()
        val client = connecting(device, skipNodeDb = true)

        device.sendStage1(nodeDbCount = 3)
        runCurrent()

        assertEquals(HandshakeProgress(2, 1, 2, 1, expectedNodes = null), client.handshakeProgress.value)
    }

    @Test
    fun droppedHandshakeClearsProgressAndTheRetryStartsFromZero() = runTest {
        val device = ManualDevice()
        val client = connecting(device)
        device.sendStage1(nodeDbCount = 3)
        runCurrent()

        device.state.value = TransportState.Error(MeshtasticException.Transport("link lost"), recoverable = true)
        runCurrent()
        assertIs<ConnectionState.Reconnecting>(client.connection.value)
        assertNull(client.handshakeProgress.value)

        advanceTimeBy(2.seconds)
        runCurrent()
        assertIs<ConnectionState.Configuring>(client.connection.value)
        assertEquals(HandshakeProgress(0, 0, 0, 0, expectedNodes = null), client.handshakeProgress.value)
    }

    @Test
    fun lockedDeviceHasNoProgressUntilTheUnlockRestartsTheHandshake() = runTest {
        val device = ManualDevice()
        val client = connecting(device)
        device.sendStage1(nodeDbCount = 3)

        device.sendLockdown(LockdownStatus.State.LOCKED)
        runCurrent()
        assertNull(client.handshakeProgress.value)

        device.sendLockdown(LockdownStatus.State.UNLOCKED)
        runCurrent()
        assertEquals(HandshakeProgress(0, 0, 0, 0, expectedNodes = null), client.handshakeProgress.value)
    }

    private fun TestScope.connecting(device: ManualDevice, skipNodeDb: Boolean = false): RadioClient {
        val client = RadioClient.Builder()
            .transport(device)
            .storage(InMemoryStorageProvider())
            .coroutineContext(backgroundScope.coroutineContext)
            .autoSyncTimeOnConnect(false)
            .autoReconnect(AutoReconnectConfig(initialBackoff = 1.seconds, jitter = 0.0))
            .skipNodeDb(skipNodeDb)
            .build()
        backgroundScope.launch { client.connect() }
        runCurrent()
        return client
    }

    /** Answers nothing by itself, so a test sees the progress between any two frames. */
    private class ManualDevice : RadioTransport {
        override val identity = TransportIdentity("fake:handshake-progress")
        override val state = MutableStateFlow<TransportState>(TransportState.Disconnected)
        private val inbound = MutableSharedFlow<Frame>(extraBufferCapacity = 64)

        override suspend fun connect() {
            state.value = TransportState.Connected
        }

        override suspend fun disconnect() {
            state.value = TransportState.Disconnected
        }

        override suspend fun send(frame: Frame) = Unit

        override fun frames(): Flow<Frame> = inbound

        fun send(build: FromRadio.Builder.() -> Unit) {
            check(inbound.tryEmit(FromRadio.Builder().apply(build).build().toFrame()))
        }

        fun sendNode(num: Int) = send { node_info = NodeInfo.Builder().also { it.num = num }.build() }

        fun sendLockdown(to: LockdownStatus.State) =
            send { lockdown_status = LockdownStatus.Builder().also { it.state = to }.build() }

        /** Everything of Stage 1 but its completion: 2 configs, 1 module config, 2 channels, the own node. */
        fun sendStage1(nodeDbCount: Int) {
            send {
                my_info = MyNodeInfo.Builder().also {
                    it.my_node_num = OWN_NODE
                    it.nodedb_count = nodeDbCount
                }.build()
            }
            sendNode(OWN_NODE)
            send { metadata = DeviceMetadata.Builder().also { it.firmware_version = "2.8.0" }.build() }
            repeat(2) { slot -> send { channel = Channel.Builder().also { it.index = slot }.build() } }
            send { config = Config.Builder().also { it.device = Config.DeviceConfig.Builder().build() }.build() }
            send { config = Config.Builder().also { it.lora = Config.LoRaConfig.Builder().build() }.build() }
            send {
                moduleConfig = ModuleConfig.Builder()
                    .also { it.telemetry = ModuleConfig.TelemetryConfig.Builder().build() }
                    .build()
            }
        }
    }

    private fun ManualDevice.completeStage1() = send { config_complete_id = NONCE_STAGE1 }

    private companion object {
        // Longer than the two 100 ms waits between the stages (docs/architecture/handshake-fsm.md).
        val SETTLE_WAITS = 250.milliseconds
        const val NONCE_STAGE1 = 69420
        const val NONCE_STAGE2 = 69421
        const val OWN_NODE = 0x1001
        const val PEER_A = 0x2002
        const val PEER_B = 0x3003
    }
}
