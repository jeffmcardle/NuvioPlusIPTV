package com.nuvio.tv.livetv.ui

import com.nuvio.tv.livetv.record.LiveTvRecording
import org.junit.Assert.assertEquals
import org.junit.Test

/** How much time the seek line covers while the recording playing is still being made. */
class WholeShowSpanTest {
    private fun min(m: Int) = 1_000_000_000L + m * 60_000L
    private fun rec(from: Int, stop: Int, show: IntRange? = 0..60) = LiveTvRecording(
        id = "r", channelKey = "c", channelName = "C", channelLogo = null, title = "Show",
        programStartMs = show?.let { min(it.first) } ?: 0L, programStopMs = show?.let { min(it.last) } ?: 0L,
        startedAtMs = min(from), stopAtMs = min(stop), dir = "",
    )

    @Test fun extraTimeWidensTheShow() = assertEquals(min(-2)..min(65), wholeShowSpan(rec(-2, 65), min(-2), min(20)))

    @Test fun begunMidShowStillCoversAllOfIt() = assertEquals(min(0)..min(60), wholeShowSpan(rec(25, 60), min(25), min(30)))

    @Test fun withNoListingItsTheBookedTime() = assertEquals(min(5)..min(95), wholeShowSpan(rec(5, 95, null), min(5), min(10)))

    @Test fun neverEndsBeforeWhatsRecorded() = assertEquals(min(0)..min(62), wholeShowSpan(rec(0, 60), min(0), min(62)))

    @Test fun aCatchupDownloadGoesByItsExpectedLength() = assertEquals(
        min(0)..min(63),
        wholeShowSpan(rec(100, 400).copy(fromCatchup = true, expectedSec = 63 * 60.0), min(0), min(10)),
    )
}
