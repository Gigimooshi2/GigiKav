package uk.noammm.kav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.noammm.kav.data.Moovit
import uk.noammm.kav.data.Moovit.Leg
import uk.noammm.kav.data.Moovit.LegKind
import uk.noammm.kav.ui.Fix
import uk.noammm.kav.ui.rideEta
import uk.noammm.kav.ui.rideMinsLeft

/**
 * A bus that leaves its route keeps the live time Moovit had for it before (the 63 on 13 Dec 2026:
 * 14 minutes off the route, then "2 min" with 9 stops to go, then 10). The ride's time must not be
 * that old time once it's stale, and must stay Moovit's while it's fresh.
 */
class StaleBusTimeTest {
    private val t0 = 1_800_000_000L
    // 3 km straight north; the ride is timetabled at 25 minutes.
    private val shape = (0..27).map { 32.0 + it * 0.001 to 34.80 }
    private val ride = Leg(LegKind.RIDE, lineId = 5, tripId = 1, dep = t0, arr = t0 + 1500, fromStop = 10, toStop = 20,
        stops = listOf(10, 20), shape = shape)

    private fun bus(lat: Double, lon: Double, sample: Long, rt: Long, status: Int, predicted: Long) = Moovit.Arrival(
        stopId = 20, lineId = 5, tripId = 1, staticUtc = t0 + 1500, rtUtc = rt, statisticalUtc = 0, status = 0,
        certainty = 1, traffic = 0, frequency = false, rtDropped = false, tracked = true, lat = lat, lon = lon,
        vehicleId = "bus", sampleUtc = sample, vehicleStatus = status, locSource = 1, predictedUtc = predicted,
    )
    private fun live(a: Moovit.Arrival) = Moovit.Resolved(live = mapOf(a.key to a))

    @Test fun `on its route, Moovit's time is the ride's time`() {
        val now = t0 + 600
        val a = bus(32.010, 34.80, now - 30, rt = t0 + 1700, status = 1, predicted = now - 30)
        assertEquals(t0 + 1700, rideEta(ride, Fix(32.010, 34.80, now), now, live(a)))
        assertFalse(rideMinsLeft(ride, Fix(32.010, 34.80, now), now, live(a)).second)
    }

    @Test fun `a short swerve off the route keeps Moovit's time`() {
        val now = t0 + 600
        val a = bus(32.010, 34.803, now - 30, rt = t0 + 1700, status = 2, predicted = now - 90)
        assertEquals(t0 + 1700, rideEta(ride, Fix(32.010, 34.803, now), now, live(a)))
    }

    @Test fun `long off the route, the old time is pushed back by the time spent off it`() {
        val now = t0 + 1500
        // Left the route 14 minutes ago with a time 2 minutes from now; still 600 m off it.
        val a = bus(32.012, 34.806, now - 30, rt = now + 120, status = 2, predicted = now - 30 - 840)
        val eta = rideEta(ride, Fix(32.012, 34.806, now), now, live(a))
        assertEquals(now + 120 + 840, eta)
        val (mins, rough) = rideMinsLeft(ride, Fix(32.012, 34.806, now), now, live(a))
        assertEquals(16, mins)
        assertTrue("marked as a guess", rough)
    }

    @Test fun `back on the route but not timed yet, the time comes from where you are`() {
        val now = t0 + 1500
        // 40% along the route, Moovit still on its 14-minute-old time.
        val a = bus(32.0108, 34.80, now - 30, rt = now + 120, status = 2, predicted = now - 30 - 840)
        val eta = rideEta(ride, Fix(32.0108, 34.80, now), now, live(a))!!
        assertEquals((now + 0.6 * 1500).toLong().toDouble(), eta.toDouble(), 5.0)
        assertTrue(rideMinsLeft(ride, Fix(32.0108, 34.80, now), now, live(a)).second)
    }
}
