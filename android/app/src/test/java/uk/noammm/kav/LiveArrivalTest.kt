package uk.noammm.kav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.noammm.kav.data.Moovit
import uk.noammm.kav.data.Moovit.Leg
import uk.noammm.kav.data.Moovit.LegKind
import uk.noammm.kav.ui.Step
import uk.noammm.kav.ui.liveArrival

/**
 * The arrival time in the header, the widget and the notification (21 Dec 2026, on the 601 at 10:08:
 * "get off in 6 stops, 11 minutes", 7 minutes of walking after it, and "Arrive 10:10"). On the last
 * ride you arrive when your bus gets you off plus the walk, whichever of the ride's buses it is.
 */
class LiveArrivalTest {
    private val now = 1_800_000_000L
    private val walkS = 7 * 60L

    private fun bus(trip: Long, dep: Long, arr: Long) =
        Leg(LegKind.RIDE, lineId = 601, tripId = trip, dep = dep, arr = arr, fromStop = 10, toStop = 20, stops = listOf(10, 20))

    /** Moovit's live time for [trip] at the get-off stop. */
    private fun getsOffAt(trip: Long, at: Long) = Moovit.Arrival(
        stopId = 20, lineId = 601, tripId = trip, staticUtc = at, rtUtc = at, statisticalUtc = 0, status = 0,
        certainty = 1, traffic = 0, frequency = false, rtDropped = false, tracked = false,
    )

    /** A trip of one ride and the walk after it, riding [ride]; (steps, journey) while on the bus. */
    private fun riding(ride: Leg, chosen: Int, vararg live: Moovit.Arrival): Pair<List<Step>, ActiveJourney> {
        val walk = Leg(LegKind.WALK, dep = ride.arr, arr = ride.arr + walkS, fromStop = 20)
        val trip = Moovit.Itinerary("t", 0, listOf(ride, walk), dep = ride.dep, arr = walk.arr)
        val steps = listOf(Step.Ride(ride, null, 0, emptyList()), Step.Arrive("home", trip.arr, emptyList()))
        return steps to ActiveJourney(trip, Moovit.Resolved(live = live.associateBy { it.key }), "a", "b", mapOf(0 to chosen))
    }

    @Test fun `on a later bus than the plan's own, arrival is that bus's time plus the walk`() {
        // The plan's own bus was due off at 10:03 (arrive 10:10); the one taken runs 15 minutes
        // behind it, on time, and gets off in 10.5 minutes.
        val own = bus(1, now - 20 * 60, now - 5 * 60)
        val taken = bus(2, now - 5 * 60, now + 630)
        val (steps, journey) = riding(own.copy(alternatives = listOf(taken, own)), 0, getsOffAt(2, now + 630))
        assertEquals(now + 2 * 60, journey.trip.arr)
        val (arrive, live) = liveArrival(steps, 0, journey, null, now)
        assertEquals(now + 630 + walkS, arrive)
        assertTrue(live)
    }

    @Test fun `the plan's own bus running late moves the arrival by as much`() {
        val own = bus(1, now - 10 * 60, now + 300)
        val (steps, journey) = riding(own, 0, getsOffAt(1, now + 540))
        assertEquals(now + 540 + walkS, liveArrival(steps, 0, journey, null, now).first)
    }

    @Test fun `picking the plan's own bus from the list is the same as having no list`() {
        val own = bus(1, now - 10 * 60, now + 300)
        val later = bus(2, now + 5 * 60, now + 1200)
        val (steps, journey) = riding(own.copy(alternatives = listOf(later, own)), 1, getsOffAt(1, now + 540))
        assertEquals(now + 540 + walkS, liveArrival(steps, 0, journey, null, now).first)
    }

    @Test fun `nothing live and the timetable says you're there, never sooner than the walk`() {
        val own = bus(1, now - 20 * 60, now - 5 * 60)
        val (steps, journey) = riding(own, 0)
        val (arrive, live) = liveArrival(steps, 0, journey, null, now)
        assertEquals(now + walkS, arrive)
        assertFalse(live)
    }

    @Test fun `nothing live on a later bus, its timetable plus the walk`() {
        val own = bus(1, now - 20 * 60, now - 5 * 60)
        val taken = bus(2, now - 5 * 60, now + 600)
        val (steps, journey) = riding(own.copy(alternatives = listOf(taken, own)), 0)
        val (arrive, live) = liveArrival(steps, 0, journey, null, now)
        assertEquals(now + 600 + walkS, arrive)
        assertFalse(live)
    }
}
