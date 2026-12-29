package com.nuvio.tv.livetv.ui

import com.nuvio.tv.livetv.model.ChannelPlacement
import com.nuvio.tv.livetv.model.EpgProgram
import com.nuvio.tv.livetv.model.LiveChannel
import com.nuvio.tv.livetv.record.ChannelSnapshot
import com.nuvio.tv.livetv.record.LiveTvRecording
import com.nuvio.tv.livetv.record.RecordingSchedule
import com.nuvio.tv.livetv.record.RecordingStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/** The red dot on shows recording now or set to record. */
class RecordingMarksTest {
    private fun min(m: Int) = 1_000_000_000L + m * 60_000L
    private fun show(from: Int, to: Int) = EpgProgram(startMs = min(from), stopMs = min(to), title = "$from")
    private val shows = listOf(show(0, 60), show(60, 120), show(120, 150))
    private fun marked(span: RecordingSpan) = shows.filter(span::marks).map { it.title }

    @Test fun aScheduledShowMarksOnlyItself() = assertEquals(listOf("60"), marked(RecordingSpan(min(60), min(120))))

    @Test fun handPickedTimesMarkTheShowTheyMostlyCover() {
        assertEquals(listOf("0"), marked(RecordingSpan(min(1), min(61))))
        assertEquals(listOf("60"), marked(RecordingSpan(min(55), min(125))))
        assertEquals(listOf("0"), marked(RecordingSpan(min(20), min(30))))
        assertEquals(listOf("0", "60", "120"), marked(RecordingSpan(min(0), min(150))))
    }

    @Test fun recordingWithNoListingMarksEverythingItTouches() =
        assertEquals(listOf("0", "60"), marked(RecordingSpan(min(50), min(110), exact = false)))

    @Test fun spansAreFoundByTheChannelsOwnKeyAndFinishedOnesAreLeftOut() {
        val channel = LiveChannel("sports", "p", "Playlist", "sports", null, null, null, "g", "g", 1, "https://example.test/s")
        val schedule = RecordingSchedule("s1", ChannelSnapshot.of(channel), "Game", null, null, min(60), min(120), useCatchup = false)
        val running = LiveTvRecording(
            id = "r1", channelKey = ChannelPlacement.keyFor("news", "custom:mine"), channelName = "News", channelLogo = null,
            title = "News", startedAtMs = min(5), stopAtMs = min(65), dir = "/tmp/r1",
        )
        val finished = running.copy(id = "r2", channelKey = "old", status = RecordingStatus.entries.first { it != RecordingStatus.RECORDING })
        assertEquals(
            mapOf("news" to listOf(RecordingSpan(min(5), min(65), exact = false)), "sports" to listOf(RecordingSpan(min(60), min(120)))),
            recordingSpans(listOf(running, finished), listOf(schedule)),
        )
    }
}
