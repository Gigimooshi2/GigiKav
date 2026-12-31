package uk.noammm.kav.ui

import uk.noammm.kav.Beta
import uk.noammm.kav.data.Moovit
import kotlin.math.max
import kotlin.math.min

/** Good to a street corner at best (Wi-Fi or cell towers, no GPS): it can't say which side of the doors you're on. */
internal val Fix.rough get() = acc > 50f

/** So far off that it says nothing about where on a route you are. */
internal val Fix.useless get() = acc > 300f

/** How far off the fix may be, in metres. */
internal val Fix.err: Double get() = (if (acc > 0) acc else 20f).toDouble().coerceIn(10.0, 150.0)

/** Lines with stations underground (the light rail, trains, the Carmelit), where the phone has only a rough place. */
private val STATIONS = setOf(Mode.TRAM, Mode.SUBWAY, Mode.TRAIN, Mode.FUNICULAR)

/** How far off a station of [ride] a rough [fix] may put you while you're in it; 0 for a good fix, or a bus. */
internal fun stationSlack(ride: Moovit.Leg?, r: Moovit.Resolved, fix: Fix): Double =
    if (fix.rough && ride != null && legMode(ride, r) in STATIONS) fix.err else 0.0

/**
 * What the trip's loop remembers as it follows you (one per trip, told by [journeyProgress]), for the
 * two things a single look at the phone's place can't tell:
 *
 * Whether you've got on. Underground there's no GPS, only a rough place with no speed to it, so it's
 * told by where you've been, on along the line faster than anyone walks ([moved]), or failing that by
 * the clock: a train left while you stood waiting for it ([left]). (The R1 from Abba Hillel, 31 Dec
 * 2026: well on the way, and Kav still at the platform. Only 18 km/h by the phone took you off the
 * wait, and since there was a place, rough as it was, the clock wasn't asked.)
 *
 * Whether you've arrived, which ends the trip. One place at the door isn't enough, nor is the plan's
 * time: you've been there a while ([stayed]), and if you turn out not to be, it's taken back
 * ([notThere]). (The same ride: the trip ended with stops still to go.)
 */
internal class TripTrack {
    private val fixes = ArrayDeque<Fix>()
    /** The departures that were still to come while you waited, by trip: the last word on each, and if it was live. */
    private val board = HashMap<Long, Pair<Long, Boolean>>()
    private var waiting = 0L to 0L          // the ride waited for, and since when
    private var step = -1
    private var since = 0L                  // on this step
    private var boarded: Long? = null       // when the ride you're on left, as far as known
    private var arrivedFrom = -1            // the step Kav took you off when it took you for arrived

    /** You said yourself that you're further back than Kav thought ("I'm here"). */
    private var putBack = false

    /** The last place that says anything. */
    val last: Fix? get() = fixes.lastOrNull()

    fun follow(steps: List<Step>, current: Int, r: Moovit.Resolved, chosen: Map<Int, Int>, now: Long, fix: Fix?) {
        // Moved by hand ("I'm here"), or just started following.
        if (current != step) {
            val known = step >= 0
            putBack = known && current < step
            if (putBack) fixes.clear()
            arrivedFrom = -1
            enter(steps, current, now)
            if (!known) boarded = null
        }
        if (fix != null && !fix.useless && fix != fixes.lastOrNull()) {
            fixes.addLast(fix)
            while (fix.at - fixes.first().at > TRACK_S) fixes.removeFirst()
        }
        val wait = steps[current] as? Step.Wait ?: return
        val (ride, leg) = boardingChoice(wait.ride, wait.wait, chosen[wait.legIndex] ?: 0)
        if (waiting.first != ride.tripId) { waiting = ride.tripId to now; board.clear() }
        for (d in r.departures(ride, leg)) {
            if (d.tripId == 0L) continue
            if (d.status == 3) board.remove(d.tripId)
            // Not one that was leaving just as you came.
            else if (d.tripId in board || d.timeUtc > max(now, waiting.second + CATCH_S)) board[d.tripId] = d.timeUtc to d.live
        }
    }

    private fun enter(steps: List<Step>, current: Int, now: Long) {
        step = current; since = now
        if (steps[current] is Step.Ride) boarded = board.values.map { it.first }.filter { it <= now + 60 }.maxOrNull() ?: now
        board.clear(); waiting = 0L to 0L
    }

    /** Kav itself moved you on to [current]. */
    fun reached(steps: List<Step>, current: Int, r: Moovit.Resolved, chosen: Map<Int, Int>, now: Long) {
        if (current == step) return
        val from = step
        val ride = (steps[current] as? Step.Ride)?.let { boardingChoice(it.ride, it.wait, chosen[it.legIndex] ?: 0).first }
        // Kav Beta log: what it was judged by.
        if (ride != null) Beta.log("boarded", "by" to when {
            (last?.speed ?: 0f) > 5f -> "speed"; moved(ride) -> "route"; left(now) -> "clock"; else -> "plan"
        }, "acc" to last?.acc?.toInt(), "rail" to (legMode(ride, r) in STATIONS))
        enter(steps, current, now)
        putBack = false
        if (current == steps.lastIndex) arrivedFrom = from
        if (current == steps.lastIndex) Beta.log("arrived", "from" to from, "acc" to last?.acc?.toInt(), "fix_age" to last?.let { now - it.at })
    }

    /** A departure you were waiting for has left. */
    fun left(now: Long): Boolean = board.values.any { (at, live) -> now >= at + if (live) LEFT_LIVE_S else LEFT_S }

    /** With no place at all: the plan's own departure has left, and it was still to come when you got to the stop. */
    fun planLeft(dep: Moovit.Departure, now: Long): Boolean =
        !putBack && dep.status != 3 && now >= dep.timeUtc && (board.isEmpty() || dep.timeUtc >= waiting.second)

    /** When the ride you're on is due at your stop: from when it left, not the plan's time (you may be on another one). */
    fun rideEnd(ride: Moovit.Leg): Long = boarded?.let { it + max(0L, ride.arr - ride.dep) } ?: ride.arr

    /** When a leg that isn't a ride is over by the clock: the plan's time, or later if you set out on it later. */
    fun legEnd(leg: Moovit.Leg): Long = max(leg.arr, since + leg.minutes * 60L)

    /**
     * You've gone along [ride]'s route from place to place to place, each stretch faster than walking
     * whatever the places are off by, and not back. Three and not two: one wrong place (they jump from
     * one cell tower to another) is never enough.
     */
    fun moved(ride: Moovit.Leg): Boolean {
        val shape = ride.shape
        val now = last ?: return false
        fun onRoute(f: Fix) = distanceToPath(f.lat, f.lon, shape) < 50 + f.err
        if (shape.size < 2 || !onRoute(now)) return false
        // The middle of each quarter of a minute, so that a single fix that's off doesn't count.
        val at = fixes.groupBy { it.at / PLACE_S }.values.map { g ->
            Fix(g.map { it.lat }.sorted()[g.size / 2], g.map { it.lon }.sorted()[g.size / 2], g.map { it.at }.average().toLong(), acc = g.maxOf { it.err }.toFloat())
        }
        val k = at.lastIndex
        if (k < 2 || !onRoute(at[k])) return false
        val along = at.map { alongPath(it.lat, it.lon, shape) }
        if (along[k] < START_M + at[k].err) return false
        val from = (k downTo 1).firstOrNull { along[it - 1] - along[it] > max(STRETCH_M, SURE * (at[it - 1].err + at[it].err)) } ?: 0
        fun went(a: Int, b: Int, sure: Double = SURE): Boolean {
            // On a road the route takes twice, the nearest point alone can jump: you've come no further than this.
            val far = min(along[b] - along[a], metres(at[a].lat, at[a].lon, at[b].lat, at[b].lon))
            return far > max(STRETCH_M, sure * (at[a].err + at[b].err) + WALK_MPS * (at[b].at - at[a].at))
        }
        // The second stretch has to be the clearer one: two places a jump apart from the first differ too, by what they're off.
        return (k - 1 downTo from + 1).any { j -> onRoute(at[j]) && went(j, k, SURER) && (j - 1 downTo from).any { i -> went(i, j) } }
    }

    /**
     * You've been within [reach] metres of [p] for [secs] seconds, by every place in that time, and not
     * just passing. A rough one can't say you're there (unless [rough]), only that you aren't.
     */
    fun stayed(p: Pair<Double, Double>, reach: Double, secs: Long, now: Long, rough: Boolean = false): Boolean {
        var from: Long? = null
        for (f in fixes.asReversed()) {
            val away = f.distanceTo(p)
            if (f.rough && !rough) { if (away > reach + f.err) break else continue }
            if (away >= (if (f.rough) max(reach, f.err) else reach) || f.speed > 3f) break
            from = f.at
        }
        return from != null && now - from >= secs
    }

    /** Kav took you for arrived and you're plainly somewhere else: the ride you're still on, else the step you were on before. */
    fun notThere(steps: List<Step>, chosen: Map<Int, Int>, live: Fix?, now: Long): Int? {
        val end = (steps.last() as? Step.Arrive)?.focus?.lastOrNull() ?: return null
        val before = arrivedFrom.takeIf { it in 0 until steps.lastIndex } ?: return null
        if (live == null || live.rough || live.distanceTo(end) < 150) return null
        val back = (0..before).lastOrNull { steps[it] is Step.Ride }?.takeIf {
            val on = steps[it] as Step.Ride
            val road = boardingChoice(on.ride, on.wait, chosen[on.legIndex] ?: 0).first.shape
            live.aboard(road) && alongPath(live.lat, live.lon, road) < pathLength(road) - 150
        } ?: before
        Beta.log("not_arrived", "back_to" to back, "away" to live.distanceTo(end).toInt())
        step = back; since = now; arrivedFrom = -1
        return back
    }

    companion object {
        /** At the door this long before it counts as arrived. */
        const val THERE_S = 15L
        /** With no place to go by, this long after you were due before the trip is taken to be over. */
        const val OVERDUE_S = 15 * 60L

        private const val TRACK_S = 360L
        private const val PLACE_S = 15L
        private const val START_M = 150.0
        private const val STRETCH_M = 100.0
        private const val WALK_MPS = 2.5
        private const val SURE = 0.75
        private const val SURER = 1.5
        private const val CATCH_S = 45L
        private const val LEFT_LIVE_S = 60L
        private const val LEFT_S = 120L
    }
}
