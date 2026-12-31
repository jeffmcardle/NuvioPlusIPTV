package com.nuvio.tv.livetv.record

import com.nuvio.tv.livetv.model.EpgProgram
import com.nuvio.tv.livetv.model.LiveChannel
import com.nuvio.tv.livetv.model.descriptionText
import com.nuvio.tv.livetv.model.subTitle
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private const val BOOKING_PREFIX = "dispatcharr:"
private const val RULE_PREFIX = "dispatcharr-series:"

/** Booked on a Dispatcharr server ([DispatcharrRecordings.bookings]), not in this TV's own list. */
val RecordingSchedule.onServer: Boolean get() = id.startsWith(BOOKING_PREFIX)

/** A rule on a Dispatcharr server ([DispatcharrRecordings.rules]). */
val SeriesRule.onServer: Boolean get() = id.startsWith(RULE_PREFIX)

/** The id a recording on a server has in this app's lists, before and after it starts. */
internal fun dispatcharrId(playlistId: String, recordingId: Int) = "$BOOKING_PREFIX$playlistId:$recordingId"

/** [dispatcharrId], taken apart again. */
internal fun dispatcharrIdParts(id: String): Pair<String, Int>? {
    if (!id.startsWith(BOOKING_PREFIX)) return null
    return id.removePrefix(BOOKING_PREFIX).substringBeforeLast(':') to (id.substringAfterLast(':').toIntOrNull() ?: return null)
}

/** A rule's id without its playlist: the same for every playlist on that server. */
internal fun dispatcharrRuleKey(id: String, playlistId: String): String = id.removePrefix("$RULE_PREFIX$playlistId:")

/** The channel as saved with a schedule; one no longer in the playlist keeps only its number. */
internal fun dispatcharrSnapshot(playlistId: String, channelId: Int?, channel: LiveChannel?): ChannelSnapshot =
    channel?.let(ChannelSnapshot::of) ?: ChannelSnapshot("$playlistId|dispatcharr:${channelId ?: "any"}", playlistId, "", null, "", emptyMap(), null)

/** A show booked but not started, as the Scheduled list has it. [guideOffsetMs]: the guide's time shift on this TV. */
internal fun DispatcharrEntry.toSchedule(playlistId: String, channel: LiveChannel?, guideOffsetMs: Long, seriesId: String?): RecordingSchedule? {
    if (!scheduled || stopMs <= readAtMs) return null
    val from = if (programStartMs > 0) programStartMs + guideOffsetMs else startMs
    val to = if (programStopMs > 0) programStopMs + guideOffsetMs else stopMs
    return RecordingSchedule(
        id = dispatcharrId(playlistId, id), channel = dispatcharrSnapshot(playlistId, channelId, channel),
        title = title.ifBlank { channel?.name ?: "Dispatcharr" }, episode = episode, description = description,
        startMs = from, stopMs = to, useCatchup = false, seriesId = seriesId,
        preMs = (from - startMs).coerceAtLeast(0L), postMs = (stopMs - to).coerceAtLeast(0L),
    )
}

/** Which listings a channel has on the server: the server's own guide id, not the number its Xtream list gives out. */
internal data class DispatcharrGuide(val tvgId: String, val sourceId: Int?)

/** A series rule as the server keeps it. It has no id: the server finds it by these fields. */
internal data class DispatcharrRule(
    val tvgId: String,
    val title: String,
    val exact: Boolean,
    val newOnly: Boolean,
    val channelId: Int?,
    val sourceId: Int?,
) {
    fun id(playlistId: String) = "$RULE_PREFIX$playlistId:$tvgId|${sourceId ?: ""}|${channelId ?: ""}|$title"

    /** Whether this rule is what booked [entry] (or would have). */
    fun covers(entry: DispatcharrEntry): Boolean = exact && entry.title.equals(title, ignoreCase = true) &&
        (channelId == null || channelId == entry.channelId) && (tvgId.isEmpty() || entry.tvgId == null || tvgId == entry.tvgId)

    fun toSeries(playlistId: String, channel: LiveChannel?) = SeriesRule(
        id = id(playlistId), channel = dispatcharrSnapshot(playlistId, channelId, channel), title = title,
        newOnly = newOnly, matchKeyword = !exact,
    )

    companion object {
        fun parseList(body: String): List<DispatcharrRule> {
            val list = when (val json = JSONTokener(body).nextValue()) {
                is JSONArray -> json
                is JSONObject -> json.optJSONArray("rules")
                else -> null
            } ?: return emptyList()
            return (0 until list.length()).mapNotNull { list.optJSONObject(it) }.mapNotNull { o ->
                DispatcharrRule(
                    tvgId = if (o.isNull("tvg_id")) "" else o.optString("tvg_id"),
                    title = (if (o.isNull("title")) "" else o.optString("title")).ifBlank { return@mapNotNull null },
                    exact = o.optString("title_mode", "exact").ifBlank { "exact" }.equals("exact", ignoreCase = true),
                    newOnly = o.optString("mode").equals("new", ignoreCase = true),
                    channelId = o.optInt("channel_id").takeIf { it > 0 }, sourceId = o.optInt("epg_source_id").takeIf { it > 0 },
                )
            }
        }

        /** [untaggedIsNew]: the guide never says which airings are new, so all but marked repeats count. */
        fun request(guide: DispatcharrGuide, channelId: Int, title: String, newOnly: Boolean, untaggedIsNew: Boolean): JSONObject = JSONObject()
            .put("tvg_id", guide.tvgId).put("title", title).put("title_mode", "exact")
            .put("mode", if (newOnly) "new" else "all").put("channel_id", channelId)
            .apply {
                if (newOnly && untaggedIsNew) put("untagged_is_new", true)
                guide.sourceId?.let { put("epg_source_id", it) }
            }
    }
}

// Written exactly as the server writes them: it compares these as text to spot an airing already booked.
private val SERVER_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'+00:00'").withZone(ZoneOffset.UTC)
private val SEASON_EPISODE = Regex("""^S(\d+)\s*E(\d+)$""", RegexOption.IGNORE_CASE)

internal fun dispatcharrTime(ms: Long): String = SERVER_TIME.format(Instant.ofEpochMilli(ms))

/**
 * What to send to book [startMs]..[stopMs] on a channel. With a [show] the server adds its own extra
 * time before and after, and knows the airing again when a series rule finds it.
 */
internal fun dispatcharrBooking(channelId: Int, startMs: Long, stopMs: Long, show: EpgProgram?, title: String?, guideOffsetMs: Long, guide: DispatcharrGuide?): JSONObject {
    val program = show?.let { p ->
        JSONObject().put("title", title ?: p.title)
            .put("start_time", dispatcharrTime(p.startMs - guideOffsetMs)).put("end_time", dispatcharrTime(p.stopMs - guideOffsetMs))
            .apply {
                guide?.let { put("tvg_id", it.tvgId); it.sourceId?.let { source -> put("epg_source_id", source) } }
                p.subTitle?.takeIf { it.isNotBlank() }?.let { put("sub_title", it) }
                p.descriptionText?.takeIf { it.isNotBlank() }?.let { put("description", it) }
                p.episode?.trim()?.takeIf { it.isNotEmpty() }?.let { text ->
                    val numbers = SEASON_EPISODE.find(text)?.groupValues
                    if (numbers != null) put("season", numbers[1].toInt()).put("episode", numbers[2].toInt()) else put("onscreen_episode", text)
                }
            }
    }
    return JSONObject().put("channel", channelId).put("start_time", dispatcharrTime(startMs)).put("end_time", dispatcharrTime(stopMs))
        .put("custom_properties", JSONObject().apply { program?.let { put("program", it) } })
}
