/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import com.squareup.wire.Message
import okio.ByteString
import okio.ByteString.Companion.EMPTY
import org.meshtastic.proto.AdminMessage
import org.meshtastic.proto.Channel
import org.meshtastic.proto.ClientNotification
import org.meshtastic.proto.Config
import org.meshtastic.proto.DeviceConnectionStatus
import org.meshtastic.proto.DeviceUIConfig
import org.meshtastic.proto.MeshBeacon
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.ModuleConfig
import org.meshtastic.proto.PortNum

// Credential-bearing copies of radio messages; the message itself is never modified.

/**
 * A copy of this packet that is safe to log or persist: an `ADMIN_APP` or `MESH_BEACON_APP` payload is decoded, has its
 * credentials cleared and is re-encoded; one that cannot be decoded is returned with an empty payload rather than its
 * raw bytes. Other packets are returned as they are, so text and positions are NOT removed. The credentials cleared are
 * the fields the protos mark `sensitive` (channel PSK, lockdown passphrase, device UI PIN, Wi-Fi PSK, Bluetooth PIN,
 * private key, MQTT password) plus the admin session passkey, admin public keys, the MQTT username and key-verification
 * security numbers and codes, including the notification text that carries them. Every message a redactor rebuilds also
 * loses its unknown fields, which can hold a credential that newer firmware added.
 *
 * Never send a redacted copy back to the device: writing it would wipe PSKs and admin keys.
 *
 * @since 0.4.0
 */
public fun MeshPacket.redacted(): MeshPacket {
    val data = decoded ?: return this
    val payload = when (data.portnum) {
        PortNum.ADMIN_APP -> runCatching { AdminMessage.ADAPTER.decode(data.payload) }
            .map { AdminMessage.ADAPTER.encodeByteString(it.redacted()) }
            .getOrDefault(EMPTY)

        PortNum.MESH_BEACON_APP -> runCatching { MeshBeacon.ADAPTER.decode(data.payload) }
            .map { MeshBeacon.ADAPTER.encodeByteString(it.redacted()) }
            .getOrDefault(EMPTY)

        else -> return this
    }
    return rebuild { b -> b.decoded = data.rebuild { it.payload = payload } }
}

// Unknown fields survive newBuilder() and the adapter re-encodes them, so every rebuilt message drops them.
private inline fun <M : Message<M, B>, B : Message.Builder<M, B>> M.rebuild(edit: (B) -> Unit): M =
    newBuilder().also { b ->
        b.clearUnknownFields()
        edit(b)
    }.build()

/**
 * As [MeshPacket.redacted] for an admin message, such as one from [MeshPacket.asAdminMessage].
 *
 * @since 0.4.0
 */
public fun AdminMessage.redacted(): AdminMessage = rebuild { b ->
    b.session_passkey = EMPTY
    set_config?.let { b.set_config = it.redacted() }
    get_config_response?.let { b.get_config_response = it.redacted() }
    set_module_config?.let { b.set_module_config = it.redacted() }
    get_module_config_response?.let { b.get_module_config_response = it.redacted() }
    set_channel?.let { b.set_channel = it.redacted() }
    get_channel_response?.let { b.get_channel_response = it.redacted() }
    store_ui_config?.let { b.store_ui_config = it.redacted() }
    get_ui_config_response?.let { b.get_ui_config_response = it.redacted() }
    get_device_connection_status_response?.let { b.get_device_connection_status_response = it.redacted() }
    lockdown_auth?.let { b.lockdown_auth = it.rebuild { l -> l.passphrase = EMPTY } }
    key_verification?.let { b.key_verification = it.rebuild { k -> k.security_number = null } }
}

/**
 * As [MeshPacket.redacted] for a configuration section.
 *
 * @since 0.4.0
 */
public fun Config.redacted(): Config = rebuild { b ->
    device_ui?.let { b.device_ui = it.redacted() }
    network?.let { b.network = it.rebuild { n -> n.wifi_psk = "" } }
    bluetooth?.let { b.bluetooth = it.rebuild { n -> n.fixed_pin = 0 } }
    security?.let {
        b.security = it.rebuild { s ->
            s.private_key = EMPTY
            s.admin_key = emptyList<ByteString>()
        }
    }
}

/**
 * As [MeshPacket.redacted] for a connection status, such as one from [AdminApi.getDeviceConnectionStatus]: the
 * Bluetooth PIN is cleared.
 *
 * @since 0.4.0
 */
public fun DeviceConnectionStatus.redacted(): DeviceConnectionStatus =
    rebuild { b -> bluetooth?.let { b.bluetooth = it.rebuild { s -> s.pin = 0 } } }

/**
 * As [MeshPacket.redacted] for a module configuration section.
 *
 * @since 0.4.0
 */
public fun ModuleConfig.redacted(): ModuleConfig = rebuild { b ->
    mesh_beacon?.let { beacon ->
        b.mesh_beacon = beacon.rebuild { m ->
            beacon.broadcast_offer_channel?.let { m.broadcast_offer_channel = it.rebuild { s -> s.psk = EMPTY } }
        }
    }
    mqtt?.let {
        b.mqtt = it.rebuild { m ->
            m.username = ""
            m.password = ""
        }
    }
}

/**
 * As [MeshPacket.redacted] for a channel.
 *
 * @since 0.4.0
 */
public fun Channel.redacted(): Channel = rebuild { b ->
    settings?.let { b.settings = it.rebuild { s -> s.psk = EMPTY } }
}

/**
 * As [MeshPacket.redacted] for a device UI configuration.
 *
 * @since 0.4.0
 */
public fun DeviceUIConfig.redacted(): DeviceUIConfig = rebuild { it.pin_code = 0 }

/**
 * As [MeshPacket.redacted] for a mesh beacon, such as one from [MeshPacket.asMeshBeacon].
 *
 * @since 0.4.0
 */
public fun MeshBeacon.redacted(): MeshBeacon =
    rebuild { b -> offer_channel?.let { b.offer_channel = it.rebuild { s -> s.psk = EMPTY } } }

/**
 * As [MeshPacket.redacted] for a client notification.
 *
 * @since 0.4.0
 */
public fun ClientNotification.redacted(): ClientNotification = rebuild { b ->
    key_verification_number_inform?.let {
        b.key_verification_number_inform = it.rebuild { k -> k.security_number = 0 }
    }
    key_verification_final?.let {
        b.key_verification_final = it.rebuild { k -> k.verification_characters = "" }
    }
    // Firmware repeats the security number or verification code in the text.
    if (key_verification_number_inform != null || key_verification_final != null) b.message = ""
}
