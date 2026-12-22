@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package uk.noammm.kav.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uk.noammm.kav.data.Moovit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val hm = SimpleDateFormat("HH:mm", Locale.US)

@Composable
private fun Chevron(tint: Color = K.surface4, size: androidx.compose.ui.unit.Dp = 12.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        drawLine(tint, Offset(w * mirrorX(.36f), h * .22f), Offset(w * mirrorX(.66f), h * .5f), w * .12f, StrokeCap.Round)
        drawLine(tint, Offset(w * mirrorX(.66f), h * .5f), Offset(w * mirrorX(.36f), h * .78f), w * .12f, StrokeCap.Round)
    }
}

@Composable
private fun TimeArrow(tint: Color = K.dim) {
    Canvas(Modifier.size(10.dp, 30.dp)) {
        val w = size.width; val h = size.height; val x = w * .5f
        drawCircle(tint, w * .22f, Offset(x, h * .12f))
        drawLine(tint, Offset(x, h * .26f), Offset(x, h * .86f), w * .16f, StrokeCap.Round)
        drawLine(tint, Offset(x - w * .26f, h * .68f), Offset(x, h * .88f), w * .16f, StrokeCap.Round)
        drawLine(tint, Offset(x + w * .26f, h * .68f), Offset(x, h * .88f), w * .16f, StrokeCap.Round)
    }
}

@Composable
internal fun ClockGlyph(tint: Color = K.muted, size: androidx.compose.ui.unit.Dp = 11.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        drawCircle(tint, w * .44f, Offset(w * .5f, w * .5f), style = Stroke(w * .10f))
        drawLine(tint, Offset(w * .5f, w * .5f), Offset(w * .5f, w * .24f), w * .10f, StrokeCap.Round)
        drawLine(tint, Offset(w * .5f, w * .5f), Offset(w * .70f, w * .58f), w * .10f, StrokeCap.Round)
    }
}

@Composable
fun LiveGlyph(tint: Color = K.live, size: androidx.compose.ui.unit.Dp = 11.dp) {
    if (Mv.on) return Canvas(Modifier.size(size)) { drawMvLive(tint) }
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * .11f
        drawCircle(tint, w * .13f, Offset(w * .24f, h * .80f))
        for (r in listOf(.42f, .70f)) {
            drawArc(
                tint, startAngle = -90f, sweepAngle = 60f, useCenter = false,
                topLeft = Offset(w * .24f - w * r, h * .80f - w * r),
                size = androidx.compose.ui.geometry.Size(w * r * 2, w * r * 2),
                style = Stroke(sw, cap = StrokeCap.Round),
            )
        }
    }
}

@Composable
fun LiveOffGlyph(tint: Color = K.dim, size: androidx.compose.ui.unit.Dp = 11.dp) {
    Box(contentAlignment = Alignment.Center) {
        LiveGlyph(tint, size)
        Canvas(Modifier.size(size)) {
            val w = this.size.width; val h = this.size.height
            drawLine(tint, Offset(w * .14f, h * .86f), Offset(w * .86f, h * .14f), w * .11f, StrokeCap.Round)
        }
    }
}

@Composable
fun WarnGlyph(tint: Color = K.critical, size: androidx.compose.ui.unit.Dp = 11.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * .11f
        val p = Path().apply {
            moveTo(w * .5f, h * .10f); lineTo(w * .94f, h * .86f)
            lineTo(w * .06f, h * .86f); close()
        }
        drawPath(p, tint, style = Stroke(sw, join = StrokeJoin.Round))
        drawLine(tint, Offset(w * .5f, h * .38f), Offset(w * .5f, h * .61f), sw, StrokeCap.Round)
        drawCircle(tint, sw * .60f, Offset(w * .5f, h * .74f))
    }
}

@Composable
fun DelayGlyph(tint: Color = K.problem, size: androidx.compose.ui.unit.Dp = 11.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val sw = w * .11f
        drawArc(
            tint, startAngle = 40f, sweepAngle = 285f, useCenter = false,
            topLeft = Offset(w * .06f, w * .06f),
            size = androidx.compose.ui.geometry.Size(w * .88f, w * .88f),
            style = Stroke(sw, cap = StrokeCap.Round),
        )
        drawLine(tint, Offset(w * .5f, w * .5f), Offset(w * .5f, w * .26f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * .5f, w * .5f), Offset(w * .72f, w * .60f), sw, StrokeCap.Round)
    }
}

@Composable
fun DepMarkGlyph(d: Moovit.Departure, size: androidx.compose.ui.unit.Dp = 11.dp) {
    val tint = depColour(d)
    when (depMark(d)) {
        DepMark.LIVE, DepMark.LIVE_STILL -> LiveGlyph(tint, size)
        DepMark.LIVE_OFF -> LiveOffGlyph(tint, size)
        DepMark.WARNING -> WarnGlyph(tint, size)
        DepMark.DELAY -> DelayGlyph(tint, size)
        DepMark.CLOCK -> ClockGlyph(K.muted, size)
        DepMark.NONE -> Unit
    }
}

@Composable
private fun PlusGlyph(tint: Color = K.muted) {
    Canvas(Modifier.size(16.dp)) {
        val w = size.width
        drawLine(tint, Offset(w * .5f, w * .18f), Offset(w * .5f, w * .82f), w * .10f, StrokeCap.Round)
        drawLine(tint, Offset(w * .18f, w * .5f), Offset(w * .82f, w * .5f), w * .10f, StrokeCap.Round)
    }
}

@Composable
private fun Caret(tint: Color = K.muted) {
    Canvas(Modifier.size(10.dp)) {
        val w = size.width; val h = size.height
        drawLine(tint, Offset(w * .18f, h * .38f), Offset(w * .5f, h * .66f), w * .14f, StrokeCap.Round)
        drawLine(tint, Offset(w * .5f, h * .66f), Offset(w * .82f, h * .38f), w * .14f, StrokeCap.Round)
    }
}

@Composable
private fun AccessibleGlyph(tint: Color = K.muted, size: androidx.compose.ui.unit.Dp = 12.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * .10f
        drawCircle(tint, w * .11f, Offset(w * .46f, h * .13f))
        drawLine(tint, Offset(w * .46f, h * .26f), Offset(w * .46f, h * .52f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * .46f, h * .34f), Offset(w * .74f, h * .34f), sw, StrokeCap.Round)
        drawCircle(tint, w * .28f, Offset(w * .46f, h * .66f), style = Stroke(sw))
        drawLine(tint, Offset(w * .62f, h * .56f), Offset(w * .80f, h * .88f), sw, StrokeCap.Round)
    }
}

@Composable
fun PlanHeader(
    from: String,
    to: String,
    fromIsHere: Boolean,
    toIsHere: Boolean,
    onFrom: () -> Unit,
    onTo: () -> Unit,
    onSwap: () -> Unit,
    onAddStop: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
) {
    if (Mv.on) return MvPlanHeader(from, to, fromIsHere, toIsHere, onFrom, onTo, onSwap, onAddStop, onBack)
    Column(Modifier.fillMaxWidth().padding(horizontal = K.gap3, vertical = K.gap2)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) { BackButton(onBack); Spacer(Modifier.width(K.gap2)) }

            Box(Modifier.weight(1f)) {
                Column {
                    Endpoint(from, here = fromIsHere, dot = false, onClick = onFrom)
                    Spacer(Modifier.height(K.gap2))
                    Endpoint(to, here = toIsHere, dot = true, onClick = onTo)
                }
                SwapControl(Modifier.align(Alignment.CenterEnd).padding(end = K.gap2), onSwap)
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (onAddStop != null) Box(
                    Modifier.size(44.dp).semantics { contentDescription = T("Add stop", "הוספת תחנה") }
                        .clickable(role = Role.Button, onClick = onAddStop), contentAlignment = Alignment.Center,
                ) { PlusGlyph() }
            }
        }
    }
}

/** Moovit's plan header: two white fields on the charcoal bar, swap at the end. */
@Composable
private fun MvPlanHeader(
    from: String, to: String, fromIsHere: Boolean, toIsHere: Boolean,
    onFrom: () -> Unit, onTo: () -> Unit, onSwap: () -> Unit,
    onAddStop: (() -> Unit)?, onBack: (() -> Unit)?,
) {
    CompositionLocalProvider(LocalOnBar provides true) {
        Row(
            Modifier.fillMaxWidth().background(Mv.bar).padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = K.gap2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) MvIconButton(T("Back", "חזרה"), onBack) { MvBackArrow(Color.White) }
            else Spacer(Modifier.width(K.gap3))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(K.gap2)) {
                MvEndpoint(from, here = fromIsHere, start = true, onClick = onFrom)
                MvEndpoint(to, here = toIsHere, start = false, onClick = onTo)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                MvIconButton(T("Swap start and destination", "החלפת התחלה ויעד"), onSwap) {
                    Canvas(Modifier.size(20.dp)) {
                        val w = size.width; val h = size.height; val sw = w * .09f
                        fun l(x1: Float, y1: Float, x2: Float, y2: Float) =
                            drawLine(Color.White, Offset(x1 * w, y1 * h), Offset(x2 * w, y2 * h), sw, StrokeCap.Round)
                        l(.32f, .12f, .32f, .88f); l(.14f, .70f, .32f, .88f); l(.50f, .70f, .32f, .88f)
                        l(.68f, .88f, .68f, .12f); l(.50f, .30f, .68f, .12f); l(.86f, .30f, .68f, .12f)
                    }
                }
                if (onAddStop != null) MvIconButton(T("Add stop", "הוספת תחנה"), onAddStop) { PlusGlyph(Color.White) }
            }
        }
    }
}

@Composable
private fun MvEndpoint(label: String, here: Boolean, start: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(6.dp)).background(Mv.field)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(12.dp)) {
            val w = size.width
            if (start) drawCircle(Mv.fieldHint, w * .36f, Offset(w * .5f, w * .5f), style = Stroke(w * .16f))
            else drawCircle(Mv.orange, w * .44f, Offset(w * .5f, w * .5f))
        }
        Spacer(Modifier.width(12.dp))
        Text(
            label, fontSize = 15.sp,
            color = if (here) Mv.link else if (label.endsWith("…")) Mv.fieldHint else Mv.fieldInk,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun SwapControl(modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.size(44.dp).glassSurface(22.dp)
            .semantics { contentDescription = T("Swap start and destination", "החלפת התחלה ויעד") }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { SwapGlyph() }
}

@Composable
private fun SwapGlyph() {
    Canvas(Modifier.size(14.dp)) {
        val w = size.width; val h = size.height; val sw = w * .11f
        fun l(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(K.muted, Offset(x1 * w, y1 * h), Offset(x2 * w, y2 * h), sw, StrokeCap.Round)
        l(.32f, .16f, .32f, .84f); l(.18f, .70f, .32f, .86f); l(.46f, .70f, .32f, .86f)
        l(.68f, .84f, .68f, .16f); l(.54f, .30f, .68f, .14f); l(.82f, .30f, .68f, .14f)
    }
}

@Composable
private fun Endpoint(label: String, here: Boolean, dot: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).glassSurface(K.rControl)
            .clickable(role = Role.Button, onClick = onClick).padding(start = 14.dp, end = 58.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(10.dp)) {
            val w = size.width
            if (dot) drawCircle(K.text, w * .40f, Offset(w * .5f, w * .5f))
            else drawCircle(K.dim, w * .34f, Offset(w * .5f, w * .5f), style = Stroke(w * .16f))
        }
        Spacer(Modifier.width(10.dp))
        Text(
            label, fontSize = 14.sp,
            color = if (here) K.live else if (label.endsWith("…")) K.dim else K.text,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
        )
    }
}

@Composable
fun DepartRow(label: String, onWhen: () -> Unit, order: String, onOrder: () -> Unit) {
    if (Mv.on) return CompositionLocalProvider(LocalOnBar provides true) {
        Row(
            Modifier.fillMaxWidth().background(Mv.bar).padding(start = 52.dp, end = K.gap3, bottom = K.gap3),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(K.gap2),
        ) {
            MenuPill(label, onWhen)
            MenuPill(order, onOrder)
        }
    }
    Row(
        Modifier.fillMaxWidth()
            .padding(start = K.gap3, end = K.gap3, top = 2.dp, bottom = K.gap3),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(K.gap2),
    ) {
        MenuPill(label, onWhen)
        MenuPill(order, onOrder)
    }
}

@Composable
private fun MenuPill(label: String, onClick: () -> Unit) {
    // Moovit: "Leave now ▾" in white on the charcoal bar.
    if (Mv.on) return Row(
        Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(20.dp))
            .border(1.dp, Color.White.copy(alpha = .35f), RoundedCornerShape(20.dp))
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 14.sp, color = Color.White, fontWeight = FontWeight.Medium)
        Spacer(Modifier.width(8.dp)); Caret(Color.White)
    }
    Row(
        Modifier.heightIn(min = 44.dp).glassSurface(K.rPill)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 13.sp, color = K.text)
        Spacer(Modifier.width(8.dp)); Caret()
    }
}

/** [now]: under a minute off; [clock]: over an hour off, so [text] is the time of day, not minutes. */
private class DepLabel(val text: String, val dep: Moovit.Departure, val now: Boolean = false, val clock: Boolean = false)

private fun departLabels(deps: List<Moovit.Departure>, now: Long): Pair<List<DepLabel>, Boolean> {
    val next = deps.sortedBy { it.timeUtc }.filter { it.timeUtc >= now - 60 }.take(3)
    var allMinutes = next.isNotEmpty()
    val out = next.map { d ->
        val m = ((d.timeUtc - now) / 60).toInt()
        val relative = m in 0..60 && !d.rtDropped
        // "~": Kav's estimate from where the bus is, not Moovit's live time.
        val text = (if (d.estimated) "~" else "") + if (relative) (if (m <= 0) T("now", "עכשיו") else "$m")
                   else { allMinutes = false; hm.format(Date(d.timeUtc * 1000)) }
        DepLabel(text, d, now = relative && m <= 0, clock = !relative)
    }
    return out to allMinutes
}

@Composable
internal fun DepartureTimes(deps: List<Moovit.Departure>, now: Long) {
    val (labels, allMinutes) = departLabels(deps, now)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(K.gap1), verticalArrangement = Arrangement.spacedBy(K.gap1)) {
        labels.forEachIndexed { index, label ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (index == 0 && depMark(label.dep) != DepMark.NONE) {
                    DepMarkGlyph(label.dep, 12.dp); Spacer(Modifier.width(4.dp))
                }
                Text(
                    if (index < labels.lastIndex) label.text + "," else label.text,
                    fontSize = 14.sp, color = depColour(label.dep), fontWeight = FontWeight.Medium,
                )
            }
        }
        // "now" needs no unit: "now min" said nothing.
        if (allMinutes && labels.any { !it.now }) Text(T("min", "דק׳"), fontSize = 14.sp, color = K.dim)
    }
}

@Composable
internal fun PlatformTag(platform: String) {
    if (platform.isBlank()) return
    Row(
        Modifier.panel(6.dp)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            T("Platform $platform", "רציף $platform"),
            fontSize = 12.sp, color = K.text, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun RouteChoices(ride: Moovit.Leg, r: Moovit.Resolved) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ride.lineChoices.forEachIndexed { index, id ->
            if (index > 0) Text("/", fontSize = 14.sp, color = K.dim, modifier = Modifier.padding(top = 4.dp))
            LineBadgeOnline(id, ride.options.firstOrNull { it.lineId == id }?.shortName.orEmpty(), r)
        }
    }
}

fun depColour(d: Moovit.Departure): Color = if (d.lost) K.dim else when (d.state) {
    Moovit.TimeState.REAL_TIME, Moovit.TimeState.REAL_TIME_HIGH, Moovit.TimeState.ESTIMATED -> K.live
    Moovit.TimeState.REAL_TIME_MEDIUM -> K.problem
    Moovit.TimeState.REAL_TIME_LOW, Moovit.TimeState.OUT_OF_SHAPE -> K.critical
    Moovit.TimeState.REAL_TIME_DROPPED, Moovit.TimeState.CANCELED -> K.dim
    Moovit.TimeState.STATIC, Moovit.TimeState.STATISTICAL, Moovit.TimeState.FREQUENCY -> K.scheduled
}

enum class DepMark { LIVE, LIVE_STILL, LIVE_OFF, WARNING, CLOCK, DELAY, NONE }

fun depMark(d: Moovit.Departure): DepMark = when {
    d.state == Moovit.TimeState.CANCELED || d.state == Moovit.TimeState.FREQUENCY -> DepMark.NONE
    d.lost -> DepMark.LIVE_OFF
    d.delayed -> DepMark.DELAY
    else -> when (d.state) {
        Moovit.TimeState.REAL_TIME, Moovit.TimeState.REAL_TIME_HIGH,
        Moovit.TimeState.REAL_TIME_MEDIUM, Moovit.TimeState.ESTIMATED -> DepMark.LIVE
        Moovit.TimeState.REAL_TIME_LOW -> DepMark.LIVE_STILL
        Moovit.TimeState.REAL_TIME_DROPPED -> DepMark.LIVE_OFF
        Moovit.TimeState.OUT_OF_SHAPE -> DepMark.WARNING
        else -> DepMark.CLOCK
    }
}

@Composable
fun ItineraryCard(
    it: Moovit.Itinerary, r: Moovit.Resolved,
    /** Where the trip was asked to end, for handing a ride of your own to Google Maps. */
    dest: Pair<Double, Double>? = null,
    onClick: (() -> Unit)? = null,
) {
    val now = System.currentTimeMillis() / 1000
    if (Mv.on) return MvItineraryCard(it, r, now, dest, onClick)
    Row(
        Modifier.fillMaxWidth()
            .panel(K.rCard)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        verticalAlignment = Alignment.Top,
    ) {
        Column(
            Modifier.widthIn(min = 108.dp).padding(7.dp)
                .clip(RoundedCornerShape(13.dp)).border(0.5.dp, K.text.copy(alpha = .14f), RoundedCornerShape(13.dp))
                .padding(horizontal = 11.dp, vertical = K.gap3),
            verticalArrangement = Arrangement.Center,
        ) {
            Row(verticalAlignment = Alignment.Bottom) {
                val big = durationValue(it.durationMin)
                Text(
                    big, fontSize = if (big.length > 3) 21.sp else 26.sp, color = K.text,
                    fontWeight = FontWeight.Normal, maxLines = 1,
                )
                val unit = durationUnit(it.durationMin)
                if (unit.isNotEmpty()) Text(
                    " $unit", fontSize = 14.sp, color = K.muted, modifier = Modifier.padding(bottom = 2.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TimeArrow()
                Spacer(Modifier.width(6.dp))
                Column {
                    Text(hm.format(Date(it.dep * 1000)), fontSize = 13.sp, color = K.dim)
                    Text(hm.format(Date(it.arr * 1000)), fontSize = 13.sp, color = K.text)
                }
            }
        }

        Column(Modifier.weight(1f).padding(end = K.gap3, top = K.gap3, bottom = K.gap3, start = K.gap2)) {
            RouteStrip(it, r)
            Spacer(Modifier.height(K.gap2))
            DepartureLine(it, r, now)
            it.legs.firstOrNull { leg -> leg.kind == Moovit.LegKind.TAXI }?.let { taxi ->
                Spacer(Modifier.height(K.gap2))
                GettButton(taxi)
            }
            selfRideEnd(it, dest)?.let { end ->
                Spacer(Modifier.height(K.gap2))
                MapsRideButtons(end)
            }
            val chips = cardChips(it)
            if (chips.isNotEmpty()) {
                Spacer(Modifier.height(K.gap2))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    chips.forEach { c -> InfoChip(c.first, c.second) }
                }
            }
        }
    }
}

/**
 * Moovit's route card: the leg strip and "Leaves in" on the left, the trip's length large on the
 * right, then the clock times.
 */
@Composable
private fun MvItineraryCard(
    it: Moovit.Itinerary, r: Moovit.Resolved, now: Long, dest: Pair<Double, Double>?, onClick: (() -> Unit)?,
) {
    Column(
        Modifier.fillMaxWidth().mvCard()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                RouteStrip(it, r)
                Spacer(Modifier.height(K.gap2))
                DepartureLine(it, r, now)
            }
            Spacer(Modifier.width(K.gap3))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val big = if (it.durationMin >= 60) "%d:%02d".format(it.durationMin / 60, it.durationMin % 60)
                    else "${it.durationMin}"
                Text(big, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = K.text, maxLines = 1)
                Text(
                    if (it.durationMin >= 60) T("hr", "שע׳") else T("min", "דק׳"),
                    fontSize = 13.sp, color = K.dim, modifier = Modifier.offset(y = (-4).dp),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            T.ltr(hm.format(Date(it.dep * 1000)) + " – " + hm.format(Date(it.arr * 1000))),
            fontSize = 13.sp, color = K.dim,
        )
        it.legs.firstOrNull { leg -> leg.kind == Moovit.LegKind.TAXI }?.let { taxi ->
            Spacer(Modifier.height(K.gap2))
            GettButton(taxi)
        }
        selfRideEnd(it, dest)?.let { end ->
            Spacer(Modifier.height(K.gap2))
            MapsRideButtons(end)
        }
        val chips = cardChips(it)
        if (chips.isNotEmpty()) {
            Spacer(Modifier.height(K.gap2))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                chips.forEach { c -> InfoChip(c.first, c.second) }
            }
        }
    }
}

/**
 * A route's walking summed up: the total, and how much of it is to the first stop and after the
 * last one. For the route's details; the results' cards say it walk by walk in their leg row.
 */
@Composable
internal fun WalkLine(legs: List<Moovit.Leg>, fontSize: androidx.compose.ui.unit.TextUnit = 13.sp) {
    val (head, tail) = walkWords(walkTotal(legs))
    Row(verticalAlignment = Alignment.CenterVertically) {
        WalkGlyph(K.muted, 15.dp)
        Spacer(Modifier.width(4.dp))
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = K.text, fontWeight = FontWeight.Medium)) { append(head) }
                withStyle(SpanStyle(color = K.dim)) { append(tail) }
            },
            fontSize = fontSize, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The words for [WalkLine]: the total, then (dimmer) where the walking is. */
internal fun walkWords(w: WalkTotal): Pair<String, String> {
    if (w.total < 1) {
        return (if (w.seconds > 0) T("Under 1 min walk", "פחות מדקה הליכה") else T("No walking", "בלי הליכה")) to ""
    }
    val head = T("${w.total} min walk", "${w.total} דק׳ הליכה")
    val to = w.toStop
    val end = w.fromStop
    val tail = when {
        !w.rides -> ""
        to > 0 && end > 0 -> T(" · $to to the stop, $end at the end", " · $to עד התחנה, $end בסוף")
        to > 0 -> if (to == w.total) T(" to the stop", " עד התחנה") else T(" · $to to the stop", " · $to עד התחנה")
        end > 0 -> if (end == w.total) T(" at the end", " בסוף") else T(" · $end at the end", " · $end בסוף")
        else -> ""
    }
    return head to tail
}

/** The walking still to do on a trip in progress, for the Live Directions header: "· (walker) 6 min". */
@Composable
internal fun WalkAheadTag(mins: Int, color: Color, fontSize: androidx.compose.ui.unit.TextUnit, weight: FontWeight) {
    val words = T("$mins min of walking left", "נשארו $mins דק׳ הליכה")
    Row(
        Modifier.clearAndSetSemantics { contentDescription = words },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(" • ", fontSize = fontSize, color = color, fontWeight = weight)
        WalkGlyph(color, 15.dp)
        Spacer(Modifier.width(3.dp))
        Text(T("$mins min", "$mins דק׳"), fontSize = fontSize, color = color, fontWeight = weight, maxLines = 1)
    }
}

private fun durationValue(min: Int): String =
    if (min >= 60) T("${min / 60}h ${min % 60}m", "${min / 60}ש׳ ${min % 60}דק׳") else "$min"

private fun durationUnit(min: Int): String = if (min >= 60) "" else if (min == 1) T("min", "דק׳") else T("mins", "דק׳")

private class StripItem(
    val kind: Moovit.LegKind,
    val minutes: Int,
    val alert: Int = 0,
    val ride: Moovit.Leg? = null,
)

private fun stripItems(it: Moovit.Itinerary): List<StripItem> {
    val out = ArrayList<StripItem>()
    for (l in it.legs) {
        if (l.pathway) continue
        when (l.kind) {
            Moovit.LegKind.WALK -> {
                val last = out.lastOrNull()
                if (last != null && last.kind == Moovit.LegKind.WALK) {
                    out[out.size - 1] = StripItem(Moovit.LegKind.WALK, last.minutes + l.minutes)
                } else out.add(StripItem(Moovit.LegKind.WALK, l.minutes))
            }
            Moovit.LegKind.RIDE, Moovit.LegKind.TAXI, Moovit.LegKind.BIKE -> {
                val alert = it.legs.getOrNull(it.legs.indexOf(l) - 1)
                    ?.takeIf { w -> w.kind == Moovit.LegKind.WAIT }?.alertCategory ?: 0
                out.add(StripItem(l.kind, l.minutes, alert, l))
            }
            else -> {}
        }
    }
    return out.filter { s -> s.kind != Moovit.LegKind.WALK || s.minutes >= 1 }
}

private val PIP_OVERHANG = 5.dp

@Composable
internal fun RouteStrip(it: Moovit.Itinerary, r: Moovit.Resolved) {
    val shown = stripItems(it)
    FlowRow(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        shown.forEachIndexed { i, leg ->
            if (i > 0) Box(Modifier.height(if (Mv.on) 34.dp else 28.dp), contentAlignment = Alignment.Center) {
                Chevron(if (Mv.on) K.dim else K.surface4, size = 11.dp)
            }
            when (leg.kind) {
                Moovit.LegKind.RIDE -> Box(
                    Modifier.padding(vertical = PIP_OVERHANG, horizontal = PIP_OVERHANG),
                ) {
                    leg.ride?.let { RouteChoices(it, r) }
                    if (leg.alert >= 3) Box(
                        Modifier.align(Alignment.TopEnd).offset(x = PIP_OVERHANG, y = -PIP_OVERHANG),
                    ) {
                        AlertPip(leg.alert)
                    }
                }
                Moovit.LegKind.TAXI -> Row(
                    Modifier.height(28.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    ModeGlyph(Mode.TAXI, K.muted, 19.dp)
                    Spacer(Modifier.width(5.dp))
                    Text("Gett", fontSize = 14.sp, color = K.text)
                }
                Moovit.LegKind.BIKE -> Row(
                    Modifier.height(28.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    BikeGlyph()
                    if (leg.minutes >= 1) {
                        Spacer(Modifier.width(3.dp))
                        Text("${leg.minutes}", fontSize = 14.sp, color = K.text)
                    }
                }
                // Each walk with its minutes right beside the walker, so the walking is read off
                // the row itself, walk by walk.
                else -> Row(
                    Modifier.height(28.dp).clearAndSetSemantics {
                        contentDescription = T("Walk ${leg.minutes} min", "הליכה ${leg.minutes} דק׳")
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WalkGlyph(K.muted, 18.dp)
                    Spacer(Modifier.width(2.dp))
                    Text("${leg.minutes}", fontSize = 14.sp, color = K.text, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun LineBadgeOnline(lineId: Int, shortName: String, r: Moovit.Resolved) {
    val info = r.line(lineId)
    val agency = info?.agencyId ?: -1
    val rt = if (info != null) r.routeType(agency) else 3
    val label = shortName.ifBlank { null } ?: info?.number?.ifBlank { null }
    if (Mv.on) return MvBadge(rt, agency, label, mvLineColour(rt, agency, r.agencyName(agency)))
    val plate = plateFor(rt, agency)
    Column(
        Modifier.width(IntrinsicSize.Min).clip(RoundedCornerShape(6.dp)).background(plate?.fill ?: K.badgePlate)
            .border(1.dp, plate?.edge ?: K.borderStrong, RoundedCornerShape(6.dp)),
    ) {
        Row(
            Modifier.padding(start = 5.dp, end = if (label == null) 5.dp else 6.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AgencyMark(rt, agency, plate?.ink ?: K.muted, 14.dp)
            if (label != null) {
                Spacer(Modifier.width(4.dp))
                Text(
                    label, fontSize = 15.sp, color = plate?.ink ?: K.text, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 120.dp),
                )
            }
        }
    }
}

@Composable
internal fun BikeGlyph(tint: Color = K.muted) {
    Canvas(Modifier.size(18.dp)) {
        val w = size.width; val h = size.height; val sw = w * .08f
        drawCircle(tint, w * .22f, Offset(w * .24f, h * .70f), style = Stroke(sw))
        drawCircle(tint, w * .22f, Offset(w * .76f, h * .70f), style = Stroke(sw))
        drawLine(tint, Offset(w * .24f, h * .70f), Offset(w * .46f, h * .38f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * .46f, h * .38f), Offset(w * .76f, h * .70f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * .46f, h * .38f), Offset(w * .66f, h * .38f), sw, StrokeCap.Round)
    }
}

@Composable
internal fun DepartureLine(it: Moovit.Itinerary, r: Moovit.Resolved, now: Long) {
    val taxi = it.legs.take(2).firstOrNull { l -> l.kind == Moovit.LegKind.TAXI }
    if (taxi != null) {
        val mins = (((taxi.dep - now) + 59) / 60).coerceAtLeast(0)
        Text(
            T(
                "Pickup in $mins ${if (mins == 1L) "min" else "mins"}",
                "איסוף בעוד $mins דק׳",
            ),
            fontSize = 13.sp, color = K.dim,
        )
        return
    }
    val rideIndex = it.legs.indexOfFirst { leg -> leg.kind == Moovit.LegKind.RIDE }
    val ride = it.legs.getOrNull(rideIndex)
    val wait = it.legs.getOrNull(rideIndex - 1)?.takeIf { leg -> leg.kind == Moovit.LegKind.WAIT }
    val stop = (wait?.fromStop ?: ride?.fromStop)?.takeIf { id -> id > 0 }?.let { id -> r.stopName(id) }
    val deps = ride?.let { leg -> Moovit.boardingOptions(leg, wait).flatMap { (option, boarding) ->
        r.departures(option, boarding)
    } }.orEmpty()
    val fare = if (it.fare >= 0) "%s%.2f".format(it.currency.ifBlank { "" }, it.fare / 100.0) else null
    // A trip in the past ("Earlier"): its planned times, as clock times. Only when nothing the card
    // can board is still ahead: with "13 / 5", the 13 having left says nothing about the 5.
    if (ride != null && r.gone(ride) && deps.none { d -> d.timeUtc >= now - 60 }) {
        val hm = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
        val times = deps.map { d -> d.timeUtc }.filter { t -> t > 0 }.distinct().sorted().take(3)
            .ifEmpty { listOf(ride.dep) }
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = K.dim)) { append(T("Planned ", "מתוכנן ")) }
                withStyle(SpanStyle(color = K.text, fontWeight = FontWeight.Medium)) {
                    append(times.joinToString(", ") { t -> hm.format(java.util.Date(t * 1000)) })
                }
                if (stop != null) withStyle(SpanStyle(color = K.dim)) { append(T(" from ", " מ־")); append(stop) }
                if (fare != null) withStyle(SpanStyle(color = K.dim)) { append(" • $fare") }
            },
            fontSize = 13.sp, color = K.dim, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        return
    }
    val (labels, allMinutes) = departLabels(deps, now)

    if (labels.isEmpty() && stop == null && fare == null) return
    val lead = labels.firstOrNull()?.dep
    Text(
        buildAnnotatedString {
            // "Leaves now", or "Leaves now, then in 15, 36 mins": never "in now mins". And "Leaves at 05:21".
            val leavesNow = labels.firstOrNull()?.now == true
            val atClock = labels.firstOrNull()?.clock == true
            if (labels.isNotEmpty()) {
                withStyle(SpanStyle(color = K.dim)) {
                    append(
                        if (leavesNow) T("Leaves ", "יציאה ") else if (atClock) T("Leaves at ", "יציאה בשעה ")
                        else T("Leaves in ", "יציאה בעוד "),
                    )
                }
                if (lead != null && depMark(lead) != DepMark.NONE) appendInlineContent(MARK, "·")
            }
            labels.forEachIndexed { i, l ->
                if (i > 0) withStyle(SpanStyle(color = K.dim)) {
                    append(if (i == 1 && leavesNow) T(", then in ", ", ואז בעוד ") else ", ")
                }
                withStyle(SpanStyle(color = depColour(l.dep), fontWeight = FontWeight.Medium)) {
                    append(l.text)
                }
            }
            if (allMinutes && labels.any { l -> !l.now }) {
                withStyle(SpanStyle(color = K.dim)) { append(T(" mins", " דק׳")) }
            }
            if (stop != null) {
                withStyle(SpanStyle(color = K.dim)) {
                    append(if (labels.isEmpty()) T("From ", "מ־") else T(" from ", " מ־"))
                    append(stop)
                }
            }
            if (fare != null) withStyle(SpanStyle(color = K.dim)) { append(" • $fare") }
        },
        inlineContent = mapOf(
            MARK to InlineTextContent(
                Placeholder(13.sp, 13.sp, PlaceholderVerticalAlign.TextCenter),
            ) {
                lead?.let { DepMarkGlyph(it, 13.dp) }
            },
        ),
        fontSize = 13.sp, color = K.dim, lineHeight = 18.sp,
        maxLines = 2, overflow = TextOverflow.Ellipsis,
    )
}

private const val MARK = "mark"

private fun cardChips(it: Moovit.Itinerary): List<Pair<String, String>> {
    val out = ArrayList<Pair<String, String>>(2)
    if (it.accessible) out.add("access" to T("Step-free", "נגיש לנכים"))
    if (Shown.co2 && it.co2g >= 0) out.add("co2" to co2(it.co2g))
    return out
}

@Composable
private fun InfoChip(kind: String, label: String) {
    val co2 = kind == "co2"
    Row(
        Modifier.panel(999.dp)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (kind) {
            "access" -> { AccessibleGlyph(); Spacer(Modifier.width(5.dp)) }
            "co2" -> { GlobeGlyph(); Spacer(Modifier.width(5.dp)) }
        }
        Text(label, fontSize = 12.sp, color = if (co2) K.text else K.muted)
    }
}

@Composable
internal fun GlobeGlyph(
    tint: Color = K.muted,
    cut: Color = K.co2Pill,
    size: androidx.compose.ui.unit.Dp = 13.dp,
) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val r = w * .5f
        drawCircle(tint, r, Offset(r, r))
        val sw = w * .085f
        drawLine(cut, Offset(r, w * .06f), Offset(r, w * .94f), sw)
        drawLine(cut, Offset(w * .10f, w * .36f), Offset(w * .90f, w * .36f), sw)
        drawLine(cut, Offset(w * .10f, w * .64f), Offset(w * .90f, w * .64f), sw)
    }
}


/** Words for a departure's state, matching the colours and marks in the app. */
fun depStateLabel(d: Moovit.Departure): String = when {
    d.state == Moovit.TimeState.OUT_OF_SHAPE -> T("Off route", "מחוץ למסלול")
    d.state == Moovit.TimeState.REAL_TIME_DROPPED -> T("Live lost", "זמן אמת אבד")
    d.delayed -> T("Delayed", "מתעכב")
    d.state == Moovit.TimeState.REAL_TIME_LOW -> T("Live (weak)", "בזמן אמת (חלש)")
    d.live -> T("Live", "בזמן אמת")
    d.lost -> T("Lost signal", "האות אבד")
    d.estimated -> T("Live position", "מיקום בזמן אמת")
    else -> T("Scheduled", "מתוזמן")
}
