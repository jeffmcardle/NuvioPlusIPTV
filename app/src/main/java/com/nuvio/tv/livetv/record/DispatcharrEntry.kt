package com.nuvio.tv.livetv.record

import com.nuvio.tv.livetv.model.LiveChannel
import com.nuvio.tv.livetv.model.SUB_TITLE_MARK
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** One recording as Dispatcharr's API lists it. */
internal data class DispatcharrEntry(
    val id: Int,
    val channelId: Int,
    /** The booked window, padding included. */
    val startMs: Long,
    val stopMs: Long,
    val status: String,
    val title: String,
    val episode: String?,
    val description: String?,
    val programStartMs: Long,
    val programStopMs: Long,
    val startedAtMs: Long,
    val endedAtMs: Long?,
    val sizeBytes: Long,
    /** The finished file is ready (its status can still say "recording" for a while). */
    val fileReady: Boolean,
    val hasLink: Boolean,
    val remuxFailed: Boolean,
    val readAtMs: Long,
    /** The server's guide id of the show's channel. */
    val tvgId: String? = null,
    /** Comskip's list of commercial breaks, put there by the server's own helper: Dispatcharr only gives their number. */
    val commercials: String? = null,
) {
    val scheduled: Boolean get() = status.isEmpty() || status == "scheduled"
    /** By the server's word, which it keeps to until the finished file is made: see [processing]. */
    val recording: Boolean get() = status == "recording" && !fileReady
    /**
     * Over, but the server is still making the finished file from its pieces (they play meanwhile).
     * It has no status for this: one that ran to its end still says "recording", so its booked end tells.
     */
    val processing: Boolean get() = !fileReady && hasLink && !remuxFailed &&
        ((status == "recording" && readAtMs >= stopMs) || status == "stopped")

    fun playUrl(base: String): String = "$base/api/channels/recordings/$id/" + if (fileReady) "file/" else "hls/index.m3u8"

    /** Null while it's only booked. */
    fun toRecording(playlistId: String, base: String, channel: LiveChannel?, interruptedNote: String, guideOffsetMs: Long = 0L): LiveTvRecording? {
        if (scheduled || (status == "stopped" && !hasLink)) return null
        val playable = hasLink && !remuxFailed && (sizeBytes != 0L || recording || !fileReady)
        val underWay = recording && readAtMs < stopMs
        // The server's end time is when the file was ready, minutes after the recording itself stopped.
        val end = minOf(endedAtMs ?: if (underWay) readAtMs else stopMs, stopMs).coerceAtLeast(startedAtMs)
        return LiveTvRecording(
            id = dispatcharrId(playlistId, id),
            channelKey = channel?.key ?: "$playlistId|dispatcharr:$channelId",
            channelName = channel?.name.orEmpty(), channelLogo = channel?.logo,
            title = title.ifBlank { channel?.name ?: "Dispatcharr" }, episode = episode, description = description,
            programStartMs = if (programStartMs > 0) programStartMs + guideOffsetMs else 0L,
            programStopMs = if (programStopMs > 0) programStopMs + guideOffsetMs else 0L,
            startedAtMs = startedAtMs, stopAtMs = stopMs, endedAtMs = if (underWay) null else end,
            status = when {
                underWay -> RecordingStatus.RECORDING
                status == "failed" || !playable -> RecordingStatus.FAILED
                else -> RecordingStatus.DONE
            },
            durationSec = ((end - startedAtMs) / 1000.0).coerceAtLeast(0.0),
            sizeBytes = sizeBytes.coerceAtLeast(0L),
            problem = interruptedNote.takeIf { status == "interrupted" || status == "failed" || (!recording && !playable) },
            dir = "", detectedCommercials = commercials, groupId = channel?.groupId, group = channel?.group,
            remote = RemoteRecording(playlistId, id, playUrl(base), fileReady), processing = processing,
        )
    }

    companion object {
        fun parseList(body: String, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): List<DispatcharrEntry> {
            val json = JSONTokener(body).nextValue()
            val list = json as? JSONArray ?: (json as? JSONObject)?.optJSONArray("results") ?: error("Not a list of recordings")
            return (0 until list.length()).mapNotNull { i -> list.optJSONObject(i)?.let { of(it, nowMs, zone) } }
        }

        fun parse(body: String, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): DispatcharrEntry? = of(JSONObject(body), nowMs, zone)

        private fun of(o: JSONObject, nowMs: Long, zone: ZoneId): DispatcharrEntry? {
            val start = instant(o.text("start_time")) ?: return null
            val stop = instant(o.text("end_time")) ?: return null
            val id = o.optInt("id").takeIf { it > 0 } ?: return null
            val props = o.optJSONObject("custom_properties") ?: JSONObject()
            val program = props.optJSONObject("program") ?: JSONObject()
            val startedText = props.text("started_at")
            val startedInstant = instant(startedText)
            val clock = if (startedInstant == null) startedText?.let { serverZone(it, start, stop, zone) } else null
            val started = startedInstant ?: clock?.second ?: start
            val sub = program.text("sub_title")
            val about = program.text("description") ?: props.text("description")
            val season = program.optInt("season")
            val number = program.optInt("episode")
            val link = props.text("file_url")
            return DispatcharrEntry(
                id = id, channelId = o.optInt("channel"), startMs = start, stopMs = stop,
                status = props.text("status").orEmpty().lowercase(),
                title = program.text("title").orEmpty(),
                episode = if (season > 0 && number > 0) "S$season E$number" else program.text("onscreen_episode"),
                description = if (sub != null) "$SUB_TITLE_MARK$sub" + (about?.let { "\n$it" } ?: "") else about,
                programStartMs = instant(program.text("start_time")) ?: 0L,
                programStopMs = instant(program.text("end_time")) ?: 0L,
                startedAtMs = started,
                endedAtMs = props.text("ended_at")?.let { text ->
                    (instant(text) ?: if (clock != null) serverTime(text, clock.first) else serverZone(text, start, stop + LATE_END_MS, zone)?.second)
                        ?.takeIf { it in started..(stop + LATE_END_MS) }
                },
                sizeBytes = if (props.has("bytes_written")) props.optLong("bytes_written") else -1L,
                fileReady = link?.contains("/file") == true, hasLink = link != null,
                remuxFailed = props.has("remux_success") && !props.optBoolean("remux_success"),
                readAtMs = nowMs, tvgId = program.text("tvg_id"),
                commercials = (props.opt("nuvio_edl") as? String)?.takeIf { it.length <= RecordingCommercials.MAX_EDL_BYTES },
            )
        }

        private fun JSONObject.text(name: String): String? =
            if (isNull(name)) null else optString(name).trim().ifEmpty { null }

        private fun instant(text: String?): Long? =
            text?.let { runCatching { OffsetDateTime.parse(it.replace(' ', 'T')).toInstant().toEpochMilli() }.getOrNull() }

        private fun serverTime(text: String, zone: ZoneId): Long? =
            runCatching { LocalDateTime.parse(text.replace(' ', 'T')).atZone(zone).toInstant().toEpochMilli() }.getOrNull()

        /**
         * A time the server wrote without its zone: this TV's or UTC, whichever puts it closest to
         * [expected], when it was due. Being inside the booking isn't enough: in a long one both can be.
         */
        private fun serverZone(text: String, expected: Long, latest: Long, zone: ZoneId): Pair<ZoneId, Long>? =
            listOf(zone, ZoneOffset.UTC).mapNotNull { z -> serverTime(text, z)?.let { z to it } }
                .filter { (_, ms) -> ms in (expected - EARLY_MS)..latest }
                .minByOrNull { (_, ms) -> kotlin.math.abs(ms - expected) }

        private const val EARLY_MS = 60_000L
        private const val LATE_END_MS = 60 * 60_000L
    }
}
