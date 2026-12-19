package uk.noammm.kav.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import uk.noammm.kav.Beta
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.cos

const val FLAG_LIME_PARKING = "lime_parking"

/**
 * Where a scooter or bike may be left in Tel Aviv: Lime's marked parking spots and the zones where
 * parking isn't allowed, from Lime's open feed (GBFS: no key, no account, nothing about you is
 * sent). Shown on the trip map of a route you ride yourself.
 *
 * The feed is read as the GBFS format describes it (2.x and 3.0 both), kept on the phone for a
 * day, and an older copy is used when the network fails.
 */
object LimeParking {
    private const val FEED = "https://data.lime.bike/api/partners/v2/gbfs/tel_aviv"
    private const val KEEP_MS = 24 * 3600_000L
    /** A zone wider and taller than this is the whole service area rather than a place to avoid. */
    private const val CITY_M = 4_000.0

    val on: Boolean get() = Beta.flag(FLAG_LIME_PARKING)

    class Spot(val id: String, val name: String, val lat: Double, val lon: Double)

    /** One area where a ride can't end: its outline first, then any holes in it. */
    class Zone(val rings: List<List<Pair<Double, Double>>>) {
        val south = rings.first().minOf { it.first }
        val north = rings.first().maxOf { it.first }
        val west = rings.first().minOf { it.second }
        val east = rings.first().maxOf { it.second }

        fun holds(lat: Double, lon: Double): Boolean =
            lat in south..north && lon in west..east &&
                inRing(lat, lon, rings.first()) && rings.drop(1).none { inRing(lat, lon, it) }
    }

    class Data(val spots: List<Spot>, val zones: List<Zone>) {
        /** The spot nearest a point, and how far it is in metres. */
        fun nearest(lat: Double, lon: Double): Pair<Spot, Double>? =
            spots.minByOrNull { flatMetres(lat, lon, it.lat, it.lon) }?.let { it to flatMetres(lat, lon, it.lat, it.lon) }

        fun noParkingAt(lat: Double, lon: Double): Boolean = zones.any { it.holds(lat, lon) }

        /** What lies within [pad] metres of the box around [points]: all a trip's map needs. */
        fun around(points: List<Pair<Double, Double>>, pad: Double): Data {
            if (points.isEmpty()) return Data(emptyList(), emptyList())
            val dLat = pad / 111_320.0
            val dLon = pad / (111_320.0 * cos(Math.toRadians(points.first().first)))
            val s = points.minOf { it.first } - dLat
            val n = points.maxOf { it.first } + dLat
            val w = points.minOf { it.second } - dLon
            val e = points.maxOf { it.second } + dLon
            return Data(
                spots.filter { it.lat in s..n && it.lon in w..e },
                zones.filter { it.north >= s && it.south <= n && it.east >= w && it.west <= e },
            )
        }
    }

    @Volatile private var held: Data? = null
    @Volatile private var heldAt = 0L
    private val loading = Mutex()

    /** The spots and zones: from memory, else the phone's copy (a day old at most), else Lime. Null when none can be had. */
    suspend fun load(ctx: Context): Data? = withContext(Dispatchers.IO) {
        loading.withLock {
            val now = System.currentTimeMillis()
            held?.takeIf { now - heldAt < KEEP_MS }?.let { return@withLock it }
            val dir = File(ctx.applicationContext.filesDir, "lime").apply { mkdirs() }
            val stationsFile = File(dir, "stations.json")
            val zonesFile = File(dir, "zones.json")
            fun fromDisk(): Data? = runCatching {
                Data(parseSpots(stationsFile.readText()), parseZones(zonesFile.readText()))
            }.getOrNull()?.takeIf { it.spots.isNotEmpty() }

            if (stationsFile.exists() && now - stationsFile.lastModified() < KEEP_MS) {
                fromDisk()?.let { held = it; heldAt = stationsFile.lastModified(); return@withLock it }
            }
            val fetched = runCatching {
                val feeds = runCatching { parseFeeds(get("$FEED/gbfs.json")) }.getOrDefault(emptyMap())
                val stations = get(feeds["station_information"] ?: "$FEED/station_information.json")
                // The zones are an extra: without them the spots still show.
                val zones = runCatching { get(feeds["geofencing_zones"] ?: "$FEED/geofencing_zones.json") }.getOrDefault("")
                val data = Data(parseSpots(stations), if (zones.isBlank()) emptyList() else parseZones(zones))
                if (data.spots.isEmpty()) throw RuntimeException("no stations in the feed")
                stationsFile.writeText(stations)
                zonesFile.writeText(zones)
                Beta.log("lime_parking", "spots" to data.spots.size, "zones" to data.zones.size,
                    "feeds" to feeds.keys.sorted().joinToString(","), "kb" to (stations.length + zones.length) / 1024)
                data
            }.onFailure {
                Beta.log("lime_parking", "error" to (it.javaClass.simpleName + ": " + it.message.orEmpty().take(120)))
            }.getOrNull()
            // No network: yesterday's spots are still where they were.
            (fetched ?: fromDisk())?.also { held = it; heldAt = if (fetched != null) now else now - KEEP_MS + 600_000 }
        }
    }

    private fun get(url: String): String {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 20_000
            setRequestProperty("User-Agent", "Kav")
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (c.responseCode != 200) throw RuntimeException("HTTP ${c.responseCode} from ${URL(url).host}")
            return c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        } finally {
            c.disconnect()
        }
    }

    /** gbfs.json: each feed's address by name. 2.x lists them per language, 3.0 in one list. */
    internal fun parseFeeds(json: String): Map<String, String> {
        val data = JSONObject(json).optJSONObject("data") ?: return emptyMap()
        val lists = ArrayList<JSONArray>()
        data.optJSONArray("feeds")?.let { lists.add(it) }
        for (k in data.keys()) data.optJSONObject(k)?.optJSONArray("feeds")?.let { lists.add(it) }
        val out = LinkedHashMap<String, String>()
        for (list in lists) for (i in 0 until list.length()) {
            val f = list.optJSONObject(i) ?: continue
            val name = f.optString("name"); val url = f.optString("url")
            if (name.isNotBlank() && url.startsWith("https://") && name !in out) out[name] = url
        }
        return out
    }

    /** station_information: the parking spots. */
    internal fun parseSpots(json: String): List<Spot> {
        val list = JSONObject(json).optJSONObject("data")?.optJSONArray("stations") ?: return emptyList()
        val out = ArrayList<Spot>(list.length())
        for (i in 0 until list.length()) {
            val s = list.optJSONObject(i) ?: continue
            val lat = s.optDouble("lat"); val lon = s.optDouble("lon")
            if (lat.isNaN() || lon.isNaN() || (lat == 0.0 && lon == 0.0)) continue
            out.add(Spot(s.optString("station_id"), name(s.opt("name")), lat, lon))
        }
        return out
    }

    /** A name is plain text in 2.x and a list of {text, language} in 3.0. */
    private fun name(v: Any?): String = when (v) {
        is String -> v
        is JSONArray -> (0 until v.length()).firstNotNullOfOrNull { v.optJSONObject(it)?.optString("text")?.takeIf { t -> t.isNotBlank() } }.orEmpty()
        else -> ""
    }

    /**
     * geofencing_zones: the areas where a ride can't end. Slow zones and zones that only say
     * "park at a marked spot" aren't kept, nor is one the size of the city.
     */
    internal fun parseZones(json: String): List<Zone> {
        val features = JSONObject(json).optJSONObject("data")?.optJSONObject("geofencing_zones")?.optJSONArray("features")
            ?: return emptyList()
        val out = ArrayList<Zone>()
        for (i in 0 until features.length()) {
            val f = features.optJSONObject(i) ?: continue
            if (!noParking(f.optJSONObject("properties")?.optJSONArray("rules"))) continue
            val g = f.optJSONObject("geometry") ?: continue
            val coords = g.optJSONArray("coordinates") ?: continue
            val polygons = when (g.optString("type")) {
                "Polygon" -> listOf(coords)
                "MultiPolygon" -> (0 until coords.length()).mapNotNull { coords.optJSONArray(it) }
                else -> emptyList()
            }
            for (p in polygons) {
                val rings = (0 until p.length()).mapNotNull { r -> p.optJSONArray(r)?.let(::ring) }.filter { it.size >= 3 }
                if (rings.isEmpty()) continue
                val z = Zone(rings)
                val tall = flatMetres(z.south, z.west, z.north, z.west)
                val wide = flatMetres(z.south, z.west, z.south, z.east)
                if (tall > CITY_M && wide > CITY_M) continue
                out.add(z)
            }
        }
        return out
    }

    /** GeoJSON points are [longitude, latitude]. */
    private fun ring(a: JSONArray): List<Pair<Double, Double>> = (0 until a.length()).mapNotNull { i ->
        val p = a.optJSONArray(i) ?: return@mapNotNull null
        val lon = p.optDouble(0); val lat = p.optDouble(1)
        if (lat.isNaN() || lon.isNaN()) null else lat to lon
    }

    /**
     * Does a zone's rule forbid ending a ride there? The first rule is the one that applies.
     * 2.x says ride_allowed, 3.0 ride_end_allowed; ride_through_allowed false is a zone you may
     * not even ride through, so not park in either.
     */
    private fun noParking(rules: JSONArray?): Boolean {
        val r = rules?.optJSONObject(0) ?: return false
        if (r.has("ride_through_allowed") && !r.optBoolean("ride_through_allowed", true)) return true
        // "Only at marked spots in this zone" is the rule of the whole city, not a place to avoid.
        if (r.optBoolean("station_parking", false)) return false
        if (r.has("ride_end_allowed")) return !r.optBoolean("ride_end_allowed", true)
        if (r.has("ride_allowed")) return !r.optBoolean("ride_allowed", true)
        return false
    }

    private fun inRing(lat: Double, lon: Double, ring: List<Pair<Double, Double>>): Boolean {
        var inside = false
        var j = ring.size - 1
        for (i in ring.indices) {
            val (yi, xi) = ring[i]; val (yj, xj) = ring[j]
            if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /** Metres between two nearby points; flat-earth is exact enough across a city. */
    internal fun flatMetres(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val dy = (la2 - la1) * 111_320.0
        val dx = (lo2 - lo1) * 111_320.0 * cos(Math.toRadians((la1 + la2) / 2))
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }
}
