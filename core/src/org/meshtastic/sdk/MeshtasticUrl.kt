/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import okio.ByteString.Companion.decodeBase64
import org.meshtastic.proto.ChannelSet
import org.meshtastic.proto.SharedContact

/**
 * The outcome of a strict [MeshtasticUrl] parse: a decoded [Success.value] or a typed [Failure].
 *
 * @since 0.5.0
 */
public sealed interface MeshtasticUrlResult<out T> {
    /** The URL was a valid Meshtastic link and decoded to [value]. */
    public data class Success<out T>(val value: T) : MeshtasticUrlResult<T>

    /** The URL was rejected for [reason]. */
    public data class Failure(val reason: MeshtasticUrlFailure) : MeshtasticUrlResult<Nothing>
}

/**
 * Why a strict [MeshtasticUrl] parse rejected a URL.
 *
 * Future SDK versions may report new reasons through [Other] but add no new subtype, so an
 * exhaustive `when` over this interface keeps compiling; handle [Other] as the open case.
 *
 * @since 0.5.0
 */
public sealed interface MeshtasticUrlFailure {
    /** The host is missing or is not `meshtastic.org` or `www.meshtastic.org` (case-insensitive). */
    public data object WrongHost : MeshtasticUrlFailure

    /** No path segment is the expected one (`e` for a channel set, `v` for a contact; case-insensitive). */
    public data object WrongPath : MeshtasticUrlFailure

    /** The fragment is missing, blank, or holds nothing before a `?`. */
    public data object MissingPayload : MeshtasticUrlFailure

    /** The fragment payload is not base64 (standard or URL-safe alphabet, padding optional). */
    public data object InvalidBase64 : MeshtasticUrlFailure

    /** The payload decoded to bytes that are not the expected protobuf message; [reason] is the decoder's message. */
    public data class InvalidProto(val reason: String?) : MeshtasticUrlFailure

    /** A reason this SDK version does not name; [message] is for logs only. */
    public data class Other(val message: String) : MeshtasticUrlFailure
}

/**
 * Strict parsers for Meshtastic channel (`/e/`) and shared-contact (`/v/`) share links.
 *
 * Unlike [ChannelUrl.parse] and [SharedContactUrl.parse], which accept any host and path, these
 * require the host `meshtastic.org` or `www.meshtastic.org` and a path containing the `e` (or
 * `v`) segment, both case-insensitive, and a non-empty payload, and they report why a link was
 * rejected. The scheme is not checked, so `HTTPS://MESHTASTIC.ORG/E/#...` parses.
 *
 * The rules are the Meshtastic Android app's own (`ChannelSet.toChannelSet` and
 * `CommonUri.toSharedContact`), so a link either accepts here and in the app or neither. The one
 * difference is that a fragment with nothing before a `?` (`#?add=true`) is [MeshtasticUrlFailure.MissingPayload]
 * here rather than an empty message.
 *
 * @since 0.5.0
 */
public object MeshtasticUrl {
    /**
     * Parses a channel share link into a [ChannelSet].
     *
     * The payload is the fragment up to any `?`. A link is an add link when `add` is set in the
     * fragment (`#<payload>?add=true`, the form older Apple and web clients wrote) or, when the
     * fragment does not name it, in the query (`/e/?add=true#<payload>`). A fragment `add` is true
     * only for the value `true` (or no value); a query `add` is true for any value other than
     * `false` or `0`. For an add link the returned set has `lora_config` cleared, so applying it
     * merges the channels without retuning the radio; otherwise the set is returned as encoded.
     * @since 0.5.0
     */
    public fun parseChannelSet(url: String): MeshtasticUrlResult<ChannelSet> {
        val parts = splitUrl(url)
        parts.locationFailure("e")?.let { return MeshtasticUrlResult.Failure(it) }
        val result = decodePayload(parts.fragment.substringBefore('?')) { ChannelSet.ADAPTER.decode(it) }
        if (result !is MeshtasticUrlResult.Success) return result
        val isAdd = fragmentAdd(parts.fragment.substringAfter('?', "")) ?: queryAdd(parts.query)
        val set = result.value
        return MeshtasticUrlResult.Success(
            if (isAdd) set.newBuilder().also { wb -> wb.lora_config = null }.build() else set,
        )
    }

    /**
     * Parses a shared-contact link into a [SharedContact]. Anything after a `?` in the fragment is
     * ignored.
     * @since 0.5.0
     */
    public fun parseSharedContact(url: String): MeshtasticUrlResult<SharedContact> {
        val parts = splitUrl(url)
        parts.locationFailure("v")?.let { return MeshtasticUrlResult.Failure(it) }
        return decodePayload(parts.fragment.substringBefore('?')) { SharedContact.ADAPTER.decode(it) }
    }
}

private const val MESHTASTIC_HOST = "meshtastic.org"

private class UrlParts(val host: String, val segments: List<String>, val query: String, val fragment: String) {
    fun locationFailure(segment: String): MeshtasticUrlFailure? = when {
        host != MESHTASTIC_HOST && host != "www.$MESHTASTIC_HOST" -> MeshtasticUrlFailure.WrongHost
        segments.none { it.equals(segment, ignoreCase = true) } -> MeshtasticUrlFailure.WrongPath
        fragment.isBlank() -> MeshtasticUrlFailure.MissingPayload
        else -> null
    }
}

private fun splitUrl(url: String): UrlParts {
    val trimmed = url.trim()
    val hashIdx = trimmed.indexOf('#')
    val fragment = if (hashIdx < 0) "" else percentDecode(trimmed.substring(hashIdx + 1))
    val beforeFragment = if (hashIdx < 0) trimmed else trimmed.substring(0, hashIdx)
    val queryIdx = beforeFragment.indexOf('?')
    val query = if (queryIdx < 0) "" else beforeFragment.substring(queryIdx + 1)
    val beforeQuery = if (queryIdx < 0) beforeFragment else beforeFragment.substring(0, queryIdx)

    val schemeEnd = beforeQuery.indexOf("://")
    val afterScheme = when {
        schemeEnd >= 0 -> beforeQuery.substring(schemeEnd + 3)
        beforeQuery.startsWith("//") -> beforeQuery.substring(2)
        else -> return UrlParts("", emptyList(), query, fragment)
    }
    val pathIdx = afterScheme.indexOf('/')
    val authority = if (pathIdx < 0) afterScheme else afterScheme.substring(0, pathIdx)
    val path = if (pathIdx < 0) "" else afterScheme.substring(pathIdx)
    val host = authority.substringAfterLast('@').substringBefore(':').lowercase()
    return UrlParts(host, path.split('/').filter { it.isNotEmpty() }.map(::percentDecode), query, fragment)
}

private fun <T> decodePayload(payload: String, decode: (ByteArray) -> T): MeshtasticUrlResult<T> {
    if (payload.isBlank()) return MeshtasticUrlResult.Failure(MeshtasticUrlFailure.MissingPayload)
    val bytes = payload.replace('-', '+').replace('_', '/').decodeBase64()
        ?: return MeshtasticUrlResult.Failure(MeshtasticUrlFailure.InvalidBase64)
    return runCatching { decode(bytes.toByteArray()) }.fold(
        onSuccess = { MeshtasticUrlResult.Success(it) },
        onFailure = { MeshtasticUrlResult.Failure(MeshtasticUrlFailure.InvalidProto(it.message)) },
    )
}

/** The first `add` parameter of the legacy fragment query, or null when it names none. */
private fun fragmentAdd(fragmentQuery: String): Boolean? = fragmentQuery.split('&')
    .firstOrNull { it.substringBefore('=').equals("add", ignoreCase = true) }
    ?.substringAfter('=', missingDelimiterValue = "true")
    ?.equals("true", ignoreCase = true)

/** `Uri.getBooleanQueryParameter("add", false)`: false when absent, true unless the first value is `false` or `0`. */
private fun queryAdd(query: String): Boolean {
    val value = query.split('&')
        .firstOrNull { it.substringBefore('=') == "add" }
        ?.substringAfter('=', "")
        ?.let(::percentDecode)
        ?.lowercase() ?: return false
    return value != "false" && value != "0"
}

/** `%XX` decoding as UTF-8, leaving `+` and malformed escapes as written, as `Uri` does for fragments and path segments. */
private fun percentDecode(s: String): String {
    if ('%' !in s) return s
    val out = StringBuilder()
    val pending = ArrayList<Byte>()
    fun flush() {
        if (pending.isNotEmpty()) out.append(pending.toByteArray().decodeToString())
        pending.clear()
    }
    var i = 0
    while (i < s.length) {
        val hi = if (s[i] == '%') hexVal(s, i + 1) else -1
        val lo = if (hi >= 0) hexVal(s, i + 2) else -1
        if (lo >= 0) {
            pending.add(((hi shl 4) or lo).toByte())
            i += 3
        } else {
            flush()
            out.append(s[i])
            i++
        }
    }
    flush()
    return out.toString()
}

private fun hexVal(s: String, idx: Int): Int = if (idx < s.length) s[idx].digitToIntOrNull(16) ?: -1 else -1
