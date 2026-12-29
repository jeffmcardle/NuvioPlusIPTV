package com.nuvio.tv.livetv.ui

import com.nuvio.tv.livetv.model.ChannelGroup
import com.nuvio.tv.livetv.model.ChannelPlacement
import com.nuvio.tv.livetv.model.EpgProgram
import com.nuvio.tv.livetv.model.LiveChannel
import org.junit.Assert.assertEquals
import org.junit.Test

/** The guide over the picture lists every channel, whichever group is open in the guide. */
class GuideOverStreamChannelsTest {
    private fun channel(key: String, group: String, number: Int) =
        LiveChannel(key, "p", "Playlist", key, null, null, null, group, group, number, "https://example.test/$key")

    private val news = channel("news", "p|News", 10)
    private val sports = channel("sports", "p|Sports", 20)
    private val all = listOf(news, sports)

    @Test fun aCategoryOrSearchStillListsEverything() {
        for (id in listOf("p|News", ChannelGroup.FAVORITES, ChannelGroup.SEARCH)) {
            val ui = LiveTvUiState(selectedGroupId = id, channels = listOf(news), allVisibleChannels = all)
            assertEquals(all, ui.guideOverStreamChannels(false))
        }
    }

    @Test fun allChannelsKeepsTheOrderTheGuideShows() {
        val ui = LiveTvUiState(selectedGroupId = ChannelGroup.ALL, channels = all.reversed(), allVisibleChannels = all)
        assertEquals(all.reversed(), ui.guideOverStreamChannels(false))
    }

    @Test fun sequentialNumbersCountThroughTheWholeList() {
        val ui = LiveTvUiState(selectedGroupId = "p|News", channels = listOf(news), allVisibleChannels = all)
        assertEquals(listOf(1, 2), ui.guideOverStreamChannels(true).map { it.number })
        assertEquals(listOf(10, 20), ui.guideOverStreamChannels(false).map { it.number })
    }

    @Test fun thePlayingChannelIsFoundEvenFromACopy() {
        val ui = LiveTvUiState(selectedGroupId = "custom:mine", allVisibleChannels = all)
        assertEquals(1, ui.guideOverStreamRow(all, "sports"))
        assertEquals(1, ui.guideOverStreamRow(all, ChannelPlacement.keyFor("sports", "custom:mine")))
        assertEquals(-1, ui.guideOverStreamRow(all, "gone"))
        assertEquals(-1, ui.guideOverStreamRow(all, null))
    }

    @Test fun theListGoesRoundPastEitherEnd() {
        fun shown(position: Int, size: Int) = guideOverStreamPositions(position, size).map { Math.floorMod(it, size) }
        assertEquals(listOf(3, 4, 5, 6), shown(4, 10))
        assertEquals(listOf(8, 9, 0, 1), shown(9, 10))
        assertEquals(listOf(9, 0, 1, 2), shown(10, 10))
        assertEquals(listOf(9, 0, 1, 2), shown(0, 10))
        assertEquals(listOf(8, 9, 0, 1), shown(-1, 10))
    }

    @Test fun aListThatFitsShowsEachChannelOnce() {
        for (position in -5..5) assertEquals(listOf(0, 1, 2), guideOverStreamPositions(position, 3).toList())
        assertEquals(emptyList<Int>(), guideOverStreamPositions(0, 0).toList())
        assertEquals(4, guideOverStreamPositions(2, 4).count())
    }

    @Test fun thePlayingChannelsCopyIsFoundInYourGroup() {
        val mine = channel(ChannelPlacement.keyFor("sports", "custom:mine"), "custom:mine", 1)
        val ui = LiveTvUiState(allVisibleChannels = all)
        assertEquals(1, ui.guideOverStreamRow(listOf(news, mine), "sports"))
    }

    @Test fun allChannelsIsAlwaysACategoryAndLockedOnesAreNot() {
        val groups = listOf(
            ChannelGroup(ChannelGroup.SEARCH, "Search", 3), ChannelGroup("news", "News", 4),
            ChannelGroup("adult", "Adult", 5, locked = true), ChannelGroup("empty", "Empty", 0),
        )
        assertEquals(listOf(ChannelGroup.ALL, "news"), groups.guideOverStreamGroups("All", 9).map { it.id })
        val withAll = groups + ChannelGroup(ChannelGroup.ALL, "All", 9)
        assertEquals(listOf("news", ChannelGroup.ALL), withAll.guideOverStreamGroups("All", 9).map { it.id })
    }

    @Test fun leftGoesBackOnlyAsFarAsNow() {
        assertEquals(true, guideOverStreamAhead(EpgProgram(200, 300, "Later"), 200, 100))
        assertEquals(false, guideOverStreamAhead(EpgProgram(50, 150, "On now"), 100, 100))
        assertEquals(true, guideOverStreamAhead(null, 200, 100))
        assertEquals(false, guideOverStreamAhead(null, 100, 100))
    }
}
