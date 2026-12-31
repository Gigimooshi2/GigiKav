package uk.noammm.kav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.noammm.kav.data.Moovit
import uk.noammm.kav.data.Moovit.Departure
import uk.noammm.kav.data.Moovit.Leg
import uk.noammm.kav.data.Moovit.LegKind
import uk.noammm.kav.ui.Fix
import uk.noammm.kav.ui.Step
import uk.noammm.kav.ui.TripTrack
import uk.noammm.kav.ui.buildSteps
import uk.noammm.kav.ui.journeyProgress
import uk.noammm.kav.ui.pathLength
import uk.noammm.kav.ui.pointAlong
import kotlin.random.Random

/**
 * Getting on and arriving. On the R1 on 31 Dec 2026, 19:23, Kav didn't notice its rider was on the
 * train (underground: places good to 100 m, no speed), and at 19:33 it ended the trip before the stop.
 */
class TripTrackTest {
    private val start = System.currentTimeMillis() / 1000

    /** The R1 from Abba Hillel to Shlomo: where its stops are and the timetable's seconds from the first. */
    private val r1 = listOf(
        32.082911 to 34.802729, 32.081554 to 34.796524, 32.076636 to 34.792005, 32.070168 to 34.788406,
        32.065272 to 34.782824, 32.062791 to 34.775131, 32.058423 to 34.763033, 32.054357 to 34.759484,
    )
    private val clock = listOf(0, 99, 199, 300, 420, 540, 717, 926)
    private val stopsAt = r1.indices.map { pathLength(r1.subList(0, it + 1)) }
    private val length = pathLength(r1)
    private val home = 32.0537 to 34.7600       // some 90 m from the last stop

    /** Where the train is [s] seconds after leaving, standing 25 s at each stop. */
    private fun train(s: Long): Double {
        if (s <= 0) return 0.0
        val k = clock.indexOfLast { it <= s }
        if (k == clock.lastIndex) return length
        return stopsAt[k] + (stopsAt[k + 1] - stopsAt[k]) * ((s - clock[k]).toDouble() / (clock[k + 1] - clock[k] - 25)).coerceAtMost(1.0)
    }

    private val START = 0; private val WALK = 1; private val WAIT = 2; private val RIDE = 3; private val HOME = 4; private val ARRIVE = 5

    /** The trip: a walk to the station, the planned train at [dep] (and the ones after it), a short walk home. */
    private inner class Trip(val dep: Long, rail: Boolean = true, next: List<Long> = listOf(dep, dep + 660, dep + 1320)) {
        val ids = r1.indices.map { it + 1 }
        val trains = next.mapIndexed { i, t -> Departure(7001L + i, t) }
        val ride = Leg(LegKind.RIDE, lineId = 1, tripId = 7001, dep = dep, arr = dep + 926, fromStop = 1, toStop = ids.last(), stops = ids, shape = r1)
        val wait = Leg(LegKind.WAIT, dep = dep - 120, arr = dep, alternatives = listOf(Leg(LegKind.WAIT, lineId = 1, nextDeps = trains)))
        val walk = Leg(LegKind.WALK, dep = dep - 360, arr = dep - 120, toStop = 1, meters = 160, shape = listOf(32.0840 to 34.8035, r1.first()))
        val last = Leg(LegKind.WALK, dep = dep + 926, arr = dep + 986, fromStop = ids.last(), meters = 95, shape = listOf(r1.last(), home))
        val r = Moovit.Resolved(
            lines = mapOf(1 to Moovit.LineInfo(1, "R1", 77, "", "", "")), routeTypes = mapOf(77 to if (rail) 0 else 3),
            stops = r1.mapIndexed { i, p -> i + 1 to Moovit.StopInfo(i + 1, "s$i", "", p.first, p.second) }.toMap(),
        )
        val steps = buildSteps(Moovit.Itinerary("x", 0, listOf(walk, wait, ride, last), dep - 360, dep + 986), "a", "b")
        val track = TripTrack()
        var step = WAIT
        val went = ArrayList<Pair<Long, Int>>()    // each step moved to, and when

        /** Looks every 2 s from [from] to [to], with the last place [at] gave (null: nothing new). */
        fun go(from: Long, to: Long, at: (Long) -> Fix?) {
            var fix: Fix? = null
            for (t in from..to step 2) {
                at(t)?.let { fix = it }
                val was = step
                step = journeyProgress(steps, step, r, emptyMap(), t, fix, track)
                if (step != was) went.add(t to step)
            }
        }
        fun reached(k: Int) = went.firstOrNull { it.second == k }?.first
    }

    private val rnd = Random(11)
    private fun gauss() = kotlin.math.sqrt(-2 * kotlin.math.ln(rnd.nextDouble().coerceAtLeast(1e-9))) * kotlin.math.cos(2 * Math.PI * rnd.nextDouble())

    /** A place near [p] as the phone gives it: good to [acc] metres, with no speed unless it's GPS. */
    private fun near(p: Pair<Double, Double>, t: Long, acc: Float, speed: Float = 0f): Fix {
        val s = acc / 1.5
        return Fix(p.first + gauss() * s / 110_574, p.second + gauss() * s / 94_300, t, speed, acc)
    }
    private fun along(m: Double) = pointAlong(r1, m)!!

    @Test fun `on the train underground, with places good to 100 m and no speed`() {
        repeat(40) { n ->
            // The timetable's train is a long way off, so only the way along the line can tell.
            val trip = Trip(start + 5000, next = listOf(start + 5000))
            trip.go(start - 120, start + 420) { t -> if ((t + n) % 10 < 2) near(along(train(t - start)), t, 100f) else null }
            val on = trip.reached(RIDE)
            assertTrue("run $n: ${trip.went}", on != null && on > start && on <= start + 240)
            assertEquals(RIDE, trip.step)
        }
    }

    @Test fun `the phone's place stands still underground, and the train left while you stood there`() {
        val trip = Trip(start)
        trip.go(start - 240, start + 400) { t -> if (t % 6 < 2) near(along(0.0), t, 120f) else null }
        assertEquals(start + 120, trip.reached(RIDE))
    }

    @Test fun `no place at all underground`() {
        val trip = Trip(start)
        trip.go(start - 300, start + 800) { t -> if (t < start - 200) near(along(0.0), t, 30f) else null }
        assertEquals(RIDE, trip.step)
        assertTrue(trip.reached(RIDE)!! in start..start + 10)
    }

    @Test fun `on the platform till the train comes, however rough the place`() {
        repeat(60) { n ->
            val trip = Trip(start + 600)
            trip.go(start - 120, start + 600) { t -> if ((t + n) % (2 + n % 5 * 4) < 2) near(along(0.0), t, 60f + n % 4 * 20) else null }
            assertEquals("run $n", WAIT, trip.step)
        }
    }

    @Test fun `a place that jumps away and back is not a ride`() {
        repeat(60) { n ->
            val trip = Trip(start + 900); val jump = rnd.nextLong(60, 500); val far = rnd.nextDouble(300.0, 3000.0)
            trip.go(start - 120, start + 700) { t -> if ((t + n) % 10 < 2) near(along(if (t - start in jump..jump + 40) far else 0.0), t, 80f) else null }
            assertEquals("run $n", WAIT, trip.step)
        }
    }

    @Test fun `walking along the line is not a ride`() {
        repeat(60) { n ->
            val trip = Trip(start + 5000)
            trip.go(start, start + 900) { t -> if ((t + n) % (2 + n % 3 * 8) < 2) near(along((t - start) * 1.5), t, if (n % 2 == 0) 20f else 60f, 1.5f.takeIf { n % 2 == 0 } ?: 0f) else null }
            assertEquals("run $n", WAIT, trip.step)
        }
    }

    @Test fun `a bus that left without you is not judged by the clock`() {
        val trip = Trip(start, rail = false)
        trip.go(start - 200, start + 400) { t -> near(along(0.0), t, 60f) }
        assertEquals(WAIT, trip.step)
    }

    @Test fun `back to the platform by hand stays there until the next train`() {
        val trip = Trip(start)
        trip.go(start - 240, start + 130) { t -> near(along(0.0), t, 120f) }
        assertEquals(RIDE, trip.step)
        trip.step = WAIT
        trip.go(start + 132, start + 700) { t -> near(along(0.0), t, 120f) }
        assertEquals(WAIT, trip.step)
        trip.go(start + 702, start + 800) { t -> near(along(0.0), t, 120f) }
        assertEquals(RIDE, trip.step)
    }

    @Test fun `a trip planned for an earlier train doesn't end while you're on this one`() {
        // Planned for the train 11 min before the one you got on, and no place after the platform.
        val trip = Trip(start - 660)
        trip.go(start - 200, start + 926) { t -> if (t < start - 20) near(along(0.0), t, 30f) else null }
        assertEquals(RIDE, trip.step)
        assertTrue("${trip.went}", trip.reached(HOME) == null)
        // Up on the street at the other end, and home.
        trip.go(start + 960, start + 1100) { t -> near(if (t < start + 1040) r1.last() else home, t, 15f) }
        assertEquals(ARRIVE, trip.step)
    }

    @Test fun `one place at the door doesn't end the trip from the train`() {
        for (acc in listOf(20f, 100f)) {
            val trip = Trip(start)
            trip.go(start - 200, start + 700) { t ->
                if (t % 6 >= 2) null
                else if (t in start + 640..start + 646) Fix(home.first, home.second, t, 0f, acc)
                else near(along(train(t - start)), t, 100f)
            }
            assertEquals("±$acc: ${trip.went}", RIDE, trip.step)
        }
    }

    @Test fun `a rough place at the door, however long, doesn't end the trip`() {
        val trip = Trip(start)
        trip.go(start - 200, start + 700) { t -> if (t < start + 600) near(along(train(t - start)), t, 100f) else Fix(home.first, home.second, t, 0f, 100f) }
        assertTrue("${trip.went}", trip.reached(RIDE) != null && trip.step < ARRIVE)
    }

    @Test fun `riding past the door is not arriving`() {
        // The line goes on past home: home is beside the road, one stop before yours.
        val trip = Trip(start)
        val door = along(stopsAt[6] + 250)
        val steps = trip.steps.dropLast(1) + Step.Arrive("b", start + 986, listOf(door))
        var step = RIDE; val track = TripTrack()
        for (t in start + 600..start + 850 step 2)
            step = maxOf(step, journeyProgress(steps, step, trip.r, emptyMap(), t, along(train(t - start)).let { Fix(it.first, it.second, t, 8f, 8f) }, track))
        assertEquals(RIDE, step)
    }

    @Test fun `taken for arrived by mistake, the trip goes back to the ride`() {
        val trip = Trip(start); trip.step = RIDE
        // Half a minute of good-looking places at home (a train's own Wi-Fi does this), then the street.
        trip.go(start + 600, start + 760) { t ->
            if (t in start + 640..start + 670) Fix(home.first, home.second, t, 0f, 20f) else near(along(train(t - start)), t, 10f, 8f)
        }
        assertEquals("${trip.went}", RIDE, trip.step)
    }

    @Test fun `walking home ends the trip once you're at the door`() {
        val trip = Trip(start); trip.step = RIDE
        fun walk(s: Long) = pointAlong(listOf(r1.last(), home), s * 1.2)!!
        trip.go(start + 700, start + 1100) { t ->
            if (t < start + 940) along(train(t - start)).let { Fix(it.first, it.second, t, if (t - start < 895) 8f else 0f, 8f) }
            else near(walk(t - start - 940), t, 8f, if (t < start + 1010) 1.2f else 0f)
        }
        assertEquals(ARRIVE, trip.step)
        val at = trip.reached(ARRIVE)!! - start
        assertTrue("arrived after $at s", at in 960..1030)
    }

    @Test fun `with location off the trip still ends, long after it was due`() {
        val trip = Trip(start); trip.step = HOME
        trip.go(start + 926, start + 986 + 15 * 60 - 20) { null }
        assertEquals(HOME, trip.step)
        trip.go(start + 986 + 15 * 60, start + 986 + 16 * 60) { null }
        assertEquals(ARRIVE, trip.step)
    }

    @Test fun `on a bus with GPS nothing changes`() {
        val trip = Trip(start, rail = false)
        trip.go(start - 100, start + 100) { t -> along(train(t - start)).let { Fix(it.first, it.second, t, if (t > start) 9f else 0f, 8f) } }
        assertTrue("${trip.went}", trip.reached(RIDE)!! in start..start + 15)
    }
}
