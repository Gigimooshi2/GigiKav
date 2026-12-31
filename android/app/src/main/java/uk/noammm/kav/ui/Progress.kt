package uk.noammm.kav.ui

import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.data.Moovit
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** [acc]: good to that many metres, as the phone says (0: it doesn't). A place with no GPS behind it has no [speed]. */
data class Fix(val lat: Double, val lon: Double, val at: Long, val speed: Float = 0f, val acc: Float = 0f)

private const val FRESH_S = 150L

internal fun Fix.isFresh(now: Long) = now - at <= FRESH_S
internal fun Fix.distanceTo(p: Pair<Double, Double>) = metres(lat, lon, p.first, p.second)
internal fun Fix.aboard(shape: List<Pair<Double, Double>>) =
    shape.size >= 2 && distanceToPath(lat, lon, shape) < max(80.0, err) && alongPath(lat, lon, shape) >= 60

internal class Flat(lat0: Double, lon0: Double) {
    private val kx = cos(Math.toRadians(lat0)) * 111_320.0
    private val ky = 110_574.0
    private val lat0 = lat0; private val lon0 = lon0
    fun x(lon: Double) = (lon - lon0) * kx
    fun y(lat: Double) = (lat - lat0) * ky
}

internal fun distanceToPath(lat: Double, lon: Double, path: List<Pair<Double, Double>>): Double {
    if (path.isEmpty()) return Double.MAX_VALUE
    if (path.size == 1) return metres(lat, lon, path[0].first, path[0].second)
    val f = Flat(lat, lon)
    var best = Double.MAX_VALUE
    for (i in 0 until path.lastIndex) {
        val ax = f.x(path[i].second); val ay = f.y(path[i].first)
        val bx = f.x(path[i + 1].second); val by = f.y(path[i + 1].first)
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else ((-ax) * dx + (-ay) * dy) / len2
        val u = t.coerceIn(0.0, 1.0)
        val px = ax + dx * u; val py = ay + dy * u
        best = min(best, sqrt(px * px + py * py))
    }
    return best
}

/** For each stretch of [path], the place on it nearest to (lat, lon): metres along the path, metres off it. */
internal inline fun eachStretch(lat: Double, lon: Double, path: List<Pair<Double, Double>>, at: (along: Double, off: Double) -> Unit) {
    val f = Flat(lat, lon)
    var walked = 0.0
    for (i in 0 until path.lastIndex) {
        val ax = f.x(path[i].second); val ay = f.y(path[i].first)
        val bx = f.x(path[i + 1].second); val by = f.y(path[i + 1].first)
        val dx = bx - ax; val dy = by - ay
        val len = sqrt(dx * dx + dy * dy)
        val seg = metres(path[i].first, path[i].second, path[i + 1].first, path[i + 1].second)
        val t = if (len == 0.0) 0.0 else (((-ax) * dx + (-ay) * dy) / (len * len)).coerceIn(0.0, 1.0)
        val px = ax + dx * t; val py = ay + dy * t
        at(walked + seg * t, sqrt(px * px + py * py))
        walked += seg
    }
}

internal fun alongPath(lat: Double, lon: Double, path: List<Pair<Double, Double>>): Double {
    var best = Double.MAX_VALUE; var bestAlong = 0.0
    eachStretch(lat, lon, path) { along, off -> if (off < best) { best = off; bestAlong = along } }
    return bestAlong
}

internal fun bearingAlong(lat: Double, lon: Double, path: List<Pair<Double, Double>>, lookahead: Double = 40.0): Float? {
    if (path.size < 2) return null
    val at = alongPath(lat, lon, path)
    val from = pointAlong(path, at) ?: return null
    val to = pointAlong(path, at + lookahead) ?: path.last()
    val back = pointAlong(path, max(0.0, at - lookahead)) ?: path.first()
    val (a, b) = if (metres(from.first, from.second, to.first, to.second) > 3.0) from to to else back to from
    return bearing(a.first, a.second, b.first, b.second)
}

internal fun pointAlong(path: List<Pair<Double, Double>>, metresAlong: Double): Pair<Double, Double>? {
    if (path.isEmpty()) return null
    if (path.size == 1 || metresAlong <= 0.0) return path.first()
    var walked = 0.0
    for (i in 0 until path.lastIndex) {
        val seg = metres(path[i].first, path[i].second, path[i + 1].first, path[i + 1].second)
        if (walked + seg >= metresAlong) {
            val t = if (seg == 0.0) 0.0 else (metresAlong - walked) / seg
            return (path[i].first + (path[i + 1].first - path[i].first) * t) to
                (path[i].second + (path[i + 1].second - path[i].second) * t)
        }
        walked += seg
    }
    return path.last()
}

internal fun bearing(la1: Double, lo1: Double, la2: Double, lo2: Double): Float {
    val p1 = Math.toRadians(la1); val p2 = Math.toRadians(la2)
    val dl = Math.toRadians(lo2 - lo1)
    val y = kotlin.math.sin(dl) * cos(p2)
    val x = cos(p1) * kotlin.math.sin(p2) - kotlin.math.sin(p1) * cos(p2) * cos(dl)
    return ((Math.toDegrees(kotlin.math.atan2(y, x)) + 360.0) % 360.0).toFloat()
}

internal fun splitPath(path: List<Pair<Double, Double>>, lat: Double, lon: Double): Pair<List<Pair<Double, Double>>, List<Pair<Double, Double>>> {
    if (path.size < 2) return path to emptyList()
    val at = alongPath(lat, lon, path)
    val cut = pointAlong(path, at) ?: return emptyList<Pair<Double, Double>>() to path
    var walked = 0.0
    for (i in 0 until path.lastIndex) {
        val seg = metres(path[i].first, path[i].second, path[i + 1].first, path[i + 1].second)
        if (walked + seg >= at) {
            return (path.subList(0, i + 1) + cut) to (listOf(cut) + path.subList(i + 1, path.size))
        }
        walked += seg
    }
    return path to emptyList()
}

private fun rideOf(step: Step.Wait, chosen: Map<Int, Int>) = boardingChoice(step.ride, step.wait, chosen[step.legIndex] ?: 0).first
private fun rideOf(step: Step.Ride, chosen: Map<Int, Int>) = boardingChoice(step.ride, step.wait, chosen[step.legIndex] ?: 0).first

internal fun stepTarget(step: Step, r: Moovit.Resolved, chosen: Map<Int, Int>): Pair<Double, Double>? = when (step) {
    is Step.Start -> step.focus.firstOrNull()
    is Step.Walk -> r.stop(step.toStop)?.point ?: step.leg.shape.lastOrNull()
    is Step.Wait -> rideOf(step, chosen).let { r.stop(it.fromStop)?.point ?: it.shape.firstOrNull() }
    is Step.Ride -> rideOf(step, chosen).let { r.stop(it.toStop)?.point ?: it.shape.lastOrNull() }
    is Step.Taxi -> step.leg.taxiDropoff ?: step.leg.shape.lastOrNull()
    is Step.Cycle -> step.leg.shape.lastOrNull()
    is Step.Arrive -> step.focus.lastOrNull()
}

private fun departureOf(step: Step.Wait, r: Moovit.Resolved, chosen: Map<Int, Int>): Moovit.Departure {
    val ride = rideOf(step, chosen)
    return r.departures(ride, step.wait).firstOrNull { it.tripId == ride.tripId }
        ?: Moovit.Departure(ride.tripId, ride.dep)
}

private fun onStep(step: Step, r: Moovit.Resolved, chosen: Map<Int, Int>, now: Long, fix: Fix, track: TripTrack): Boolean = when (step) {
    is Step.Walk -> {
        val start = step.leg.shape.firstOrNull()
        !fix.rough && distanceToPath(fix.lat, fix.lon, step.leg.shape) < ON_WALK_M && (start == null || fix.distanceTo(start) > 100)
    }
    is Step.Wait -> !fix.rough && stepTarget(step, r, chosen)?.let { fix.distanceTo(it) < 40 } == true
    is Step.Ride -> {
        val ride = rideOf(step, chosen)
        val shape = ride.shape
        (shape.size >= 2 && distanceToPath(fix.lat, fix.lon, shape) < 50 &&
            alongPath(fix.lat, fix.lon, shape) > 150 && fix.speed > 5f) || track.moved(ride)
    }
    is Step.Arrive -> stepTarget(step, r, chosen)?.let { track.stayed(it, 40.0, TripTrack.THERE_S, now) } == true
    else -> false
}

private fun done(step: Step, r: Moovit.Resolved, chosen: Map<Int, Int>, now: Long, live: Fix?, track: TripTrack): Boolean {
    val target = stepTarget(step, r, chosen)
    return when (step) {
        is Step.Start -> now >= step.time || (live != null && target != null && live.distanceTo(target) > 60)
        is Step.Walk -> if (live != null && target != null) {
            val away = live.distanceTo(target)
            val slack = stationSlack(step.toRide, r, live)
            // Down in the station: as near as the phone can tell, or somewhere about it once the walk's time is up.
            away < max(40.0, slack) || (slack > 0 && away < 150 + slack && now >= track.legEnd(step.leg))
        } else now >= track.legEnd(step.leg)
        is Step.Wait -> {
            val ride = rideOf(step, chosen)
            // At the station, or somewhere on along the line, as far as a rough place can say.
            fun about(f: Fix, slack: Double) = target == null || f.distanceTo(target) < 150 + slack ||
                (slack > 0 && distanceToPath(f.lat, f.lon, ride.shape) < 50 + slack)
            if (live != null && target != null) {
                val onRoute = distanceToPath(live.lat, live.lon, ride.shape) < 60
                val slack = stationSlack(ride, r, live)
                (onRoute && live.distanceTo(target) > 40 && live.speed > 5f) || track.moved(ride) ||
                    (slack > 0 && about(live, slack) && track.left(now))
            } else (track.left(now) || track.planLeft(departureOf(step, r, chosen), now)) &&
                (target == null || track.last?.let { about(it, stationSlack(ride, r, it)) } == true)
        }
        is Step.Ride -> {
            val ride = rideOf(step, chosen)
            val end = ride.shape.lastOrNull()
            if (live != null && passingBy(ride, r, live)) false
            else if (live != null && stationSlack(ride, r, live) > 0)
                listOfNotNull(end, target).any { track.stayed(it, 60.0, TripTrack.THERE_S, now, rough = true) }
            else (live != null && end != null && live.distanceTo(end) < 60) ||
                if (live != null && target != null) live.distanceTo(target) < 45 else now >= track.rideEnd(ride) + 60
        }
        is Step.Taxi -> if (live != null && target != null) live.distanceTo(target) < 45 else now >= track.legEnd(step.leg)
        is Step.Cycle -> if (live != null && target != null) live.distanceTo(target) < 45 else now >= track.legEnd(step.leg)
        is Step.Arrive -> false
    }
}

/**
 * The trip's last leg is over and you're there. The trip ends on this, so it takes more than any other
 * step: at the door for a while; or, with no place good enough to tell, long after you were due.
 */
private fun arrived(step: Step, r: Moovit.Resolved, chosen: Map<Int, Int>, now: Long, live: Fix?, track: TripTrack): Boolean {
    val target = stepTarget(step, r, chosen)
    if (target != null && track.stayed(target, if (step is Step.Walk) 40.0 else 60.0, TripTrack.THERE_S, now)) return true
    if (live != null && target != null && (!live.rough || live.distanceTo(target) > 150 + live.err)) return false
    val due = when (step) {
        is Step.Walk -> track.legEnd(step.leg)
        is Step.Ride -> track.rideEnd(rideOf(step, chosen))
        is Step.Taxi -> track.legEnd(step.leg)
        is Step.Cycle -> track.legEnd(step.leg)
        else -> return done(step, r, chosen, now, live, track)
    }
    return now >= due + TripTrack.OVERDUE_S
}

private fun rideLeftBehind(step: Step.Ride, r: Moovit.Resolved, chosen: Map<Int, Int>, fix: Fix): Boolean {
    val ride = rideOf(step, chosen)
    val shape = ride.shape
    if (shape.size < 2 || passingBy(ride, r, fix)) return false
    return alongPath(fix.lat, fix.lon, shape) > pathLength(shape) - 60
}

/**
 * On [ride]'s road with a stop or a good way still to go: however near yours is, the bus only passes
 * it here and comes back to it, or it's the stop just before.
 */
private fun passingBy(ride: Moovit.Leg, r: Moovit.Resolved, fix: Fix): Boolean =
    followed(ride) && ride.stops.size >= 2 && distanceToPath(fix.lat, fix.lon, ride.shape) < 80 &&
        alongRide(ride, fix) < max(pathLength(ride.shape) - 150, stopsAlong(ride, r.stops).let { it[it.size - 2] })

internal fun pathLength(path: List<Pair<Double, Double>>): Double {
    var m = 0.0
    for (i in 0 until path.lastIndex) m += metres(path[i].first, path[i].second, path[i + 1].first, path[i + 1].second)
    return m
}

internal fun journeyProgress(
    steps: List<Step>,
    current: Int,
    r: Moovit.Resolved,
    chosen: Map<Int, Int>,
    now: Long,
    fix: Fix?,
    track: TripTrack,
): Int {
    if (steps.isEmpty()) return 0
    var i = current.coerceIn(0, steps.lastIndex)
    track.follow(steps, i, r, chosen, now, fix)
    val live = fix?.takeIf { it.isFresh(now) && !it.useless }
    if (i == steps.lastIndex) i = track.notThere(steps, chosen, live, now) ?: return i
    if (live != null) {
        for (k in steps.lastIndex downTo i + 1) {
            if (!onStep(steps[k], r, chosen, now, live, track)) continue
            if ((i until k).any { j ->
                    steps[j] is Step.Ride && !done(steps[j], r, chosen, now, live, track) &&
                        !(j == i && rideLeftBehind(steps[j] as Step.Ride, r, chosen, live))
                }
            ) continue
            i = k
            track.reached(steps, i, r, chosen, now)
            break
        }
    }
    while (i < steps.lastIndex &&
        if (steps[i + 1] is Step.Arrive) arrived(steps[i], r, chosen, now, live, track) else done(steps[i], r, chosen, now, live, track)
    ) {
        track.reached(steps, ++i, r, chosen, now)
        // Which departures are still to come here is looked at first (follow).
        if (steps[i] is Step.Wait) break
    }
    return i
}

internal const val ON_WALK_M = 45.0

internal const val AT_WALK_START_M = 80.0

internal const val OFF_WALK_M = 120.0

internal fun onWalkNow(lat: Double, lon: Double, path: List<Pair<Double, Double>>, held: Boolean): Boolean {
    if (path.isEmpty()) return true
    val d = distanceToPath(lat, lon, path)
    if (held) return d <= OFF_WALK_M
    if (d <= ON_WALK_M) return true
    val s = path.first()
    return metres(lat, lon, s.first, s.second) <= AT_WALK_START_M
}

/** Per planned trip: where you've got to on it, as the trip loop follows you (see [alongRide]). */
private object Way {
    class Last(val shape: Any, val along: Double, val far: Double, val at: Long)
    val last = java.util.concurrent.ConcurrentHashMap<Long, Last>()
}

private fun followed(ride: Moovit.Leg): Boolean = Way.last[ride.tripId]?.shape === ride.shape

/**
 * How far along [ride] you are, in metres. Many routes pass the same place twice (in and out of a
 * village, round a block, ending near where you got on), and the nearest point alone can be on the
 * wrong pass: "this is your stop" with 13 to go. So it's the pass you can have got to since you were
 * last placed, and with nothing to go by, the first one. [follow]: remember it (the trip loop only).
 */
internal fun alongRide(ride: Moovit.Leg, fix: Fix, follow: Boolean = false): Double {
    val was = Way.last[ride.tripId]?.takeIf { it.shape === ride.shape }
    val since = if (was == null) 0L else (fix.at - was.at).coerceAtLeast(0)
    val expected = if (was == null) 0.0 else was.along + fix.speed * since
    val back = if (was == null) 0.0 else was.far - 60
    var near = Double.MAX_VALUE; var nearAlong = 0.0      // the nearest point of all
    var best = Double.MAX_VALUE; var along = 0.0; var off = 0.0   // the likeliest from where you've got to on
    eachStretch(fix.lat, fix.lon, ride.shape) { a, o ->
        if (o < near) { near = o; nearAlong = a }
        val score = o + min(kotlin.math.abs(a - expected) * 0.2, 30.0)
        if (a >= back && score < best) { best = score; along = a; off = o }
    }
    val at = when {
        was == null -> along
        off <= near + 50 && along <= was.far + 60 + 40 * since -> along
        // Too far on for the time, or behind where you've been: one bad fix, unless it keeps on.
        off <= near + 50 || since <= 20 -> return was.along
        else -> nearAlong
    }
    if (follow) Way.last[ride.tripId] = Way.Last(ride.shape, at, if (was == null || at < back) at else max(was.far, at), fix.at)
    return at
}

/** The last answer of [stopsAlong] per trip: it's asked for with every fix and only changes as stops get looked up. */
private object StopsAt {
    class Last(val shape: Any, val known: List<Int>, val at: List<Double>)
    val last = java.util.concurrent.ConcurrentHashMap<Long, Last>()
}

/**
 * How far along the route each stop of [ride] is, in metres: together the closest fit in the order
 * the bus makes them (a road it takes twice has two places for a stop). One whose place isn't known
 * (not looked up yet) is put evenly between the ones around it, so the stops still count as you go.
 */
internal fun stopsAlong(ride: Moovit.Leg, names: Map<Int, Moovit.StopInfo>): List<Double> {
    val shape = ride.shape
    val known = ride.stops.indices.filter { names[ride.stops[it]]?.point != null }
    StopsAt.last[ride.tripId]?.takeIf { it.shape === shape && it.known == known && it.at.size == ride.stops.size }?.let { return it.at }
    val n = shape.size - 1
    val along = Array(known.size) { DoubleArray(n) }
    val before = Array(known.size) { IntArray(n) }     // the stretch of the stop before, for each stretch
    var total = DoubleArray(n)                         // metres off the route so far, ending on each stretch
    for (k in known.indices) {
        val p = names.getValue(ride.stops[known[k]]).point!!
        val sum = DoubleArray(n)
        var j = 0; var least = 0
        eachStretch(p.first, p.second, shape) { a, off ->
            if (total[j] < total[least]) least = j
            along[k][j] = a; before[k][j] = least; sum[j] = total[least] + off
            j++
        }
        total = sum
    }
    val at = arrayOfNulls<Double>(ride.stops.size)
    var j = total.indices.minBy { total[it] }
    for (k in known.indices.reversed()) { at[known[k]] = along[k][j]; j = before[k][j] }
    if (at.first() == null) at[0] = 0.0
    if (at.last() == null) at[at.lastIndex] = pathLength(shape)
    var from = 0
    for (i in 1..at.lastIndex) {
        val a = max(at[i] ?: continue, at[from]!!)
        at[i] = a
        for (m in from + 1 until i) at[m] = at[from]!! + (a - at[from]!!) * (m - from) / (i - from)
        from = i
    }
    return at.map { it!! }.also { StopsAt.last[ride.tripId] = StopsAt.Last(shape, known, it) }
}

internal fun stopsProgress(
    ride: Moovit.Leg,
    stops: Map<Int, Moovit.StopInfo>,
    arrival: Moovit.Arrival?,
    fix: Fix?,
    now: Long,
): Float {
    val shape = ride.shape
    if (shape.size >= 2) {
        val vehicle = arrival?.takeIf {
            it.hasLocation && it.stopIndex >= 0 && it.nextStopIndex > it.stopIndex &&
                distanceToPath(it.lat, it.lon, shape) < 80
        }
        val live = fix?.takeIf { it.isFresh(now) && it.aboard(shape) }
        val along = when {
            live != null -> alongRide(ride, live)
            vehicle != null -> alongPath(vehicle.lat, vehicle.lon, shape)
            else -> null
        }
        if (along != null) {
            var passed = 0
            var prev = 0.0
            var next = Double.NaN
            for (a in stopsAlong(ride, stops)) {
                if (a <= along) { passed++; prev = a } else { next = a; break }
            }
            val frac = if (!next.isNaN() && next > prev) ((along - prev) / (next - prev)).toFloat().coerceIn(0f, 1f) else 0f
            return (passed + frac).coerceAtMost(ride.stops.size.toFloat())
        }
    }
    if (arrival != null && arrival.hasLocation && arrival.nextStopIndex >= 0 && arrival.stopIndex >= 0 &&
        arrival.nextStopIndex > arrival.stopIndex
    ) {
        return (arrival.nextStopIndex - arrival.stopIndex).coerceIn(0, ride.stops.size).toFloat()
    }
    return -1f
}


/**
 * What's left of a walk leg: (metres, minutes). Follows the GPS fix along the walking path when
 * it's fresh and on (or near) the route; otherwise the planned figures.
 */
internal fun walkLeft(leg: Moovit.Leg, fix: Fix?, now: Long): Pair<Int, Int> {
    val path = leg.shape
    val len = pathLength(path)
    val total = if (leg.meters > 0) leg.meters.toDouble() else len
    val pace = if (leg.minutes > 0 && total > 0) total / leg.minutes else 80.0   // m per minute
    val f = fix?.takeIf { it.isFresh(now) }
    val left = if (f != null && path.size >= 2 && len > 1 && distanceToPath(f.lat, f.lon, path) < 150) {
        (len - alongPath(f.lat, f.lon, path)).coerceAtLeast(0.0) * (total / len)
    } else total
    return Math.round(left).toInt() to kotlin.math.ceil(left / pace).toInt()
}


/**
 * When you'll reach the stop you get off at, best source first:
 * 1. Moovit's live prediction for this exact bus at that stop (handles detours and traffic),
 * 2. the bus's own live position along the route, 3. your phone's GPS along the route.
 * Null when none of them is available.
 */
/**
 * The bus you're actually on. Usually the planned trip; but delays can put you on an earlier or
 * later bus of the same line, or on another line of the ride's options. Rules, so it doesn't flip
 * between buses bunched together:
 * 1. The planned bus wins if it's within 500 m of you.
 * 2. Otherwise the bus of the ride's lines closest to you, within 200 m, heading to your stop.
 * 3. Once picked, an unplanned bus is kept while it stays within 500 m of you.
 * "Within" compares the bus's report with where you were when it sent it (it reaches Kav ~40 s
 * late, sometimes 2 min; you're on it, so you were there). Allowing a flat 72 km/h for the delay
 * instead let a bus 1.5–2 km behind count as yours (line 27 on 25 Nov: 4 of 18 updates; the 623
 * when you rode the 650 on 19 Nov: 54 of 57), and the times flipped between the two buses.
 */
internal fun myBus(ride: Moovit.Leg, fix: Fix?, now: Long, r: Moovit.Resolved?): Moovit.Arrival? {
    val live = r?.live ?: return null
    val planned = live[Moovit.ArrivalKey(ride.toStop, ride.tripId)]
    fix?.takeIf { it.isFresh(now) }?.let { Trail.add(it) }
    val lines = ride.lineChoices.toSet() + ride.lineId
    // Real buses of the ride's lines heading to your stop (never Moovit's timetable placeholders).
    val candidates = live.values.filter { a ->
        a.stopId == ride.toStop && a.lineId in lines && a.realBus && a.vehicleStatus != 2
    }
    // Can't place you on the route this second: stay with the bus already found to be yours, so the
    // times don't flip back to the planned trip's whenever the GPS wobbles.
    val f = fix?.takeIf { it.isFresh(now) && it.aboard(ride.shape) }
        ?: return MyBus.picked[ride.tripId]?.let { kept -> candidates.firstOrNull { it.tripId == kept } } ?: planned
    fun dist(a: Moovit.Arrival): Double {
        // Where you were when the bus sent this position: on that bus, you were right there.
        Trail.at(a.sampleUtc)?.let { then -> return metres(a.lat, a.lon, then.lat, then.lon) }
        // No record that far back (just opened): allow for city speed since the sample.
        val slack = if (a.sampleUtc > 0) (now - a.sampleUtc).coerceIn(0L, 180L) * 12.0 else 0.0
        return (metres(a.lat, a.lon, f.lat, f.lon) - slack).coerceAtLeast(0.0)
    }
    if (planned != null && planned.realBus && dist(planned) < 500) { MyBus.picked.remove(ride.tripId); return planned }
    MyBus.picked[ride.tripId]?.let { kept ->
        candidates.firstOrNull { it.tripId == kept && dist(it) < 500 }?.let { return it }
    }
    // The planned trip not reporting (only on the timetable so far) doesn't make it your bus: a real
    // bus of the line right where you are does. (Planning from a bus gave the next one, an hour later.)
    val near = candidates.minByOrNull { dist(it) }?.takeIf { dist(it) < 200 }
    if (near != null) { MyBus.picked[ride.tripId] = near.tripId; return near }
    return planned?.takeIf { !it.realBus || dist(it) < 600 }
}

/** Where you've been over the last 4 minutes, to check a bus's late position report against. */
private object Trail {
    private val pts = ArrayDeque<Fix>()
    @Synchronized fun add(f: Fix) {
        if (pts.lastOrNull()?.at?.let { it >= f.at } == true) return
        pts.addLast(f)
        while (pts.isNotEmpty() && f.at - pts.first().at > 240) pts.removeFirst()
    }
    /** Your position at [t] (utc seconds), if a fix within 8 s of it is remembered. */
    @Synchronized fun at(t: Long): Fix? =
        if (t <= 0) null else pts.minByOrNull { kotlin.math.abs(it.at - t) }?.takeIf { kotlin.math.abs(it.at - t) <= 8 }
}

/** Remembers, per planned trip, which other bus of the line you turned out to be on. */
private object MyBus { val picked = HashMap<Long, Long>() }

internal fun rideEta(ride: Moovit.Leg, fix: Fix?, now: Long, r: Moovit.Resolved? = null): Long? {
    // On the bus per GPS but no bus of the line near you: the planned trip's prediction is about
    // a different bus, so it's skipped and your GPS position is used instead.
    val atStop = myBus(ride, fix, now, r)
    // A bus Moovit lost off its route: its time is from before it left (see Arrival.timeBehind), so
    // it isn't taken as it is.
    val stale = atStop?.staleTime == true
    if (!stale) atStop?.rtUtc?.takeIf { it > 0 && !atStop.rtDropped && it >= now - 60 }?.let { return it }
    val len = pathLength(ride.shape)
    if (len <= 0 || ride.arr <= ride.dep) return null
    fun from(lat: Double, lon: Double) =
        now + ((1.0 - (alongPath(lat, lon, ride.shape) / len).coerceIn(0.0, 1.0)) * (ride.arr - ride.dep)).toLong()
    atStop?.takeIf { it.realBus && it.vehicleStatus != 2 && distanceToPath(it.lat, it.lon, ride.shape) < 80 }
        ?.let { return from(it.lat, it.lon) }
    fix?.takeIf { it.isFresh(now) && it.aboard(ride.shape) }?.let { return from(it.lat, it.lon) }
    // Off the route right now, so there's no telling how far along it is: Moovit's old time, later by
    // as long as the bus has been off the route (it didn't get closer to your stop meanwhile).
    if (stale && atStop.rtUtc > 0) return maxOf(now, atStop.rtUtc + atStop.timeBehind)
    return null
}

/** The ride's time is Kav's guess because Moovit lost your bus off its route (shown with "~" and a note). */
internal fun rideTimeStale(ride: Moovit.Leg, fix: Fix?, now: Long, r: Moovit.Resolved?): Boolean =
    myBus(ride, fix, now, r)?.staleTime == true

/**
 * When you get off a ride. [timetable]: nothing better than the plan's timetable is known, so it must
 * be shown as planned; otherwise it follows your bus or you. [rough]: shown with "~".
 */
internal class GetOff(val at: Long, val timetable: Boolean, val rough: Boolean)

/** A time that's only the plan's, named so next to live ones ("planned 16:25"). */
internal fun plannedTime(at: Long): String =
    java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(at * 1000)).let { T("planned $it", "מתוכנן $it") }

/** Per planned trip: the get-off time when GPS last placed you on the ride, and whether by a bus Moovit follows. */
private object Seen {
    class Last(val eta: Long, val bus: Boolean)
    val last = java.util.concurrent.ConcurrentHashMap<Long, Last>()
}

/**
 * When you get off the ride you're on: the only answer, for its minutes, the time at its last stop,
 * the header, the floating window, the notification and the alerts. (On the 390 on 23 Dec 2026, on a
 * bus running before the planned one: "115 min" and "arrive 15:01" were worked out from where the
 * phone was, and the last stop still gave the planned bus's 16:25.)
 */
internal fun getOff(ride: Moovit.Leg, fix: Fix?, now: Long, r: Moovit.Resolved?): GetOff {
    val eta = rideEta(ride, fix, now, r)
    val placed = fix != null && fix.isFresh(now) && fix.aboard(ride.shape)
    if (placed && eta != null) Seen.last[ride.tripId] = Seen.Last(eta, myBus(ride, fix, now, r)?.realBus == true)
    // Lost sight of you (no signal on the way): the time from when you were last placed still holds.
    // Without it, a bus Moovit doesn't follow would jump to the planned one's time, hours off.
    val seen = Seen.last[ride.tripId]?.takeIf { !placed && it.eta > now }
    if (seen != null && (eta == null || !seen.bus)) return GetOff(seen.eta, timetable = false, rough = true)
    if (eta != null) return GetOff(eta, timetable = false, rough = rideTimeStale(ride, fix, now, r))
    return GetOff(ride.arr, timetable = true, rough = true)
}

/**
 * The rest of a trip in progress: when you get off each ride still ahead ([offs], by step, the one
 * you're on included), when you [arrive], and whether that's more than the plan's word ([live]).
 */
internal class TripTimes(val offs: Map<Int, GetOff>, val arrive: Long, val live: Boolean)

/**
 * Follows the trip from step [index] to the door, each ride starting when the one before (and the
 * walk) lets you: the bus you're on by where it or you are, then the buses you'll catch.
 *
 * The plan's times (trip.arr, the walk after a ride) belong to the plan's own bus, [Step.Ride.ride];
 * the bus you're taking may be another of the ride's options with its own times (boardingChoice:
 * the first in Moovit's list unless you picked one). Everything here is counted from the bus you're
 * taking, then the plan's time from the get-off stop on is added. (Measuring your bus against its
 * own timetable and adding that to trip.arr gives the plan's arrival back whenever that bus is on
 * time, however much later than the plan's own it runs: "arrive 10:10" at 10:08 with 10 minutes
 * of ride and 7 of walking left, on the 601, 21 Dec 2026.)
 */
internal fun tripTimes(steps: List<Step>, index: Int, journey: ActiveJourney, fix: Fix?, now: Long): TripTimes {
    val planned = journey.trip.arr
    val r = journey.resolved
    val offs = LinkedHashMap<Int, GetOff>()
    var ready = now
    // Whether [ready] is really when you'll be there: not before you've set off (the plan is still to
    // leave at its time), nor after a taxi or a bike (their time isn't counted in it).
    var sure = true
    for (i in index.coerceAtLeast(0)..steps.lastIndex) when (val step = steps[i]) {
        is Step.Walk -> ready += 60L * (if (i == index) walkLeft(step.leg, fix, now).second else step.leg.minutes)
        is Step.Ride -> {
            val (ride, wait) = boardingChoice(step.ride, step.wait, journey.chosen[step.legIndex] ?: 0)
            val off = if (i == index) getOff(ride, fix, now, r) else {
                // The bus you'll catch (the one the cards and the floating window show), taking as long
                // as the planned one. A bus doesn't leave before its own time, so that's not believed;
                // a different, earlier bus can be hours ahead of the planned one.
                val dep = catchDeparture(r, ride, wait, now, ready)
                // Gone by the time you're there and no later one known: the next leaves then at the earliest.
                val missed = dep.timeUtc < ready - 60
                val shift = (if (missed) ready else dep.timeUtc) - ride.dep
                val other = dep.tripId != ride.tripId
                GetOff(
                    ride.arr + if (other && sure) shift else shift.coerceAtLeast(-120),
                    timetable = !missed && !dep.live && !dep.estimated, rough = missed,
                )
            }
            offs[i] = off
            ready = maxOf(ready, off.at)
        }
        is Step.Start, is Step.Taxi, is Step.Cycle -> sure = false
        else -> {}
    }
    val last = offs.keys.maxOrNull()
    // You arrive when the last bus gets you off plus what the plan has after it (the walk), and never
    // sooner than that walk from now.
    if (last != null) return TripTimes(
        offs, maxOf(offs.getValue(last).at, now) + afterRide(planned, (steps[last] as Step.Ride).ride),
        live = offs.values.any { !it.timetable },
    )
    // No bus left. There already: not the plan's time if that's still to come.
    if (steps.getOrNull(index) is Step.Arrive) return TripTimes(offs, minOf(planned, now), live = false)
    // The last walk: what's left of it (the plan's time is the planned bus's, which may not be yours).
    if (index >= 0 && steps.drop(index).all { it is Step.Walk || it is Step.Arrive }) {
        val placed = fix?.isFresh(now) == true
        return TripTimes(offs, if (!placed && planned in now..ready) planned else ready, live = placed)
    }
    return TripTimes(offs, planned, live = false)
}

/** When you arrive, by [tripTimes]: (time, whether it's live). */
internal fun liveArrival(steps: List<Step>, index: Int, journey: ActiveJourney, fix: Fix?, now: Long): Pair<Long, Boolean> =
    tripTimes(steps, index, journey, fix, now).let { it.arrive to it.live }

/** What the plan has left once you get off its [leg]: the walk to the door, or the rest of the trip. */
private fun afterRide(planned: Long, leg: Moovit.Leg): Long =
    if (leg.arr > 0) (planned - leg.arr).coerceAtLeast(0) else 0


/*
 * One answer per fact, for every surface (step cards, header, floating window, notification, alerts):
 *  - a bus leaving: minutes rounded DOWN ("now" under a minute), as the departure boards show them;
 *  - getting off / arriving: minutes rounded UP, so it never says you're there before you are.
 */

/** Whole minutes until [t], rounded up (arrivals and get-off times). */
internal fun minsUp(t: Long, now: Long): Long = ((t - now + 59) / 60).coerceAtLeast(0)

/**
 * When you can be at the boarding stop of the next wait after step [index]: the rest of the ride
 * you're on (see getOff), plus the walking still to do.
 */
internal fun readyAt(steps: List<Step>, index: Int, fix: Fix?, now: Long, journey: ActiveJourney? = null): Long {
    // On a ride, the next wait is the one after it; on a wait step, it's this one (you're there).
    val from = if (steps.getOrNull(index) is Step.Ride) index + 1 else index
    val next = (from until steps.size).firstOrNull { steps[it] is Step.Wait } ?: return now
    var t = now
    for (i in index until next) when (val st = steps[i]) {
        is Step.Ride -> {
            val ride = boardingChoice(st.ride, st.wait, journey?.chosen?.get(st.legIndex) ?: 0).first
            // Still riding: you can't be at the next stop before this bus gets you off.
            t = maxOf(t, if (i == index) getOff(ride, fix, now, journey?.resolved).at else ride.arr)
        }
        is Step.Walk -> t += 60L * (if (i == index) walkLeft(st.leg, fix, now).second else st.leg.minutes)
        else -> {}
    }
    return t
}

/**
 * The departure you'll actually catch for [ride]: the first on the stop's live board that leaves once
 * you can be there ([readyAt]), which may be an earlier or a later bus than the planned one.
 * (With bus_status switched off in a beta: the planned trip, as before.)
 */
internal fun catchDeparture(r: Moovit.Resolved, ride: Moovit.Leg, wait: Moovit.Leg?, now: Long, readyAt: Long = now): Moovit.Departure {
    val first = waitDeparture(r, ride, wait, now)
    if (!uk.noammm.kav.Beta.shipped(FLAG_BUS_STATUS) || readyAt <= now + 30) return first
    val deps = r.departures(ride, wait)
    return deps.filter { it.timeUtc >= readyAt - 30 && it.status != 3 }.minByOrNull { it.timeUtc }
        // None known that late: the planned one, never one that leaves before you can be there.
        ?: deps.firstOrNull { it.tripId == ride.tripId } ?: Moovit.Departure(ride.tripId, ride.dep)
}

/**
 * Stops left on [ride]: counted from where you are on the route (your bus's record, see myBus);
 * if you can't be placed on it, from the estimated time left; before it leaves, the whole ride.
 */
internal fun stopsLeft(ride: Moovit.Leg, names: Map<Int, Moovit.StopInfo>, r: Moovit.Resolved, fix: Fix?, now: Long): Int? {
    val n = ride.stops.size
    if (n < 2) return null
    val aboard = fix?.let { it.isFresh(now) && it.aboard(ride.shape) } == true
    val progress = if (aboard) stopsProgress(ride, names, myBus(ride, fix, now, r) ?: r.arrival(ride), fix, now) else -1f
    if (progress >= 1f) return (n - progress.toInt()).coerceIn(0, n - 1)
    val off = getOff(ride, fix, now, r)
    if (!off.timetable && ride.arr > ride.dep)
        return kotlin.math.ceil((off.at - now).toDouble() / (ride.arr - ride.dep) * (n - 1)).toInt().coerceIn(0, n - 1)
    return n - 1
}

/**
 * Minutes left on [ride] for the ride card and the floating window alike, by [getOff]: (minutes, or -1
 * when the timetable says you're already there) and whether it's only the timetable's word or Kav's
 * guess (shown with "~").
 */
internal fun rideMinsLeft(ride: Moovit.Leg, fix: Fix?, now: Long, r: Moovit.Resolved?): Pair<Int, Boolean> {
    val off = getOff(ride, fix, now, r)
    return (if (off.timetable && now >= off.at) -1 else minsUp(off.at, now).toInt()) to off.rough
}


/**
 * How much of a trip is on foot, in minutes: all of it, the part before the first vehicle
 * ([toStop]) and the part after the last ([fromStop]). Counted like the route details count each
 * walk (whole minutes per leg, in-station passages included), so the figures agree everywhere.
 */
internal class WalkTotal(val total: Int, val toStop: Int, val fromStop: Int, val seconds: Long, val rides: Boolean)

internal fun walkTotal(legs: List<Moovit.Leg>): WalkTotal {
    fun vehicle(l: Moovit.Leg) =
        l.kind == Moovit.LegKind.RIDE || l.kind == Moovit.LegKind.TAXI || l.kind == Moovit.LegKind.BIKE
    fun mins(part: List<Moovit.Leg>) = part.filter { it.kind == Moovit.LegKind.WALK }.sumOf { it.minutes }
    val first = legs.indexOfFirst(::vehicle)
    val last = legs.indexOfLast(::vehicle)
    return WalkTotal(
        total = mins(legs),
        toStop = if (first < 0) 0 else mins(legs.subList(0, first)),
        fromStop = if (last < 0) 0 else mins(legs.subList(last + 1, legs.size)),
        seconds = legs.filter { it.kind == Moovit.LegKind.WALK }.sumOf { (it.arr - it.dep).coerceAtLeast(0) },
        rides = first >= 0,
    )
}

/**
 * The walking still ahead on a trip in progress, in minutes: what's left of the walk you're on
 * (by GPS, as its card shows) plus every walk after it.
 */
internal fun walkAhead(steps: List<Step>, index: Int, fix: Fix?, now: Long): Int =
    steps.withIndex().sumOf { (i, s) ->
        if (s !is Step.Walk || i < index) 0
        else if (i == index) walkLeft(s.leg, fix, now).second
        else s.leg.minutes
    }
