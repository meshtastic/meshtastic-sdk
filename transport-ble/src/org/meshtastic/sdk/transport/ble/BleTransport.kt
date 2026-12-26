/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.transport.ble

import com.juul.kable.GattRequestRejectedException
import com.juul.kable.GattStatusException
import com.juul.kable.NotConnectedException
import com.juul.kable.Peripheral
import com.juul.kable.State
import com.juul.kable.WriteType
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.meshtastic.proto.LogRecord
import org.meshtastic.sdk.Frame
import org.meshtastic.sdk.MeshtasticException
import org.meshtastic.sdk.RadioTransport
import org.meshtastic.sdk.TransportIdentity
import org.meshtastic.sdk.TransportSpec
import org.meshtastic.sdk.TransportState
import org.meshtastic.sdk.WireFraming
import org.meshtastic.sdk.forLog
import org.meshtastic.sdk.transport.ble.internal.AndroidGattStatus
import org.meshtastic.sdk.transport.ble.internal.DrainCoordinator
import org.meshtastic.sdk.transport.ble.internal.classifyGattError
import org.meshtastic.sdk.transport.ble.internal.classifyGattStatus
import org.meshtastic.sdk.transport.ble.internal.gattStatusCodeOrNull
import org.meshtastic.sdk.transport.ble.internal.retryTransient
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * BLE transport for Meshtastic radios using JuulLabs Kable.
 *
 * Implements GATT framing: subscribes to `fromnum` notifications, drains `fromradio` until
 * empty on each notification, writes to `toradio` with acknowledged writes (the
 * firmware declares write-with-response only).
 *
 * Strips/prepends the 4-byte stream header so the engine stays transport-agnostic.
 * [frames] allows one active collector at a time (re-collectable after disconnect);
 * [shutdown] is idempotent and cannot be undone.
 */
public class BleTransport internal constructor(
    peripheral: Peripheral?,
    address: String,
    parentContext: CoroutineContext,
    private val resolvePeripheral: (suspend () -> Peripheral)?,
    private val resolveOnEveryConnect: Boolean = false,
) : RadioTransport {

    /**
     * Creates a transport over a Kable peripheral the caller already holds.
     *
     * @param peripheral Kable peripheral pointing at the target radio.
     * @param address stable platform-specific address for storage identity keying.
     * @param parentContext parent coroutine context for the transport's internal scope.
     */
    public constructor(
        peripheral: Peripheral,
        address: String,
        parentContext: CoroutineContext = EmptyCoroutineContext,
    ) : this(peripheral, address, parentContext, null) {
        // Installs Android's GATT refresher, so refreshGattCacheOnNextConnect() works here as on a factory transport.
        applyPlatformResilience(this, peripheral, BleResilience.None)
    }

    // ADR-012: native-handle ownership — set by the constructor, or by the first connect() that
    // resolves it through resolvePeripheral; shutdown() takes an owned one back to close it.
    private val resolvedPeripheral = atomic(peripheral)

    internal val peripheral: Peripheral
        get() = resolvedPeripheral.value
            ?: throw MeshtasticException.Transport(
                "BLE peripheral for ${identity.forLog()} is not resolved; call connect()",
            )

    override val identity: TransportIdentity =
        TransportIdentity.of(TransportSpec.Ble(address))

    override val linkDropsOnRestartCommands: Boolean = true

    private val _state: MutableStateFlow<TransportState> =
        MutableStateFlow(TransportState.Disconnected)
    override val state: StateFlow<TransportState> = _state.asStateFlow()

    // Child SupervisorJob inherits caller's context; siblings fail independently.
    //
    // The handler is required, not defensive: SupervisorJob stops a failing child cancelling its
    // siblings, but does not make an unhandled exception non-fatal. Without it, anything escaping a
    // child reaches the platform default handler, which on Android kills the consuming app.
    private val scope = CoroutineScope(
        SupervisorJob(parent = parentContext[Job]) + (parentContext.minusKey(Job)) + Dispatchers.Default +
            CoroutineExceptionHandler { _, cause -> publishScopeFailure(cause) },
    )

    /** One `toradio` write at a time: the OS stack holds a write open until the radio acks it. */
    private val writeLock = Mutex()

    private var drainJob: Job? = null
    private var stateBridgeJob: Job? = null
    private var observeJob: Job? = null
    private var coordinator: DrainCoordinator? = null

    // Per-connect-cycle scope handed to [postConnectHook]; cancelled by disconnect()/shutdown()
    // so stale tuning work (e.g. a delayed connection-priority downgrade) can't leak into the
    // next session when the transport is reused after disconnect.
    private var tuningScope: CoroutineScope? = null

    // Recreated per connect cycle: a completed/cancelled collector leaves the previous
    // channel unusable (consumeAsFlow cancels it), and reuse-after-disconnect needs a live one.
    private var frameChannel = Channel<Frame>(capacity = 64)

    // ADR-012: lifecycle idempotency — idempotent shutdown flag.
    private val shuttingDown = atomic(false)

    // ADR-012: lifecycle idempotency — enforces a single ACTIVE collector of frames().
    // Reset when a collector completes so reuse-after-disconnect can collect again.
    private val framesCollected = atomic(false)

    // ADR-012: lifecycle idempotency — while false, bridgeKableState() won't promote to Connected (warmup read pending).
    private val warmupComplete = atomic(false)

    /** Last GATT rejection seen by the drain, so the terminated-error names the real cause. */
    private val lastDrainFailure = atomic<Throwable?>(null)

    // ADR-012: lifecycle idempotency — only one Error transition per connect cycle.
    private val errorPublished = atomic(false)

    // ADR-012: lifecycle idempotency — disconnect() advances it so a connect() still resolving its
    // peripheral stops before any native connection work.
    private val connectGeneration = atomic(0)

    /**
     * Platform hook invoked once per connect cycle whose warmup read settles: it runs after the
     * GATT connection (and Kable's service discovery) completes and after the warmup read — any
     * non-null answer, the empty drained queue included. The read timing out, the link dropping
     * during it, or disconnect()/shutdown() winning the race skips the hook for that cycle.
     * Platform factories use it for link tuning — e.g. the Android factory negotiates the ATT
     * MTU and requests a faster connection interval here. Receives a **per-connect-cycle**
     * [CoroutineScope] as
     * receiver for scheduling follow-ups (e.g. a delayed priority downgrade). That scope is
     * cancelled at [disconnect] (and [shutdown]), so anything launched into it must not assume
     * it outlives the session. Best-effort: failures are swallowed and never fail the connect.
     */
    internal var postConnectHook: suspend CoroutineScope.(Peripheral) -> Unit = {}

    // Opt-in recovery seams (see BleResilience); all null unless the factory wired them.
    internal var bondControl: BondControl? = null
    internal var autoConnectSwitch: AutoConnectSwitch? = null
    internal var gattCacheRefresher: GattCacheRefresher? = null
    internal var shouldRefreshGattCache: (discoveryIncomplete: Boolean) -> Boolean = { it }
    internal var ownsPeripheral: Boolean = false

    // BleResilience.refreshGattCacheAfterFailures; null leaves the failure streak unused.
    internal var refreshGattCacheAfterFailures: Int? = null
    internal var linkClock: TimeSource = TimeSource.Monotonic

    // ADR-012: lifecycle idempotency — the one-shot request from refreshGattCacheOnNextConnect().
    private val refreshRequested = atomic(false)

    // ADR-012: lifecycle idempotency — failed connects and short links in a row, and whether this streak refreshed.
    private val failureStreak = atomic(0)
    private val streakRefreshed = atomic(false)

    // ADR-012: lifecycle idempotency — when the current link came up; taken by whichever of connect/disconnect ends it.
    private val linkUpSince = atomic<TimeMark?>(null)

    /**
     * Refreshes Android's cached GATT table on the next [connect] that reaches the radio, once, for
     * example after a firmware update that changed the GATT layout. The request stays pending
     * through connects that fail before the link is up. Works for a transport from any factory or
     * constructor; a no-op off Android.
     *
     * @since 0.3.0
     */
    public fun refreshGattCacheOnNextConnect() {
        refreshRequested.value = true
    }

    // A link that stayed up for LINK_STABLE_MS ends the failure streak and re-arms its refresh. Runs at the
    // drop, or at connect()/disconnect() when no drop was seen; whichever runs first takes the mark.
    private fun endLink() {
        val since = linkUpSince.getAndSet(null) ?: return
        if (since.elapsedNow().inWholeMilliseconds >= LINK_STABLE_MS) {
            failureStreak.value = 0
            streakRefreshed.value = false
        } else {
            failureStreak.incrementAndGet()
        }
    }

    private fun streakWantsRefresh(): Boolean {
        val threshold = refreshGattCacheAfterFailures ?: return false
        return !streakRefreshed.value && failureStreak.value >= threshold
    }

    override suspend fun connect() {
        check(!shuttingDown.value) { "BleTransport has been shut down; construct a new instance" }
        autoConnectSwitch?.reset()
        // Reset per-connect lifecycle flags so reuse-after-disconnect works.
        warmupComplete.value = false
        lastDrainFailure.value = null
        errorPublished.value = false
        // The previous session's collector cancelled its channel on completion; start each
        // cycle with a fresh one. Safe unconditionally: drain/warmup senders for this cycle
        // are launched later in connect(), and prior-cycle senders were cancelled by
        // disconnect().
        frameChannel = Channel(capacity = 64)
        endLink()
        _state.value = TransportState.Connecting
        val generation = connectGeneration.incrementAndGet()
        try {
            ensurePeripheral(generation)
            bondControl?.let { control ->
                control.ensureBonded(onBonding = { _state.value = TransportState.Bonding })
                _state.value = TransportState.Connecting
            }
            connectWithRetry()
            refreshGattCacheIfNeeded()

            // Child of the transport scope (dies with it on shutdown), but independently
            // cancellable per connect cycle via cancelJobs()/disconnect(). Created before the
            // warmup read so the cycle's tuning scope exists throughout it; the hook itself
            // only runs once that read has settled (see below).
            val tScope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
            tuningScope = tScope

            stateBridgeJob = peripheral.state
                .onEach { kableState -> bridgeKableState(kableState) }
                .launchIn(scope)

            val drain = DrainCoordinator(
                readPayload = {
                    try {
                        peripheral.read(BleConstants.FROMRADIO)
                    } catch (_: NotConnectedException) {
                        null
                    } catch (e: GattRequestRejectedException) {
                        // Android rejects a GATT op when one is outstanding, the state is invalid,
                        // or the link is going away: routine, not fatal. Ending the drain lets
                        // publishDrainTerminatedError() report a recoverable error. Keep the cause
                        // so that error names what happened rather than assuming link loss.
                        lastDrainFailure.value = e
                        null
                    }
                },
            )
            coordinator = drain

            observeJob = peripheral.observe(BleConstants.FROMNUM)
                .onEach { drain.wake() }
                .launchIn(scope)

            // Warmup read: triggers the OS pairing dialog (if needed) before the engine's
            // handshake clock starts. Timeout is generous for user interaction. Success is
            // exactly a non-null answer — the empty drained queue included — while a timed-out
            // window or a link lost during the read yields null.
            val warmupPayload = withTimeoutOrNull(BOND_WARMUP_TIMEOUT_MS) {
                warmupRead()?.also { payload ->
                    if (payload.isNotEmpty()) {
                        frameChannel.send(Frame(prependFraming(payload)))
                    }
                }
            }
            // Warmup window closed; allow bridgeKableState to publish Connected.
            warmupComplete.value = true

            // Link tuning runs only after the warmup read settled, so the platform's request
            // (e.g. a connection-priority boost) applies to the link as the handshake starts.
            runPostConnectHook(tScope, warmupPayload, generation)

            drainJob = scope.launch {
                drain.run { payload ->
                    if (shuttingDown.value) return@run
                    try {
                        frameChannel.send(Frame(prependFraming(payload)))
                    } catch (e: kotlinx.coroutines.channels.ClosedSendChannelException) {
                        if (!shuttingDown.value) throw e
                    }
                }
                publishDrainTerminatedError()
            }

            if (shuttingDown.value) {
                throw CancellationException("BleTransport shut down during connect")
            }
            // A supervised child (state bridge, observe, drain) may have failed while we were
            // connecting and already published Error. Publishing Connected over it would report a
            // healthy link with a dead child, so fail the connect instead.
            if (errorPublished.value) {
                throw MeshtasticException.Transport("BLE transport child failed during connect")
            }
            _state.value = TransportState.Connected
            linkUpSince.value = linkClock.markNow()
        } catch (e: CancellationException) {
            try {
                peripheral.disconnect()
            } catch (_: Exception) { /* idempotent */ }
            throw e
        } catch (e: Exception) {
            val current = publishConnectFailure(generation, e)
            try {
                peripheral.disconnect()
            } catch (_: Exception) { /* idempotent */ }
            throw if (current) {
                connectFailure(e)
            } else {
                CancellationException("BleTransport disconnected during connect", e)
            }
        }
    }

    /**
     * Runs [postConnectHook] for a cycle whose warmup read settled: [warmupPayload] non-null —
     * the empty drained queue included — and neither shutdown() nor a moved [generation] (a
     * disconnect or shutdown racing the connect) has won. A timed-out or link-lost warmup skips
     * the hook for that cycle; a cancelled caller still cancels through.
     */
    private suspend fun runPostConnectHook(tScope: CoroutineScope, warmupPayload: ByteArray?, generation: Int) {
        if (warmupPayload == null || shuttingDown.value || connectGeneration.value != generation) return
        try {
            postConnectHook(tScope, peripheral)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // best-effort platform tuning (MTU / connection priority); never fatal.
        }
    }

    /**
     * What a failed connect throws. A scan quota refusal and a connect the adapter turned away stay
     * unwrapped, so the caller reads the retryAfter or the reason instead of unwrapping a cause.
     */
    private fun connectFailure(e: Exception): Exception = e as? BleScanQuotaExceededException
        ?: e as? BleAdapterUnavailableException
        ?: MeshtasticException.Transport("BLE connect to ${identity.forLog()} failed: ${e.message}", e)

    /**
     * Publishes [failure] as a recoverable error unless [disconnect] ran since this connect began as
     * [generation]; returns whether it did. disconnect() advances the generation before it publishes
     * Disconnected, so the compare-and-set retry sees either the new generation or its own state.
     */
    private fun publishConnectFailure(generation: Int, failure: Exception): Boolean {
        var current = false
        _state.update { state ->
            current = connectGeneration.value == generation
            if (current) TransportState.Error(failure, recoverable = true) else state
        }
        // A scan quota refusal never reached the radio, so it says nothing about a stale GATT cache.
        // Neither does a connect the adapter turned away: Bluetooth off, or the host has none.
        if (current && failure !is BleScanQuotaExceededException && failure !is BleAdapterUnavailableException) {
            failureStreak.incrementAndGet()
        }
        return current
    }

    /**
     * Resolves a deferred peripheral, once or (with [resolveOnEveryConnect]) on every connect,
     * replacing and closing the previous one. Fails if [disconnect] ran since this connect began
     * as [generation], so a late resolution never opens a link and a late resolution failure (a
     * desktop scan timing out) leaves the state [TransportState.Disconnected] rather than an error.
     */
    private suspend fun ensurePeripheral(generation: Int) {
        val resolve = resolvePeripheral
        val failure = if (resolvedPeripheral.value == null || (resolve != null && resolveOnEveryConnect)) {
            resolveCatching(checkNotNull(resolve) { "BleTransport has neither a peripheral nor a resolver" })
        } else {
            null
        }
        if (connectGeneration.value != generation) {
            throw CancellationException("BleTransport disconnected during connect", failure)
        }
        if (failure != null) throw failure
    }

    /** Resolves and stores the peripheral, returning the failure instead of throwing it; rethrows cancellation. */
    private suspend fun resolveCatching(resolve: suspend () -> Peripheral): Exception? = try {
        resolveAndStore(resolve)
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e
    }

    private suspend fun resolveAndStore(resolve: suspend () -> Peripheral) {
        val resolved = resolve()
        val previous = resolvedPeripheral.getAndSet(resolved)
        if (previous != null && previous !== resolved) {
            // A previous cycle's children still hold the old peripheral; stop them before closing it.
            cancelJobs()
            previous.close()
        }
        if (shuttingDown.value) {
            // shutdown() may have run before the store, when it had nothing to close.
            if (resolvedPeripheral.compareAndSet(resolved, null)) resolved.close()
            throw CancellationException("BleTransport shut down during connect")
        }
    }

    /**
     * Encrypted warmup read with bonding-aware retry. Publishes [TransportState.Bonding]
     * on auth failure so UIs can hint. Returns null if link dropped.
     */
    private suspend fun warmupRead(): ByteArray? {
        var attempts = 0
        while (true) {
            try {
                return peripheral.read(BleConstants.FROMRADIO)
            } catch (_: NotConnectedException) {
                return null
            } catch (e: GattStatusException) {
                if (isAuthRequiredStatus(e.status) && attempts < BOND_RETRY_LIMIT) {
                    _state.value = TransportState.Bonding
                    attempts++
                    delay(BOND_RETRY_BACKOFF_MS)
                    continue
                }
                throw e
            }
        }
    }

    /** Report a failure that escaped a child coroutine as a recoverable error. Idempotent. */
    private fun publishScopeFailure(cause: Throwable) {
        if (shuttingDown.value) return
        if (!errorPublished.compareAndSet(expect = false, update = true)) return
        endLink()
        _state.value = TransportState.Error(
            cause = MeshtasticException.Transport("BLE transport failure: ${cause.message}", cause),
            recoverable = true,
        )
    }

    /**
     * Publish recoverable Error if drain terminated unexpectedly. Idempotent.
     */
    private fun publishDrainTerminatedError() {
        if (shuttingDown.value) return
        if (!errorPublished.compareAndSet(expect = false, update = true)) return
        val current = _state.value
        if (current is TransportState.Connected ||
            current is TransportState.Bonding ||
            current is TransportState.Connecting
        ) {
            endLink()
            val cause = lastDrainFailure.getAndSet(null)
            _state.value = TransportState.Error(
                cause = MeshtasticException.Transport(
                    cause?.let { "BLE drain terminated: ${it::class.simpleName}: ${it.message}" }
                        ?: "BLE drain terminated: peripheral not connected",
                    cause,
                ),
                recoverable = true,
            )
        }
    }

    override suspend fun disconnect() {
        // Arm the error guard before publishing Disconnected, not after: a child failing in the
        // window between the two would otherwise overwrite Disconnected with Error.
        errorPublished.value = true
        connectGeneration.incrementAndGet()
        endLink()
        _state.value = TransportState.Disconnected
        warmupComplete.value = false
        cancelJobs()
        try {
            peripheral.disconnect()
        } catch (_: Exception) { /* idempotent */ }
    }

    override suspend fun send(frame: Frame) {
        val raw = frame.bytes.toByteArray()
        require(raw.size >= 4) {
            "BLE transport requires framed input from WireCodec (got ${raw.size} bytes)"
        }
        // Strip 4-byte stream header — BLE delivers one ToRadio per write.
        val payload = raw.copyOfRange(4, raw.size)
        if (payload.size > MAX_TO_FROM_RADIO_SIZE) {
            throw MeshtasticException.Transport(
                "BLE payload exceeds MAX_TO_FROM_RADIO_SIZE " +
                    "(got=${payload.size}, max=$MAX_TO_FROM_RADIO_SIZE)",
            )
        }
        // Cancelling a caller does not cancel its GATT write in the OS stack, which refuses the
        // next one ("In Progress" on BlueZ) until it ends: a started write runs to completion in
        // the transport's scope under [writeLock], and the caller only stops waiting for it.
        val caller = currentCoroutineContext()[Job]
        val write = scope.async(start = CoroutineStart.UNDISPATCHED) {
            writeLock.withLock {
                // Nothing goes out after shutdown, or for a caller that gave up while it waited.
                ensureActive()
                if (caller?.isActive == false) throw CancellationException("send cancelled while queued")
                withContext(NonCancellable) {
                    // Acknowledged write: firmware exposes `toradio` as CHR_PROPS_WRITE only
                    // (NRF52Bluetooth.cpp:213, NimBLE equivalent) — write-without-response is NOT
                    // in the characteristic's properties and Android/Kable refuses the write
                    // outright. Verified against real radios via MeshtasticBleConformanceTest.
                    peripheral.write(BleConstants.TORADIO, payload, WriteType.WithResponse)
                }
            }
        }
        try {
            write.await()
        } catch (e: NotConnectedException) {
            throw MeshtasticException.Transport(
                "BLE write dropped — peripheral not connected: ${e.message}",
                e,
            )
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            // The caller is live, so the transport's own scope ended: shutdown or a cancelled parent.
            throw MeshtasticException.Transport("BLE transport to ${identity.forLog()} shut down", e)
        } catch (e: GattStatusException) {
            throw MeshtasticException.Transport(
                "BLE write to ${identity.forLog()} failed (gattStatus=${e.status}, " +
                    "category=${classifyGattStatus(e.status)}): ${e.message}",
                e,
            )
        } catch (e: Exception) {
            throw MeshtasticException.Transport(
                "BLE write to ${identity.forLog()} failed: ${e.message}",
                e,
            )
        }
        // Some firmware variants don't notify after writes; proactively wake the drain.
        coordinator?.wake()
    }

    /** Cold flow over received frames. Single-collection only. */
    override fun frames(): Flow<Frame> = flow {
        check(framesCollected.compareAndSet(expect = false, update = true)) {
            "BleTransport.frames() already has an active collector"
        }
        // Resolve frameChannel at collection time (not call time) so a collector started
        // after reconnect picks up the per-cycle replacement channel.
        emitAll(frameChannel.consumeAsFlow())
    }.onCompletion { framesCollected.value = false }

    /**
     * Device log records from the `logradio` characteristic, while the returned flow is collected.
     *
     * Cold and opt-in: nothing subscribes until a collector starts, and cancelling the collector
     * unsubscribes. Call it on a connected transport; the subscription does not survive a
     * disconnect, so collect again after reconnecting. This is the BLE-native log path, separate
     * from the `FromRadio.log_record` path of the phone API and independent of it: use whichever
     * your link offers, not both.
     *
     * Firmware streams only while `security.debug_log_api_enabled` is set on the device; with it
     * off the flow stays silent. The host enables it through admin config, not this transport.
     * A notification carries one protobuf `LogRecord` and is limited to the negotiated ATT payload,
     * so a record longer than that arrives truncated and is skipped, as is any payload that does
     * not decode. The legacy plain-text log characteristic is not read; current firmware does not
     * expose it.
     *
     * Records are buffered (64) and the oldest is dropped when the collector falls behind, so
     * logs never slow the GATT link. The flow completes empty when discovery shows the radio has no
     * `logradio` characteristic, and fails with [MeshtasticException.Transport] when the
     * subscription cannot start or the link drops.
     *
     * @since 0.3.0
     */
    public fun deviceLogs(): Flow<LogRecord> = flow {
        val discovered = peripheral.services.value
        val hasCharacteristic = discovered == null || discovered.any { service ->
            service.serviceUuid == BleConstants.MESH_SERVICE_UUID &&
                service.characteristics.any { it.characteristicUuid == BleConstants.LOGRADIO_UUID }
        }
        if (hasCharacteristic) emitAll(peripheral.observe(BleConstants.LOGRADIO))
    }
        .mapNotNull { payload -> decodeLogRecord(payload) }
        .buffer(LOG_BUFFER_CAPACITY, BufferOverflow.DROP_OLDEST)
        .catch { cause ->
            if (cause is CancellationException || cause is MeshtasticException) throw cause
            throw MeshtasticException.Transport(
                "BLE log subscription to ${identity.forLog()} failed: ${cause.message}",
                cause,
            )
        }

    /**
     * Releases internal coroutines and the frame channel. Closes a peripheral created by a
     * factory. A peripheral supplied to the constructor remains the caller's responsibility.
     * Call [disconnect] first for graceful teardown. Idempotent.
     */
    public fun shutdown() {
        if (!shuttingDown.compareAndSet(expect = false, update = true)) return
        drainJob = null
        observeJob = null
        stateBridgeJob = null
        // tuningScope's SupervisorJob is a child of scope's Job, so scope.cancel() cancels it.
        tuningScope = null
        coordinator = null
        scope.cancel()
        frameChannel.close()
        if (ownsPeripheral) resolvedPeripheral.getAndSet(null)?.close()
    }

    /** Cancel tracked jobs. Used by [disconnect]. */
    private fun cancelJobs() {
        drainJob?.cancel()
        drainJob = null
        observeJob?.cancel()
        observeJob = null
        stateBridgeJob?.cancel()
        stateBridgeJob = null
        tuningScope?.cancel()
        tuningScope = null
        coordinator = null
    }

    /** Connect with bounded retry on transient GATT failures (e.g. status 133). */
    private suspend fun connectWithRetry() {
        retryTransient(
            attempts = GATT_RETRY_ATTEMPTS,
            backoffSelector = { i, e -> classifyGattError(e).backoffFor(i) },
            backoffSlots = GATT_RETRY_ATTEMPTS - 1,
            onAttemptFailure = {
                try {
                    peripheral.disconnect()
                } catch (_: Exception) { /* idempotent */ }
            },
        ) {
            if (shuttingDown.value) throw CancellationException("BleTransport shut down")
            connectOnce()
        }
    }

    private suspend fun connectOnce() {
        val switch = autoConnectSwitch
        if (switch == null) {
            // Kable's JVM backend rescans without end for a peripheral btleplug dropped from its adapter.
            try {
                withTimeout(DIRECT_CONNECT_TIMEOUT_MS) { peripheral.connect() }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                throw MeshtasticException.Transport(
                    "BLE connect to ${identity.forLog()} did not complete in ${DIRECT_CONNECT_TIMEOUT_MS}ms",
                    e,
                )
            }
            return
        }
        if (!switch.isOn) {
            try {
                withTimeout(DIRECT_CONNECT_TIMEOUT_MS) { peripheral.connect() }
                return
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                // A stalled direct connect leaves Android's GATT slot busy; release it, then let the
                // OS wait for the bonded radio itself.
                try {
                    peripheral.disconnect()
                } catch (_: Exception) { /* idempotent */ }
                switch.turnOn()
                delay(AUTO_CONNECT_SETTLE_MS)
            }
        }
        try {
            withTimeout(AUTO_CONNECT_TIMEOUT_MS) { peripheral.connect() }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw MeshtasticException.Transport("BLE autoConnect to ${identity.forLog()} did not complete", e)
        }
    }

    /**
     * At most one cache refresh and rediscovery before exposing this link to the engine: on request,
     * after [refreshGattCacheAfterFailures] failures in a row (once per streak), or for incomplete discovery.
     */
    private suspend fun refreshGattCacheIfNeeded() {
        val refresher = gattCacheRefresher ?: return
        val requested = refreshRequested.getAndSet(false)
        val afterFailures = streakWantsRefresh()
        if (!requested && !afterFailures &&
            !shouldRefreshGattCache(peripheral.services.value.isMissingMeshtasticGatt())
        ) {
            return
        }
        // A refused refresh costs nothing, so it leaves the streak's allowance for a later attempt.
        if (!refresher.refresh()) return
        if (afterFailures) streakRefreshed.value = true
        try {
            peripheral.disconnect()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { /* idempotent */ }
        delay(GATT_REFRESH_SETTLE_MS)
        connectWithRetry()
        if (peripheral.services.value.isMissingMeshtasticGatt()) {
            throw MeshtasticException.Transport(
                "Meshtastic GATT service not found on ${identity.forLog()} after a GATT cache refresh",
            )
        }
    }

    private fun bridgeKableState(kableState: State) {
        // Don't let Kable's link-layer state downgrade Bonding; hold Connecting
        // until warmupComplete so the engine's handshake clock doesn't start early.
        val current = _state.value
        _state.value = when (kableState) {
            is State.Connected -> when {
                current is TransportState.Bonding -> current
                !warmupComplete.value -> current
                else -> TransportState.Connected
            }

            is State.Connecting -> when {
                current is TransportState.Bonding -> current
                !warmupComplete.value && current is TransportState.Connecting -> current
                else -> TransportState.Connecting
            }

            // Kable's JVM backend reports a peer drop as Disconnecting, then Disconnected.
            State.Disconnecting -> linkLost(current, status = null)

            is State.Disconnected -> linkLost(current, kableState.status)
        }
    }

    /**
     * The state for a Kable disconnect: a recoverable [TransportState.Error] while the link was up,
     * because the engine reconnects only on an error. An error already published stays, so a
     * following Kable state cannot replace it before the engine reads it.
     */
    private fun linkLost(current: TransportState, status: State.Disconnected.Status?): TransportState {
        if (current is TransportState.Error) return current
        val linkUp = current is TransportState.Connected ||
            current is TransportState.Bonding ||
            (current is TransportState.Connecting && warmupComplete.value)
        if (!linkUp) return TransportState.Disconnected
        return if (errorPublished.compareAndSet(expect = false, update = true)) {
            // The link's age is taken at the drop, not at the engine's later disconnect().
            endLink()
            TransportState.Error(cause = buildDisconnectError(status), recoverable = true)
        } else {
            current
        }
    }

    /**
     * Build a transport exception surfacing the GATT status, category, and hints.
     */
    private fun buildDisconnectError(status: State.Disconnected.Status?): MeshtasticException.Transport {
        val code = status.gattStatusCodeOrNull()
        val category = code?.let { classifyGattStatus(it) }
        val suffix = buildString {
            if (status != null) append(": ").append(status.toString())
            if (code != null) append(" (gattStatus=").append(code).append(")")
            if (category != null) append(" [category=").append(category).append("]")
            if (code == AndroidGattStatus.ERROR_133) {
                append(" — bond/MTU/timing error; consider clearing the OS bond cache")
            }
        }
        return MeshtasticException.Transport("BLE peripheral disconnected$suffix")
    }

    internal companion object {
        private const val START1: Byte = WireFraming.MAGIC_0
        private const val START2: Byte = WireFraming.MAGIC_1

        /** Max protobuf size for ToRadio/FromRadio (`mesh.proto MAX_TO_FROM_RADIO_SIZE`). */
        internal const val MAX_TO_FROM_RADIO_SIZE: Int = 512

        private const val BOND_WARMUP_TIMEOUT_MS: Long = 120_000L
        private const val BOND_RETRY_LIMIT: Int = 1
        private const val BOND_RETRY_BACKOFF_MS: Long = 2_000L

        private const val LOG_BUFFER_CAPACITY: Int = 64

        internal fun decodeLogRecord(payload: ByteArray): LogRecord? = try {
            LogRecord.ADAPTER.decode(payload)
        } catch (_: okio.IOException) {
            null
        }

        /**
         * Bound on one direct connect attempt, the same window the desktop factory scans for an
         * address (`DESKTOP_SCAN_TIMEOUT`). A stalled attempt fails into [connectWithRetry].
         */
        internal const val DIRECT_CONNECT_TIMEOUT_MS: Long = 15_000L
        internal const val AUTO_CONNECT_TIMEOUT_MS: Long = 60_000L
        private const val AUTO_CONNECT_SETTLE_MS: Long = 1_000L

        /**
         * Pause between the refresh disconnect and the rediscovery connect, for the firmware to
         * release its GATT session. Meshtastic-Android's `BleReconnectPolicy.DEFAULT_SETTLE_DELAY`
         * (3 s) records 1.5 s failing 3-4 of 5 handshakes mid-drain, and its refresh reconnect reuses it.
         */
        private const val GATT_REFRESH_SETTLE_MS: Long = 3_000L

        /**
         * How long a link must stay up to end a failure streak: Meshtastic-Android's
         * `BleReconnectPolicy.DEFAULT_MIN_STABLE_CONNECTION`.
         */
        internal const val LINK_STABLE_MS: Long = 5_000L

        /** Total connect attempts (1 initial + N-1 retries) for transient GATT errors. */
        internal const val GATT_RETRY_ATTEMPTS: Int = 3

        /** GATT statuses indicating encryption/auth required (triggers bonding flow). */
        private fun isAuthRequiredStatus(status: Int): Boolean = status == 5 || status == 15 || status == 137

        /** Prepend synthetic 4-byte stream-framing header for engine compatibility. */
        internal fun prependFraming(payload: ByteArray): ByteString {
            val out = ByteArray(4 + payload.size)
            out[0] = START1
            out[1] = START2
            out[2] = (payload.size shr 8).toByte()
            out[3] = (payload.size and 0xFF).toByte()
            payload.copyInto(out, destinationOffset = 4)
            return out.toByteString()
        }
    }
}
