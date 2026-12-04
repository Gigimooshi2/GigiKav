package uk.noammm.kav.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.data.Moovit

/** Kav Beta: on a bus, "Change destination": pick a new place and get the routes there from this bus. */
const val FLAG_CHANGE_DEST = "change_destination"

/**
 * You're on a bus and want to go somewhere else. Routes are planned from the next stop the bus
 * reaches, at the time it gets there, so they start with the bus you're on (stay on, get off
 * where it says, change there) instead of from the pavement where you happen to be right now.
 */
internal object ChangeDestination {
    val on: Boolean get() = uk.noammm.kav.Beta.flag(FLAG_CHANGE_DEST)

    /** Where the bus will be ([place], the next stop) and when ([at], utc s). */
    class From(val place: Moovit.Place, val at: Long, val line: String)

    /** Set by the button; the Directions screen opens the destination search for it. */
    var request by mutableStateOf<From?>(null)

    suspend fun fromBus(j: ActiveJourney, steps: List<Step>, index: Int, fix: Fix?, now: Long): From? = withContext(Dispatchers.IO) {
        val step = steps.getOrNull(index) as? Step.Ride ?: return@withContext null
        val ride = boardingChoice(step.ride, step.wait, j.chosen[step.legIndex] ?: 0).first
        val r = j.resolved
        val shape = ride.shape
        val len = pathLength(shape)
        if (shape.size < 2 || len <= 0) return@withContext null
        val s = Online.open(fix?.let { it.lat to it.lon })
        val bus = myBus(ride, fix, now, r)
        // Where the bus is along the ride: your GPS if you're on it, else its own report, else the clock.
        val me = fix?.takeIf { it.isFresh(now) && it.aboard(shape) }?.let { alongPath(it.lat, it.lon, shape) }
            ?: bus?.takeIf { it.hasLocation && distanceToPath(it.lat, it.lon, shape) < 80 }?.let { alongPath(it.lat, it.lon, shape) }
            ?: if (ride.arr > ride.dep) ((now - ride.dep).toDouble() / (ride.arr - ride.dep)).coerceIn(0.0, 1.0) * len else 0.0
        val eta = rideEta(ride, fix, now, r) ?: ride.arr
        val pace = if (len - me > 50) (eta - now).coerceAtLeast(30).toDouble() / (len - me) else 0.0   // seconds per metre
        val line = ride.shortName.ifBlank { r.line(ride.lineId)?.number.orEmpty() }
        // The first stop still ahead with time to spare (the last one of the ride if that's all there is).
        for (id in ride.stops.drop(1)) {
            val info = r.stop(id) ?: runCatching { Moovit.stopInfo(s, id) }.getOrNull() ?: continue
            val p = info.point ?: continue
            val along = alongPath(p.first, p.second, shape)
            if (along < me + 120) continue
            val guess = now + ((along - me) * pace).toLong()
            if (guess < now + 45 && id != ride.toStop) continue
            // Moovit's own prediction for this bus there, when it has one.
            val live = runCatching { Moovit.stopArrivals(s, listOf(id)).first[Moovit.ArrivalKey(id, bus?.tripId ?: ride.tripId)] }
                .getOrNull()?.takeIf { !it.rtDropped }?.rtUtc?.takeIf { it > now }
            val name = if (line.isBlank()) T("On the bus · from ${info.name}", "באוטובוס · מ${info.name}")
                else T("On the $line · from ${info.name}", "בקו $line · מ${info.name}")
            return@withContext From(Moovit.Place(name, "", p.first, p.second), live ?: guess, line)
        }
        null
    }
}

/** The ride card's "Change destination" button. Kav Beta only. */
@Composable
internal fun ChangeDestinationButton(j: ActiveJourney, steps: List<Step>, index: Int, fix: Fix?) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    Text(
        if (busy) T("Finding where the bus is…", "מאתרים את האוטובוס…") else T("Change destination", "שינוי יעד"),
        fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = K.text,
        modifier = Modifier.padding(top = K.gap2).clip(RoundedCornerShape(999.dp)).background(K.surface4)
            .clickable(role = Role.Button) {
                if (busy) return@clickable
                busy = true
                scope.launch {
                    val from = try { ChangeDestination.fromBus(j, steps, index, fix, System.currentTimeMillis() / 1000) }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) { android.util.Log.w("KavChangeDest", "fromBus failed", e); null }
                    busy = false
                    uk.noammm.kav.Beta.log("change_dest", "found" to (from != null), "line" to from?.line, "at" to from?.at)
                    if (from != null) ChangeDestination.request = from
                    else android.widget.Toast.makeText(
                        ctx, T("You're almost at your stop. Search from there once you're off.", "כמעט הגעתם לתחנה. חפשו משם אחרי שתרדו."),
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                }
            }
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}
