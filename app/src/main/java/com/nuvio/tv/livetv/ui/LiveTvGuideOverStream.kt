package com.nuvio.tv.livetv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.livetv.data.CatchupUrlBuilder
import com.nuvio.tv.livetv.model.EpgProgram
import com.nuvio.tv.livetv.model.LiveChannel
import com.nuvio.tv.livetv.mui.MuiScale
import com.nuvio.tv.livetv.mui.MuiText
import kotlinx.coroutines.delay

private const val ROWS = 4
private const val SLOT_MS = 30 * 60_000L
private const val SPAN_MS = 5 * SLOT_MS
private val NAME_WIDTH = 230.dp
private val ROW_HEIGHT = 58.dp
private val TILE = RoundedCornerShape(12.dp)
private val Cobalt = Color(0xFF002F75)
private val CobaltBright = Color(0xFF0047AB)
/** Cobalt light enough to read as small text on the dark fade. */
private val CobaltText = Color(0xFF5286E0)

/** Pale blue the unselected tiles are tinted with. */
private val GlassTint = Color(0xFF8AB0F0)

/** A frosted tile: see-through, tinted blue, barely lit from the top, with a thin edge. No real blur: too dear over live video. */
private fun Modifier.glass(selected: Boolean = false, strength: Float = 1f): Modifier = clip(TILE)
    .background(
        if (selected) Brush.horizontalGradient(listOf(CobaltBright, Cobalt))
        else Brush.verticalGradient(listOf(GlassTint.copy(alpha = 0.15f * strength), GlassTint.copy(alpha = 0.11f * strength)))
    )
    .border(
        1.dp,
        Brush.verticalGradient(
            if (selected) listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.03f))
            else listOf(GlassTint.copy(alpha = 0.22f * strength), GlassTint.copy(alpha = 0.10f * strength))
        ),
        TILE
    )

private fun halfHour(ms: Long) = ms - Math.floorMod(ms, SLOT_MS)

/**
 * A short time grid over the playing video: the video stays full screen behind a fade from the bottom.
 * Up / Down: channels. Left / Right: shows. OK: watch (or replay a past show with catch-up). Back closes.
 */
@Composable
internal fun LiveTvGuideOverStream(viewModel: LiveTvViewModel, onClose: () -> Unit) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val programs by viewModel.programs.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val playback by viewModel.playbackState.collectAsStateWithLifecycle()
    val now by viewModel.now.collectAsStateWithLifecycle()
    val channels = ui.channels
    val use24h = settings.use24HourClock
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl

    var index by remember { mutableIntStateOf(0) }
    var cursor by remember { mutableLongStateOf(now) }
    var activity by remember { mutableIntStateOf(0) }
    var okDown by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }

    // Open on the group the playing channel is in, with that channel highlighted.
    LaunchedEffect(Unit) {
        val playing = viewModel.channelByKey(playback.channelKey) ?: return@LaunchedEffect
        val group = runCatching { viewModel.groupToShow(playing) }.getOrNull() ?: return@LaunchedEffect
        if (group != viewModel.uiState.value.selectedGroupId) viewModel.selectGroup(group)
    }
    LaunchedEffect(ui.selectedGroupId, channels.size) {
        val at = channels.indexOfFirst { it.key == ui.rowKey(playback.channelKey) }
        if (at >= 0) index = at
    }
    LaunchedEffect(Unit) { delay(60); runCatching { focus.requestFocus() } }
    LaunchedEffect(activity) { delay(20_000); onClose() }

    val row = index.coerceIn(0, (channels.size - 1).coerceAtLeast(0))
    ChannelGuideWindow(viewModel, channels, row, now, settings.epgOffsetMinutes)

    fun showAt(ch: LiveChannel, at: Long): EpgProgram? = programs[ch.key]?.firstOrNull { at >= it.startMs && at < it.stopMs }
    val channel = channels.getOrNull(row)
    val show = channel?.let { showAt(it, cursor) }
    // The times start at the half hour before now, and page along with the highlighted show.
    val base = halfHour(now)
    val start = when {
        cursor < base -> halfHour(cursor)
        cursor >= base + SPAN_MS - SLOT_MS -> halfHour(cursor) - SLOT_MS
        else -> base
    }
    val end = start + SPAN_MS

    fun step(forward: Boolean) {
        val list = channel?.let { programs[it.key] }.orEmpty()
        val next = if (forward) list.firstOrNull { it.startMs > cursor } else list.lastOrNull { it.stopMs <= cursor }
        cursor = when {
            // A long gap in the listings: move half an hour, so the times never jump past what's between.
            forward -> minOf(next?.startMs ?: Long.MAX_VALUE, (show?.stopMs ?: (cursor + SLOT_MS)))
            next != null && cursor - next.stopMs <= SLOT_MS -> maxOf(next.startMs, next.stopMs - SLOT_MS)
            else -> cursor - SLOT_MS
        }
    }

    fun activate() {
        val ch = channel ?: return
        val p = show
        if (p != null && p.stopMs <= now && CatchupUrlBuilder.isAvailable(ch, p, now)) {
            if (viewModel.playCatchup(ch, p)) onClose()
        } else {
            if (ch.key != playback.channelKey || playback.catchupTitle != null) viewModel.preview(ch)
            onClose()
        }
    }

    MuiScale(force = true) {
        Box(
            Modifier
                .fillMaxSize()
                .focusRequester(focus)
                .onPreviewKeyEvent { e ->
                    // Back closes on release, so the whole press stays here and never reaches full screen's Back.
                    if (e.key == Key.Back) {
                        if (e.type == KeyEventType.KeyUp) onClose()
                        return@onPreviewKeyEvent true
                    }
                    val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                    if (e.type == KeyEventType.KeyUp) {
                        // Only an OK pressed while the guide was open counts.
                        if (ok && okDown) { okDown = false; activate() }
                        return@onPreviewKeyEvent ok
                    }
                    activity++
                    val last = (channels.size - 1).coerceAtLeast(0)
                    when (e.key) {
                        Key.DirectionUp, Key.ChannelUp -> index = (row - 1).coerceAtLeast(0)
                        Key.DirectionDown, Key.ChannelDown -> index = (row + 1).coerceAtMost(last)
                        Key.DirectionLeft -> step(forward = rtl)
                        Key.DirectionRight -> step(forward = !rtl)
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> if (e.nativeKeyEvent.repeatCount == 0) okDown = true
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                }
                .focusable()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.24f to Color.Transparent,
                        0.44f to Color.Black.copy(alpha = 0.68f),
                        0.60f to Color.Black.copy(alpha = 0.82f),
                        1f to Color.Black.copy(alpha = 0.94f)
                    )
                )
        ) {
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 56.dp, end = 56.dp, bottom = 36.dp)) {
                // The title header, straight on the fade, with the group these channels come from.
                Column {
                    val group = ui.groups.firstOrNull { it.id == ui.selectedGroupId }?.title
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (group != null) MuiText(group.uppercase(), size = 12, color = Color.White.copy(alpha = 0.7f), strong = true)
                        if (show != null && now >= show.startMs && now < show.stopMs) {
                            MuiText("ON NOW", size = 12, color = CobaltText, strong = true)
                        }
                    }
                    MuiText(show?.let { titleMarks(it.title).title } ?: channel?.name.orEmpty(), size = 32, strong = true)
                    MuiText(
                        listOfNotNull(show?.let { formatRange(it.startMs, it.stopMs, use24h) }, channel?.name).joinToString("  ·  "),
                        size = 15, color = Color.White.copy(alpha = 0.7f)
                    )
                }
                Spacer(Modifier.height(12.dp))
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val track: Dp = maxWidth - NAME_WIDTH - 8.dp
                    fun x(ms: Long): Dp = track * ((ms - start).toFloat() / SPAN_MS)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.fillMaxWidth().height(24.dp)) {
                            for (i in 0 until (SPAN_MS / SLOT_MS).toInt()) {
                                val t = start + i * SLOT_MS
                                MuiText(
                                    formatClock(t, use24h),
                                    Modifier.offset(x = NAME_WIDTH + 8.dp + x(t)).align(Alignment.CenterStart),
                                    size = 13, color = Color.White.copy(alpha = 0.6f)
                                )
                            }
                            if (now in start until end) {
                                Box(
                                    Modifier.offset(x = NAME_WIDTH + 8.dp + x(now)).clip(RoundedCornerShape(50))
                                        .background(Brush.horizontalGradient(listOf(CobaltBright, Cobalt)))
                                        .padding(horizontal = 9.dp, vertical = 3.dp)
                                ) { MuiText(formatClock(now, use24h), size = 12, color = Color.White, strong = true) }
                            }
                        }
                        // The highlight sits on the second row, except at either end of the group.
                        val top = (row - 1).coerceIn(0, (channels.size - ROWS).coerceAtLeast(0))
                        for (i in top until minOf(channels.size, top + ROWS)) {
                            val ch = channels[i]
                            val rowSelected = i == row
                            Row(Modifier.height(ROW_HEIGHT), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    Modifier.width(NAME_WIDTH).fillMaxHeight().glass(strength = if (rowSelected) 1.5f else 1f)
                                        .padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (settings.showChannelNumbers) MuiText(
                                        ch.number?.toString() ?: (i + 1).toString(),
                                        size = 13, color = if (rowSelected) CobaltText else Color.White.copy(alpha = 0.55f)
                                    )
                                    if (settings.showChannelLogos) ChannelLogo(ch.logo, backup = ch.logoBackup, size = 34.dp)
                                    MuiText(ch.name, Modifier.weight(1f), size = 15)
                                }
                                Box(Modifier.width(track).fillMaxHeight()) {
                                    val visible = programs[ch.key].orEmpty().filter { it.stopMs > start && it.startMs < end }
                                    if (visible.isEmpty()) {
                                        Box(Modifier.fillMaxSize().glass(rowSelected, 0.6f).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                                            MuiText("No information", size = 14, color = if (rowSelected) Color.White else Color.White.copy(alpha = 0.55f))
                                        }
                                    }
                                    visible.forEach { p ->
                                        val from = x(maxOf(p.startMs, start))
                                        val width = x(minOf(p.stopMs, end)) - from - 4.dp
                                        if (width <= 2.dp) return@forEach
                                        val selected = rowSelected && p.startMs == show?.startMs
                                        val past = p.stopMs <= now
                                        Column(
                                            Modifier.offset(x = from).width(width).fillMaxHeight()
                                                .glass(selected, if (past) 0.5f else 1f)
                                                .padding(horizontal = 12.dp.coerceAtMost(width / 4)),
                                            verticalArrangement = Arrangement.Center
                                        ) {
                                            val text = if (selected) Color.White else Color.White.copy(alpha = if (past) 0.5f else 1f)
                                            MuiText(titleMarks(p.title).title, size = 15, color = text, strong = selected)
                                            MuiText(formatRange(p.startMs, p.stopMs, use24h), size = 11, color = text.copy(alpha = 0.65f))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (now in start until end) {
                        Box(
                            Modifier.offset(x = NAME_WIDTH + 8.dp + x(now), y = 30.dp).width(2.dp)
                                .height((ROW_HEIGHT + 6.dp) * minOf(ROWS, channels.size))
                                .background(CobaltBright)
                        )
                    }
                }
            }
        }
    }
}
