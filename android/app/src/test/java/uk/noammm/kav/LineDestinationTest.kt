package uk.noammm.kav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uk.noammm.kav.data.Moovit
import uk.noammm.kav.data.Moovit.Leg
import uk.noammm.kav.data.Moovit.LegKind

/**
 * Where a line goes: Moovit's own name for it, or, when it gives none (trains: "267" at Herzliya
 * on 14 Dec 2026 said nothing of Ashkelon), the last stop of the route the trip runs.
 */
class LineDestinationTest {
    private val ride = Leg(LegKind.RIDE, lineId = 5, tripId = 1, fromStop = 10, toStop = 20, stops = listOf(10, 20))

    private fun at(stop: Int, trip: Long, pattern: Int) = Moovit.Arrival(
        stopId = stop, lineId = 5, tripId = trip, staticUtc = 1_800_000_000L, rtUtc = 0, statisticalUtc = 0, status = 0,
        certainty = 0, traffic = 0, frequency = false, rtDropped = false, tracked = false, patternId = pattern,
    )
    private fun line(destination: String) = mapOf(5 to Moovit.LineInfo(1, "267", 2, "", destination, ""))
    private val stops = mapOf(30 to Moovit.StopInfo(30, "Ashkelon", ""), 40 to Moovit.StopInfo(40, "Be'er Sheva", ""))
    private val patterns = mapOf(7 to listOf(10, 20, 30), 8 to listOf(10, 20, 40))

    @Test fun moovitsOwnNameWins() {
        val a = at(10, 1, 7)
        val r = Moovit.Resolved(lines = line("Tel Aviv"), stops = stops, live = mapOf(a.key to a), patterns = patterns)
        assertEquals("Tel Aviv", r.destination(ride))
    }

    @Test fun noName_theLastStopOfThePlannedTripsRoute() {
        val mine = at(10, 1, 7)
        val other = at(10, 2, 8)
        val r = Moovit.Resolved(lines = line(""), stops = stops, live = mapOf(other.key to other, mine.key to mine), patterns = patterns)
        assertEquals("Ashkelon", r.destination(ride))
    }

    @Test fun plannedTripNotOnTheBoard_theNextOneOfTheLineThere() {
        val other = at(10, 2, 8)
        val r = Moovit.Resolved(lines = line(""), stops = stops, live = mapOf(other.key to other), patterns = patterns)
        assertEquals("Be'er Sheva", r.destination(ride))
    }

    @Test fun nothingKnown_nothingSaid() {
        assertNull(Moovit.Resolved(lines = line("")).destination(ride))
        val a = at(10, 1, 7)
        // The route is known but the stop's name isn't yet.
        assertNull(Moovit.Resolved(lines = line(""), live = mapOf(a.key to a), patterns = patterns).destination(ride))
    }
}
