package uk.noammm.kav.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.KavModel
import uk.noammm.kav.data.Moovit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun PipOverlay(model: KavModel) {
    val journey = model.activeJourney
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(Unit) {
        // Every second, like the trip screen: a 15 s old clock showed a minute more than the card.
        while (true) { now = System.currentTimeMillis() / 1000; kotlinx.coroutines.delay(1_000) }
    }
    Box(Modifier.fillMaxSize().background(K.bg), contentAlignment = Alignment.CenterStart) {
        if (journey == null) {
            Text(T("Trip ended", "הנסיעה הסתיימה"), fontSize = 15.sp, color = K.dim, modifier = Modifier.padding(K.gap4))
            return@Box
        }
        val steps = remember(journey.trip, journey.fromLabel, journey.toLabel, uk.noammm.kav.WalkRecal.version) {
            buildSteps(journey.trip, journey.fromLabel, journey.toLabel)
        }
        val index = model.journeyStep.coerceIn(0, steps.lastIndex)
        val (title, detail) = stepInstruction(steps[index], journey, index == steps.lastIndex - 1, now, model.fix)
        // Waiting: the time takes the same colour as in the app (live, weak, off route…); live ones glow.
        val waitDep = (steps[index] as? Step.Wait)?.let { w ->
            val (ride, wait) = boardingChoice(w.ride, w.wait, journey.chosen[w.legIndex] ?: 0)
            waitDeparture(journey.resolved, ride, wait, now)
        }
        val waitStatus = (steps[index] as? Step.Wait)?.takeIf { uk.noammm.kav.Beta.shipped(FLAG_BUS_STATUS) }?.let { w ->
            val (ride, _) = boardingChoice(w.ride, w.wait, journey.chosen[w.legIndex] ?: 0)
            waitDep?.let { busStatus(waitArrival(journey.resolved, ride, it), now) }?.takeIf { it.state != BusState.LIVE }
        }
        val waitTint = waitStatus?.tint ?: waitDep?.takeIf { it.state != Moovit.TimeState.STATIC && it.state != Moovit.TimeState.STATISTICAL }
            ?.let { depColour(it) }
        val waitLive = waitDep?.live == true
        // On a bus: the stops along it (names and places), for counting how many are left.
        val rideStops = (steps[index] as? Step.Ride)?.let { st ->
            boardingChoice(st.ride, st.wait, journey.chosen[st.legIndex] ?: 0).first.stops
        }.orEmpty()
        val stopNames = journey.resolved.stops + rememberStopNames(rideStops)
        val cells = pipCells(steps, index, journey, model.fix, now, stopNames)
        val showDetail = cells.isEmpty() || steps[index] !is Step.Walk
        // Phone on its side: every line stays one line, a touch smaller.
        val compact = uk.noammm.kav.Pip.landscape
        // Tucked past the edge by Android, only a strip showing: the key numbers go in that strip.
        val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
        var stash by remember { mutableStateOf(0) }
        LaunchedEffect(Unit) {
            while (true) {
                val side = uk.noammm.kav.Pip.stashSide(activity)
                if (side != stash) { stash = side; uk.noammm.kav.Beta.log("pip_stash", "side" to side, "landscape" to compact) }
                kotlinx.coroutines.delay(300)
            }
        }
        if (stash != 0) PipStrip(pipStrip(steps, index, journey, model.fix, now, stopNames), stash)
        // Walking: the map, following you, like Google Maps' walking window; the step along the bottom.
        if (pipWalking(steps, index)) {
            // Before setting off ("Leave at …") the map already shows the walk ahead.
            val mapStep = if (steps[index] is Step.Start) steps[index + 1] else steps[index]
            NavigateMap(
                journey.trip, journey.resolved, mapStep, journey.chosen, model.here, model.fix, model.heading, now,
                following = true, modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 72.dp), compact = true,
            )
            val (arrive, liveArrive) = liveArrival(steps, index, journey, model.fix, now)
            val bus = cells.firstOrNull { it.name != null }
            val walk = cells.firstOrNull { it.name == null }
            // Under the map: where to, when your bus leaves, and the rest. The bus's time is never
            // cut: a long line name gives way to it, and in a small window everything scales down.
            BoxWithConstraints(Modifier.align(Alignment.BottomStart).fillMaxWidth()) {
                val base = androidx.compose.ui.platform.LocalDensity.current
                val fit = (maxWidth / 200.dp).coerceIn(0.62f, 1f)
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalDensity provides
                        androidx.compose.ui.unit.Density(base.density * fit, minOf(base.fontScale, 1f)),
                ) {
                    Column(
                        Modifier.fillMaxWidth().background(K.bg.copy(alpha = .88f)).padding(horizontal = K.gap3, vertical = 5.dp),
                    ) {
                        Text(title, fontSize = 13.sp, lineHeight = 16.sp, color = K.text, fontWeight = FontWeight.SemiBold,
                            maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
                        if (bus != null) Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                bus.name.orEmpty(), fontSize = 12.sp, lineHeight = 15.sp, color = K.dim,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                            )
                            val verb = bus.label.removePrefix(bus.name.orEmpty()).trim()
                            if (verb.isNotEmpty()) Text(" $verb", fontSize = 12.sp, lineHeight = 15.sp, color = K.dim, maxLines = 1, softWrap = false)
                            Text(
                                " " + bus.value, fontSize = 13.sp, lineHeight = 15.sp, color = bus.tint ?: K.text,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (walk != null) Text(
                                walk.label.substringBefore(" · ") + " " + walk.value + "  ·  ", fontSize = 11.sp, lineHeight = 14.sp,
                                color = K.dim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                            )
                            Text(T("Arrive ", "הגעה "), fontSize = 11.sp, lineHeight = 14.sp, color = K.dim, maxLines = 1, softWrap = false)
                            Text(
                                SimpleDateFormat("HH:mm", Locale.US).format(Date(arrive * 1000)), fontSize = 11.sp, lineHeight = 14.sp,
                                fontWeight = FontWeight.SemiBold, color = if (liveArrive) K.live else K.text, maxLines = 1, softWrap = false,
                            )
                        }
                    }
                }
            }
            return@Box
        }
        // Riding (Kav Beta): the map with you on the line, and under it when to get off.
        if (steps[index] is Step.Ride && uk.noammm.kav.Beta.flag(FLAG_PIP_RIDE_MAP)) {
            NavigateMap(
                journey.trip, journey.resolved, steps[index], journey.chosen, model.here, model.fix, model.heading, now,
                following = true, modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 38.dp), compact = true,
            )
            // Every light rail stop is called "תחנת רכבת קלה …": in this little room that would be all of the name you see.
            RideStrip(detail.replace("תחנת רכבת קלה ", "").ifBlank { title }, cells, liveArrival(steps, index, journey, model.fix, now), Modifier.align(Alignment.BottomStart))
            return@Box
        }
        // Drawn for a window about 220 x 104 dp; a smaller one (Android sizes it, and you can pinch it)
        // gets everything scaled down to fit instead of wrapped or cut. The system's large-text
        // setting doesn't apply in here: there's no room for it.
        BoxWithConstraints(Modifier.fillMaxSize()) {
        val base = androidx.compose.ui.platform.LocalDensity.current
        val fit = minOf(maxWidth / 220.dp, maxHeight / 104.dp).coerceIn(0.6f, 1f) * if (compact) 0.94f else 1f
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.platform.LocalDensity provides
                androidx.compose.ui.unit.Density(base.density * fit, minOf(base.fontScale, 1f)),
        ) {
        Row(Modifier.fillMaxSize().padding(horizontal = K.gap3, vertical = K.gap2), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(4.dp).fillMaxHeight(.7f).clip(RoundedCornerShape(999.dp)).background(K.accent))
            Spacer(Modifier.width(K.gap3))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                uk.noammm.kav.Reroute.offer?.let { o ->
                    Text(
                        o.headline + " · −" + ((o.gain + 30) / 60) + T(" min", " דק׳"),
                        fontSize = 11.sp, lineHeight = 13.sp, color = K.accent, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(verticalAlignment = Alignment.Top) {
                    Text(
                        title, fontSize = 15.sp, lineHeight = 19.sp, color = K.text, fontWeight = FontWeight.SemiBold,
                        maxLines = if (cells.isEmpty() && !compact) 2 else 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    val (arrive, liveArrive) = liveArrival(steps, index, journey, model.fix, now)
                    Spacer(Modifier.width(K.gap2))
                    Column(horizontalAlignment = Alignment.End) {
                        Text(T("Arrive", "הגעה"), fontSize = 10.sp, lineHeight = 12.sp, color = K.dim)
                        Text(
                            SimpleDateFormat("HH:mm", Locale.US).format(Date(arrive * 1000)),
                            fontSize = 14.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold,
                            color = if (liveArrive) K.live else K.text,
                        )
                    }
                }
                if (showDetail && waitTint != null && detail.contains(" · ")) {
                    // Colour the state word and the time: "Off route · in 2 min".
                    val cut = detail.lastIndexOf(" · ", detail.lastIndexOf(" · ") - 1).let { if (it >= 0) it + 3 else detail.lastIndexOf(" · ") + 3 }
                    // The state and the time ("Live · in 2 min") always whole on the line; the stop's
                    // name before them gives way (it wrapped the time onto a second line).
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            detail.substring(0, cut), fontSize = 12.sp, lineHeight = 15.sp, color = K.dim,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                        )
                        Text(
                            detail.substring(cut), fontSize = 12.sp, lineHeight = 15.sp, color = waitTint,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
                        )
                    }
                } else if (showDetail) Text(
                    detail, fontSize = 12.sp, lineHeight = 15.sp, color = K.dim,
                    maxLines = if (cells.isEmpty() && !compact) 2 else 1, overflow = TextOverflow.Ellipsis,
                )
                if (cells.isNotEmpty()) Row(
                    Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(K.gap3),
                ) {
                    for (c in cells) Column(Modifier.weight(1f)) {
                        Text(
                            c.label, fontSize = 10.sp, lineHeight = 12.sp, color = c.labelTint ?: K.dim,
                            fontWeight = if (c.labelTint != null) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            c.value, fontSize = 14.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = c.tint ?: K.text, fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
        }
        }
    }
}

/** Under the ride's map: where you get off and when you arrive, then the stops and minutes left and what comes after. */
@Composable
private fun RideStrip(title: String, cells: List<PipCell>, arrival: Pair<Long, Boolean>, modifier: Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val base = androidx.compose.ui.platform.LocalDensity.current
        val fit = (maxWidth / 220.dp).coerceIn(0.62f, 1f)
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(base.density * fit, minOf(base.fontScale, 1f)),
        ) {
            Column(Modifier.fillMaxWidth().background(K.bg.copy(alpha = .88f)).padding(horizontal = K.gap3, vertical = 3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, fontSize = 13.sp, lineHeight = 16.sp, color = K.text, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(K.gap2))
                    Text(T("Arrive ", "הגעה "), fontSize = 11.sp, lineHeight = 14.sp, color = K.dim, maxLines = 1, softWrap = false)
                    Text(
                        SimpleDateFormat("HH:mm", Locale.US).format(Date(arrival.first * 1000)), fontSize = 12.sp, lineHeight = 15.sp,
                        fontWeight = FontWeight.SemiBold, color = if (arrival.second) K.live else K.text, maxLines = 1, softWrap = false,
                    )
                }
                // The minutes and stops left always whole; what comes after the ride gives way.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    cells.firstOrNull()?.let { off ->
                        val stops = off.label.substringAfter(" · ", "")
                        if (stops.isNotEmpty()) Text(stops, fontSize = 12.sp, lineHeight = 15.sp, color = off.labelTint ?: K.dim,
                            fontWeight = if (off.labelTint != null) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, softWrap = false)
                        Text((if (stops.isNotEmpty()) " · " else "") + off.value, fontSize = 13.sp, lineHeight = 15.sp,
                            color = off.tint ?: K.text, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    }
                    cells.drop(1).lastOrNull()?.let { next ->
                        Text(next.label + " " + next.value, fontSize = 11.sp, lineHeight = 14.sp, color = next.tint ?: K.dim,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.End,
                            modifier = Modifier.weight(1f).padding(start = K.gap2))
                    }
                }
            }
        }
    }
}

/** [stops]: stations left on the ride you're on (null when not riding); 1 = the next one is yours. */
private class Strip(
    val line: String, val mins: String, val tint: androidx.compose.ui.graphics.Color?, val arrive: String, val stops: Int? = null,
)

/** The few things worth a 32 dp strip: the line, the minutes (till it leaves, or till you get off), the stations left, when you arrive. */
private fun pipStrip(
    steps: List<Step>, index: Int, journey: ActiveJourney, fix: Fix?, now: Long, names: Map<Int, Moovit.StopInfo>,
): Strip {
    val r = journey.resolved
    val arrive = SimpleDateFormat("HH:mm", Locale.US).format(Date(liveArrival(steps, index, journey, fix, now).first * 1000))
    fun line(ride: Moovit.Leg) = ride.shortName.ifBlank { r.line(ride.lineId)?.number.orEmpty() }
    fun leaving(dep: Moovit.Departure, ride: Moovit.Leg) =
        Strip(line(ride), if (dep.status == 3) "✕" else "${((dep.timeUtc - now) / 60).coerceAtLeast(0)}", depTintOrNull(dep), arrive)
    return when (val st = steps[index]) {
        is Step.Ride -> {
            val ride = boardingChoice(st.ride, st.wait, journey.chosen[st.legIndex] ?: 0).first
            val (m, _) = rideMinsLeft(ride, fix, now, r)
            Strip(line(ride), if (m < 0) "–" else "$m", null, arrive, stops = stopsLeft(ride, names, r, fix, now))
        }
        is Step.Wait -> {
            val (ride, wait) = boardingChoice(st.ride, st.wait, journey.chosen[st.legIndex] ?: 0)
            leaving(waitDeparture(r, ride, wait, now), ride)
        }
        else -> {
            // Walking (or about to): the bus you're walking to; with none ahead, the walk itself.
            val next = (index + 1..steps.lastIndex).firstOrNull { steps[it] is Step.Wait }?.let { steps[it] as Step.Wait }
            if (next != null) {
                val (ride, wait) = boardingChoice(next.ride, next.wait, journey.chosen[next.legIndex] ?: 0)
                leaving(catchDeparture(r, ride, wait, now, readyAt(steps, index, fix, now, journey)), ride)
            } else Strip("", (st as? Step.Walk)?.let { "${walkLeft(it.leg, fix, now).second}" } ?: "", null, arrive)
        }
    }
}

/** Drawn over the edge of the window that stays on screen while Android has it tucked away. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.PipStrip(s: Strip, side: Int) {
    val base = androidx.compose.ui.platform.LocalDensity.current
    // The whole window goes blank behind the strip. How much of a tucked window shows differs (about
    // 32 dp in portrait, over twice that in landscape over a full-screen video), and whatever showed
    // beside the strip was the start of the normal layout: cut mid-word and saying the same things again.
    Box(Modifier.matchParentSize().zIndex(1f).background(K.bg)) {
    BoxWithConstraints(
        // Tucked to the right, the window's left edge is the part sure to show, and the other way round.
        Modifier.align(if (side > 0) androidx.compose.ui.AbsoluteAlignment.CenterLeft else androidx.compose.ui.AbsoluteAlignment.CenterRight)
            .fillMaxHeight().width(31.dp),
    ) {
        // Everything in the strip's height: a flat window (landscape) gets smaller text, not cut rows.
        val fit = (maxHeight / (if (s.stops != null) 92.dp else 68.dp)).coerceIn(0.6f, 1f)
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(base.density, minOf(base.fontScale, 1f) * fit),
        ) {
            Column(
                Modifier.fillMaxSize().padding(vertical = 3.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                // A long line name ("סבבוס לבן") can't fit 31 dp: smaller, then shortened, never spilling over.
                if (s.line.isNotBlank()) Text(
                    s.line, fontSize = if (s.line.length > 4) 8.sp else 11.sp, lineHeight = 13.sp, color = K.dim,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(s.mins, fontSize = 17.sp, lineHeight = 20.sp, color = s.tint ?: K.text, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                Text(T("min", "דק׳"), fontSize = 9.sp, lineHeight = 11.sp, color = K.dim, maxLines = 1, softWrap = false)
                s.stops?.let { n ->
                    // Stations left; green from the moment the next one is yours.
                    val near = n <= 1
                    val colour = if (near) K.live else K.text
                    Spacer(Modifier.height(3.dp))
                    if (n >= 2) Text("$n", fontSize = 13.sp, lineHeight = 15.sp, color = colour, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    Text(
                        when (n) { 0 -> T("here", "כאן"); 1 -> T("next", "הבאה"); else -> T("stops", "תחנות") },
                        fontSize = if (near) 10.sp else 8.sp, lineHeight = 11.sp, color = if (near) K.live else K.dim,
                        fontWeight = if (near) FontWeight.Bold else FontWeight.Normal, maxLines = 1, softWrap = false,
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(s.arrive, fontSize = 9.sp, lineHeight = 11.sp, color = K.dim, maxLines = 1, softWrap = false)
            }
        }
    }
    }
}

/** The map in the floating window while walking; on for everyone, can be switched off in the beta. */
const val FLAG_PIP_MAP = "pip_map"

/** Kav Beta: the map in the floating window on a ride too. */
const val FLAG_PIP_RIDE_MAP = "pip_ride_map"

/** The floating window shows the walking map: on a walk, or before setting off on one. */
internal fun pipWalking(steps: List<Step>, index: Int): Boolean {
    if (!uk.noammm.kav.Beta.shipped(FLAG_PIP_MAP)) return false
    val step = steps.getOrNull(index) ?: return false
    return step is Step.Walk || (step is Step.Start && steps.getOrNull(index + 1) is Step.Walk)
}

/** [name]: the line's name when the cell is about a bus; it starts [label] and is the part that may be shortened. */
private class PipCell(
    val label: String, val value: String, val tint: androidx.compose.ui.graphics.Color? = null, val name: String? = null,
    val labelTint: androidx.compose.ui.graphics.Color? = null,
)

private fun depTintOrNull(d: Moovit.Departure) =
    if (d.state == Moovit.TimeState.STATIC || d.state == Moovit.TimeState.STATISTICAL) null else depColour(d)

private fun pipCells(
    steps: List<Step>, index: Int, journey: ActiveJourney, fix: Fix?, now: Long,
    names: Map<Int, Moovit.StopInfo> = emptyMap(),
): List<PipCell> {
    val r = journey.resolved
    val step = steps[index]
    if (step !is Step.Start && step !is Step.Walk && step !is Step.Ride) return emptyList()
    val hm = SimpleDateFormat("HH:mm", Locale.US)
    fun until(t: Long): String {
        // Get-off times rounded up, like the step card (minsUp).
        val m = minsUp(t, now).toInt()
        return when {
            m <= 0 -> T("now", "עכשיו")
            m < 60 -> T("$m min", "$m דק׳")
            else -> hm.format(Date(t * 1000))
        }
    }
    fun line(ride: Moovit.Leg) = ride.shortName.ifBlank { r.line(ride.lineId)?.number.orEmpty() }
        .ifBlank { T("Bus", "אוטובוס") }

    val out = ArrayList<PipCell>()

    // On a ride: when do I get off (GPS-estimated if aboard, else timetable)
    if (step is Step.Ride) {
        val ride = boardingChoice(step.ride, step.wait, journey.chosen[step.legIndex] ?: 0).first
        val (mins, rough) = rideMinsLeft(ride, fix, now, r)
        val left = stopsLeft(ride, names, r, fix, now)
        val label = T("Get off", "ירידה") + (left?.let { l ->
            " · " + when (l) { 0 -> T("here", "כאן"); 1 -> T("next stop", "התחנה הבאה"); else -> T("$l stops", "$l תחנות") }
        } ?: "")
        // The same minutes as the ride card.
        out.add(PipCell(
            label, if (mins < 0) "—" else (if (rough) "~" else "") + until(now + mins * 60L),
            labelTint = K.live.takeIf { left != null && left <= 1 },   // the next station is yours
        ))
    }

    // Next boarding after this step (or after the Start/Walk that leads to it)
    val next = (index + 1..steps.lastIndex).firstOrNull { steps[it] is Step.Wait }
    val walkSteps = (index until (next ?: (steps.lastIndex + 1)))
        .map { steps[it] }.filterIsInstance<Step.Walk>()
    // The walk you're on counts down from your GPS position; later walks use the plan.
    fun walked(w: Step.Walk) = if (w === step) walkLeft(w.leg, fix, now) else w.leg.meters to w.leg.minutes
    val walkMin = walkSteps.sumOf { walked(it).second }
    val walkM = walkSteps.sumOf { walked(it).first }
    if (walkSteps.isNotEmpty() && (walkMin > 0 || walkM > 0)) {
        val label = if (step is Step.Walk && walkM > 0) T("Walk", "הליכה") + " · " + distanceLabel(walkM.toDouble())
        else T("Walk", "הליכה")
        out.add(PipCell(label, T("$walkMin min", "$walkMin דק׳")))
    }
    if (next != null) {
        val w = steps[next] as Step.Wait
        val (ride, wait) = boardingChoice(w.ride, w.wait, journey.chosen[w.legIndex] ?: 0)
        // The bus you'll catch once you're at the stop, counted down like the departure boards.
        val dep = catchDeparture(r, ride, wait, now, readyAt(steps, index, fix, now, journey))
        val m = ((dep.timeUtc - now) / 60).toInt()
        out.add(
            if (dep.status == 3) PipCell(line(ride), T("cancelled", "מבוטל"), name = line(ride))
            else PipCell(
                line(ride) + " " + T("leaves", "יוצא"),
                when { m <= 0 -> T("now", "עכשיו"); m < 60 -> T("$m min", "$m דק׳"); else -> hm.format(Date(dep.timeUtc * 1000)) },
                tint = depTintOrNull(dep), name = line(ride),
            )
        )
    }
    return out
}


