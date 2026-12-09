/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate.dfu

/** The two packages a BLE bootloader upgrade installs, in order: the bootloader, then the application again. */
internal class BootloaderUpgradeImages(val bootloader: DfuZipPackage, val application: DfuZipPackage)

/**
 * The bootloader a bootloader upgrade installs, and what the running bootloader must report before it is
 * written.
 *
 * @property bleModel The board's own `BLEDIS_MODEL`.
 * @property acceptedModels Every `BLEDIS_MODEL` the package may replace: [bleModel] and the stock bootloaders that
 *   board ships with.
 * @property softDevice The SoftDevice the package carries, as the bootloader's DIS reports it (e.g. `6.1.1`).
 * @property version The package's release tag.
 * @property plainVersion [version] as an ordered version, or null when the tag is not a plain `x.y.z`.
 */
public class BootloaderTarget(
    public val bleModel: String,
    public val acceptedModels: Set<String>,
    public val softDevice: String,
    public val version: String,
    public val plainVersion: KotlinVersion?,
)

/** What one nRF52 DFU run installs. */
internal sealed interface DfuJob {
    /** The application, over whichever DFU protocol the bootloader speaks. */
    class Application(val pkg: DfuZipPackage) : DfuJob

    /** A new bootloader over Legacy DFU, then the application again, which staging the bootloader erased. */
    class BootloaderUpgrade(val images: BootloaderUpgradeImages, val target: BootloaderTarget) : DfuJob
}
