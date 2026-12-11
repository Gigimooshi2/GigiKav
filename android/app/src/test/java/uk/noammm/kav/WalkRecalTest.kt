package uk.noammm.kav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.noammm.kav.data.Moovit
import uk.noammm.kav.data.Moovit.Leg
import uk.noammm.kav.data.Moovit.LegKind
import uk.noammm.kav.ui.Step
import uk.noammm.kav.ui.buildSteps

/**
 * A recalculated walk must slot into the trip without moving anything else: the same number of
 * legs and steps, every ride still at its place (the chosen line is remembered by leg index), and
 * the walk step carrying the new path, distance and time.
 */
class WalkRecalTest {
    private fun line(lat: Double) = listOf(lat to 34.80, lat + 0.001 to 34.80, lat + 0.002 to 34.801)
    private val t0 = 1_800_000_000L

    private val legs = listOf(
        Leg(LegKind.WALK, dep = t0, arr = t0 + 240, toStop = 10, meters = 300, shape = line(32.00)),            // 0  walk 1
        Leg(LegKind.WALK, dep = t0 + 240, arr = t0 + 300, toStop = 11, meters = 100, shape = line(32.01)),      // 1   (same run)
        Leg(LegKind.WAIT, lineId = 5, dep = t0 + 300, arr = t0 + 480, fromStop = 11),                           // 2
        Leg(LegKind.RIDE, lineId = 5, tripId = 1, dep = t0 + 480, arr = t0 + 1200, fromStop = 11, toStop = 20, stops = listOf(11, 20), shape = line(32.02)), // 3
        Leg(LegKind.WALK, dep = t0 + 1200, arr = t0 + 1320, toStop = 21, pathway = true),                       // 4  out of the station
        Leg(LegKind.WALK, dep = t0 + 1320, arr = t0 + 1500, toStop = 22, meters = 200, shape = line(32.03)),    // 5  walk 2
        Leg(LegKind.WALK, dep = t0 + 1500, arr = t0 + 1500, toStop = 22, meters = 10),                          // 6   (same run)
        Leg(LegKind.WAIT, lineId = 6, dep = t0 + 1500, arr = t0 + 1620, fromStop = 22),                         // 7
        Leg(LegKind.RIDE, lineId = 6, tripId = 2, dep = t0 + 1620, arr = t0 + 2400, fromStop = 22, toStop = 30, stops = listOf(22, 30), shape = line(32.04)), // 8
        Leg(LegKind.WALK, dep = t0 + 2400, arr = t0 + 2520, meters = 150, shape = line(32.05)),                 // 9  walk 3, to the door
    )
    private fun trip(l: List<Leg>) = Moovit.Itinerary("t", 0, l, t0, t0 + 2520)
    private val path = listOf(32.5 to 34.9, 32.501 to 34.9, 32.502 to 34.901)
    private val now = t0 + 100

    private fun check(ordinal: Int, walkStep: Int, mainLeg: Int) {
        val out = WalkRecal.replaced(legs, ordinal, path, 420, 360, now)
        assertNotNull(out); out!!
        assertEquals("same number of legs", legs.size, out.size)
        assertEquals("same kinds, in place", legs.map { it.kind }, out.map { it.kind })
        assertEquals(path, out[mainLeg].shape)
        assertEquals(420, out[mainLeg].meters)
        // Nothing outside the walk's own run is touched.
        legs.indices.filter { legs[it].kind != LegKind.WALK }.forEach { assertEquals(legs[it], out[it]) }

        val before = buildSteps(trip(legs), "from", "to")
        val after = buildSteps(trip(out), "from", "to")
        assertEquals("same steps", before.map { it::class }, after.map { it::class })
        assertEquals(
            "rides keep their leg index",
            before.filterIsInstance<Step.Ride>().map { it.legIndex }, after.filterIsInstance<Step.Ride>().map { it.legIndex },
        )
        assertEquals(before.filterIsInstance<Step.Wait>().map { it.legIndex }, after.filterIsInstance<Step.Wait>().map { it.legIndex })
        val was = before[walkStep] as Step.Walk
        val walk = after[walkStep] as Step.Walk
        assertEquals("still walks to the same stop", was.toStop, walk.toStop)
        assertEquals(path, walk.leg.shape)
        assertEquals(420, walk.leg.meters)
        // Every other walk is as it was.
        before.indices.filter { it != walkStep && before[it] is Step.Walk }.forEach {
            assertEquals((before[it] as Step.Walk).leg, (after[it] as Step.Walk).leg)
        }
    }

    @Test fun firstWalk() {
        check(ordinal = 0, walkStep = 1, mainLeg = 0)
        val walk = buildSteps(trip(WalkRecal.replaced(legs, 0, path, 420, 360, now)!!), "from", "to")[1] as Step.Walk
        assertEquals("six minutes from now", 6, walk.leg.minutes)
        assertEquals(now, walk.leg.dep)
    }

    @Test fun walkOutOfAStation() {
        check(ordinal = 1, walkStep = 4, mainLeg = 5)
        val walk = buildSteps(trip(WalkRecal.replaced(legs, 1, path, 420, 360, now)!!), "from", "to")[4] as Step.Walk
        assertEquals("the station exit is behind you: only the new walk's time", 6, walk.leg.minutes)
        assertEquals("still marked as leaving the station, from the new path's start", path.first(), walk.exitAt)
    }

    @Test fun lastWalk() = check(ordinal = 2, walkStep = 7, mainLeg = 9)

    @Test fun noSuchWalk() = assertNull(WalkRecal.replaced(legs, 3, path, 420, 360, now))

    @Test fun aTinyRunIsNotCounted() {
        // A 10 m hop the steps leave out must not shift which walk is which.
        val withHop = legs.take(4) + Leg(LegKind.WALK, dep = t0 + 1200, arr = t0 + 1200, meters = 10) +
            Leg(LegKind.WAIT, lineId = 9, dep = t0 + 1200, arr = t0 + 1200) + legs.drop(4)
        val out = WalkRecal.replaced(withHop, 1, path, 420, 360, now)!!
        assertEquals(path, out[7].shape)
        assertTrue(out[4].shape.isEmpty())
        assertEquals(buildSteps(trip(withHop), "a", "b").size, buildSteps(trip(out), "a", "b").size)
    }
}
