/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk

import okio.ByteString.Companion.toByteString
import org.meshtastic.proto.ChannelSet
import org.meshtastic.proto.ChannelSettings
import org.meshtastic.proto.Config.LoRaConfig
import org.meshtastic.proto.SharedContact
import org.meshtastic.proto.User
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Expected values are the Meshtastic Android app's: `ChannelSetUrlTest` and `ToSharedContactTest`'s
 * sibling `SharedContactTest` (androidDeviceTest) in `core/model`.
 */
class MeshtasticUrlTest {
    private fun channel(url: String): ChannelSet =
        (MeshtasticUrl.parseChannelSet(url) as MeshtasticUrlResult.Success).value

    private fun channelFailure(url: String): MeshtasticUrlFailure =
        (MeshtasticUrl.parseChannelSet(url) as MeshtasticUrlResult.Failure).reason

    private fun contactFailure(url: String): MeshtasticUrlFailure =
        (MeshtasticUrl.parseSharedContact(url) as MeshtasticUrlResult.Failure).reason

    private fun assertReplace(set: ChannelSet) {
        assertEquals(1, set.settings.size)
        assertEquals(0x01.toByte(), set.settings[0].psk.toByteArray().single())
        assertEquals(3, assertNotNull(set.lora_config).hop_limit)
    }

    // ChannelSetUrlTest: host and path match case insensitively, www host, short and legacy paths
    @Test fun hostAndPathMatchCaseInsensitively() {
        for (url in listOf("HTTPS://MESHTASTIC.ORG/E/#$PAYLOAD", "HTTPS://mEsHtAsTiC.OrG/e/#$PAYLOAD")) {
            assertReplace(channel(url))
        }
    }

    @Test fun wwwHostAndShortOrLegacyPathsAreAccepted() {
        for (url in listOf(
            "https://www.meshtastic.org/e/#$PAYLOAD",
            "https://meshtastic.org/e#$PAYLOAD",
            "https://meshtastic.org/channel/e/#$PAYLOAD",
        )) {
            assertReplace(channel(url))
        }
    }

    // ChannelSetUrlTest: a channel set on another host or path is rejected
    @Test fun wrongHostIsRejected() {
        assertEquals(MeshtasticUrlFailure.WrongHost, channelFailure("https://example.com/e/#$PAYLOAD"))
        assertEquals(MeshtasticUrlFailure.WrongHost, channelFailure("https://meshtastic.org.evil.com/e/#$PAYLOAD"))
        assertEquals(MeshtasticUrlFailure.WrongHost, channelFailure("meshtastic.org/e/#$PAYLOAD"))
    }

    @Test fun wrongPathIsRejected() {
        assertEquals(MeshtasticUrlFailure.WrongPath, channelFailure("https://meshtastic.org/v/#$PAYLOAD"))
    }

    // ChannelSetUrlTest: a link without a channel set is rejected
    @Test fun emptyOrMissingFragmentIsRejected() {
        for (url in listOf(
            "https://meshtastic.org/e/",
            "https://meshtastic.org/e/#",
            "https://meshtastic.org/e/#?add=true",
        )) {
            assertEquals(MeshtasticUrlFailure.MissingPayload, channelFailure(url), url)
        }
    }

    // ChannelSetUrlTest: a fragment that is not base64 / base64 that is not a channel set
    @Test fun badPayloadIsRejected() {
        assertEquals(MeshtasticUrlFailure.InvalidBase64, channelFailure("https://meshtastic.org/e/#!!!!"))
        // 0x0A 0xFF: field 1 claims 255 bytes and none follow
        assertIs<MeshtasticUrlFailure.InvalidProto>(channelFailure("https://meshtastic.org/e/#Cv8="))
    }

    // ChannelSetUrlTest: add parameter in the fragment, in the query, and beside other parameters
    @Test fun addInTheFragmentDropsLoraConfig() {
        for (url in listOf("$REPLACE?add=true", "$REPLACE?source=ios&add=true")) {
            val set = channel(url)
            assertEquals(1, set.settings.size, url)
            assertNull(set.lora_config, url)
        }
    }

    @Test fun addInTheQueryDropsLoraConfig() {
        assertNull(channel("https://meshtastic.org/e/?add=true#$PAYLOAD").lora_config)
    }

    @Test fun addFalseKeepsLoraConfig() {
        assertNotNull(channel("$REPLACE?add=false").lora_config)
        assertNotNull(channel("https://meshtastic.org/e/?add=false#$PAYLOAD").lora_config)
    }

    // android.net.Uri semantics the app relies on: the fragment is percent-decoded, `+` stays literal
    @Test fun percentEncodedFragmentIsDecoded() {
        assertReplace(channel("https://meshtastic.org/e/#CgMSAQESBggBQANIAQ%3D%3D"))
        assertNull(channel("https://meshtastic.org/e/#$PAYLOAD%3Fadd%3Dtrue").lora_config)
    }

    // Path segments are percent-decoded after splitting on a literal slash
    @Test fun percentEncodedPathSegmentsAreDecoded() {
        assertReplace(channel("https://meshtastic.org/%65/#$PAYLOAD"))
        assertEquals(MeshtasticUrlFailure.WrongPath, channelFailure("https://meshtastic.org/x%2Fe/#$PAYLOAD"))
        val url = SharedContactUrl.encode(SharedContact.Builder().also { it.node_num = 1 }.build())
        assertTrue(MeshtasticUrl.parseSharedContact(url.replace("/v/", "/%76/")) is MeshtasticUrlResult.Success)
    }

    // The selected add value is percent-decoded before the false/0 comparison
    @Test fun percentEncodedAddQueryValueIsDecoded() {
        assertNotNull(channel("https://meshtastic.org/e/?add=%30#$PAYLOAD").lora_config)
        assertNull(channel("https://meshtastic.org/e/?add=%74rue#$PAYLOAD").lora_config)
    }

    // ChannelSetUrlTest: all supported channel counts preserve settings for replace and add
    @Test fun allChannelCountsPreserveSettingsForReplaceAndAdd() {
        for (count in 1..8) {
            val original = channelSet(count)
            val encoded = ChannelUrl.encode(original).substringAfter('#')
            val replace = channel("https://meshtastic.org/e/#$encoded")
            val add = channel("https://meshtastic.org/e/?add=true#$encoded")
            assertEquals(original.settings, replace.settings, "$count replace settings")
            assertEquals(original.lora_config, replace.lora_config, "$count replace lora")
            assertEquals(original.settings, add.settings, "$count add settings")
            assertNull(add.lora_config, "$count add must not retune")
        }
    }

    // SharedContactTest (androidDeviceTest)
    @Test fun sharedContactRoundTripsOnWwwAndLongPath() {
        val original = SharedContact.Builder().also { wb ->
            wb.user = User.Builder().also { wb ->
                wb.long_name = "Suzume"
                wb.short_name = "SZ"
            }.build()
            wb.node_num = 12345
        }.build()
        val url = SharedContactUrl.encode(original)
        for (variant in listOf(
            url,
            url.replace("meshtastic.org", "www.meshtastic.org"),
            url.replace("/v/", "/contact/v/"),
        )) {
            val parsed = (MeshtasticUrl.parseSharedContact(variant) as MeshtasticUrlResult.Success).value
            assertEquals(original, parsed, variant)
        }
    }

    @Test fun sharedContactRejections() {
        val url = SharedContactUrl.encode(SharedContact.Builder().also { it.node_num = 1 }.build())
        assertEquals(MeshtasticUrlFailure.WrongHost, contactFailure(url.replace("meshtastic.org", "example.com")))
        assertEquals(MeshtasticUrlFailure.WrongPath, contactFailure(url.replace("/v/", "/wrong/")))
        assertEquals(MeshtasticUrlFailure.MissingPayload, contactFailure("https://meshtastic.org/v/"))
        assertEquals(MeshtasticUrlFailure.InvalidBase64, contactFailure("https://meshtastic.org/v/#InvalidBase64!!!!"))
        // tag 0 is invalid protobuf
        assertIs<MeshtasticUrlFailure.InvalidProto>(contactFailure("https://meshtastic.org/v/#AA=="))
    }

    @Test fun existingLenientParseIsUnchanged() {
        assertTrue(ChannelUrl.parse("https://example.com/x#$PAYLOAD") != null)
    }

    private fun channelSet(count: Int): ChannelSet = ChannelSet.Builder().also { wb ->
        wb.settings = (0 until count).map { i ->
            ChannelSettings.Builder().also { s ->
                s.name = "Conference-$i"
                s.psk = byteArrayOf(i.toByte(), (i + 16).toByte()).toByteString()
            }.build()
        }
        wb.lora_config = LoRaConfig.Builder().also { l ->
            l.use_preset = true
            l.modem_preset = LoRaConfig.ModemPreset.LONG_FAST
            l.region = LoRaConfig.RegionCode.US
            l.hop_limit = 5
            l.channel_num = 13
            l.tx_enabled = true
        }.build()
    }.build()

    private companion object {
        /** Default LongFast channel: use_preset, hop limit 3, TX on (from the app's ChannelSetUrlTest). */
        const val PAYLOAD = "CgMSAQESBggBQANIAQ"
        const val REPLACE = "https://meshtastic.org/e/#$PAYLOAD"
    }
}
