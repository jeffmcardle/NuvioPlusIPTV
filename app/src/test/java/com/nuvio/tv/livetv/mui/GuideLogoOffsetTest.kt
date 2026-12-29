package com.nuvio.tv.livetv.mui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class GuideLogoOffsetTest {
    @Test
    fun `the logo sits in the middle of the whole tile`() {
        assertEquals(88.5f, guideLogoOffset(tile = 269.dp, logo = 92.dp, before = 48.dp, after = 62.dp).value, 0.01f)
    }

    @Test
    fun `it moves over only as far as the marks need`() {
        assertEquals(71f, guideLogoOffset(tile = 269.dp, logo = 92.dp, before = 48.dp, after = 106.dp).value, 0.01f)
    }

    @Test
    fun `it never covers the number`() {
        assertEquals(48f, guideLogoOffset(tile = 150.dp, logo = 92.dp, before = 48.dp, after = 40.dp).value, 0.01f)
    }
}
