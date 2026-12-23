// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import java.time.Instant
import java.time.ZoneId

/** Today's Line choice starts at local midnight; the legacy last-24-hours choice is unchanged. */
internal enum class LineClearRange(val policy: ClearDataRange) {
    FIFTEEN_MINUTES(ClearDataRange.LAST_15_MINUTES),
    HOUR(ClearDataRange.LAST_HOUR),
    TODAY(ClearDataRange.LAST_24_HOURS),
    WEEK(ClearDataRange.LAST_7_DAYS),
    EVERYTHING(ClearDataRange.ALL_TIME);

    fun window(now: Long, zone: ZoneId = ZoneId.systemDefault()): ClearDataWindow =
        if (this == TODAY) ClearDataWindow(Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            .atStartOfDay(zone).toInstant().toEpochMilli(), now) else policy.window(now)
}
