@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package uk.noammm.kav.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uk.noammm.kav.KavModel
import uk.noammm.kav.data.Moovit
import uk.noammm.kav.data.MoovitLink
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun shareTrip(ctx: android.content.Context, trip: Moovit.Itinerary, fromLabel: String, toLabel: String) {
    val from = trip.legs.firstOrNull { it.shape.isNotEmpty() }?.shape?.first()
    val to = trip.legs.lastOrNull { it.shape.isNotEmpty() }?.shape?.last() ?: return
    val depMs = trip.dep * 1000
    val url = MoovitLink.share(
        fromLabel, from?.first, from?.second, toLabel, to.first, to.second,
        departMs = if (depMs > System.currentTimeMillis()) depMs else 0L,
        rides = trip.rides.map { MoovitLink.Ride(it.lineId, it.tripId, it.dep) },
    )
    val send = android.content.Intent(android.content.Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(
            android.content.Intent.EXTRA_TEXT,
            T("$fromLabel → $toLabel\n$url", "$fromLabel ← $toLabel\n$url"),
        )
    runCatching {
        ctx.startActivity(android.content.Intent.createChooser(send, T("Share trip", "שיתוף נסיעה")))
    }
}

private val hm = SimpleDateFormat("HH:mm", Locale.US)


@Composable
fun TripDetailScreen(
    model: KavModel,
    trip: Moovit.Itinerary,
    r: Moovit.Resolved,
    fromLabel: String,
    toLabel: String,
    onBack: () -> Unit,
    startInNavigation: Boolean = false,
    onStart: () -> Unit = {},
    onEnd: () -> Unit = {},
    onNavigating: (Boolean) -> Unit = {},
    onShift: ((Int) -> Unit)? = null,
    shifting: Boolean = false,
    active: Boolean = false,
    resumeSignal: Int = 0,
) {
    var tracking by remember { mutableStateOf<Pair<Moovit.Leg, Int>?>(null) }
    var navigating by remember(trip) { mutableStateOf(startInNavigation) }
    var planFromNavigation by remember(trip) { mutableStateOf(false) }
    LaunchedEffect(navigating) { onNavigating(navigating) }
    // Trip notification tapped while this page sits on the plan: jump into navigation.
    val seenSignal = remember(trip) { resumeSignal }
    LaunchedEffect(resumeSignal) {
        if (resumeSignal != seenSignal) { tracking = null; planFromNavigation = false; navigating = true }
    }
    DisposableEffect(Unit) { onDispose { onNavigating(false) } }
    var alert by remember { mutableStateOf<Pair<Int, String>?>(null) }
    fun leavePlan() {
        if (planFromNavigation) { planFromNavigation = false; navigating = true } else onBack()
    }
    androidx.activity.compose.BackHandler {
        when {
            alert != null -> alert = null
            navigating -> { navigating = false; planFromNavigation = false }
            tracking != null -> tracking = null
            else -> leavePlan()
        }
    }
    CompositionLocalProvider(LocalServiceAlertOpener provides { group, label ->
        alert = group to label
    }) {
    androidx.compose.animation.AnimatedContent(
        targetState = Triple(tracking != null, navigating, tracking),
        transitionSpec = {
            val goingDeeper = (targetState.first || targetState.second) &&
                !(initialState.first || initialState.second)
            if (goingDeeper) forward() else backward()
        },
        label = "trip",
    ) { (isTracking, isNavigating, target) ->
        when {
            isTracking && target != null ->
                LiveLocationScreen(target.first, target.second, r) { tracking = null }
            isNavigating -> NavigateScreen(
                model, trip, r, fromLabel, toLabel,
                onStop = { navigating = false; onEnd() },
                onExit = { navigating = false; planFromNavigation = false },
                onPlan = { navigating = false; planFromNavigation = true },
            )
            else -> TripDetailBody(trip, r, rememberPlanTimes(model, trip), fromLabel, toLabel, onBack = ::leavePlan,
                onTrack = { leg, stopId -> tracking = leg to stopId },
                onStart = { navigating = true; planFromNavigation = false; onStart() },
                onShift = onShift, shifting = shifting, active = active)
        }
    }
    alert?.let { (group, label) ->
        ServiceAlertSheet(group, label) { alert = null }
    }
    }
}

/**
 * The same times as the trip screen's header and cards, for the plan of a trip in progress, the
 * get-off ones by leg; null when it isn't running (then every time on the plan is the plan's).
 */
@Composable
private fun rememberPlanTimes(model: KavModel, trip: Moovit.Itinerary): TripTimes? {
    val journey = model.activeJourney?.takeIf { it.trip === trip } ?: return null
    val now by produceState(System.currentTimeMillis() / 1000) {
        while (true) { kotlinx.coroutines.delay(5_000); value = System.currentTimeMillis() / 1000 }
    }
    val steps = remember(trip, uk.noammm.kav.WalkRecal.version) { buildSteps(trip, journey.fromLabel, journey.toLabel) }
    val index = model.journeyStep.coerceIn(0, steps.lastIndex)
    val fix = model.fix
    return remember(journey, steps, index, fix, now) {
        val t = tripTimes(steps, index, journey, fix, now)
        TripTimes(t.offs.mapKeys { (i, _) -> (steps[i] as Step.Ride).legIndex }, t.arrive, t.live)
    }
}

/** "Arrive at 15:01 (planned 16:32)": as the trip is going, and what the plan said when that's different. */
private fun arriveLine(trip: Moovit.Itinerary, times: TripTimes?): String {
    val plan = hm.format(Date(trip.arr * 1000))
    val at = times?.let { hm.format(Date(it.arrive * 1000)) } ?: plan
    return T("Arrive at $at", "הגעה ב-$at") + if (at != plan) " (${plannedTime(trip.arr)})" else ""
}

/** A time on the plan: [tag] under it says it's only planned, or what was planned when [live] moved it. */
private class PlanTime(val text: String, val live: Boolean = false, val tag: String? = null)

/** [running]: the trip is in progress, so times that are only the plan's are marked. */
private fun planTime(planned: Long, off: GetOff?, running: Boolean): PlanTime {
    val plan = hm.format(Date(planned * 1000))
    if (off == null || off.timetable) return PlanTime(
        off?.let { hm.format(Date(it.at * 1000)) } ?: plan, tag = T("planned", "מתוכנן").takeIf { running })
    val at = hm.format(Date(off.at * 1000))
    return PlanTime((if (off.rough) "~" else "") + at, live = !off.rough, tag = plannedTime(planned).takeIf { at != plan })
}

@Composable
private fun TripDetailBody(
    trip: Moovit.Itinerary,
    r: Moovit.Resolved,
    times: TripTimes?,
    fromLabel: String,
    toLabel: String,
    onBack: () -> Unit,
    onTrack: (Moovit.Leg, Int) -> Unit,
    onStart: () -> Unit,
    onShift: ((Int) -> Unit)? = null,
    shifting: Boolean = false,
    active: Boolean = false,
) {
    val taxiOnly = trip.legs.any { it.kind == Moovit.LegKind.TAXI } &&
        trip.legs.none { it.kind == Moovit.LegKind.RIDE }
    if (Mv.on) return MvTripDetail(trip, r, times, fromLabel, toLabel, onBack, onTrack, onStart, onShift, shifting, active, taxiOnly)

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(K.gap3).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BackButton(onBack)
            Spacer(Modifier.width(K.gap3))
            Sig(T("Your", "הנסיעה"), T("trip", "שלכם"), Modifier.weight(1f))
            val ctx = androidx.compose.ui.platform.LocalContext.current
            ShareButton { shareTrip(ctx, trip, fromLabel, toLabel) }
            if (!taxiOnly) {
                Spacer(Modifier.width(K.gap2))
                RerouteToggle(dest = trip.legs.lastOrNull { it.shape.isNotEmpty() }?.shape?.lastOrNull())
                Spacer(Modifier.width(K.gap2))
                StartButton(resume = active, onClick = onStart)
            }
        }

        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(bottom = LocalBottomBarInset.current)) {
            RouteMap(trip, r, modifier = Modifier.padding(horizontal = K.gap3, vertical = K.gap2))
            Summary(trip, r, times)
            if (onShift != null) Row(
                Modifier.fillMaxWidth().padding(horizontal = K.gap3, vertical = K.gap2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ShiftButton(T("‹ Earlier", "› מוקדם יותר")) { onShift(-1) }
                Spacer(Modifier.weight(1f))
                Text(
                    if (shifting) T("Searching…", "מחפשים…")
                    else hm.format(Date(trip.dep * 1000)) + " – " + hm.format(Date(trip.arr * 1000)),
                    fontSize = 13.sp, color = K.dim,
                )
                Spacer(Modifier.weight(1f))
                ShiftButton(T("Later ›", "מאוחר יותר ‹")) { onShift(1) }
            }
            Spacer(Modifier.height(K.gap3))
            Timeline(trip, r, times, fromLabel, toLabel, onTrack)
            Spacer(Modifier.height(K.gap8))
        }
    }
}

/**
 * Moovit's route page: charcoal bar, the map, the summary and the step list, with Start and
 * Share as pills along the bottom.
 */
@Composable
private fun MvTripDetail(
    trip: Moovit.Itinerary,
    r: Moovit.Resolved,
    times: TripTimes?,
    fromLabel: String,
    toLabel: String,
    onBack: () -> Unit,
    onTrack: (Moovit.Leg, Int) -> Unit,
    onStart: () -> Unit,
    onShift: ((Int) -> Unit)?,
    shifting: Boolean,
    active: Boolean,
    taxiOnly: Boolean,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(Modifier.fillMaxSize().background(K.bg)) {
        MvTopBar(T("Route details", "פרטי המסלול"), onBack) {
            if (!taxiOnly) RerouteToggle(dest = trip.legs.lastOrNull { it.shape.isNotEmpty() }?.shape?.lastOrNull())
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            RouteMap(trip, r, modifier = Modifier)
            Summary(trip, r, times)
            if (onShift != null) Row(
                Modifier.fillMaxWidth().background(K.surface1).padding(horizontal = K.gap3, vertical = K.gap2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ShiftButton(T("‹ Earlier", "› מוקדם יותר")) { onShift(-1) }
                Spacer(Modifier.weight(1f))
                Text(
                    if (shifting) T("Searching…", "מחפשים…")
                    else hm.format(Date(trip.dep * 1000)) + " – " + hm.format(Date(trip.arr * 1000)),
                    fontSize = 13.sp, color = K.dim,
                )
                Spacer(Modifier.weight(1f))
                ShiftButton(T("Later ›", "מאוחר יותר ‹")) { onShift(1) }
            }
            Spacer(Modifier.height(K.gap3))
            Timeline(trip, r, times, fromLabel, toLabel, onTrack)
            Spacer(Modifier.height(K.gap5))
        }
        Column(Modifier.fillMaxWidth().background(K.surface1).padding(bottom = LocalBottomBarInset.current)) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(K.border))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = K.gap3, vertical = K.gap2),
                horizontalArrangement = Arrangement.spacedBy(K.gap2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!taxiOnly) StartButton(resume = active, onClick = onStart)
                MvPill(T("Share", "שיתוף"), Mv.blue, filled = false, icon = { tint -> MvShareGlyph(tint) }) {
                    shareTrip(ctx, trip, fromLabel, toLabel)
                }
            }
        }
    }
}

@Composable
private fun Summary(trip: Moovit.Itinerary, r: Moovit.Resolved, times: TripTimes?) {
    if (Mv.on) return Column(Modifier.fillMaxWidth().background(K.surface1).padding(K.gap4)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(dur((trip.arr - trip.dep).toInt()), fontSize = 24.sp, fontWeight = FontWeight.Bold, color = K.text)
            Spacer(Modifier.width(K.gap2))
            Text(
                arriveLine(trip, times) +
                    (if (trip.fare >= 0) " • " + "%s%.2f".format(trip.currency, trip.fare / 100.0) else ""),
                fontSize = 14.sp, color = K.dim, modifier = Modifier.padding(bottom = 3.dp),
            )
        }
        Spacer(Modifier.height(K.gap1))
        WalkLine(trip.legs, 14.sp)
        Spacer(Modifier.height(K.gap3))
        Box(
            Modifier.clip(RoundedCornerShape(6.dp)).background(K.surface1)
                .border(1.dp, K.border, RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 8.dp),
        ) { TripStrip(trip, r) }
        val chips = ArrayList<String>()
        if (trip.accessible) chips.add(T("Step-free", "נגיש"))
        if (Shown.co2 && trip.co2g >= 0) chips.add(co2(trip.co2g))
        trip.tags.forEach { chips.add(it) }
        if (chips.isNotEmpty()) {
            Spacer(Modifier.height(K.gap2))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                chips.forEach { c ->
                    Text(
                        c, fontSize = 13.sp, color = Color(0xFF8E3A97),
                        modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(Color(0x1F8E3A97))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = K.gap3)
            .glassSurface(K.rCard).padding(K.gap4),
    ) {
        Text(
            dur((trip.arr - trip.dep).toInt()), fontSize = 24.sp,
            fontWeight = FontWeight.SemiBold, color = K.text,
        )
        Spacer(Modifier.height(K.gap1))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(K.gap3), verticalArrangement = Arrangement.spacedBy(K.gap1)) {
            Text(arriveLine(trip, times), fontSize = 14.sp, color = K.muted)
            if (trip.fare >= 0) {
                Text("%s%.2f".format(trip.currency, trip.fare / 100.0), fontSize = 14.sp, color = K.muted)
            }
        }
        Spacer(Modifier.height(K.gap1))
        WalkLine(trip.legs, 14.sp)
        Spacer(Modifier.height(K.gap3))
        TripStrip(trip, r)
        val chips = ArrayList<String>()
        if (trip.accessible) chips.add(T("Step-free", "נגיש"))
        if (Shown.co2 && trip.co2g >= 0) chips.add(co2(trip.co2g))
        trip.tags.forEach { chips.add(it) }
        if (chips.isNotEmpty()) {
            Spacer(Modifier.height(K.gap2))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                chips.forEach { c ->
                    Text(
                        c, fontSize = 14.sp, color = K.muted,
                        modifier = Modifier.panel(999.dp)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}

private fun depNote(deps: List<Moovit.Departure>): String? {
    val d = deps.firstOrNull() ?: return null
    val state = when (d.state) {
        Moovit.TimeState.CANCELED -> T("Canceled for this station", "מבוטל לתחנה זו")
        Moovit.TimeState.FREQUENCY -> null
        Moovit.TimeState.OUT_OF_SHAPE -> T("Deviated from route", "סוטה מהמסלול")
        Moovit.TimeState.REAL_TIME -> null
        Moovit.TimeState.REAL_TIME_HIGH -> T("Arrival time is accurate", "זמן ההגעה מדויק")
        Moovit.TimeState.REAL_TIME_MEDIUM -> T("Arrival time is fairly accurate", "זמן ההגעה מדויק למדי")
        Moovit.TimeState.REAL_TIME_LOW -> T("Arrival time may not be accurate", "ייתכן שזמן ההגעה אינו מדויק")
        Moovit.TimeState.REAL_TIME_DROPPED -> T("Real-Time unavailable", "אין מידע בזמן אמת")
        Moovit.TimeState.STATISTICAL -> T("Based on previous arrivals", "מבוסס על הגעות קודמות")
        Moovit.TimeState.STATIC -> T("Scheduled time", "לפי לוח זמנים")
        Moovit.TimeState.ESTIMATED -> T("Estimated from the bus's position", "הערכה לפי מיקום האוטובוס")
    }
    val alert = when {
        d.alert == 4 -> T("Service alert on this line", "התרעת שירות בקו זה")
        d.alert == 3 -> T("Service change on this line", "שינוי שירות בקו זה")
        d.status == 2 -> T("Running late", "באיחור")
        d.status == 4 -> T("Running ahead of schedule", "מקדים את הלוח")
        else -> null
    }
    return listOfNotNull(state, alert).joinToString(" · ").ifBlank { null }
}

fun co2(g: Int): String = if (g < 1000) T("$g g CO2e", "$g גרם CO2e") else T("%.2f kg CO2e", "%.2f ק\"ג CO2e").format(g / 1000.0)

@Composable
private fun TripStrip(trip: Moovit.Itinerary, r: Moovit.Resolved) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        var first = true
        var walking = false
        for (l in trip.legs) {
            if (l.kind == Moovit.LegKind.WALK && (l.pathway || walking)) continue
            val glyph: @Composable () -> Unit = when (l.kind) {
                Moovit.LegKind.WALK -> { { WalkGlyph(K.muted, 16.dp) } }
                Moovit.LegKind.TAXI -> { { ModeGlyph(Mode.TAXI, K.muted, 17.dp) } }
                Moovit.LegKind.RIDE -> { { RouteChoices(l, r) } }
                else -> continue
            }
            if (!first) Text(T.onward, fontSize = 13.sp, color = K.surface4)
            first = false
            walking = l.kind == Moovit.LegKind.WALK
            glyph()
        }
    }
}

@Composable
private fun Timeline(
    trip: Moovit.Itinerary,
    r: Moovit.Resolved,
    times: TripTimes?,
    fromLabel: String,
    toLabel: String,
    onTrack: (Moovit.Leg, Int) -> Unit,
) {
    val shaped = trip.legs.filter { it.shape.size >= 2 && it.kind != Moovit.LegKind.WALK }
    val tints = routeTints(shaped, r)
    fun tintOf(l: Moovit.Leg) = tints.getOrNull(shaped.indexOf(l)) ?: K.route
    val walk = Seg(K.dim, walk = true)
    val lastRide = trip.legs.lastOrNull { it.kind == Moovit.LegKind.RIDE }
    fun nextFromSameStop(i: Int): Int {
        var j = i + 1
        while (j < trip.legs.size) {
            val l = trip.legs[j]
            when {
                l.kind == Moovit.LegKind.RIDE -> return if (l.fromStop > 0 && l.fromStop == trip.legs[i].toStop) j else -1
                l.kind == Moovit.LegKind.WAIT -> j++
                l.kind == Moovit.LegKind.WALK && (l.pathway || (l.minutes < 1 && l.meters <= 30)) -> j++
                else -> return -1
            }
        }
        return -1
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = K.gap3)
            .panel(K.rCard).padding(vertical = K.gap2),
    ) {
        Rail(Mark.START, null, walk) {
            Endpoint(fromLabel, hm.format(Date(trip.dep * 1000)), T("Leave at", "יציאה בשעה"))
        }
        var boarded = -1
        trip.legs.forEachIndexed { i, l ->
            when (l.kind) {
                Moovit.LegKind.WALK -> {
                    val prev = trip.legs.getOrNull(i - 1)
                    if (prev?.kind != Moovit.LegKind.WALK) {
                        var mins = 0; var metres = 0; var j = i
                        while (j < trip.legs.size && trip.legs[j].kind == Moovit.LegKind.WALK) {
                            mins += trip.legs[j].minutes; metres += trip.legs[j].meters; j++
                        }
                        if (mins >= 1 || metres > 30) Rail(Mark.NONE, walk, walk) {
                            Step(walkLabel(metres, mins), null) { WalkGlyph(K.dim, 15.dp) }
                        }
                    }
                }
                Moovit.LegKind.TAXI -> Rail(Mark.NONE, Seg(K.muted), Seg(K.muted)) {
                    Step(T("Gett · ${l.minutes} min", "Gett · ${l.minutes} דק׳"), null) { ModeGlyph(Mode.TAXI, K.muted, 15.dp) }
                    Spacer(Modifier.height(K.gap2))
                    GettButton(l)
                }
                Moovit.LegKind.BIKE -> Rail(Mark.NONE, Seg(K.muted), Seg(K.muted)) {
                    Step(T("Cycle ${l.minutes} min", "אופניים ${l.minutes} דק׳"), null)
                }
                Moovit.LegKind.RIDE -> {
                    val wait = trip.legs.getOrNull(i - 1)?.takeIf { w -> w.kind == Moovit.LegKind.WAIT }
                    val tint = tintOf(l)
                    val ride = Seg(tint)
                    val mode = legMode(l, r)
                    if (boarded != i) {
                        val board = r.stop(l.fromStop)
                        Rail(Mark.STOP, walk, ride, tint) {
                            StopRowDetail(
                                board?.name ?: T("Board here", "עלייה כאן"), board?.code,
                                planTime(l.dep, null, times != null), mode,
                                platform = r.platform(l, wait),
                                stopId = l.fromStop,
                            )
                            Spacer(Modifier.height(K.gap2))
                            BoardCard(l, wait, r, onTrack)
                        }
                    }
                    Rail(Mark.NONE, ride, ride) {
                        Step(rideLabel(l), if (l.fare >= 0) "%s%.2f".format(l.currency, l.fare / 100.0) else null) {
                            ModeGlyph(mode, tint, 15.dp)
                        }
                    }
                    val alight = r.stop(l.toStop)
                    val n = nextFromSameStop(i)
                    if (n >= 0) {
                        val next = trip.legs[n]
                        val nextWait = trip.legs.getOrNull(n - 1)?.takeIf { w -> w.kind == Moovit.LegKind.WAIT }
                        Rail(Mark.STOP, ride, Seg(tintOf(next)), tintOf(next)) {
                            StopRowDetail(
                                alight?.name ?: T("Change here", "החלפה כאן"), alight?.code,
                                planTime(next.dep, null, times != null), legMode(next, r),
                                platform = r.platform(next, nextWait),
                                stopId = l.toStop,
                                note = planTime(l.arr, times?.offs?.get(i), times != null).let { t ->
                                    T("Change here · you arrive ${t.text}", "החלפה כאן · מגיעים ב-${t.text}") + (t.tag?.let { " ($it)" } ?: "")
                                },
                            )
                            Spacer(Modifier.height(K.gap2))
                            BoardCard(next, nextWait, r, onTrack)
                        }
                        boarded = n
                    } else {
                        Rail(Mark.STOP, ride, walk, tint) {
                            StopRowDetail(
                                alight?.name ?: T("Get off here", "ירידה כאן"), alight?.code,
                                planTime(l.arr, times?.offs?.get(i), times != null), mode,
                                stopId = if (l === lastRide) l.toStop else -1,
                            )
                        }
                    }
                }
                else -> {}
            }
        }
        Rail(Mark.END, walk, null) {
            val t = planTime(trip.arr, times?.let { GetOff(it.arrive, timetable = !it.live, rough = false) }, times != null)
            Endpoint(toLabel, t.text, T("Arrive", "הגעה"), t.live, t.tag)
        }
    }
}

private fun walkLabel(metres: Int, mins: Int): String {
    val d = if (metres > 0) distanceLabel(metres.toDouble()) else null
    val m = if (mins >= 1) T("$mins min", "$mins דק׳") else null
    val walk = T("Walk", "הליכה")
    return listOfNotNull(walk, d, m).let {
        if (it.size == 3) "$walk ${it[1]} · ${it[2]}" else it.joinToString(" ")
    }
}

private fun rideLabel(l: Moovit.Leg): String {
    val n = (l.stops.size - 1).coerceAtLeast(0)
    val stops = if (n == 1) T("1 stop", "תחנה 1") else T("$n stops", "$n תחנות")
    return if (n > 0) T("Ride $stops · ${l.minutes} min", "נסיעה $stops · ${l.minutes} דק׳")
        else T("Ride ${l.minutes} min", "נסיעה ${l.minutes} דק׳")
}

private class Seg(val tint: Color, val walk: Boolean = false)

private enum class Mark { START, END, STOP, NONE }

@Composable
private fun Rail(
    mark: Mark,
    above: Seg?,
    below: Seg?,
    tint: Color = K.text,
    content: @Composable ColumnScope.() -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Canvas(Modifier.width(44.dp).fillMaxHeight()) {
            val x = size.width * .5f
            val nodeY = 21.dp.toPx().coerceAtMost(size.height * .5f)
            val ring = 7.dp.toPx()
            fun stretch(s: Seg?, from: Float, to: Float) {
                if (s == null || to <= from) return
                if (!s.walk) {
                    drawLine(s.tint, Offset(x, from), Offset(x, to), 5.dp.toPx(), StrokeCap.Butt)
                    return
                }
                val step = 6.dp.toPx()
                var y = from + step / 2
                while (y < to) { drawCircle(s.tint, 1.7.dp.toPx(), Offset(x, y)); y += step }
            }
            val gap = if (mark == Mark.NONE) 0f else ring
            stretch(above, 0f, nodeY - gap)
            stretch(below, nodeY + gap, size.height)
            val at = Offset(x, nodeY)
            when (mark) {
                Mark.START -> drawCircle(K.text, ring - 1.5.dp.toPx(), at, style = Stroke(2.5.dp.toPx()))
                Mark.END -> drawCircle(K.text, ring - 1.dp.toPx(), at)
                Mark.STOP -> drawCircle(tint, ring - 1.5.dp.toPx(), at, style = Stroke(3.dp.toPx()))
                Mark.NONE -> {}
            }
        }
        Column(
            Modifier.weight(1f).padding(end = K.gap4, top = K.gap2, bottom = K.gap2),
            content = content,
        )
    }
}

@Composable
private fun Endpoint(label: String, time: String, when_: String, live: Boolean = false, tag: String? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            label, fontSize = 15.sp, color = K.text, modifier = Modifier.weight(1f),
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(K.gap2))
        Column(horizontalAlignment = Alignment.End) {
            Text(time, fontSize = 14.sp, color = if (live) K.live else K.text)
            Text(when_, fontSize = 14.sp, color = K.dim)
            if (tag != null) Text(tag, fontSize = 12.sp, color = K.dim)
        }
    }
}

internal fun legMode(ride: Moovit.Leg, r: Moovit.Resolved): Mode =
    modeOf(r.routeType(r.line(ride.lineId)?.agencyId ?: -1))

@Composable
private fun StopRowDetail(
    name: String,
    code: String?,
    time: PlanTime,
    mode: Mode? = null,
    platform: String = "",
    stopId: Int = -1,
    note: String? = null,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        if (mode != null || stopId > 0) {
            StopGlyphOrPhoto(stopId, mode)
            Spacer(Modifier.width(K.gap2))
        }
        Column(Modifier.weight(1f)) {
            Text(name, fontSize = 15.sp, color = K.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!code.isNullOrBlank()) Text(T("Stop $code", "תחנה $code"), fontSize = 14.sp, color = K.dim)
            if (note != null) Text(note, fontSize = 13.sp, color = K.muted)
            if (platform.isNotBlank()) {
                Spacer(Modifier.height(K.gap1))
                PlatformTag(platform)
            }
        }
        Spacer(Modifier.width(K.gap2))
        Column(horizontalAlignment = Alignment.End) {
            Text(time.text, fontSize = 14.sp, color = if (time.live) K.live else K.text)
            if (time.tag != null) Text(time.tag, fontSize = 12.sp, color = K.dim)
        }
    }
}

@Composable
private fun Step(label: String, trailing: String?, glyph: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (glyph != null) { glyph(); Spacer(Modifier.width(K.gap2)) }
        Text(label, fontSize = 14.sp, color = K.muted, modifier = Modifier.weight(1f))
        if (trailing != null) Text(
            trailing, fontSize = 14.sp, color = K.muted,
            modifier = Modifier.panel(999.dp)
                .padding(horizontal = 9.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun BoardCard(
    ride: Moovit.Leg,
    wait: Moovit.Leg?,
    r: Moovit.Resolved,
    onTrack: (Moovit.Leg, Int) -> Unit,
) {
    val options = Moovit.boardingOptions(ride, wait)
    Column(Modifier.fillMaxWidth()) {
        if (options.size > 1) Text(T("Take one of these lines", "בחרו אחד מהקווים האלה"), fontSize = 14.sp, color = K.dim)
        soonestFirst(options, r, System.currentTimeMillis() / 1000).forEachIndexed { at, (_, o) ->
            val (option, boarding) = o
            if (at > 0) Box(Modifier.fillMaxWidth().padding(vertical = K.gap2).height(1.dp).background(K.border))
            BoardOption(option, boarding, r, onTrack, showPlatform = options.size > 1)
        }
    }
}

@Composable
private fun BoardOption(
    ride: Moovit.Leg,
    wait: Moovit.Leg?,
    r: Moovit.Resolved,
    onTrack: (Moovit.Leg, Int) -> Unit,
    showPlatform: Boolean = false,
) {
    val info = r.line(ride.lineId)
    val agency = info?.agencyId ?: -1
    val rt = if (info != null) r.routeType(agency) else 3
    val plate = plateFor(rt, agency)
    val now = System.currentTimeMillis() / 1000
    Column(Modifier.fillMaxWidth().padding(vertical = K.gap2)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (Mv.on) MvBadge(
                rt, agency, ride.shortName.ifBlank { null } ?: info?.number?.ifBlank { null } ?: "#${ride.lineId}",
                mvLineColour(rt, agency, r.agencyName(agency)), big = true,
            ) else
            Row(
                Modifier.clip(RoundedCornerShape(10.dp)).background(plate?.fill ?: K.surface2)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AgencyMark(rt, agency, plate?.ink ?: K.muted, 15.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    ride.shortName.ifBlank { null } ?: info?.number?.ifBlank { null } ?: "#${ride.lineId}",
                    fontSize = 15.sp, color = plate?.ink ?: K.text, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 120.dp),
                )
            }
            Spacer(Modifier.width(K.gap3))
            Column(Modifier.weight(1f)) {
                Text(
                    r.destination(ride)?.let { T("to $it", "לכיוון $it") } ?: "",
                    fontSize = 14.sp, color = K.muted, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                r.agencyName(agency)?.let {
                    Text(it, fontSize = 12.sp, color = K.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (showPlatform) {
                val platform = r.platform(ride, wait)
                if (platform.isNotBlank()) {
                    Spacer(Modifier.width(K.gap2))
                    PlatformTag(platform)
                }
            }
        }
        // The same rule as the route cards: timetable times only when nothing is still ahead.
        val past = r.gone(ride) && r.departures(ride, wait).none { it.timeUtc >= now - 60 }
        if (past) {
            // Searched "Earlier": this bus has already gone, so its timetable times.
            val hm = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
            val times = r.departures(ride, wait).map { it.timeUtc }.filter { it > 0 }.distinct().sorted().take(3)
                .ifEmpty { listOf(ride.dep) }
            Spacer(Modifier.height(K.gap2))
            Text(T("Planned departures", "יציאות מתוכננות"), fontSize = 14.sp, color = K.dim)
            Spacer(Modifier.height(K.gap1))
            Text(times.joinToString("  ·  ") { hm.format(java.util.Date(it * 1000)) }, fontSize = 16.sp, color = K.text)
        }
        val deps = if (past) emptyList() else r.departures(ride, wait).filter { it.timeUtc >= now - 60 }.take(3)
        if (deps.isNotEmpty()) {
            Spacer(Modifier.height(K.gap2))
            Text(T("Departures", "יציאות"), fontSize = 14.sp, color = K.dim)
            Spacer(Modifier.height(K.gap1))
            DepartureTimes(deps, now)
            depNote(deps)?.let {
                Text(it, fontSize = 14.sp, color = K.dim, modifier = Modifier.padding(top = K.gap1))
            }
        }
        wait?.let { AlertRow(it.alertCategory, it.alertText, r.line(ride.lineId)?.groupId ?: 0) }
        val live = r.arrival(ride)?.hasLocation == true
        Spacer(Modifier.height(K.gap2))
        LiveLocationButton(live) { onTrack(ride, ride.fromStop) }
    }
}
