package uk.noammm.kav.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uk.noammm.kav.Beta
import uk.noammm.kav.data.Moovit

/** Google Maps' travel modes, as its navigation link spells them. */
internal const val MAPS_SCOOTER = "l"   // "two-wheeler": scooters and motorcycles
internal const val MAPS_BICYCLE = "b"
internal const val MAPS_WALK = "w"

/** The link that starts Google Maps' turn-by-turn to a point, straight away. */
internal fun mapsNavUri(dest: Pair<Double, Double>, mode: String) =
    "google.navigation:q=${dest.first},${dest.second}&mode=$mode"

/** The same trip as a web link, for a phone without the Maps app: any browser (or other maps app) opens it. */
internal fun mapsWebUri(dest: Pair<Double, Double>, mode: String): String {
    val travel = when (mode) {
        MAPS_SCOOTER -> "two-wheeler"
        MAPS_BICYCLE -> "bicycling"
        else -> "walking"
    }
    return "https://www.google.com/maps/dir/?api=1&destination=${dest.first},${dest.second}&travelmode=$travel&dir_action=navigate"
}

/** Hands a trip off to Google Maps' turn-by-turn, from where you are to [dest]. */
internal fun navigateInMaps(context: Context, dest: Pair<Double, Double>, mode: String) {
    val via = try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(mapsNavUri(dest, mode))).setPackage("com.google.android.apps.maps"),
        )
        "app"
    } catch (_: ActivityNotFoundException) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(mapsWebUri(dest, mode))))
            "web"
        }.getOrElse {
            Toast.makeText(context, T("Install Google Maps to navigate.", "יש להתקין את Google Maps כדי לנווט."), Toast.LENGTH_LONG).show()
            "none"
        }
    }
    Beta.log("maps_nav", "mode" to mode, "via" to via)
}

@Composable
private fun MapsPill(label: String, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.heightIn(min = 48.dp).glassSurface(24.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            label, fontSize = 13.sp, color = if (enabled) K.text else K.dim, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
        )
        if (enabled) Text("↗", fontSize = 16.sp, color = K.muted)
    }
}

/** Hands a leg off to Google Maps turn-by-turn. mode: [MAPS_BICYCLE], [MAPS_WALK]... */
@Composable
fun GoogleMapsButton(dest: Pair<Double, Double>?, mode: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    MapsPill(
        if (dest == null) T("Destination unavailable", "היעד לא זמין") else T("Navigate in Google Maps", "ניווט ב-Google Maps"),
        enabled = dest != null, modifier = modifier,
    ) { dest?.let { navigateInMaps(context, it, mode) } }
}

/**
 * For a route you ride yourself (your own bike or scooter): one tap starts Google Maps'
 * navigation to its end. Two ways, because Kav can't tell which Maps offers here: its scooter
 * ("two-wheeler") routing isn't in every country, and where it's missing Maps falls back to its
 * own choice; the bicycle route (bike lanes) is always there.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MapsRideButtons(dest: Pair<Double, Double>, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        MapsPill(T("Scooter in Google Maps", "קורקינט ב-Google Maps")) { navigateInMaps(context, dest, MAPS_SCOOTER) }
        MapsPill(T("Bicycle route", "מסלול אופניים")) { navigateInMaps(context, dest, MAPS_BICYCLE) }
    }
}

/**
 * Where a route you ride all the way yourself ends, or null for any other route: one with a bus,
 * train or taxi in it isn't one Google Maps can simply take over. [dest] is the place searched
 * for, when known; else the end of the route's own line.
 */
internal fun selfRideEnd(t: Moovit.Itinerary, dest: Pair<Double, Double>?): Pair<Double, Double>? {
    if (t.legs.none { it.kind == Moovit.LegKind.BIKE }) return null
    if (t.legs.any { it.kind == Moovit.LegKind.RIDE || it.kind == Moovit.LegKind.TAXI }) return null
    return dest ?: t.legs.lastOrNull { it.shape.isNotEmpty() }?.shape?.lastOrNull()
}
