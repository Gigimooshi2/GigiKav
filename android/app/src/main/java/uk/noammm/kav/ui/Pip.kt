package uk.noammm.kav.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
        while (true) { now = System.currentTimeMillis() / 1000; kotlinx.coroutines.delay(15_000) }
    }
    Box(Modifier.fillMaxSize().background(K.bg), contentAlignment = Alignment.CenterStart) {
        if (journey == null) {
            Text(T("Trip ended", "הנסיעה הסתיימה"), fontSize = 15.sp, color = K.dim, modifier = Modifier.padding(K.gap4))
            return@Box
        }
        val steps = remember(journey.trip, journey.fromLabel, journey.toLabel) {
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
        // Walking: the map, following you, like Google Maps' walking window; the step along the bottom.
        if (steps[index] is Step.Walk && uk.noammm.kav.Beta.shipped(FLAG_PIP_MAP)) {
            NavigateMap(
                journey.trip, journey.resolved, steps[index], journey.chosen, model.here, model.fix, model.heading, now,
                following = true, modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 46.dp), compact = true,
            )
            val (arrive, liveArrive) = liveArrival(steps, index, journey, model.fix, now)
            Row(
                Modifier.align(Alignment.BottomStart).fillMaxWidth().background(K.bg.copy(alpha = .88f))
                    .padding(horizontal = K.gap3, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 13.sp, lineHeight = 16.sp, color = K.text, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (cells.isNotEmpty()) Text(
                        cells.joinToString("  ·  ") { it.value }, fontSize = 12.sp, lineHeight = 15.sp, color = K.dim,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(K.gap2))
                Text(
                    SimpleDateFormat("HH:mm", Locale.US).format(Date(arrive * 1000)),
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (liveArrive) K.live else K.text,
                )
            }
            return@Box
        }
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
                        maxLines = if (cells.isEmpty()) 2 else 1, overflow = TextOverflow.Ellipsis,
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
                    Text(
                        buildAnnotatedString {
                            append(detail.substring(0, cut))
                            withStyle(SpanStyle(color = waitTint, fontWeight = FontWeight.SemiBold)) {
                                append(detail.substring(cut))
                            }
                        },
                        fontSize = 12.sp, lineHeight = 15.sp, color = K.dim,
                        maxLines = if (cells.isEmpty()) 2 else 1, overflow = TextOverflow.Ellipsis,
                    )
                } else if (showDetail) Text(
                    detail, fontSize = 12.sp, lineHeight = 15.sp, color = K.dim,
                    maxLines = if (cells.isEmpty()) 2 else 1, overflow = TextOverflow.Ellipsis,
                )
                if (cells.isNotEmpty()) Row(
                    Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(K.gap3),
                ) {
                    for (c in cells) Column(Modifier.weight(1f)) {
                        Text(c.label, fontSize = 10.sp, lineHeight = 12.sp, color = K.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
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

/** The map in the floating window while walking; on for everyone, can be switched off in the beta. */
const val FLAG_PIP_MAP = "pip_map"

private class PipCell(val label: String, val value: String, val tint: androidx.compose.ui.graphics.Color? = null)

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
        // Rounded up, like the step card, so the two never disagree by a minute.
        val m = ((t - now + 59) / 60).toInt()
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
        val gps = rideEta(ride, fix, now, r)
        // Stops left: counted from where you are on the route; if that can't be placed, from the
        // estimated time left; else the whole ride.
        val n = ride.stops.size
        val aboard = fix?.let { it.isFresh(now) && it.aboard(ride.shape) } == true
        val progress = if (aboard) stopsProgress(ride, names, r.arrival(ride), fix, now) else -1f
        val left = when {
            n < 2 -> null
            progress >= 1f -> (n - progress.toInt()).coerceIn(0, n - 1)
            gps != null && ride.arr > ride.dep ->
                kotlin.math.ceil((gps - now).toDouble() / (ride.arr - ride.dep) * (n - 1)).toInt().coerceIn(0, n - 1)
            now < ride.dep -> n - 1
            else -> null
        }
        val label = T("Get off", "ירידה") + (left?.let { l ->
            " · " + when (l) { 0 -> T("here", "כאן"); 1 -> T("next stop", "התחנה הבאה"); else -> T("$l stops", "$l תחנות") }
        } ?: "")
        out.add(PipCell(label, (if (gps == null) "~" else "") + until(gps ?: ride.arr)))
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
        val dep = r.departures(ride, wait).firstOrNull { it.tripId == ride.tripId }
            ?: Moovit.Departure(ride.tripId, ride.dep)
        out.add(
            if (dep.status == 3) PipCell(line(ride), T("cancelled", "מבוטל"))
            else PipCell(line(ride) + " " + T("arrives", "מגיע"), until(dep.timeUtc), tint = depTintOrNull(dep))
        )
    }
    return out
}


