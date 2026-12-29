package com.nuvio.tv.livetv.mui

import com.nuvio.tv.livetv.model.GuideRowCounts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideLoopTest {
    private val loop = GuideLoop(100, loops = true)

    @Test fun goesRoundPastEitherEnd() {
        assertEquals(0, loop.indexOf(loop.home(0)))
        assertEquals(99, loop.indexOf(loop.home(0) - 1))
        assertEquals(0, loop.indexOf(loop.home(99) + 1))
    }

    @Test fun everyRowHasItsOwnKeyAndTheFirstRoundKeepsTheChannels() {
        assertEquals("a", loop.key(loop.home(0), "a"))
        assertEquals("1|a", loop.key(loop.home(0) + 100, "a"))
        assertEquals("-1|a", loop.key(loop.home(0) - 100, "a"))
    }

    @Test fun aShortListStaysPut() {
        val short = GuideLoop.of(8, GuideRowCounts.AUTO)
        assertFalse(short.loops)
        assertEquals(8, short.rows)
        assertEquals(3, short.indexOf(short.home(3)))
        assertTrue(GuideLoop.of(100, GuideRowCounts.AUTO).loops)
    }

    @Test fun listingsAreReadFromBothEnds() {
        assertEquals(listOf(98, 99, 0, 1), loop.window(loop.home(0) - 2, 4))
        assertEquals(listOf(0, 1, 2), GuideLoop(3, loops = false).window(-8, 40))
        assertEquals(emptyList<Int>(), GuideLoop(0, loops = false).window(-8, 40))
    }

    @Test fun theListMovesFromTheSecondRowFromTheEdge() {
        assertNull(guideTopRow(to = 14, first = 10, whole = 6, rows = 100))
        assertEquals(11, guideTopRow(to = 15, first = 10, whole = 6, rows = 100))
        assertNull(guideTopRow(to = 11, first = 10, whole = 6, rows = 100))
        assertEquals(9, guideTopRow(to = 10, first = 10, whole = 6, rows = 100))
    }

    @Test fun theEndsOfAShortListAreReached() {
        assertNull(guideTopRow(to = 0, first = 0, whole = 6, rows = 8))
        assertNull(guideTopRow(to = 7, first = 2, whole = 6, rows = 8))
    }
}
