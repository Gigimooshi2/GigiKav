package uk.noammm.kav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.noammm.kav.data.Moovit
import uk.noammm.kav.data.Moovit.Leg
import uk.noammm.kav.data.Moovit.LegKind
import uk.noammm.kav.ui.Fix
import uk.noammm.kav.ui.Step
import uk.noammm.kav.ui.minsUp
import uk.noammm.kav.ui.rideMinsLeft
import uk.noammm.kav.ui.tripTimes

/**
 * One get-off time for the whole trip screen. On the 390 on 23 Dec 2026 at 13:00 the header said
 * "15:01, 2h 2m" and the ride "115 min", but the stop to get off at "16:25": that was the planned
 * bus (14:30–16:25), and the one being ridden runs before it.
 */
class OneArrivalTest {
    private val now = 1_800_000_000L          // 13:00
    private val min = 60L
    private val walkS = 7 * min
    // 150 km straight south, 12 stops on from where you board.
    private val shape = (0..1350).map { 32.0 - it * 0.001 to 34.80 }
    private fun at(part: Double, t: Long) = Fix(32.0 - 1.35 * part, 34.80, t, speed = 25f)

    private fun ride(trip: Long, dep: Long = now + 90 * min, arr: Long = now + 205 * min) = Leg(
        LegKind.RIDE, lineId = 390, tripId = trip, dep = dep, arr = arr, fromStop = 1, toStop = 13,
        stops = (1..13).toList(), shape = shape,
    )

    private fun arrival(stop: Int, trip: Long, rt: Long, lat: Double = 0.0) = Moovit.Arrival(
        stopId = stop, lineId = 390, tripId = trip, staticUtc = rt, rtUtc = rt, statisticalUtc = 0, status = 0,
        certainty = 1, traffic = 0, frequency = false, rtDropped = false, tracked = lat != 0.0,
        lat = lat, lon = if (lat != 0.0) 34.80 else 0.0, vehicleId = if (lat != 0.0) "bus" else "",
        sampleUtc = if (lat != 0.0) now - 20 else 0, vehicleStatus = 1, locSource = if (lat != 0.0) 1 else 0,
    )

    /** Walk, wait, ride, walk: the steps of the owner's trip (0 start, 1 walk, 2 wait, 3 ride, 4 walk, 5 arrive). */
    private fun trip(ride: Leg, wait: Leg? = null, vararg live: Moovit.Arrival): Pair<List<Step>, ActiveJourney> {
        val to = Leg(LegKind.WALK, dep = ride.dep - 5 * min, arr = ride.dep, toStop = 1)
        val home = Leg(LegKind.WALK, dep = ride.arr, arr = ride.arr + walkS, fromStop = 13, meters = 500)
        val t = Moovit.Itinerary("t", 0, listOfNotNull(to, wait, ride, home), dep = to.dep, arr = home.arr)
        val steps = listOf(
            Step.Start("a", t.dep, emptyList()), Step.Walk(to, 1, ride, emptyList()),
            Step.Wait(ride, wait, 2, emptyList()), Step.Ride(ride, wait, 2, shape),
            Step.Walk(home, -1, null, emptyList()), Step.Arrive("b", t.arr, emptyList()),
        )
        return steps to ActiveJourney(t, Moovit.Resolved(live = live.associateBy { it.key }), "a", "b", emptyMap())
    }

    @Test fun `on a bus before the planned one, minutes, get-off time and header agree`() {
        val ride = ride(101)
        val (steps, journey) = trip(ride)
        val fix = at(0.002, now)                            // just set off
        val times = tripTimes(steps, 3, journey, fix, now)
        val off = times.offs.getValue(3)
        val (mins, rough) = rideMinsLeft(ride, fix, now, journey.resolved)
        assertEquals(115, mins)
        assertFalse(rough)
        assertEquals(mins.toLong(), minsUp(off.at, now))    // 14:55, not the planned bus's 16:25
        assertFalse(off.timetable)
        assertEquals(off.at + walkS, times.arrive)
        assertTrue(times.live)
    }

    @Test fun `what's left shrinks as you go, it isn't the whole ride again`() {
        val ride = ride(102)
        val (steps, journey) = trip(ride)
        val later = now + 60 * min
        val times = tripTimes(steps, 3, journey, at(0.5, later), later)
        assertEquals(58, rideMinsLeft(ride, at(0.5, later), later, journey.resolved).first)
        assertEquals(58L, minsUp(times.offs.getValue(3).at, later))
        assertEquals(times.offs.getValue(3).at + walkS, times.arrive)
    }

    @Test fun `out of signal, the time from where you were last seen holds, marked as a guess`() {
        val ride = ride(103)
        val (steps, before) = trip(ride)
        val seen = tripTimes(steps, 3, before, at(0.25, now), now).offs.getValue(3).at
        // Ten minutes with no position; meanwhile the planned bus has started, with a live time of its own.
        val journey = before.copy(resolved = Moovit.Resolved(live = listOf(arrival(13, 103, now + 207 * min, lat = 33.0)).associateBy { it.key }))
        val times = tripTimes(steps, 3, journey, at(0.25, now), now + 10 * min)
        val off = times.offs.getValue(3)
        assertEquals(seen, off.at)
        assertTrue(off.rough)
        assertFalse(off.timetable)
        assertEquals(seen + walkS, times.arrive)
    }

    @Test fun `nothing known, everything is the timetable's and says so`() {
        val ride = ride(104)
        val (steps, journey) = trip(ride)
        val times = tripTimes(steps, 3, journey, null, now)
        val off = times.offs.getValue(3)
        assertEquals(ride.arr, off.at)
        assertTrue(off.timetable)
        assertEquals(205 to true, rideMinsLeft(ride, null, now, journey.resolved))
        assertEquals(journey.trip.arr, times.arrive)
        assertFalse(times.live)
    }

    @Test fun `waiting for an earlier bus than the planned one, the ride ahead and the header follow it`() {
        // The one due two hours before the planned bus runs late: here in 2 minutes.
        val soon = now + 2 * min
        val wait = Leg(LegKind.WAIT, lineId = 390, nextDeps = listOf(
            Moovit.Departure(105, now + 90 * min), Moovit.Departure(99, soon)))
        val ride = ride(105)
        val (steps, journey) = trip(ride, wait, arrival(1, 105, now + 90 * min), arrival(1, 99, soon))
        val times = tripTimes(steps, 2, journey, null, now)
        assertEquals(soon + 115 * min, times.offs.getValue(3).at)
        assertEquals(soon + 115 * min + walkS, times.arrive)
    }

    @Test fun `too late for the connection and no later one known, arrival isn't the plan's`() {
        val first = ride(107, dep = now - 60 * min, arr = now + 10 * min)
        val second = Leg(LegKind.RIDE, lineId = 5, tripId = 108, dep = now + 20 * min, arr = now + 50 * min, fromStop = 13, toStop = 30)
        val t = Moovit.Itinerary("t", 0, listOf(first, second), dep = first.dep, arr = second.arr)
        val steps = listOf(Step.Ride(first, null, 0, shape), Step.Wait(second, null, 1, emptyList()),
            Step.Ride(second, null, 1, emptyList()), Step.Arrive("b", t.arr, emptyList()))
        // 30 minutes of the first ride left, 20 minutes to the planned connection.
        val late = Moovit.Resolved(live = listOf(arrival(13, 107, now + 30 * min)).associateBy { it.key })
        val times = tripTimes(steps, 0, ActiveJourney(t, late, "a", "b", emptyMap()), null, now)
        assertEquals(now + 60 * min, times.arrive)
        assertTrue(times.offs.getValue(2).rough)
        // On time, the planned connection and the planned arrival.
        val onTime = Moovit.Resolved(live = listOf(arrival(13, 107, now + 10 * min)).associateBy { it.key })
        assertEquals(t.arr, tripTimes(steps, 0, ActiveJourney(t, onTime, "a", "b", emptyMap()), null, now).arrive)
    }

    @Test fun `on the last walk, you arrive when it ends, not at the planned bus's time`() {
        val (steps, journey) = trip(ride(106))
        val off = now + 115 * min
        val times = tripTimes(steps, 4, journey, Fix(30.0, 34.8, off), off)
        assertEquals(off + walkS, times.arrive)
        assertEquals(off, tripTimes(steps, 5, journey, Fix(30.0, 34.8, off), off).arrive)
    }
}
