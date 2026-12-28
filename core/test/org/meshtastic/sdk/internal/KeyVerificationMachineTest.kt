/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.internal

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.meshtastic.sdk.AdminResult
import org.meshtastic.sdk.KeyVerificationPrompt
import org.meshtastic.sdk.KeyVerificationState
import org.meshtastic.sdk.NodeId
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/** Orders of events that a whole client under virtual time never produces. */
@OptIn(ExperimentalCoroutinesApi::class)
class KeyVerificationMachineTest {

    @Test
    fun aTimeoutQueuedBehindTheNextStepDoesNotEndIt() = runTest {
        val host = Host(backgroundScope)
        host.machine.onReady()
        host.machine.onPrompt(KeyVerificationPrompt.ShowSecurityNumber(1, "Peer", 7))
        advanceTimeBy(56.seconds)

        host.machine.onPrompt(KeyVerificationPrompt.ConfirmVerification(1, "Peer", false, CODE))
        host.runInbox()

        assertIs<KeyVerificationState.Compare>(host.machine.state.value)
    }

    @Test
    fun aResultClosedJustAsTheRadioReconnectsStaysClosed() = runTest {
        val host = Host(backgroundScope)
        host.machine.onReady()
        host.machine.onPrompt(KeyVerificationPrompt.ShowSecurityNumber(1, "Peer", 7))
        host.machine.reset()
        assertIs<KeyVerificationState.Finished>(host.machine.state.value)

        host.whenRefusingPost = { host.machine.onReady() }
        host.machine.dismiss()
        host.machine.onPrompt(KeyVerificationPrompt.ShowSecurityNumber(2, "Peer", 8))

        assertIs<KeyVerificationState.ShowNumber>(host.machine.state.value)
    }

    private class Host(override val scope: CoroutineScope) : KeyVerificationHost {
        val machine = KeyVerificationMachine(this, Clock.System).also { it.send = { AdminResult.Success(Unit) } }
        private val inbox = ArrayDeque<() -> Unit>()
        var whenRefusingPost: () -> Unit = {}

        fun runInbox() {
            while (inbox.isNotEmpty()) inbox.removeFirst()()
        }

        override val nodeNum = 1
        override val supported = true
        override fun post(step: () -> Unit): Boolean {
            whenRefusingPost()
            return false
        }
        override fun postAlways(step: () -> Unit) {
            inbox += step
        }
        override fun refreshNodes() = Unit
        override fun isUnverified(node: NodeId) = true
        override fun markVerified(node: NodeId) = Unit
    }

    private companion object {
        const val CODE = "abcd efgh"
    }
}
