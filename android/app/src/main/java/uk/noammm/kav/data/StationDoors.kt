package uk.noammm.kav.data

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.cos

/**
 * Which station entrance/exit a walk uses. Moovit only gives the point where the walk leaves (or
 * enters) the station; OpenStreetMap has the doors mapped with their letter and street. Looked up
 * once per door and kept on the phone. Sends OSM only the door's position, never yours.
 */
object StationDoors {
    /** "lat,lon" -> label ("" = looked up, nothing mapped there). Compose state, so screens redraw. */
    val names = mutableStateMapOf<String, String>()
    private val inFlight = HashSet<String>()

    fun key(p: Pair<Double, Double>) = "%.5f,%.5f".format(java.util.Locale.US, p.first, p.second)

    fun label(p: Pair<Double, Double>?): String? = p?.let { names[key(it)] }?.takeIf { it.isNotBlank() }

    suspend fun lookup(ctx: Context, p: Pair<Double, Double>) {
        val k = key(p)
        if (names.containsKey(k)) return
        val prefs = ctx.getSharedPreferences("kav_doors", Context.MODE_PRIVATE)
        prefs.getString(k, null)?.let { names[k] = it; return }
        synchronized(inFlight) { if (!inFlight.add(k)) return }
        try {
            val found = withContext(Dispatchers.IO) { fetch(p) } ?: return   // network error: try again later
            names[k] = found
            prefs.edit().putString(k, found).apply()
        } finally {
            synchronized(inFlight) { inFlight.remove(k) }
        }
    }

    /** Key for [lookupAlong]: the station and the far end of the stretch of walk looked at. */
    fun alongKey(station: Pair<Double, Double>, path: List<Pair<Double, Double>>) =
        "along:" + key(station) + ":" + (path.lastOrNull()?.let { key(it) } ?: "")

    /**
     * No door from Moovit (the light rail's walks often come without one): the station's mapped door
     * that [path], the start (or end) of the walk at the station, passes through. Only the station's
     * position and the path's points near it go to OSM.
     */
    suspend fun lookupAlong(ctx: Context, station: Pair<Double, Double>, path: List<Pair<Double, Double>>) {
        if (path.size < 2) return
        val k = alongKey(station, path)
        if (names.containsKey(k)) return
        val prefs = ctx.getSharedPreferences("kav_doors", Context.MODE_PRIVATE)
        prefs.getString(k, null)?.let { names[k] = it; return }
        synchronized(inFlight) { if (!inFlight.add(k)) return }
        try {
            val found = withContext(Dispatchers.IO) { fetchAlong(station, path) } ?: return
            names[k] = found
            prefs.edit().putString(k, found).apply()
        } finally {
            synchronized(inFlight) { inFlight.remove(k) }
        }
    }

    private fun fetchAlong(station: Pair<Double, Double>, path: List<Pair<Double, Double>>): String? = runCatching {
        val (lat, lon) = station
        val q = "[out:json][timeout:8];(" +
            "node(around:250,$lat,$lon)[railway=subway_entrance];" +
            "node(around:250,$lat,$lon)[railway=train_station_entrance];" +
            "node(around:250,$lat,$lon)[entrance][public_transport];" +
            ");out;"
        val c = (URL("https://overpass-api.de/api/interpreter?data=" + URLEncoder.encode(q, "UTF-8"))
            .openConnection() as HttpURLConnection).apply {
            connectTimeout = 6000; readTimeout = 10000
            setRequestProperty("User-Agent", "GigiKav (station exits)")
        }
        if (c.responseCode != 200) return null
        val arr = JSONObject(c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }).optJSONArray("elements")
            ?: return ""
        val kx = 111_000 * cos(Math.toRadians(lat)); val ky = 111_000.0
        fun toPathM(la: Double, lo: Double): Double {
            var best = Double.MAX_VALUE
            for (i in 0 until path.lastIndex) {
                val ax = (path[i].second - lon) * kx; val ay = (path[i].first - lat) * ky
                val bx = (path[i + 1].second - lon) * kx; val by = (path[i + 1].first - lat) * ky
                val px = (lo - lon) * kx; val py = (la - lat) * ky
                val dx = bx - ax; val dy = by - ay
                val len2 = dx * dx + dy * dy
                val t = if (len2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
                best = minOf(best, Math.hypot(px - (ax + t * dx), py - (ay + t * dy)))
            }
            return best
        }
        var best: Pair<Double, String>? = null
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            val text = labelOf(e.optJSONObject("tags") ?: continue) ?: continue
            val d = toPathM(e.optDouble("lat"), e.optDouble("lon"))
            if (d <= 40 && (best == null || d < best.first)) best = d to text
        }
        best?.second ?: ""
    }.getOrNull()

    private fun labelOf(tags: JSONObject): String? {
        val he = uk.noammm.kav.ui.T.rtl
        val ref = tags.optString("ref").trim()
        val name = (if (he) tags.optString("name:he") else tags.optString("name:en")).ifBlank { tags.optString("name") }.trim()
        return when {
            ref.isNotEmpty() && name.isNotEmpty() && !name.contains(ref) -> "$ref · $name"
            name.isNotEmpty() -> name
            ref.isNotEmpty() -> ref
            else -> null
        }
    }

    private fun fetch(p: Pair<Double, Double>): String? = runCatching {
        val (lat, lon) = p
        val q = "[out:json][timeout:8];(" +
            "node(around:40,$lat,$lon)[railway=subway_entrance];" +
            "node(around:40,$lat,$lon)[railway=train_station_entrance];" +
            "node(around:40,$lat,$lon)[entrance][public_transport];" +
            ");out;"
        val c = (URL("https://overpass-api.de/api/interpreter?data=" + URLEncoder.encode(q, "UTF-8"))
            .openConnection() as HttpURLConnection).apply {
            connectTimeout = 6000; readTimeout = 10000
            setRequestProperty("User-Agent", "GigiKav (station exits)")
        }
        if (c.responseCode != 200) return null
        val arr = JSONObject(c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }).optJSONArray("elements")
            ?: return ""
        val he = uk.noammm.kav.ui.T.rtl
        var best: Pair<Double, String>? = null
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            val tags = e.optJSONObject("tags") ?: continue
            val dy = (e.optDouble("lat") - lat) * 111_000
            val dx = (e.optDouble("lon") - lon) * 111_000 * cos(Math.toRadians(lat))
            val d = Math.hypot(dx, dy)
            val ref = tags.optString("ref").trim()
            val name = (if (he) tags.optString("name:he") else tags.optString("name:en"))
                .ifBlank { tags.optString("name") }.trim()
            val text = when {
                ref.isNotEmpty() && name.isNotEmpty() && !name.contains(ref) -> "$ref · $name"
                name.isNotEmpty() -> name
                ref.isNotEmpty() -> ref
                else -> continue
            }
            if (best == null || d < best.first) best = d to text
        }
        best?.second ?: ""
    }.getOrNull()
}
