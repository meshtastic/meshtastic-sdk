/*
 * Meshtastic — open source mesh radio
 * Copyright © 2024-2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.internal

import org.meshtastic.proto.AdminMessage
import org.meshtastic.proto.Config
import org.meshtastic.proto.Config.BluetoothConfig
import org.meshtastic.proto.Config.DeviceConfig
import org.meshtastic.proto.Config.DisplayConfig
import org.meshtastic.proto.Config.LoRaConfig
import org.meshtastic.proto.Config.PowerConfig
import org.meshtastic.proto.DeviceUIConfig
import org.meshtastic.proto.ModuleConfig
import org.meshtastic.proto.ModuleConfig.MQTTConfig
import org.meshtastic.proto.ModuleConfig.TelemetryConfig
import kotlin.test.Test
import kotlin.test.assertEquals

class ConfigMergeTest {

    @Test
    fun mergeConfigs_replacesMatchingSection() {
        val existing = listOf(
            Config.Builder().also { wb ->
                wb.device = DeviceConfig.Builder().also { wb ->
                    wb.role = Config.DeviceConfig.Role.CLIENT
                }.build()
            }.build(),
            Config.Builder().also { wb ->
                wb.lora = LoRaConfig.Builder().also { wb ->
                    wb.region = Config.LoRaConfig.RegionCode.US
                }.build()
            }.build(),
            Config.Builder().also { wb ->
                wb.display = DisplayConfig.Builder().also { wb ->
                    wb.screen_on_secs = 30
                }.build()
            }.build(),
        )
        val written = listOf(
            Config.Builder().also { wb ->
                wb.lora = LoRaConfig.Builder().also { wb ->
                    wb.region = Config.LoRaConfig.RegionCode.EU_868
                }.build()
            }.build(),
        )
        val merged = mergeConfigs(existing, written)

        assertEquals(3, merged.size)
        // device untouched
        assertEquals(Config.DeviceConfig.Role.CLIENT, merged[0].device?.role)
        // lora replaced
        assertEquals(Config.LoRaConfig.RegionCode.EU_868, merged[1].lora?.region)
        // display untouched
        assertEquals(30, merged[2].display?.screen_on_secs)
    }

    @Test
    fun mergeConfigs_appendsNewSection() {
        val existing = listOf(
            Config.Builder().also { wb ->
                wb.device = DeviceConfig.Builder().also { wb ->
                    wb.role = Config.DeviceConfig.Role.ROUTER
                }.build()
            }.build(),
        )
        val written = listOf(
            Config.Builder().also { wb ->
                wb.bluetooth = BluetoothConfig.Builder().also { wb ->
                    wb.enabled = true
                }.build()
            }.build(),
        )
        val merged = mergeConfigs(existing, written)

        assertEquals(2, merged.size)
        assertEquals(Config.DeviceConfig.Role.ROUTER, merged[0].device?.role)
        assertEquals(true, merged[1].bluetooth?.enabled)
    }

    @Test
    fun mergeConfigs_emptyWrittenReturnsExisting() {
        val existing = listOf(
            Config.Builder().also { wb ->
                wb.power = PowerConfig.Builder().also { wb ->
                    wb.on_battery_shutdown_after_secs = 120
                }.build()
            }.build(),
        )
        val merged = mergeConfigs(existing, emptyList())
        assertEquals(existing, merged)
    }

    @Test
    fun mergeModuleConfigs_replacesMatchingSection() {
        val existing = listOf(
            ModuleConfig.Builder().also { wb ->
                wb.mqtt = MQTTConfig.Builder().also { wb ->
                    wb.enabled = true
                }.build()
            }.build(),
            ModuleConfig.Builder().also { wb ->
                wb.telemetry = TelemetryConfig.Builder().also { wb ->
                    wb.device_update_interval = 60
                }.build()
            }.build(),
        )
        val written = listOf(
            ModuleConfig.Builder().also { wb ->
                wb.telemetry = TelemetryConfig.Builder().also { wb ->
                    wb.device_update_interval = 30
                }.build()
            }.build(),
        )
        val merged = mergeModuleConfigs(existing, written)

        assertEquals(2, merged.size)
        assertEquals(true, merged[0].mqtt?.enabled)
        assertEquals(30, merged[1].telemetry?.device_update_interval)
    }

    @Test
    fun sectionKey_configSections() {
        assertEquals(
            "device",
            Config.Builder().also { wb ->
                wb.device = DeviceConfig.Builder().build()
            }.build().sectionKey(),
        )
        assertEquals(
            "lora",
            Config.Builder().also { wb ->
                wb.lora = LoRaConfig.Builder().build()
            }.build().sectionKey(),
        )
        assertEquals(null, Config.Builder().build().sectionKey())
    }

    @Test
    fun sectionKey_moduleConfigSections() {
        assertEquals(
            "mqtt",
            ModuleConfig.Builder().also { wb ->
                wb.mqtt = MQTTConfig.Builder().build()
            }.build().sectionKey(),
        )
        assertEquals(
            "telemetry",
            ModuleConfig.Builder().also { wb ->
                wb.telemetry = TelemetryConfig.Builder().build()
            }.build().sectionKey(),
        )
        assertEquals(null, ModuleConfig.Builder().build().sectionKey())
    }

    @Test
    fun everyConfigSectionIsKeyedByItsProtoFieldName() {
        assertEquals(AdminMessage.ConfigType.entries.size, configSections.size)
        assertEquals(configSections.map { it.first }, configSections.map { it.second.sectionKey() })
    }

    @Test
    fun everyModuleConfigSectionIsKeyedByItsProtoFieldName() {
        assertEquals(AdminMessage.ModuleConfigType.entries.size, moduleSections.size)
        assertEquals(moduleSections.map { it.first }, moduleSections.map { it.second.sectionKey() })
    }

    @Test
    fun everyModuleConfigSectionIsHeldOnceWhenMergedOneAtATime() {
        val sections = moduleSections.map { it.second }

        val held = sections.fold(emptyList<ModuleConfig>()) { acc, section -> mergeModuleConfigs(acc, listOf(section)) }

        assertEquals(sections, held)
        assertEquals(sections, sections.fold(held) { acc, section -> mergeModuleConfigs(acc, listOf(section)) })
    }

    private fun config(fill: (Config.Builder) -> Unit): Config = Config.Builder().also(fill).build()

    private fun module(fill: (ModuleConfig.Builder) -> Unit): ModuleConfig = ModuleConfig.Builder().also(fill).build()

    // Range Test is deprecated since protobufs 2.8.0, but older firmware still serves the section.
    @Suppress("DEPRECATION")
    private val rangeTestSection: ModuleConfig =
        module { it.range_test = ModuleConfig.RangeTestConfig.Builder().build() }

    // One sample per member of Config.payload_variant, under its proto field name.
    private val configSections: List<Pair<String, Config>> = listOf(
        "device" to config { it.device = DeviceConfig.Builder().build() },
        "position" to config { it.position = Config.PositionConfig.Builder().build() },
        "power" to config { it.power = PowerConfig.Builder().build() },
        "network" to config { it.network = Config.NetworkConfig.Builder().build() },
        "display" to config { it.display = DisplayConfig.Builder().build() },
        "lora" to config { it.lora = LoRaConfig.Builder().build() },
        "bluetooth" to config { it.bluetooth = BluetoothConfig.Builder().build() },
        "security" to config { it.security = Config.SecurityConfig.Builder().build() },
        "sessionkey" to config { it.sessionkey = Config.SessionkeyConfig.Builder().build() },
        "device_ui" to config { it.device_ui = DeviceUIConfig.Builder().build() },
    )

    // One sample per member of ModuleConfig.payload_variant, under its proto field name.
    private val moduleSections: List<Pair<String, ModuleConfig>> = listOf(
        "mqtt" to module { it.mqtt = MQTTConfig.Builder().build() },
        "serial" to module { it.serial = ModuleConfig.SerialConfig.Builder().build() },
        "external_notification" to
            module { it.external_notification = ModuleConfig.ExternalNotificationConfig.Builder().build() },
        "store_forward" to module { it.store_forward = ModuleConfig.StoreForwardConfig.Builder().build() },
        "range_test" to rangeTestSection,
        "telemetry" to module { it.telemetry = TelemetryConfig.Builder().build() },
        "canned_message" to module { it.canned_message = ModuleConfig.CannedMessageConfig.Builder().build() },
        "audio" to module { it.audio = ModuleConfig.AudioConfig.Builder().build() },
        "remote_hardware" to module { it.remote_hardware = ModuleConfig.RemoteHardwareConfig.Builder().build() },
        "neighbor_info" to module { it.neighbor_info = ModuleConfig.NeighborInfoConfig.Builder().build() },
        "ambient_lighting" to module { it.ambient_lighting = ModuleConfig.AmbientLightingConfig.Builder().build() },
        "detection_sensor" to module { it.detection_sensor = ModuleConfig.DetectionSensorConfig.Builder().build() },
        "paxcounter" to module { it.paxcounter = ModuleConfig.PaxcounterConfig.Builder().build() },
        "statusmessage" to module { it.statusmessage = ModuleConfig.StatusMessageConfig.Builder().build() },
        "traffic_management" to
            module { it.traffic_management = ModuleConfig.TrafficManagementConfig.Builder().build() },
        "tak" to module { it.tak = ModuleConfig.TAKConfig.Builder().build() },
        "mesh_beacon" to module { it.mesh_beacon = ModuleConfig.MeshBeaconConfig.Builder().build() },
    )
}
