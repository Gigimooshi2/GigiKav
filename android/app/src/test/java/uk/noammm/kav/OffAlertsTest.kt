package uk.noammm.kav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.noammm.kav.data.Moovit
import uk.noammm.kav.data.Moovit.Leg
import uk.noammm.kav.data.Moovit.LegKind
import uk.noammm.kav.ui.Fix
import uk.noammm.kav.ui.OffAlert
import uk.noammm.kav.ui.OffAlerts
import uk.noammm.kav.ui.Step
import uk.noammm.kav.ui.TripTrack
import uk.noammm.kav.ui.journeyProgress
import uk.noammm.kav.ui.pathLength
import uk.noammm.kav.ui.pointAlong
import uk.noammm.kav.ui.stopsAlong
import uk.noammm.kav.ui.stopsLeft

/**
 * The get-off alerts. On the 61 on 28 Dec 2026, past midnight, "Get off at the next stop" came
 * between Arlozorov/HaHashmonaim and the Monkey Park: two stops to go, as the card said.
 */
class OffAlertsTest {
    private val now = 1_800_000_000L

    /** The 61 through Ramat Gan, stops a few hundred metres and about a minute apart; off at the last. */
    private val line61 = listOf(
        32.08253 to 34.80072, 32.08178 to 34.80560, 32.08136 to 34.80920, 32.08058 to 34.81226, 32.07930 to 34.81575,
    )

    private class Ride(val leg: Leg, val r: Moovit.Resolved) {
        val at = stopsAlong(leg, r.stops)
        val length = pathLength(leg.shape)
    }

    /** A bus through [stops], along [road] (straight from stop to stop if not given), due at yours in [eta] s from now. */
    private fun ride(trip: Long, stops: List<Pair<Double, Double>>, road: List<Pair<Double, Double>> = stops, eta: Long = 600): Ride {
        val ids = stops.indices.map { it + 1 }
        val leg = Leg(
            LegKind.RIDE, lineId = 61, tripId = trip, dep = now - 60, arr = now + eta, fromStop = 1, toStop = ids.last(), stops = ids, shape = road,
        )
        val bus = Moovit.Arrival(
            stopId = ids.last(), lineId = 61, tripId = trip, staticUtc = now + eta, rtUtc = now + eta, statisticalUtc = 0, status = 0,
            certainty = 1, traffic = 0, frequency = false, rtDropped = false, tracked = false,
        )
        val places = stops.mapIndexed { i, p -> i + 1 to Moovit.StopInfo(i + 1, "stop $i", "", p.first, p.second) }.toMap()
        return Ride(leg, Moovit.Resolved(stops = places, live = mapOf(bus.key to bus)))
    }

    private fun Ride.fix(along: Double, t: Long, speed: Float = 11f) = pointAlong(leg.shape, along)!!.let { Fix(it.first, it.second, t, speed) }

    private class Given(val alert: OffAlert, val along: Double, val left: Int?)

    /** Rides from [from] m to the end at 11 m/s, looking every 2 s. */
    private fun Ride.go(alerts: OffAlerts, from: Double = 70.0, wantHere: Boolean = true): List<Given> {
        val out = ArrayList<Given>()
        var m = from; var t = now
        while (m < length) {
            val fix = fix(m, t)
            alerts.due(2, leg, r, fix, t, wantHere)?.let { out.add(Given(it, m, stopsLeft(leg, r.stops, r, fix, t))) }
            m += 22; t += 2
        }
        return out
    }

    @Test fun `next stop once the one before is behind you, this stop on the way in`() {
        // Moovit's time runs ahead of the bus: under a minute to go from the start.
        val bus = ride(9101, line61, eta = 50)
        val given = bus.go(OffAlerts())
        assertEquals(listOf(OffAlert.NEXT, OffAlert.HERE), given.map { it.alert })
        assertTrue("after the stop before yours", given[0].along > bus.at[3])
        assertEquals("as the card says", listOf<Int?>(1, 1), given.map { it.left })
        assertTrue("in time to get to the door", bus.length - given[1].along in 80.0..250.0)
    }

    @Test fun `two stops to go is not the next stop, whatever the time says`() {
        val bus = ride(9102, line61, eta = 45)
        val fix = bus.fix((bus.at[2] + bus.at[3]) / 2, now)     // where the owner was
        assertEquals(2, stopsLeft(bus.leg, bus.r.stops, bus.r, fix, now))
        assertNull(OffAlerts().due(2, bus.leg, bus.r, fix, now))
    }

    @Test fun `standing at the stop before yours is not past it`() {
        val bus = ride(9103, line61, eta = 45)
        val alerts = OffAlerts()
        for (s in 0L..30 step 2) assertNull(alerts.due(2, bus.leg, bus.r, bus.fix(bus.at[3] + (if (s % 4 == 0L) 15 else -15), now + s, 0f), now + s))
    }

    @Test fun `one fix that jumps to your stop gives nothing`() {
        val bus = ride(9104, line61)
        val alerts = OffAlerts()
        assertNull(alerts.due(2, bus.leg, bus.r, bus.fix(500.0, now), now))
        assertNull(alerts.due(2, bus.leg, bus.r, bus.fix(bus.length - 20, now + 2), now + 2))
        assertNull(alerts.due(2, bus.leg, bus.r, bus.fix(540.0, now + 4), now + 4))
    }

    @Test fun `with no signal it says about a minute, once, and not over a short gap`() {
        val bus = ride(9105, line61, eta = 40)
        val alerts = OffAlerts()
        val last = bus.fix(900.0, now)
        assertNull(alerts.due(2, bus.leg, bus.r, last, now))
        assertNull(alerts.due(2, bus.leg, bus.r, last, now + 35))
        assertEquals(OffAlert.SOON, OffAlerts().due(2, bus.leg, bus.r, null, now))
        val blind = OffAlerts()
        assertEquals(listOf(OffAlert.SOON, null, null), listOf(0L, 2L, 4L).map { blind.due(2, bus.leg, bus.r, null, now + it) })
    }

    @Test fun `a road the bus takes twice, past your stop and back to it`() {
        // Up the road past your stop (600 m on), round the village at the top and back down to it.
        fun up(m: Int) = 32.0 + m / 111_195.0 to 34.8
        val stops = listOf(up(0), up(300), up(1200), up(1500), up(900), up(600))
        val road = (0..1500 step 50).map(::up) + (1450 downTo 600 step 50).map(::up)
        val bus = ride(9106, stops, road, eta = 220)
        assertEquals(listOf(0, 300, 1200, 1500, 2100, 2400), bus.at.map { Math.round(it / 10).toInt() * 10 })
        val home = Leg(LegKind.WALK, dep = now + 600, arr = now + 900, meters = 300, shape = listOf(up(600), up(600).first to 34.803))
        val steps = listOf(
            Step.Start("a", now, emptyList()), Step.Wait(bus.leg, null, 2, emptyList()), Step.Ride(bus.leg, null, 2, road),
            Step.Walk(home, -1, null, emptyList()), Step.Arrive("b", home.arr, emptyList()),
        )
        val alerts = OffAlerts()
        val given = ArrayList<Pair<OffAlert, Double>>()
        val track = TripTrack()
        var m = 80.0; var t = now; var step = 2
        while (m < bus.length && step == 2) {
            val fix = bus.fix(m, t)
            alerts.due(2, bus.leg, bus.r, fix, t)?.let { given.add(it to m) }
            step = journeyProgress(steps, 2, bus.r, emptyMap(), t, fix, track)
            if (step != 2) assertTrue("the ride ended ${bus.length - m} m early", bus.length - m < 80)
            m += 22; t += 2
        }
        assertEquals(listOf(OffAlert.NEXT, OffAlert.HERE), given.map { it.first })
        assertTrue(given.all { it.second > bus.at[4] })
    }

    @Test fun `with this stop switched off, next stop still comes, however close the stops`() {
        val close = ride(9107, listOf(32.0 to 34.8, 32.003 to 34.8, 32.006 to 34.8, 32.0072 to 34.8), eta = 70)
        assertEquals(listOf(OffAlert.NEXT), close.go(OffAlerts(), wantHere = false).map { it.alert })
        val again = ride(9108, listOf(32.0 to 34.8, 32.003 to 34.8, 32.006 to 34.8, 32.0072 to 34.8), eta = 70)
        assertEquals(OffAlert.HERE, again.go(OffAlerts()).last().alert)
    }

    @Test fun `stops not looked up yet still count up in order`() {
        val bus = ride(9109, line61)
        val ends = bus.r.stops.filterKeys { it == 1 || it == 5 }
        val at = stopsAlong(bus.leg.copy(tripId = 9110), ends)
        assertEquals(at.sorted(), at)
        assertEquals(bus.length / 2, at[2], 1.0)
    }
}
