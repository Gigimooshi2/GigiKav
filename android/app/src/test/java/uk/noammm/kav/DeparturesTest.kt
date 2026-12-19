package uk.noammm.kav

import org.junit.Assert.assertEquals
import org.junit.Test
import uk.noammm.kav.data.Moovit
import uk.noammm.kav.data.Moovit.Departure
import uk.noammm.kav.data.Moovit.Leg
import uk.noammm.kav.data.Moovit.LegKind

/**
 * Which times a card gets for a line at a stop (19 Dec 2026, 23:49: one card said line 5 "leaves
 * now", live, and the card above it, boarding "13 / 5" at the same stop, said "Planned 23:45,
 * 23:50, 00:17"). A line's live board is one thing; every card boarding it there reads the same.
 */
class DeparturesTest {
    private val now = System.currentTimeMillis() / 1000
    private fun ride(trip: Long, dep: Long) =
        Leg(LegKind.RIDE, lineId = 5, tripId = trip, dep = dep, fromStop = 10, toStop = 20, stops = listOf(10, 20))

    private fun onBoard(trip: Long, liveAt: Long) = Moovit.Arrival(
        stopId = 10, lineId = 5, tripId = trip, staticUtc = liveAt - 60, rtUtc = liveAt, statisticalUtc = 0, status = 0,
        certainty = 1, traffic = 0, frequency = false, rtDropped = false, tracked = false, patternId = 7,
    )
    private fun board(vararg a: Moovit.Arrival) =
        Moovit.Resolved(live = a.associateBy { it.key }, patterns = mapOf(7 to listOf(10, 20, 30)))

    @Test fun theBusJustLeft_theLinesNextBusesAreLive_likeOnAnyOtherCard() {
        val r = board(onBoard(2, now + 20), onBoard(3, now + 900))
        val got = r.departures(ride(1, now - 240), null)
        assertEquals(listOf(2L, 3L), got.map { it.tripId })
        assertEquals(now + 20, got.first().timeUtc)
        // The card whose own bus is the one on the board says the same.
        assertEquals(got, r.departures(ride(2, now), null))
    }

    @Test fun anEarlierSearch_itsTimetableTimes_notTodaysBoard() {
        val r = board(onBoard(2, now + 20))
        val got = r.departures(ride(1, now - 3600), null)
        assertEquals(listOf(1L), got.map { it.tripId })
        assertEquals(now - 3600, got.single().timeUtc)
    }

    @Test fun leftLongAgoButLaterTimesAreListed_stillTheLiveBoard() {
        val r = board(onBoard(2, now + 20))
        val wait = Leg(LegKind.WAIT, alternatives = listOf(Leg(LegKind.RIDE, lineId = 5, nextDeps = listOf(Departure(4, now + 1200)))))
        assertEquals(listOf(2L), r.departures(ride(1, now - 3600), wait).map { it.tripId })
    }

    @Test fun justLeft_andNothingLive_theTimetable() {
        val got = board().departures(ride(1, now - 240), null)
        assertEquals(listOf(1L), got.map { it.tripId })
    }
}
