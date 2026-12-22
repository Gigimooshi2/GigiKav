package uk.noammm.kav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.noammm.kav.data.Moovit
import uk.noammm.kav.data.Moovit.Itinerary
import uk.noammm.kav.data.Moovit.Leg
import uk.noammm.kav.data.Moovit.LegKind
import uk.noammm.kav.ui.SoonRoutes

/**
 * The search of 22 Dec 2026, 23:51: "Depart now" had three routes; one tap on "Later" had the 64
 * (setting off 00:08), the R3 / R2 (00:10) and the 63 (05:20-05:50, "leaves in 1 min", live). The owner
 * wants the first two in Now as well; the 63 only if it's the bus that's a minute away.
 */
class SoonRoutesTest {
    private val now = System.currentTimeMillis() / 1000
    private fun min(m: Int) = now + m * 60L

    /** Walk [walk], ride [lines] one after the other, walk [end]; setting off and arriving at these times. */
    private fun trip(dep: Long, arr: Long, walk: Int, end: Int, vararg lines: Int, section: Int = 1): Itinerary {
        val board = dep + walk * 60
        val off = arr - end * 60
        val each = (off - board) / lines.size
        val legs = ArrayList<Leg>()
        legs.add(Leg(LegKind.WALK, dep = dep, arr = board))
        lines.forEachIndexed { i, line ->
            val from = board + i * each
            legs.add(Leg(LegKind.WAIT, lineId = line, fromStop = line * 10, dep = from, arr = from))
            legs.add(Leg(LegKind.RIDE, lineId = line, tripId = line * 1000L + (dep - now) / 60, dep = from, arr = from + each,
                fromStop = line * 10, toStop = line * 10 + 1, stops = listOf(line * 10, line * 10 + 1)))
        }
        legs.add(Leg(LegKind.WALK, dep = off, arr = arr))
        return Itinerary("t$dep-${lines.toList()}", 0, legs, dep, arr, sectionId = section)
    }
    private fun live(line: Int, trip: Long, at: Long) = Moovit.Arrival(
        stopId = line * 10, lineId = line, tripId = trip, staticUtc = at - 480, rtUtc = at, statisticalUtc = 0, status = 0,
        certainty = 1, traffic = 0, frequency = false, rtDropped = false, tracked = false, patternId = line,
    )
    private fun board(vararg a: Moovit.Arrival) = Moovit.Resolved(
        live = a.associateBy { it.key }, patterns = a.associate { it.lineId to listOf(it.lineId * 10, it.lineId * 10 + 1) },
    )
    private fun find(now0: List<Itinerary>, pool: List<Itinerary>, r: Moovit.Resolved = Moovit.Resolved()) =
        SoonRoutes.pick(now0, SoonRoutes.candidates(now0, pool, now), r, now)

    // Now, as in the screenshot: 28, 41 and 47 minutes.
    private val a = trip(min(4), min(33), 1, 7, 4)
    private val b = trip(min(0), min(41), 3, 3, 18, 25)
    private val c = trip(min(0), min(47), 3, 20, 18, 31)
    private val list = listOf(a, b, c)
    // Later.
    private val l64 = trip(min(17), min(68), 11, 20, 64)
    private val r3 = trip(min(19), min(71), 19, 18, 3)
    private val l63 = trip(min(329), min(359), 1, 3, 63)

    @Test fun `the 64 and the R3 are in Now, the 0520 trip isn't`() {
        val got = find(list, listOf(l64, l63, r3))
        assertEquals(listOf(l64, r3), got.later)
        assertTrue(got.first.isEmpty())
    }

    @Test fun `the live 63 a minute away is in Now, on that bus, and first`() {
        val got = find(list, listOf(l64, l63, r3), board(live(63, 777, min(1) + 20)))
        val t = got.first.single()
        assertEquals(listOf(l64, r3), got.later)
        assertEquals(777L, t.rides.single().tripId)
        assertEquals(min(1) + 20, t.rides.single().dep)
        // The same 30 minutes, from now.
        assertEquals(l63.arr - l63.dep, t.arr - t.dep)
        assertEquals(now + 20, t.dep)
        // Each leg starts where the one before it ends.
        t.legs.zipWithNext().forEach { (x, y) -> assertEquals(x.arr, y.dep) }
        assertEquals(t.arr, t.legs.last().arr)
    }

    @Test fun `a live bus you can't walk to in time is no reason to list the 0520 trip`() {
        assertNull(SoonRoutes.onLiveBus(l63, board(live(63, 777, now + 20)), now))
        assertTrue(find(list, listOf(l63), board(live(63, 777, now + 20))).all.isEmpty())
    }

    @Test fun `a live bus sooner than the plan's wait allows shortens the wait, never leaves before now`() {
        // Planned with ten minutes at the stop; the bus is five minutes away and the walk is one.
        val legs = l63.legs.toMutableList()
        legs[0] = legs[0].copy(dep = legs[0].dep - 600, arr = legs[0].arr - 600)
        legs[1] = legs[1].copy(dep = legs[1].dep - 600)
        val waits = Itinerary("w", 0, legs, l63.dep - 600, l63.arr)
        val t = SoonRoutes.onLiveBus(waits, board(live(63, 777, min(5))), now)!!
        assertEquals(now, t.dep)
        t.legs.zipWithNext().forEach { (x, y) -> assertEquals(x.arr, y.dep) }
        assertEquals(min(5), t.rides.single().dep)
    }

    @Test fun `later runs of what Now has, trips too far off and trips far behind stay in Later`() {
        val sameAsA = trip(min(20), min(49), 1, 7, 4)
        val tooLate = trip(min(26), min(50), 1, 3, 90)
        val farBehind = trip(min(16), min(33 + 46), 1, 3, 91)
        assertTrue(find(list, listOf(sameAsA, tooLate, farBehind)).all.isEmpty())
    }

    @Test fun `at most three, the first to arrive first`() {
        val more = (0 until 6).map { trip(min(16), min(70 - it), 1, 3, 100 + it) }
        assertEquals(listOf(65, 66, 67).map { min(it) }, find(list, more).later.map { it.arr })
    }

    @Test fun `a route Now had but Moovit's section limit left out counts too`() {
        val cut = trip(min(2), min(50), 2, 3, 70)
        assertEquals(listOf(cut), find(list, list + cut).later)
    }

    @Test fun `Now having the 0520 trip itself doesn't hide the 63 that's a minute away`() {
        val got = find(list + l63, listOf(l63), board(live(63, 777, min(2))))
        assertEquals(777L, got.first.single().rides.single().tripId)
    }

    @Test fun `in the list, the quickest opens it and the rest follow Moovit's own suggestions`() {
        val bike = Itinerary("bike", 0, listOf(Leg(LegKind.BIKE, dep = now, arr = min(12))), now, min(12), sectionId = 2)
        val quick = trip(min(1), min(20), 1, 3, 63)
        val out = SoonRoutes.placed(list + bike, SoonRoutes.Found(listOf(quick), listOf(l64, r3)))
        assertEquals(listOf(quick, a, b, c, l64, r3, bike), out)
        // Nothing to add: the same list.
        SoonRoutes.placed(list, SoonRoutes.Found()).zip(list).forEach { (x, y) -> assertSame(y, x) }
    }

    @Test fun `the 0520 card says 0520, not tonight's live bus`() {
        val r = board(live(63, 777, min(1)))
        val ride = l63.rides.single()
        assertEquals(listOf(ride.dep), r.departures(ride, null).map { it.timeUtc })
        // Its own bus on the board, or one near its time: the live board as before.
        assertEquals(2, board(live(63, 777, min(1)), live(63, ride.tripId, ride.dep + 60)).departures(ride, null).size)
        assertEquals(2, board(live(63, 777, min(1)), live(63, 778, ride.dep - 300)).departures(ride, null).size)
        // Within the hour: the board, as before.
        val soon = trip(min(29), min(60), 1, 3, 63).rides.single()
        assertEquals(listOf(777L), r.departures(soon, null).map { it.tripId })
    }
}
