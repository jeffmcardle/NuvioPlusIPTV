package com.nuvio.tv.livetv.model

private const val WORD = """#?[\p{Lu}\d][\p{L}\p{M}\d.'’\&/\-]*"""
// "of" joins only the second team: before the first it's usually "Coverage of Arsenal v Spurs".
private const val HOME = """(?:\(\d+\) )?$WORD(?: (?:(?:de|del|da|do|la|&) )?$WORD)*"""
private const val AWAY = """(?:\(\d+\) )?$WORD(?: (?:(?:of|de|del|da|do|la|&) )?$WORD)*"""
/** Two capitalised names with "v", "v.", "vs", "versus", "at" or "@" between them. */
private val NAMED = Regex("""(?<![\p{L}\d])($HOME) ([vV]\.?|[vV][sS]\.?|(?i:versus|at)|@) (?:(?i:the) )?($AWAY)""")
/** A quick look before [NAMED], which is much slower. */
private val BETWEEN = Regex(""" (?:[vV]\.?|[vV][sS]\.?|(?i:versus|at)|@) """)
/** "Live at Wembley", "Sunday at 7": a place or a time, not a game. */
private val NOT_HOME = Regex("""(?i)^(?:live|from|coverage|racing|golf|tennis|action|highlights|(?:mon|tues|wednes|thurs|fri|satur|sun)day|today|tonight)$""")
private val NOT_AWAY = Regex("""(?i)^\d{1,2}(?:[:.]\d{2})?(?:\s|$|[ap]\.?m)|\b(?:stadium|arena|park|field|cent(?:er|re)|course|speedway|raceway|circuit|coliseum|dome|wembley|bowl|classic)\b""")
private val SENTENCE_END = Regex("""(?<!\b(?:[vV]|[vV]s|VS|St|No|[\p{Lu}]))[.!?]\s+|\n+""")
/** Not the game itself, whatever its description names: its title says so and stays. "Classic" alone is an event (Cotton Bowl Classic). */
private val NOT_LIVE = Regex("""(?i)\b(?:highlights?|hlts|reviews?|replays?|rewind|classics|classic (?:games?|match(?:es)?|fights?|bouts?)|previews?|reaction|encore)\b""")
/** What event channels show between events. */
private val NEXT_UP = Regex("""(?i)^\W*(?:next (?:game|match|event|fixture|broadcast)|(?:up|on) next|coming up|upcoming)\b""")
private val SPORT = Regex(
    """(?i)\b(?:sports?|football|soccer|futbol|(?:ice |field )?hockey|basketball|baseball|softball|volleyball|handball|cricket|rugby|golf|tennis|boxing|lacrosse|wrestling|mma|mixed martial arts|darts|snooker|nfl|w?nba|nhl|mlb|mls|ncaa|ufc|ppv|f1|wwe|dazn)\b"""
)
private val SPACES = Regex("""\s+""")
private const val LONGEST_SUBTITLE = 60

/** Pieces of every word [SPORT] knows, for SQL's LIKE: lets through a little more than it, never less. */
private val SPORT_PIECES = listOf(
    "sport", "ball", "soccer", "futbol", "hockey", "cricket", "rugby", "golf", "tennis", "boxing", "lacrosse", "wrestling", "mma",
    "martial", "darts", "snooker", "nfl", "nba", "nhl", "mlb", "mls", "ncaa", "ufc", "ppv", "f1", "wwe", "dazn",
)

/** SQL: whether the listing's category or title could be sport. */
internal val MAYBE_SPORT_SQL: String =
    SPORT_PIECES.joinToString(" OR ", "(", ")") { "cat LIKE '%$it%' OR title LIKE '%$it%'" }

internal fun isSportListing(title: String, category: String?): Boolean =
    SPORT.containsMatchIn(title) || category != null && SPORT.containsMatchIn(category)

/** The games [text] names, as written ("Bengals at Steelers"). */
private fun games(text: String): List<String> = if (!BETWEEN.containsMatchIn(text)) emptyList() else NAMED.findAll(text).filter { m ->
    val (home, by, away) = m.destructured
    !by.equals("at", ignoreCase = true) && by != "@" || !NOT_HOME.matches(home) && !NOT_AWAY.containsMatchIn(away)
}.map { it.value.trimEnd('.', '-', '/') }.toList()

/**
 * Who plays, for a sports show whose [title] doesn't say ("NFL Football"): from the guide's sub-title, else from the first
 * sentence of the description naming one game ([description] as stored, see [SUB_TITLE_MARK]). Null = the title is enough:
 * not sport, no game named, or a round-up of several.
 */
fun matchupOf(title: String, description: String?, category: String?): String? {
    if (description.isNullOrBlank()) return null
    // The guide keeps only a show's first category, which can be "Live" or "Event": the title counts too.
    if (!isSportListing(title, category)) return null
    return matchupOfKnownSport(title, description)
}

/** [matchupOf] when [isSportListing] has already been checked by the caller. */
internal fun matchupOfKnownSport(title: String, description: String?): String? {
    if (description.isNullOrBlank()) return null
    if (NOT_LIVE.containsMatchIn(title) || NEXT_UP.containsMatchIn(title) || games(title).isNotEmpty()) return null
    val marked = description[0] == SUB_TITLE_MARK
    val sub = if (marked) description.substring(1).substringBefore('\n').replace(SPACES, " ").trim() else ""
    if (!NOT_LIVE.containsMatchIn(sub) && !NEXT_UP.containsMatchIn(sub)) {
        games(sub).firstOrNull()?.let { return if (sub.length <= LONGEST_SUBTITLE) sub else it }
    }
    val desc = (if (marked) description.substringAfter('\n', "") else description).trim()
    if (desc.isEmpty() || NEXT_UP.containsMatchIn(desc)) return null
    for (s in desc.split(SENTENCE_END)) {
        val found = games(s)
        if (found.isNotEmpty()) return found.singleOrNull()?.takeIf { !NOT_LIVE.containsMatchIn(s) }
    }
    return null
}

/** [EpgProgram.matchup], worked out here for a show read with its whole description (a guide kept in memory). */
internal fun EpgProgram.teams(): String? = matchup ?: matchupOf(title, description, category)
