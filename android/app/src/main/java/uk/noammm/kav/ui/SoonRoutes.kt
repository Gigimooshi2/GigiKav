package uk.noammm.kav.ui

import uk.noammm.kav.data.Moovit

/** Kav Beta: "Depart now" also lists the routes that so far only turned up after tapping "Later". */
const val FLAG_SOON_ROUTES = "soon_routes"

/**
 * Moovit's planner answers "now" with the routes to set off for in the next few minutes, so a route
 * on another line that sets off in a quarter of an hour is only in the answer to "Later" (22 Dec 2026:
 * the 64 in 17 minutes and the R3 / R2 in 19, neither in Now). Kav asks both questions at once and adds
 * to Now what's worth knowing now, not the whole of Later:
 *  - you'd set off within [SET_OFF_S];
 *  - it isn't a route Now already has at a later hour (its card lists the next departures itself);
 *  - it gets there no more than [BEHIND_S] after the quickest of Now;
 *  - at most [KEEP] of them, the first to arrive first.
 */
internal object SoonRoutes {
    private const val SET_OFF_S = 25 * 60L
    private const val BEHIND_S = 45 * 60L
    private const val KEEP = 3
    /** How many get their live times looked up before the choice is made. */
    private const val LOOK_UP = 8

    /** What was added: [first] get there before anything in Now and open the list, [later] follow its suggestions. */
    class Found(val first: List<Moovit.Itinerary> = emptyList(), val later: List<Moovit.Itinerary> = emptyList()) {
        val all get() = first + later
    }

    private fun sameRoute(a: Moovit.Itinerary, b: Moovit.Itinerary) = a.rides.size == b.rides.size &&
        a.rides.zip(b.rides).all { (x, y) -> x.lineChoices.any { it in y.lineChoices } }

    /** Now's own ways by bus or train that you'd set off for soon. One that sets off hours from now offers nothing yet. */
    private fun offered(now: List<Moovit.Itinerary>, at: Long) = now.filter { it.rides.isNotEmpty() && it.dep <= at + SET_OFF_S }

    /** The routes of [pool] that could be added to [now], before their live times are known. */
    fun candidates(now: List<Moovit.Itinerary>, pool: List<Moovit.Itinerary>, at: Long): List<Moovit.Itinerary> {
        val have = offered(now, at)
        return pool.filter { t ->
            t.rides.isNotEmpty() && t.legs.none { it.kind == Moovit.LegKind.TAXI || it.kind == Moovit.LegKind.OTHER } &&
                have.none { sameRoute(it, t) } && (t.dep <= at + SET_OFF_S || t.rides.size == 1)
        }.sortedBy { it.dep }.take(LOOK_UP)
    }

    /** The ones to add, from [candidates] with their live times in [r]. */
    fun pick(now: List<Moovit.Itinerary>, candidates: List<Moovit.Itinerary>, r: Moovit.Resolved, at: Long): Found {
        val quickest = offered(now, at).minOfOrNull { it.arr }
        val out = ArrayList<Moovit.Itinerary>()
        candidates
            // A trip that's in Now already is only news on an earlier bus than the one it's planned for.
            .mapNotNull { t -> if (t.dep <= at + SET_OFF_S) t.takeIf { now.none { n -> n === t } } else onLiveBus(t, r, at) }
            .filter { t -> t.dep <= at + SET_OFF_S && (quickest == null || t.arr <= quickest + BEHIND_S) }
            .sortedBy { it.arr }
            .forEach { t -> if (out.size < KEEP && out.none { sameRoute(it, t) }) out.add(t) }
        val (first, later) = out.partition { quickest == null || it.arr < quickest }
        return Found(first, later)
    }

    /**
     * [t], planned for much later, on a live bus of its line you can still catch; null if there's none.
     * The planner goes by the timetable: once the night's last 63 was due, its next one is at 05:20,
     * though that last one was running late and a minute away. Only for a trip of one ride: with a
     * change, an earlier first bus doesn't say what you'd catch after it.
     */
    fun onLiveBus(t: Moovit.Itinerary, r: Moovit.Resolved, at: Long): Moovit.Itinerary? {
        val i = t.legs.indexOfFirst { it.kind == Moovit.LegKind.RIDE }
        if (t.rides.size != 1 || t.legs.any { it.kind == Moovit.LegKind.BIKE }) return null
        val ride = t.legs[i]
        val wait = t.legs.getOrNull(i - 1)?.takeIf { it.kind == Moovit.LegKind.WAIT }
        val walk = t.legs.take(i).filter { it.kind == Moovit.LegKind.WALK }.sumOf { (it.arr - it.dep).coerceAtLeast(0) }
        val catch = Moovit.boardingOptions(ride, wait).flatMap { (option, boarding) ->
            // The same half a minute's grace as Live Directions gives (catchDeparture).
            r.liveFor(option).map { it.departure(boarding?.alertCategory ?: 0) }
                .filter { it.live && !it.lost && it.timeUtc >= at + walk - 30 && it.timeUtc < option.dep }
                .map { Triple(option, boarding, it) }
        }.minByOrNull { it.third.timeUtc } ?: return null
        val (option, boarding, bus) = catch
        val board = bus.timeUtc
        val off = board + (option.arr - option.dep)
        // The walk to the stop as long before the bus as planned, but not before now.
        val lead = maxOf(board - ride.dep, at - t.dep)
        val legs = t.legs.mapIndexed { n, leg ->
            when {
                n == i -> option.copy(tripId = bus.tripId, dep = board, arr = off, nextDeps = emptyList(), alternatives = emptyList())
                n > i -> leg.copy(dep = leg.dep + off - ride.arr, arr = leg.arr + off - ride.arr)
                n == i - 1 && wait != null -> (boarding ?: wait).copy(
                    dep = minOf(wait.dep + lead, board), arr = board, alternatives = emptyList(),
                )
                else -> leg.copy(dep = leg.dep + lead, arr = leg.arr + lead)
            }
        }
        return Moovit.Itinerary(
            guid = t.guid + "-live", group = t.group, legs = legs, dep = t.dep + lead, arr = t.arr + off - ride.arr,
            fare = t.fare, currency = t.currency, co2g = t.co2g, accessible = t.accessible, tags = t.tags,
            section = t.section, sectionId = t.sectionId,
        )
    }

    /** Now's list with [found] in it: the quickest on top, the rest right after Moovit's own suggestions. */
    fun placed(now: List<Moovit.Itinerary>, found: Found): List<Moovit.Itinerary> {
        val start = now.indexOfFirst { it.rides.isNotEmpty() }
        if (start < 0) return found.all + now
        val end = now.indexOfLast { it.sectionId == now[start].sectionId } + 1
        return now.subList(0, start) + found.first + now.subList(start, end) + found.later + now.subList(end, now.size)
    }
}
