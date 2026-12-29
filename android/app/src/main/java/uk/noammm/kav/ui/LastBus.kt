package uk.noammm.kav.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uk.noammm.kav.Beta
import uk.noammm.kav.data.BusArchive
import uk.noammm.kav.data.Moovit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal const val FLAG_LAST_BUS = "last_bus"

/** What a trip's reports say about it and your stop: it got there, it's still on its way, it went by another road, or they can't tell. */
internal enum class Went { HERE, COMING, ELSEWHERE, UNKNOWN }

/** [at]: when it got to the stop (or would have, on the road it took). [rough]: worked out from reports far apart. */
internal class Pass(val went: Went, val at: Long = 0, val rough: Boolean = false)

/**
 * Whether the bus that sent [reports] (one trip) came to the stop, and when. A bus says where it is about
 * once a minute, seldom right at a stop, so it's the moment it drew level with the stop between two
 * reports. Only from reports on its own route ([shape], the stop [stopAt] metres along): one seen well
 * off it in between took another road, and didn't come here. (On line 8 on 29 Dec 2026 a bus was 550 m
 * off for ten minutes and missed four stops; a single report 85 m off is only GPS.) At the line's first
 * stop, where buses stand waiting, it's when it left.
 */
internal fun passOf(reports: List<BusArchive.Report>, shape: List<Pair<Double, Double>>, stopAt: Double, now: Long): Pass {
    val all = reports.sortedBy { it.at }.distinctBy { it.at }
    if (all.isEmpty() || shape.size < 2) return Pass(Went.UNKNOWN)
    val track = placed(all, shape)
    val on = track.on
    val first = stopAt < FIRST_STOP_M
    val line = if (first) stopAt + 40 else stopAt - 20
    val k = on.indexOfFirst { it.along >= line }
    if (k < 0) {
        // Not there yet, or it stopped reporting on the way, or it left the route just before the stop and never came back
        // (further back it's a trip cut short: nothing to do with your stop).
        if (now - all.last().at < COMING_S) return Pass(Went.COMING)
        val away = track.away.filter { on.isNotEmpty() && it > on.last().at }
        return if (away.size >= 2 && on.last().along > stopAt - SHORT_M) Pass(Went.ELSEWHERE, away.first(), rough = true) else Pass(Went.UNKNOWN)
    }
    val after = on[k]
    // First heard of at the stop itself; further on, it's gone by at a time nobody wrote down.
    val before = on.getOrNull(k - 1)
        ?: return if (!first && track.sure && after.along - stopAt <= AT_STOP_M) Pass(Went.HERE, after.at) else Pass(Went.UNKNOWN)
    val gap = after.at - before.at
    val level = before.at + (gap * (line - before.along) / (after.along - before.along)).toLong()
    val near = minOf(kotlin.math.abs(before.along - stopAt), kotlin.math.abs(after.along - stopAt))
    if (near > 50) {
        if (track.away.any { it > before.at && it < after.at }) return Pass(Went.ELSEWHERE, level, rough = true)
        if (track.unsure.count { it > before.at && it < after.at } >= 2) return Pass(Went.UNKNOWN)      // the next street, perhaps
    }
    if (gap > LOST_S || tooFar(after.along - before.along, gap)) return Pass(Went.UNKNOWN)
    return Pass(Went.HERE, level, rough = gap > SURE_S && near > 150)
}

/** A report placed on the route: [along] it, [off] it by so many metres. */
internal class Spot(val at: Long, val along: Double, val off: Double, val report: Int)

/** [on]: the reports on the route, in order; [away], [unsure]: when it was on another road, or perhaps. [sure]: the first can only be there. */
internal class Track(val on: List<Spot>, val away: List<Long>, val unsure: List<Long>, val sure: Boolean)

/**
 * Where on its route the bus was at each report. Many routes take a road both ways, into a neighbourhood
 * and out again, so the nearest point isn't enough: on 29 Dec 2026 a 374 on its way in was placed on
 * the way out, past stops it hadn't been to yet. So each report may be at every place the route comes by,
 * and the best run of places is the one a bus can drive: never back, hardly ever faster than a bus,
 * and as far along the route as it really moved.
 */
internal fun placed(all: List<BusArchive.Report>, shape: List<Pair<Double, Double>>): Track {
    val away = ArrayList<Long>(); val unsure = ArrayList<Long>(); val spots = ArrayList<Spot>(); val by = ArrayList<IntRange>()
    for ((n, r) in all.withIndex()) {
        // The nearest point of every time the route comes by.
        val from = spots.size
        var least = Double.MAX_VALUE; var last: Spot? = null
        eachStretch(r.lat, r.lon, shape) { a, off ->
            least = minOf(least, off)
            val l = last
            if (off >= ROUTE_M) { if (l != null) spots.add(l); last = null }
            else if (l == null || off < l.off) last = Spot(r.at, a, off, n)
            else if (a - l.along > 150) { spots.add(l); last = Spot(r.at, a, off, n) }
        }
        last?.let { spots.add(it) }
        if (spots.size > from) by.add(from until spots.size) else if (least >= AWAY_M) away.add(r.at) else unsure.add(r.at)
    }
    if (by.isEmpty()) return Track(emptyList(), away, unsure, false)
    val cost = DoubleArray(spots.size); val back = IntArray(spots.size) { -1 }
    for ((g, group) in by.withIndex()) for (j in group) {
        val s = spots[j]; val r = all[s.report]
        // A trip that began at r.start can't be further than a bus drives since.
        val far = if (r.start > 0) s.along - (r.at - r.start + 120) * FASTEST - 300 else 0.0
        cost[j] = g * SKIP_COST + s.off + (if (far > 0) far else 0.0)
        for (h in maxOf(0, g - 6) until g) for (i in by[h]) {
            val p = spots[i]; val q = all[p.report]
            val drove = s.along - p.along
            if (drove < -60) continue
            val moved = metres(q.lat, q.lon, r.lat, r.lon)
            val c = cost[i] + (g - h - 1) * SKIP_COST + s.off + (drove - moved).coerceAtLeast(0.0) * WINDING + (if (tooFar(drove, s.at - p.at)) JUMP_COST else 0.0)
            if (c < cost[j]) { cost[j] = c; back[j] = i }
        }
    }
    var j = spots.indices.minBy { cost[it] + (by.lastIndex - by.indexOfFirst { g -> it in g }) * SKIP_COST }
    val on = ArrayList<Spot>()
    while (j >= 0) { on.add(spots[j]); j = back[j] }
    on.reverse()
    // Standing still, GPS wanders back and forth.
    var most = 0.0
    val order = on.map { most = maxOf(most, it.along); Spot(it.at, most, it.off, it.report) }
    return Track(order, away, unsure, by.first().count() == 1)
}

/** Further along than a bus drives in [secs]: it's elsewhere, or the drawing isn't quite the way it went. */
private fun tooFar(drove: Double, secs: Long) = drove > secs * FASTEST + 300

/** m/s. */
private const val FASTEST = 32.0
private const val JUMP_COST = 400.0
/** Metres off the route that leaving a report out, or a metre of route the bus didn't visibly move, is as bad as. */
private const val SKIP_COST = 120.0
private const val WINDING = 0.06

/**
 * The same with no drawing of the whole route: only a bus whose own reports lead right by the [stop] was
 * there, and then on the way your ride goes ([onward]), not back along the same road.
 */
internal fun passBy(reports: List<BusArchive.Report>, stop: Pair<Double, Double>, onward: List<Pair<Double, Double>>, now: Long): Pass {
    val all = reports.sortedBy { it.at }.distinctBy { it.at }
    if (all.isEmpty()) return Pass(Went.UNKNOWN)
    val track = all.map { it.lat to it.lon }.let { if (it.size == 1) it + it else it }
    var best = Double.MAX_VALUE; var at = 0L; var gap = 0L; var next = 0; var i = 0; var walked = 0.0
    eachStretch(stop.first, stop.second, track) { a, off ->
        val from = all[i]; val to = all.getOrElse(i + 1) { from }
        val len = metres(from.lat, from.lon, to.lat, to.lon)
        if (off < best) { best = off; next = i + 1; gap = to.at - from.at; at = from.at + if (len == 0.0) 0 else (gap * (a - walked) / len).toLong() }
        walked += len; i++
    }
    val went = all.drop(next).any { distanceToPath(it.lat, it.lon, onward) < ROUTE_M && alongPath(it.lat, it.lon, onward) > 60 }
    return when {
        best <= 60 && gap <= LOST_S && went -> Pass(Went.HERE, at, rough = gap > SURE_S)
        now - all.last().at < COMING_S -> Pass(Went.COMING)
        else -> Pass(Went.UNKNOWN)
    }
}

/** Reports this close to the drawn route are on it; this far, on another road. Between the two it can't be told. */
private const val ROUTE_M = 80.0
private const val AWAY_M = 150.0
private const val SHORT_M = 1500.0
private const val AT_STOP_M = 100.0
private const val FIRST_STOP_M = 60.0
/** Reports up to this far apart give the minute; further, "about"; further still, nothing. */
private const val SURE_S = 150L
private const val LOST_S = 600L
private const val COMING_S = 600L

/** Where on the whole route the stop is: the place on it that goes on the way your ride does (a road taken twice has two). */
internal fun stopOn(shape: List<Pair<Double, Double>>, stop: Pair<Double, Double>, onward: List<Pair<Double, Double>>): Double {
    val ahead = if (onward.size >= 2) pointAlong(onward, 250.0) else null
    var best = Double.MAX_VALUE; var at = 0.0
    eachStretch(stop.first, stop.second, shape) { a, off ->
        val p = if (ahead != null && off < 200) pointAlong(shape, a + 250) else null
        val score = off + if (p != null && ahead != null) metres(p.first, p.second, ahead.first, ahead.second) else 250.0
        if (score < best) { best = score; at = a }
    }
    return at
}

/**
 * Of the official routes with the line's number at the stop ([plan]), the ones of the line you wait for. Both
 * directions of a line may use one stop, and so may two operators' lines of the same number: yours is the one
 * whose planned times Moovit's own timetable for it has ([timetable]). Null when that doesn't tell them apart.
 */
internal fun yours(plan: List<BusArchive.Planned>, agency: String?, timetable: List<Long>): List<BusArchive.Planned>? {
    val mine = plan.filter { it.agency == agency }.ifEmpty { plan }
    val times = timetable.filter { it > 0 }
    if (times.isNotEmpty()) {
        val span = times.min() - 90..times.max() + 90
        val refs = mine.groupBy { it.lineRef }.filterValues { of ->
            val due = of.filter { it.at in span }
            due.isNotEmpty() && due.count { p -> times.any { kotlin.math.abs(it - p.at) <= 90 } } * 2 >= due.size
        }.keys
        if (refs.isNotEmpty()) return mine.filter { it.lineRef in refs }
    }
    return mine.takeIf { of -> of.distinctBy { it.agency to it.direction }.size <= 1 }
}

/** The answer: the last bus of the line here, and what's known of the ones that should have come since. */
internal class LastBus(
    /** When it got here (utc s), null if none is recorded since [since]. */
    val at: Long?,
    val rough: Boolean = false,
    /** Your stop is the line's first: buses don't get there, they leave. */
    val leaves: Boolean = false,
    /** A later one that went by another road, and about when. */
    val elsewhere: Long? = null,
    /** Planned times of later ones that never showed up in the record: not that they came, nor that they didn't. */
    val missing: List<Long> = emptyList(),
    /** How far the record goes. */
    val until: Long? = null,
    val since: Long = 0,
)

/** Finds [LastBus] for the line and stop you wait at, from the public record and from what Kav itself saw. */
internal object LastBuses {
    sealed interface Answer
    /** The record doesn't have this line at this stop. */
    object NoRecord : Answer
    object Failed : Answer
    class Found(val bus: LastBus) : Answer

    val shown = mutableStateMapOf<String, Answer>()

    private const val LOOK_S = 100 * 60L
    private const val LOOK_BACK_S = 4 * 3600L
    private const val PLAN_KEEP_S = 20 * 60L
    private const val AROUND_KM = 2.5
    private const val LATE_S = 3 * 60L
    /** Between two looks at the same stop, however often the card comes and goes. */
    private const val LEAST_S = 45L

    private class Known {
        val turn = Mutex()
        var plan: List<BusArchive.Planned> = emptyList(); var planAt = 0L
        /** The plan is last week's: seconds to add to its times. */
        var shift = 0L
        val reports = HashMap<Pair<Long, Long>, BusArchive.Report>()
        var since = 0L; var last = 0L; var lookedAt = 0L
        val starts = ConcurrentHashMap<Long, Long>()
    }
    private val known = HashMap<String, Known>()

    /**
     * What Kav has polled itself, by trip: the record is two or three minutes behind, and the bus that has just
     * gone is the one that matters. A bus past your stop is still on the board of the one you get off at.
     * By line, then trip.
     */
    private val own = HashMap<Int, HashMap<Long, ArrayList<BusArchive.Report>>>()

    fun watch(r: Moovit.Resolved, ride: Moovit.Leg) = synchronized(own) {
        val line = own.getOrPut(ride.lineId) { HashMap() }
        for (a in r.live.values) {
            // Only where the bus itself said it was, never where the timetable puts it.
            if (a.lineId != ride.lineId || !a.realBus || a.locSource == 2 || a.lostAt > 0 || a.sampleUtc <= 0) continue
            if (a.stopId != ride.fromStop && a.stopId != ride.toStop) continue
            val seen = line.getOrPut(a.tripId) { ArrayList() }
            if (seen.none { it.at == a.sampleUtc }) seen.add(BusArchive.Report(a.tripId, 0, a.lat, a.lon, a.sampleUtc))
        }
        val old = System.currentTimeMillis() / 1000 - LOOK_BACK_S
        line.values.removeAll { it.last().at < old }
    }

    /**
     * One look at the record. Off the main thread. [timetable]: when Moovit's timetable has the line's next
     * buses here (see [yours]).
     */
    suspend fun look(
        key: String, lineId: Int, code: Int, number: String, agency: String?, timetable: List<Long>,
        stop: Pair<Double, Double>, shape: List<Pair<Double, Double>>, onward: List<Pair<Double, Double>>,
    ) {
        val k = synchronized(known) { known.getOrPut(key) { Known() } }
        k.turn.withLock {
            delay((k.lookedAt + LEAST_S * 1000 - System.currentTimeMillis()).coerceIn(0, LEAST_S * 1000))
            k.lookedAt = System.currentTimeMillis()
            read(k, key, lineId, code, number, agency, timetable, stop, shape, onward)
        }
    }

    private suspend fun read(
        k: Known, key: String, lineId: Int, code: Int, number: String, agency: String?, timetable: List<Long>,
        stop: Pair<Double, Double>, shape: List<Pair<Double, Double>>, onward: List<Pair<Double, Double>>,
    ) = coroutineScope {
        val t0 = System.currentTimeMillis(); val now = t0 / 1000
        val stopAt = if (shape.size >= 2) stopOn(shape, stop, onward) else Double.MAX_VALUE
        fun pass(of: List<BusArchive.Report>) = if (shape.size >= 2) passOf(of, shape, stopAt, now) else passBy(of, stop, onward, now)
        val mine = synchronized(own) { own[lineId]?.values?.map { ArrayList(it) }.orEmpty() }.map { pass(it) }.filter { it.went == Went.HERE }.maxByOrNull { it.at }
        var until: Long? = null
        var routes = 0
        val bus = try {
            val end = async { runCatching { BusArchive.until() }.getOrNull() }
            if (now - k.planAt > PLAN_KEEP_S) {
                // Today's timetable not in yet: last week's still tells which route of the line stops here.
                val week = 7 * 86_400L
                k.shift = 0
                k.plan = BusArchive.planned(code, number, now - LOOK_BACK_S, now + 2 * 3600)
                    .ifEmpty { k.shift = week; BusArchive.planned(code, number, now - LOOK_BACK_S - week, now + 2 * 3600 - week) }
                k.planAt = now
            }
            val plan = yours(k.plan, agency, timetable.map { it - k.shift }) ?: throw IllegalStateException("directions")
            // The routes of the line that stop here (branches), the ones running nearest now first.
            val refs = plan.sortedBy { kotlin.math.abs(it.at + k.shift - now) }.map { it.lineRef }.distinct().take(3)
            routes = refs.size
            until = end.await()
            if (refs.isEmpty()) null else {
                suspend fun read(from: Long, to: Long) = refs.map { ref -> async { BusArchive.reports(ref, stop.first, stop.second, AROUND_KM, from, to) } }
                    .flatMap { it.await() }.forEach { k.reports[it.ride to it.at] = it }
                // What a bus says before its trip begins isn't the trip: on the way to its first stop it may well go by yours.
                fun passes() = k.reports.values.filter { it.line in refs && it.at >= it.start - 60 }.groupBy { it.ride }.map { (_, of) ->
                    // Branches of a line have their own ways here: off this one's route isn't off its own.
                    of to pass(of).let { if (it.went == Went.ELSEWHERE && refs.size > 1) Pass(Went.UNKNOWN) else it }
                }
                if (k.since == 0L) { read(now - LOOK_S, now); k.since = now - LOOK_S } else read(k.last - 5 * 60, now)
                k.last = minOf(now, until ?: (now - 600))
                var all = passes()
                if (mine == null && all.none { it.second.went == Went.HERE } && k.since > now - LOOK_BACK_S) {
                    read(now - LOOK_BACK_S, k.since); k.since = now - LOOK_BACK_S; all = passes()
                }
                k.since = maxOf(k.since, now - LOOK_BACK_S - 1800)
                k.reports.values.removeAll { it.at < k.since }
                answer(k, plan, all, mine, stopAt < FIRST_STOP_M, until, now)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Beta.log("last_bus", "line" to number, "error" to (e.javaClass.simpleName + ": " + e.message.orEmpty().take(100)), "ms" to System.currentTimeMillis() - t0)
            // What was found before still stands (its "record reaches" tells how old it is); else what Kav saw itself.
            withContext(Dispatchers.Main) {
                val had = shown[key] as? Found
                if (mine != null && mine.at > (had?.bus?.at ?: 0)) shown[key] = Found(LastBus(mine.at, mine.rough, stopAt < FIRST_STOP_M, until = now))
                else if (had == null) shown[key] = Failed
            }
            return@coroutineScope
        }
        Beta.log(
            "last_bus", "line" to number, "stop" to code, "at" to bus?.at, "rough" to bus?.rough, "own" to mine?.at, "behind" to until?.let { now - it },
            "missing" to bus?.missing?.size, "elsewhere" to bus?.elsewhere, "reports" to k.reports.size, "routes" to "$routes/${k.plan.distinctBy { it.lineRef }.size}", "ms" to System.currentTimeMillis() - t0,
        )
        val said = bus ?: mine?.let { LastBus(it.at, it.rough, stopAt < FIRST_STOP_M, until = now) }
        withContext(Dispatchers.Main) { shown[key] = said?.let { Found(it) } ?: NoRecord }
    }

    private suspend fun answer(k: Known, plan: List<BusArchive.Planned>, all: List<Pair<List<BusArchive.Report>, Pass>>, mine: Pass?, first: Boolean, until: Long?, now: Long): LastBus = coroutineScope {
        val last = listOfNotNull(all.map { it.second }.filter { it.went == Went.HERE }.maxByOrNull { it.at }, mine).maxByOrNull { it.at }
        val elsewhere = all.map { it.second }.filter { it.went == Went.ELSEWHERE && it.at > (last?.at ?: 0) }.maxOfOrNull { it.at }
        // The timetable's trips here since then: the ones with no trace in the record.
        val byStart = all.associate { (of, pass) -> of.first().start / 60 to pass.went }
        val end = minOf(now, until ?: k.reports.values.maxOfOrNull { it.at } ?: 0)
        val due = plan.filter { it.at in maxOf(k.since, (last?.at ?: 0) + 120)..end - LATE_S }.takeLast(4)
        val missing = due.map { p -> async(Dispatchers.IO) {
            val start = k.starts[p.ride] ?: runCatching { BusArchive.startOf(p.ride) }.getOrNull()?.also { k.starts[p.ride] = it } ?: return@async null
            when (byStart[start / 60]) {
                Went.HERE, Went.COMING, Went.ELSEWHERE -> null
                Went.UNKNOWN -> p.at
                // Nothing near here. Reporting from further back, it's late, not missing.
                null -> p.at.takeIf { runCatching { BusArchive.starts(p.lineRef, start - 60, start + 60) }.getOrNull()?.none { it / 60 == start / 60 } == true }
            }
        } }.awaitAll().filterNotNull()
        LastBus(last?.at, last?.rough == true, first, elsewhere, missing.distinct().sorted(), until, k.since)
    }
}

private val hm get() = SimpleDateFormat("HH:mm", Locale.US)

/** The words for [a]: the line itself, and below it whatever has to be known not to read too much into it. */
internal fun lastBusText(a: LastBuses.Answer?, number: String, now: Long): Pair<String, String?> = when (a) {
    null -> T("Checking when the last $number was here…", "בודקים מתי קו $number עבר כאן לאחרונה…") to null
    LastBuses.Failed -> T("Couldn't check when the last $number was here", "לא הצלחנו לבדוק מתי קו $number עבר כאן לאחרונה") to null
    LastBuses.NoRecord -> T("No live record of the $number at this stop", "אין רישום חי של קו $number בתחנה הזאת") to null
    is LastBuses.Found -> {
        val b = a.bus
        fun at(t: Long) = T.ltr(hm.format(Date(t * 1000)))
        val main = if (b.at == null) {
            val h = ((now - b.since + 1800) / 3600).coerceAtLeast(1)
            T("No $number recorded here in the last ${if (h == 1L) "hour" else "$h hours"}", "לא נרשם כאן קו $number ${if (h == 1L) "בשעה האחרונה" else "ב-$h השעות האחרונות"}")
        } else {
            val m = (now - b.at) / 60
            val en = (if (b.rough) "about " else "") + at(b.at); val he = (if (b.rough) "בערך " else "") + "ב-" + at(b.at)
            val ago = when {
                m < 1 -> T("just now", "ממש עכשיו")
                m < 60 -> T("$m min ago", "לפני $m דק׳")
                else -> T("${m / 60}h ${m % 60}m ago", "לפני ${T.ltr("%d:%02d".format(m / 60, m % 60))} שעות")
            }
            if (b.leaves) T("Last $number left here $en, $ago", "קו $number יצא מכאן לאחרונה $he, $ago")
            else T("Last $number was here $en, $ago", "קו $number עבר כאן לאחרונה $he, $ago")
        }
        val notes = listOfNotNull(
            b.elsewhere?.let { T("One since, about ${at(it)}, took another road", "אחד נוסף, בסביבות ${at(it)}, נסע בדרך אחרת") },
            b.missing.takeLast(3).takeIf { it.isNotEmpty() }?.let { l ->
                val times = l.joinToString(", ") { at(it) }
                if (l.size == 1) T("The one planned for $times has no live record here", "לאוטובוס שתוכנן ל-$times אין רישום חי כאן")
                else T("The ones planned for $times have no live record here", "לאוטובוסים שתוכננו ל-$times אין רישום חי כאן")
            },
            b.until?.takeIf { now - it > 6 * 60 }?.let { T("The record only reaches ${at(it)}", "הרישום מגיע רק עד ${at(it)}") },
        )
        main to notes.joinToString("\n").ifEmpty { null }
    }
}

/** Kav Beta, on the wait step: when the last bus of the line you're waiting for really got to this stop. */
@Composable
internal fun LastBusLine(ride: Moovit.Leg, wait: Moovit.Leg?, r: Moovit.Resolved, now: Long) {
    if (!Beta.flag(FLAG_LAST_BUS) || legMode(ride, r) != Mode.BUS || ride.dep > now + 3 * 3600) return
    val info = r.line(ride.lineId) ?: return
    val number = info.number.ifBlank { ride.shortName }.ifBlank { return }
    val stop = r.stop(ride.fromStop) ?: return
    val point = stop.point ?: return
    val code = stop.code.toIntOrNull() ?: return
    val key = "$code/$number/${ride.lineId}"
    // The whole route of the line's next bus here: your ride's own drawing starts only at your stop.
    val shapeId = (listOfNotNull(r.arrival(ride)) + r.liveFor(ride)).firstOrNull { it.tripShapeId > 0 }?.tripShapeId ?: -1
    LaunchedEffect(r.live) { LastBuses.watch(r, ride) }
    val latest by rememberUpdatedState(r)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(key, shapeId) {
        if (shapeId <= 0) delay(8_000)   // the live board may still be on its way, and the route comes with it
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val r = latest
                withContext(Dispatchers.IO) {
                    val shape = r.shapes[shapeId] ?: runCatching { Moovit.tripShape(Online.open(), shapeId) }.getOrDefault(emptyList())
                    LastBuses.look(
                        key, ride.lineId, code, number, r.agencyName(info.agencyId),
                        r.live.values.filter { it.lineId == ride.lineId && it.stopId == ride.fromStop }.map { it.staticUtc } +
                            r.departures(ride, wait).map { it.staticUtc },
                        point, shape, ride.shape,
                    )
                }
                delay(60_000)
            }
        }
    }
    val (text, note) = lastBusText(LastBuses.shown[key], number, now)
    Row(Modifier.padding(top = K.gap2)) {
        androidx.compose.foundation.layout.Box(Modifier.padding(top = 2.dp)) { ClockGlyph(K.dim, 13.dp) }
        Spacer(Modifier.width(6.dp))
        androidx.compose.foundation.layout.Column {
            Text(text, fontSize = 13.sp, color = K.dim)
            if (note != null) Text(note, fontSize = 12.sp, color = K.dim, lineHeight = 16.sp)
        }
    }
}
