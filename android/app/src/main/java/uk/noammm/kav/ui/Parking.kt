package uk.noammm.kav.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.Canvas
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocalParking
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uk.noammm.kav.Beta
import uk.noammm.kav.data.LimeParking
import uk.noammm.kav.data.Moovit

/** Lime's own green, so its spots read as Lime's and not as a live bus. */
internal val LimeGreen = Color(0xFF8BD400)

/** How far around a ride's line the map shows parking, and how far from its end a spot still counts as "near". */
private const val AROUND_M = 500.0
internal const val PARK_NEAR_M = 400.0
/** Further than this from every spot, the ride isn't in Lime's area at all: say nothing. */
private const val LIME_AREA_M = 2_000.0

/**
 * Parking for a ride of your own (bike or scooter): what's around its line, and what's at its end.
 */
internal class RideParking(
    val around: LimeParking.Data,
    val end: Pair<Double, Double>,
    /** The spot nearest the end of the ride and its distance in metres; null outside Lime's area. */
    val nearest: Pair<LimeParking.Spot, Double>?,
    val endInNoParking: Boolean,
)

/** Where the riding in these legs ends: there you have to leave the bike or scooter. */
internal fun rideEnd(legs: List<Moovit.Leg>): Pair<Double, Double>? =
    legs.lastOrNull { it.kind == Moovit.LegKind.BIKE && it.shape.isNotEmpty() }?.shape?.lastOrNull()

internal fun rideParking(all: LimeParking.Data, legs: List<Moovit.Leg>): RideParking? {
    val end = rideEnd(legs) ?: return null
    val nearest = all.nearest(end.first, end.second)?.takeIf { it.second <= LIME_AREA_M } ?: return null
    val line = legs.filter { it.kind == Moovit.LegKind.BIKE }.flatMap { it.shape }
    return RideParking(all.around(line, AROUND_M), end, nearest, all.noParkingAt(end.first, end.second))
}

/** Null until loaded, and for a trip with no riding of your own in it (or with the switch off). */
@Composable
internal fun rememberRideParking(legs: List<Moovit.Leg>): RideParking? {
    val end = rideEnd(legs)
    if (end == null || !LimeParking.on) return null
    val ctx = LocalContext.current.applicationContext
    val found by produceState<RideParking?>(null, end) {
        value = LimeParking.load(ctx)?.let { rideParking(it, legs) }
        value?.let {
            Beta.log("lime_ride", "spots" to it.around.spots.size, "zones" to it.around.zones.size,
                "nearest_m" to it.nearest?.second?.toInt(), "end_no_parking" to it.endInNoParking)
        }
    }
    return found
}

/** The parking on the trip map: no-parking areas underneath, a P on each spot, the one nearest the end larger. */
internal fun parkingAreas(p: RideParking?): List<MapArea> = p?.around?.zones.orEmpty().map {
    MapArea(it.rings, K.critical.copy(alpha = .16f), K.critical.copy(alpha = .55f))
}

private fun parkingIconName(best: Boolean) = "kav-parking${if (best) "-best" else ""}-${K.bg.toArgb()}"

/** The nearest one last: drawn over any others beside it. */
internal fun parkingMarks(p: RideParking?): List<MapMarker> {
    p ?: return emptyList()
    val best = p.nearest?.takeIf { it.second <= PARK_NEAR_M }?.first
    return p.around.spots.filter { it !== best }.map { MapMarker(it.lat, it.lon, parkingIconName(false)) } +
        listOfNotNull(best?.let { MapMarker(it.lat, it.lon, parkingIconName(true)) })
}

/** The icons [parkingMarks] uses, at their size with the map zoomed in on a street. */
internal fun parkingIcons(p: RideParking?, sign: Painter, density: Density, dir: LayoutDirection): Map<String, ImageBitmap> {
    p ?: return emptyMap()
    return with(density) {
        val edge = 1.6f.dp.toPx(); val halo = 40.dp.toPx()
        mapOf(
            mapIcon(parkingIconName(false), 20.dp.toPx(), 20.dp.toPx(), density, dir) { parkingSign(sign, size.width, edge) },
            mapIcon(parkingIconName(true), halo, halo, density, dir) {
                drawCircle(LimeGreen.copy(alpha = .28f))
                parkingSign(sign, 27.dp.toPx(), edge)
            },
        )
    }
}

/** A P on Lime's green, [across] wide with its [edge], in the middle. The green is the same in light and dark, so the P is too. */
private fun DrawScope.parkingSign(sign: Painter, across: Float, edge: Float) {
    if (edge > 0) drawCircle(K.bg, across / 2)
    val disc = across - 2 * edge
    drawCircle(LimeGreen, disc / 2)
    val g = disc * .86f
    translate((size.width - g) / 2, (size.height - g) / 2) {
        with(sign) { draw(Size(g, g), colorFilter = ColorFilter.tint(Color(0xFF101012))) }
    }
}

/** Under a cycling step: where to leave the bike or scooter at the end, and what the map's marks mean. */
@Composable
internal fun ParkingNote(p: RideParking?) {
    p ?: return
    Column {
        Spacer(Modifier.height(K.gap2))
        if (p.endInNoParking) {
            Text(
                T("The end of this ride is in a no-parking zone", "סוף הרכיבה נמצא באזור שאסור לחנות בו"),
                fontSize = 13.sp, color = K.critical,
            )
            Spacer(Modifier.height(2.dp))
        }
        val (spot, far) = p.nearest ?: return@Column
        Row(verticalAlignment = Alignment.CenterVertically) {
            val sign = rememberVectorPainter(Icons.Rounded.LocalParking)
            Canvas(Modifier.size(15.dp)) { parkingSign(sign, size.width, 0f) }
            Spacer(Modifier.width(6.dp))
            val where = distanceLabel(far) + spot.name.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
            Text(
                if (far <= PARK_NEAR_M) T("Lime parking nearest the end: $where", "חניית Lime הקרובה לסוף הרכיבה: $where")
                else T("No Lime parking by the end; the nearest is $where", "אין חניית Lime ליד סוף הרכיבה; הקרובה ביותר: $where"),
                fontSize = 13.sp, color = K.text,
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            if (p.around.zones.isEmpty()) T("The green P signs on the map are Lime parking spots.", "סימני ה-P הירוקים במפה הם חניות Lime.")
            else T("On the map: green P signs are Lime parking spots, red areas are no-parking.", "במפה: סימני ה-P הירוקים הם חניות Lime, והאזורים האדומים אסורים בחנייה."),
            fontSize = 12.sp, color = K.dim,
        )
    }
}
