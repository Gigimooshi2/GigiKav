@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package uk.noammm.kav.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocalParking
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DirectionsBus
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import uk.noammm.kav.KavModel
import uk.noammm.kav.data.Moovit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val hm = SimpleDateFormat("HH:mm", Locale.US)

internal sealed class Step {
    abstract val focus: List<Pair<Double, Double>>

    class Start(val label: String, val time: Long, override val focus: List<Pair<Double, Double>>) : Step()
    class Walk(
        val leg: Moovit.Leg, val toStop: Int, val toRide: Moovit.Leg?,
        override val focus: List<Pair<Double, Double>>,
        /** Where this walk comes out of a station / goes into one (the station door), if it does. */
        val exitAt: Pair<Double, Double>? = null,
        val enterAt: Pair<Double, Double>? = null,
    ) : Step()
    class Wait(
        val ride: Moovit.Leg, val wait: Moovit.Leg?, val legIndex: Int,
        override val focus: List<Pair<Double, Double>>,
    ) : Step()
    class Ride(
        val ride: Moovit.Leg, val wait: Moovit.Leg?, val legIndex: Int,
        override val focus: List<Pair<Double, Double>>,
    ) : Step()
    class Taxi(val leg: Moovit.Leg, override val focus: List<Pair<Double, Double>>) : Step()
    class Cycle(
        val leg: Moovit.Leg, override val focus: List<Pair<Double, Double>>,
        val dest: Pair<Double, Double>? = null,
    ) : Step()
    class Arrive(val label: String, val time: Long, override val focus: List<Pair<Double, Double>>) : Step()
}

internal fun buildSteps(trip: Moovit.Itinerary, fromLabel: String, toLabel: String): List<Step> {
    // The trip's legs, with a walk you strayed from as recalculated from where you were (WalkRecal).
    val all = uk.noammm.kav.WalkRecal.legs(trip)
    val whole = all.flatMap { it.shape }
    val out = ArrayList<Step>()
    out.add(Step.Start(fromLabel, trip.dep, all.firstOrNull { it.shape.isNotEmpty() }?.shape ?: whole))

    all.forEachIndexed { i, l ->
        when (l.kind) {
            Moovit.LegKind.WALK -> {
                val prev = all.getOrNull(i - 1)
                if (prev?.kind == Moovit.LegKind.WALK) return@forEachIndexed
                var mins = 0; var metres = 0; var j = i
                while (j < all.size && all[j].kind == Moovit.LegKind.WALK) {
                    mins += all[j].minutes; metres += all[j].meters; j++
                }
                if (mins < 1 && metres <= 30) return@forEachIndexed
                val merged = Moovit.Leg(
                    Moovit.LegKind.WALK, dep = l.dep, arr = all[j - 1].arr,
                    fromStop = l.fromStop, toStop = all[j - 1].toStop,
                    meters = metres, shape = all.subList(i, j).flatMap { it.shape },
                )
                val boards = all.drop(j).firstOrNull { it.kind != Moovit.LegKind.WAIT }
                    ?.takeIf { it.kind == Moovit.LegKind.RIDE }
                val range = all.subList(i, j)
                val exitAt = if (range.first().pathway) range.firstOrNull { !it.pathway }?.shape?.firstOrNull() else null
                val enterAt = if (range.last().pathway) range.lastOrNull { !it.pathway }?.shape?.lastOrNull() else null
                out.add(Step.Walk(merged, merged.toStop, boards, merged.shape.ifEmpty { whole }, exitAt, enterAt))
            }
            Moovit.LegKind.RIDE -> {
                val wait = all.getOrNull(i - 1)?.takeIf { it.kind == Moovit.LegKind.WAIT }
                out.add(Step.Wait(l, wait, i, l.shape.take(1).ifEmpty { whole }))
                out.add(Step.Ride(l, wait, i, l.shape.ifEmpty { whole }))
            }
            Moovit.LegKind.TAXI -> out.add(Step.Taxi(l, l.shape.ifEmpty {
                listOfNotNull(l.taxiPickup, l.taxiDropoff)
            }))
            Moovit.LegKind.BIKE -> out.add(Step.Cycle(
                l, l.shape.ifEmpty { whole },
                l.shape.lastOrNull()
                    ?: all.drop(i + 1).firstNotNullOfOrNull { it.shape.firstOrNull() }
                    ?: whole.lastOrNull(),
            ))
            else -> {}
        }
    }
    out.add(Step.Arrive(toLabel, trip.arr, all.lastOrNull { it.shape.isNotEmpty() }?.shape ?: whole))
    return out
}

internal fun boardingChoice(
    ride: Moovit.Leg,
    wait: Moovit.Leg?,
    pick: Int,
): Pair<Moovit.Leg, Moovit.Leg?> {
    val options = Moovit.boardingOptions(ride, wait)
    return options.getOrNull(pick) ?: options.first()
}

/**
 * The ways to board, soonest departure first (with each option's place in Moovit's list kept, since
 * that's what a choice is stored as).
 */
internal fun soonestFirst(
    options: List<Pair<Moovit.Leg, Moovit.Leg?>>, r: Moovit.Resolved, now: Long,
): List<IndexedValue<Pair<Moovit.Leg, Moovit.Leg?>>> = options.withIndex().sortedBy { (_, o) ->
    r.departures(o.first, o.second).filter { it.timeUtc >= now - 60 }.minOfOrNull { it.timeUtc } ?: Long.MAX_VALUE
}

internal fun chosenLegs(trip: Moovit.Itinerary, chosen: Map<Int, Int>): List<Moovit.Leg> {
    val legs = uk.noammm.kav.WalkRecal.legs(trip)
    return legs.mapIndexed { i, l ->
        if (l.kind != Moovit.LegKind.RIDE) l else boardingChoice(
            l, legs.getOrNull(i - 1)?.takeIf { it.kind == Moovit.LegKind.WAIT }, chosen[i] ?: 0,
        ).first
    }
}

@Composable
fun StartButton(resume: Boolean = false, onClick: () -> Unit) {
    if (Mv.on) return MvPill(
        if (resume) T("Resume", "המשך") else T("Start", "התחלה"), Mv.green,
        icon = { tint -> MvPlayGlyph(tint) }, onClick = onClick,
    )
    Row(
        Modifier.clip(RoundedCornerShape(999.dp)).background(K.live)
            .clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(13.dp)) {
            val w = size.width; val h = size.height
            drawPath(
                Path().apply {
                    moveTo(w * .18f, h * .12f); lineTo(w * .90f, h * .50f)
                    lineTo(w * .18f, h * .88f); close()
                },
                K.onAccent,
            )
        }
        Spacer(Modifier.width(9.dp))
        Text(if (resume) T("Resume", "המשך") else T("Start", "התחלה"), fontSize = 14.sp, color = K.onAccent, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun NavigateScreen(
    model: KavModel,
    trip: Moovit.Itinerary,
    r: Moovit.Resolved,
    fromLabel: String,
    toLabel: String,
    onStop: () -> Unit,
    onExit: () -> Unit = onStop,
    onPlan: () -> Unit = onExit,
) {
    val now by produceState(System.currentTimeMillis() / 1000) {
        while (true) { kotlinx.coroutines.delay(1000); value = System.currentTimeMillis() / 1000 }
    }
    val steps = remember(trip, fromLabel, toLabel, uk.noammm.kav.WalkRecal.version) { buildSteps(trip, fromLabel, toLabel) }
    val journey = model.activeJourney?.takeIf { it.trip === trip }
    val chosen: Map<Int, Int> = journey?.chosen ?: emptyMap()
    fun choose(leg: Int, option: Int) {
        model.activeJourney?.takeIf { it.trip === trip }?.let { model.activeJourney = it.copy(chosen = it.chosen + (leg to option)) }
    }
    val here = model.here
    val fix = model.fix
    val currentStep = model.journeyStep.coerceIn(0, steps.lastIndex)
    // The header and every card read the same times.
    val times = remember(journey, steps, currentStep, fix, now) { journey?.let { tripTimes(steps, currentStep, it, fix, now) } }
    val pager = rememberPagerState(initialPage = currentStep) { steps.size }
    LaunchedEffect(currentStep) { pager.animateScrollToPage(currentStep) }
    val following = pager.settledPage == currentStep ||
        pager.targetPage == currentStep ||
        (steps.getOrNull(currentStep) is Step.Start && pager.settledPage == currentStep + 1)
    val scope = rememberCoroutineScope()

    val liquid = rememberLiquidBackdrop()
    val bottomInset = LocalBottomBarInset.current
    if (Mv.on) {
        DisposableEffect(Unit) { Mv.statusBar = Mv.green; onDispose { Mv.statusBar = null } }
        return MvNavigate(
            model, trip, r, steps, journey, times, chosen, ::choose, now, currentStep, pager, following,
            onStop, onExit, onPlan, bottomInset,
        )
    }
    CompositionLocalProvider(LocalLiquidBackdrop provides liquid) {
        BoxWithConstraints(Modifier.fillMaxSize().background(K.bg)) {
            val contentHeight = (maxHeight - bottomInset).coerceAtLeast(0.dp)
            val compact = contentHeight < 480.dp
            val panelWidth = (maxWidth * .46f).coerceIn(240.dp, 340.dp).coerceAtMost(maxWidth * .60f)
            val cardHeight = (contentHeight * .30f).coerceIn(160.dp, 240.dp)
            NavigateMap(trip, r, steps.getOrNull(pager.settledPage), chosen, here, fix, model.heading, now,
                following = following,
                Modifier.fillMaxSize().glassBackdrop(liquid),
                contentPadding = if (compact) PaddingValues(top = 96.dp, end = panelWidth, bottom = bottomInset + 12.dp)
                    else PaddingValues(top = 138.dp, bottom = cardHeight + 88.dp + bottomInset))

            Column(Modifier.align(Alignment.TopStart)
                .then(if (compact) Modifier.width(maxWidth - panelWidth) else Modifier.fillMaxWidth())) {
                Row(
                    Modifier.fillMaxWidth().padding(K.gap3).glassSurface()
                        .padding(K.gap2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(48.dp).clip(RoundedCornerShape(24.dp))
                            .semantics { contentDescription = T("Back to the plan", "חזרה למסלול") }
                            .clickable(role = Role.Button, onClick = onExit),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(T.backward, fontSize = 28.sp, color = K.text)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(T("Your trip", "הנסיעה שלכם"), fontSize = 17.sp, color = K.text, fontWeight = FontWeight.SemiBold)
                        val arrive = times?.arrive ?: trip.arr
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${durUp((arrive - now).toInt().coerceAtLeast(0))} · ${hm.format(Date(arrive * 1000))}",
                                fontSize = 12.sp, color = K.muted, maxLines = 1)
                            // How much of what's left is on foot.
                            val walk = walkAhead(steps, model.journeyStep.coerceIn(0, steps.lastIndex), model.fix, now)
                            if (walk > 0) WalkAheadTag(walk, K.muted, 12.sp, FontWeight.Normal)
                        }
                    }
                    RerouteToggle(glass = false, dest = trip.legs.lastOrNull { it.shape.isNotEmpty() }?.shape?.lastOrNull())
                    Box(
                        Modifier.size(48.dp).clip(RoundedCornerShape(24.dp))
                            .semantics { contentDescription = T("Show trip plan", "הצגת המסלול") }
                            .clickable(role = Role.Button, onClick = onPlan),
                        contentAlignment = Alignment.Center,
                    ) {
                        PlanGlyph()
                    }
                }
                if (!compact) StepStrip(pager.currentPage, steps.size, currentStep) { target ->
                    scope.launch { pager.animateScrollToPage(target) }
                }
            }

            Column(
                if (compact) Modifier.align(Alignment.CenterEnd).width(panelWidth).fillMaxHeight()
                    .padding(top = K.gap3, bottom = bottomInset)
                else Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = bottomInset),
            ) {
                if (compact) {
                    StepStrip(pager.currentPage, steps.size, currentStep) { target ->
                        scope.launch { pager.animateScrollToPage(target) }
                    }
                    Spacer(Modifier.height(K.gap2))
                }
                RerouteBanner(Modifier.padding(bottom = K.gap2))
                val ceiling = with(LocalDensity.current) { cardHeight.roundToPx() }
                val pageHeights = remember(steps) { mutableStateMapOf<Int, Int>() }
                HorizontalPager(
                    state = pager,
                    modifier = if (compact) Modifier.weight(1f)
                        else Modifier.pageSized(pager, pageHeights, ceiling, bottom = true),
                    contentPadding = PaddingValues(horizontal = K.gap3),
                    pageSpacing = K.gap2,
                    verticalAlignment = Alignment.Bottom,
                    beyondViewportPageCount = 1,
                ) { page ->
                    Column(Modifier.fillMaxWidth().onSizeChanged { pageHeights[page] = it.height }.animateContentSize()) {
                        // GPS can't always tell where you are (underground rail, tunnels): looking at
                        // another step, one tap makes it the current one, and everything follows it.
                        if (page != currentStep && journey != null) Row(
                            Modifier.fillMaxWidth().padding(bottom = K.gap2),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Text(
                                T("I'm here", "אני כאן"), fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                color = K.onAccent,
                                modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(K.accent)
                                    .clickable(role = Role.Button) { model.journeyStep = page }
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                            )
                        }
                        StepCard(
                            steps[page], r, active = page == currentStep, now = now,
                            chosen = chosen, fix = fix,
                            onChoose = ::choose,
                            journey = journey, steps = steps, stepIndex = page, times = times,
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(K.gap3).glassSurface()
                        .padding(horizontal = K.gap3, vertical = K.gap2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(T("End trip", "סיום נסיעה"), fontSize = 14.sp, color = K.text,
                        modifier = Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(K.rControl))
                            .clickable(role = Role.Button, onClick = onStop)
                            .padding(horizontal = K.gap3, vertical = K.gap3))
                    Spacer(Modifier.weight(1f))
                    Text(T.ltr("${pager.currentPage + 1} / ${steps.size}"), fontSize = 12.sp, color = K.dim)
                }
            }
        }
    }
}

/**
 * Moovit's Live Directions: the green bar with arrival time and duration, the white step dots
 * under it, a dark banner with what to do now, the map, the step card with its grey or green
 * header, and the row of pills along the bottom.
 */
@Composable
private fun MvNavigate(
    model: KavModel,
    trip: Moovit.Itinerary,
    r: Moovit.Resolved,
    steps: List<Step>,
    journey: uk.noammm.kav.ActiveJourney?,
    times: TripTimes?,
    chosen: Map<Int, Int>,
    choose: (Int, Int) -> Unit,
    now: Long,
    currentStep: Int,
    pager: androidx.compose.foundation.pager.PagerState,
    following: Boolean,
    onStop: () -> Unit,
    onExit: () -> Unit,
    onPlan: () -> Unit,
    bottomInset: androidx.compose.ui.unit.Dp,
) {
    val scope = rememberCoroutineScope()
    val fix = model.fix
    BoxWithConstraints(Modifier.fillMaxSize().background(K.bg)) {
        val contentHeight = (maxHeight - bottomInset).coerceAtLeast(0.dp)
        val cardHeight = (contentHeight * .30f).coerceIn(150.dp, 240.dp)
        Column(Modifier.fillMaxSize()) {
            val arrive = times?.arrive ?: trip.arr
            // How much of what's left is on foot.
            val walk = walkAhead(steps, currentStep, fix, now)
            MvTopBar(
                T("Live Directions", "ניווט LIVE"), onBack = onExit, color = Mv.green, centred = true,
                subtitle = T.ltr("${hm.format(Date(arrive * 1000))} • ${durUp((arrive - now).toInt().coerceAtLeast(0))}"),
                subtitleExtra = if (walk > 0) { { WalkAheadTag(walk, Color.White, 15.sp, FontWeight.Bold) } } else null,
            ) {
                RerouteToggle(glass = false, dest = trip.legs.lastOrNull { it.shape.isNotEmpty() }?.shape?.lastOrNull())
                MvIconButton(T("Show trip plan", "הצגת המסלול"), onPlan) { PlanGlyph(Color.White) }
            }
            MvStepDots(pager.currentPage, steps.size, currentStep) { target ->
                scope.launch { pager.animateScrollToPage(target) }
            }
            if (journey != null) {
                val shown = pager.currentPage.coerceIn(0, steps.lastIndex)
                MvBanner(stepInstruction(steps[shown], journey, shown == steps.lastIndex - 1, now, fix, destinations = true).first)
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                NavigateMap(trip, r, steps.getOrNull(pager.settledPage), chosen, model.here, fix, model.heading, now,
                    following = following,
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 12.dp, bottom = cardHeight + 12.dp))
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                    RerouteBanner(Modifier.padding(bottom = K.gap2))
                    val ceiling = with(LocalDensity.current) { cardHeight.roundToPx() }
                    val pageHeights = remember(steps) { mutableStateMapOf<Int, Int>() }
                    HorizontalPager(
                        state = pager,
                        modifier = Modifier.pageSized(pager, pageHeights, ceiling, bottom = true),
                        contentPadding = PaddingValues(horizontal = K.gap3),
                        pageSpacing = K.gap2,
                        verticalAlignment = Alignment.Bottom,
                        beyondViewportPageCount = 1,
                    ) { page ->
                        Column(Modifier.fillMaxWidth().onSizeChanged { pageHeights[page] = it.height }.animateContentSize()) {
                            StepCard(steps[page], r, active = page == currentStep, now = now, chosen = chosen, fix = fix, onChoose = choose,
                                journey = journey, steps = steps, stepIndex = page, times = times)
                        }
                    }
                }
            }
            // Moovit's action row: Stop in red, then blue pills.
            Row(
                Modifier.fillMaxWidth().background(K.surface1).padding(bottom = bottomInset)
                    .padding(horizontal = K.gap3, vertical = K.gap2),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(K.gap2),
            ) {
                MvPill(T("End", "סיום"), Mv.red, icon = { tint -> MvStopGlyph(tint) }, onClick = onStop)
                // GPS can't always tell where you are (underground rail, tunnels): looking at another
                // step, one tap makes it the current one, and everything follows it.
                val page = pager.currentPage
                if (page != currentStep && journey != null) {
                    MvPill(T("I'm here", "אני כאן"), Mv.blue) { model.journeyStep = page }
                }
                Spacer(Modifier.weight(1f))
                Text(T.ltr("${pager.currentPage + 1} / ${steps.size}"), fontSize = 13.sp, color = K.dim)
            }
        }
    }
}

@Composable
private fun StepStrip(current: Int, count: Int, live: Int, goTo: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = K.gap3).glassSurface(24.dp)
            .height(48.dp).padding(horizontal = K.gap2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Arrow(back = true, enabled = current > 0) { goTo(current - 1) }
        Row(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (i in 0 until count) {
                val on = i == current
                Box(
                    Modifier.weight(1f).height(44.dp)
                        .semantics { contentDescription = T("Step ${i + 1} of $count", "שלב ${i + 1} מתוך $count"); selected = on }
                        .clickable(role = Role.Button) { goTo(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(if (on) 7.dp else 5.dp).clip(RoundedCornerShape(999.dp))
                        .background(if (i == live) K.accent else if (on) K.text else K.surface4))
                }
            }
        }
        Arrow(back = false, enabled = current < count - 1) { goTo(current + 1) }
    }
}

@Composable
private fun Arrow(back: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val tint = if (enabled) K.text else K.surface4
    Box(
        Modifier.size(44.dp).clip(RoundedCornerShape(999.dp))
            .semantics { contentDescription = if (back) T("Previous step", "שלב קודם") else T("Next step", "שלב הבא") }
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(14.dp)) {
            val w = size.width; val h = size.height
            val x1 = mirrorX(if (back) .64f else .38f)
            val x2 = mirrorX(if (back) .34f else .68f)
            drawLine(tint, Offset(w * x1, h * .18f), Offset(w * x2, h * .5f), w * .13f, StrokeCap.Round)
            drawLine(tint, Offset(w * x2, h * .5f), Offset(w * x1, h * .82f), w * .13f, StrokeCap.Round)
        }
    }
}

@Composable
internal fun StepCard(
    step: Step,
    r: Moovit.Resolved,
    active: Boolean,
    now: Long,
    chosen: Map<Int, Int> = emptyMap(),
    fix: Fix? = null,
    onChoose: (leg: Int, option: Int) -> Unit = { _, _ -> },
    journey: uk.noammm.kav.ActiveJourney? = null,
    steps: List<Step> = emptyList(),
    stepIndex: Int = -1,
    /** The trip in progress as it's really going (tripTimes): what the get-off and arrival times are read from. */
    times: TripTimes? = null,
) {
    when (step) {
        is Step.Start -> Card(T("Start from", "התחלה מ-"), active) {
            Text(step.label, fontSize = 15.sp, color = K.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(T("Leave at ${hm.format(Date(step.time * 1000))}", "יציאה בשעה ${hm.format(Date(step.time * 1000))}"), fontSize = 12.sp, color = K.dim)
        }

        is Step.Arrive -> Card(T("Arrive", "הגעה"), active) {
            Text(step.label, fontSize = 15.sp, color = K.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            // The header's arrival; the plan's own only until something is known, and called that.
            if (times?.live == true) Text(hm.format(Date(times.arrive * 1000)), fontSize = 12.sp, color = K.live)
            else Text(plannedTime(times?.arrive ?: step.time), fontSize = 12.sp, color = K.dim)
        }

        is Step.Walk -> {
            val stop = r.stop(step.toStop)
            // While this is the step you're on, count down from where you actually are.
            val (leftM, leftMin) = if (active) walkLeft(step.leg, fix, now) else step.leg.meters to step.leg.minutes
            Card(
                T("Walk $leftMin min to", "הליכה $leftMin דק׳ אל").takeIf { leftMin >= 1 } ?: T("Walk to", "הליכה אל"),
                active,
                trailing = if (leftM > 0) distanceLabel(leftM.toDouble()) else null,
            ) {
                // Which station door: out of the station you just rode to, or into the one you're heading for.
                val door = step.exitAt ?: step.enterAt
                val ctx = androidx.compose.ui.platform.LocalContext.current
                // No door from Moovit (often so on the light rail): the station's door this walk goes through.
                fun railish(ride: Moovit.Leg?) = ride != null && legMode(ride, r) in setOf(Mode.TRAM, Mode.SUBWAY, Mode.TRAIN)
                val prevRide = (steps.getOrNull(stepIndex - 1) as? Step.Ride)?.ride
                val along: Pair<Pair<Double, Double>, List<Pair<Double, Double>>>? = if (door != null || step.leg.shape.size < 2) null else when {
                    railish(prevRide) -> step.leg.shape.first() to step.leg.shape.take(12)
                    railish(step.toRide) -> step.leg.shape.last() to step.leg.shape.takeLast(12)
                    else -> null
                }
                if (along != null) LaunchedEffect(along) { uk.noammm.kav.data.StationDoors.lookupAlong(ctx, along.first, along.second) }
                val doorName = if (door != null) uk.noammm.kav.data.StationDoors.label(door)
                    else along?.let { uk.noammm.kav.data.StationDoors.names[uk.noammm.kav.data.StationDoors.alongKey(it.first, it.second)] }?.takeIf { it.isNotBlank() }
                val leaving = step.exitAt != null || (door == null && railish(prevRide))
                if (door != null) LaunchedEffect(door) { uk.noammm.kav.data.StationDoors.lookup(ctx, door) }
                if (doorName != null) {
                    doorName.let { name ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = K.gap2)) {
                            Icon(
                                if (leaving) Icons.AutoMirrored.Rounded.Logout else Icons.AutoMirrored.Rounded.Login,
                                null, tint = K.accent, modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(K.gap2))
                            Text(
                                (if (leaving) T("Leave the station by ", "צאו מהתחנה דרך ") else T("Enter the station by ", "היכנסו לתחנה דרך ")) + name,
                                fontSize = 14.sp, color = K.text, fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
                // The last walk ends at your destination, not a stop.
                val endName = stop?.name
                    ?: if (step.toRide == null) (steps.lastOrNull() as? Step.Arrive)?.label ?: T("your destination", "היעד שלכם")
                    else T("your stop", "התחנה שלכם")
                StopLine(
                    endName, stop?.code,
                    step.toRide?.let { legMode(it, r) },
                    platform = step.toRide?.let { r.platform(it) }.orEmpty(),
                    stopId = step.toStop,
                )
                // Walking to a stop: the bus you're going for and when it leaves, the same times the
                // waiting card shows, and when you'll be there to compare.
                (steps.getOrNull(stepIndex + 1) as? Step.Wait)?.let { w ->
                    val (ride, wait) = boardingChoice(w.ride, w.wait, chosen[w.legIndex] ?: 0)
                    Spacer(Modifier.height(K.gap2))
                    Box(Modifier.height(1.dp).fillMaxWidth().background(K.border))
                    Spacer(Modifier.height(K.gap2))
                    LineRow(ride, r)
                    Spacer(Modifier.height(K.gap2))
                    DepartureTimes(r.departures(ride, wait), now)
                    if (active && leftMin >= 1) Text(
                        T("You're at the stop in $leftMin min", "אתם בתחנה בעוד $leftMin דק׳"),
                        fontSize = 12.sp, color = K.dim, modifier = Modifier.padding(top = K.gap1),
                    )
                }
            }
        }

        is Step.Taxi -> Card(T("Take a taxi", "נסיעה במונית"), active, trailing = T("${step.leg.minutes} min", "${step.leg.minutes} דק׳")) {
            Text(T("Continue with Gett", "המשיכו עם Gett"), fontSize = 15.sp, color = K.text)
            Spacer(Modifier.height(K.gap2))
            GettButton(step.leg)
        }

        is Step.Cycle -> Card(T("Cycle ${step.leg.minutes} min", "אופניים ${step.leg.minutes} דק׳"), active) {
            Text(T("Follow the route to your next stop", "המשיכו במסלול אל התחנה הבאה"), fontSize = 15.sp, color = K.text)
            Spacer(Modifier.height(K.gap2))
            step.dest?.let { MapsRideButtons(it) } ?: GoogleMapsButton(null, MAPS_BICYCLE)
            // Where the bike or scooter can be left at the end (Lime's spots, Tel Aviv).
            ParkingNote(rememberRideParking(listOf(step.leg)))
        }

        is Step.Wait -> {
            val options = Moovit.boardingOptions(step.ride, step.wait)
            val pick = (chosen[step.legIndex] ?: 0).coerceIn(0, options.lastIndex)
            Card(if (options.size > 1) T("Select a line", "בחרו קו") else T("Wait for", "המתנה ל-"), active) {
                soonestFirst(options, r, now).forEachIndexed { at, (index, option) ->
                    val (ride, wait) = option
                    if (at > 0) Spacer(Modifier.height(K.gap2))
                    val picked = index == pick
                    Column(
                        Modifier.fillMaxWidth()
                            .then(
                                if (options.size > 1) Modifier
                                    .clip(RoundedCornerShape(K.rControl))
                                    .background(if (picked) K.plate else Color.Transparent)
                                    .border(
                                        1.dp,
                                        if (picked) K.borderStrong else K.border,
                                        RoundedCornerShape(K.rControl),
                                    )
                                    .semantics { selected = picked }
                                    .clickable(role = Role.RadioButton) {
                                        onChoose(step.legIndex, index)
                                    }
                                    .padding(K.gap2)
                                else Modifier,
                            ),
                    ) {
                        LineRow(ride, r)
                        // The bus you'd catch: the first of the times below, not necessarily the planned trip.
                        if (uk.noammm.kav.Beta.shipped(FLAG_BUS_STATUS)) busStatus(waitArrival(r, ride, waitDeparture(r, ride, wait, now)), now)?.let { st ->
                            Spacer(Modifier.height(K.gap2))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (st.state == BusState.LIVE || st.state == BusState.LIVE_AT_START) {
                                    LiveGlyph(st.tint, 13.dp); Spacer(Modifier.width(6.dp))
                                } else if (st.state == BusState.SCHEDULED) {
                                    ClockGlyph(st.tint, 13.dp); Spacer(Modifier.width(6.dp))
                                } else {
                                    WarnGlyph(st.tint, 13.dp); Spacer(Modifier.width(6.dp))
                                }
                                Text(st.label, fontSize = 14.sp, color = st.tint, fontWeight = FontWeight.Medium,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Spacer(Modifier.height(K.gap2))
                        val platform = r.platform(ride, wait)
                        if (platform.isNotBlank()) {
                            PlatformTag(platform)
                            Spacer(Modifier.height(K.gap2))
                        }
                        DepartureTimes(r.departures(ride, wait), now)
                        if (picked) LastBusLine(ride, wait, r, now)
                        wait?.let {
                            AlertRow(it.alertCategory, it.alertText, r.line(ride.lineId)?.groupId ?: 0)
                        }
                    }
                }
            }
        }

        is Step.Ride -> {
            val (ride, _) = boardingChoice(step.ride, step.wait, chosen[step.legIndex] ?: 0)
            val stops = ride.stops
            val names = r.stops + rememberStopNames(stops)
            val alight = r.stop(ride.toStop) ?: names[ride.toStop]
            // The bus you're on (it may not be the planned one).
            val arrival = (if (active) myBus(ride, fix, now, r) else null) ?: r.arrival(ride)
            // While you're on it, what's left: same estimate as the popup (GPS along the route, else the clock).
            val progress = if (active) stopsProgress(ride, names, arrival, fix, now) else -1f
            // Same count as the floating window (stopsLeft); before the ride, all of it.
            val stopsLeft = (if (active) stopsLeft(ride, names, r, fix, now) else null) ?: (stops.size - 1)
            // The same minutes as the floating window (rideMinsLeft); "~" when it's only the timetable.
            val (minLeft, rough) = if (!active) ride.minutes to false else rideMinsLeft(ride, fix, now, r)
            Card(
                // With the stop's name: the line comes right under it, so "Ride 12 stops to" was left hanging.
                (when {
                    stopsLeft > 1 -> T("Ride $stopsLeft stops to ", "נסיעה $stopsLeft תחנות אל ")
                    stopsLeft == 1 -> T("Ride 1 stop to ", "נסיעה תחנה אחת אל ")
                    else -> T("Ride to ", "נסיעה אל ")
                }) + (alight?.name ?: T("your stop", "התחנה שלכם")),
                active,
                trailing = if (minLeft < 0) "—" else (if (rough) "~" else "") + T("$minLeft min", "$minLeft דק׳"),
            ) {
                LineRow(ride, r)
                // Why the minutes carry a "~": Moovit has stopped timing this bus (it left its route).
                if (active && rideTimeStale(ride, fix, now, r)) {
                    Spacer(Modifier.height(K.gap1))
                    Text(T("No live time for this bus right now · estimated", "אין כרגע זמן חי לאוטובוס הזה · הזמן משוער"),
                        fontSize = 12.sp, color = K.problem)
                }
                Spacer(Modifier.height(K.gap2))
                StopLine(alight?.name ?: T("your stop", "התחנה שלכם"), alight?.code, legMode(ride, r), stopId = ride.toStop)
                if (stops.size > 1) {
                    Spacer(Modifier.height(K.gap2))
                    Box(Modifier.height(1.dp).fillMaxWidth().background(K.border))
                    Spacer(Modifier.height(K.gap2))
                    StopRail(stops, names, stopsProgress(ride, names, arrival, fix, now), times?.offs?.get(stepIndex), ride.arr)
                }
                if (active && journey != null && stepIndex >= 0 && (GetOffNearest.on || ChangeDestination.on)) {
                    RideActions(journey, steps, stepIndex, fix)
                }
            }
        }
    }
}

@Composable
private fun StopLine(name: String, code: String?, mode: Mode?, platform: String = "", stopId: Int = -1) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        if (mode != null || stopId > 0) {
            StopGlyphOrPhoto(stopId, mode)
            Spacer(Modifier.width(K.gap2))
        }
        Column(Modifier.weight(1f)) {
            Text(name, fontSize = 15.sp, color = K.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!code.isNullOrBlank()) Text(T("Stop ", "תחנה ") + code, fontSize = 12.sp, color = K.dim)
            if (platform.isNotBlank()) {
                Spacer(Modifier.height(K.gap1))
                PlatformTag(platform)
            }
        }
    }
}

@Composable
private fun PlanGlyph(tint: Color = K.text) {
    Canvas(Modifier.size(18.dp)) {
        val w = size.width; val h = size.height; val sw = w * .09f
        val x = w * .18f
        drawLine(tint, Offset(x, h * .18f), Offset(x, h * .82f), sw, StrokeCap.Round)
        listOf(.18f, .50f, .82f).forEach { y ->
            drawCircle(tint, w * .13f, Offset(x, h * y))
            drawLine(tint, Offset(w * .42f, h * y), Offset(w * .88f, h * y), sw, StrokeCap.Round)
        }
    }
}

/** [off]: when you get off, on a trip in progress; without it (or with nothing live) it's the [planned] time, and says so. */
@Composable
private fun StopRail(
    stops: List<Int>,
    names: Map<Int, Moovit.StopInfo>,
    progress: Float,
    off: GetOff?,
    planned: Long,
) {
    val centres = remember(stops) { mutableStateListOf<Float>().also { c -> repeat(stops.size) { c.add(Float.NaN) } } }
    val density = LocalDensity.current
    val cap = with(density) { 11.dp.toPx() }
    Box(Modifier.fillMaxWidth()) {
        Canvas(Modifier.matchParentSize()) {
            val x = if (layoutDirection == LayoutDirection.Rtl) size.width - 10.dp.toPx() else 10.dp.toPx()
            val wide = 3.dp.toPx()
            for (i in 0 until stops.lastIndex) {
                val y0 = centres.getOrElse(i) { Float.NaN }
                val y1 = centres.getOrElse(i + 1) { Float.NaN }
                if (y0.isNaN() || y1.isNaN() || y1 <= y0) continue
                val f = (progress - (i + 1)).coerceIn(0f, 1f)
                val split = y0 + (y1 - y0) * f
                if (f > 0f) drawLine(K.routeIdle, Offset(x, y0), Offset(x, split), wide)
                if (f < 1f) drawLine(K.route, Offset(x, split), Offset(x, y1), wide)
            }
            stops.forEachIndexed { i, _ ->
                val cy = centres.getOrElse(i) { Float.NaN }
                if (cy.isNaN()) return@forEachIndexed
                val done = progress >= i + 1
                val rad = if (i == 0 || i == stops.lastIndex) 5.dp.toPx() else 3.5.dp.toPx()
                drawCircle(K.bg, rad + 2.dp.toPx(), Offset(x, cy))
                if (done) drawCircle(K.routeIdle, rad, Offset(x, cy))
                else drawCircle(K.route, rad, Offset(x, cy), style = Stroke(2.dp.toPx()))
            }
        }
        Column(Modifier.fillMaxWidth()) {
            stops.forEachIndexed { i, id ->
                val last = i == stops.lastIndex
                val done = progress >= i + 1
                Row(
                    Modifier.fillMaxWidth().onGloballyPositioned {
                        centres[i] = it.positionInParent().y + cap.coerceAtMost(it.size.height * .5f)
                    },
                ) {
                    Spacer(Modifier.width(20.dp + K.gap2))
                    Text(
                        names[id]?.name ?: "#$id",
                        fontSize = 13.sp,
                        color = if (done) K.dim else K.text,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(vertical = 3.dp),
                    )
                    if (last) {
                        Spacer(Modifier.width(K.gap2))
                        if (off == null || off.timetable) Text(
                            plannedTime(off?.at ?: planned),
                            fontSize = 12.sp, color = K.dim, maxLines = 1, modifier = Modifier.padding(vertical = 3.dp),
                        ) else Text(
                            (if (off.rough) "~" else "") + hm.format(Date(off.at * 1000)),
                            fontSize = 13.sp, color = if (off.rough) K.text else K.live, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, modifier = Modifier.padding(vertical = 3.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LineRow(ride: Moovit.Leg, r: Moovit.Resolved) {
    val info = r.line(ride.lineId)
    val agency = info?.agencyId ?: -1
    val rt = if (info != null) r.routeType(agency) else 3
    val plate = plateFor(rt, agency)
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (Mv.on) MvBadge(
            rt, agency, ride.shortName.ifBlank { null } ?: info?.number?.ifBlank { null } ?: "#${ride.lineId}",
            mvLineColour(rt, agency, r.agencyName(agency)), big = true,
        ) else
        Column(
            Modifier.width(IntrinsicSize.Min).clip(RoundedCornerShape(7.dp)).background(plate?.fill ?: K.plate)
                .border(1.dp, plate?.edge ?: K.borderStrong, RoundedCornerShape(7.dp)),
        ) {
            Row(
                Modifier.padding(start = 6.dp, end = 8.dp, top = 3.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AgencyMark(rt, agency, plate?.ink ?: K.muted, 15.dp)
                Spacer(Modifier.width(5.dp))
                Text(
                    ride.shortName.ifBlank { null } ?: info?.number?.ifBlank { null } ?: "#${ride.lineId}",
                    fontSize = 16.sp, color = plate?.ink ?: K.text, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 120.dp),
                )
            }
        }
        Spacer(Modifier.width(K.gap3))
        Text(
            r.destination(ride)?.let { T("to $it", "לכיוון $it") } ?: "",
            fontSize = 13.sp, color = K.muted, maxLines = 2,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun Card(
    header: String,
    active: Boolean,
    trailing: String? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().glassSurface(K.rCard),
    ) {
        if (Mv.on) MvStepHeader(header, trailing, active) else
        Row(
            Modifier.fillMaxWidth().background(if (active) K.live.copy(alpha = .18f) else Color.Transparent)
                .padding(horizontal = K.gap3, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                header, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                color = if (active) K.live else K.text, modifier = Modifier.weight(1f),
            )
            if (trailing != null) Text(
                trailing, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                color = if (active) K.live else K.muted,
            )
        }
        // A long card stops scrolling at its ends instead of dragging the page.
        val scroll = rememberScrollState()
        val atEnds = remember(scroll) {
            object : NestedScrollConnection {
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
                    if (scroll.maxValue > 0) available.copy(x = 0f) else Offset.Zero
                override suspend fun onPostFling(consumed: Velocity, available: Velocity) =
                    if (scroll.maxValue > 0) available.copy(x = 0f) else Velocity.Zero
            }
        }
        Column(
            Modifier.fillMaxWidth()
                .weight(1f, fill = false).nestedScroll(atEnds).verticalScroll(scroll)
                .padding(K.gap3),
            content = body,
        )
    }
}

private const val CAMERA_FIX_S = 15 * 60L

private fun followFor(
    step: Step?, chosenRide: Moovit.Leg?, fix: Fix?, heading: Float?, now: Long,
    heldWalk: Boolean = false, compact: Boolean = false,
): Follow? {
    val recent = fix?.takeIf { now - it.at <= CAMERA_FIX_S }
    return when (step) {
        is Step.Walk -> {
            val at = recent ?: return null
            val path = step.leg.shape
            if (!onWalkNow(at.lat, at.lon, path, heldWalk)) return null
            val along = bearingAlong(at.lat, at.lon, path)
            Follow(at.lat, at.lon, heading ?: along ?: 0f, zoom = 19.1f)
        }
        is Step.Ride -> {
            val ride = chosenRide ?: return null
            val at = recent?.takeIf { it.isFresh(now) && it.aboard(ride.shape) } ?: return null
            Follow(at.lat, at.lon, bearingAlong(at.lat, at.lon, ride.shape) ?: heading ?: 0f,
                // The floating window is a few cm wide: further out, so there's more than one street in it.
                zoom = if (compact) 16f else 18.3f)
        }
        else -> null
    }
}

@Composable
internal fun NavigateMap(
    trip: Moovit.Itinerary,
    r: Moovit.Resolved,
    step: Step?,
    chosen: Map<Int, Int>,
    here: Pair<Double, Double>?,
    fix: Fix?,
    heading: Float?,
    now: Long,
    following: Boolean = true,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    /** The floating window: just the map, following you, no buttons or legend. */
    compact: Boolean = false,
) {
    val picked = chosenLegs(trip, chosen)
    val legs = picked.filter { it.shape.size >= 2 }
    if (legs.isEmpty()) return
    val rideLegs = picked.filter { it.kind == Moovit.LegKind.RIDE }
    val rideLegsShapes = legs.filter { it.kind != Moovit.LegKind.WALK }
    val tints = routeTints(rideLegsShapes, r)
    // The route's shape: from this trip's live record, else any bus of the same line heading the same
    // way (they share it). A ride already behind you has dropped off the live board.
    fun shapeIdOf(l: Moovit.Leg): Int =
        r.arrival(l)?.tripShapeId?.takeIf { it > 0 }
            ?: r.live[Moovit.ArrivalKey(l.toStop, l.tripId)]?.tripShapeId?.takeIf { it > 0 }
            ?: r.liveFor(l).firstOrNull { it.tripShapeId > 0 }?.tripShapeId
            ?: r.live.values.firstOrNull { it.tripId == l.tripId && it.tripShapeId > 0 }?.tripShapeId
            ?: r.live.values.firstOrNull { it.lineId == l.lineId && it.stopId == l.toStop && it.tripShapeId > 0 }?.tripShapeId
            ?: -1
    val fetched = rememberLineRoutes(rideLegs.map { shapeIdOf(it) })
    val lineRoutes = rideLegs
        .map { l ->
            val a = r.arrival(l)
            val route = lineRoute(a, r).ifEmpty { fetched[a?.tripShapeId ?: -1].orEmpty() }
            val off = l.shape.lastOrNull() ?: r.stop(l.toStop)?.point
            if (route.size < 2 || off == null) route
            else splitPath(route, off.first, off.second).first
        }
        .filter { it.size >= 2 }
    val chosenRide = when (step) {
        is Step.Wait -> boardingChoice(step.ride, step.wait, chosen[step.legIndex] ?: 0).first
        is Step.Ride -> boardingChoice(step.ride, step.wait, chosen[step.legIndex] ?: 0).first
        else -> null
    }
    // A bus you're on may have dropped off its boarding stop's board; its prediction at your
    // get-off stop still carries where it is.
    // On the ride step, follow the bus you're actually on (see myBus); otherwise the planned one.
    fun busOf(l: Moovit.Leg): Moovit.Arrival? {
        val riding = step is Step.Ride && l.tripId == chosenRide?.tripId
        val aboard = riding && fix?.let { it.isFresh(now) && it.aboard(l.shape) } == true
        val found = (if (riding) myBus(l, fix, now, r)?.takeIf { it.hasLocation } else null)
            // On a bus Kav can't match right now: show none rather than the planned trip, which
            // may be the next bus along, behind you (the marker jumped between the two).
            // Waiting: the bus you'd catch, the one the card's status describes, not just the planned trip.
            ?: (if (step is Step.Wait && l.tripId == chosenRide?.tripId)
                waitArrival(r, l, waitDeparture(r, l, step.wait, now))?.takeIf { it.hasLocation } else null)
            ?: (if (aboard) null else r.arrival(l)?.takeIf { it.hasLocation }
                ?: r.live[Moovit.ArrivalKey(l.toStop, l.tripId)]?.takeIf { it.hasLocation })
            ?: return null
        val b = BusEstimate.now(found, r, now)
        // On it: the bus is where you are, and your GPS is fresher than the bus's own report.
        val f = fix?.takeIf { BusEstimate.on && aboard }
        return if (f == null || metres(b.lat, b.lon, f.lat, f.lon) > 900) b
        else onRoute(f.lat to f.lon, l.shape).let { (la, lo) -> b.movedTo(la, lo) }
    }
    val vehicles = rideLegs.mapNotNull { busOf(it) }
    val vehicleModes = remember(rideLegs, r) {
        rideLegs.mapNotNull { leg ->
            r.arrival(leg)?.takeIf { it.hasLocation }
                ?.let { it.tripId to modeOf(r.routeType(r.line(leg.lineId)?.agencyId ?: -1)) }
        }.toMap()
    }
    val stopNames = rememberStopNames(remember(rideLegs) { rideLegs.flatMap { it.stops } })
    val stopPoints = remember(rideLegsShapes, r.stops, stopNames) {
        rideStopPoints(rideLegsShapes, r.stops + stopNames)
    }

    val focusedVehicle = chosenRide?.let { busOf(it) }
    val chosenFocus = when (step) {
        is Step.Wait -> chosenRide?.shape?.take(1)
        is Step.Ride -> chosenRide?.shape
        is Step.Arrive -> step.focus.takeLast(1)
        else -> null
    }.orEmpty()
    val focus = chosenFocus.ifEmpty { step?.focus.orEmpty() }
        .ifEmpty { legs.flatMap { it.shape } }
        .ifEmpty { listOfNotNull(fix?.let { it.lat to it.lon }) }
    val framedPoints = focus + listOfNotNull(focusedVehicle?.let { it.lat to it.lon })
    val mePulse = animateFloatAsState(if (here == null) 0f else 1f, tween(350), label = "meReveal")
    val vehicleAlpha = animateFloatAsState(if (vehicles.isEmpty()) 0f else 1f, tween(350), label = "vehicleReveal")
    val heldWalk = remember(step) { mutableStateOf(false) }
    val follow = if (following) followFor(step, chosenRide, fix, heading, now, heldWalk.value, compact) else null
    SideEffect { heldWalk.value = follow != null && step is Step.Walk }
    val fresh = fix?.takeIf { it.isFresh(now) }

    val ridingLeg = (step as? Step.Ride)?.let { chosenRide }
    val behind = remember(ridingLeg, fresh?.lat, fresh?.lon, focusedVehicle?.lat, focusedVehicle?.lon, step) {
        val shape = ridingLeg?.shape ?: return@remember emptyList<Pair<Double, Double>>()
        val at = when {
            fresh != null && fresh.aboard(shape) -> fresh.lat to fresh.lon
            focusedVehicle != null && distanceToPath(focusedVehicle.lat, focusedVehicle.lon, shape) < 80 &&
                focusedVehicle.nextStopIndex > focusedVehicle.stopIndex -> focusedVehicle.lat to focusedVehicle.lon
            fresh != null && distanceToPath(fresh.lat, fresh.lon, shape) < 80 -> fresh.lat to fresh.lon
            else -> return@remember emptyList<Pair<Double, Double>>()
        }
        splitPath(shape, at.first, at.second).first
    }

    // Map buttons: me / the bus / both / the bus's whole route. A choice holds until the step changes or Reset.
    var view by remember(step) { mutableStateOf(MapFocus.AUTO) }
    var nonce by remember { mutableIntStateOf(0) }

    // The bus's whole route: the ride you're on or waiting for, else the next one. Where it goes
    // after your stop is drawn faded, and your stop is marked, so you can see where you get off.
    val routeRide = chosenRide ?: rideLegs.firstOrNull()
    val routeTint = routeRide?.let { rr -> rideLegsShapes.indexOfFirst { it.tripId == rr.tripId } }
        ?.takeIf { it >= 0 }?.let { tints[it] } ?: K.accent
    val wholeRoute = routeRide?.let { rr ->
        val id = shapeIdOf(rr)
        (r.shapes[id] ?: Moovit.cachedShape(id)).ifEmpty { fetched[id].orEmpty() }
            // Not known at all: at least your part of the ride, to show where you get off.
            .ifEmpty { rr.shape }
    }.orEmpty().takeIf { it.size >= 2 }
    val getOff = routeRide?.let { rr ->
        (r.stop(rr.toStop)?.point ?: rr.shape.lastOrNull())?.let { onRoute(it, rr.shape.ifEmpty { wholeRoute.orEmpty() }) }
    }
    val afterGetOff = remember(wholeRoute, getOff) {
        if (wholeRoute == null || getOff == null) emptyList() else splitPath(wholeRoute, getOff.first, getOff.second).second
    }

    val walkLegs = legs.filter { it.kind == Moovit.LegKind.WALK }
    val marks = remember(picked, tints, r, K.light) { stationMarks(picked, rideLegsShapes, tints, r) }
    val entrance = rememberVectorPainter(Icons.AutoMirrored.Rounded.Login)
    val exit = rememberVectorPainter(Icons.AutoMirrored.Rounded.Logout)
    val parkingSign = rememberVectorPainter(Icons.Rounded.LocalParking)
    val density = LocalDensity.current
    val dir = LocalLayoutDirection.current
    val showRoute = view == MapFocus.ROUTE
    // A ride of your own: where it can be parked, and where it can't.
    val parking = rememberRideParking(picked)
    val geometry = remember(lineRoutes, legs, behind, stopPoints, tints, marks, K.look, K.accent, dir, showRoute, afterGetOff, getOff, routeTint, parking) {
        val station = tripMarks(marks, legs.last().shape.lastOrNull(), entrance, exit, density, dir)
        MapGeometry(
            areas = parkingAreas(parking),
            lines = lineRoutes.map { MapLine(it, K.routeIdle, 3f, casing = 6f) } +
                walkLegs.map { MapLine(it.shape, K.muted, 2f, dashed = true) } +
                rideLegsShapes.mapIndexed { i, l -> MapLine(l.shape, tints[i], 4f, casing = 8f) } +
                listOf(MapLine(behind, K.routeIdle, 4f, casing = 8f)) +
                (if (showRoute && afterGetOff.size >= 2) listOf(MapLine(afterGetOff, routeTint.copy(alpha = .45f), 3f, casing = 6f)) else emptyList()),
            places = parkingMarks(parking),
            dots = stopPoints.flatMap { (ride, at) ->
                val (lat, lon) = at
                listOf(MapDot(lat, lon, K.bg, 6f), MapDot(lat, lon, Color.Transparent, 3.5f, tints[ride], 2f))
            } + boardingMarkers(rideLegsShapes, tints, r, r.stops + stopNames) + listOfNotNull(
                legs.first().shape.firstOrNull()?.let { (lat, lon) -> MapDot(lat, lon, K.bg, 7f) },
                legs.first().shape.firstOrNull()?.let { (lat, lon) -> MapDot(lat, lon, Color.Transparent, 5f, K.text, 2f) },
            ) + station.dots + (
                if (!showRoute) emptyList() else listOfNotNull(
                    afterGetOff.lastOrNull()?.let { (lat, lon) -> MapDot(lat, lon, K.bg, 6f) },
                    afterGetOff.lastOrNull()?.let { (lat, lon) -> MapDot(lat, lon, routeTint.copy(alpha = .6f), 4f) },
                ) + getOff?.let { (lat, lon) ->
                    // Your stop, a size up from the rest: where you get off.
                    listOf(
                        MapDot(lat, lon, routeTint.copy(alpha = .25f), 22f),
                        MapDot(lat, lon, K.bg, 12f),
                        MapDot(lat, lon, routeTint, 10f),
                        MapDot(lat, lon, K.bg, 4.5f),
                    )
                }.orEmpty()
            ),
            markers = station.markers,
            images = station.images + parkingIcons(parking, parkingSign, density, dir),
        )
    }

    val walkArrow = follow != null && step is Step.Walk && heading != null
    val statusFlag = uk.noammm.kav.Beta.shipped(FLAG_BUS_STATUS)
    val dual = uk.noammm.kav.DualGps.enabled
    val live = MapGeometry(
        dots = buildList {
            if (dual) {
                // Kav Beta: both sources, each in its colour; the main one solid, the other a ring.
                for (src in uk.noammm.kav.DualGps.Source.entries) {
                    val l = uk.noammm.kav.DualGps.last(src)?.takeIf { System.currentTimeMillis() - it.time < 60_000 } ?: continue
                    val tint = gpsTint(src)
                    if (src == uk.noammm.kav.DualGps.main) {
                        add(MapDot(l.latitude, l.longitude, tint.copy(alpha = .18f), 16f))
                        add(MapDot(l.latitude, l.longitude, K.bg, 8f))
                        add(MapDot(l.latitude, l.longitude, tint, 6f))
                    } else {
                        add(MapDot(l.latitude, l.longitude, Color.Transparent, 6f, tint, 2.5f))
                    }
                }
            } else here?.let { (lat, lon) ->
                add(MapDot(lat, lon, K.text.copy(alpha = 0.16f * mePulse.value), 15f))
                if (!walkArrow) {
                    add(MapDot(lat, lon, K.bg.copy(alpha = mePulse.value), 8f))
                    add(MapDot(lat, lon, K.text.copy(alpha = mePulse.value), 5f))
                }
            }
            for (v in vehicles) {
                val ghost = statusFlag && (v.placeholder || v.lostAt > 0)
                val tint = if (ghost) K.dim else if (v.vehicleStatus == 2) K.problem else K.live
                val a = vehicleAlpha.value * if (ghost) .55f else 1f
                add(MapDot(v.lat, v.lon, K.bg.copy(alpha = a), 12f))
                add(MapDot(v.lat, v.lon, tint.copy(alpha = a), 10f))
            }
        },
        markers = (
            if (walkArrow) here?.let { (lat, lon) ->
                listOf(MapMarker(lat, lon, MAP_ARROW_ICON, heading ?: 0f, mePulse.value, turns = true))
            }.orEmpty() else emptyList()
        ) + vehicles.map { v ->
            MapMarker(v.lat, v.lon, modeIconName(vehicleModes[v.tripId] ?: Mode.BUS),
                alpha = vehicleAlpha.value * if (statusFlag && (v.placeholder || v.lostAt > 0)) .55f else 1f)
        },
        halos = vehicles.filterNot { statusFlag && (it.placeholder || it.lostAt > 0) }.map { v ->
            val tint = if (v.vehicleStatus == 2) K.problem else K.live
            MapDot(v.lat, v.lon, tint.copy(alpha = 0.20f * vehicleAlpha.value), 20f)
        },
    )

    val bus = focusedVehicle?.let { it.lat to it.lon }
    // Where the step you're on ends: the stop you walk to, the stop you board at, the stop you get off at…
    val stepEnd = when (step) {
        is Step.Walk -> step.leg.shape.lastOrNull()
        is Step.Wait -> chosenRide?.shape?.firstOrNull()
        is Step.Ride -> chosenRide?.shape?.lastOrNull()
        else -> step?.focus?.lastOrNull()
    }
    val finalDest = legs.last().shape.lastOrNull()
    val viewPoints = when (view) {
        MapFocus.ME -> listOfNotNull(here)
        MapFocus.BUS -> listOfNotNull(bus)
        MapFocus.NEXT -> listOfNotNull(here, stepEnd)
        MapFocus.FINAL -> listOfNotNull(here, finalDest)
        MapFocus.ROUTE -> wholeRoute.orEmpty() + listOfNotNull(here)
        MapFocus.AUTO -> emptyList()
    }
    val manual = view != MapFocus.AUTO && viewPoints.isNotEmpty()
    val layoutDir = LocalLayoutDirection.current
    // Frame everything clear of the button column on the end side (and a little off the other
    // edges), so the bus, you and the stop never sit under the buttons.
    val framePadding = PaddingValues(
        start = contentPadding.calculateStartPadding(layoutDir) + K.gap3,
        top = contentPadding.calculateTopPadding() + K.gap2,
        end = contentPadding.calculateEndPadding(layoutDir) + K.gap3 + if (compact) 0.dp else MAP_BUTTON + K.gap2,
        bottom = contentPadding.calculateBottomPadding() + K.gap2,
    )
    Box(modifier) {
        TileMap(if (manual) viewPoints else framedPoints, Modifier.fillMaxSize(),
            padFraction = 0.14f,
            focusKey = Triple(step, chosenRide?.tripId, if (manual) view to nonce else null),
            fitMaxZoom = when {
                manual && viewPoints.size == 1 -> 17f
                step is Step.Walk || step is Step.Arrive -> 18.4f
                else -> Geo.MAX_Z.toFloat()
            },
            recenterOn = here, contentPadding = framePadding, follow = if (manual) null else follow,
            geometry = geometry, live = live,
        )
        if (compact) return@Box
        if (dual) GpsLegend(Modifier.align(Alignment.TopStart).padding(top = contentPadding.calculateTopPadding() + K.gap2, start = K.gap3))
        Column(
            Modifier.align(Alignment.CenterEnd)
                .padding(top = contentPadding.calculateTopPadding(), bottom = contentPadding.calculateBottomPadding())
                .padding(end = contentPadding.calculateEndPadding(layoutDir) + K.gap3),
            verticalArrangement = Arrangement.spacedBy(K.gap2),
        ) {
            MapViewButton(Icons.Rounded.MyLocation, T("Show me", "הצג אותי"), view == MapFocus.ME, here != null) {
                view = MapFocus.ME; nonce++
            }
            MapViewButton(Icons.Rounded.DirectionsBus, T("Show the bus", "הצג את האוטובוס"), view == MapFocus.BUS, bus != null) {
                view = MapFocus.BUS; nonce++
            }
            MapViewButton(Icons.Rounded.ZoomOutMap, T("Show me and where this step ends", "הצג אותי ואת סוף השלב"), view == MapFocus.NEXT,
                here != null && stepEnd != null) {
                view = MapFocus.NEXT; nonce++
            }
            MapViewButton(Icons.Rounded.Flag, T("Show me and the destination", "הצג אותי ואת היעד"), view == MapFocus.FINAL,
                here != null && finalDest != null) {
                view = MapFocus.FINAL; nonce++
            }
            MapViewButton(Icons.Rounded.Route, T("Show the bus's whole route and where you get off", "הצג את כל מסלול האוטובוס ואיפה יורדים"),
                view == MapFocus.ROUTE, wholeRoute != null) {
                view = MapFocus.ROUTE; nonce++
            }
            if (view != MapFocus.AUTO) MapViewButton(Icons.Rounded.Close, T("Back to the trip view", "חזרה לתצוגת הנסיעה"), false, true) {
                view = MapFocus.AUTO; nonce++
            }
        }
    }
}

private enum class MapFocus { AUTO, ME, BUS, NEXT, FINAL, ROUTE }

private fun gpsTint(src: uk.noammm.kav.DualGps.Source) =
    if (src == uk.noammm.kav.DualGps.Source.KAV) Color(0xFFFFA21A) else Color(0xFF4285F4)

/** Kav Beta: which location is which, how far apart, and a tap to make one the main source. */
@Composable
private fun GpsLegend(modifier: Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val d = uk.noammm.kav.DualGps
    Column(modifier.panel(14.dp).padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (src in uk.noammm.kav.DualGps.Source.entries) {
                val main = d.main == src
                val l = d.last(src)
                Row(
                    Modifier.clip(RoundedCornerShape(999.dp))
                        .background(if (main) gpsTint(src).copy(alpha = .22f) else Color.Transparent)
                        .clickable(role = Role.Button) { d.setMain(ctx, src) }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(10.dp).clip(RoundedCornerShape(5.dp))
                            .then(if (main) Modifier.background(gpsTint(src)) else Modifier.border(2.dp, gpsTint(src), RoundedCornerShape(5.dp))),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        src.label + (l?.let { " ±${it.accuracy.toInt()}m" } ?: T(" —", " —")),
                        fontSize = 12.sp, color = K.text, fontWeight = if (main) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
        val apart = d.apart()
        Text(
            listOfNotNull(
                apart?.let { T("${it.toInt()} m apart", "${it.toInt()} מ׳ ביניהם") },
                T("main: ", "ראשי: ") + d.main.label,
                T("standing in", "מחליף").takeIf { d.standIn },
            ).joinToString(" · "),
            fontSize = 11.sp, color = K.dim, modifier = Modifier.padding(start = 4.dp),
        )
    }
}

private val MAP_BUTTON = 44.dp

@Composable
private fun MapViewButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, on: Boolean, enabled: Boolean, onClick: () -> Unit,
) {
    Box(
        Modifier.size(MAP_BUTTON).glassSurface(22.dp)
            .then(if (on) Modifier.clip(RoundedCornerShape(22.dp)).background(K.accent.copy(alpha = .25f)) else Modifier)
            .semantics { contentDescription = label }
            .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = when { on -> K.accent; enabled -> K.text; else -> K.dim.copy(alpha = .5f) }, modifier = Modifier.size(20.dp))
    }
}

internal fun rideStopPoints(legs: List<Moovit.Leg>, stops: Map<Int, Moovit.StopInfo>): List<Pair<Int, Pair<Double, Double>>> =
    legs.indices.flatMap { i ->
        val leg = legs[i]
        (leg.stops.mapNotNull { stops[it]?.point }.map { onRoute(it, leg.shape) } + listOfNotNull(
            leg.shape.firstOrNull().takeIf { stops[leg.fromStop]?.point == null && stops[leg.stops.firstOrNull()]?.point == null },
            leg.shape.lastOrNull().takeIf { stops[leg.toStop]?.point == null && stops[leg.stops.lastOrNull()]?.point == null },
        )).map { i to it }
    }.distinct()
