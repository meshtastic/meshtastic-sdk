/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.cli.cmd

import org.meshtastic.proto.Config
import org.meshtastic.proto.DeviceMetadata
import org.meshtastic.proto.MyNodeInfo
import org.meshtastic.sdk.ConfigBundle
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LogsCmdTest {
    private fun bundle(vararg configs: Config) = ConfigBundle(
        myInfo = MyNodeInfo.Builder().build(),
        metadata = DeviceMetadata.Builder().build(),
        configs = configs.toList(),
        moduleConfigs = emptyList(),
    )

    private fun security(debugLogApi: Boolean) = Config.Builder()
        .security(Config.SecurityConfig.Builder().debug_log_api_enabled(debugLogApi).build())
        .build()

    private val lora = Config.Builder().lora(Config.LoRaConfig.Builder().build()).build()

    @Test
    fun `logs stream only from a radio whose security config turns the debug log API on`() {
        assertTrue(debugLogApiEnabled(bundle(lora, security(debugLogApi = true))))
        assertFalse(debugLogApiEnabled(bundle(lora, security(debugLogApi = false))))
        assertFalse(debugLogApiEnabled(bundle(lora)))
        assertFalse(debugLogApiEnabled(null))
    }
}
