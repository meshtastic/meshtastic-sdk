/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.internal

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.meshtastic.cli.capturingStdout
import org.meshtastic.proto.User
import kotlin.test.Test
import kotlin.test.assertEquals

class OutputTest {
    @Test
    fun `an envelope stays one line when a name holds a Unicode line separator`() {
        val name = "a\u2028b\u2029c\u0085d"
        val user = User.Builder().long_name(name).build()
        val (_, stdout) = capturingStdout { Output(json = true).emitRaw("node", ProtoJson.toJson(user)) }
        // Python's str.splitlines, which the mcp bridge reads envelopes with, also breaks on these three.
        val lines = stdout.split('\n', '\r', '\u0085', '\u2028', '\u2029').filter { it.isNotBlank() }
        assertEquals(1, lines.size)
        val data = Json.parseToJsonElement(lines.single()).jsonObject.getValue("data").jsonObject
        assertEquals(name, data.getValue("longName").jsonPrimitive.content)
    }
}
