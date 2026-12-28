/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.toByteString
import org.meshtastic.proto.AdminMessage
import org.meshtastic.proto.ClientNotification
import org.meshtastic.proto.ClientNotification.NotificationType
import org.meshtastic.proto.Data
import org.meshtastic.proto.DeviceMetadata
import org.meshtastic.proto.FromRadio
import org.meshtastic.proto.KeyVerification
import org.meshtastic.proto.KeyVerificationAdmin
import org.meshtastic.proto.KeyVerificationAdmin.MessageType
import org.meshtastic.proto.KeyVerificationFinal
import org.meshtastic.proto.KeyVerificationNumberInform
import org.meshtastic.proto.KeyVerificationNumberRequest
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.MyNodeInfo
import org.meshtastic.proto.NodeInfo
import org.meshtastic.proto.PortNum
import org.meshtastic.proto.Routing
import org.meshtastic.proto.ToRadio
import org.meshtastic.sdk.testing.FakeRadioTransport
import org.meshtastic.sdk.testing.toFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** [KeyVerifier] against a radio that answers in the order firmware 2.8.4 does. */
@OptIn(ExperimentalCoroutinesApi::class)
class KeyVerifierTest {

    @Test
    fun theSideThatStartsReachesVerifiedOnceTheRadioListsThePeer() = verification {
        assertTrue(verifier.start(PEER))
        runCurrent()
        assertEquals(KeyVerificationState.WaitingForPeer(KeyVerificationPeer(PEER, null)), verifier.state.value)
        assertEquals(listOf(MessageType.DO_NOT_VERIFY, MessageType.INITIATE_VERIFICATION), radio.steps())
        assertEquals(PEER.raw, radio.requests.last().remote_nodenum)

        radio.promptForNumber()
        val entering = assertIs<KeyVerificationState.EnterNumber>(verifier.state.value)
        assertEquals(KeyVerificationPeer(PEER, "Peer"), entering.peer)

        radio.onRequest = { radio.finalPrompt(isSender = true) }
        verifier.submitNumber(entering, 7)
        runCurrent()
        assertEquals(7, radio.requests.last().security_number)
        assertEquals(NONCE, radio.requests.last().nonce)
        val compare = assertIs<KeyVerificationState.Compare>(verifier.state.value)
        assertEquals(CODE, compare.code)

        radio.onRequest = { radio.verified = true }
        verifier.confirm(compare, matches = true)
        runCurrent()
        assertEquals(MessageType.DO_VERIFY, radio.steps().last())
        assertEquals(KeyVerificationOutcome.Verified, outcome())
        assertEquals(true, client.nodeSnapshot()[PEER]?.is_key_manually_verified)
    }

    // processSecurityNumber logs "Hash2 did not match" and returns; the admin message is acked either way.
    @Test
    fun anAckWithNoCodeMeansTheNumberWasWrongAndAnotherCanBeTried() = verification {
        val entering = enterNumber()
        verifier.submitNumber(entering, 111_111)
        runCurrent()
        val again = assertIs<KeyVerificationState.EnterNumber>(verifier.state.value)
        assertEquals(NumberCheck.Wrong, again.check)

        radio.onRequest = { radio.finalPrompt(isSender = true) }
        verifier.submitNumber(again, 222_222)
        runCurrent()
        assertIs<KeyVerificationState.Compare>(verifier.state.value)
    }

    @Test
    fun anAckedConfirmationTheRadioDidNotRecordIsNotReportedAsVerified() = verification {
        verifier.confirm(compare(), matches = true)
        runCurrent()
        assertEquals(KeyVerificationOutcome.NotSaved, outcome())
    }

    @Test
    fun differentCodesNeverAskTheRadioToVerify() = verification {
        verifier.confirm(compare(), matches = false)
        runCurrent()
        assertEquals(KeyVerificationOutcome.CodesDiffer, outcome())
        assertEquals(MessageType.DO_NOT_VERIFY, radio.steps().last())
        assertFalse(MessageType.DO_VERIFY in radio.steps())
    }

    @Test
    fun anIncomingSessionShowsAPaddedNumberAndTakesThePeerFromTheRequestPacket() = verification {
        radio.informNumber(number = 1_042)
        val shown = assertIs<KeyVerificationState.ShowNumber>(verifier.state.value)
        assertEquals("001 042", shown.formattedNumber)
        assertEquals(KeyVerificationPeer(null, "Peer"), shown.peer)

        radio.requestFrom(PEER)
        assertEquals(PEER, assertIs<KeyVerificationState.ShowNumber>(verifier.state.value).peer.node)
    }

    @Test
    fun twoNodesClaimingOneSessionLeaveThePeerUnknown() = verification {
        radio.informNumber()
        radio.requestFrom(PEER)
        radio.requestFrom(OTHER)
        radio.requestFrom(PEER)
        assertEquals(null, assertIs<KeyVerificationState.ShowNumber>(verifier.state.value).peer.node)
    }

    // A first request to a node whose key the radio lacks goes out on the channel key, nonce readable by all.
    @Test
    fun anotherNodeCannotTakeThePlaceOfThePeerThisSideChose() = verification {
        enterNumber()
        radio.requestFrom(OTHER)
        assertEquals(PEER, assertIs<KeyVerificationState.EnterNumber>(verifier.state.value).peer.node)
    }

    @Test
    fun aNodeThatTurnsUpAfterThePromptIsNotTakenForThePeer() = verification {
        radio.informNumber()
        now += 11.seconds
        radio.requestFrom(OTHER)
        assertEquals(null, assertIs<KeyVerificationState.ShowNumber>(verifier.state.value).peer.node)
    }

    @Test
    fun aSecondClaimantWhileTheAnswerIsCheckedDoesNotLeaveItSaving() = verification {
        val current = compare()
        radio.onRefresh = { radio.requestFrom(OTHER) }
        verifier.confirm(current, matches = true)
        runCurrent()
        assertEquals(KeyVerificationOutcome.Unconfirmed, outcome())
    }

    // The radio's screen can start one too, and its prompt for the number names no node.
    @Test
    fun aSessionTheRadioStartedTakesNoPeerFromTheMesh() = verification {
        radio.promptForNumber()
        radio.requestFrom(OTHER)
        assertEquals(null, assertIs<KeyVerificationState.EnterNumber>(verifier.state.value).peer.node)
    }

    // The banner on the radio's screen commits the key without a notification.
    @Test
    fun acceptingOnTheRadiosScreenIsReportedOnceTheCodeGoesUnanswered() = verification {
        compare()
        // As late as the radio allows: just before the cancel.
        radio.onRequest = { radio.verified = true }
        advanceTimeBy(56.seconds)
        assertEquals(KeyVerificationOutcome.Verified, outcome())
    }

    @Test
    fun anEarlierVerificationDoesNotAnswerForOneThatTimedOut() = verification {
        radio.verified = true
        verifier.confirm(compare(), matches = true)
        runCurrent()
        verifier.dismiss()
        runCurrent()
        assertEquals(PEER, compare(nonce = NONCE + 1).peer.node)
        advanceTimeBy(56.seconds)
        assertEquals(KeyVerificationOutcome.TimedOut, outcome())
    }

    @Test
    fun aRequestArrivingWhileTheAnswerIsSavedLeavesTheAnswerReported() = verification {
        val current = compare()
        radio.onRequest = { radio.informNumber(nonce = NONCE + 1) }
        verifier.confirm(current, matches = true)
        runCurrent()
        assertEquals(KeyVerificationOutcome.Unconfirmed, outcome())
    }

    @Test
    fun startingFromAnUnreadResultIsNotBlockedByARequestBehindIt() = verification {
        verifier.confirm(compare(), matches = false)
        runCurrent()
        radio.informNumber(nonce = NONCE + 1)
        verifier.start(PEER)
        runCurrent()
        assertIs<KeyVerificationState.WaitingForPeer>(verifier.state.value)
    }

    @Test
    fun dismissingCancelsOnTheRadioAndIgnoresPromptsStillOnTheirWay() = verification {
        enterNumber()
        verifier.dismiss()
        runCurrent()
        assertEquals(KeyVerificationState.Idle, verifier.state.value)
        assertEquals(MessageType.DO_NOT_VERIFY, radio.steps().last())
        radio.finalPrompt(isSender = true)
        assertEquals(KeyVerificationState.Idle, verifier.state.value)
    }

    @Test
    fun aNumberRequestCrossingTheCancelIsIgnored() = verification {
        verifier.start(PEER)
        runCurrent()
        radio.onRequest = { radio.promptForNumber() }
        verifier.dismiss()
        runCurrent()
        assertEquals(KeyVerificationState.Idle, verifier.state.value)
    }

    @Test
    fun aSilentPeerEndsTheSessionBeforeTheRadioGivesUp() = verification {
        verifier.start(PEER)
        advanceTimeBy(54.seconds)
        assertIs<KeyVerificationState.WaitingForPeer>(verifier.state.value)
        advanceTimeBy(2.seconds)
        assertEquals(KeyVerificationOutcome.NoAnswer, outcome())
        assertEquals(MessageType.DO_NOT_VERIFY, radio.steps().last())
    }

    @Test
    fun wrongNumbersCannotHoldASessionPastThreeMinutes() = verification {
        enterNumber()
        repeat(3) {
            advanceTimeBy(50.seconds)
            verifier.submitNumber(assertIs(verifier.state.value), 111_111)
            runCurrent()
        }
        advanceTimeBy(31.seconds)
        assertEquals(KeyVerificationOutcome.TimedOut, outcome())
    }

    // callModules answers a request no module took with NO_RESPONSE. A request sealed to the peer's key comes
    // back to the client as a packet it cannot read.
    @Test
    fun aRefusalOfTheRadiosSealedRequestEndsTheWait() = verification {
        verifier.start(PEER)
        runCurrent()
        val sealed = MeshPacket.Builder().from(SELF).to(PEER.raw).id(REQUEST).encrypted(ByteArray(8).toByteString())
        radio.packet(sealed.build())
        radio.injectRoutingError(REQUEST, Routing.Error.NO_RESPONSE, fromNode = PEER.raw)
        runCurrent()
        assertEquals(KeyVerificationOutcome.PeerRefused(Routing.Error.NO_RESPONSE), outcome())
        assertEquals(MessageType.DO_NOT_VERIFY, radio.steps().last())
    }

    @Test
    fun aLicensedRadioEndsTheWait() = verification {
        radio.onRequest = {
            if (it.message_type == MessageType.INITIATE_VERIFICATION) {
                radio.notify(NotificationType.KEY_VERIFICATION_LICENSED_UNAVAILABLE)
            }
        }
        verifier.start(PEER)
        runCurrent()
        assertEquals(KeyVerificationOutcome.LicensedRadio, outcome())
    }

    @Test
    fun aRadioThatSendsNoCodeIsNotOfferedForComparison() = verification {
        radio.informNumber()
        radio.finalPrompt(isSender = false, code = "")
        assertEquals(KeyVerificationOutcome.NoCode, outcome())
        assertEquals(MessageType.DO_NOT_VERIFY, radio.steps().last())
    }

    @Test
    fun losingTheRadioEndsTheSession() = verification {
        enterNumber()
        client.disconnect()
        assertEquals(KeyVerificationOutcome.Disconnected, outcome())
    }

    @Test
    fun aNewRequestWaitsBehindAnUnreadResult() = verification {
        verifier.confirm(compare(), matches = false)
        runCurrent()
        radio.informNumber(nonce = NONCE + 1)
        assertEquals(KeyVerificationOutcome.CodesDiffer, outcome())
        verifier.dismiss()
        runCurrent()
        assertEquals(NONCE + 1, assertIs<KeyVerificationState.ShowNumber>(verifier.state.value).nonce)
        assertEquals(1, radio.steps().count { it == MessageType.DO_NOT_VERIFY }, "the waiting request is not canceled")
    }

    @Test
    fun anAnswerForAReplacedSessionDoesNotReachTheNewOne() = verification {
        val old = compare()
        radio.finalPrompt(isSender = false, nonce = NONCE + 1)
        verifier.confirm(old, matches = true)
        runCurrent()
        assertFalse(MessageType.DO_VERIFY in radio.steps())
        assertEquals(NONCE + 1, assertIs<KeyVerificationState.Compare>(verifier.state.value).nonce)
    }

    @Test
    fun aRequestTheRadioHeldForHoursIsNotShown() = verification {
        radio.informNumber()
        radio.requestFrom(PEER, heardAt = NOW - 4.minutes)
        assertEquals(KeyVerificationState.Idle, verifier.state.value)
    }

    // v2.8.3 leaves verification_characters empty and puts the responder's code only in the notification's text.
    @Test
    fun firmwareBeforeTheCodeIsLeftToItsOwnScreen() = verification(firmware = "2.8.3.65961e2") {
        radio.informNumber()
        radio.finalPrompt(isSender = false, code = "")
        assertEquals(KeyVerificationState.Idle, verifier.state.value)
        assertFalse(verifier.start(PEER))
        assertEquals(emptyList(), radio.steps())
    }

    // The flag the radio lists may be from an earlier session, and nothing read on connecting says otherwise.
    @Test
    fun withoutANodeListAnUnansweredCodeIsNotReportedAsVerified() = verification(skipNodeDb = true) {
        radio.verified = true
        compare()
        advanceTimeBy(56.seconds)
        assertEquals(KeyVerificationOutcome.TimedOut, outcome())
    }

    @Test
    fun aRequestThatArrivesWhileConnectingIsShownOnceReady() = verification(
        whileConnecting = {
            notify(NotificationType.KEY_VERIFICATION_NUMBER_INFORM) {
                it.key_verification_number_inform = KeyVerificationNumberInform.Builder()
                    .nonce(NONCE).remote_longname("Peer").security_number(1).build()
            }
        },
    ) {
        assertIs<KeyVerificationState.ShowNumber>(verifier.state.value)
    }

    private inner class Rig(val scope: TestScope, val radio: ScriptedRadio, val client: RadioClient) {
        val verifier = client.keyVerifier

        fun runCurrent() = scope.runCurrent()

        fun advanceTimeBy(time: kotlin.time.Duration) {
            scope.advanceTimeBy(time)
            scope.runCurrent()
        }

        fun outcome() = assertIs<KeyVerificationState.Finished>(verifier.state.value).outcome

        fun enterNumber(): KeyVerificationState.EnterNumber {
            verifier.start(PEER)
            runCurrent()
            radio.promptForNumber()
            return assertIs(verifier.state.value)
        }

        /** A session the peer started, which adds no request of this side's to [ScriptedRadio.requests]. */
        fun compare(nonce: Long = NONCE): KeyVerificationState.Compare {
            radio.informNumber(nonce = nonce)
            radio.requestFrom(PEER, nonce = nonce)
            radio.finalPrompt(isSender = false, nonce = nonce)
            return assertIs(verifier.state.value)
        }

        fun ScriptedRadio.promptForNumber() = notify(NotificationType.KEY_VERIFICATION_NUMBER_REQUEST) {
            it.key_verification_number_request =
                KeyVerificationNumberRequest.Builder().nonce(NONCE).remote_longname("Peer").build()
        }.also { runCurrent() }

        fun ScriptedRadio.informNumber(number: Int = 123_456, nonce: Long = NONCE) =
            notify(NotificationType.KEY_VERIFICATION_NUMBER_INFORM) {
                it.key_verification_number_inform = KeyVerificationNumberInform.Builder()
                    .nonce(nonce).remote_longname("Peer").security_number(number).build()
            }.also { runCurrent() }

        fun ScriptedRadio.finalPrompt(isSender: Boolean, code: String = CODE, nonce: Long = NONCE) =
            notify(NotificationType.KEY_VERIFICATION_FINAL_INCOMING) {
                it.key_verification_final = KeyVerificationFinal.Builder()
                    .nonce(nonce).remote_longname("Peer").isSender(isSender).verification_characters(code).build()
            }.also { runCurrent() }

        fun ScriptedRadio.requestFrom(node: NodeId, heardAt: Instant? = null, nonce: Long = NONCE) {
            val message = KeyVerification.Builder().nonce(nonce).hash1(ByteArray(32).toByteString()).build()
            packet(
                MeshPacket.Builder().from(node.raw).to(SELF).id(node.raw + nonce.toInt())
                    .rx_time(heardAt?.epochSeconds?.toInt() ?: 0)
                    .decoded(
                        Data.Builder().portnum(PortNum.KEY_VERIFICATION_APP).want_response(true)
                            .payload(KeyVerification.ADAPTER.encode(message).toByteString()).build(),
                    ).build(),
            )
            runCurrent()
        }
    }

    private var now = NOW

    private fun verification(
        firmware: String = "2.8.4.518d1da",
        skipNodeDb: Boolean = false,
        whileConnecting: ScriptedRadio.() -> Unit = {},
        block: suspend Rig.() -> Unit,
    ) = runTest {
        val radio = ScriptedRadio(firmware)
        radio.listsRead = if (skipNodeDb) 1 else 0
        radio.whileConnecting = whileConnecting
        val client = RadioClient.Builder()
            .transport(radio)
            .storage(InMemoryStorageProvider())
            .coroutineContext(backgroundScope.coroutineContext)
            .clock(object : Clock {
                override fun now() = now
            })
            .autoSyncTimeOnConnect(false)
            .also { if (skipNodeDb) it.skipNodeDb() }
            .build()
        client.connect()
        runCurrent()
        Rig(this, radio, client).block()
        client.disconnect()
    }

    /**
     * Acks every key verification request, with whatever [onRequest] raises delivered first, as PhoneAPI hands
     * over notifications before packets.
     */
    private class ScriptedRadio(
        private val firmware: String,
        private val fake: FakeRadioTransport = FakeRadioTransport(
            TransportIdentity("fake:key-verifier"),
            autoHandshake = true,
            nodeNum = SELF,
        ),
    ) : RadioTransport by fake {
        val requests = mutableListOf<KeyVerificationAdmin>()
        var onRequest: (KeyVerificationAdmin) -> Unit = {}
        var onRefresh: () -> Unit = {}
        var verified = false
        var whileConnecting: ScriptedRadio.() -> Unit = {}
        var listsRead = 0

        fun steps() = requests.map { it.message_type }

        override suspend fun send(frame: Frame) {
            val sent = ToRadio.ADAPTER.decode(frame.bytes.substring(FRAME_HEADER))
            if (sent.want_config_id == CONFIG_ONLY) return sendConfig()
            if (sent.want_config_id == NODES_ONLY && listsRead++ > 0) return refreshNodes()
            if (sent.want_config_id == NODES_ONLY) whileConnecting()
            fake.send(frame)
            val packet = sent.packet ?: return
            val admin = packet.decoded?.takeIf { it.portnum == PortNum.ADMIN_APP } ?: return
            val request = AdminMessage.ADAPTER.decode(admin.payload).key_verification ?: return
            requests += request
            onRequest(request)
            fake.injectRoutingAck(packet.id)
        }

        private fun sendConfig() {
            val metadata = DeviceMetadata.Builder().firmware_version(firmware).build()
            fake.injectFrame(
                FromRadio.Builder().my_info(MyNodeInfo.Builder().my_node_num(SELF).build()).build().toFrame(),
            )
            fake.injectFrame(FromRadio.Builder().metadata(metadata).build().toFrame())
            fake.injectFrame(FromRadio.Builder().config_complete_id(CONFIG_ONLY).build().toFrame())
        }

        private fun refreshNodes() {
            onRefresh()
            node(NodeInfo.Builder().num(SELF).build())
            node(NodeInfo.Builder().num(PEER.raw).is_key_manually_verified(verified).build())
            fake.injectFrame(FromRadio.Builder().config_complete_id(NODES_ONLY).build().toFrame())
        }

        private fun node(info: NodeInfo) = fake.injectFrame(FromRadio.Builder().node_info(info).build().toFrame())

        fun packet(packet: MeshPacket) = fake.injectPacket(packet)

        fun injectRoutingError(id: Int, error: Routing.Error, fromNode: Int) =
            fake.injectRoutingError(id, error, fromNode)

        fun notify(type: NotificationType, fill: (ClientNotification.Builder) -> Unit = {}) = fake.injectFrame(
            FromRadio.Builder().clientNotification(ClientNotification.Builder().type(type).also(fill).build())
                .build().toFrame(),
        )
    }

    private companion object {
        const val SELF = 0x0A0A_0A0A
        val PEER = NodeId(0x0B0B_0B0B)
        val OTHER = NodeId(0x0C0C_0C0C)
        const val NONCE = 77L
        const val REQUEST = 4_242
        const val CODE = "`:MV PGZf"
        const val CONFIG_ONLY = 69_420
        const val NODES_ONLY = 69_421
        const val FRAME_HEADER = 4
        val NOW = Instant.fromEpochSeconds(1_798_000_000)
    }
}
