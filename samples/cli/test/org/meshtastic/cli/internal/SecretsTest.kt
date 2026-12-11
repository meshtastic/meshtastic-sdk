/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.internal

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okio.ByteString.Companion.encodeUtf8
import org.meshtastic.cli.mcp.ProtoPaths
import org.meshtastic.proto.BluetoothConnectionStatus
import org.meshtastic.proto.ChannelSettings
import org.meshtastic.proto.Config
import org.meshtastic.proto.Data
import org.meshtastic.proto.DeviceConnectionStatus
import org.meshtastic.proto.DeviceProfile
import org.meshtastic.proto.DeviceUIConfig
import org.meshtastic.proto.LocalConfig
import org.meshtastic.proto.LocalModuleConfig
import org.meshtastic.proto.LockdownAuth
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.ModuleConfig
import org.meshtastic.proto.NodeRemoteHardwarePin
import org.meshtastic.proto.PortNum
import org.meshtastic.proto.RemoteHardwarePin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SecretsTest {
    // Every value set here is one the protos mark sensitive at v2.8.3, beside a neighbor that is not.
    private val profile = DeviceProfile.Builder()
        .long_name("bench")
        .channel_url("https://meshtastic.org/e/#secret")
        .config(
            LocalConfig.Builder()
                .network(Config.NetworkConfig.Builder().wifi_ssid("lab").wifi_psk("hunter2").build())
                .bluetooth(Config.BluetoothConfig.Builder().fixed_pin(123456).build())
                .security(Config.SecurityConfig.Builder().private_key("k".repeat(32).encodeUtf8()).build())
                .build(),
        )
        .module_config(
            LocalModuleConfig.Builder()
                .mqtt(ModuleConfig.MQTTConfig.Builder().username("u").password("p").build())
                .build(),
        )
        .build()

    @Test
    fun `every field the protos mark sensitive is left out`() {
        val keys = listOf(
            ProtoPaths.toJson(profile),
            ProtoPaths.toJson(ChannelSettings.Builder().name("ops").psk("x".encodeUtf8()).build()),
            ProtoPaths.toJson(DeviceUIConfig.Builder().pin_code(4321).build()),
            ProtoPaths.toJson(LockdownAuth.Builder().passphrase("pass".encodeUtf8()).build()),
            ProtoPaths.toJson(
                DeviceConnectionStatus.Builder().bluetooth(
                    BluetoothConnectionStatus.Builder().pin(123456).build(),
                ).build(),
            ),
        ).flatMap { keys(it) }.toSet()
        val secrets =
            setOf("channel_url", "wifi_psk", "fixed_pin", "private_key", "password", "psk", "pin_code", "passphrase")
        assertEquals(emptySet(), keys intersect secrets)
        assertTrue("pin" !in keys, "the Bluetooth pairing pin is a secret")
        assertTrue(
            setOf("long_name", "wifi_ssid", "username", "name") - keys == emptySet<String>(),
            "neighbors stay: $keys",
        )
    }

    @Test
    fun `a GPIO pin is not a secret`() {
        val json = ProtoPaths.toJson(
            NodeRemoteHardwarePin.Builder().node_num(1).pin(RemoteHardwarePin.Builder().gpio_pin(4).build()).build(),
        )
        assertTrue("pin" in json, "$json")
    }

    @Test
    fun `include_private_key keeps the private key and nothing else`() {
        val keys = keys(ProtoPaths.toJson(profile, Reveal.PRIVATE_KEY))
        assertTrue("private_key" in keys)
        assertTrue("wifi_psk" !in keys && "password" !in keys && "channel_url" !in keys, "$keys")
    }

    @Test
    fun `admin and beacon payloads are left out and a text payload is not`() {
        fun decoded(port: PortNum) =
            Json.parseToJsonElement(ProtoJson.toJson(packet(port))).jsonObject.getValue("decoded").jsonObject
        assertTrue("payload" !in decoded(PortNum.ADMIN_APP))
        assertTrue("payload" !in decoded(PortNum.MESH_BEACON_APP))
        assertTrue("payload" in decoded(PortNum.TEXT_MESSAGE_APP))
    }

    @Test
    fun `a terminal line shows a text port's text and only the size of a binary payload`() {
        assertEquals("body", packetText(packet(PortNum.TEXT_MESSAGE_APP)))
        assertEquals("body", packetText(packet(PortNum.ALERT_APP)))
        assertEquals("<4 bytes>", packetText(packet(PortNum.ADMIN_APP)))
    }

    private fun packet(port: PortNum) =
        MeshPacket.Builder().decoded(Data.Builder().portnum(port).payload("body".encodeUtf8()).build()).build()

    @Test
    fun `a camelCase envelope drops its secrets too`() {
        val keys = keys(Json.parseToJsonElement(ProtoJson.toJson(profile)))
        assertTrue(keys.none { it in setOf("channelUrl", "wifiPsk", "fixedPin", "privateKey", "password") }, "$keys")
    }

    private fun keys(element: JsonElement): List<String> = when (element) {
        is JsonObject -> element.keys.toList() + element.values.flatMap { keys(it) }
        is JsonArray -> element.flatMap { keys(it) }
        else -> emptyList()
    }
}
