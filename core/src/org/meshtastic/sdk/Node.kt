/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import okio.ByteString
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.NodeInfo
import org.meshtastic.proto.Routing

/**
 * Fields that may change in a [NodeInfo].
 *
 * Used by [NodeChange.Updated] to indicate which attributes were modified.
 *
 * @since 0.1.0
 */
public enum class NodeField {
    /** Node name or callsign changed. */
    Name,

    /** GPS position changed. */
    Position,

    /** Signal quality (SNR, RSSI) changed. */
    SignalQuality,

    /** Battery level changed. */
    Battery,

    /** Telemetry data changed. */
    Telemetry,

    /** Device info (model, firmware, etc.) changed. */
    DeviceInfo,

    /** Last seen timestamp changed. */
    LastSeen,

    /** User profile changed. */
    User,

    /** Some other field changed. */
    Other,
}

/**
 * A delta notification of node state changes.
 *
 * The SDK emits these via the [RadioClient.nodes] flow. Late subscribers first receive a
 * [Snapshot] of all known nodes, then live deltas ([Added], [Updated], [Removed], [WentOffline],
 * [CameOnline]) in causal order.
 *
 * This delta-based design is efficient for large meshes: a 200-node network with frequent
 * telemetry would be wasteful to emit as a full `StateFlow<Map<NodeId, NodeInfo>>` (200 entries
 * per update). Deltas are O(1) space; subscribers can fold to a `StateFlow` if they prefer.
 *
 * @since 0.1.0
 */
public sealed interface NodeChange {
    /**
     * All known nodes as a full replacement of any previously folded state.
     *
     * Subscribers receive one as the **first** emission of every subscription (seeded
     * per-subscription from the engine's current node map via `onSubscription`), and again
     * live whenever a handshake commits (first connect and every reconnect). Deltas that
     * follow apply on top in causal order; a delta already reflected in the seeded snapshot
     * re-applies idempotently.
     */
    public data class Snapshot(val nodes: Map<NodeId, NodeInfo>) : NodeChange

    /**
     * A new node joined the mesh or was discovered by the local node.
     *
     * @param node the newly discovered node
     */
    public data class Added(val node: NodeInfo) : NodeChange

    /**
     * An existing node's information changed.
     *
     * @param node the updated node
     * @param changed a set of [NodeField]s that were modified (for subscribers to filter efficiently)
     */
    public data class Updated(val node: NodeInfo, val changed: Set<NodeField>) : NodeChange

    /**
     * A node was removed from the mesh (typically after a timeout or manual removal).
     *
     * @param nodeId the ID of the removed node
     */
    public data class Removed(val nodeId: NodeId) : NodeChange

    /**
     * Emitted when a node's [NodeInfo.last_heard] exceeds the configured presence timeout
     * and transitions from online to offline.
     *
     * Emitted by the engine when presence tracking is enabled via `Builder.presenceTimeout()`.
     */
    public data class WentOffline(val nodeId: NodeId, val lastHeard: Int) : NodeChange

    /**
     * Emitted when a previously-offline node sends a new packet and becomes online again.
     *
     * Emitted by the engine when presence tracking is enabled via `Builder.presenceTimeout()`.
     */
    public data class CameOnline(val nodeId: NodeId) : NodeChange
}

/**
 * Side-channel event from the SDK engine.
 *
 * These are non-packet events: queue status updates, errors, key-verification prompts, etc.
 * Emitted via [RadioClient.events] alongside [RadioClient.packets] and [RadioClient.nodes].
 *
 * @since 0.1.0
 */
public sealed interface MeshEvent {
    /**
     * The device reported its transmit queue status.
     *
     * Fires for every `FromRadio.queueStatus` received after the handshake completes: the
     * per-send result for each packet the host writes, the reply to each heartbeat, and the
     * update the device sends when a full queue frees a slot. Send handles are correlated from
     * the same status independently of this event. A queue status received during the handshake
     * surfaces as a [ProtocolWarning] instead.
     *
     * @param status the wire [QueueStatus] from the device
     */
    public data class QueueStatusChanged(val status: org.meshtastic.proto.QueueStatus) : MeshEvent

    /**
     * Device emitted a notification.
     *
     * @param notification the wire [ClientNotification] type
     */
    public data class Notification(val notification: org.meshtastic.proto.ClientNotification) : MeshEvent

    /**
     * Emitted when congestion metrics cross a threshold level.
     * Clients should use [metrics] to decide whether to delay non-urgent sends.
     */
    public data class CongestionWarning(val metrics: CongestionMetrics) : MeshEvent

    /**
     * A `DeviceConnectionStatus` from the local device shows its own MQTT broker connection up,
     * where the previous one this connection saw did not.
     *
     * The device never pushes MQTT state: this event fires only from the responses to
     * [AdminApi.getDeviceConnectionStatus] on the local device, so it is as current as the last
     * call. The first response that reports connected emits it; a repeated connected response
     * emits nothing. Responses from remote nodes ([AdminApi.forNode]) and responses from a device
     * with no WiFi or Ethernet status are ignored. MQTT traffic proxied through the client
     * (`proxy_to_client_enabled`) is not a broker connection of the device and reads as
     * disconnected. Tracking restarts on every connection.
     */
    public data object MqttConnected : MeshEvent

    /**
     * A `DeviceConnectionStatus` from the local device shows its own MQTT broker connection down,
     * after an earlier one on this connection showed it up.
     *
     * Fires under the same rules as [MqttConnected], from [AdminApi.getDeviceConnectionStatus]
     * responses only. A first response that reports disconnected emits nothing, since there is
     * no earlier connected state on this connection for it to end.
     *
     * @property reason always null: `DeviceConnectionStatus` carries no disconnect reason
     */
    public data class MqttDisconnected(val reason: String? = null) : MeshEvent

    /**
     * The device asked the host to relay an MQTT message on its behalf (MQTT client proxy).
     *
     * When `ModuleConfig.mqtt.proxy_to_client_enabled` is set, the firmware tunnels its MQTT
     * traffic through the connected phone/host instead of its own network stack. Inbound frames
     * surface here; hosts publish them to the broker and feed broker traffic back with
     * `RadioClient.sendRaw(ToRadio(mqttClientProxyMessage = …))`.
     *
     * @property message the wire [MqttClientProxyMessage][org.meshtastic.proto.MqttClientProxyMessage]
     * @since 0.2.0
     */
    public data class MqttProxyMessage(val message: org.meshtastic.proto.MqttClientProxyMessage) : MeshEvent

    /**
     * An XModem file-transfer frame arrived from the device.
     *
     * Used by firmware-update and file-transfer flows. Hosts drive the transfer by replying
     * with `RadioClient.sendRaw(ToRadio(xmodemPacket = …))`.
     *
     * @property packet the wire [XModem][org.meshtastic.proto.XModem] frame
     * @since 0.2.0
     */
    public data class XmodemPacket(val packet: org.meshtastic.proto.XModem) : MeshEvent

    /**
     * The device announced a file in its on-device filesystem (sent during the handshake or
     * after file operations).
     *
     * @property info the wire [FileInfo][org.meshtastic.proto.FileInfo]
     * @since 0.2.0
     */
    public data class FileInfoReceived(val info: org.meshtastic.proto.FileInfo) : MeshEvent

    /**
     * The connected device reported its hardened-build lockdown state.
     *
     * Only ever emitted by firmware compiled with `MESHTASTIC_LOCKDOWN` (storage-encryption /
     * tamper-hardened builds). Such a device sends the variant **immediately after the handshake's
     * `config_complete_id`** — to tell a freshly-connected, possibly-unauthorized client what it
     * must do — and again in response to every [AdminApi.lockdown] command. Standard builds never
     * send it.
     *
     * Use [status] to drive provisioning / unlock UX:
     * - [State.NEEDS_PROVISION][org.meshtastic.proto.LockdownStatus.State.NEEDS_PROVISION] — the
     *   device has no boot token; send an [AdminApi.lockdown] with a passphrase to provision it.
     * - [State.LOCKED][org.meshtastic.proto.LockdownStatus.State.LOCKED] — storage is locked;
     *   `lock_reason` carries a machine-readable cause. Prompt for the passphrase and call
     *   [AdminApi.lockdown]. Treat unknown `lock_reason` values as "locked, ask for passphrase".
     * - [State.UNLOCKED][org.meshtastic.proto.LockdownStatus.State.UNLOCKED] — `boots_remaining`
     *   and `valid_until_epoch` describe the issued session token's lifetime.
     * - [State.UNLOCK_FAILED][org.meshtastic.proto.LockdownStatus.State.UNLOCK_FAILED] —
     *   `backoff_seconds` is how long the client must wait before the next passphrase attempt.
     * - [State.DISABLED][org.meshtastic.proto.LockdownStatus.State.DISABLED] — the build supports
     *   lockdown but it is not active (never provisioned, or turned off with
     *   [LockdownAuth.disable][org.meshtastic.proto.LockdownAuth.disable]).
     *
     * This is the SDK's source of truth for lockdown availability: there is no firmware-version
     * capability flag because lockdown is a build-time option, not a version gate.
     *
     * @property status the wire [LockdownStatus][org.meshtastic.proto.LockdownStatus]
     * @since 0.3.0
     */
    public data class LockdownStatusChanged(val status: org.meshtastic.proto.LockdownStatus) : MeshEvent

    /**
     * The session dropped, or is about to, because of [error].
     *
     * Usually a [MeshtasticException.Transport] (socket closed, GATT error, USB unplug, the
     * liveness watchdog), but the engine passes other failures through as their own type,
     * so a [MeshtasticException.HandshakeTimeout] that unwinds a session or a
     * [MeshtasticException.StorageUnavailable] arrives as itself rather than as a
     * `Transport` whose message you would have to parse. Pair with
     * [ConnectionState.Reconnecting] to learn whether the engine is retrying.
     *
     * @param error the failure that ended the session
     */
    public data class TransportError(val error: MeshtasticException) : MeshEvent

    /**
     * Protocol-level warning (malformed data, unexpected state, etc.).
     *
     * May indicate a compatibility issue or a bug.
     *
     * @param message diagnostic text
     * @param details optional structured context for tooling/log enrichment
     */
    public data class ProtocolWarning(val message: String, val details: Map<String, Any?> = emptyMap()) : MeshEvent

    /**
     * The connected device reported a different `NodeNum` than the one previously persisted
     * for this transport identity (e.g. factory reset, radio swap, or hostname re-pointed
     * at a different physical radio).
     *
     * Emitted **before** the engine clears storage and **before** the subsequent fresh
     * [NodeChange.Snapshot] lands on [RadioClient.nodes], so subscribers can snapshot any
     * in-memory state they care about between observing the event and the next snapshot.
     *
     * [reason] is `"identity_mismatch"` when storage is cleared, and `"node_renumbered"` when the
     * device reported the same validated `MyNodeInfo.device_id` as the previous session under a
     * new NodeNum (firmware 2.8 derives the NodeNum from the public key). In that case storage
     * is kept: only the row for [previousNodeNum] is removed.
     *
     * @param previousNodeNum the previously persisted NodeNum
     * @param newNodeNum the NodeNum the device just reported
     * @param reason `"identity_mismatch"`, `"node_renumbered"`, or (for a hand-built event) free text
     */
    public data class IdentityRebound(
        val previousNodeNum: NodeId,
        val newNodeNum: NodeId,
        val reason: String = "device factory reset or identity change",
    ) : MeshEvent

    /**
     * Storage backend reported a persistent I/O failure (disk full, permission denied, locked
     * database, etc.) and the engine has dropped into degraded mode. Subsequent storage writes
     * are skipped for the remainder of the session; in-memory state continues to flow on
     * [RadioClient.packets], [RadioClient.nodes], and [RadioClient.events] so the user-visible
     * session is preserved, but nothing is written to disk until the next [RadioClient.connect].
     *
     * Emitted **at most once per session**. Subscribers should surface a "your session is not
     * being persisted" warning to the user; the underlying cause is in [reason].
     *
     * See `docs/architecture/storage.md` for the rationale and the full list of operations that
     * the engine attempts.
     *
     * @param reason a short human-readable description of the underlying failure
     */
    public data class StorageDegraded(val reason: String) : MeshEvent

    /**
     * One step of the connected radio's key verification with another node. [KeyVerifier] follows the whole
     * session, so a host that uses it can ignore these.
     *
     * @param prompt the verification details
     */
    public data class KeyVerification(val prompt: KeyVerificationPrompt) : MeshEvent

    /**
     * Security-relevant warning from the device, surfaced as typed sub-variants so that hosts
     * can react without string-parsing. These arrive from [org.meshtastic.proto.ClientNotification]
     * but the engine also still re-emits the raw [Notification] for callers that want the
     * underlying wire payload.
     *
     * @since 0.1.0
     */
    public sealed interface SecurityWarning : MeshEvent {
        /**
         * The device reports it observed another node broadcasting the *same public key* as
         * one already in its NodeDB — indicates a misconfigured / cloned device on the mesh,
         * or a nearby identity-theft attempt. Host SHOULD surface this to the user.
         */
        public data object DuplicatedPublicKey : SecurityWarning

        /**
         * The device's crypto subsystem reports the current private key was generated with
         * insufficient entropy (e.g., on a freshly-flashed board before the RNG warmed up).
         * Host SHOULD prompt the user to regenerate keys.
         */
        public data object LowEntropyKey : SecurityWarning

        /**
         * A `NODEINFO_APP` from [node] offered a public key different from the 32-byte key
         * already stored for it. The engine drops that NODEINFO (as firmware does) and keeps the
         * stored user and key. The node may have been reset, or the sender may be an impostor;
         * the host decides whether to tell the user. Emitted once per distinct ([node],
         * [offeredKey]) pair, so a node that keeps announcing does not repeat it.
         *
         * @param node the node whose announcement was dropped
         * @param offeredKey the key the announcement carried; empty when it carried none
         * @since 0.3.0
         */
        public data class PublicKeyMismatch(val node: NodeId, val offeredKey: ByteString) : SecurityWarning
    }

    /**
     * A flow dropped messages due to subscriber backpressure.
     *
     * Indicates that the subscriber could not keep up with the engine's emission rate.
     * The engine applies backpressure selectively: the named [DroppedFlow] exceeded its buffer
     * and the oldest queued item was dropped.
     *
     * This event is emitted at most once per drop burst to avoid log spam.
     *
     * @param flow which flow experienced the drop
     * @param count how many items were dropped
     */
    public data class PacketsDropped(val flow: DroppedFlow, val count: Int) : MeshEvent

    /**
     * Device reported `FromRadio.rebooted = true` — the radio restarted mid-session (crash,
     * intentional reboot via admin, firmware update, or brownout). The engine treats this as
     * a forced disconnect: pending sends fail, handshake state resets, and
     * [ConnectionState] transitions to `Disconnected`. Higher-level reconnect policy (if any)
     * then restarts the session from scratch.
     *
     * Emitted **once per reboot event**, before the transition to `Disconnected`.
     *
     * @since 0.1.0
     */
    public data class DeviceRebooted(val reason: String = "device reported reboot") : MeshEvent

    /**
     * An external source (another admin client) pushed a configuration change to the connected
     * device. The engine has already applied the update to local state ([RadioClient.configBundle],
     * [RadioClient.channels]). Subscribers should refresh any cached configuration.
     *
     * @param kind indicates which aspect of the device configuration changed
     * @since 0.1.0
     */
    public data class ExternalConfigChange(val kind: ExternalChangeKind) : MeshEvent

    /**
     * A routing ACK or NAK addressed to us, for any packet id: a live handle's, an RPC's, or one sent in an
     * earlier session or process. It follows its `ROUTING_APP` packet on the session stream, after the SDK
     * has settled any handle that holds [requestId].
     *
     * @property requestId the packet the result is about (`Data.request_id`)
     * @property from the node that produced it; the connected node's number when its own radio did
     * @property error [Routing.Error.NONE] for an ACK, else the failure
     * @property fromLocalRadio the connected radio produced it: an implicit ACK from an overheard rebroadcast,
     *   the ACK of a packet to ourselves, or a local failure such as `MAX_RETRANSMIT`
     * @property relayNode last byte of the node number that relayed it to us, or null when no relay is recorded
     *   or the byte only names the sender, because it was heard with no hops used or bridged from MQTT
     * @property ackProof the firmware's check of `Routing.ack_proof`; only `ACK_PROOF_VALID` proves the
     *   addressed node received the packet
     * @since 0.3.0
     */
    public data class RoutingReport(
        val requestId: MessageId,
        val from: NodeId,
        val error: Routing.Error,
        val fromLocalRadio: Boolean,
        val relayNode: Int?,
        val ackProof: MeshPacket.AckProofStatus,
    ) : MeshEvent {
        /** Whether this is an ACK rather than a NAK. */
        public val isAck: Boolean get() = error == Routing.Error.NONE

        /**
         * Whether this ACK, for a packet sent to [destination], only shows a node relayed it: the connected
         * radio overheard the rebroadcast. An ACK our radio sends for a packet addressed to itself is the
         * delivery, as is any ACK from another node.
         */
        public fun isImplicitAckFor(destination: NodeId): Boolean = isAck && fromLocalRadio && destination != from
    }
}

/**
 * Describes which category of device configuration was changed externally.
 */
public enum class ExternalChangeKind {
    /** A channel was added, removed, or modified. */
    CHANNEL,

    /** A radio/device config section was modified. */
    CONFIG,

    /** A module config section was modified. */
    MODULE_CONFIG,
}

/**
 * Which flow type dropped messages.
 *
 * See [MeshEvent.PacketsDropped].
 *
 * @since 0.1.0
 */
public enum class DroppedFlow {
    /** The [RadioClient.packets] flow dropped messages. */
    Packets,

    /** The [RadioClient.events] flow dropped messages. */
    Events,

    /**
     * The [RadioClient.nodes] flow dropped a node change.
     *
     * @since 0.3.0
     */
    Nodes,
}

/**
 * Key-verification step surfaced via [MeshEvent.KeyVerification], one per
 * `ClientNotification` key-verification payload the device sends.
 *
 * Whole flow, with `admin.keyVerification(KeyVerificationAdmin(...))` as the outbound half:
 * 1. Initiator: send `INITIATE_VERIFICATION` with the peer's `remote_nodenum`.
 * 2. Responder device: [ShowSecurityNumber]; show the number, the user reads it to the initiator.
 * 3. Initiator device: [EnterSecurityNumber]; send `PROVIDE_SECURITY_NUMBER` with the same
 *    `nonce` and the number the user typed.
 * 4. Both devices: [ConfirmVerification]; once the user compares the characters, send
 *    `DO_VERIFY` (or `DO_NOT_VERIFY`) with the same `nonce`.
 *
 * @since 0.3.0
 */
public sealed interface KeyVerificationPrompt {
    /** Session nonce; echo it in the `KeyVerificationAdmin` replies. */
    public val nonce: Long

    /** Long name of the other node, or the device's placeholder when it has none. */
    public val remoteLongName: String

    /**
     * The device wants the security number the peer is displaying.
     *
     * @since 0.3.0
     */
    public data class EnterSecurityNumber(override val nonce: Long, override val remoteLongName: String) :
        KeyVerificationPrompt

    /**
     * A peer started verification with this device; show [securityNumber] so it can be read out.
     *
     * @since 0.3.0
     */
    public data class ShowSecurityNumber(
        override val nonce: Long,
        override val remoteLongName: String,
        val securityNumber: Int,
    ) : KeyVerificationPrompt

    /**
     * The exchange reached its final confirmation. [isSender] is `true` on the initiating device.
     * [verificationCharacters] is the device-supplied code to compare; firmware may leave it
     * empty and carry the text only in the raw [MeshEvent.Notification] message.
     *
     * @since 0.3.0
     */
    public data class ConfirmVerification(
        override val nonce: Long,
        override val remoteLongName: String,
        val isSender: Boolean,
        val verificationCharacters: String,
    ) : KeyVerificationPrompt
}
