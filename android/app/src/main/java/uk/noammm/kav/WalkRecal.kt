package uk.noammm.kav

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import uk.noammm.kav.data.Moovit
import uk.noammm.kav.ui.Online
import uk.noammm.kav.ui.Step
import uk.noammm.kav.ui.buildSteps
import uk.noammm.kav.ui.distanceToPath
import uk.noammm.kav.ui.distanceTo
import uk.noammm.kav.ui.isFresh
import kotlin.math.ceil

/** Kav Beta: a walk you've strayed from is planned again from where you are. */
const val FLAG_WALK_RECAL = "walk_recal"

/**
 * On a walking step, when you're off the planned path but still within a walk of where it leads
 * (you cut a corner, came out of another door, took the other street), the walk is planned again
 * from where you stand: the line on the map, the distance, the minutes and "you're at the stop in"
 * all follow, and with them which bus you can still catch.
 *
 * The trip itself isn't replaced. The new walk is kept beside it and every surface gets the trip's
 * legs through [legs], so the step cards, map, floating window and notification agree.
 * Too far to call a walk (over [MAX_M]): left alone; that's Smart reroute's job.
 */
object WalkRecal {
    private const val OFF_M = 40.0          // further than this from the path, twice running, is "strayed"
    private const val NEAR_M = 60.0         // this close to the end, there's nothing left to plan
    private const val MAX_M = 1500.0
    private const val AGAIN_S = 30L
    private const val WALK_MS = 1.25        // ~4.5 km/h, for a straight-line fallback
    private const val DETOUR = 1.3

    val on: Boolean get() = Beta.flag(FLAG_WALK_RECAL)

    private class Fixed(val trip: Moovit.Itinerary, val legs: List<Moovit.Leg>)
    @Volatile private var fixed: Fixed? = null

    /** Goes up with every recalculation, for screens that keep the steps they built. */
    var version by mutableIntStateOf(0)
        private set

    /** [trip]'s legs, with the walk you're on as last recalculated. Same count and order as trip.legs. */
    fun legs(trip: Moovit.Itinerary): List<Moovit.Leg> {
        version   // read, so a screen drawing these legs redraws when they change
        return fixed?.takeIf { it.trip === trip }?.legs ?: trip.legs
    }

    suspend fun run(model: KavModel) {
        var off = 0
        var lastAt = 0L
        while (true) {
            delay(5_000)
            val j = model.activeJourney
            if (j == null) { fixed = null; return }
            if (!on) continue
            try {
                val steps = buildSteps(j.trip, j.fromLabel, j.toLabel)
                val idx = model.journeyStep.coerceIn(0, steps.lastIndex)
                val step = steps[idx] as? Step.Walk
                if (step == null) { off = 0; continue }
                val now = System.currentTimeMillis() / 1000
                val fix = model.fix?.takeIf { it.isFresh(now) } ?: continue
                val shape = step.leg.shape
                val target = j.resolved.stop(step.toStop)?.point ?: shape.lastOrNull() ?: continue
                val toTarget = fix.distanceTo(target)
                if (toTarget < NEAR_M) { off = 0; continue }
                val away = if (shape.size >= 2) distanceToPath(fix.lat, fix.lon, shape) else Double.MAX_VALUE
                off = if (away > OFF_M) off + 1 else 0
                if (off < 2 || now - lastAt < AGAIN_S) continue
                lastAt = now; off = 0
                if (toTarget > MAX_M) { Beta.log("walk_recal", "skipped" to "too far", "toTarget" to toTarget.toInt()); continue }

                val here = fix.lat to fix.lon
                // Moovit's walking route from here; a straight line if it gives none (very short hops).
                val walk = withContext(Dispatchers.IO) {
                    runCatching {
                        Moovit.planItineraries(Online.open(here), here, target).itineraries
                            .filter { t -> t.legs.all { it.kind == Moovit.LegKind.WALK } && t.legs.any { it.shape.size >= 2 } }
                            .minByOrNull { it.arr - it.dep }
                    }.getOrNull()
                }
                val path = walk?.legs?.flatMap { it.shape }?.takeIf { it.size >= 2 } ?: listOf(here, target)
                val metres = walk?.legs?.sumOf { it.meters }?.takeIf { it > 0 } ?: (toTarget * DETOUR).toInt()
                val secs = walk?.let { (it.arr - it.dep).takeIf { d -> d > 0 } } ?: (metres / WALK_MS).toLong()
                if (metres > MAX_M) { Beta.log("walk_recal", "skipped" to "too far", "metres" to metres); continue }
                // The trip may have changed while Moovit was asked.
                if (model.activeJourney?.trip !== j.trip || model.journeyStep != idx) continue
                val ordinal = steps.take(idx + 1).count { it is Step.Walk } - 1
                val legs = replaced(legs(j.trip), ordinal, path, metres, ceil(secs / 60.0).toLong().coerceAtLeast(1) * 60, now) ?: continue
                fixed = Fixed(j.trip, legs)
                version++
                Beta.log("walk_recal", "away" to away.takeIf { it < 1e6 }?.toInt(), "metres" to metres, "mins" to ceil(secs / 60.0).toInt(),
                    "was" to step.leg.meters, "real" to (walk != null))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("KavWalkRecal", "recalculation failed", e)
            }
        }
    }

    /**
     * [legs] with the [ordinal]-th walk (as the steps count them: runs of walking legs, tiny ones
     * skipped) replaced by one walk along [path] from [now]. The count of legs stays, so everything
     * that refers to a leg by its place still does: the new walk takes the run's first street leg,
     * the run's other street legs become nothing, and a walk inside a station at its end keeps its
     * time after the new one.
     */
    internal fun replaced(
        legs: List<Moovit.Leg>, ordinal: Int, path: List<Pair<Double, Double>>, metres: Int, secs: Long, now: Long,
    ): List<Moovit.Leg>? {
        var seen = -1
        var i = 0
        while (i < legs.size) {
            if (legs[i].kind != Moovit.LegKind.WALK) { i++; continue }
            var j = i
            var mins = 0; var m = 0
            while (j < legs.size && legs[j].kind == Moovit.LegKind.WALK) { mins += legs[j].minutes; m += legs[j].meters; j++ }
            if (mins < 1 && m <= 30) { i = j; continue }     // the steps skip such a run too
            seen++
            if (seen != ordinal) { i = j; continue }
            val main = (i until j).firstOrNull { !legs[it].pathway } ?: return null
            val out = legs.toMutableList()
            var t = now
            for (q in i until j) {
                val l = legs[q]
                out[q] = when {
                    q == main -> l.copy(dep = t, arr = t + secs, meters = metres, shape = path).also { t += secs }
                    l.pathway && q > main -> (l.arr - l.dep).coerceAtLeast(0).let { d -> l.copy(dep = t, arr = t + d).also { t += d } }
                    else -> l.copy(dep = t, arr = t, meters = 0, shape = emptyList())   // behind you, or folded into the new walk
                }
            }
            return out
        }
        return null
    }
}
