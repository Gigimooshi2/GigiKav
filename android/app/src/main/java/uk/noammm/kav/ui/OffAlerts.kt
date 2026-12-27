package uk.noammm.kav.ui

import uk.noammm.kav.data.Moovit

/** What there is to say about the stop you get off at: it's the next one; you're pulling in to it; or, with no GPS to count by, only that it's close. */
internal enum class OffAlert { NEXT, HERE, SOON }

/**
 * The get-off alerts of one trip, each given once per ride. By where you are, never by the clock:
 * "next stop" once the stop before yours is behind you, "this stop" on the way in to yours.
 *
 * (On the 61 on 28 Dec 2026 "get off at the next stop" came with a stop still to go. The alert had
 * its own rule: one stop left, or a minute left. The trip only knew where you board and get off, not
 * the stops between, so its count stood still and the minute decided; on a quiet night two stops fit in one.)
 */
internal class OffAlerts {
    private val next = HashSet<Int>()
    private val here = HashSet<Int>()
    /** When GPS last placed you on this ride: (its leg, utc s). */
    private var placed = -1 to 0L
    /** The last fix that put the stop before yours behind you. */
    private var past: Fix? = null

    /**
     * The alert to give now on [ride], the trip's leg [leg], if any. With stops close together "this
     * stop" can be due before "next stop" was; not [wantHere] (switched off), it doesn't take its place.
     */
    fun due(leg: Int, ride: Moovit.Leg, r: Moovit.Resolved, fix: Fix?, now: Long, wantHere: Boolean = true): OffAlert? {
        val f = fix?.takeIf { now - it.at <= FIX_S && distanceToPath(it.lat, it.lon, ride.shape) < ON_ROUTE_M }
        // Followed to the end, alert given or not: the trip's own step goes by it too.
        val along = f?.let { alongRide(ride, it, follow = true) }
        if (leg in here) return null
        if (f == null || along == null || ride.stops.size < 2) return if (soon(leg, ride, r, fix, now)) OffAlert.SOON else null
        placed = leg to now
        val before = past
        past = null
        if (along < ABOARD_M) return null   // only just got on
        // The ride card's own count, so the two never disagree.
        if ((stopsLeft(ride, r.stops, r, fix, now) ?: return null) > 1) return null
        val stops = stopsAlong(ride, r.stops)
        val gap = stops.last() - stops[stops.size - 2]
        // The bus has moved on since the fix.
        val left = stops.last() - along - f.speed * (now - f.at)
        // Time to get up and to the door; stops close together: not before you're well clear of the last one.
        if (wantHere && left <= minOf((f.speed * DOOR_S).coerceIn(DOOR_MIN_M, DOOR_MAX_M), gap * 0.6)) {
            next += leg; here += leg
            return OffAlert.HERE
        }
        // Standing at the stop before still counts as there; one fix alone can be off by as much.
        past = f.takeIf { gap - left >= minOf(CLEAR_M, gap * 0.25) }
        if (past == null || before == null || before == f) return null
        // Between towns the next stop can be half an hour off.
        if (leg in next || getOff(ride, fix, now, r).at - now > NEXT_S) return null
        next += leg
        return OffAlert.NEXT
    }

    /** The trip has moved on from ride [leg]: you're there. With the last two stops side by side that's all the time there was. */
    fun ended(leg: Int, now: Long, wantHere: Boolean = true): OffAlert? =
        OffAlert.HERE.takeIf { wantHere && placed.first == leg && now - placed.second <= FIX_S && here.add(leg) }

    /**
     * No telling where you are (a tunnel, GPS off): the time is all there is, and it can't say which
     * stop is next. Not over a moment's lost signal, though.
     */
    private fun soon(leg: Int, ride: Moovit.Leg, r: Moovit.Resolved, fix: Fix?, now: Long): Boolean {
        if (leg in next || (placed.first == leg && now - placed.second < LOST_S)) return false
        if (getOff(ride, fix, now, r).at - now !in 0..60) return false
        next += leg
        return true
    }

    private companion object {
        const val FIX_S = 30L
        const val LOST_S = 45L
        const val NEXT_S = 180L
        const val ON_ROUTE_M = 80.0
        const val ABOARD_M = 60.0
        const val CLEAR_M = 40.0
        const val DOOR_S = 15.0
        const val DOOR_MIN_M = 80.0
        const val DOOR_MAX_M = 500.0
    }
}
