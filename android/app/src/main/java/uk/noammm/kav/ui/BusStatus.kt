package uk.noammm.kav.ui

import androidx.compose.ui.graphics.Color
import uk.noammm.kav.data.Moovit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The states below, shipped; the beta can still switch them off remotely. */
const val FLAG_BUS_STATUS = "bus_status"

enum class BusState { LIVE, LIVE_AT_START, LOST, SCHEDULED, NOT_SEEN, CANCELLED }

/** [label] for the step card; [short] for the floating window and notification, where space is tight. */
class BusStatus(val state: BusState, val label: String, val short: String, val tint: Color)

private val hm get() = SimpleDateFormat("HH:mm", Locale.US)

/**
 * What we actually know about the bus you're waiting for. Moovit marks a trip that hasn't started
 * with a made-up bus parked at its first stop; that is the timetable, not a bus, so it is told apart
 * here from a real bus reporting its own GPS:
 *
 *  - LIVE           a real bus, on its way.
 *  - LIVE_AT_START  a real bus still at its first stop (green: the bus exists and is about to go).
 *  - SCHEDULED      only the timetable so far, and the trip isn't cancelled.
 *  - NOT_SEEN       the trip should already have left its first stop and no real bus has shown up.
 *  - CANCELLED      Moovit says this trip won't run here.
 *  - LOST           a real bus that stopped reporting before your stop: its last sighting, greyed.
 */
fun busStatus(a: Moovit.Arrival?, now: Long): BusStatus? {
    if (a == null) return null
    val start = a.tripStartUtc
    fun due() = if (start > 0) hm.format(Date(start * 1000)) else null
    if (a.status == 3) return BusStatus(BusState.CANCELLED, T("Cancelled", "בוטל"), T("Cancelled", "בוטל"), K.critical)
    // Was live, then dropped off Moovit's board before your stop: most likely still coming.
    if (a.lostAt > 0) {
        val seen = hm.format(Date((if (a.sampleUtc > 0) a.sampleUtc else a.lostAt) * 1000))
        val away = a.stopsAway
        val tail = if (away > 0) T(" · $away stops away", " · במרחק $away תחנות") else ""
        return BusStatus(BusState.LOST, T("Last seen $seen", "נראה לאחרונה ב-$seen") + tail, T("Last seen $seen", "נראה ב-$seen"), K.dim)
    }
    if (a.realBus) {
        val atStart = a.vehicleStatus == 3 || (a.nextStopIndex in 0..1 && a.toNextPct in 0..5)
        if (atStart) {
            val late = if (start > 0) ((now - start) / 60).toInt() else 0
            val tail = if (late >= 1) T(" · due out $late min ago", " · היה אמור לצאת לפני $late דק׳") else ""
            return BusStatus(BusState.LIVE_AT_START, T("Live · at first stop", "בזמן אמת · בתחנה הראשונה") + tail,
                T("Live at first stop", "בזמן אמת בתחנה הראשונה"), K.live)
        }
        val away = a.stopsAway
        val tail = if (away > 0) T(" · $away stops away", " · במרחק $away תחנות") else ""
        return BusStatus(BusState.LIVE, T("Live", "בזמן אמת") + tail, T("Live", "בזמן אמת"), K.live)
    }
    // No real bus yet: just the timetable (a parked placeholder, or no position at all).
    if (start > 0 && now > start + 60) {
        return BusStatus(BusState.NOT_SEEN, T("Not seen yet · should have left ${due()}", "עוד לא נראה · היה אמור לצאת ב-${due()}"),
            T("Not seen yet", "עוד לא נראה"), K.problem)
    }
    return BusStatus(
        BusState.SCHEDULED,
        T("Scheduled · not cancelled", "מתוכנן · לא בוטל") + (due()?.let { T(" · leaves first stop $it", " · יוצא מהתחנה הראשונה ב-$it") } ?: ""),
        T("Scheduled", "מתוכנן"), K.dim,
    )
}

/**
 * The departure to show while you wait for [ride]: the next bus you'd actually catch, the first
 * still to come on the stop's live board (the times on the card), which may be an earlier bus than
 * the one planned. (With `bus_status` switched off in a beta: the planned trip.)
 */
fun waitDeparture(r: Moovit.Resolved, ride: Moovit.Leg, wait: Moovit.Leg?, now: Long): Moovit.Departure {
    val deps = r.departures(ride, wait)
    if (uk.noammm.kav.Beta.shipped(FLAG_BUS_STATUS)) {
        deps.filter { it.timeUtc >= now - 60 }.minByOrNull { it.timeUtc }?.let { return it }
    }
    return deps.firstOrNull { it.tripId == ride.tripId } ?: Moovit.Departure(ride.tripId, ride.dep)
}

/** Moovit's live record for the bus behind [dep] (for its status), else the planned trip's. */
fun waitArrival(r: Moovit.Resolved, ride: Moovit.Leg, dep: Moovit.Departure): Moovit.Arrival? =
    r.live[Moovit.ArrivalKey(ride.fromStop, dep.tripId)] ?: r.arrival(ride)

/** Kav Beta log: Moovit's live record for every bus of the trip, and the state Kav made of it. */
internal fun logLive(journey: uk.noammm.kav.ActiveJourney, now: Long) {
    if (!uk.noammm.kav.Beta.on) return
    val r = journey.resolved
    BusEstimate.logAccuracy(r)
    val rides = journey.trip.legs.filter { it.kind == Moovit.LegKind.RIDE }.flatMap { it.options }
    fun put(leg: Moovit.Leg, a: Moovit.Arrival, at: String) {
        val st = busStatus(a, now)
        uk.noammm.kav.Beta.log(
            "live", "line" to (leg.shortName.ifBlank { r.line(leg.lineId)?.number.orEmpty() }), "trip" to a.tripId,
            "planned" to (a.tripId == leg.tripId), "at" to at, "stop" to a.stopId,
            "veh" to a.vehicleId, "src" to a.locSource, "vs" to a.vehicleStatus, "lat" to a.lat, "lon" to a.lon,
            "sampleAge" to if (a.sampleUtc > 0) now - a.sampleUtc else null,
            "stopIdx" to a.stopIndex, "next" to a.nextStopIndex, "pct" to a.toNextPct,
            "sched" to a.staticUtc, "rt" to a.rtUtc, "behind" to a.timeBehind, "start" to a.tripStartUtc, "cert" to a.certainty, "status" to a.status,
            "state" to st?.state?.name, "shown" to (uk.noammm.kav.Beta.shipped(FLAG_BUS_STATUS) && st != null),
            "raw" to Moovit.rawArrivals[a.key],
        )
    }
    for (leg in rides) {
        // Every bus of the line heading your way at the boarding stop (the times on the card), and
        // the planned one where you get off.
        val board = r.liveFor(leg).ifEmpty { listOfNotNull(r.arrival(leg)) }
        for (a in board) put(leg, a, "board")
        r.live[Moovit.ArrivalKey(leg.toStop, leg.tripId)]?.let { put(leg, it, "alight") }
    }
}
