package com.nuvio.tv.livetv.mui

import com.nuvio.tv.livetv.model.GuideRowCounts

/**
 * The guide's channel list going round and round. The rows of the list count on past either end of the [size] channels;
 * the first time round starts at [ORIGIN], so there is always more above it. A short list isn't looped: its row is its channel.
 */
internal data class GuideLoop(val size: Int, val loops: Boolean) {
    val rows: Int get() = if (loops) ORIGIN * 2 else size

    /** The row of channel [index] the first time round. */
    fun home(index: Int): Int = if (loops) ORIGIN + index else index

    /** The channel in [row]. */
    fun indexOf(row: Int): Int = if (loops) Math.floorMod(row - ORIGIN, size) else row

    /** The first time round a row's key is the channel's own, so a list that changes keeps its place. */
    fun key(row: Int, channelKey: String): String {
        val lap = if (loops) Math.floorDiv(row - ORIGIN, size) else 0
        return if (lap == 0) channelKey else "$lap|$channelKey"
    }

    /** The channels in the [count] rows from [first] on, each once. */
    fun window(first: Int, count: Int): List<Int> =
        if (loops) (first until first + count).map(::indexOf).distinct()
        else first.coerceIn(0, size).let { from -> (from until (from + count).coerceAtMost(size)).toList() }

    companion object {
        /** A multiple of 8, so the listings are read in the same blocks as in a list that starts at 0. */
        const val ORIGIN = 1_000_000

        /**
         * Only a list well past what's on screen goes round: a channel must never be in two rows at once, counting the
         * rows kept ready above and below, or the highlight could land on the wrong one.
         */
        fun of(size: Int, guideRows: Int): GuideLoop {
            val shown = GuideRowCounts.normalize(guideRows).takeIf { it != GuideRowCounts.AUTO } ?: 9
            return GuideLoop(size, size > maxOf(shown, 9) * 2)
        }
    }
}

/**
 * The row to put at the top so that row [to] shows with one more past it, or null when the list can stay where it is.
 * [first]: the first row wholly on screen; [whole]: how many are; [rows]: how many the list has.
 */
internal fun guideTopRow(to: Int, first: Int, whole: Int, rows: Int): Int? {
    val margin = if (whole >= 3) 1 else 0
    val above = (to - margin).coerceAtLeast(0)
    val below = (to + margin).coerceAtMost(rows - 1)
    return when {
        above < first -> above
        below > first + whole - 1 -> (below - whole + 1).coerceAtLeast(0)
        else -> null
    }
}
