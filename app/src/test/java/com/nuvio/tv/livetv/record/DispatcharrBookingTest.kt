package com.nuvio.tv.livetv.record

import android.content.Context
import com.nuvio.tv.R
import com.nuvio.tv.livetv.data.LiveTvPreferences
import com.nuvio.tv.livetv.data.LiveTvRepository
import com.nuvio.tv.livetv.model.EpgProgram
import com.nuvio.tv.livetv.model.LiveChannel
import com.nuvio.tv.livetv.model.LiveTvSettings
import com.nuvio.tv.livetv.model.PlaylistSource
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Booking against a stand-in for Dispatcharr that keeps recordings and rules the way it does. */
class DispatcharrBookingTest {
    @get:Rule val localServer = com.nuvio.tv.LoopbackWithoutVpn()

    private class Call(val method: String, val path: String, val key: String?, val body: String)

    private val calls = CopyOnWriteArrayList<Call>()
    private val stored = CopyOnWriteArrayList<JSONObject>()
    private val rules = CopyOnWriteArrayList<JSONObject>()
    @Volatile private var refuse = 0
    private val web = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body?.utf8().orEmpty()
                val path = request.target
                calls += Call(request.method, path, request.headers["X-API-Key"], body)
                if (refuse != 0 && request.method != "GET") return MockResponse(code = refuse)
                val id = Regex("/recordings/(\\d+)/").find(path)?.groupValues?.get(1)?.toInt()
                return MockResponse(body = when {
                    path == "/api/channels/recordings/" && request.method == "POST" -> JSONObject(body).put("id", 40 + stored.size).also { stored += it }.toString()
                    path == "/api/channels/recordings/" -> JSONArray(stored.toList()).toString()
                    id != null && request.method == "DELETE" -> { stored.removeIf { it.getInt("id") == id }; "" }
                    id != null -> (stored.firstOrNull { it.getInt("id") == id } ?: return MockResponse(code = 404)).toString()
                    path == "/api/channels/channels/83/" -> """{"id":83,"epg_data_id":1,"effective_epg_data_id":7}"""
                    path == "/api/epg/epgdata/7/" -> """{"id":7,"tvg_id":"WLEX-DT.us_locals1","epg_source":5}"""
                    path == "/api/channels/series-rules/" && request.method == "POST" -> { rules += JSONObject(body); "{}" }
                    path.startsWith("/api/channels/series-rules/?") -> { rules.clear(); "{}" }
                    path == "/api/channels/series-rules/" -> JSONObject().put("rules", JSONArray(rules.toList())).toString()
                    else -> "{}"
                })
            }
        }
        start()
    }

    private val hour = 3_600_000L
    private val start = (System.currentTimeMillis() / hour + 5) * hour
    private val show = EpgProgram(start, start + 2 * hour, "Today", description = "\u2063News\nThe morning show.", episode = "S75 E3")
    private val settings = MutableStateFlow(LiveTvSettings())
    private val channel = LiveChannel(key = "p|wlex", sourceId = "p", sourceName = "", name = "WLEX", tvgId = "18", tvgName = null,
        logo = null, groupId = "g", group = "Locals", number = 18, url = "${web.url("/")}live/user/pass/83.ts")
    private val channels = MutableStateFlow(listOf(channel))
    private val playlists = MutableStateFlow(emptyList<PlaylistSource>())
    private val servers: DispatcharrRecordings

    init {
        val context = mockk<Context>(relaxed = true)
        every { context.getString(any()) } answers { "#${firstArg<Int>()}" }
        every { context.getString(any(), *anyVararg()) } answers { ("#${firstArg<Int>()} " + secondArg<Array<out Any>>().joinToString(" ")).trim() }
        val prefs = mockk<LiveTvPreferences>(relaxed = true)
        every { prefs.playlists } returns playlists
        coEvery { prefs.currentPlaylists() } answers { playlists.value }
        playlists.value = listOf(PlaylistSource(id = "p", name = "Home", url = "", xtreamServer = web.url("/").toString(),
            xtreamUsername = "user", xtreamPassword = "pass", dispatcharr = true, dispatcharrApiKey = "secret"))
        every { prefs.settings } returns settings
        coEvery { prefs.currentSettings() } answers { settings.value }
        val repository = mockk<LiveTvRepository>(relaxed = true)
        every { repository.channels } returns channels
        coEvery { repository.recordingProgramDetails(any(), any()) } returns null
        servers = DispatcharrRecordings(context, prefs, repository)
        until { servers.handles(channel) }
    }

    @After fun close() = web.close()

    private fun until(condition: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000L
        while (!condition()) { check(System.nanoTime() < end) { "Timed out; calls: ${calls.map { it.method + " " + it.path }}" }; Thread.sleep(2) }
    }
    /** Runs [change] and waits for how it went to be shown. */
    private fun notice(change: () -> Unit): String {
        val before = LiveTvNotice.current.value
        change()
        until { LiveTvNotice.current.value !== before }
        return LiveTvNotice.current.value!!.text
    }
    private fun sent(method: String) = calls.filter { it.method == method }

    @Test fun `a booking carries what the server needs to know the airing again`() {
        assertTrue(notice { servers.add(channel, show) }.startsWith("#${R.string.iptv_dispatcharr_booked} Today"))
        val body = JSONObject(sent("POST").single().body)
        val program = body.getJSONObject("custom_properties").getJSONObject("program")
        assertEquals(83, body.getInt("channel"))
        assertEquals("WLEX-DT.us_locals1", program.getString("tvg_id"))
        assertEquals(5, program.getInt("epg_source_id"))
        assertEquals(dispatcharrTime(start), program.getString("start_time"))
        assertTrue(program.getString("start_time").endsWith(":00+00:00"))
        assertEquals("News", program.getString("sub_title"))
        assertEquals("The morning show.", program.getString("description"))
        assertEquals(75, program.getInt("season"))
        assertEquals(3, program.getInt("episode"))
        assertTrue(calls.all { it.key == "secret" })
        until { servers.bookingFor(channel.key, start) != null }
        assertTrue(servers.bookings.value.single().onServer)
    }

    @Test fun `the same airing is never booked twice`() {
        notice { servers.add(channel, show) }
        assertTrue(notice { servers.add(channel, show) }.startsWith("#${R.string.iptv_rec_already_set}"))
        assertEquals(1, sent("POST").size)
    }

    @Test fun `a guide shifted on this TV books the real time and still finds its booking`() {
        // Both ways of moving the guide count: everything's, and this playlist's own.
        settings.value = LiveTvSettings(epgOffsetMinutes = 45)
        playlists.value = playlists.value.map { it.copy(guideShiftMinutes = 15) }
        notice { servers.add(channel, show) }
        val body = JSONObject(sent("POST").single().body)
        assertEquals(dispatcharrTime(start), body.getString("start_time"))
        assertEquals(dispatcharrTime(start - hour), body.getJSONObject("custom_properties").getJSONObject("program").getString("start_time"))
        until { servers.bookingFor(channel.key, start) != null }
    }

    @Test fun `cancelling deletes a booking, but stops one that has started`() {
        notice { servers.add(channel, show) }
        until { servers.bookingFor(channel.key, start) != null }
        val booking = servers.bookingFor(channel.key, start)!!
        stored.single().getJSONObject("custom_properties").put("status", "recording").put("file_url", "/api/channels/recordings/40/hls/index.m3u8")
        assertEquals("#${R.string.iptv_guide_recording_stopped}", notice { servers.cancel(booking) })
        assertEquals("/api/channels/recordings/40/stop/", sent("POST").last().path)
        assertTrue(sent("DELETE").isEmpty())

        stored.single().getJSONObject("custom_properties").remove("status")
        assertEquals("#${R.string.iptv_sports_recording_cancelled}", notice { servers.cancel(booking) })
        assertEquals("/api/channels/recordings/40/", sent("DELETE").single().path)
        until { servers.bookingFor(channel.key, start) == null }
    }

    @Test fun `a series is saved, gone through at once, and removed by its own fields`() {
        notice { servers.add(channel, show) }
        val done = notice { servers.addSeries(channel, show, newOnly = true, guideTagsNew = false) }
        assertEquals("#${R.string.iptv_dispatcharr_series_new} Today 1", done)
        val rule = rules.single()
        assertEquals("new", rule.getString("mode"))
        assertTrue(rule.getBoolean("untagged_is_new"))
        assertEquals(83, rule.getInt("channel_id"))
        assertEquals("WLEX-DT.us_locals1", JSONObject(calls.last { it.path.endsWith("/evaluate/") }.body).getString("tvg_id"))
        until { servers.ruleFor(channel.key, "today") != null }
        val series = servers.ruleFor(channel.key, "Today")!!
        until { servers.bookings.value.single().seriesId == series.id }

        notice { servers.removeSeries(series) }
        assertEquals("/api/channels/series-rules/?tvg_id=WLEX-DT.us_locals1&title=Today&epg_source_id=5", sent("DELETE").single().path)
        until { servers.ruleFor(channel.key, "Today") == null }
    }

    @Test fun `two playlists on one server both show a booking and its rule, but lists have them once`() = runBlocking {
        val second = channel.copy(key = "q|wlex", sourceId = "q")
        channels.value = listOf(channel, second)
        playlists.value = playlists.value + playlists.value.single().copy(id = "q", name = "Kids")
        until { servers.handles(second) }
        notice { servers.add(channel, show) }
        // Nothing polls without an app on screen: this is what reads the server for each playlist.
        for (c in listOf(channel, second)) notice { servers.addSeries(c, show, newOnly = false, guideTagsNew = true) }
        until { listOf(channel, second).all { servers.bookingFor(it.key, start)?.seriesId != null && servers.ruleFor(it.key, "Today") != null } }
        val booking = servers.listedBookings.first().single()
        assertEquals(servers.listedRules.first().single().id, booking.seriesId)
    }

    @Test fun `with two recordings on one channel the show on now is the one that counts`() {
        val now = System.currentTimeMillis()
        fun recording(id: Int, title: String, from: Long, to: Long, pad: Long) = JSONObject().put("id", id).put("channel", 83)
            .put("start_time", dispatcharrTime(from - pad)).put("end_time", dispatcharrTime(to + pad))
            .put("custom_properties", JSONObject().put("status", "recording").put("file_url", "/hls/index.m3u8")
                .put("program", JSONObject().put("title", title).put("start_time", dispatcharrTime(from)).put("end_time", dispatcharrTime(to))))
        val change = now / 1000 * 1000 + 60_000
        stored += recording(1, "Ending", change - hour, change, 120_000)
        stored += recording(2, "Next", change, change + hour, 120_000)
        notice { servers.add(channel, show) }
        until { servers.runningShow(channel.key, change) != null }
        assertEquals("Ending", servers.runningOn(channel.key)!!.title)
        assertEquals("Ending", servers.activeFor(channel.key)!!.title)
        assertEquals("Next", servers.runningShow(channel.key, change)!!.title)
    }

    @Test fun `a plan is only done once the server has it`() = runBlocking {
        refuse = 503
        assertEquals(false, servers.addPlanned(channel, show))
        refuse = 0
        assertEquals(true, servers.addPlanned(channel, show))
        assertEquals(true, servers.addPlanned(channel, show))
        assertEquals(1, stored.size)
        assertNull(servers.addPlanned(channel.copy(sourceId = "other"), show))
    }

    @Test fun `a refusal is shown without the key`() {
        refuse = 403
        val said = notice { servers.add(channel, show) }
        assertTrue(said, said.startsWith("#${R.string.iptv_dispatcharr_change_failed} Today HTTP 403"))
        assertFalse("secret" in said)
        assertNull(servers.bookingFor(channel.key, start))
    }

    @Test fun `rules for part of a title or any channel don't claim a show`() {
        val list = DispatcharrRule.parseList("""{"rules":[{"tvg_id":"a","title":"Today","title_mode":"contains","mode":"all"},{"title":"","description":"x"},
            {"tvg_id":null,"title":"Today","mode":"new","channel_id":null}]}""")
        assertEquals(2, list.size)
        assertTrue(list[0].toSeries("p", null).matchKeyword)
        assertEquals("", list[1].tvgId)
        assertNull(list[1].channelId)
        assertNotNull(list[1].toSeries("p", null).channel)
        assertEquals("p" to 9, dispatcharrIdParts(dispatcharrId("p", 9)))
        assertEquals("a:b" to 9, dispatcharrIdParts(dispatcharrId("a:b", 9)))
        assertNull(dispatcharrIdParts("s123"))
        // Same guide id and title on two different channels must keep distinct rule ids.
        val r1 = DispatcharrRule("tvg", "Today", exact = true, newOnly = false, channelId = 10, sourceId = 1)
        val r2 = DispatcharrRule("tvg", "Today", exact = true, newOnly = false, channelId = 20, sourceId = 1)
        assertTrue(r1.id("p") != r2.id("p"))
    }
}
