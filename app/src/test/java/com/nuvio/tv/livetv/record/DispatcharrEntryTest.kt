package com.nuvio.tv.livetv.record

import com.nuvio.tv.livetv.model.LiveChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class DispatcharrEntryTest {
    private val eastern = ZoneId.of("America/New_York")
    private fun at(text: String) = Instant.parse(text).toEpochMilli()
    private val now = at("2026-12-30T12:29:00Z")
    private val channel = LiveChannel(key = "p|wlex", sourceId = "p", sourceName = "", name = "WLEX", tvgId = null, tvgName = null,
        logo = null, groupId = "g", group = "Locals", number = 18, url = "http://tv:9191/live/user/pass/83.ts")

    private fun json(props: String) = """[{"id":9,"channel":83,"start_time":"2026-12-30T11:59:00Z","end_time":"2026-12-30T14:03:00Z",
        "custom_properties":{"program":{"title":"Today","sub_title":"News","description":"About","start_time":"2026-12-30T12:00:00+00:00",
        "end_time":"2026-12-30T14:00:00+00:00","season":75,"episode":3}$props}}]"""

    private fun read(props: String, zone: ZoneId = eastern) = DispatcharrEntry.parseList(json(props), now, zone).single()
    private fun DispatcharrEntry.shown() = toRecording("p", "http://tv:9191", channel, "cut short")

    @Test
    fun `a booked show is not a recording yet`() {
        assertTrue(read("").scheduled)
        assertNull(read("").shown())
        assertNull(read(""","status":"scheduled"""").shown())
    }

    @Test
    fun `one under way plays from its pieces and counts up`() {
        val rec = read(""","status":"recording","started_at":"2026-12-30 06:59:00.5","file_url":"/api/channels/recordings/9/hls/index.m3u8"""").shown()!!
        assertTrue(rec.isRecording)
        assertEquals("p|wlex", rec.channelKey)
        assertEquals("S75 E3", rec.episode)
        assertEquals(1799.5, rec.durationSec, 0.01)
        assertEquals(RemoteRecording("p", 9, "http://tv:9191/api/channels/recordings/9/hls/index.m3u8", false), rec.remote)
    }

    @Test
    fun `the finished file counts as finished while the status still says recording`() {
        val rec = read(""","status":"recording","file_url":"/api/channels/recordings/9/file/"""").shown()!!
        assertEquals(RecordingStatus.DONE, rec.status)
        assertEquals("http://tv:9191/api/channels/recordings/9/file/", rec.remote!!.url)
    }

    @Test
    fun `one past its end is processing, not recording, until its file is ready`() {
        val pieces = ""","started_at":"2026-12-30 06:59:00","file_url":"/api/channels/recordings/9/hls/index.m3u8"}}]"""
        fun shownAt(time: String, status: String) = DispatcharrEntry.parseList(json("").removeSuffix("}}]") + ""","status":"$status"$pieces""", at(time), eastern).single().shown()!!
        assertTrue(shownAt("2026-12-30T14:02:59Z", "recording").isRecording)
        assertFalse(shownAt("2026-12-30T14:02:59Z", "recording").processing)
        val over = shownAt("2026-12-30T14:08:00Z", "recording")
        assertEquals(RecordingStatus.DONE, over.status)
        assertTrue(over.processing)
        assertFalse(over.remote!!.finished)
        assertEquals(124 * 60.0, over.durationSec, 0.01)
        assertTrue(shownAt("2026-12-30T12:29:00Z", "stopped").processing)
        assertFalse(read(""","status":"recording","file_url":"/api/channels/recordings/9/file/"""").shown()!!.processing)
    }

    @Test
    fun `time spent making the file isn't part of the length`() {
        val rec = read(""","status":"completed","bytes_written":500,"file_url":"/file/","started_at":"2026-12-30 06:59:00","ended_at":"2026-12-30 09:10:00"""").shown()!!
        assertEquals(124 * 60.0, rec.durationSec, 0.01)
        assertFalse(rec.processing)
    }

    @Test
    fun `server clock times are read in this TV's zone or UTC, whichever fits`() {
        assertEquals(at("2026-12-30T12:20:00Z"), read(""","status":"recording","started_at":"2026-12-30 07:20:00"""").startedAtMs)
        assertEquals(at("2026-12-30T12:20:00Z"), read(""","status":"recording","started_at":"2026-12-30 12:20:00"""").startedAtMs)
        assertEquals(at("2026-12-30T11:59:00Z"), read(""","status":"recording","started_at":"2026-12-30 23:00:00"""").startedAtMs)
    }

    @Test
    fun `in a long booking the clock closest to the start wins`() {
        // UTC read as Eastern is 5 h late, which a 12 h booking has room for.
        val long = json(""","status":"stopped","started_at":"2026-12-30 11:59:01","ended_at":"2026-12-30 13:00:00","file_url":"/file/"""")
            .replace("2026-12-30T14:03:00Z", "2026-12-30T23:59:00Z")
        val e = DispatcharrEntry.parseList(long, now, eastern).single()
        assertEquals(at("2026-12-30T11:59:01Z"), e.startedAtMs)
        assertEquals(at("2026-12-30T13:00:00Z"), e.endedAtMs)
    }

    @Test
    fun `the server's commercial marks are used for skipping`() {
        val done = ""","status":"completed","bytes_written":500,"file_url":"/file/","started_at":"2026-12-30 06:59:00","ended_at":"2026-12-30 09:03:00""""
        val rec = read("""$done,"nuvio_edl":"60.50\t180.00\t0\n900.00\t1080.25\t0\n"""").shown()!!
        assertEquals(listOf(CommercialBreak(60_500, 180_000), CommercialBreak(900_000, 1_080_250)),
            recordingCommercialBreaks(io.mockk.mockk(), rec, java.io.File("unused")))
        assertTrue(recordingCommercialBreaks(io.mockk.mockk(), read(done).shown()!!, java.io.File("unused")).isEmpty())
    }

    @Test
    fun `a recording with nothing saved failed, a part of one can be watched`() {
        val link = ""","file_url":"/api/channels/recordings/9/file/""""
        assertEquals(RecordingStatus.FAILED, read(""","status":"interrupted","bytes_written":0,"remux_success":false$link""").shown()!!.status)
        val part = read(""","status":"interrupted","bytes_written":500,"remux_success":true$link""").shown()!!
        assertEquals(RecordingStatus.DONE, part.status)
        assertEquals("cut short", part.problem)
        assertNull(read(""","status":"completed","bytes_written":500,"remux_success":true$link""").shown()!!.problem)
    }

    @Test
    fun `channels are matched by the number in their Xtream link`() {
        assertEquals(83, dispatcharrChannelId(channel))
        assertNull(dispatcharrChannelId(channel.copy(url = "http://tv/stream/abc")))
        val gone = read(""","status":"completed","file_url":"/file/"""").toRecording("p", "http://tv:9191", null, "")!!
        assertEquals("p|dispatcharr:83", gone.channelKey)
        assertNull(gone.groupId)
    }

    @Test
    fun `server clock times with explicit timezone offsets are parsed directly`() {
        val e = read(""","status":"stopped","started_at":"2026-12-30T12:05:00Z","ended_at":"2026-12-30T13:15:00+00:00","file_url":"/file/"""")
        assertEquals(at("2026-12-30T12:05:00Z"), e.startedAtMs)
        assertEquals(at("2026-12-30T13:15:00Z"), e.endedAtMs)
    }

    @Test
    fun `a server recording is never saved as one of this TV's`() {
        val rec = read(""","status":"completed","file_url":"/file/"""").shown()!!
        assertEquals("", rec.dir)
        assertFalse(rec.toJson().has("remote"))
    }
}
