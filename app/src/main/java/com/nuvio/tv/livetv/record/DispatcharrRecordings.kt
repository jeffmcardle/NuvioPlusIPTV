package com.nuvio.tv.livetv.record

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import com.nuvio.tv.R
import com.nuvio.tv.livetv.data.ForgivingTls
import com.nuvio.tv.livetv.data.ForkDns
import com.nuvio.tv.livetv.data.ForkHttp
import com.nuvio.tv.livetv.data.LiveTvPreferences
import com.nuvio.tv.livetv.data.LiveTvRepository
import com.nuvio.tv.livetv.data.XtreamHostRouting
import com.nuvio.tv.livetv.inAppLanguage
import com.nuvio.tv.livetv.model.EpgProgram
import com.nuvio.tv.livetv.model.LiveChannel
import com.nuvio.tv.livetv.model.LiveTvLoadReport
import com.nuvio.tv.livetv.model.PlaylistSource
import com.nuvio.tv.livetv.ui.titleMarks
import com.nuvio.vpn.android.VpnHttpClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Where a recording kept on a Dispatcharr server is. Never holds the API key: this ends up in lists and logs. */
data class RemoteRecording(
    val playlistId: String,
    val recordingId: Int,
    val url: String,
    /** One finished file; otherwise the growing playlist of a recording under way. */
    val finished: Boolean,
)

/** What the player opens for a [RemoteRecording], asked for again on every (re)load. */
class RemoteStream(val url: String, val headers: Map<String, String>, val hls: Boolean)

/**
 * Recordings made by the Dispatcharr servers whose playlists have an API key. The list is kept in
 * memory and read again while the app is on screen, so opening a channel never waits for a server.
 */
@Singleton
class DispatcharrRecordings @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: LiveTvPreferences,
    private val repository: LiveTvRepository,
) {
    private class Server(val playlistId: String, val name: String, val base: String, val key: String) {
        val headers get() = mapOf(KEY_HEADER to key)
        fun same(other: Server?) = other != null && base == other.base && key == other.key
    }
    private class HttpFailure(val code: Int) : IOException("HTTP $code")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http by lazy {
        val client = ForkHttp.builder()
            .connectTimeout(8, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).callTimeout(40, TimeUnit.SECONDS)
            // A redirect would carry the key to wherever it points.
            .followRedirects(false).followSslRedirects(false)
            .dns(ForkDns.provider)
            .apply { ForgivingTls.trustManager?.let { tm -> ForgivingTls.socketFactory?.let { sslSocketFactory(it, tm) } } }
            .build()
        VpnHttpClient.wrapForRefresh(client, XtreamHostRouting.interceptor)
    }

    @Volatile private var servers: Map<String, Server> = emptyMap()
    private val hasServers = MutableStateFlow(false)
    private val entries = MutableStateFlow<Map<String, List<DispatcharrEntry>>>(emptyMap())
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val onScreen = MutableStateFlow(false)
    /** Servers whose last read failed, so a server that's off is reported once. */
    private val failing = HashSet<String>()
    /** Last raw JSON read per server, so unchanged idle polls don't re-parse or churn flows. */
    private val lastRecordingsBody = ConcurrentHashMap<String, String>()
    private val lastRulesBody = ConcurrentHashMap<String, String>()

    private val ruleEntries = MutableStateFlow<Map<String, List<DispatcharrRule>>>(emptyMap())
    /** How far the guide on this TV is moved from the server's own times, by playlist. */
    private val guideOffsets = combine(prefs.settings.map { it.epgOffsetMinutes }.distinctUntilChanged(), prefs.playlists) { all, playlists ->
        playlists.associate { it.id to (all + it.guideShiftMinutes) * 60_000L }
    }.distinctUntilChanged()
    /** The playlists have been read once, so [handles] can answer. */
    private val loaded = CompletableDeferred<Unit>()
    /** The servers' channels, by playlist and then by the server's own channel id. */
    private val channelsById = combine(repository.channels, entries.map { it.keys }.distinctUntilChanged()) { channels, sources ->
        if (sources.isEmpty()) emptyMap()
        else channels.filter { it.sourceId in sources }.groupBy { it.sourceId }
            .mapValues { (_, list) -> list.mapNotNull { c -> dispatcharrChannelId(c)?.let { it to c } }.toMap() }
    }

    /** Every recording made, being made or failed on the servers, newest first. */
    val recordings: StateFlow<List<LiveTvRecording>> = combine(entries, channelsById, guideOffsets) { all, channels, offsets ->
        if (all.values.all { it.isEmpty() }) emptyList()
        else {
            val note = context.inAppLanguage().getString(R.string.iptv_dispatcharr_interrupted)
            all.flatMap { (source, list) ->
                list.mapNotNull { it.toRecording(source, servers[source]?.base ?: return@mapNotNull null, channels[source]?.get(it.channelId), note, offsets[source] ?: 0L) }
            }.distinctBy { it.remote?.url?.substringBefore("/hls/")?.substringBefore("/file/") }.sortedByDescending { it.startedAtMs }
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Shows booked on the servers that haven't started, soonest first: once for each playlist on a server, so all their channels show it. */
    val bookings: StateFlow<List<RecordingSchedule>> = combine(entries, ruleEntries, channelsById, guideOffsets) { all, rules, channels, offsets ->
        all.flatMap { (source, list) ->
            list.filter { it.scheduled }.mapNotNull { e ->
                e.toSchedule(source, channels[source]?.get(e.channelId), offsets[source] ?: 0L, rules[source]?.firstOrNull { it.covers(e) }?.id(source))
            }
        }.sortedBy { it.startMs }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** [bookings] for a list: one shared by several playlists on the same server is there once. */
    val listedBookings: Flow<List<RecordingSchedule>> = bookings.map { all ->
        all.sortedBy { it.channel.sourceId }.distinctBy { b ->
            val (source, id) = dispatcharrIdParts(b.id) ?: return@distinctBy b.id
            (servers[source]?.base ?: source) to id
        }.sortedBy { it.startMs }
    }

    /** The servers' series rules, once for each playlist on a server. */
    val rules: StateFlow<List<SeriesRule>> = combine(ruleEntries, channelsById) { all, channels ->
        all.flatMap { (source, list) -> list.map { it.toSeries(source, it.channelId?.let { id -> channels[source]?.get(id) }) } }.distinctBy { it.id }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** [rules] for a list, as [listedBookings]: the same playlist's copy is kept in both, so a rule finds its bookings. */
    val listedRules: Flow<List<SeriesRule>> = rules.map { all ->
        all.sortedBy { it.channel.sourceId }.distinctBy { r ->
            val source = r.channel.sourceId
            (servers[source]?.base ?: source) to dispatcharrRuleKey(r.id, source)
        }
    }

    init {
        watchAppOnScreen()
        scope.launch {
            prefs.playlists.map { list -> list.filter { it.enabled && it.isXtream && !it.dispatcharrApiKey.isNullOrBlank() } }
                .map { list -> list.map { Server(it.id, it.name, it.xtreamBase(), it.dispatcharrApiKey.orEmpty()) } }
                .distinctUntilChanged { a, b -> a.size == b.size && a.zip(b).all { (x, y) -> x.playlistId == y.playlistId && x.same(y) } }
                .collect { now ->
                    val before = servers
                    servers = now.associateBy { it.playlistId }
                    hasServers.value = servers.isNotEmpty()
                    loaded.complete(Unit)
                    val kept = servers.filter { (id, s) -> s.same(before[id]) }.keys
                    entries.update { all -> all.filterKeys { it in kept } }
                    ruleEntries.update { all -> all.filterKeys { it in kept } }
                    lastRecordingsBody.keys.retainAll(kept)
                    lastRulesBody.keys.retainAll(kept)
                    synchronized(failing) { failing.retainAll(kept) }
                    refresh()
                }
        }
        scope.launch {
            while (true) {
                onScreen.first { it }
                hasServers.first { it }
                val current = servers.values.toList()
                if (current.size <= 1) current.forEach { read(it) }
                else coroutineScope { current.map { s -> async { read(s) } }.awaitAll() }
                withTimeoutOrNull(nextWaitMs()) { wake.receive() }
            }
        }
    }

    /** Reads the servers again now (the Recordings page opened, something was changed). */
    fun refresh() { wake.trySend(Unit) }

    /** The server recording running on this channel that can be watched, if any (see [runningOn]). */
    fun activeFor(channelKey: String): LiveTvRecording? = runningOn(channelKey)?.takeIf { !stillStarting(it) }

    /** Recording, but too new for its first pieces to be there. */
    fun stillStarting(rec: LiveTvRecording): Boolean =
        rec.isRecording && System.currentTimeMillis() - rec.startedAtMs < FIRST_PIECES_MS

    /**
     * What to play for this recording right now. Asked again on every reload, because a recording
     * moves from its pieces to one file when it ends. Null: the server no longer has it.
     */
    suspend fun stream(remote: RemoteRecording): RemoteStream? = withContext(Dispatchers.IO) {
        val server = servers[remote.playlistId] ?: return@withContext null
        val fresh = try {
            val entry = DispatcharrEntry.parse(call(server, "$RECORDINGS${remote.recordingId}/"), System.currentTimeMillis())
            entry?.also { e ->
                changeEntries(server) { list -> list.map { if (it.id == e.id) e else it } }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if ((failure as? HttpFailure)?.code == 404) return@withContext null
            null // Not answering: the player finds out for itself with the link known so far.
        }
        val finished = fresh?.fileReady ?: remote.finished
        RemoteStream(fresh?.playUrl(server.base) ?: remote.url, server.headers, hls = !finished)
    }

    fun stop(rec: LiveTvRecording) = change(rec) { server, id -> call(server, "$RECORDINGS$id/stop/", "POST") }
    fun delete(rec: LiveTvRecording) = change(rec) { server, id ->
        call(server, "$RECORDINGS$id/", "DELETE")
        changeEntries(server) { list -> list.filterNot { it.id == id } }
    }

    private fun change(rec: LiveTvRecording, action: (Server, Int) -> Unit) {
        val remote = rec.remote ?: return
        attempt(rec.title) { action(serverOf(remote.playlistId), remote.recordingId); null }
    }

    // ------------------------------------------------------------------ booking

    /** Whether Record on this channel is the server's job: its playlist has an API key. */
    fun handles(channel: LiveChannel): Boolean = channel.sourceId in servers && dispatcharrChannelId(channel) != null

    fun bookingFor(channelKey: String, startMs: Long): RecordingSchedule? {
        val key = com.nuvio.tv.livetv.model.ChannelPlacement.baseKeyOf(channelKey)
        return bookings.value.firstOrNull { it.channel.key == key && it.startMs == startMs }
    }

    /**
     * What the server is recording on this channel now, from its very first second. Two at once is
     * normal around the hour (one's extra time after, the next one's before): the show on now counts.
     */
    fun runningOn(channelKey: String): LiveTvRecording? {
        val now = System.currentTimeMillis()
        val running = allRunningOn(channelKey, now)
        return running.firstOrNull { now >= it.programStartMs && now < it.programStopMs } ?: running.firstOrNull()
    }

    /** The recording under way of the show starting at [startMs], whatever else is running. */
    fun runningShow(channelKey: String, startMs: Long): LiveTvRecording? =
        allRunningOn(channelKey, System.currentTimeMillis()).firstOrNull { it.programStartMs == startMs }

    private fun allRunningOn(channelKey: String, now: Long): List<LiveTvRecording> {
        val key = com.nuvio.tv.livetv.model.ChannelPlacement.baseKeyOf(channelKey)
        return recordings.value.filter { it.channelKey == key && it.isRecording && now < it.stopAtMs }
    }

    fun ruleFor(channelKey: String, title: String): SeriesRule? {
        val key = com.nuvio.tv.livetv.model.ChannelPlacement.baseKeyOf(channelKey)
        val name = LiveTvRepository.normalize(title)
        return rules.value.firstOrNull { !it.matchKeyword && it.channel.key == key && it.norm == name }
    }

    /**
     * Books [program] on the server, from now when it's already on; without one, records from now to
     * [stopAtMs]. Returns a message to show now; how it went follows as a notice.
     */
    fun add(channel: LiveChannel, program: EpgProgram?, stopAtMs: Long? = null): String {
        attempt(titleOf(channel, program)) { book(channel, program, stopAtMs) }
        return text(R.string.iptv_rec_schedule_saving)
    }

    /**
     * [add] for the app's own plans, which must know: true once the server has the airing, false to
     * try again later. Null: this channel isn't a server's, so this TV records it.
     */
    suspend fun addPlanned(channel: LiveChannel, program: EpgProgram): Boolean? {
        loaded.await()
        if (!handles(channel)) return null
        return try {
            withContext(Dispatchers.IO) { book(channel, program, null) }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            LiveTvLoadReport.add("Dispatcharr couldn't book \"${titleOf(channel, program)}\": ${reason(failure)}")
            false
        }
    }

    private fun titleOf(channel: LiveChannel, program: EpgProgram?) = program?.let { titleMarks(it.title).title.trim() } ?: channel.name

    /** Books it unless the server already has it. Returns what to say; throws when it didn't work. */
    private suspend fun book(channel: LiveChannel, program: EpgProgram?, stopAtMs: Long?): String {
        val title = titleOf(channel, program)
        val server = serverOf(channel.sourceId)
        val id = dispatcharrChannelId(channel) ?: throw IOException("No channel id")
        val settings = prefs.currentSettings()
        val ownOffset = settings.epgOffsetMinutes * 60_000L
        val offset = ownOffset + (prefs.currentPlaylists().firstOrNull { it.id == channel.sourceId }?.guideShiftMinutes ?: 0) * 60_000L
        val now = System.currentTimeMillis()
        // The server books the same airing twice when asked twice, and another TV may have asked.
        val list = DispatcharrEntry.parseList(call(server, RECORDINGS), now)
        changeEntries(server) { list }
        val same = list.any { e ->
            e.channelId == id && e.stopMs > now && (e.scheduled || e.recording) &&
                if (program != null) e.programStartMs == program.startMs - offset else e.startMs <= now
        }
        if (same) return text(R.string.iptv_rec_already_set, title)
        val full = program?.withRecordingGuideDetails(ownOffset) { repository.recordingProgramDetails(channel.key, it) }
        // Without its guide id the booking still works; only a series rule could book it again.
        val guide = if (program == null) null else runCatching { guideOf(server, id) }.getOrNull()
        val from = maxOf(program?.startMs ?: now, now)
        val to = stopAtMs ?: program?.stopMs ?: (now + 60 * 60_000L)
        val made = DispatcharrEntry.parse(call(server, RECORDINGS, "POST", dispatcharrBooking(id, from, to, full, title, offset, guide)), now)
        if (made != null) changeEntries(server) { all -> all.filterNot { it.id == made.id } + made }
        return if (from > now) text(R.string.iptv_dispatcharr_booked, title, SimpleDateFormat(if (settings.use24HourClock) "EEE HH:mm" else "EEE h:mm a", Locale.getDefault()).format(Date(from)))
        else text(R.string.iptv_dispatcharr_recording_now, title)
    }

    /** Cancels a booking; one that has started by now is stopped instead, keeping what it has. */
    fun cancel(booking: RecordingSchedule): String {
        val (playlistId, id) = dispatcharrIdParts(booking.id) ?: return ""
        attempt(booking.title) {
            val server = serverOf(playlistId)
            val now = try {
                DispatcharrEntry.parse(call(server, "$RECORDINGS$id/"), System.currentTimeMillis())
            } catch (gone: HttpFailure) {
                if (gone.code != 404) throw gone
                null
            }
            if (now != null && !now.scheduled) {
                if (now.recording) call(server, "$RECORDINGS$id/stop/", "POST")
                return@attempt text(R.string.iptv_guide_recording_stopped)
            }
            if (now != null) call(server, "$RECORDINGS$id/", "DELETE")
            changeEntries(server) { list -> list.filterNot { it.id == id } }
            text(if (booking.seriesId != null) R.string.iptv_dispatcharr_cancelled_series else R.string.iptv_sports_recording_cancelled)
        }
        return text(R.string.iptv_dispatcharr_cancelling)
    }

    /** Cancels the booking of the show starting at [startMs], if there is one. */
    fun cancel(channelKey: String, startMs: Long): Boolean = bookingFor(channelKey, startMs)?.let { cancel(it) } != null

    /**
     * Has the server record every airing of this show on the channel ([newOnly]: only new ones).
     * [guideTagsNew]: this guide marks new airings; one that never does would match nothing.
     */
    fun addSeries(channel: LiveChannel, program: EpgProgram, newOnly: Boolean, guideTagsNew: Boolean): String {
        val title = titleMarks(program.title).title.trim()
        val channelId = dispatcharrChannelId(channel)
        attempt(title) {
            val server = serverOf(channel.sourceId)
            val id = channelId ?: throw IOException("No channel id")
            val guide = guideOf(server, id) ?: return@attempt text(R.string.iptv_dispatcharr_no_guide, channel.name)
            call(server, SERIES, "POST", DispatcharrRule.request(guide, id, title, newOnly, untaggedIsNew = !guideTagsNew))
            // Saving a rule books nothing until the rules are gone through.
            call(server, "${SERIES}evaluate/", "POST", JSONObject().put("tvg_id", guide.tvgId))
            readRules(server)
            val list = DispatcharrEntry.parseList(call(server, RECORDINGS), System.currentTimeMillis())
            changeEntries(server) { list }
            val rule = DispatcharrRule(guide.tvgId, title, exact = true, newOnly = newOnly, channelId = id, sourceId = guide.sourceId)
            val booked = list.count { (it.scheduled || it.recording) && it.stopMs > it.readAtMs && rule.covers(it) }
            if (booked == 0) text(R.string.iptv_dispatcharr_series_none, title)
            else text(if (newOnly) R.string.iptv_dispatcharr_series_new else R.string.iptv_dispatcharr_series_all, title, booked)
        }
        return text(R.string.iptv_rec_schedule_saving)
    }

    /** Removes a rule and, on the server's side, the airings it booked that haven't started. */
    fun removeSeries(rule: SeriesRule): String {
        val source = ruleEntries.value.entries.firstOrNull { (id, list) -> list.any { it.id(id) == rule.id } } ?: return ""
        val old = source.value.first { it.id(source.key) == rule.id }
        attempt(rule.title) {
            val server = serverOf(source.key)
            val query = (server.base + SERIES).toHttpUrl().newBuilder().addQueryParameter("tvg_id", old.tvgId).addQueryParameter("title", old.title)
                .apply { old.sourceId?.let { addQueryParameter("epg_source_id", it.toString()) } }.build().encodedQuery
            call(server, "$SERIES?$query", "DELETE")
            lastRulesBody.remove(server.playlistId)
            ruleEntries.update { all -> all + (server.playlistId to all[server.playlistId].orEmpty() - old) }
            text(R.string.iptv_guide_stopped_recording_series, rule.title)
        }
        return text(R.string.iptv_dispatcharr_cancelling)
    }

    private fun guideOf(server: Server, channelId: Int): DispatcharrGuide? {
        val channel = JSONObject(call(server, "/api/channels/channels/$channelId/"))
        val id = channel.optInt("effective_epg_data_id").takeIf { it > 0 } ?: channel.optInt("epg_data_id").takeIf { it > 0 } ?: return null
        val guide = JSONObject(call(server, "/api/epg/epgdata/$id/"))
        val tvgId = if (guide.isNull("tvg_id")) "" else guide.optString("tvg_id")
        return DispatcharrGuide(tvgId.ifBlank { return null }, guide.optInt("epg_source").takeIf { it > 0 })
    }

    private fun serverOf(playlistId: String): Server = servers[playlistId] ?: throw IOException("No API key")

    private fun text(id: Int, vararg args: Any): String = context.inAppLanguage().getString(id, *args)

    private fun changeEntries(server: Server, invalidateRaw: Boolean = true, change: (List<DispatcharrEntry>) -> List<DispatcharrEntry>) {
        if (invalidateRaw) lastRecordingsBody.remove(server.playlistId)
        entries.update { all -> all + (server.playlistId to change(all[server.playlistId].orEmpty())) }
    }

    /** Asks a server to change something, then reads it again. The text [action] ends with is shown. */
    private fun attempt(title: String, action: suspend () -> String?) {
        scope.launch {
            try {
                action()?.let { LiveTvNotice.show(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                LiveTvNotice.show(text(R.string.iptv_dispatcharr_change_failed, title, reason(failure)))
            }
            refresh()
        }
    }

    private fun readRules(server: Server) {
        val body = call(server, SERIES)
        if (servers[server.playlistId] !== server) return
        if (body == lastRulesBody[server.playlistId]) return
        val list = DispatcharrRule.parseList(body)
        if (servers[server.playlistId] === server) {
            lastRulesBody[server.playlistId] = body
            ruleEntries.update { it + (server.playlistId to list) }
        }
    }

    private fun read(server: Server) {
        val now = System.currentTimeMillis()
        val result = runCatching {
            val body = call(server, RECORDINGS)
            val existing = entries.value[server.playlistId]
            val unchangedIdle = existing != null && body == lastRecordingsBody[server.playlistId] &&
                existing.none { it.recording || it.processing || (it.scheduled && it.stopMs <= now) }
            if (unchangedIdle) null else body to DispatcharrEntry.parseList(body, now)
        }
        if (servers[server.playlistId] !== server) return
        result.onSuccess { parsed ->
            synchronized(failing) { failing.remove(server.playlistId) }
            if (parsed != null) {
                lastRecordingsBody[server.playlistId] = parsed.first
                changeEntries(server, invalidateRaw = false) { _ -> parsed.second }
            }
            // Rules only add names and the Series tab: without them the recordings still show.
            runCatching { readRules(server) }
        }.onFailure { failure ->
            // The last list stays: a server that's restarting hasn't lost its recordings.
            if (!synchronized(failing) { failing.add(server.playlistId) }) return
            LiveTvLoadReport.add("Dispatcharr recordings on \"${server.name}\" not read: ${reason(failure)}")
            if ((failure as? HttpFailure)?.code in setOf(401, 403))
                LiveTvNotice.show(context.inAppLanguage().getString(R.string.iptv_dispatcharr_key_refused, server.name))
        }
    }

    private fun reason(failure: Throwable): String =
        (failure as? HttpFailure)?.message ?: failure.javaClass.simpleName

    private fun call(server: Server, path: String, method: String = "GET", body: JSONObject? = null): String {
        val content = if (method == "POST") body?.toString()?.toRequestBody("application/json".toMediaType()) ?: ByteArray(0).toRequestBody() else null
        val request = Request.Builder().url(server.base + path).header(KEY_HEADER, server.key).header("Accept", "application/json")
            .method(method, content).build()
        return http.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw HttpFailure(r.code)
            r.body?.string().orEmpty()
        }
    }

    /** Sooner while something records or is processed, and just after the next one is due to start or end. */
    private fun nextWaitMs(): Long {
        val all = entries.value.values.flatten()
        val now = System.currentTimeMillis()
        val usual = if (all.any { it.recording || it.processing }) RECORDING_POLL_MS else IDLE_POLL_MS
        val starts = all.filter { it.scheduled }.flatMap { e -> JUST_STARTED_MS.map { e.startMs + it } }
        val ends = all.filter { it.recording }.map { it.stopMs + JUST_ENDED_MS }
        val next = (starts + ends).map { it - now }.filter { it > 0 }.minOrNull()
        return minOf(usual, next ?: usual).coerceAtLeast(5_000L)
    }

    private fun watchAppOnScreen() {
        val app = context.applicationContext as? Application ?: return
        // Usually created by a screen that's already up, but the Calendar's plans can run without one.
        val process = android.app.ActivityManager.RunningAppProcessInfo().also(android.app.ActivityManager::getMyMemoryState)
        onScreen.value = process.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private val up = HashSet<Activity>()
            override fun onActivityStarted(a: Activity) { up += a; if (!onScreen.value) { onScreen.value = true; refresh() } }
            override fun onActivityStopped(a: Activity) { up -= a; onScreen.value = up.isNotEmpty() }
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityResumed(a: Activity) { up += a }
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        })
    }

    private companion object {
        const val KEY_HEADER = "X-API-Key"
        const val RECORDINGS = "/api/channels/recordings/"
        const val SERIES = "/api/channels/series-rules/"
        const val IDLE_POLL_MS = 120_000L
        const val RECORDING_POLL_MS = 30_000L
        /** When to look at a booking due to start: whether it has, and whether there's something to watch. */
        val JUST_STARTED_MS = listOf(5_000L, 20_000L)
        const val JUST_ENDED_MS = 2_000L
        const val FIRST_PIECES_MS = 20_000L
    }
}

/** Dispatcharr's own id for this channel: the number its Xtream link ends in (".../live/user/pass/83.ts"). */
internal fun dispatcharrChannelId(channel: LiveChannel): Int? =
    channel.url.substringBefore('?').substringAfterLast('/').substringBefore('.').toIntOrNull()
