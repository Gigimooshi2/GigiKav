package uk.noammm.kav.data

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.LocalDate
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Open Bus Stride (hasadna.org.il), the public record of where every bus in Israel reported being: the
 * Ministry of Transport's live feed, saved once a minute and in there two or three minutes later. Open,
 * no key; it's told a line number and a stop, nothing about you. Run by volunteers: ask for little, seldom.
 */
internal object BusArchive {
    /** One bus saying where it is. [ride]: the archive's number of the trip; [start]: when that trip was to set off; [line]: its route's official number. */
    class Report(val ride: Long, val start: Long, val lat: Double, val lon: Double, val at: Long, val line: Int = 0)

    /** A trip the timetable has at a stop: [lineRef] is the official number of the line's route, [at] the planned time. */
    class Planned(val ride: Long, val lineRef: Int, val at: Long, val agency: String, val direction: String = "")

    private const val API = "https://open-bus-stride-api.hasadna.org.il"
    private val zone = ZoneId.of("Asia/Jerusalem")

    /** The timetable's trips of line [number] that you can board at stop [code] between [from] and [to] (utc s). */
    fun planned(code: Int, number: String, from: Long, to: Long): List<Planned> = parsePlanned(get(
        "gtfs_ride_stops/list", "limit" to 300, "gtfs_stop__code" to code, "gtfs_route__route_short_name" to number,
        // A trip after midnight belongs to the day before.
        "gtfs_stop__date_from" to day(from).minusDays(1), "gtfs_stop__date_to" to day(to),
        "arrival_time_from" to iso(from), "arrival_time_to" to iso(to),
    ))

    /** When the timetable's trip [ride] sets off from its first stop. */
    fun startOf(ride: Long): Long? =
        parseTimes(get("gtfs_ride_stops/list", "limit" to 200, "gtfs_ride_ids" to ride), "arrival_time").minOrNull()

    /** What the line's buses reported within [km] of a point between [from] and [to]. */
    fun reports(lineRef: Int, lat: Double, lon: Double, km: Double, from: Long, to: Long): List<Report> = parseReports(get(
        "siri_vehicle_locations/list", "limit" to 5000, "siri_routes__line_ref" to lineRef,
        "recorded_at_time_from" to iso(from), "recorded_at_time_to" to iso(to),
        "lat__greater_or_equal" to lat - km / 110.6, "lat__lower_or_equal" to lat + km / 110.6,
        "lon__greater_or_equal" to lon - km / 94.5, "lon__lower_or_equal" to lon + km / 94.5,
    ))

    /** The starting times of the line's trips that reported anything at all, anywhere. */
    fun starts(lineRef: Int, from: Long, to: Long): List<Long> = parseTimes(get(
        "siri_rides/list", "limit" to 500, "siri_route__line_refs" to lineRef,
        "scheduled_start_time_from" to iso(from), "scheduled_start_time_to" to iso(to),
    ), "scheduled_start_time")

    /** How far the record goes: its last minute that's fully in. */
    fun until(): Long? = parseUntil(get("siri_snapshots/list", "limit" to 5, "order_by" to "id desc"))

    internal fun parsePlanned(json: String): List<Planned> = rows(json).filter { it.optInt("pickup_type") != 1 }.mapNotNull {
        Planned(it.getLong("gtfs_ride_id"), it.getInt("gtfs_route__line_ref"), time(it.optString("arrival_time")) ?: return@mapNotNull null,
            it.optString("gtfs_route__agency_name"), it.optString("gtfs_route__route_direction"))
    }.sortedBy { it.at }

    internal fun parseReports(json: String): List<Report> = rows(json).mapNotNull {
        val lat = it.optDouble("lat"); val lon = it.optDouble("lon")
        if (lat.isNaN() || lon.isNaN() || lat == 0.0) return@mapNotNull null
        Report(it.getLong("siri_ride__id"), time(it.optString("siri_ride__scheduled_start_time")) ?: 0, lat, lon,
            time(it.optString("recorded_at_time")) ?: return@mapNotNull null, it.optInt("siri_route__line_ref"))
    }

    internal fun parseTimes(json: String, field: String): List<Long> = rows(json).mapNotNull { time(it.optString(field)) }

    internal fun parseUntil(json: String): Long? = rows(json).filter { it.optString("etl_status") == "loaded" }.mapNotNull {
        runCatching { LocalDateTime.parse(it.getString("snapshot_id"), DateTimeFormatter.ofPattern("yyyy/MM/dd/HH/mm")).toEpochSecond(ZoneOffset.UTC) }.getOrNull()
    }.maxOrNull()

    private fun rows(json: String) = JSONArray(json).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
    private fun time(iso: String): Long? = runCatching { OffsetDateTime.parse(iso).toEpochSecond() }.getOrNull()
    private fun iso(at: Long): String = Instant.ofEpochSecond(at).toString()
    private fun day(at: Long): LocalDate = Instant.ofEpochSecond(at).atZone(zone).toLocalDate()

    private fun get(path: String, vararg query: Pair<String, Any>): String {
        val url = "$API/$path?" + query.joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v.toString(), "UTF-8") }
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000; readTimeout = 25_000
            setRequestProperty("User-Agent", "Kav")
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (c.responseCode != 200) throw RuntimeException("HTTP ${c.responseCode} on $path")
            return c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        } finally {
            c.disconnect()
        }
    }
}
