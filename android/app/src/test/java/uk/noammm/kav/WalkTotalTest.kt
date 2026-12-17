package uk.noammm.kav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.noammm.kav.data.Moovit.Leg
import uk.noammm.kav.data.Moovit.LegKind
import uk.noammm.kav.ui.Step
import uk.noammm.kav.ui.walkAhead
import uk.noammm.kav.ui.walkTotal

/**
 * A route's walking time (17 Dec 2026: the route cards showed everything but it): the total, and
 * the parts to the first stop and after the last one.
 */
class WalkTotalTest {
    private val t0 = 1_800_000_000L
    private fun walk(fromMin: Int, mins: Int, secs: Int = 0, pathway: Boolean = false) =
        Leg(LegKind.WALK, dep = t0 + fromMin * 60, arr = t0 + (fromMin + mins) * 60 + secs, pathway = pathway)
    private fun leg(kind: LegKind, fromMin: Int, mins: Int) = Leg(kind, dep = t0 + fromMin * 60, arr = t0 + (fromMin + mins) * 60)

    @Test fun walkRideWalk() {
        val w = walkTotal(listOf(walk(0, 4), leg(LegKind.WAIT, 4, 3), leg(LegKind.RIDE, 7, 20), walk(27, 5)))
        assertEquals(9, w.total); assertEquals(4, w.toStop); assertEquals(5, w.fromStop); assertTrue(w.rides)
    }

    @Test fun aChange_itsWalkIsInTheTotalOnly() {
        val w = walkTotal(listOf(
            walk(0, 4), leg(LegKind.RIDE, 4, 10), walk(14, 2, pathway = true), walk(16, 1),
            leg(LegKind.WAIT, 17, 2), leg(LegKind.RIDE, 19, 10), walk(29, 5),
        ))
        assertEquals(12, w.total); assertEquals(4, w.toStop); assertEquals(5, w.fromStop)
    }

    @Test fun onFootAllTheWay() {
        val w = walkTotal(listOf(walk(0, 12)))
        assertEquals(12, w.total); assertEquals(0, w.toStop); assertEquals(0, w.fromStop); assertFalse(w.rides)
    }

    @Test fun doorToDoor_noWalking_orLessThanAMinute() {
        val none = walkTotal(listOf(leg(LegKind.WAIT, 0, 3), leg(LegKind.RIDE, 3, 20)))
        assertEquals(0, none.total); assertEquals(0L, none.seconds)
        val steps = walkTotal(listOf(walk(0, 0, secs = 40), leg(LegKind.RIDE, 1, 20)))
        assertEquals(0, steps.total); assertEquals(40L, steps.seconds)
    }

    @Test fun onTheWay_onlyTheWalkingStillAhead() {
        val first = walk(0, 4); val last = walk(27, 5)
        val ride = leg(LegKind.RIDE, 7, 20)
        val steps = listOf(
            Step.Start("a", t0, emptyList()),
            Step.Walk(first, -1, ride, emptyList()),
            Step.Wait(ride, null, 2, emptyList()),
            Step.Ride(ride, null, 2, emptyList()),
            Step.Walk(last, -1, null, emptyList()),
            Step.Arrive("b", t0 + 32 * 60, emptyList()),
        )
        assertEquals(9, walkAhead(steps, 0, null, t0))
        assertEquals(5, walkAhead(steps, 3, null, t0))
        assertEquals(0, walkAhead(steps, 5, null, t0))
    }
}
