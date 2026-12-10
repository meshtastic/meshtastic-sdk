/*
 * Meshtastic — open source mesh radio
 * Copyright © 2026 Meshtastic LLC
 *
 * Licensed under the GPL-3.0-or-later license (see LICENSE or https://www.gnu.org/licenses/gpl-3.0.html)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.meshtastic.sdk.firmwareupdate

import okio.ByteString

/** The lowercase hex SHA-256 digest of [data], for checking a firmware download against its manifest. */
public fun firmwareSha256Hex(data: ByteString): String = data.sha256().hex()

/** The lowercase hex MD5 digest of [data], for checking a download against a manifest's `md5` field. */
public fun firmwareMd5Hex(data: ByteString): String = data.md5().hex()
