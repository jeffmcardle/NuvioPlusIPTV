package com.nuvio.tv.livetv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.livetv.model.ChannelPlacement
import com.nuvio.tv.livetv.model.EpgProgram
import com.nuvio.tv.livetv.record.LiveTvRecording
import com.nuvio.tv.livetv.record.RecordingSchedule

/** Time being recorded, or set to record, on a channel. [exact]: a show's own (or hand-picked) times, not just when Record was pressed. */
internal data class RecordingSpan(val startMs: Long, val stopMs: Long, val exact: Boolean = true) {
    /**
     * Whether [p] gets the red dot. Times picked by hand rarely line up with the listings, so an overlap counts when
     * it covers half of the show or half of the recording: running a minute into the next show doesn't mark that too.
     */
    fun marks(p: EpgProgram): Boolean {
        if (p.channelNameSchedule != null) return false
        val overlap = minOf(p.stopMs, stopMs) - maxOf(p.startMs, startMs)
        if (overlap <= 0L) return false
        return !exact || p.startMs == startMs || overlap * 2 >= minOf(p.stopMs - p.startMs, stopMs - startMs)
    }
}

/** What's recording now and set to record, by the channel's own key (see [ChannelPlacement.baseKeyOf]). */
internal fun recordingSpans(recordings: List<LiveTvRecording>, schedules: List<RecordingSchedule>): Map<String, List<RecordingSpan>> {
    val running = recordings.filter { it.isRecording }.map {
        val listed = it.programStartMs > 0L && it.programStopMs > it.programStartMs
        ChannelPlacement.baseKeyOf(it.channelKey) to
            if (listed) RecordingSpan(it.programStartMs, it.programStopMs) else RecordingSpan(it.startedAtMs, it.stopAtMs, exact = false)
    }
    val planned = schedules.map { ChannelPlacement.baseKeyOf(it.channel.key) to RecordingSpan(it.startMs, it.stopMs) }
    return (running + planned).groupBy({ it.first }, { it.second })
}

/** [recordingSpans], kept up to date. Recording progress changes all the time; this only changes when a span does. */
@Composable
internal fun rememberRecordingSpans(viewModel: LiveTvViewModel): State<Map<String, List<RecordingSpan>>> {
    val recordings by viewModel.recordings.collectAsStateWithLifecycle()
    val schedules by viewModel.schedules.collectAsStateWithLifecycle()
    return remember(viewModel) { derivedStateOf { recordingSpans(recordings, schedules) } }
}
