package com.nuvio.tv.livetv.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MatchupTest {
    private fun of(title: String, sub: String? = null, desc: String? = null, cat: String? = "Sports event") =
        matchupOf(title, listOfNotNull(sub?.let { "$SUB_TITLE_MARK$it" }, desc).joinToString("\n").ifEmpty { null }, cat)

    @Test fun theSubTitleFirst() {
        assertEquals("Bengals at Steelers", of("NFL Football", "Bengals at Steelers", "From Acrisure Stadium in Pittsburgh."))
        assertEquals("San Francisco 49ers @ Philadelphia 76ers", of("Football", "San Francisco 49ers @ Philadelphia 76ers"))
        assertEquals("Galatasaray v Aston Villa (Kick-off 5.45pm)", of("Live UEFA Champions League", "Galatasaray v Aston Villa (Kick-off 5.45pm)"))
    }

    @Test fun elseTheDescription() {
        assertEquals("Arsenal v Spurs", of("Premier League", null, "Coverage of Arsenal v Spurs. Commentary by Someone."))
        assertEquals("Duke vs. University of Kentucky", of("College Basketball", "Week 8", "The rivals meet again. Duke vs. University of Kentucky. From Rupp Arena."))
        assertEquals("St. Louis Blues at Nashville Predators", of("NHL Hockey", null, "St. Louis Blues at Nashville Predators."))
    }

    @Test fun aPlaceAfterTheTeams() =
        assertEquals("Penn State Nittany Lions vs Kentucky Wildcats",
            of("College Football", null, "Penn State Nittany Lions vs Kentucky Wildcats from Nissan Stadium in Nashville, Tenn."))

    @Test fun theTitleStays() {
        assertNull("already names them", of("Boxing: Fury v Usyk", "Heavyweight", "Fury v Usyk."))
        assertNull("no game named", of("SportsCenter", null, "The latest news from around the leagues."))
        assertNull("a place", of("FA Cup Final", "Live at Wembley", "Live at Wembley."))
        assertNull("a time", of("NFL Football", null, "Kick-off Sunday at 7 PM."))
        assertNull("a venue", of("NFL Football", null, "Steelers at Acrisure Stadium."))
        assertNull("a round-up", of("Soccer Saturday", null, "Goals from Arsenal v Spurs, Leeds v Everton."))
        assertNull("a replay", of("NFL Replay", "Bengals at Steelers"))
        assertNull("not on yet", of("NFL", null, "Next game: Bengals at Steelers"))
        assertNull(of("NFL Football"))
    }

    @Test fun onlySport() {
        assertNull(of("Judge Judy", "Smith v Jones", cat = "Reality"))
        assertNull(of("Judge Judy", "Smith v Jones", cat = null))
        assertEquals("Bengals at Steelers", of("NFL Football", "Bengals at Steelers", cat = null))
        assertEquals("Bengals at Steelers", of("NFL Football", "Bengals at Steelers", cat = "Live"))
        assertEquals("Reds at Cubs", of("Tonight's Game", "Reds at Cubs", cat = "Baseball"))
    }

    @Test fun bowlGames() {
        assertEquals("Iowa vs. Notre Dame", of("Goodyear Cotton Bowl Classic", "Iowa vs. Notre Dame"))
        assertEquals("(11) Iowa vs (3) Notre Dame", of("CFP Quarterfinal at the Goodyear Cotton Bowl Classic", null, "(11) Iowa vs (3) Notre Dame. From the Cotton Bowl Classic."))
        assertEquals("Baylor vs. Missouri", of("College Football", "CFP Quarterfinal at the Rose Bowl", "Baylor vs. Missouri."))
        assertNull(of("NFL Classics", "Bengals at Steelers"))
    }

    @Test fun uppercaseSeparatorsAndDottedV() {
        assertEquals("COWBOYS AT EAGLES", of("NFL Football", "COWBOYS AT EAGLES"))
        assertEquals("Arsenal v. Chelsea", of("Premier League", "Arsenal v. Chelsea"))
        assertEquals("Bears VERSUS Packers", of("NFL Football", "Bears VERSUS Packers"))
        assertNull(of("FA Cup Final", "LIVE AT WEMBLEY"))
    }
}
