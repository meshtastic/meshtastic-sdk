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
import kotlinx.serialization.json.JsonPrimitive

/** Which secrets an output keeps. Everything else the protos mark sensitive is left out. */
internal enum class Reveal { NONE, PRIVATE_KEY, ALL }

/**
 * Drops the proto fields marked `(meshtastic.field_metadata).sensitive` from JSON output. The generated classes
 * carry no trace of that option, so the list is the protos' at v2.8.3, the version the SDK pins.
 *
 * A secret is left out rather than masked, so a read written back through a config edit keeps the radio's value.
 */
internal object Secrets {
    private val PRIVATE_KEY = setOf("private_key", "privateKey")

    private val NAMES = PRIVATE_KEY + setOf(
        "psk", // ChannelSettings
        "channel_url", "channelUrl", // DeviceProfile
        "wifi_psk", "wifiPsk", // Config.NetworkConfig
        "fixed_pin", "fixedPin", // Config.BluetoothConfig
        "password", // ModuleConfig.MQTTConfig
        "pin_code", "pinCode", // DeviceUIConfig
        "passphrase", // LockdownAuth
    )

    // `pin` also names GPIO fields; it is secret only as BluetoothConnectionStatus.pin.
    private const val PIN = "pin"
    private const val BLUETOOTH = "bluetooth"

    // These payloads are serialized protos that can carry any of the above: admin messages, and beacon channel offers.
    private val OPAQUE_PORTS = setOf("ADMIN_APP", "MESH_BEACON_APP")

    fun redact(element: JsonElement, reveal: Reveal = Reveal.NONE): JsonElement {
        if (reveal == Reveal.ALL) return element
        return walk(element, parent = null, keepPrivateKey = reveal == Reveal.PRIVATE_KEY)
    }

    fun redact(json: String, reveal: Reveal = Reveal.NONE): String =
        if (reveal == Reveal.ALL) json else redact(Json.parseToJsonElement(json), reveal).toString()

    private fun walk(element: JsonElement, parent: String?, keepPrivateKey: Boolean): JsonElement = when (element) {
        is JsonArray -> JsonArray(element.map { walk(it, parent, keepPrivateKey) })

        is JsonObject -> {
            val opaque = (element["portnum"] as? JsonPrimitive)?.takeIf { it.isString }?.content in OPAQUE_PORTS
            JsonObject(
                element.filterKeys { key -> !secret(key, parent, keepPrivateKey) && !(opaque && key == "payload") }
                    .mapValues { (key, value) -> walk(value, key, keepPrivateKey) },
            )
        }

        else -> element
    }

    private fun secret(key: String, parent: String?, keepPrivateKey: Boolean): Boolean = when {
        keepPrivateKey && key in PRIVATE_KEY -> false
        key in NAMES -> true
        else -> key == PIN && parent == BLUETOOTH
    }
}
