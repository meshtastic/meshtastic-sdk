/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import org.meshtastic.sdk.LogSink
import org.meshtastic.sdk.firmwareupdate.dfu.BootloaderUpgradeImages
import org.meshtastic.sdk.firmwareupdate.dfu.DfuJob
import org.meshtastic.sdk.firmwareupdate.dfu.SecureDfuHandler
import org.meshtastic.sdk.firmwareupdate.link.FirmwareLink

internal class DefaultFirmwareUpdater(
    private val link: FirmwareLink,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher,
    private val log: LogSink,
    private val timings: FirmwareUpdateTimings = FirmwareUpdateTimings(),
    private val environment: Esp32OtaUpdateEnvironment = DefaultEsp32OtaUpdateEnvironment(log, ioDispatcher, timings),
) : FirmwareUpdater {
    override fun update(image: FirmwareImage, address: String, mesh: MeshLink): Flow<UpdateEvent> = channelFlow {
        // The handlers report through a plain callback on their own dispatcher, so an unlimited buffer keeps every event.
        val onEvent: (UpdateEvent) -> Unit = { trySend(it) }
        when (image) {
            is FirmwareImage.Esp32 ->
                Esp32OtaUpdateHandler(mesh, environment, link, ioDispatcher, defaultDispatcher, log, timings)
                    .startUpdate(image.firmware.toByteArray(), address, onEvent)

            is FirmwareImage.NordicApplication ->
                SecureDfuHandler(mesh, link, ioDispatcher, defaultDispatcher, log, timings)
                    .update(DfuJob.Application(image.pkg), address, onEvent)

            is FirmwareImage.NordicBootloaderUpgrade ->
                SecureDfuHandler(mesh, link, ioDispatcher, defaultDispatcher, log, timings)
                    .update(
                        DfuJob.BootloaderUpgrade(
                            BootloaderUpgradeImages(image.bootloader.pkg, image.application.pkg),
                            image.target,
                        ),
                        address,
                        onEvent,
                    )
        }
    }
        .buffer(Channel.UNLIMITED)
}
