/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import org.meshtastic.proto.AdminMessage
import org.meshtastic.proto.Channel
import org.meshtastic.proto.Config
import org.meshtastic.proto.DeviceConnectionStatus
import org.meshtastic.proto.DeviceMetadata
import org.meshtastic.proto.DeviceUIConfig
import org.meshtastic.proto.HamParameters
import org.meshtastic.proto.KeyVerificationAdmin
import org.meshtastic.proto.LockdownAuth
import org.meshtastic.proto.ModuleConfig
import org.meshtastic.proto.NodeRemoteHardwarePinsResponse
import org.meshtastic.proto.Position
import org.meshtastic.proto.SensorConfig
import org.meshtastic.proto.SharedContact
import org.meshtastic.proto.User
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * Device configuration and control RPCs.
 *
 * Each method maps onto a single [AdminMessage] round-trip with the local device. Failures that
 * are part of the normal operating envelope (timeout, unauthorized, session-key expiry, node
 * unreachable for remote-admin paths) surface as typed [AdminResult] variants. Catastrophic
 * failures (transport gone, engine torn down) throw [MeshtasticException].
 *
 * Acquired via [RadioClient.admin]. Available only while the client is connected.
 *
 * @since 0.1.0
 */
public interface AdminApi {

    // ── Remote targeting ────────────────────────────────────────────────────

    /**
     * Return an [AdminApi] instance that targets [dest] instead of the local device.
     *
     * All calls on the returned instance route admin messages to the specified remote node
     * over the mesh. Note: `editSettings`, `batch`, `getDeviceConnectionStatus`, and lifecycle
     * commands (`reboot`, `shutdown`, `factoryReset`, `nodeDbReset`) work identically — the
     * firmware handles admin-over-mesh transparently. The sole exception is [lockdown], which is
     * local-only (the firmware consumes its passphrase inline on the phone link); calling it on a
     * remote-targeting instance returns [AdminResult.Unauthorized].
     *
     * ```kotlin
     * val remoteAdmin = client.admin.forNode(NodeId(0x12345678.toInt()))
     * remoteAdmin.setConfig(config) // → sent to remote node
     * ```
     *
     * @param dest the target node's [NodeId]
     * @return a remote-targeting [AdminApi] instance
     * @since 0.2.0
     */
    public fun forNode(dest: NodeId): AdminApi

    /**
     * Return an [AdminApi] with the same target whose calls wait up to [timeout] for the device's
     * answer, instead of the client's `rpcTimeout`. Use it for a multi-hop remote read whose reply
     * can legitimately take longer than a local round-trip.
     *
     * @param timeout how long each call waits for its response or ACK
     * @since 0.3.0
     */
    public fun withRpcTimeout(timeout: Duration): AdminApi

    // ── Device info ─────────────────────────────────────────────────────────

    /**
     * Request [DeviceMetadata] from the device (firmware version, hardware model, etc.).
     *
     * For the local node, this is cached during handshake and available as `metadata` on
     * [RadioClient.configBundle]. For remote nodes, use [forNode] to target the desired node:
     *
     * ```kotlin
     * val metadata = client.admin.forNode(remoteNodeId).getDeviceMetadata()
     * ```
     *
     * @return the device's metadata
     * @since 0.2.0
     */
    public suspend fun getDeviceMetadata(): AdminResult<DeviceMetadata>

    // ── Configs ─────────────────────────────────────────────────────────────

    /** Read a single [Config] section from the device. */
    public suspend fun getConfig(type: AdminMessage.ConfigType): AdminResult<Config>

    /** Write a [Config] section to the device. */
    public suspend fun setConfig(config: Config): AdminResult<Unit>

    /** Read a single [ModuleConfig] section from the device. */
    public suspend fun getModuleConfig(type: AdminMessage.ModuleConfigType): AdminResult<ModuleConfig>

    /** Write a [ModuleConfig] section to the device. */
    public suspend fun setModuleConfig(config: ModuleConfig): AdminResult<Unit>

    // ── Owner ───────────────────────────────────────────────────────────────

    /** Read the local node's [User] (long name / short name / hardware model / public key). */
    public suspend fun getOwner(): AdminResult<User>

    /** Update the local node's [User]. Persists across reboots. */
    public suspend fun setOwner(user: User): AdminResult<Unit>

    // ── Channels ────────────────────────────────────────────────────────────

    /** Read the [Channel] at [index] (0..7). */
    public suspend fun getChannel(index: ChannelIndex): AdminResult<Channel>

    /** Write a [Channel]. The slot is determined by [Channel.index]. */
    public suspend fun setChannel(channel: Channel): AdminResult<Unit>

    /**
     * Read every configured channel (indices `0..7`).
     *
     * Issues up to 8 sequential `get_channel_request` round-trips. Stops early if a slot returns
     * a disabled channel (firmware convention: disabled slots have `role = DISABLED`).
     */
    public suspend fun listChannels(): AdminResult<List<Channel>>

    // ── Node management ─────────────────────────────────────────────────────

    /** Mark [node] as a favorite (persisted in firmware NodeDB). */
    public suspend fun setFavorite(node: NodeId, favorite: Boolean): AdminResult<Unit>

    /** Mark [node] as ignored — packets from it are filtered before reaching apps. */
    public suspend fun setIgnored(node: NodeId, ignored: Boolean): AdminResult<Unit>

    /**
     * Toggle mute state on [node] — muted nodes do not forward packets.
     *
     * Note: The firmware uses a toggle primitive (`toggle_muted_node`), so calling this
     * always flips the current state. Track local mute state if you need idempotent behavior.
     */
    public suspend fun toggleMuted(node: NodeId): AdminResult<Unit>

    // ── Position ────────────────────────────────────────────────────────────

    /** Set a fixed GPS position for the device (disables GPS module). */
    public suspend fun setFixedPosition(position: Position): AdminResult<Unit>

    /** Remove the fixed position and re-enable GPS. */
    public suspend fun removeFixedPosition(): AdminResult<Unit>

    // ── Device UI Config ────────────────────────────────────────────────────

    /** Read the device's UI configuration (display preferences, language, etc.). */
    public suspend fun getUIConfig(): AdminResult<DeviceUIConfig>

    /** Write the device's UI configuration. */
    public suspend fun storeUIConfig(config: DeviceUIConfig): AdminResult<Unit>

    // ── Canned Messages ─────────────────────────────────────────────────────

    /** Read the canned message module's preset messages. */
    public suspend fun getCannedMessages(): AdminResult<String>

    /** Write the canned message module's preset messages (pipe-delimited). */
    public suspend fun setCannedMessages(messages: String): AdminResult<Unit>

    // ── Ringtone ────────────────────────────────────────────────────────────

    /** Read the device's ringtone (RTTTL format). */
    public suspend fun getRingtone(): AdminResult<String>

    /** Write the device's ringtone (RTTTL format). */
    public suspend fun setRingtone(rtttl: String): AdminResult<Unit>

    /** Play the device's ringtone once. Resolves on the routing ACK like other acked writes. */
    public suspend fun playRingtone(): AdminResult<Unit>

    // ── Device status ───────────────────────────────────────────────────────

    /** Read the device's connection status (WiFi, BLE, Ethernet, MQTT). */
    public suspend fun getDeviceConnectionStatus(): AdminResult<DeviceConnectionStatus>

    /** Read the remote hardware pin configuration of [node]. */
    public suspend fun getRemoteHardwarePins(): AdminResult<NodeRemoteHardwarePinsResponse>

    // ── Ham radio ───────────────────────────────────────────────────────────

    /**
     * Configure the device for amateur radio use (sets call sign, disables encryption).
     *
     * [params] is sent verbatim. Firmware writes `tx_power` and `frequency` into the LoRa config
     * unconditionally, so 0 resets TX power to the regional maximum and clears
     * `override_frequency`. Use [RadioClient.enableHamMode] to keep the current values.
     */
    public suspend fun setHamMode(params: HamParameters): AdminResult<Unit>

    // ── DFU / file management ───────────────────────────────────────────────

    /**
     * Enter DFU (firmware update) mode. The device will reboot into its bootloader.
     *
     * This is a fire-and-forget admin write; [AdminResult.Success] means the request was queued
     * locally, not that the device stayed connected long enough to acknowledge the reboot.
     */
    public suspend fun enterDfuMode(): AdminResult<Unit>

    /** Delete a file from the device's filesystem. */
    public suspend fun deleteFile(path: String): AdminResult<Unit>

    // ── Backup / Restore ────────────────────────────────────────────────────

    /** Back up device preferences to the specified [location]. */
    public suspend fun backupPreferences(
        location: AdminMessage.BackupLocation = AdminMessage.BackupLocation.FLASH,
    ): AdminResult<Unit>

    /** Restore device preferences from the specified [location]. */
    public suspend fun restorePreferences(
        location: AdminMessage.BackupLocation = AdminMessage.BackupLocation.FLASH,
    ): AdminResult<Unit>

    /** Remove a stored preference backup from [location]. */
    public suspend fun removeBackupPreferences(
        location: AdminMessage.BackupLocation = AdminMessage.BackupLocation.FLASH,
    ): AdminResult<Unit>

    // ── Node removal ────────────────────────────────────────────────────────

    /** Remove a node from the device's NodeDB by its node number. */
    public suspend fun removeNode(node: NodeId): AdminResult<Unit>

    // ── Input / Display ─────────────────────────────────────────────────────

    /** Set the device's scale calibration value (e-ink display DPI). */
    public suspend fun setScale(scale: Int): AdminResult<Unit>

    /** Send a synthetic input event to the device (button press, touch, etc.). */
    public suspend fun sendInputEvent(event: AdminMessage.InputEvent): AdminResult<Unit>

    /**
     * Start or stop continuous mirroring of the device display.
     *
     * While enabled, the device streams a frame after every redraw that changed the screen;
     * collect them from [RadioClient.displayFrames]. Mirroring is not persisted across reboot.
     * Local device only: firmware refuses it over the mesh, so a [forNode]-scoped instance returns
     * [AdminResult.Unauthorized] without sending. Success means the device acknowledged the
     * request; the first frame follows immediately.
     *
     * @param enabled `true` to start mirroring, `false` to stop
     * @since 0.3.0
     */
    public suspend fun setDisplayMirror(enabled: Boolean): AdminResult<Unit>

    /**
     * Ask the device for a single frame of its display, delivered on [RadioClient.displayFrames].
     * Prefer this over [setDisplayMirror] for e-ink panels. Local device only; a
     * [forNode]-scoped instance returns [AdminResult.Unauthorized] without sending.
     *
     * @since 0.3.0
     */
    public suspend fun requestDisplayFrame(): AdminResult<Unit>

    // ── Contacts ────────────────────────────────────────────────────────────

    /**
     * Store [contact] in the device's NodeDB, adding the node when it is unknown. The device also marks it as a
     * favorite so that it is not evicted, unless the device's role is `CLIENT_BASE` or it already protects as many
     * nodes as it can, or as ignored when `should_ignore` is set. `manually_verified` marks the key as verified,
     * except on an ignored contact.
     *
     * The device reports none of this back, so for the connected node [RadioClient.nodes] and
     * [RadioClient.nodeSnapshot] show the stored contact once the device has acknowledged it.
     */
    public suspend fun addContact(contact: SharedContact): AdminResult<Unit>

    // ── Key verification ────────────────────────────────────────────────────

    /**
     * Initiate or answer a key verification exchange. The device's steps arrive as
     * [MeshEvent.KeyVerification]: send `INITIATE_VERIFICATION` with the peer's node number, wait
     * for `EnterSecurityNumber` and send `PROVIDE_SECURITY_NUMBER`, then on `ConfirmVerification`
     * send `DO_VERIFY` or `DO_NOT_VERIFY`; each reply echoes the prompt's `nonce`. The responding
     * side only receives `ShowSecurityNumber` and then `ConfirmVerification`.
     */
    public suspend fun keyVerification(verification: KeyVerificationAdmin): AdminResult<Unit>

    // ── Lockdown (hardened builds) ──────────────────────────────────────────

    /**
     * Provision, unlock, lock, or disable the device's storage lockdown
     * (`MESHTASTIC_LOCKDOWN` hardened firmware builds only).
     *
     * A protected radio can request authentication before the client reaches Connected.
     * The device reports its current state via [MeshEvent.LockdownStatusChanged] — observe that to
     * decide which [LockdownAuth] to send and to learn the outcome:
     * - **Provision / unlock:** set [LockdownAuth.passphrase] (1–32 bytes). On success the device
     *   issues a session token bounded by [LockdownAuth.boots_remaining] (boot-count TTL, `0` =
     *   firmware default), [LockdownAuth.valid_until_epoch] (absolute wall-clock expiry, `0` = no
     *   time limit), and [LockdownAuth.max_session_seconds].
     * - **Lock now:** set [LockdownAuth.lock_now] = `true` (ignores the passphrase) to immediately
     *   revoke admin authorization and reboot into the locked state.
     * - **Disable:** set [LockdownAuth.disable] = `true` to turn the feature off on a provisioned
     *   device.
     *
     * **Local device only.** The firmware consumes `lockdown_auth` inline on the direct phone link
     * (BLE/serial/TCP) and wipes the passphrase from memory before it can reach the mesh/admin
     * routing layer. Calling this on a [forNode]-scoped instance therefore returns
     * [AdminResult.Unauthorized] rather than leaking a passphrase onto the mesh.
     *
     * **Fire-and-forget.** [AdminResult.Success] means the request was queued onto the local link,
     * not that the device accepted the passphrase — the device answers with a fresh
     * [MeshEvent.LockdownStatusChanged] rather than a routing ACK. Returns
     * [AdminResult.NodeUnreachable] if no session has been established yet.
     *
     * @param auth the lockdown command parameters
     * @since 0.3.0
     */
    public suspend fun lockdown(auth: LockdownAuth): AdminResult<Unit>

    // ── OTA updates ─────────────────────────────────────────────────────────

    /** Reboot into OTA update mode after [after] (default: immediately). */
    public suspend fun rebootOta(after: Duration = Duration.ZERO): AdminResult<Unit>

    /** Send an OTA event (firmware update control). */
    public suspend fun otaRequest(event: AdminMessage.OTAEvent): AdminResult<Unit>

    // ── Sensor ──────────────────────────────────────────────────────────────

    /** Configure a sensor attached to the device. */
    public suspend fun setSensorConfig(config: SensorConfig): AdminResult<Unit>

    // ── Simulator ───────────────────────────────────────────────────────────

    /** Exit the firmware simulator mode (development only). */
    public suspend fun exitSimulator(): AdminResult<Unit>

    // ── Lifecycle ───────────────────────────────────────────────────────────

    /**
     * Reboot the device after [after] (default: immediately).
     *
     * Returns [AdminResult.Success] when the device acknowledges the request. The
     * connection will drop shortly after the reboot starts; callers should expect a
     * [ConnectionState.Disconnected] transition followed by reconnect-as-needed.
     */
    public suspend fun reboot(after: Duration = Duration.ZERO): AdminResult<Unit>

    /** Power down the device after [after] (default: immediately). */
    public suspend fun shutdown(after: Duration = Duration.ZERO): AdminResult<Unit>

    /**
     * Erase device state and reset to factory defaults.
     *
     * @param preserveBleBonds when `true` (default), preserves OS-level BLE pairing and the
     *   device's identity (NodeNum, public key, channel set) — issues `factory_reset_config = 1`.
     *   When `false`, erases everything including BLE bonds — issues `factory_reset_device = 1`.
     */
    public suspend fun factoryReset(preserveBleBonds: Boolean = true): AdminResult<Unit>

    /**
     * Wipe the device's NodeDB, forcing a fresh discovery cycle on the mesh.
     *
     * `nodedb_reset` is a oneof member, so `false` is sent and means favorites are wiped too.
     * Firmware keeps favorites regardless on the `CLIENT_BASE`, `ROUTER` and `ROUTER_LATE` roles.
     *
     * The device will reboot after the reset completes.
     *
     * @param preserveFavorites keep favorite-marked entries through the wipe
     */
    public suspend fun nodeDbReset(preserveFavorites: Boolean = true): AdminResult<Unit>

    // ── Time ────────────────────────────────────────────────────────────────

    /**
     * Set the device's wall clock from raw Unix time seconds without sending position data.
     *
     * This uses `AdminMessage.set_time_only` directly and is fire-and-forget; [AdminResult.Success]
     * means the packet was queued locally.
     */
    public suspend fun setTimeOnly(unixTime: Int): AdminResult<Unit>

    /**
     * Set the device's wall clock to [at] (default: `Clock.System.now()`).
     *
     * If [RadioClient.Builder.autoSyncTimeOnConnect] is enabled, the handshake sends the same
     * `set_time_only` once, when the Stage 1 `my_info` arrives, without checking the device's clock skew.
     */
    public suspend fun setTime(at: Instant? = null): AdminResult<Unit>

    // ── Transactional batched writes ────────────────────────────────────────

    /**
     * Run [block] inside a `begin_edit_settings` / `commit_edit_settings` envelope so the device
     * applies all writes atomically (avoids reboot-mid-edit corruption).
     *
     * Each setter inside [block] is fire-and-forget; the begin/commit pair is awaited. If begin
     * or commit fails, the result reflects that failure and the block's return value is discarded.
     *
     * Firmware holds one open edit per node, so envelopes to the same node run one at a time, in call
     * order, across every [AdminApi] of the client: `client.admin` and `forNode` of the connected
     * node's number share one queue, even across a renumber. A second call waits until the first
     * commit is answered; a call to another node does not wait. A caller cancelled while waiting
     * sends nothing. From inside [block], a call for the same node throws [IllegalStateException];
     * one for another node runs if no other caller has that node's edit open, and throws otherwise.
     *
     * Plain writes such as [setConfig] do not wait. Sent while another caller's envelope is open,
     * firmware applies one at once and defers its save and any reboot to that envelope's commit.
     *
     * An envelope open when the session ends, an automatic reconnect included, does not continue on
     * the next link: its next setter fails the call with [AdminResult.NodeUnreachable] and no commit
     * is sent. The writes it already sent are live in the device's RAM and its edit stays open:
     * firmware 2.8.0 and later saves them and closes the edit after 60 s without activity; older
     * firmware keeps it open until a later commit.
     */
    public suspend fun <T> editSettings(block: suspend AdminEdit.() -> T): AdminResult<T>

    /**
     * Exception-based counterpart to [editSettings] that also exposes batched getter helpers.
     *
     * Getter failures throw [AdminResultException] via [getOrThrow]. If [block] throws, the SDK
     * still sends `commit_edit_settings` while the session is connected, so the writes made before
     * the throw are applied, and then rethrows. It shares [editSettings]'s per-node queue.
     */
    public suspend fun <T> batch(block: suspend AdminBatchScope.() -> T): T
}

/**
 * Receiver type for [AdminApi.editSettings] — exposes the subset of admin writes that may be
 * batched inside a `begin_edit_settings` / `commit_edit_settings` envelope.
 *
 * Setters here suspend until the underlying admin packet is queued onto the wire; they do not
 * await an individual ACK, so a write the node refuses or never hears is not reported.
 *
 * @since 0.1.0
 */
public interface AdminEdit {
    public suspend fun setConfig(config: Config)
    public suspend fun setModuleConfig(config: ModuleConfig)
    public suspend fun setOwner(user: User)
    public suspend fun setChannel(channel: Channel)
    public suspend fun setFavorite(node: NodeId, favorite: Boolean)
    public suspend fun setIgnored(node: NodeId, ignored: Boolean)

    /**
     * Pin the node's position to [position] and turn on `fixed_position`, applied at commit.
     *
     * @since 0.3.0
     */
    public suspend fun setFixedPosition(position: Position)

    /**
     * Clear the node's fixed position and turn off `fixed_position`, applied at commit.
     *
     * @since 0.3.0
     */
    public suspend fun removeFixedPosition()
}

/**
 * Receiver type for [AdminApi.batch] — combines [AdminEdit] setters with getter helpers.
 *
 * Getter failures throw [AdminResultException] via [getOrThrow]. Setters share the same deferred
 * commit semantics as [AdminApi.editSettings].
 */
public interface AdminBatchScope : AdminEdit {
    public suspend fun getConfig(type: AdminMessage.ConfigType): Config
    public suspend fun getModuleConfig(type: AdminMessage.ModuleConfigType): ModuleConfig
    public suspend fun listChannels(): List<Channel>
}
