package com.nuvio.tv.livetv.ui

import androidx.compose.foundation.background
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.R
import com.nuvio.tv.ui.screens.settings.MemoryBudget
import com.nuvio.tv.livetv.model.ChannelGroup
import com.nuvio.tv.livetv.model.ChannelPlacement
import com.nuvio.tv.livetv.model.EpgProgram
import com.nuvio.tv.livetv.model.LiveChannel
import com.nuvio.tv.livetv.model.teams
import com.nuvio.tv.livetv.mui.MuiGlass
import com.nuvio.tv.livetv.mui.MuiScale
import com.nuvio.tv.livetv.mui.MuiText
import com.nuvio.tv.livetv.mui.guideSquiggle
import com.nuvio.tv.livetv.mui.muiGlass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val ROWS = 4
private const val SLOT_MS = 30 * 60_000L
private const val SPAN_MS = 5 * SLOT_MS
private val NAME_WIDTH = 230.dp
private val GROUP_WIDTH = 250.dp
/** How long the highlight rests on a category before its channels show: the same as in the full guide. */
private const val GROUP_PREVIEW_MS = 350L
private val TIMES_HEIGHT = 24.dp
private val ROW_HEIGHT = 58.dp
private val ROW_GAP = 6.dp
private val SQUIGGLE_HEIGHT = 12.dp
private val TILE = RoundedCornerShape(12.dp)
private val PILL_SHAPE = RoundedCornerShape(50)
private val MINI_GUIDE_FADE = Brush.verticalGradient(
    0f to Color.Transparent,
    0.24f to Color.Transparent,
    0.44f to Color.Black.copy(alpha = 0.68f),
    0.60f to Color.Black.copy(alpha = 0.82f),
    1f to Color.Black.copy(alpha = 0.94f),
)
private val CobaltBright = MuiGlass.CobaltBright
private val CobaltText = MuiGlass.CobaltText

private fun Modifier.glass(selected: Boolean = false, strength: Float = 1f): Modifier = clip(TILE).muiGlass(TILE, selected, strength)

/** Every channel, whichever group is open in the guide. The open group itself is left alone. */
internal fun LiveTvUiState.guideOverStreamChannels(sequentialNumbers: Boolean): List<LiveChannel> {
    // The guide's own copy when it has All channels open: it carries your order.
    if (selectedGroupId == ChannelGroup.ALL && channels.isNotEmpty()) return channels
    val all = allRows?.channels ?: allVisibleChannels
    return if (sequentialNumbers) all.mapIndexed { i, c -> if (c.number == i + 1) c else c.copy(number = i + 1) } else all
}

/**
 * The categories to pick from. All channels is always there, even when it's switched off in the settings: it's what the
 * guide opens on. Locked ones are left out, as there is nowhere to type the PIN here.
 */
internal fun List<ChannelGroup>.guideOverStreamGroups(allTitle: String, allCount: Int): List<ChannelGroup> {
    val listed = filter { it.id == ChannelGroup.ALL || (it.id != ChannelGroup.SEARCH && it.count > 0 && !it.locked) }
    return if (listed.any { it.id == ChannelGroup.ALL }) listed
    else listOf(ChannelGroup(ChannelGroup.ALL, allTitle, allCount, special = true)) + listed
}

/** The highlight is on something later than now, so there is something to go back to. */
internal fun guideOverStreamAhead(show: EpgProgram?, cursor: Long, now: Long): Boolean = (show?.startMs ?: cursor) > now

/** Where [playing] is in [rows], or -1. A copy in one of your groups counts as the channel itself. */
internal fun LiveTvUiState.guideOverStreamRow(rows: List<LiveChannel>, playing: String?): Int {
    val key = playing?.let { ChannelPlacement.baseKeyOf(it) } ?: return -1
    val row = rowKey(key, allRows)
    val at = rows.indexOfFirst { it.key == row }
    return if (at >= 0) at else rows.indexOfFirst { ChannelPlacement.baseKeyOf(it.key).let { base -> base == key || base == row } }
}

/**
 * The rows on screen around [position], which runs on past either end of a list of [size] channels: the channel in a
 * row is its position modulo [size]. The highlight sits on the second row. A list that fits on screen stays put.
 */
internal fun guideOverStreamPositions(position: Int, size: Int): IntRange =
    if (size > ROWS) position - 1..position + ROWS - 2 else 0 until size

/** A wavy line across the guide: above it the last channel, below it the first. */
@Composable
private fun Squiggle(modifier: Modifier) = Box(modifier.guideSquiggle(SQUIGGLE_HEIGHT))

@Composable
private fun groupTitle(group: ChannelGroup): String =
    if (group.id == ChannelGroup.RECENT) stringResource(R.string.mui_recents) else group.title

/** The categories, level with the channels beside them and going round the same way. */
@Composable
private fun GroupColumn(groups: List<ChannelGroup>, index: Int, openId: String, showCounts: Boolean) {
    Column(Modifier.width(GROUP_WIDTH), verticalArrangement = Arrangement.spacedBy(ROW_GAP)) {
        Spacer(Modifier.height(TIMES_HEIGHT))
        val positions = guideOverStreamPositions(index, groups.size)
        fun startsOver(at: Int) = at != positions.first && Math.floorMod(at, groups.size) == 0
        val rowHeight = if (positions.any { startsOver(it) }) ROW_HEIGHT - (SQUIGGLE_HEIGHT + ROW_GAP) / ROWS else ROW_HEIGHT
        for (at in positions) {
            val group = groups[Math.floorMod(at, groups.size)]
            val selected = Math.floorMod(at, groups.size) == Math.floorMod(index, groups.size)
            if (startsOver(at)) Squiggle(Modifier.fillMaxWidth().height(SQUIGGLE_HEIGHT))
            Row(
                Modifier.fillMaxWidth().height(rowHeight).glass(selected, MuiGlass.GROUP)
                    // The category showing keeps a touch of the highlight.
                    .then(if (group.id == openId && !selected) Modifier.background(CobaltBright.copy(alpha = 0.45f)) else Modifier)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MuiText(groupTitle(group), Modifier.weight(1f), size = 15, color = Color.White, strong = selected)
                if (showCounts) MuiText("${group.count}", size = 13, color = Color.White.copy(alpha = if (selected) 1f else 0.6f))
            }
        }
    }
}

private fun halfHour(ms: Long) = ms - Math.floorMod(ms, SLOT_MS)

/**
 * A short time grid over the playing video: the video stays full screen behind a fade from the bottom.
 * Up / Down: channels, round and round. Right: later shows. Left: back to what's on now, and from there the categories,
 * which show their channels as the highlight rests on them; OK or Right goes on to those channels. OK: watch. Back closes the categories, then the guide.
 */
@Composable
internal fun LiveTvGuideOverStream(viewModel: LiveTvViewModel, onClose: () -> Unit) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val programs by viewModel.programs.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val playback by viewModel.playbackState.collectAsStateWithLifecycle()
    val now by viewModel.now.collectAsStateWithLifecycle()
    val recordingSpans by rememberRecordingSpans(viewModel)
    val allChannels = remember(ui, settings.sequentialNumbers) { ui.guideOverStreamChannels(settings.sequentialNumbers) }
    // The category picked and its channels; null: every channel.
    var picked by remember { mutableStateOf<Pair<ChannelGroup, List<LiveChannel>>?>(null) }
    val channels = picked?.second ?: allChannels
    val allTitle = stringResource(R.string.iptv_settings_all_channels)
    val groups = remember(ui.groups, allTitle, allChannels.size) { ui.groups.guideOverStreamGroups(allTitle, allChannels.size) }
    var groupsOpen by remember { mutableStateOf(false) }
    var groupIndex by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val use24h = settings.use24HourClock
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl

    var index by remember { mutableIntStateOf(0) }
    var initialized by remember { mutableStateOf(false) }
    var groupJob by remember { mutableStateOf<Job?>(null) }
    var cursor by remember { mutableLongStateOf(now) }
    var activity by remember { mutableIntStateOf(0) }
    var okDown by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }

    // Open with the playing channel highlighted, without snapping back if the list refreshes while browsing.
    LaunchedEffect(channels.isNotEmpty()) {
        if (initialized || channels.isEmpty()) return@LaunchedEffect
        initialized = true
        val at = ui.guideOverStreamRow(channels, playback.channelKey)
        if (at >= 0) index = at
    }
    // The channel list changed under a picked category: read it again.
    LaunchedEffect(ui) {
        val group = picked?.first ?: return@LaunchedEffect
        val list = withContext(Dispatchers.Default) { viewModel.channelsInGroup(group.id) }
        if (picked?.first?.id == group.id) picked = if (list.isEmpty()) null else group to list
    }
    // The guide never looks back: a show that ends while it's open hands the highlight to the next one.
    LaunchedEffect(now) { if (cursor < now) cursor = now }
    LaunchedEffect(Unit) { delay(60); runCatching { focus.requestFocus() } }
    LaunchedEffect(activity) { delay(20_000); onClose() }

    // [index] keeps counting past either end of the list; [row] is the channel it lands on.
    val row = if (channels.isEmpty()) 0 else Math.floorMod(index, channels.size)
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

    val generation by viewModel.guideGeneration.collectAsStateWithLifecycle()
    val windowBlock = row / 8
    val sixHours = 6 * 3_600_000L
    val pageEnd = maxOf(base + sixHours, end + SPAN_MS)
    // Load only the ~40 channels around the highlight (wrapping at both ends) without copying the full channel list,
    // and page in later hours when scrolling past the initial 6-hour EPG window.
    LaunchedEffect(channels, windowBlock, base, pageEnd, settings.epgOffsetMinutes, generation) {
        if (channels.isEmpty()) return@LaunchedEffect
        val keys = if (channels.size > ROWS) {
            val first = windowBlock * 8 - 8
            (first until first + 40).map { channels[Math.floorMod(it, channels.size)].key }.distinct()
        } else channels.map { it.key }
        if (pageEnd > base + sixHours) {
            viewModel.requestGuidePage(base, pageEnd, keys)
        } else if (MemoryBudget.isLowRamTier) {
            viewModel.loadChannelWindow(keys)
        }
    }

    val maxCursor = now + settings.epgFutureDays.coerceAtLeast(1) * 24 * 3_600_000L
    fun step(forward: Boolean) {
        val list = channel?.let { programs[it.key] }.orEmpty()
        val next = if (forward) list.firstOrNull { it.startMs > cursor } else list.lastOrNull { it.stopMs <= cursor }
        val to = when {
            // A long gap in the listings: move half an hour, so the times never jump past what's between.
            forward -> minOf(next?.startMs ?: Long.MAX_VALUE, (show?.stopMs ?: (cursor + SLOT_MS))).coerceAtMost(maxCursor)
            next != null && cursor - next.stopMs <= SLOT_MS -> maxOf(next.startMs, next.stopMs - SLOT_MS)
            else -> cursor - SLOT_MS
        }
        // Back on what's on now: the times go back to now as well, however much of the show is left.
        cursor = if (guideOverStreamAhead(channel?.let { showAt(it, to) }, to, now)) to else now
    }

    fun openGroups() {
        val open = picked?.first?.id ?: ChannelGroup.ALL
        groupIndex = groups.indexOfFirst { it.id == open }.coerceAtLeast(0)
        groupsOpen = true
    }

    /** Shows the highlighted category's channels: from the one playing if it's there, or else from the first. */
    suspend fun showGroup() {
        val group = groups.getOrNull(Math.floorMod(groupIndex, groups.size.coerceAtLeast(1))) ?: return
        if (group.id == (picked?.first?.id ?: ChannelGroup.ALL)) return
        val list = if (group.id == ChannelGroup.ALL) allChannels
            else withContext(Dispatchers.Default) { viewModel.channelsInGroup(group.id) }
        // Backed out while it was being read.
        if (!groupsOpen || list.isEmpty()) return
        picked = if (group.id == ChannelGroup.ALL) null else group to list
        index = ui.guideOverStreamRow(list, playback.channelKey).coerceAtLeast(0)
        cursor = now
    }

    /** On to the highlighted category's channels, without waiting for them to show by themselves. */
    fun pickGroup() {
        groupJob?.cancel()
        groupJob = scope.launch { showGroup(); groupsOpen = false }
    }

    // Resting on a category shows its channels, as in the full guide. Moving on cancels it.
    LaunchedEffect(groupsOpen, groupIndex) {
        if (!groupsOpen) return@LaunchedEffect
        delay(GROUP_PREVIEW_MS)
        showGroup()
    }

    fun activate() {
        val ch = channel ?: return
        // Up / Down in full screen carry on from this channel: in the category picked here, or else in a group that has it.
        val group = picked?.first?.id
        val other = row != ui.guideOverStreamRow(channels, playback.channelKey) || playback.catchupTitle != null
        if (other) (group ?: ui.groupToReach(ch)).let { viewModel.preview(ch, watchedIn = it, thenGroup = it) }
        else if (group != null) viewModel.selectGroup(group)
        onClose()
    }

    MuiScale(force = true) {
        Box(
            Modifier
                .fillMaxSize()
                .focusRequester(focus)
                .onPreviewKeyEvent { e ->
                    // Back closes on release, so the whole press stays here and never reaches full screen's Back.
                    if (e.key == Key.Back) {
                        if (e.type == KeyEventType.KeyUp) {
                            if (groupsOpen) { groupJob?.cancel(); groupsOpen = false } else onClose()
                        }
                        return@onPreviewKeyEvent true
                    }
                    val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                    if (e.type == KeyEventType.KeyUp) {
                        // Only an OK pressed while the guide was open counts.
                        if (ok && okDown) { okDown = false; if (groupsOpen) pickGroup() else activate() }
                        return@onPreviewKeyEvent ok
                    }
                    activity++
                    val pressed = e.nativeKeyEvent.repeatCount == 0
                    when (e.key) {
                        Key.DirectionUp, Key.ChannelUp -> if (groupsOpen) groupIndex-- else index--
                        Key.DirectionDown, Key.ChannelDown -> if (groupsOpen) groupIndex++ else index++
                        Key.DirectionLeft, Key.DirectionRight -> {
                            val later = (e.key == Key.DirectionRight) != rtl
                            when {
                                groupsOpen -> if (later && pressed) pickGroup()
                                later -> step(forward = true)
                                guideOverStreamAhead(show, cursor, now) -> step(forward = false)
                                // Held, it stops at now: the categories take a press of their own.
                                pressed -> openGroups()
                            }
                        }
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> if (e.nativeKeyEvent.repeatCount == 0) okDown = true
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                }
                .focusable()
                .background(MINI_GUIDE_FADE)
        ) {
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 56.dp, end = 56.dp, bottom = 36.dp)) {
                // The title header, straight on the fade.
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        MuiText((picked?.first?.let { groupTitle(it) } ?: allTitle).uppercase(), size = 12, color = Color.White.copy(alpha = 0.7f), strong = true)
                        if (show != null && now >= show.startMs && now < show.stopMs) {
                            MuiText(stringResource(R.string.mpb_on_now).uppercase(), size = 12, color = CobaltText, strong = true)
                        }
                    }
                    val headerTeams = remember(show) { show?.takeIf { it.channelNameSchedule == null }?.teams() }
                    val headerTitle = show?.let { titleMarks(it.title).title + (headerTeams?.let { t -> " · $t" } ?: "") } ?: channel?.name.orEmpty()
                    MuiText(headerTitle, size = 32, strong = true)
                }
                Spacer(Modifier.height(4.dp))
                Box(Modifier.fillMaxWidth()) {
                // The show's times, under the title and level with the hours. The column below is empty up here, categories or channels.
                show?.let {
                    Box(Modifier.width(NAME_WIDTH).height(TIMES_HEIGHT), contentAlignment = Alignment.CenterStart) {
                        MuiText(formatRange(it.startMs, it.stopMs, use24h), size = 15, color = Color.White.copy(alpha = 0.7f))
                    }
                }
                Row(Modifier.fillMaxWidth()) {
                if (groupsOpen) {
                    GroupColumn(groups, groupIndex, picked?.first?.id ?: ChannelGroup.ALL, settings.showGroupCounts)
                    Spacer(Modifier.width(12.dp))
                }
                BoxWithConstraints(Modifier.weight(1f)) {
                    val track: Dp = maxWidth - NAME_WIDTH - 8.dp
                    fun x(ms: Long): Dp = track * ((ms - start).toFloat() / SPAN_MS)
                    Column(verticalArrangement = Arrangement.spacedBy(ROW_GAP)) {
                        Box(Modifier.fillMaxWidth().height(TIMES_HEIGHT)) {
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
                                    Modifier.offset(x = NAME_WIDTH + 8.dp + x(now)).clip(PILL_SHAPE)
                                        .background(MuiGlass.Highlight)
                                        .padding(horizontal = 9.dp, vertical = 3.dp)
                                ) { MuiText(formatClock(now, use24h), size = 12, color = Color.White, strong = true) }
                            }
                        }
                        val positions = guideOverStreamPositions(index, channels.size)
                        fun startsOver(at: Int) = at != positions.first && Math.floorMod(at, channels.size) == 0
                        // The rows give up a little height for the squiggle, so nothing above them moves.
                        val rowHeight = if (positions.any { startsOver(it) }) ROW_HEIGHT - (SQUIGGLE_HEIGHT + ROW_GAP) / ROWS else ROW_HEIGHT
                        for (at in positions) {
                            val i = Math.floorMod(at, channels.size)
                            val ch = channels[i]
                            if (startsOver(at)) Squiggle(Modifier.fillMaxWidth().height(SQUIGGLE_HEIGHT))
                            val rowSelected = i == row
                            Row(Modifier.height(rowHeight), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    Modifier.width(NAME_WIDTH).fillMaxHeight().glass(strength = if (rowSelected) MuiGlass.CHANNEL_MINI_SELECTED else 1f)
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
                                        Box(Modifier.fillMaxSize().glass(rowSelected && !groupsOpen, MuiGlass.EMPTY).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                                            MuiText(stringResource(R.string.mui_no_information), size = 14, color = if (rowSelected) Color.White else Color.White.copy(alpha = 0.55f))
                                        }
                                    }
                                    val rowRecordings = recordingSpans[ChannelPlacement.baseKeyOf(ch.key)].orEmpty()
                                    visible.forEach { p ->
                                        val from = x(maxOf(p.startMs, start))
                                        val width = x(minOf(p.stopMs, end)) - from - 4.dp
                                        if (width <= 2.dp) return@forEach
                                        val selected = rowSelected && !groupsOpen && p.startMs == show?.startMs
                                        val past = p.stopMs <= now
                                        val teams = remember(p) { if (p.channelNameSchedule == null) p.teams() else null }
                                        Column(
                                            Modifier.offset(x = from).width(width).fillMaxHeight()
                                                .glass(selected, if (past) MuiGlass.PAST else 1f)
                                                .padding(horizontal = 12.dp.coerceAtMost(width / 4)),
                                            verticalArrangement = Arrangement.Center
                                        ) {
                                            val text = if (selected) Color.White else Color.White.copy(alpha = if (past) 0.5f else 1f)
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                // Recording now or set to record.
                                                if (width > 40.dp && rowRecordings.any { it.marks(p) }) {
                                                    Box(Modifier.size(9.dp).background(LIVE_RED, PILL_SHAPE))
                                                    Spacer(Modifier.width(6.dp))
                                                }
                                                MuiText(titleMarks(p.title).title, Modifier.weight(1f, fill = false), size = 15, color = text, strong = selected)
                                            }
                                            val sub = listOfNotNull(teams?.takeIf { width > 80.dp }, formatRange(p.startMs, p.stopMs, use24h)).joinToString(" · ")
                                            MuiText(sub, size = 11, color = text.copy(alpha = 0.65f))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    val shownRows = minOf(ROWS, channels.size)
                    if (now in start until end && shownRows > 0) {
                        Box(
                            Modifier.offset(x = NAME_WIDTH + 8.dp + x(now), y = TIMES_HEIGHT + ROW_GAP).width(2.dp)
                                .height((ROW_HEIGHT + ROW_GAP) * shownRows - ROW_GAP)
                                .background(CobaltBright)
                        )
                    }
                }
                }
                }
            }
        }
    }
}
