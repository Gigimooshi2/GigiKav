package uk.noammm.kav.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import uk.noammm.kav.ActiveJourney

/*
 * The bottom of the ride card (Kav Beta): "get off closer" and "change destination".
 *
 * It was three kinds of pill wrapping over two rows under a run-on grey sentence. Now: every action
 * is the same button (one height, one line of text, an even row), the closer stop's numbers are a
 * small table with the times in a column, and backing out is a quiet ✕ instead of a third button.
 */

/** One of the ride card's actions. [primary]: the green of Start, for the thing that changes the trip. */
@Composable
internal fun RideActionButton(label: String, modifier: Modifier = Modifier, primary: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(K.rPill)
    val ink = if (!primary) K.text else if (K.live.luminance() > 0.42f) Color(0xFF111114) else Color.White
    Box(
        modifier.height(40.dp).clip(shape)
            .then(if (primary) Modifier.background(K.live) else Modifier.border(1.dp, K.borderStrong, shape))
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun RideActions(j: ActiveJourney, steps: List<Step>, index: Int, fix: Fix?) {
    var pick by remember(j.trip) { mutableStateOf<GetOffNearest.Pick?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.padding(top = K.gap3), verticalArrangement = Arrangement.spacedBy(K.gap3)) {
        Box(Modifier.height(1.dp).fillMaxWidth().background(K.border))
        val p = pick
        if (p != null) {
            CloserStop(p, j) { pick = null }
            return@Column
        }
        Row(horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
            if (GetOffNearest.on) RideActionButton(
                if (busy) T("Looking…", "מחפשים…") else T("Get off closer", "לרדת קרוב ליעד"), Modifier.weight(1f),
            ) {
                if (busy) return@RideActionButton
                busy = true; failed = false
                scope.launch {
                    pick = try { GetOffNearest.find(j, steps, index, fix, System.currentTimeMillis() / 1000) }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) { android.util.Log.w("KavNearest", "find failed", e); null }
                    busy = false
                    failed = pick == null
                    uk.noammm.kav.Beta.log("nearest_find", "found" to (pick != null), "stop" to pick?.stop?.id,
                        "vsPlanned" to pick?.vsPlanned, "metres" to pick?.metres, "walkReal" to pick?.walkReal,
                        "busAt" to pick?.busAt, "busLive" to pick?.busLive, "walkArr" to pick?.walkArr, "bikeArr" to pick?.bikeArr, "planned" to pick?.planned)
                }
            }
            if (ChangeDestination.on) ChangeDestinationButton(j, steps, index, fix, Modifier.weight(1f))
        }
        if (failed) Text(T("Couldn't work out the stops ahead.", "לא הצלחנו לחשב את התחנות שבהמשך."), fontSize = 12.sp, color = K.dim)
    }
}

/** What "get off closer" found: the stop, when you'd arrive walking or cycling from it against your plan, and the two ways to take it. */
@Composable
private fun CloserStop(p: GetOffNearest.Pick, j: ActiveJourney, onClose: () -> Unit) {
    val hm = remember { java.text.SimpleDateFormat("HH:mm", java.util.Locale.US) }
    fun at(t: Long) = hm.format(java.util.Date(t * 1000))
    fun mins(sec: Long) = ((sec + 59) / 60).coerceAtLeast(1)
    val busAt = (if (p.busLive) "" else "~") + at(p.busAt)

    Row(verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            Text(
                if (p.alreadyPlanned) T("Your stop is already the closest", "התחנה שלכם כבר הכי קרובה") else p.stop.name,
                fontSize = 15.sp, color = K.text, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull(
                    when {
                        p.vsPlanned > 0 -> T("${p.vsPlanned} stops after yours", "${p.vsPlanned} תחנות אחרי שלכם")
                        p.vsPlanned < 0 -> T("${-p.vsPlanned} stops before yours", "${-p.vsPlanned} תחנות לפני שלכם")
                        else -> null
                    },
                    T("bus there $busAt", "האוטובוס שם $busAt"),
                    T("then ", "ואז ") + (if (p.walkReal) "" else "~") + distanceLabel(p.metres.toDouble()),
                ).joinToString(" · "),
                fontSize = 12.sp, color = K.dim, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(K.gap2))
        // Backing out is the quiet thing here, not a third button.
        Box(
            Modifier.size(32.dp).clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = T("Close", "סגירה"), onClick = onClose),
            contentAlignment = Alignment.Center,
        ) { Text("✕", fontSize = 15.sp, color = K.dim) }
    }

    // When you'd be there each way, the times in one column; the soonest in green.
    val soonest = minOf(p.walkArr, p.bikeArr, p.planned)
    @Composable
    fun Line(label: String, detail: String?, arr: Long) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 14.sp, color = K.text, maxLines = 1)
        if (detail != null) Text("  $detail", fontSize = 12.sp, color = K.dim, maxLines = 1)
        Spacer(Modifier.weight(1f))
        Text(
            at(arr), fontSize = 15.sp, maxLines = 1,
            fontWeight = if (arr == soonest) FontWeight.SemiBold else FontWeight.Normal,
            color = if (arr == soonest) K.live else K.text,
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.weight(1f))
            Text(T("Arrive", "הגעה"), fontSize = 11.sp, color = K.dim)
        }
        Line(T("Walk", "הליכה"), T("~${mins(p.walkSec)} min", "~${mins(p.walkSec)} דק׳"), p.walkArr)
        Line(T("Bike", "אופניים"), T("~${mins(p.bikeSec)} min", "~${mins(p.bikeSec)} דק׳"), p.bikeArr)
        Line(T("Your plan", "התוכנית שלכם"), null, p.planned)
    }

    if (!p.alreadyPlanned) Row(horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
        fun take(bike: Boolean) {
            val (trip, resolve) = GetOffNearest.trip(p, bike)
            uk.noammm.kav.Beta.log("nearest_switch", "stop" to p.stop.id, "bike" to bike, "arr" to trip.arr, "planned" to p.planned)
            uk.noammm.kav.Reroute.switchTo = uk.noammm.kav.Reroute.Offer(
                trip, resolve(j.resolved), p.planned - trip.arr, urgent = false,
                headline = if (bike) T("Bike from ${p.stop.name}", "אופניים מ${p.stop.name}") else T("Walk from ${p.stop.name}", "הליכה מ${p.stop.name}"),
                detail = "", sig = trip.guid, toLabel = j.toLabel,
            )
        }
        RideActionButton(T("Walk from there", "ללכת משם"), Modifier.weight(1f), primary = true) { take(bike = false) }
        RideActionButton(T("Bike from there", "אופניים משם"), Modifier.weight(1f), primary = true) { take(bike = true) }
    }
}
