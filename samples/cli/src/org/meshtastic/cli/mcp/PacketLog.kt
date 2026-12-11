/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.mcp

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.meshtastic.cli.internal.parseNodeNum
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.PortNum
import org.meshtastic.sdk.NodeId

/**
 * A session's inbound packets, newest last, numbered on from [after] so a reader can page with `since`. Numbering
 * carries across sessions, so a cursor from an earlier one still reads this one's packets.
 */
internal class PacketLog(private val capacity: Int = CAPACITY, after: Long = 0) {
    class Entry(val seq: Long, val packet: MeshPacket)

    /** [dropped] counts the packets after the read's `since` that the log no longer holds, before filtering. */
    class Page(val entries: List<Entry>, val nextSince: Long, val dropped: Long)

    private val entries = ArrayDeque<Entry>()
    private var latest = after

    /** The number of the newest packet, or [after] when there is none. */
    val newest: Long
        @Synchronized get() = latest

    @Synchronized
    fun add(packet: MeshPacket) {
        latest += 1
        entries.addLast(Entry(latest, packet))
        if (entries.size > capacity) entries.removeFirst()
    }

    /** Up to [limit] packets after [since] that pass [filter], oldest first. */
    @Synchronized
    fun read(since: Long, limit: Int, filter: (MeshPacket) -> Boolean): Page {
        // A cursor past the newest packet comes from an earlier `cli mcp` process; everything held here is new to it.
        val from = if (since > latest) 0L else since
        val oldest = entries.firstOrNull()?.seq ?: (latest + 1)
        val dropped = (oldest - 1 - from).coerceAtLeast(0)
        val page = mutableListOf<Entry>()
        for (entry in entries) {
            if (entry.seq <= from || !filter(entry.packet)) continue
            page += entry
            if (page.size == limit) return Page(page, entry.seq, dropped)
        }
        // Everything up to the newest packet was read or filtered out, so the next read starts after it.
        return Page(page, latest, dropped)
    }

    companion object {
        const val CAPACITY = 500
    }
}

private const val DEFAULT_LIMIT = 50

/** The `packets` tool: one page of [log], filtered by the call's `portnum` and `from`. */
internal fun readPackets(log: PacketLog, args: Args): JsonObject {
    val since = (args.long("since") ?: 0L).coerceAtLeast(0)
    val limit = (args.int("limit") ?: DEFAULT_LIMIT).coerceIn(1, PacketLog.CAPACITY)
    val port = args.string("portnum")?.let { name ->
        PortNum.entries.firstOrNull { it.name == name } ?: toolError("unknown portnum '$name'")
    }
    val from = args.string("from")?.let { parseNodeNum(it) ?: toolError("malformed node '$it'") }
    val page = log.read(since, limit) { p ->
        (port == null || p.decoded?.portnum == port) && (from == null || p.from == from)
    }
    return buildJsonObject {
        putJsonArray("packets") {
            for (entry in page.entries) {
                addJsonObject {
                    put("seq", entry.seq)
                    put("from", NodeId(entry.packet.from).toString())
                    put("to", NodeId(entry.packet.to).toString())
                    put("packet", ProtoPaths.toJson(entry.packet))
                }
            }
        }
        put("next_since", page.nextSince)
        put("dropped", page.dropped)
    }
}
