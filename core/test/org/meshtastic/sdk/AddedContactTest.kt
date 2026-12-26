/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.meshtastic.proto.Config
import org.meshtastic.proto.DeviceMetrics
import org.meshtastic.proto.FromRadio
import org.meshtastic.proto.NodeInfo
import org.meshtastic.proto.PortNum
import org.meshtastic.proto.Position
import org.meshtastic.proto.SharedContact
import org.meshtastic.proto.User
import org.meshtastic.sdk.testing.FakeRadioTransport
import org.meshtastic.sdk.testing.TestClock
import org.meshtastic.sdk.testing.toFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/** An acknowledged contact changes the node map by the rules of firmware 2.8's `NodeDB::addFromContact`. */
@OptIn(ExperimentalCoroutinesApi::class)
class AddedContactTest {

    @Test
    fun aContactForAnUnknownNodeAddsItAsAVerifiedFavorite() = runTest {
        val radio = connect()

        add(radio, contact(OFFERED_KEY) { it.manually_verified = true })

        val added = assertIs<NodeChange.Added>(radio.changes.last()).node
        assertEquals(added, radio.client.nodeSnapshot()[NodeId(PEER)])
        assertEquals("Ridge", added.user?.long_name)
        assertEquals("!00002222", added.user?.id)
        assertEquals(OFFERED_KEY, added.user?.public_key)
        assertTrue(added.is_favorite)
        assertTrue(added.is_key_manually_verified)
        assertEquals(0, added.last_heard)
        radio.client.disconnect()
    }

    @Test
    fun aContactWithoutAUserAddsTheBareNode() = runTest {
        val radio = connect()

        add(radio, contact(OFFERED_KEY) { it.user = null })

        val added = assertIs<NodeChange.Added>(radio.changes.last()).node
        assertEquals(NodeInfo.Builder().also { it.num = PEER }.build(), added)
        radio.client.disconnect()
    }

    @Test
    fun aContactWithoutAKeyKeepsTheHeldOne() = runTest {
        val radio = connect(held = { it.user = user("Old", HELD_KEY) })

        add(radio, contact(ByteString.EMPTY))

        val updated = assertIs<NodeChange.Updated>(radio.changes.last()).node
        assertEquals("Ridge", updated.user?.long_name)
        assertEquals(HELD_KEY, updated.user?.public_key)
        radio.client.disconnect()
    }

    @Test
    fun aContactNotMarkedVerifiedCannotReplaceAVerifiedKey() = runTest {
        val radio = connect(
            held = {
                it.user = user("Old", HELD_KEY)
                it.is_key_manually_verified = true
            },
        )
        val before = radio.client.nodeSnapshot()[NodeId(PEER)]

        add(radio, contact(OFFERED_KEY))

        assertEquals(before, radio.client.nodeSnapshot()[NodeId(PEER)])
        radio.client.disconnect()
    }

    @Test
    fun anIgnoredContactLosesItsStarPositionAndTelemetryButKeepsItsKey() = runTest {
        val radio = connect(
            held = {
                it.user = user("Old", HELD_KEY)
                it.is_favorite = true
                it.position = Position.Builder().also { wb -> wb.latitude_i = 377_749_000 }.build()
                it.device_metrics = DeviceMetrics.Builder().also { wb -> wb.battery_level = 80 }.build()
            },
        )

        add(radio, contact(OFFERED_KEY) { it.should_ignore = true })

        val ignored = assertIs<NodeChange.Updated>(radio.changes.last()).node
        assertTrue(ignored.is_ignored)
        assertFalse(ignored.is_favorite)
        assertNull(ignored.position)
        assertNull(ignored.device_metrics)
        assertEquals(OFFERED_KEY, ignored.user?.public_key)
        radio.client.disconnect()
    }

    @Test
    fun aClientBaseMarksTheContactHeardInsteadOfAFavorite() = runTest {
        val radio = connect(role = Config.DeviceConfig.Role.CLIENT_BASE)

        add(radio, contact(OFFERED_KEY))

        val added = assertIs<NodeChange.Added>(radio.changes.last()).node
        assertFalse(added.is_favorite)
        assertEquals(NOW, added.last_heard)
        radio.client.disconnect()
    }

    private class Radio(val transport: FakeRadioTransport, val client: RadioClient) {
        val changes = mutableListOf<NodeChange>()
    }

    private suspend fun TestScope.connect(
        role: Config.DeviceConfig.Role = Config.DeviceConfig.Role.CLIENT,
        held: ((NodeInfo.Builder) -> Unit)? = null,
    ): Radio {
        val transport = FakeRadioTransport(
            identity = TransportIdentity("fake:added-contact"),
            frames = listOf(
                FromRadio.Builder().also { wb ->
                    wb.config = Config.Builder().also { config ->
                        config.device = Config.DeviceConfig.Builder().also { it.role = role }.build()
                    }.build()
                }.build().toFrame(),
            ),
            autoHandshake = true,
            autoQueueStatus = true,
        )
        val client = RadioClient.Builder()
            .transport(transport)
            .storage(InMemoryStorageProvider())
            .coroutineContext(backgroundScope.coroutineContext)
            .autoSyncTimeOnConnect(false)
            .clock(TestClock(Instant.fromEpochSeconds(NOW.toLong())))
            .build()
        client.connect()
        runCurrent()
        if (held != null) {
            val node = NodeInfo.Builder().also { it.num = PEER }.also(held).build()
            transport.injectFrame(FromRadio.Builder().also { it.node_info = node }.build().toFrame())
            runCurrent()
        }
        val radio = Radio(transport, client)
        backgroundScope.launch { client.nodes.collect { radio.changes += it } }
        runCurrent()
        return radio
    }

    private suspend fun TestScope.add(radio: Radio, contact: SharedContact) {
        val result = async { radio.client.admin.addContact(contact) }
        runCurrent()
        val write = radio.transport.outboundPackets().last { it.decoded?.portnum == PortNum.ADMIN_APP }
        radio.transport.injectRoutingAck(write.id)
        runCurrent()
        assertIs<AdminResult.Success<Unit>>(result.await())
        runCurrent()
    }

    private fun contact(key: ByteString, edit: (SharedContact.Builder) -> Unit = {}): SharedContact =
        SharedContact.Builder().also { wb ->
            wb.node_num = PEER
            wb.user = user("Ridge", key)
        }.also(edit).build()

    private fun user(name: String, key: ByteString) = User.Builder().also { wb ->
        wb.long_name = name
        wb.public_key = key
    }.build()

    private companion object {
        const val PEER = 0x2222
        const val NOW = 1_700_000_000
        val HELD_KEY = ByteArray(32) { 1 }.toByteString()
        val OFFERED_KEY = ByteArray(32) { 2 }.toByteString()
    }
}
