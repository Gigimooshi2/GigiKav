package uk.noammm.kav.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uk.noammm.kav.data.Moovit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Kav Beta: "Warm mode", the routes with the least time out in the open first, in their own look. */
const val FLAG_WARM_MODE = "warm_mode"

/**
 * Warm mode: for a cold or wet day. Every route is weighed by the minutes you'd spend outside and the
 * list is put in that order, each card saying how long that is.
 *
 * Outside is: walking (not the walks inside a station), cycling, and waiting at a bus or light-rail
 * stop. Not outside: riding, a taxi, and waiting for a train (stations are roofed). Kav can't tell
 * which bus stops have a shelter, so every one counts as outside.
 */
object Warm {
    val available: Boolean get() = uk.noammm.kav.Beta.flag(FLAG_WARM_MODE)

    var chosen by mutableStateOf(false)
        private set
    val on: Boolean get() = available && chosen

    private fun store(ctx: Context) = ctx.getSharedPreferences("kav_beta", Context.MODE_PRIVATE)
    fun load(ctx: Context) { chosen = store(ctx).getBoolean("warmMode", false) }
    fun set(ctx: Context, value: Boolean) {
        chosen = value
        store(ctx).edit().putBoolean("warmMode", value).apply()
        uk.noammm.kav.Beta.log("warm_mode", "on" to value)
    }

    class Outside(val walk: Int, val wait: Int, val cycle: Int, val shelteredWait: Int) {
        val total get() = walk + wait + cycle
    }

    fun outside(t: Moovit.Itinerary, r: Moovit.Resolved): Outside {
        var walk = 0; var wait = 0; var cycle = 0; var sheltered = 0
        t.legs.forEachIndexed { i, leg ->
            when (leg.kind) {
                Moovit.LegKind.WALK -> if (!leg.pathway) walk += leg.minutes
                Moovit.LegKind.BIKE -> cycle += leg.minutes
                Moovit.LegKind.RIDE -> {
                    // The wait before this ride: from getting to the stop (the end of whatever came
                    // before) until it leaves. Where you wait depends on what for: a train's platform
                    // is under a roof.
                    val before = t.legs.take(i).lastOrNull { it.kind != Moovit.LegKind.WAIT }
                    val waitLeg = t.legs.getOrNull(i - 1)?.takeIf { it.kind == Moovit.LegKind.WAIT }
                    val from = before?.arr?.takeIf { it > 0 } ?: if (before == null) t.dep else 0L
                    val mins = if (from > 0 && leg.dep > 0) ((leg.dep - from).coerceAtLeast(0) + 30).toInt() / 60
                        else waitLeg?.minutes ?: 0
                    val mode = legMode(leg, r)
                    if (mode == Mode.TRAIN || mode == Mode.SUBWAY) sheltered += mins else wait += mins
                }
                else -> {}
            }
        }
        return Outside(walk, wait, cycle, sheltered)
    }

    /** Least time outside first; between equals, the quicker trip. */
    fun sorted(list: List<Moovit.Itinerary>, r: Moovit.Resolved): List<Moovit.Itinerary> =
        list.sortedWith(compareBy({ outside(it, r).total }, { it.durationMin })).also { out ->
            // For judging the experiment: what each route's minutes outside came to.
            uk.noammm.kav.Beta.log("warm_list", "routes" to out.take(6).joinToString(" | ") { t ->
                val o = outside(t, r)
                t.rides.joinToString(">") { it.shortName } + " out ${o.total} (walk ${o.walk}, wait ${o.wait}, cycle ${o.cycle}, in-station ${o.shelteredWait}) trip ${t.durationMin}m"
            })
        }

    // Its own colours whatever the app's look: embers on cocoa in the dark, on cream in the light.
    val ember: Color get() = if (K.light) Color(0xFFC9501C) else Color(0xFFFF9B5E)
    val glow: Color get() = if (K.light) Color(0xFFE08A2B) else Color(0xFFFFC46B)
    val card: Brush get() = Brush.linearGradient(
        if (K.light) listOf(Color(0xFFFFF6E8), Color(0xFFFFE2C0)) else listOf(Color(0xFF2C1810), Color(0xFF4B2716)),
    )
    val hearth: Brush get() = Brush.horizontalGradient(
        if (K.light) listOf(Color(0xFFFFD9A8), Color(0xFFFFBE8A)) else listOf(Color(0xFF5A2A12), Color(0xFF7A3A14)),
    )
}

/** The switch, under the "Leave now" row. */
@Composable
fun WarmPill(on: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(999.dp)
    Row(
        Modifier.heightIn(min = 40.dp).clip(shape)
            .then(if (on) Modifier.background(Warm.hearth) else Modifier.border(1.dp, Warm.ember.copy(alpha = .55f), shape))
            .clickable(role = Role.Switch, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.LocalFireDepartment, null, tint = if (on) Warm.glow else Warm.ember, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            if (on) T("Warm mode · on", "מצב חמים · פועל") else T("Warm mode", "מצב חמים"),
            fontSize = 13.sp, color = K.text, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

/** Above the warm list: what the order means. */
@Composable
fun WarmBanner() {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Warm.hearth).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.LocalFireDepartment, null, tint = Warm.glow, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(10.dp))
        Column {
            Text(T("Stay warm", "נשארים בחום"), style = DisplayItalic, fontSize = 17.sp, color = K.text)
            Text(
                T("Least time outside first: walking, and waiting at open stops.", "קודם המסלולים עם הכי מעט זמן בחוץ: הליכה והמתנה בתחנות פתוחות."),
                fontSize = 12.sp, lineHeight = 16.sp, color = K.text.copy(alpha = .8f),
            )
        }
    }
}

private val hm get() = SimpleDateFormat("HH:mm", Locale.US)

/** A route in the warm list: the minutes outside up front, then the route itself. */
@Composable
fun WarmCard(t: Moovit.Itinerary, r: Moovit.Resolved, warmest: Boolean, onClick: () -> Unit) {
    val now = System.currentTimeMillis() / 1000
    val o = Warm.outside(t, r)
    val shape = RoundedCornerShape(K.rCard)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(Warm.card)
            .border(if (warmest) 1.5.dp else 1.dp, Warm.ember.copy(alpha = if (warmest) .8f else .3f), shape)
            .clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier.widthIn(min = 96.dp).padding(start = 12.dp, top = 12.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Rounded.LocalFireDepartment, null, tint = if (warmest) Warm.glow else Warm.ember, modifier = Modifier.size(20.dp))
            Text("${o.total}", fontSize = 30.sp, lineHeight = 34.sp, color = K.text, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(T("min outside", "דק׳ בחוץ"), fontSize = 11.sp, color = Warm.ember, fontWeight = FontWeight.Medium, maxLines = 1)
        }
        Column(Modifier.weight(1f).padding(start = K.gap3, end = K.gap3, top = K.gap3, bottom = K.gap3)) {
            if (warmest) Text(
                T("Warmest way", "הדרך הכי חמימה"), fontSize = 11.sp, color = Warm.glow, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            RouteStrip(t, r)
            Spacer(Modifier.height(K.gap2))
            DepartureLine(t, r, now)
            Spacer(Modifier.height(K.gap2))
            // What the minutes outside are made of.
            val parts = listOfNotNull(
                T("walk ${o.walk} min", "הליכה ${o.walk} דק׳").takeIf { o.walk > 0 },
                T("wait at the stop ${o.wait} min", "המתנה בתחנה ${o.wait} דק׳").takeIf { o.wait > 0 },
                T("cycle ${o.cycle} min", "רכיבה ${o.cycle} דק׳").takeIf { o.cycle > 0 },
            )
            Text(
                if (parts.isEmpty()) T("No time outside", "בלי זמן בחוץ") else parts.joinToString(" · "),
                fontSize = 12.sp, lineHeight = 16.sp, color = K.text.copy(alpha = .85f),
            )
            if (o.shelteredWait > 0) Text(
                T("plus ${o.shelteredWait} min waiting in the station", "ועוד ${o.shelteredWait} דק׳ המתנה בתוך התחנה"),
                fontSize = 12.sp, lineHeight = 16.sp, color = K.dim,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                T.ltr("${hm.format(Date(t.dep * 1000))} – ${hm.format(Date(t.arr * 1000))}") + " · " + dur(t.durationMin * 60),
                fontSize = 12.sp, color = K.dim,
            )
        }
    }
}
