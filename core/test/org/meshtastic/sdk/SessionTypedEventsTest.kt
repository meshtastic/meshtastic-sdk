/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.encodeUtf8
import org.meshtastic.proto.AdminMessage
import org.meshtastic.proto.Channel
import org.meshtastic.proto.ChannelSettings
import org.meshtastic.proto.ClientNotification
import org.meshtastic.proto.Config
import org.meshtastic.proto.Data
import org.meshtastic.proto.DeviceMetadata
import org.meshtastic.proto.FromRadio
import org.meshtastic.proto.LogRecord
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.ModuleConfig
import org.meshtastic.proto.MqttClientProxyMessage
import org.meshtastic.proto.MyNodeInfo
import org.meshtastic.proto.NodeInfo
import org.meshtastic.proto.PortNum
import org.meshtastic.proto.User
import org.meshtastic.sdk.testing.FakeRadioTransport
import org.meshtastic.sdk.testing.toFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The typed events a session consumer projects from, and their order relative to packets. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionTypedEventsTest {

    @Test
    fun aLivePacketComesBeforeTheNodeChangeItCauses() = runTest {
        val (transport, client, events) = connected()

        transport.injectPacket(textFrom(PEER, id = 900))
        runCurrent()

        val packetIndex = events.indexOfFirst { it is RadioSessionEvent.Packet && it.packet.id == 900 }
        val nodeIndex = events.indexOfFirst {
            it is RadioSessionEvent.NodeChanged && (it.change as? NodeChange.Added)?.node?.num == PEER
        }
        assertTrue(packetIndex >= 0 && nodeIndex > packetIndex, "packet then node change: $events")
        client.disconnect()
    }

    @Test
    fun aPacketFromAnOfflineNodeComesBeforeItsCameOnline() = runTest {
        val (transport, client, events) = connected(presenceTimeout = 1.seconds)
        transport.injectPacket(textFrom(PEER, id = 901))
        runCurrent()
        advanceTimeBy(30.seconds)
        runCurrent()
        assertTrue(events.any { it is RadioSessionEvent.NodeChanged && it.change is NodeChange.WentOffline })

        transport.injectPacket(textFrom(PEER, id = 902))
        runCurrent()

        val packetIndex = events.indexOfFirst { it is RadioSessionEvent.Packet && it.packet.id == 902 }
        val onlineIndex = events.indexOfFirst {
            it is RadioSessionEvent.NodeChanged &&
                it.change is NodeChange.CameOnline
        }
        assertTrue(packetIndex >= 0 && onlineIndex > packetIndex, "packet then CameOnline: $events")
        client.disconnect()
    }

    @Test
    fun anAckedConfigWriteEmitsConfigChangedWithTheWholeBundle() = runTest {
        val (transport, client, events) = connected()
        val router = Config.Builder().also { wb ->
            wb.device = Config.DeviceConfig.Builder().also { it.role = Config.DeviceConfig.Role.ROUTER }.build()
        }.build()

        ackLastAdmin(transport) { client.admin.setConfig(router) }

        val changed = assertIs<RadioSessionEvent.ConfigChanged>(events.last())
        assertEquals(Config.DeviceConfig.Role.ROUTER, changed.bundle.configs.firstNotNullOf { it.device }.role)
        assertEquals("2.7.0", changed.bundle.metadata.firmware_version)
        // Sections the write did not touch stay in the bundle.
        assertEquals(Config.LoRaConfig.RegionCode.EU_868, changed.bundle.configs.firstNotNullOf { it.lora }.region)
        client.disconnect()
    }

    @Test
    fun anAckedChannelWriteEmitsChannelsChanged() = runTest {
        val (transport, client, events) = connected()
        val secondary = Channel.Builder().also { wb ->
            wb.index = 1
            wb.role = Channel.Role.SECONDARY
            wb.settings = ChannelSettings.Builder().also { it.name = "ops" }.build()
        }.build()

        ackLastAdmin(transport) { client.admin.setChannel(secondary) }

        val changed = assertIs<RadioSessionEvent.ChannelsChanged>(events.last())
        assertEquals("ops", changed.channels[1].settings?.name)
        client.disconnect()
    }

    @Test
    fun ackedNodeWritesEmitNodeChanged() = runTest {
        val (transport, client, events) = connected()
        transport.injectFrame(
            FromRadio.Builder().also { wb ->
                wb.node_info = NodeInfo.Builder().also { it.num = PEER }.build()
            }.build().toFrame(),
        )
        runCurrent()

        ackLastAdmin(transport) { client.admin.setFavorite(NodeId(PEER), favorite = true) }
        val favorite = assertIs<NodeChange.Updated>(assertIs<RadioSessionEvent.NodeChanged>(events.last()).change)
        assertTrue(favorite.node.is_favorite)

        ackLastAdmin(transport) { client.admin.setOwner(User.Builder().also { it.long_name = "Base" }.build()) }
        val owner = assertIs<NodeChange.Updated>(assertIs<RadioSessionEvent.NodeChanged>(events.last()).change)
        assertEquals("Base", owner.node.user?.long_name)
        assertEquals(LOCAL, owner.node.num)

        ackLastAdmin(transport) { client.admin.removeNode(NodeId(PEER)) }
        assertEquals(NodeChange.Removed(NodeId(PEER)), assertIs<RadioSessionEvent.NodeChanged>(events.last()).change)
        assertTrue(NodeId(PEER) !in client.nodeSnapshot())
        client.disconnect()
    }

    @Test
    fun anAckedMuteToggleFlipsTheNodesMutedFlag() = runTest {
        val (transport, client, events) = connected()
        transport.injectFrame(
            FromRadio.Builder().also { wb ->
                wb.node_info = NodeInfo.Builder().also { it.num = PEER }.build()
            }.build().toFrame(),
        )
        runCurrent()

        ackLastAdmin(transport) { client.admin.toggleMuted(NodeId(PEER)) }

        val muted = assertIs<NodeChange.Updated>(assertIs<RadioSessionEvent.NodeChanged>(events.last()).change)
        assertTrue(muted.node.is_muted)
        client.disconnect()
    }

    @Test
    fun ignoringAnUnknownNodeAddsItAsIgnored() = runTest {
        val (transport, client, events) = connected()

        ackLastAdmin(transport) { client.admin.setIgnored(NodeId(PEER), ignored = true) }

        val added = assertIs<NodeChange.Added>(assertIs<RadioSessionEvent.NodeChanged>(events.last()).change)
        assertEquals(PEER, added.node.num)
        assertTrue(added.node.is_ignored)
        client.disconnect()
    }

    @Test
    fun anAckedFixedPositionMovesOurNodeAndSetsTheConfigFlag() = runTest {
        val (transport, client, events) = connected()
        val position = org.meshtastic.proto.Position.Builder().also { wb ->
            wb.latitude_i = 377_749_000
            wb.longitude_i = -1_224_194_000
        }.build()

        ackLastAdmin(transport) { client.admin.setFixedPosition(position) }

        val moved = events.filterIsInstance<RadioSessionEvent.NodeChanged>().map { it.change }
            .filterIsInstance<NodeChange.Updated>().last { it.node.num == LOCAL }
        assertEquals(377_749_000, moved.node.position?.latitude_i)
        val config = assertIs<RadioSessionEvent.ConfigChanged>(events.last())
        assertEquals(true, config.bundle.configs.firstNotNullOf { it.position }.fixed_position)
        client.disconnect()
    }

    @Test
    fun aLocalReadAnswerReplacesTheValueAnAckedWriteMirrored() = runTest {
        val storage = InMemoryStorage()
        val (transport, client, events) = connected(storage = storage)
        val written = Config.LoRaConfig.Builder().also { wb ->
            wb.region = Config.LoRaConfig.RegionCode.EU_868
            wb.use_preset = true
            wb.spread_factor = 11
            wb.coding_rate = 9
        }.build()
        ackLastAdmin(transport) { client.admin.setConfig(Config.Builder().also { it.lora = written }.build()) }
        // AdminModule stores an out-of-range coding rate as LORA_CR_DEFAULT and answers a get with what it stores.
        val stored = written.newBuilder().also { it.coding_rate = 5 }.build()

        val answered = answerLastRead(transport, configAnswer(Config.Builder().also { it.lora = stored }.build())) {
            client.admin.getConfig(AdminMessage.ConfigType.LORA_CONFIG)
        }

        assertEquals(stored, assertIs<AdminResult.Success<Config>>(answered).value.lora)
        assertEquals(stored, client.configBundle.value?.configs?.firstNotNullOfOrNull { it.lora })
        val changed = events.filterIsInstance<RadioSessionEvent.ConfigChanged>().last()
        assertEquals(stored, changed.bundle.configs.firstNotNullOf { it.lora })
        assertEquals(stored, storage.loadConfig()?.configs?.firstNotNullOfOrNull { it.lora })
        assertTrue(events.none { (it as? RadioSessionEvent.Event)?.event is MeshEvent.ExternalConfigChange })
        client.disconnect()
    }

    @Test
    fun aReadAnswerEqualToAnAckedWriteEmitsNoSecondConfigChanged() = runTest {
        val (transport, client, events) = connected()
        val fixed = positionConfig(fixed = true)
        ackLastAdmin(transport) { client.admin.setConfig(fixed) }
        val changesAfterWrite = events.count { it is RadioSessionEvent.ConfigChanged }

        answerLastRead(transport, configAnswer(fixed)) {
            client.admin.getConfig(AdminMessage.ConfigType.POSITION_CONFIG)
        }

        assertEquals(1, changesAfterWrite)
        assertEquals(changesAfterWrite, events.count { it is RadioSessionEvent.ConfigChanged })
        client.disconnect()
    }

    // Regression: a module config read answer added a second section beside the one the session held.
    @Test
    fun aLocalModuleConfigReadAnswerReplacesThatSection() = runTest {
        val (transport, client, events) = connected()
        fun mqtt(enabled: Boolean) = ModuleConfig.Builder().also { wb ->
            wb.mqtt = ModuleConfig.MQTTConfig.Builder().also { it.enabled = enabled }.build()
        }.build()
        ackLastAdmin(transport) { client.admin.setModuleConfig(mqtt(enabled = false)) }

        answerLastRead(transport, AdminMessage.Builder().also { it.get_module_config_response = mqtt(true) }.build()) {
            client.admin.getModuleConfig(AdminMessage.ModuleConfigType.MQTT_CONFIG)
        }

        assertEquals(listOf(mqtt(true)), client.configBundle.value?.moduleConfigs)
        val changes = events.filterIsInstance<RadioSessionEvent.ConfigChanged>()
        assertEquals(2, changes.size)
        assertEquals(listOf(mqtt(true)), changes.last().bundle.moduleConfigs)
        client.disconnect()
    }

    // Regression: a channel read answer updated channels in memory but not in storage.
    @Test
    fun aLocalChannelReadReplacesThatChannelAndARepeatChangesNothing() = runTest {
        val storage = InMemoryStorage()
        val (transport, client, events) = connected(storage = storage)
        val renamed = Channel.Builder().also { wb ->
            wb.role = Channel.Role.PRIMARY
            wb.settings = ChannelSettings.Builder().also { it.name = "ops" }.build()
        }.build()

        repeat(2) {
            answerLastRead(transport, AdminMessage.Builder().also { it.get_channel_response = renamed }.build()) {
                client.admin.getChannel(ChannelIndex(0))
            }
        }

        runCurrent()

        assertEquals(listOf(renamed), client.channels.value)
        assertEquals(listOf(renamed), events.filterIsInstance<RadioSessionEvent.ChannelsChanged>().single().channels)
        assertEquals(listOf(renamed), storage.loadChannels())
        client.disconnect()
    }

    @Test
    fun aRemoteNodesReadAnswerLeavesTheSessionsConfigAlone() = runTest {
        val (transport, client, events) = connected()
        val before = client.configBundle.value
        val us = Config.Builder().also { wb ->
            wb.lora = Config.LoRaConfig.Builder().also { it.region = Config.LoRaConfig.RegionCode.US }.build()
        }.build()

        val answered = answerLastRead(transport, configAnswer(us), fromNode = PEER) {
            client.admin.forNode(NodeId(PEER)).getConfig(AdminMessage.ConfigType.LORA_CONFIG)
        }

        assertEquals(AdminResult.Success(us), answered)
        assertEquals(before, client.configBundle.value)
        assertTrue(events.none { it is RadioSessionEvent.ConfigChanged })
        client.disconnect()
    }

    @Test
    fun aLocalReadReturnsWithItsAnswerAlreadyInTheConfigBundle() = runTest {
        val (transport, client, _) = connected()
        val us = Config.LoRaConfig.Builder().also { it.region = Config.LoRaConfig.RegionCode.US }.build()
        val before = transport.outboundPackets().size
        // Unconfined: the caller resumes inside the engine's handling of the answer, as on a thread pool.
        val seen = async(UnconfinedTestDispatcher(testScheduler)) {
            client.admin.getConfig(AdminMessage.ConfigType.LORA_CONFIG)
            client.configBundle.value?.configs?.firstNotNullOfOrNull { it.lora }
        }
        runCurrent()
        val read = transport.outboundPackets().drop(before).last { it.decoded?.portnum == PortNum.ADMIN_APP }
        transport.injectAdminResponse(read.id, configAnswer(Config.Builder().also { it.lora = us }.build()))
        runCurrent()

        assertEquals(us, seen.await())
        client.disconnect()
    }

    @Test
    fun anUncorrelatedLocalAnswerChangesNothing() = runTest {
        val (transport, client, events) = connected()
        val before = client.configBundle.value
        val us = Config.Builder().also { wb ->
            wb.lora = Config.LoRaConfig.Builder().also { it.region = Config.LoRaConfig.RegionCode.US }.build()
        }.build()

        transport.injectAdminResponse(requestId = 4242, response = configAnswer(us))
        runCurrent()

        assertEquals(before, client.configBundle.value)
        assertTrue(events.none { it is RadioSessionEvent.ConfigChanged })
        client.disconnect()
    }

    @Test
    fun aBatchMirrorsItsWritesInTheOrderTheDeviceAppliedThem() = runTest {
        val (transport, client, _) = connected()

        // AdminModule: set_fixed_position sets config.position.fixed_position, and a later set_config
        // replaces config.position whole, so the device ends with the flag cleared.
        val edit = async {
            client.admin.editSettings {
                setFixedPosition(HERE)
                setConfig(positionConfig(fixed = false))
            }
        }
        ackAdminUntilSettled(transport)

        assertIs<AdminResult.Success<Unit>>(edit.await())
        assertEquals(false, client.configBundle.value?.configs?.firstNotNullOfOrNull { it.position }?.fixed_position)
        client.disconnect()
    }

    @Test
    fun aBatchPersistsTheConfigItsLastWriteLeaves() = runTest {
        val storage = InMemoryStorage()
        val (transport, client, _) = connected(storage = storage)

        // The device ends with fixed_position set: set_fixed_position comes after the set_config that cleared it.
        val edit = async {
            client.admin.editSettings {
                setConfig(positionConfig(fixed = false))
                setFixedPosition(HERE)
            }
        }
        ackAdminUntilSettled(transport)

        assertIs<AdminResult.Success<Unit>>(edit.await())
        assertEquals(true, storage.loadConfig()?.configs?.firstNotNullOfOrNull { it.position }?.fixed_position)
        client.disconnect()
    }

    // Regression: a batch's commit mirror put back the as-written section that its own read had answered.
    @Test
    fun aBatchKeepsItsReadAnswerOverTheEarlierWriteItCoversAndMirrorsTheOthers() = runTest {
        val storage = InMemoryStorage()
        val (transport, client, events) = connected(storage = storage)
        val router = Config.Builder().also { wb ->
            wb.device = Config.DeviceConfig.Builder().also { it.role = Config.DeviceConfig.Role.ROUTER }.build()
        }.build()
        val written = Config.LoRaConfig.Builder().also { wb ->
            wb.region = Config.LoRaConfig.RegionCode.EU_868
            wb.coding_rate = 9
        }.build()
        // Inside an open edit AdminModule applies the set to RAM and answers a get with the coerced value it stores.
        val stored = written.newBuilder().also { it.coding_rate = 5 }.build()

        val batch = async {
            client.admin.batch {
                setConfig(router)
                setConfig(Config.Builder().also { it.lora = written }.build())
                getConfig(AdminMessage.ConfigType.LORA_CONFIG)
            }
        }
        answerBatchRead(transport, configAnswer(Config.Builder().also { it.lora = stored }.build()))
        assertEquals(stored, batch.await().lora)
        runCurrent()

        val configs = client.configBundle.value?.configs
        assertEquals(stored, configs?.firstNotNullOfOrNull { it.lora })
        assertEquals(Config.DeviceConfig.Role.ROUTER, configs?.firstNotNullOfOrNull { it.device }?.role)
        val changed = events.filterIsInstance<RadioSessionEvent.ConfigChanged>().last()
        assertEquals(stored, changed.bundle.configs.firstNotNullOf { it.lora })
        assertEquals(stored, storage.loadConfig()?.configs?.firstNotNullOfOrNull { it.lora })
        client.disconnect()
    }

    // Regression: a batch read that dropped the position write it covered let set_fixed_position set the flag again.
    @Test
    fun aBatchReadKeepsTheAnsweredFixedPositionFlagOverAnEarlierSetFixedPosition() = runTest {
        val (transport, client, _) = connected()

        // AdminModule: set_fixed_position sets the flag, then set_config replaces config.position whole.
        val batch = async {
            client.admin.batch {
                setFixedPosition(HERE)
                setConfig(positionConfig(fixed = false))
                getConfig(AdminMessage.ConfigType.POSITION_CONFIG)
            }
        }
        answerBatchRead(transport, configAnswer(positionConfig(fixed = false)))
        batch.await()

        assertEquals(false, client.configBundle.value?.configs?.firstNotNullOfOrNull { it.position }?.fixed_position)
        assertEquals(HERE, client.ownNode.value?.position)
        client.disconnect()
    }

    // Regression: a batch that only read mirrored its answer again at commit, a second ConfigChanged.
    @Test
    fun aBatchThatOnlyReadsAddsNoConfigChangedAtCommit() = runTest {
        val (transport, client, events) = connected()
        val mqtt = ModuleConfig.Builder().also { wb ->
            wb.mqtt = ModuleConfig.MQTTConfig.Builder().also { it.enabled = true }.build()
        }.build()
        val before = events.count { it is RadioSessionEvent.ConfigChanged }

        val batch = async { client.admin.batch { getModuleConfig(AdminMessage.ModuleConfigType.MQTT_CONFIG) } }
        answerBatchRead(transport, AdminMessage.Builder().also { it.get_module_config_response = mqtt }.build())
        batch.await()
        runCurrent()

        // The read adds the MQTT section the session lacked; the commit adds nothing.
        assertEquals(before + 1, events.count { it is RadioSessionEvent.ConfigChanged })
        client.disconnect()
    }

    @Test
    fun aConfigSaveThatFinishesLateDoesNotOverwriteANewerOne() = runTest {
        val inner = InMemoryStorage()
        val firstSave = CompletableDeferred<Unit>()
        var gateNextSave = false
        val storage = object : DeviceStorage by inner {
            override suspend fun saveConfig(config: ConfigBundle) {
                if (gateNextSave) {
                    gateNextSave = false
                    firstSave.await()
                }
                inner.saveConfig(config)
            }
        }
        val (transport, client, _) = connected(storage = storage)

        gateNextSave = true
        ackLastAdmin(transport) { client.admin.setConfig(positionConfig(fixed = true)) }
        ackLastAdmin(transport) { client.admin.setConfig(positionConfig(fixed = false)) }
        firstSave.complete(Unit)
        runCurrent()

        assertEquals(false, inner.loadConfig()?.configs?.firstNotNullOfOrNull { it.position }?.fixed_position)
        client.disconnect()
    }

    @Test
    fun storedChannelsFillAReadySnapshotWhoseHandshakeHasNone() = runTest {
        val stored = listOf(
            Channel.Builder().also { wb ->
                wb.role = Channel.Role.PRIMARY
                wb.settings = ChannelSettings.Builder().also { it.name = "stored" }.build()
            }.build(),
        )
        val storage = InMemoryStorage()
        storage.recordOwnNode(NodeId(LOCAL), "2.7.0", null)
        storage.saveChannels(stored)
        // A reconnect whose handshake carries no channels: the engine falls back to the stored ones.
        val transport = FakeRadioTransport(
            identity = TransportIdentity("fake:restored-channels"),
            autoHandshake = true,
            nodeNum = LOCAL,
        )
        val client = RadioClient.Builder()
            .transport(transport)
            .storage(PreloadedStorageProvider(storage))
            .coroutineContext(backgroundScope.coroutineContext)
            .autoSyncTimeOnConnect(false)
            .sessionReceive()
            .build()
        val events = mutableListOf<RadioSessionEvent>()
        backgroundScope.launch { client.sessionEvents.collect { events += it } }
        client.connect()
        runCurrent()

        assertEquals(stored, client.channels.value)
        assertEquals(stored, assertIs<RadioSessionEvent.Ready>(events.first()).channels)
        client.disconnect()
    }

    /**
     * Firmware queues client notifications while no client is connected (`main.cpp` sends the
     * low-entropy key warning at boot) and hands them out first once Stage 1 completes
     * (`PhoneAPI::getFromRadio`, `STATE_SEND_PACKETS`: `clientNotification` before `packetForPhone`).
     */
    @Test
    fun handshakeEventsFollowTheReadySnapshotInReceiveOrder() = runTest {
        val transport = FakeRadioTransport(TransportIdentity("fake:handshake-events"), autoQueueStatus = true)
        val client = RadioClient.Builder()
            .transport(transport)
            .storage(InMemoryStorageProvider())
            .coroutineContext(backgroundScope.coroutineContext)
            .autoSyncTimeOnConnect(false)
            .sessionReceive()
            .build()
        val events = mutableListOf<RadioSessionEvent>()
        backgroundScope.launch { client.sessionEvents.collect { events += it } }
        val connectJob = backgroundScope.async { client.connect() }
        runCurrent()
        transport.nodeNum = LOCAL
        transport.inject { it.my_info = MyNodeInfo.Builder().also { m -> m.my_node_num = LOCAL }.build() }
        transport.inject { it.config_complete_id = NONCE_STAGE1 }
        runCurrent()
        val notification = ClientNotification.Builder().also { wb ->
            wb.level = LogRecord.Level.WARNING
            wb.message = "low entropy key"
        }.build()
        transport.inject { it.clientNotification = notification }
        transport.injectPacket(textFrom(PEER, id = 950))
        val proxied = MqttClientProxyMessage.Builder().also { wb -> wb.topic = "msh/test" }.build()
        transport.inject { it.mqttClientProxyMessage = proxied }
        repeat(2) {
            advanceTimeBy(INTER_STAGE_SETTLE_MS + 1)
            runCurrent()
        }
        transport.inject { it.node_info = NodeInfo.Builder().also { n -> n.num = LOCAL }.build() }
        transport.inject { it.config_complete_id = NONCE_STAGE2 }
        runCurrent()
        connectJob.await()

        assertIs<RadioSessionEvent.Ready>(events.first())
        val ordered = events.drop(1).mapNotNull { event ->
            when (event) {
                is RadioSessionEvent.Event -> (event.event as? MeshEvent.Notification)?.notification
                    ?: (event.event as? MeshEvent.MqttProxyMessage)?.message

                is RadioSessionEvent.Packet -> event.packet.id.takeIf { it == 950 }

                else -> null
            }
        }
        assertEquals(listOf(notification, 950, proxied), ordered)
        client.disconnect()
    }

    // A reconnect skips handleConnect, so channels read for the old device must not outlive its replacement.
    @Test
    fun anotherDeviceOnTheTransportNeverInheritsTheStoredChannels() = runTest {
        val stored = listOf(
            Channel.Builder().also { wb ->
                wb.role = Channel.Role.PRIMARY
                wb.settings = ChannelSettings.Builder().also { it.name = "stored" }.build()
            }.build(),
        )
        val storage = InMemoryStorage()
        storage.recordOwnNode(NodeId(LOCAL), "2.7.0", null)
        storage.saveChannels(stored)
        // The engine saves the bundle with the channels after each handshake; its my_info names the old device.
        storage.saveConfig(
            ConfigBundle(
                myInfo = MyNodeInfo.Builder().also { it.my_node_num = LOCAL }.build(),
                metadata = DeviceMetadata.Builder().build(),
                configs = emptyList(),
                moduleConfigs = emptyList(),
            ),
        )
        // A different radio on the same transport, whose handshakes report no channels.
        val transport = FakeRadioTransport(
            identity = TransportIdentity("fake:replaced-device"),
            autoHandshake = true,
            nodeNum = OTHER_DEVICE,
        )
        val client = RadioClient.Builder()
            .transport(transport)
            .storage(PreloadedStorageProvider(storage))
            .coroutineContext(backgroundScope.coroutineContext)
            .autoSyncTimeOnConnect(false)
            .autoReconnect(AutoReconnectConfig(enabled = true, initialBackoff = 1.seconds, jitter = 0.0))
            .sessionReceive()
            .build()
        val events = mutableListOf<RadioSessionEvent>()
        backgroundScope.launch { client.sessionEvents.collect { events += it } }
        client.connect()
        runCurrent()
        assertEquals(null, client.channels.value)

        transport.simulateError(IllegalStateException("link lost"))
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()

        val readies = events.filterIsInstance<RadioSessionEvent.Ready>()
        assertEquals(2, readies.size, "the reconnect reached Ready: $events")
        assertEquals(null, readies.last().channels)
        assertEquals(null, client.channels.value)
        client.disconnect()
    }

    private class PreloadedStorageProvider(private val storage: DeviceStorage) : StorageProvider {
        override suspend fun activate(identity: TransportIdentity): DeviceStorage = storage
    }

    // Acks every acked admin write, the batch's begin and commit among them, until none is left.
    private fun TestScope.ackAdminUntilSettled(transport: FakeRadioTransport) {
        val acked = mutableSetOf<Int>()
        while (true) {
            runCurrent()
            val pending = transport.outboundPackets()
                .filter { it.decoded?.portnum == PortNum.ADMIN_APP && it.want_ack && it.id !in acked }
            if (pending.isEmpty()) return
            for (packet in pending) {
                acked += packet.id
                transport.injectRoutingAck(packet.id)
            }
        }
    }

    // Acks a batch's begin, answers its one get (the only admin packet that wants a response), then acks its commit.
    private fun TestScope.answerBatchRead(transport: FakeRadioTransport, answer: AdminMessage) {
        ackAdminUntilSettled(transport)
        val read = transport.outboundPackets().last { packet ->
            packet.decoded?.portnum == PortNum.ADMIN_APP && packet.decoded?.want_response == true
        }
        transport.injectAdminResponse(read.id, answer)
        ackAdminUntilSettled(transport)
    }

    private fun positionConfig(fixed: Boolean) = Config.Builder().also { wb ->
        wb.position = Config.PositionConfig.Builder().also { it.fixed_position = fixed }.build()
    }.build()

    private data class Connected(
        val transport: FakeRadioTransport,
        val client: RadioClient,
        val events: MutableList<RadioSessionEvent>,
    )

    private suspend fun TestScope.connected(
        presenceTimeout: kotlin.time.Duration = kotlin.time.Duration.INFINITE,
        storage: DeviceStorage? = null,
    ): Connected {
        val transport = FakeRadioTransport(
            identity = TransportIdentity("fake:typed-events"),
            frames = listOf(
                FromRadio.Builder().also { wb ->
                    wb.channel = Channel.Builder().also { it.role = Channel.Role.PRIMARY }.build()
                }.build().toFrame(),
                FromRadio.Builder().also { wb ->
                    wb.metadata = DeviceMetadata.Builder().also { it.firmware_version = "2.7.0" }.build()
                }.build().toFrame(),
                FromRadio.Builder().also { wb ->
                    wb.node_info = NodeInfo.Builder().also { wb ->
                        wb.num = LOCAL
                        wb.user = User.Builder().also { it.long_name = "Old" }.build()
                    }.build()
                }.build().toFrame(),
                FromRadio.Builder().also { wb ->
                    wb.config = Config.Builder().also { wb ->
                        wb.device =
                            Config.DeviceConfig.Builder().also { it.role = Config.DeviceConfig.Role.CLIENT }.build()
                    }.build()
                }.build().toFrame(),
                FromRadio.Builder().also { wb ->
                    wb.config = Config.Builder().also { wb ->
                        wb.lora =
                            Config.LoRaConfig.Builder().also { it.region = Config.LoRaConfig.RegionCode.EU_868 }.build()
                    }.build()
                }.build().toFrame(),
            ),
            autoHandshake = true,
            autoQueueStatus = true,
            nodeNum = LOCAL,
        )
        val client = RadioClient.Builder()
            .transport(transport)
            .storage(storage?.let(::PreloadedStorageProvider) ?: InMemoryStorageProvider())
            .coroutineContext(backgroundScope.coroutineContext)
            .autoSyncTimeOnConnect(false)
            .sessionReceive()
            .clock(object : kotlin.time.Clock {
                override fun now() = kotlin.time.Instant.fromEpochMilliseconds(currentTime)
            })
            .apply { if (presenceTimeout.isFinite()) presenceTimeout(presenceTimeout) }
            .build()
        val events = mutableListOf<RadioSessionEvent>()
        backgroundScope.launch { client.sessionEvents.collect { events += it } }
        client.connect()
        runCurrent()
        assertIs<RadioSessionEvent.Ready>(events.first())
        return Connected(transport, client, events)
    }

    private suspend fun TestScope.ackLastAdmin(transport: FakeRadioTransport, call: suspend () -> AdminResult<Unit>) {
        val before = transport.outboundPackets().size
        val result = async { call() }
        runCurrent()
        val write = transport.outboundPackets().drop(before).last { it.decoded?.portnum == PortNum.ADMIN_APP }
        transport.injectRoutingAck(write.id)
        runCurrent()
        assertIs<AdminResult.Success<Unit>>(result.await())
        runCurrent()
    }

    // Runs [call] and answers its admin get as AdminModule does: from [fromNode], with the get's id as request_id.
    private suspend fun <T> TestScope.answerLastRead(
        transport: FakeRadioTransport,
        answer: AdminMessage,
        fromNode: Int = LOCAL,
        call: suspend () -> AdminResult<T>,
    ): AdminResult<T> {
        val before = transport.outboundPackets().size
        val result = async { call() }
        runCurrent()
        val read = transport.outboundPackets().drop(before).last { it.decoded?.portnum == PortNum.ADMIN_APP }
        transport.injectAdminResponse(read.id, answer, fromNode = fromNode)
        runCurrent()
        return result.await()
    }

    private fun configAnswer(config: Config) = AdminMessage.Builder().also { it.get_config_response = config }.build()

    private fun FakeRadioTransport.inject(block: (FromRadio.Builder) -> Unit) {
        injectFrame(FromRadio.Builder().also(block).build().toFrame())
    }

    private fun textFrom(node: Int, id: Int): MeshPacket = MeshPacket.Builder().also { wb ->
        wb.id = id
        wb.from = node
        wb.to = LOCAL
        wb.rx_time = 1_700_000_000
        wb.decoded = Data.Builder().also { data ->
            data.portnum = PortNum.TEXT_MESSAGE_APP
            data.payload = "hi".encodeUtf8()
        }.build()
    }.build()

    private companion object {
        const val LOCAL = 1
        const val PEER = 0x2222
        const val OTHER_DEVICE = 0x3333
        const val NONCE_STAGE1 = 69420
        const val NONCE_STAGE2 = 69421
        const val INTER_STAGE_SETTLE_MS = 100L
        val HERE: org.meshtastic.proto.Position = org.meshtastic.proto.Position.Builder().also { wb ->
            wb.latitude_i = 377_749_000
            wb.longitude_i = -1_224_194_000
        }.build()
    }
}
