/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.toByteString
import org.meshtastic.proto.AdminMessage
import org.meshtastic.proto.Channel
import org.meshtastic.proto.Config
import org.meshtastic.proto.DeviceConnectionStatus
import org.meshtastic.proto.DeviceMetadata
import org.meshtastic.proto.DeviceUIConfig
import org.meshtastic.proto.HamParameters
import org.meshtastic.proto.KeyVerificationAdmin
import org.meshtastic.proto.LockdownStatus
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.ModuleConfig
import org.meshtastic.proto.NodeRemoteHardwarePinsResponse
import org.meshtastic.proto.PortNum
import org.meshtastic.proto.Position
import org.meshtastic.proto.Routing
import org.meshtastic.proto.SensorConfig
import org.meshtastic.proto.SharedContact
import org.meshtastic.proto.User
import org.meshtastic.sdk.testing.FakeRadioTransport
import org.meshtastic.sdk.testing.toFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class AdminApiImplComprehensiveTest {

    @Test
    fun getDeviceConfigReturnsDeviceSection() = runTest {
        val expected = Config.Builder().also { wb ->
            wb.device = Config.DeviceConfig.Builder().also { wb ->
                wb.role = Config.DeviceConfig.Role.CLIENT
            }.build()
        }.build()
        assertRpcOperation(
            call = { it.getConfig(AdminMessage.ConfigType.DEVICE_CONFIG) },
            requestMatches = { it.get_config_request == AdminMessage.ConfigType.DEVICE_CONFIG },
            expected = AdminResult.Success(expected),
        ) { transport, packet ->
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_config_response = expected
                }.build(),
            )
        }
    }

    @Test
    fun getLoraConfigReturnsLoraSection() = runTest {
        val expected = Config.Builder().also { wb ->
            wb.lora = Config.LoRaConfig.Builder().also { wb ->
                wb.use_preset = true
            }.build()
        }.build()
        assertRpcOperation(
            call = { it.getConfig(AdminMessage.ConfigType.LORA_CONFIG) },
            requestMatches = { it.get_config_request == AdminMessage.ConfigType.LORA_CONFIG },
            expected = AdminResult.Success(expected),
        ) { transport, packet ->
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_config_response = expected
                }.build(),
            )
        }
    }

    @Test
    fun getBluetoothConfigReturnsBluetoothSection() = runTest {
        val expected = Config.Builder().also { wb ->
            wb.bluetooth = Config.BluetoothConfig.Builder().also { wb ->
                wb.enabled = true
            }.build()
        }.build()
        assertRpcOperation(
            call = { it.getConfig(AdminMessage.ConfigType.BLUETOOTH_CONFIG) },
            requestMatches = { it.get_config_request == AdminMessage.ConfigType.BLUETOOTH_CONFIG },
            expected = AdminResult.Success(expected),
        ) { transport, packet ->
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_config_response = expected
                }.build(),
            )
        }
    }

    @Test
    fun getDisplayConfigReturnsDisplaySection() = runTest {
        val expected = Config.Builder().also { wb ->
            wb.display = Config.DisplayConfig.Builder().also { wb ->
                wb.screen_on_secs = 45
            }.build()
        }.build()
        assertRpcOperation(
            call = { it.getConfig(AdminMessage.ConfigType.DISPLAY_CONFIG) },
            requestMatches = { it.get_config_request == AdminMessage.ConfigType.DISPLAY_CONFIG },
            expected = AdminResult.Success(expected),
        ) { transport, packet ->
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_config_response = expected
                }.build(),
            )
        }
    }

    @Test
    fun getNetworkConfigReturnsNetworkSection() = runTest {
        val expected = Config.Builder().also { wb ->
            wb.network = Config.NetworkConfig.Builder().also { wb ->
                wb.wifi_enabled = true
                wb.wifi_ssid = "mesh"
            }.build()
        }.build()
        assertRpcOperation(
            call = { it.getConfig(AdminMessage.ConfigType.NETWORK_CONFIG) },
            requestMatches = { it.get_config_request == AdminMessage.ConfigType.NETWORK_CONFIG },
            expected = AdminResult.Success(expected),
        ) { transport, packet ->
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_config_response = expected
                }.build(),
            )
        }
    }

    @Test
    fun getPositionConfigReturnsPositionSection() = runTest {
        val expected = Config.Builder().also { wb ->
            wb.position = Config.PositionConfig.Builder().also { wb ->
                wb.position_broadcast_secs = 300
            }.build()
        }.build()
        assertRpcOperation(
            call = { it.getConfig(AdminMessage.ConfigType.POSITION_CONFIG) },
            requestMatches = { it.get_config_request == AdminMessage.ConfigType.POSITION_CONFIG },
            expected = AdminResult.Success(expected),
        ) { transport, packet ->
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_config_response = expected
                }.build(),
            )
        }
    }

    @Test
    fun getPowerConfigReturnsPowerSection() = runTest {
        val expected = Config.Builder().also { wb ->
            wb.power = Config.PowerConfig.Builder().also { wb ->
                wb.is_power_saving = true
            }.build()
        }.build()
        assertRpcOperation(
            call = { it.getConfig(AdminMessage.ConfigType.POWER_CONFIG) },
            requestMatches = { it.get_config_request == AdminMessage.ConfigType.POWER_CONFIG },
            expected = AdminResult.Success(expected),
        ) { transport, packet ->
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_config_response = expected
                }.build(),
            )
        }
    }

    @Test
    fun getSecurityConfigReturnsSecuritySection() = runTest {
        val expected = Config.Builder().also { wb ->
            wb.security = Config.SecurityConfig.Builder().also { wb ->
                wb.is_managed = true
            }.build()
        }.build()
        assertRpcOperation(
            call = { it.getConfig(AdminMessage.ConfigType.SECURITY_CONFIG) },
            requestMatches = { it.get_config_request == AdminMessage.ConfigType.SECURITY_CONFIG },
            expected = AdminResult.Success(expected),
        ) { transport, packet ->
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_config_response = expected
                }.build(),
            )
        }
    }

    @Test
    fun setDeviceConfigBuilderSendsDeviceSection() = runTest {
        val current = Config.DeviceConfig.Builder().also { wb ->
            wb.role = Config.DeviceConfig.Role.ROUTER
            wb.button_gpio = 7
        }.build()
        val expected = Config.Builder().also { wb ->
            wb.device = current.newBuilder().also { wb ->
                wb.role = Config.DeviceConfig.Role.CLIENT
            }.build()
        }.build()
        assertReadModifyWrite(
            type = AdminMessage.ConfigType.DEVICE_CONFIG,
            current = Config.Builder().also { wb -> wb.device = current }.build(),
            call = {
                it.setDeviceConfig {
                    this.newBuilder().also { wb ->
                        wb.role = Config.DeviceConfig.Role.CLIENT
                    }.build()
                }
            },
            expected = expected,
        )
    }

    @Test
    fun setLoraConfigBuilderSendsLoraSection() = runTest {
        val current = Config.LoRaConfig.Builder().also { wb ->
            wb.region = Config.LoRaConfig.RegionCode.US
            wb.tx_enabled = true
            wb.hop_limit = 3
        }.build()
        val expected = Config.Builder().also { wb ->
            wb.lora = current.newBuilder().also { wb ->
                wb.use_preset = true
            }.build()
        }.build()
        assertReadModifyWrite(
            type = AdminMessage.ConfigType.LORA_CONFIG,
            current = Config.Builder().also { wb -> wb.lora = current }.build(),
            call = {
                it.setLoraConfig {
                    this.newBuilder().also { wb ->
                        wb.use_preset = true
                    }.build()
                }
            },
            expected = expected,
        )
    }

    @Test
    fun setBluetoothConfigBuilderSendsBluetoothSection() = runTest {
        val current = Config.BluetoothConfig.Builder().also { wb ->
            wb.fixed_pin = 123456
            wb.mode = Config.BluetoothConfig.PairingMode.FIXED_PIN
        }.build()
        val expected = Config.Builder().also { wb ->
            wb.bluetooth = current.newBuilder().also { wb ->
                wb.enabled = true
            }.build()
        }.build()
        assertReadModifyWrite(
            type = AdminMessage.ConfigType.BLUETOOTH_CONFIG,
            current = Config.Builder().also { wb -> wb.bluetooth = current }.build(),
            call = {
                it.setBluetoothConfig {
                    this.newBuilder().also { wb ->
                        wb.enabled = true
                    }.build()
                }
            },
            expected = expected,
        )
    }

    @Test
    fun setDisplayConfigBuilderSendsDisplaySection() = runTest {
        val current = Config.DisplayConfig.Builder().also { wb ->
            wb.flip_screen = true
            wb.units = Config.DisplayConfig.DisplayUnits.IMPERIAL
        }.build()
        val expected = Config.Builder().also { wb ->
            wb.display = current.newBuilder().also { wb ->
                wb.screen_on_secs = 45
            }.build()
        }.build()
        assertReadModifyWrite(
            type = AdminMessage.ConfigType.DISPLAY_CONFIG,
            current = Config.Builder().also { wb -> wb.display = current }.build(),
            call = {
                it.setDisplayConfig {
                    this.newBuilder().also { wb ->
                        wb.screen_on_secs = 45
                    }.build()
                }
            },
            expected = expected,
        )
    }

    @Test
    fun setNetworkConfigBuilderSendsNetworkSection() = runTest {
        val current = Config.NetworkConfig.Builder().also { wb ->
            wb.wifi_psk = "sekrit"
            wb.eth_enabled = true
        }.build()
        val expected = Config.Builder().also { wb ->
            wb.network = current.newBuilder().also { wb ->
                wb.wifi_enabled = true
                wb.wifi_ssid = "mesh"
            }.build()
        }.build()
        assertReadModifyWrite(
            type = AdminMessage.ConfigType.NETWORK_CONFIG,
            current = Config.Builder().also { wb -> wb.network = current }.build(),
            call = {
                it.setNetworkConfig {
                    this.newBuilder().also { wb ->
                        wb.wifi_enabled = true
                        wb.wifi_ssid = "mesh"
                    }.build()
                }
            },
            expected = expected,
        )
    }

    @Test
    fun setPositionConfigBuilderSendsPositionSection() = runTest {
        val current = Config.PositionConfig.Builder().also { wb ->
            wb.fixed_position = true
            wb.gps_mode = Config.PositionConfig.GpsMode.ENABLED
        }.build()
        val expected = Config.Builder().also { wb ->
            wb.position = current.newBuilder().also { wb ->
                wb.position_broadcast_secs = 300
            }.build()
        }.build()
        assertReadModifyWrite(
            type = AdminMessage.ConfigType.POSITION_CONFIG,
            current = Config.Builder().also { wb -> wb.position = current }.build(),
            call = {
                it.setPositionConfig {
                    this.newBuilder().also { wb ->
                        wb.position_broadcast_secs = 300
                    }.build()
                }
            },
            expected = expected,
        )
    }

    @Test
    fun setPowerConfigBuilderSendsPowerSection() = runTest {
        val current = Config.PowerConfig.Builder().also { wb ->
            wb.on_battery_shutdown_after_secs = 90
            wb.wait_bluetooth_secs = 15
        }.build()
        val expected = Config.Builder().also { wb ->
            wb.power = current.newBuilder().also { wb ->
                wb.is_power_saving = true
            }.build()
        }.build()
        assertReadModifyWrite(
            type = AdminMessage.ConfigType.POWER_CONFIG,
            current = Config.Builder().also { wb -> wb.power = current }.build(),
            call = {
                it.setPowerConfig {
                    this.newBuilder().also { wb ->
                        wb.is_power_saving = true
                    }.build()
                }
            },
            expected = expected,
        )
    }

    @Test
    fun setSecurityConfigBuilderSendsSecuritySection() = runTest {
        val current = Config.SecurityConfig.Builder().also { wb ->
            wb.serial_enabled = true
            wb.admin_key = listOf(byteArrayOf(7, 8, 9).toByteString())
        }.build()
        val expected = Config.Builder().also { wb ->
            wb.security = current.newBuilder().also { wb ->
                wb.is_managed = true
            }.build()
        }.build()
        assertReadModifyWrite(
            type = AdminMessage.ConfigType.SECURITY_CONFIG,
            current = Config.Builder().also { wb -> wb.security = current }.build(),
            call = {
                it.setSecurityConfig {
                    this.newBuilder().also { wb ->
                        wb.is_managed = true
                    }.build()
                }
            },
            expected = expected,
        )
    }

    @Test
    fun getDeviceMetadataReturnsResponse() = runTest {
        val expected = DeviceMetadata.Builder().also { wb -> wb.firmware_version = "2.5.0" }.build()
        assertRpcOperation(
            call = { it.getDeviceMetadata() },
            requestMatches = { it.get_device_metadata_request == true },
            expected = AdminResult.Success(expected),
        ) { transport, packet ->
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_device_metadata_response = expected
                }.build(),
            )
        }
    }

    @Test
    fun getDeviceMetadataTimeoutReturnsTimeout() = runTest {
        assertRpcOperation(
            call = { it.getDeviceMetadata() },
            requestMatches = { it.get_device_metadata_request == true },
            expected = AdminResult.Timeout,
        ) { _, _ ->
            advanceTimeBy(70.seconds)
        }
    }

    @Test
    fun getModuleConfigReturnsResponse() = runTest {
        val expected = ModuleConfig.Builder().also { wb ->
            wb.mqtt = ModuleConfig.MQTTConfig.Builder().also { wb ->
                wb.enabled = true
            }.build()
        }.build()
        assertRpcOperation(
            call = { it.getModuleConfig(AdminMessage.ModuleConfigType.MQTT_CONFIG) },
            requestMatches = { it.get_module_config_request == AdminMessage.ModuleConfigType.MQTT_CONFIG },
            expected = AdminResult.Success(expected),
        ) { transport, packet ->
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_module_config_response = expected
                }.build(),
            )
        }
    }

    @Test
    fun getModuleConfigRoutingErrorBecomesUnauthorized() = runTest {
        assertRpcOperation(
            call = { it.getModuleConfig(AdminMessage.ModuleConfigType.MQTT_CONFIG) },
            requestMatches = { it.get_module_config_request == AdminMessage.ModuleConfigType.MQTT_CONFIG },
            expected = AdminResult.Unauthorized,
        ) { transport, packet ->
            transport.injectFrame(buildRoutingErrorFrame(packet.id, Routing.Error.NOT_AUTHORIZED))
        }
    }

    @Test
    fun getUiConfigReturnsResponse() = runTest {
        val expected = DeviceUIConfig.Builder().also { wb -> wb.screen_brightness = 128 }.build()
        assertRpcOperation(
            call = { it.getUIConfig() },
            requestMatches = { it.get_ui_config_request == true },
            expected = AdminResult.Success(expected),
        ) { transport, packet ->
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_ui_config_response = expected
                }.build(),
            )
        }
    }

    @Test
    fun getCannedMessagesReturnsResponse() = runTest {
        assertRpcOperation(
            call = { it.getCannedMessages() },
            requestMatches = { it.get_canned_message_module_messages_request == true },
            expected = AdminResult.Success("alpha|bravo"),
        ) { transport, packet ->
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_canned_message_module_messages_response = "alpha|bravo"
                }.build(),
            )
        }
    }

    @Test
    fun getRingtoneReturnsResponse() = runTest {
        assertRpcOperation(
            call = { it.getRingtone() },
            requestMatches = { it.get_ringtone_request == true },
            expected = AdminResult.Success("Test:d=4,o=5,b=100:c"),
        ) { transport, packet ->
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_ringtone_response = "Test:d=4,o=5,b=100:c"
                }.build(),
            )
        }
    }

    @Test
    fun getDeviceConnectionStatusReturnsResponse() = runTest {
        val expected = DeviceConnectionStatus.Builder().build()
        assertRpcOperation(
            call = { it.getDeviceConnectionStatus() },
            requestMatches = { it.get_device_connection_status_request == true },
            expected = AdminResult.Success(expected),
        ) { transport, packet ->
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_device_connection_status_response = expected
                }.build(),
            )
        }
    }

    @Test
    fun getRemoteHardwarePinsReturnsResponse() = runTest {
        val expected = NodeRemoteHardwarePinsResponse.Builder().build()
        assertRpcOperation(
            call = { it.getRemoteHardwarePins() },
            requestMatches = { it.get_node_remote_hardware_pins_request == true },
            expected = AdminResult.Success(expected),
        ) { transport, packet ->
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_node_remote_hardware_pins_response = expected
                }.build(),
            )
        }
    }

    @Test
    fun getChannelUsesOneBasedWireIndex() = runTest {
        val expected = Channel.Builder().also { wb ->
            wb.index = 0
            wb.role = Channel.Role.PRIMARY
        }.build()
        assertRpcOperation(
            call = { it.getChannel(ChannelIndex(0)) },
            requestMatches = { it.get_channel_request == 1 },
            expected = AdminResult.Success(expected),
            assertPacket = { _, admin -> assertEquals(1, admin.get_channel_request) },
        ) { transport, packet ->
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_channel_response = expected
                }.build(),
            )
        }
    }

    @Test
    fun listChannelsPropagatesGetterFailure() = runTest {
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async { client.admin.listChannels() }

            runCurrent()
            val first = latestAdminPacket(transport, outboundBefore) { it.get_channel_request == 1 }
            transport.injectAdminResponse(
                first.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_channel_response = Channel.Builder().also { wb ->
                        wb.index = 0
                        wb.role = Channel.Role.PRIMARY
                    }.build()
                }.build(),
            )
            runCurrent()

            val second = latestAdminPacket(transport, outboundBefore) { it.get_channel_request == 2 }
            transport.injectFrame(buildRoutingErrorFrame(second.id, Routing.Error.NOT_AUTHORIZED))
            runCurrent()

            assertEquals(AdminResult.Unauthorized, deferred.await())
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun setChannelSuccessUpdatesChannelsState() = runTest {
        val channel = Channel.Builder().also { wb ->
            wb.index = 3
            wb.role = Channel.Role.SECONDARY
        }.build()
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async { client.admin.setChannel(channel) }
            runCurrent()

            val packet = latestAdminPacket(transport, outboundBefore) { it.set_channel == channel }
            transport.injectRoutingAck(packet.id)
            runCurrent()

            assertIs<AdminResult.Success<Unit>>(deferred.await())
            val channels = client.channels.value
            assertNotNull(channels)
            assertEquals(channel, channels[3])
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun setChannelTimeoutReturnsTimeout() = runTest {
        val channel = Channel.Builder().also { wb ->
            wb.index = 1
            wb.role = Channel.Role.SECONDARY
        }.build()
        assertAckedOperation(
            call = { it.setChannel(channel) },
            requestMatches = { it.set_channel == channel },
            expected = AdminResult.Timeout,
        ) { _, _ ->
            advanceTimeBy(70.seconds)
        }
    }

    @Test
    fun setChannelNoRouteMapsToFailed() = runTest {
        val channel = Channel.Builder().also { wb ->
            wb.index = 1
            wb.role = Channel.Role.SECONDARY
        }.build()
        assertAckedOperation(
            call = { it.setChannel(channel) },
            requestMatches = { it.set_channel == channel },
            expected = AdminResult.Failed(Routing.Error.NO_ROUTE),
        ) { transport, packet ->
            transport.injectFrame(buildRoutingErrorFrame(packet.id, Routing.Error.NO_ROUTE))
        }
    }

    // Regression: setter ack path reporting NO_ROUTE for a NAK.
    @Test
    fun setChannelGotNakMapsToFailedWithGotNak() = runTest {
        val channel = Channel.Builder().also { wb ->
            wb.index = 1
            wb.role = Channel.Role.SECONDARY
        }.build()
        assertAckedOperation(
            call = { it.setChannel(channel) },
            requestMatches = { it.set_channel == channel },
            expected = AdminResult.Failed(Routing.Error.GOT_NAK),
        ) { transport, packet ->
            transport.injectFrame(buildRoutingErrorFrame(packet.id, Routing.Error.GOT_NAK))
        }
    }

    @Test
    fun setFavoriteTrueSendsSetFavoriteNode() = runTest {
        val node = NodeId(0x01020304)
        assertAckedOperation(
            call = { it.setFavorite(node, favorite = true) },
            requestMatches = { it.set_favorite_node == node.raw },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun setFavoriteFalseSendsRemoveFavoriteNode() = runTest {
        val node = NodeId(0x01020304)
        assertAckedOperation(
            call = { it.setFavorite(node, favorite = false) },
            requestMatches = { it.remove_favorite_node == node.raw },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun setIgnoredTrueSendsSetIgnoredNode() = runTest {
        val node = NodeId(0x05060708)
        assertAckedOperation(
            call = { it.setIgnored(node, ignored = true) },
            requestMatches = { it.set_ignored_node == node.raw },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun setIgnoredFalseSendsRemoveIgnoredNode() = runTest {
        val node = NodeId(0x05060708)
        assertAckedOperation(
            call = { it.setIgnored(node, ignored = false) },
            requestMatches = { it.remove_ignored_node == node.raw },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun toggleMutedSendsToggleCommand() = runTest {
        val node = NodeId(0x0a0b0c0d)
        assertAckedOperation(
            call = { it.toggleMuted(node) },
            requestMatches = { it.toggle_muted_node == node.raw },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun setFixedPositionSendsPosition() = runTest {
        val position = Position.Builder().also { wb ->
            wb.latitude_i = 377749000
            wb.longitude_i = -1224194000
            wb.altitude = 12
        }.build()
        assertAckedOperation(
            call = { it.setFixedPosition(position) },
            requestMatches = { it.set_fixed_position == position },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun removeFixedPositionSendsRemovalFlag() = runTest {
        assertAckedOperation(
            call = { it.removeFixedPosition() },
            requestMatches = { it.remove_fixed_position == true },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun storeUiConfigSendsConfig() = runTest {
        val uiConfig = DeviceUIConfig.Builder().also { wb -> wb.screen_brightness = 64 }.build()
        assertAckedOperation(
            call = { it.storeUIConfig(uiConfig) },
            requestMatches = { it.store_ui_config == uiConfig },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun setCannedMessagesSendsString() = runTest {
        assertAckedOperation(
            call = { it.setCannedMessages("one|two") },
            requestMatches = { it.set_canned_message_module_messages == "one|two" },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun setRingtoneSendsString() = runTest {
        assertAckedOperation(
            call = { it.setRingtone("Ring:d=4,o=5,b=120:c") },
            requestMatches = { it.set_ringtone_message == "Ring:d=4,o=5,b=120:c" },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun backupPreferencesSendsLocation() = runTest {
        assertAckedOperation(
            call = { it.backupPreferences(AdminMessage.BackupLocation.SD) },
            requestMatches = { it.backup_preferences == AdminMessage.BackupLocation.SD },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun restorePreferencesSendsLocation() = runTest {
        assertAckedOperation(
            call = { it.restorePreferences(AdminMessage.BackupLocation.SD) },
            requestMatches = { it.restore_preferences == AdminMessage.BackupLocation.SD },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun removeBackupPreferencesSendsLocation() = runTest {
        assertAckedOperation(
            call = { it.removeBackupPreferences(AdminMessage.BackupLocation.SD) },
            requestMatches = { it.remove_backup_preferences == AdminMessage.BackupLocation.SD },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun removeNodeSendsNodeNum() = runTest {
        val node = NodeId(0x0f0e0d0c)
        assertAckedOperation(
            call = { it.removeNode(node) },
            requestMatches = { it.remove_by_nodenum == node.raw },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun setScaleSendsScale() = runTest {
        assertAckedOperation(
            call = { it.setScale(240) },
            requestMatches = { it.set_scale == 240 },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun sendInputEventSendsInputEvent() = runTest {
        val event = AdminMessage.InputEvent.Builder().also { wb ->
            wb.event_code = 17
            wb.kb_char = 65
        }.build()
        assertAckedOperation(
            call = { it.sendInputEvent(event) },
            requestMatches = { it.send_input_event == event },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun addContactSendsSharedContact() = runTest {
        val contact =
            SharedContact.Builder().also { wb ->
                wb.node_num = 77
                wb.user = User.Builder().also { wb ->
                    wb.id = "!0000004d"
                    wb.long_name = "Contact"
                    wb.short_name = "CT"
                }.build()
            }.build()
        assertAckedOperation(
            call = { it.addContact(contact) },
            requestMatches = { it.add_contact == contact },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun keyVerificationSendsVerification() = runTest {
        val verification = KeyVerificationAdmin.Builder().also { wb ->
            wb.remote_nodenum = 99
            wb.nonce = 1234L
        }.build()
        assertAckedOperation(
            call = { it.keyVerification(verification) },
            requestMatches = { it.key_verification == verification },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun rebootOtaSendsDelaySeconds() = runTest {
        assertAckedOperation(
            call = { it.rebootOta(5.seconds) },
            requestMatches = { it.reboot_ota_seconds == 5 },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun otaRequestSendsEvent() = runTest {
        val event = AdminMessage.OTAEvent.Builder().build()
        assertAckedOperation(
            call = { it.otaRequest(event) },
            requestMatches = { it.ota_request == event },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun setSensorConfigSendsConfig() = runTest {
        val config = SensorConfig.Builder().build()
        assertAckedOperation(
            call = { it.setSensorConfig(config) },
            requestMatches = { it.sensor_config == config },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun exitSimulatorSendsFlag() = runTest {
        assertAckedOperation(
            call = { it.exitSimulator() },
            requestMatches = { it.exit_simulator == true },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun rebootSendsDelaySeconds() = runTest {
        assertAckedOperation(
            call = { it.reboot(3.seconds) },
            requestMatches = { it.reboot_seconds == 3 },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun shutdownSendsDelaySeconds() = runTest {
        assertAckedOperation(
            call = { it.shutdown(4.seconds) },
            requestMatches = { it.shutdown_seconds == 4 },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun enterDfuModeManagedDeviceIsUnauthorized() = runTest {
        val (transport, client) = connectedClient(
            frames = handshakeFrames(
                org.meshtastic.proto.FromRadio.Builder().also { wb ->
                    wb.metadata = DeviceMetadata.Builder().also { wb ->
                        wb.firmware_version = "managed"
                    }.build()
                }.build(),
                org.meshtastic.proto.FromRadio.Builder().also { wb ->
                    wb.config =
                        Config.Builder().also { wb ->
                            wb.security =
                                Config.SecurityConfig.Builder().also { wb ->
                                    wb.is_managed = true
                                }.build()
                        }.build()
                }.build(),
            ),
        )
        client.connect()
        runCurrent()
        try {
            assertNotNull(client.configBundle.value)
            val outboundBefore = transport.outboundPackets().size
            assertEquals(AdminResult.Unauthorized, client.admin.enterDfuMode())
            assertEquals(outboundBefore, transport.outboundPackets().size)
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    // Firmware built with PhoneAPI access control skips the is_managed refusal for an authorized link
    // (AdminModule.cpp, MESHTASTIC_PHONEAPI_ACCESS_CONTROL) and reports a lockdown status on every link
    // (PhoneAPI::sendConfigComplete queues DISABLED when lockdown is off).
    @Test
    fun enterDfuModeManagedDeviceWithLinkAccessControlIsSent() = runTest {
        val (transport, client) = connectedClient(
            frames = handshakeFrames(
                org.meshtastic.proto.FromRadio.Builder().also { wb ->
                    wb.config = Config.Builder().also { wb ->
                        wb.security = Config.SecurityConfig.Builder().also { wb -> wb.is_managed = true }.build()
                    }.build()
                }.build(),
            ),
        )
        client.connect()
        runCurrent()
        transport.injectFrame(
            fromRadioFrame(
                org.meshtastic.proto.FromRadio.Builder().also { wb ->
                    wb.lockdown_status = LockdownStatus.Builder().also { wb ->
                        wb.state = LockdownStatus.State.DISABLED
                    }.build()
                }.build(),
            ),
        )
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            assertEquals(AdminResult.Success(Unit), client.admin.enterDfuMode())
            runCurrent()
            assertTrue(
                transport.outboundPackets().drop(outboundBefore).any { adminOf(it)?.enter_dfu_mode_request == true },
            )
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun deleteFileTimeoutReturnsTimeout() = runTest {
        assertAckedOperation(
            call = { it.deleteFile("logs/app.txt") },
            requestMatches = { it.delete_file_request == "logs/app.txt" },
            expected = AdminResult.Timeout,
        ) { _, _ ->
            advanceTimeBy(70.seconds)
        }
    }

    @Test
    fun factoryResetPreserveBleBondsUsesConfigReset() = runTest {
        assertAckedOperation(
            call = { it.factoryReset(preserveBleBonds = true) },
            requestMatches = { it.factory_reset_config == 1 },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun factoryResetWithoutPreserveBleBondsUsesDeviceReset() = runTest {
        assertAckedOperation(
            call = { it.factoryReset(preserveBleBonds = false) },
            requestMatches = { it.factory_reset_device == 1 },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun nodeDbResetSendsFlag() = runTest {
        assertAckedOperation(
            call = { it.nodeDbReset() },
            requestMatches = { it.nodedb_reset == true },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun nodeDbResetCanWipeFavorites() = runTest {
        assertAckedOperation(
            call = { it.nodeDbReset(preserveFavorites = false) },
            requestMatches = { it.nodedb_reset == false },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun setOwnerTimeoutReturnsTimeout() = runTest {
        val user = User.Builder().also { wb ->
            wb.id = "!00000001"
            wb.long_name = "Owner"
            wb.short_name = "OW"
        }.build()
        assertAckedOperation(
            call = { it.setOwner(user) },
            requestMatches = { it.set_owner == user },
            expected = AdminResult.Timeout,
        ) { _, _ ->
            advanceTimeBy(70.seconds)
        }
    }

    @Test
    fun setOwnerRoutingErrorMapsToRateLimited() = runTest {
        val user = User.Builder().also { wb ->
            wb.id = "!00000001"
            wb.long_name = "Owner"
            wb.short_name = "OW"
        }.build()
        assertAckedOperation(
            call = { it.setOwner(user) },
            requestMatches = { it.set_owner == user },
            expected = AdminResult.RateLimited,
        ) { transport, packet ->
            transport.injectFrame(buildRoutingErrorFrame(packet.id, Routing.Error.RATE_LIMIT_EXCEEDED))
        }
    }

    @Test
    fun setTimeOnlyManagedDeviceIsUnauthorized() = runTest {
        val (transport, client) = connectedClient(
            frames = handshakeFrames(
                org.meshtastic.proto.FromRadio.Builder().also { wb ->
                    wb.metadata = DeviceMetadata.Builder().also { wb ->
                        wb.firmware_version = "managed"
                    }.build()
                }.build(),
                org.meshtastic.proto.FromRadio.Builder().also { wb ->
                    wb.config =
                        Config.Builder().also { wb ->
                            wb.security =
                                Config.SecurityConfig.Builder().also { wb ->
                                    wb.is_managed = true
                                }.build()
                        }.build()
                }.build(),
            ),
        )
        client.connect()
        runCurrent()
        try {
            assertNotNull(client.configBundle.value)
            val outboundBefore = transport.outboundPackets().size
            assertEquals(AdminResult.Unauthorized, client.admin.setTimeOnly(1_700_000_123))
            assertEquals(outboundBefore, transport.outboundPackets().size)
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun setTimeUsesExplicitInstant() = runTest {
        val instant = Instant.fromEpochSeconds(1_700_000_456L)
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val result = client.admin.setTime(instant)
            runCurrent()

            val packet =
                latestAdminPacket(transport, outboundBefore) { it.set_time_only == instant.epochSeconds.toInt() }
            assertIs<AdminResult.Success<Unit>>(result)
            assertFalse(packet.want_ack)
            assertEquals(false, packet.decoded?.want_response)
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun setHamModeSuccess() = runTest {
        val params = HamParameters.Builder().also { wb ->
            wb.call_sign = "KD2ABC"
            wb.tx_power = 20
            wb.frequency = 146.5f
            wb.short_name = "KD"
        }.build()
        assertAckedOperation(
            call = { it.setHamMode(params) },
            requestMatches = { it.set_ham_mode == params },
        ) { transport, packet ->
            transport.injectRoutingAck(packet.id)
        }
    }

    @Test
    fun setHamModeTimeoutReturnsTimeout() = runTest {
        val params = HamParameters.Builder().also { wb -> wb.call_sign = "KD2ABC" }.build()
        assertAckedOperation(
            call = { it.setHamMode(params) },
            requestMatches = { it.set_ham_mode == params },
            expected = AdminResult.Timeout,
        ) { _, _ ->
            advanceTimeBy(70.seconds)
        }
    }

    @Test
    fun forNodeTargetsRemoteDestination() = runTest {
        val remote = NodeId(0x12345678)
        val expected = DeviceMetadata.Builder().also { wb -> wb.firmware_version = "remote" }.build()
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async { client.admin.forNode(remote).getDeviceMetadata() }
            runCurrent()

            val packet = latestAdminPacket(transport, outboundBefore) { it.get_device_metadata_request == true }
            assertEquals(remote.raw, packet.to)
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_device_metadata_response = expected
                }.build(),
                fromNode = remote.raw,
            )
            runCurrent()

            assertEquals(AdminResult.Success(expected), deferred.await())
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun aRemoteAdminReplyWithoutPkiOrTheAdminChannelIsIgnored() = runTest {
        val remote = NodeId(0x12345678)
        val genuine = DeviceMetadata.Builder().also { wb -> wb.firmware_version = "genuine" }.build()
        val forged = DeviceMetadata.Builder().also { wb -> wb.firmware_version = "forged" }.build()
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async { client.admin.forNode(remote).getDeviceMetadata() }
            runCurrent()
            val packet = latestAdminPacket(transport, outboundBefore) { it.get_device_metadata_request == true }

            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb -> wb.get_device_metadata_response = forged }.build(),
                fromNode = remote.raw,
                pkiEncrypted = false,
            )
            runCurrent()
            assertFalse(deferred.isCompleted)

            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb -> wb.get_device_metadata_response = genuine }.build(),
                fromNode = remote.raw,
            )
            runCurrent()
            assertEquals(AdminResult.Success(genuine), deferred.await())
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun withRpcTimeoutLetsARemoteReadOutliveTheClientTimeout() = runTest {
        val remote = NodeId(0x12345678)
        val expected = DeviceMetadata.Builder().also { wb -> wb.firmware_version = "late" }.build()
        val (transport, client) = connectedClient(rpcTimeout = 5.seconds)
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async { client.admin.forNode(remote).withRpcTimeout(60.seconds).getDeviceMetadata() }
            runCurrent()
            val packet = latestAdminPacket(transport, outboundBefore) { it.get_device_metadata_request == true }

            advanceTimeBy(30.seconds)
            transport.injectAdminResponse(
                packet.id,
                AdminMessage.Builder().also { wb -> wb.get_device_metadata_response = expected }.build(),
                fromNode = remote.raw,
            )
            runCurrent()

            assertEquals(AdminResult.Success(expected), deferred.await())
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun forNodeLoraBuilderReadsAndWritesTheRemoteNode() = runTest {
        val remote = NodeId(0x12345678)
        val current = Config.LoRaConfig.Builder().also { wb ->
            wb.region = Config.LoRaConfig.RegionCode.EU_868
            wb.tx_enabled = true
            wb.hop_limit = 3
        }.build()
        assertReadModifyWrite(
            type = AdminMessage.ConfigType.LORA_CONFIG,
            current = Config.Builder().also { wb -> wb.lora = current }.build(),
            call = { it.setLoraConfig { newBuilder().also { wb -> wb.hop_limit = 5 }.build() } },
            expected = Config.Builder().also { wb ->
                wb.lora = current.newBuilder().also { wb -> wb.hop_limit = 5 }.build()
            }.build(),
            dest = remote,
        )
    }

    @Test
    fun moduleConfigBuilderReadsBeforeWriting() = runTest {
        val current = ModuleConfig.MQTTConfig.Builder().also { wb ->
            wb.address = "mqtt.example.org"
            wb.username = "mesh"
        }.build()
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred =
                async { client.admin.setMqttConfig { newBuilder().also { wb -> wb.enabled = true }.build() } }
            runCurrent()

            val read = latestAdminPacket(transport, outboundBefore) {
                it.get_module_config_request == AdminMessage.ModuleConfigType.MQTT_CONFIG
            }
            transport.injectAdminResponse(
                read.id,
                AdminMessage.Builder().also { wb ->
                    wb.get_module_config_response = ModuleConfig.Builder().also { wb -> wb.mqtt = current }.build()
                }.build(),
            )
            runCurrent()

            val write = latestAdminPacket(transport, outboundBefore) { it.set_module_config != null }
            assertEquals(
                current.newBuilder().also { wb -> wb.enabled = true }.build(),
                adminOf(write)!!.set_module_config?.mqtt,
            )
            transport.injectRoutingAck(write.id)
            runCurrent()
            assertEquals(AdminResult.Success(Unit), deferred.await())
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun configBuilderSendsNoSetConfigWhenTheReadTimesOut() = runTest {
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async { client.admin.setLoraConfig { newBuilder().also { wb -> wb.hop_limit = 5 }.build() } }
            runCurrent()
            latestAdminPacket(transport, outboundBefore) {
                it.get_config_request == AdminMessage.ConfigType.LORA_CONFIG
            }

            advanceTimeBy(70.seconds)
            runCurrent()

            assertEquals(AdminResult.Timeout, deferred.await())
            assertTrue(transport.outboundPackets().drop(outboundBefore).none { adminOf(it)?.set_config != null })
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun editSettingsSuccessfulWritesUpdateConfigBundle() = runTest {
        val updatedConfig = Config.Builder().also { wb ->
            wb.device = Config.DeviceConfig.Builder().also { wb ->
                wb.role = Config.DeviceConfig.Role.ROUTER
            }.build()
        }.build()
        val updatedModule = ModuleConfig.Builder().also { wb ->
            wb.mqtt = ModuleConfig.MQTTConfig.Builder().also { wb ->
                wb.enabled = true
            }.build()
        }.build()
        val (transport, client) = connectedClient(
            frames = handshakeFrames(
                org.meshtastic.proto.FromRadio.Builder().also { wb ->
                    wb.metadata = DeviceMetadata.Builder().also { wb ->
                        wb.firmware_version = "2.5.0"
                    }.build()
                }.build(),
                org.meshtastic.proto.FromRadio.Builder().also { wb ->
                    wb.config = Config.Builder().also { wb ->
                        wb.device = Config.DeviceConfig.Builder().also { wb ->
                            wb.role = Config.DeviceConfig.Role.CLIENT
                        }.build()
                    }.build()
                }.build(),
                org.meshtastic.proto.FromRadio.Builder().also { wb ->
                    wb.moduleConfig = ModuleConfig.Builder().also { wb ->
                        wb.mqtt = ModuleConfig.MQTTConfig.Builder().also { wb ->
                            wb.enabled = false
                        }.build()
                    }.build()
                }.build(),
            ),
        )
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async {
                client.admin.editSettings {
                    setConfig(updatedConfig)
                    setModuleConfig(updatedModule)
                }
            }
            runCurrent()

            val begin = latestAdminPacket(transport, outboundBefore) { it.begin_edit_settings == true }
            transport.injectRoutingAck(begin.id)
            runCurrent()

            val commit = latestAdminPacket(transport, outboundBefore) { it.commit_edit_settings == true }
            transport.injectRoutingAck(commit.id)
            runCurrent()

            assertIs<AdminResult.Success<Unit>>(deferred.await())
            val bundle = client.configBundle.value
            assertNotNull(bundle)
            assertTrue(bundle.configs.any { it.device?.role == Config.DeviceConfig.Role.ROUTER })
            assertTrue(bundle.moduleConfigs.any { it.mqtt?.enabled == true })
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun batchSuccessfulWritesUpdateConfigBundle() = runTest {
        val updatedConfig = Config.Builder().also { wb ->
            wb.device = Config.DeviceConfig.Builder().also { wb ->
                wb.role = Config.DeviceConfig.Role.ROUTER
            }.build()
        }.build()
        val updatedModule = ModuleConfig.Builder().also { wb ->
            wb.mqtt = ModuleConfig.MQTTConfig.Builder().also { wb ->
                wb.enabled = true
            }.build()
        }.build()
        val (transport, client) = connectedClient(
            frames = handshakeFrames(
                org.meshtastic.proto.FromRadio.Builder().also { wb ->
                    wb.metadata = DeviceMetadata.Builder().also { wb ->
                        wb.firmware_version = "2.5.0"
                    }.build()
                }.build(),
                org.meshtastic.proto.FromRadio.Builder().also { wb ->
                    wb.config = Config.Builder().also { wb ->
                        wb.device = Config.DeviceConfig.Builder().also { wb ->
                            wb.role = Config.DeviceConfig.Role.CLIENT
                        }.build()
                    }.build()
                }.build(),
                org.meshtastic.proto.FromRadio.Builder().also { wb ->
                    wb.moduleConfig = ModuleConfig.Builder().also { wb ->
                        wb.mqtt = ModuleConfig.MQTTConfig.Builder().also { wb ->
                            wb.enabled = false
                        }.build()
                    }.build()
                }.build(),
            ),
        )
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async {
                client.admin.batch {
                    setConfig(updatedConfig)
                    setModuleConfig(updatedModule)
                    "done"
                }
            }
            runCurrent()

            val begin = latestAdminPacket(transport, outboundBefore) { it.begin_edit_settings == true }
            transport.injectRoutingAck(begin.id)
            runCurrent()

            val commit = latestAdminPacket(transport, outboundBefore) { it.commit_edit_settings == true }
            transport.injectRoutingAck(commit.id)
            runCurrent()

            assertEquals("done", deferred.await())
            val bundle = client.configBundle.value
            assertNotNull(bundle)
            assertTrue(bundle.configs.any { it.device?.role == Config.DeviceConfig.Role.ROUTER })
            assertTrue(bundle.moduleConfigs.any { it.mqtt?.enabled == true })
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun batchBlockExceptionStillCommitsAndPreservesFailure() = runTest {
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async {
                runCatching {
                    client.admin.batch {
                        error("boom")
                    }
                }
            }
            runCurrent()

            val begin = latestAdminPacket(transport, outboundBefore) { it.begin_edit_settings == true }
            transport.injectRoutingAck(begin.id)
            runCurrent()

            val result = deferred.await()
            assertEquals("boom", result.exceptionOrNull()?.message)
            assertTrue(
                transport.outboundPackets().drop(outboundBefore).any {
                    adminOf(it)?.commit_edit_settings == true
                },
            )
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun batchBeginNoRouteThrowsRoutingFailed() = runTest {
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async { runCatching { client.admin.batch { Unit } } }
            runCurrent()

            val begin = latestAdminPacket(transport, outboundBefore) { it.begin_edit_settings == true }
            transport.injectFrame(buildRoutingErrorFrame(begin.id, Routing.Error.NO_ROUTE))
            runCurrent()

            assertEquals(
                Routing.Error.NO_ROUTE,
                assertIs<AdminResultException.RoutingFailed>(deferred.await().exceptionOrNull()).error,
            )
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun batchCommitFailureThrowsUnauthorized() = runTest {
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async { runCatching { client.admin.batch { Unit } } }
            runCurrent()

            val begin = latestAdminPacket(transport, outboundBefore) { it.begin_edit_settings == true }
            transport.injectRoutingAck(begin.id)
            runCurrent()

            val commit = latestAdminPacket(transport, outboundBefore) { it.commit_edit_settings == true }
            transport.injectFrame(buildRoutingErrorFrame(commit.id, Routing.Error.NOT_AUTHORIZED))
            runCurrent()

            assertIs<AdminResultException.Unauthorized>(deferred.await().exceptionOrNull())
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun batchSetterDisconnectThrowsNodeUnreachable() = runTest {
        val gate = CompletableDeferred<Unit>()
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async {
                runCatching {
                    client.admin.batch {
                        gate.await()
                        setFavorite(NodeId(0x10101010), favorite = true)
                    }
                }
            }
            runCurrent()

            val begin = latestAdminPacket(transport, outboundBefore) { it.begin_edit_settings == true }
            transport.injectRoutingAck(begin.id)
            runCurrent()

            client.disconnect()
            runCurrent()
            gate.complete(Unit)
            runCurrent()

            val result = deferred.await()
            assertIs<AdminResultException.NodeUnreachable>(result.exceptionOrNull())
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun editSettingsBeginNoRouteReturnsFailed() = runTest {
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async { client.admin.editSettings { Unit } }
            runCurrent()

            val begin = latestAdminPacket(transport, outboundBefore) { it.begin_edit_settings == true }
            transport.injectFrame(buildRoutingErrorFrame(begin.id, Routing.Error.NO_ROUTE))
            runCurrent()

            assertEquals(AdminResult.Failed(Routing.Error.NO_ROUTE), deferred.await())
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun editSettingsCommitFailureReturnsUnauthorized() = runTest {
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async { client.admin.editSettings { Unit } }
            runCurrent()

            val begin = latestAdminPacket(transport, outboundBefore) { it.begin_edit_settings == true }
            transport.injectRoutingAck(begin.id)
            runCurrent()

            val commit = latestAdminPacket(transport, outboundBefore) { it.commit_edit_settings == true }
            transport.injectFrame(buildRoutingErrorFrame(commit.id, Routing.Error.NOT_AUTHORIZED))
            runCurrent()

            assertEquals(AdminResult.Unauthorized, deferred.await())
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun editSettingsLocalCommitThatDropsTheLinkIsApplied() = runTest {
        assertEquals(AdminResult.Success("edited"), localCommitThenLinkDrop(bluetoothLink = true))
    }

    @Test
    fun editSettingsLocalCommitThatDropsANonBluetoothLinkIsUnreachable() = runTest {
        assertEquals(AdminResult.NodeUnreachable, localCommitThenLinkDrop(bluetoothLink = false))
    }

    private suspend fun TestScope.localCommitThenLinkDrop(bluetoothLink: Boolean): AdminResult<String> {
        val (transport, client) = connectedClient(bluetoothLink = bluetoothLink)
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async { client.admin.editSettings { "edited" } }
            runCurrent()
            val begin = latestAdminPacket(transport, outboundBefore) { it.begin_edit_settings == true }
            transport.injectRoutingAck(begin.id)
            runCurrent()

            latestAdminPacket(transport, outboundBefore) { it.commit_edit_settings == true }
            transport.simulateError(IllegalStateException("BLE dropped by commit"), recoverable = true)
            runCurrent()
            return deferred.await()
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun aRestartClassWriteThatDropsABluetoothLinkIsAppliedButOtherWritesAreNot() = runTest {
        val rebootingConfig = Config.Builder().also { wb ->
            wb.bluetooth = Config.BluetoothConfig.Builder().also { it.enabled = true }.build()
        }.build()
        assertEquals(
            AdminResult.Success(Unit),
            localWriteThenLinkDrop({ setConfig(rebootingConfig) }) { it.set_config != null },
        )
        assertEquals(
            AdminResult.NodeUnreachable,
            localWriteThenLinkDrop({ setFavorite(NodeId(0x20202020), favorite = true) }) {
                it.set_favorite_node != 0
            },
        )
    }

    private suspend fun TestScope.localWriteThenLinkDrop(
        write: suspend AdminApi.() -> AdminResult<Unit>,
        matches: (AdminMessage) -> Boolean,
    ): AdminResult<Unit> {
        val (transport, client) = connectedClient(bluetoothLink = true)
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async { client.admin.write() }
            runCurrent()
            latestAdminPacket(transport, outboundBefore, matches)
            transport.simulateError(IllegalStateException("BLE dropped"), recoverable = true)
            runCurrent()
            return deferred.await()
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun editSettingsCommitStillQueuedWhenTheLinkDropsIsUnreachable() = runTest {
        val (transport, client) = connectedClient(autoQueueStatus = false)
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async { client.admin.editSettings { setFavorite(NodeId(0x20202020), favorite = true) } }
            runCurrent()
            val begin = latestAdminPacket(transport, outboundBefore) { it.begin_edit_settings == true }
            transport.injectRoutingAck(begin.id)
            runCurrent()

            // The device never reports queue evidence for the edit, so the commit waits behind it unwritten.
            val admin = transport.outboundPackets().drop(outboundBefore).mapNotNull(::adminOf)
            assertTrue(admin.none { it.commit_edit_settings == true })
            transport.simulateError(IllegalStateException("link lost"), recoverable = true)
            runCurrent()

            assertEquals(AdminResult.NodeUnreachable, deferred.await())
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun editSettingsRemoteCommitThatLosesTheLinkIsUnreachable() = runTest {
        val remote = NodeId(0x20202020)
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async { client.admin.forNode(remote).editSettings { Unit } }
            runCurrent()
            val begin = latestAdminPacket(transport, outboundBefore) { it.begin_edit_settings == true }
            transport.injectRoutingAck(begin.id, fromNode = remote.raw)
            runCurrent()

            latestAdminPacket(transport, outboundBefore) { it.commit_edit_settings == true }
            transport.simulateError(IllegalStateException("link lost"), recoverable = true)
            runCurrent()

            assertEquals(AdminResult.NodeUnreachable, deferred.await())
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun editSettingsBlockFailureStillCommitsAndPreservesFailure() = runTest {
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val gate = CompletableDeferred<Unit>()
            val deferred = async {
                runCatching {
                    client.admin.editSettings {
                        gate.await()
                        error("block failed")
                    }
                }
            }
            runCurrent()
            val begin = latestAdminPacket(transport, outboundBefore) { it.begin_edit_settings == true }
            transport.injectRoutingAck(begin.id)
            runCurrent()
            gate.complete(Unit)
            runCurrent()

            val commit = latestAdminPacket(transport, outboundBefore) { it.commit_edit_settings == true }
            transport.injectRoutingAck(commit.id)
            runCurrent()

            assertEquals("block failed", deferred.await().exceptionOrNull()?.message)
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun editSettingsCancellationStillCommitsAndRethrowsCancellation() = runTest {
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val gate = CompletableDeferred<Unit>()
            val deferred = async {
                client.admin.editSettings {
                    gate.await()
                }
            }
            runCurrent()
            val begin = latestAdminPacket(transport, outboundBefore) { it.begin_edit_settings == true }
            transport.injectRoutingAck(begin.id)
            runCurrent()

            val cancellation = CancellationException("cancel edit")
            deferred.cancel(cancellation)
            runCurrent()
            val commit = latestAdminPacket(transport, outboundBefore) { it.commit_edit_settings == true }
            transport.injectRoutingAck(commit.id)
            runCurrent()

            assertTrue(runCatching { deferred.await() }.exceptionOrNull() is CancellationException)
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    @Test
    fun editSettingsSetterDisconnectReturnsNodeUnreachable() = runTest {
        val gate = CompletableDeferred<Unit>()
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async {
                client.admin.editSettings {
                    gate.await()
                    setFavorite(NodeId(0x20202020), favorite = true)
                }
            }
            runCurrent()

            val begin = latestAdminPacket(transport, outboundBefore) { it.begin_edit_settings == true }
            transport.injectRoutingAck(begin.id)
            runCurrent()

            client.disconnect()
            runCurrent()
            gate.complete(Unit)
            runCurrent()

            assertEquals(AdminResult.NodeUnreachable, deferred.await())
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    private fun TestScope.connectedClient(
        nodeNum: Int = 1,
        storageProvider: StorageProvider = InMemoryStorageProvider(),
        rpcTimeout: Duration = 60.seconds,
        sendAckTimeout: Duration = 60.seconds,
        frames: List<Frame> = emptyList(),
        autoQueueStatus: Boolean = true,
        bluetoothLink: Boolean = false,
    ): Pair<FakeRadioTransport, RadioClient> {
        val transport = FakeRadioTransport(
            identity = TransportIdentity("fake:admin-comprehensive:$nodeNum:${hashCode()}"),
            frames = frames,
            autoHandshake = true,
            autoQueueStatus = autoQueueStatus,
            nodeNum = nodeNum,
            linkDropsOnRestartCommands = bluetoothLink,
        )
        val client = RadioClient.Builder()
            .autoReconnect(AutoReconnectConfig.Disabled)
            .transport(transport)
            .storage(storageProvider)
            .autoSyncTimeOnConnect(false)
            .coroutineContext(backgroundScope.coroutineContext)
            .rpcTimeout(rpcTimeout)
            .sendAckTimeout(sendAckTimeout)
            .build()
        return transport to client
    }

    private fun handshakeFrames(vararg fromRadio: org.meshtastic.proto.FromRadio): List<Frame> =
        fromRadio.map(::fromRadioFrame)

    private fun fromRadioFrame(fromRadio: org.meshtastic.proto.FromRadio): Frame = fromRadio.toFrame()

    private suspend fun TestScope.assertAckedOperation(
        storageProvider: StorageProvider = InMemoryStorageProvider(),
        call: suspend (AdminApi) -> AdminResult<Unit>,
        requestMatches: (AdminMessage) -> Boolean,
        expected: AdminResult<Unit> = AdminResult.Success(Unit),
        assertPacket: (MeshPacket, AdminMessage) -> Unit = { _, _ -> },
        respond: suspend TestScope.(FakeRadioTransport, MeshPacket) -> Unit,
    ) {
        val (transport, client) = connectedClient(storageProvider = storageProvider)
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async { call(client.admin) }
            runCurrent()

            val packet = latestAdminPacket(transport, outboundBefore, requestMatches)
            val admin = adminOf(packet)!!
            assertTrue(packet.want_ack)
            assertEquals(false, packet.decoded?.want_response)
            assertPacket(packet, admin)

            respond(transport, packet)
            runCurrent()

            assertEquals(expected, deferred.await())
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    /** Drives a config builder: answers its get_config with [current], then checks and acks its set_config. */
    private suspend fun TestScope.assertReadModifyWrite(
        type: AdminMessage.ConfigType,
        current: Config,
        call: suspend (AdminApi) -> AdminResult<Unit>,
        expected: Config,
        dest: NodeId? = null,
    ) {
        val (transport, client) = connectedClient()
        client.connect()
        runCurrent()
        try {
            val responder = dest?.raw ?: 1
            val outboundBefore = transport.outboundPackets().size
            val deferred = async { call(dest?.let(client.admin::forNode) ?: client.admin) }
            runCurrent()

            val read = latestAdminPacket(transport, outboundBefore) { it.get_config_request == type }
            if (dest != null) assertEquals(dest.raw, read.to)
            assertTrue(transport.outboundPackets().drop(outboundBefore).none { adminOf(it)?.set_config != null })
            transport.injectAdminResponse(
                read.id,
                AdminMessage.Builder().also { wb -> wb.get_config_response = current }.build(),
                fromNode = responder,
            )
            runCurrent()

            val write = latestAdminPacket(transport, outboundBefore) { it.set_config != null }
            if (dest != null) assertEquals(dest.raw, write.to)
            assertTrue(write.want_ack)
            assertEquals(expected, adminOf(write)!!.set_config)
            transport.injectRoutingAck(write.id, fromNode = responder)
            runCurrent()

            assertEquals(AdminResult.Success(Unit), deferred.await())
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    private suspend fun <T> TestScope.assertRpcOperation(
        storageProvider: StorageProvider = InMemoryStorageProvider(),
        call: suspend (AdminApi) -> AdminResult<T>,
        requestMatches: (AdminMessage) -> Boolean,
        expected: AdminResult<T>,
        assertPacket: (MeshPacket, AdminMessage) -> Unit = { _, _ -> },
        respond: suspend TestScope.(FakeRadioTransport, MeshPacket) -> Unit,
    ) {
        val (transport, client) = connectedClient(storageProvider = storageProvider)
        client.connect()
        runCurrent()
        try {
            val outboundBefore = transport.outboundPackets().size
            val deferred = async { call(client.admin) }
            runCurrent()

            val packet = latestAdminPacket(transport, outboundBefore, requestMatches)
            val admin = adminOf(packet)!!
            assertFalse(packet.want_ack)
            assertEquals(true, packet.decoded?.want_response)
            assertPacket(packet, admin)

            respond(transport, packet)
            runCurrent()

            assertEquals(expected, deferred.await())
        } finally {
            val _ = runCatching { client.disconnect() }
        }
    }

    private fun latestAdminPacket(
        transport: FakeRadioTransport,
        outboundBefore: Int,
        predicate: (AdminMessage) -> Boolean,
    ): MeshPacket = transport.outboundPackets().drop(outboundBefore)
        .last { packet -> adminOf(packet)?.let(predicate) == true }

    private fun adminOf(packet: MeshPacket): AdminMessage? {
        val decoded = packet.decoded ?: return null
        if (decoded.portnum != PortNum.ADMIN_APP) return null
        return runCatching { AdminMessage.ADAPTER.decode(decoded.payload) }.getOrNull()
    }

    private fun buildRoutingErrorFrame(requestId: Int, error: Routing.Error): Frame {
        val payload = okio.ByteString.of(
            *Routing.ADAPTER.encode(
                Routing.Builder().also { wb ->
                    wb.error_reason = error
                }.build(),
            ),
        )
        val packet = MeshPacket.Builder().also { wb ->
            wb.from = 1
            wb.to = 0
            wb.decoded = org.meshtastic.proto.Data.Builder().also { wb ->
                wb.portnum = PortNum.ROUTING_APP
                wb.payload = payload
                wb.request_id = requestId
            }.build()
        }.build()
        val fromRadio = org.meshtastic.proto.FromRadio.Builder().also { wb ->
            wb.packet = packet
        }.build()
        val proto = org.meshtastic.proto.FromRadio.ADAPTER.encode(fromRadio)
        val bytes = ByteArray(4 + proto.size).apply {
            this[0] = 0x94.toByte()
            this[1] = 0xC3.toByte()
            this[2] = (proto.size shr 8).toByte()
            this[3] = (proto.size and 0xFF).toByte()
            proto.copyInto(this, destinationOffset = 4)
        }
        return Frame(bytes.toByteString())
    }
}
