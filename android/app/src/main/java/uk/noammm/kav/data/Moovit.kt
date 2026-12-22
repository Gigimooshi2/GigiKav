package uk.noammm.kav.data

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.zip.GZIPInputStream

class MoovitSession(
    val userKey: String,
    val accessToken: String,
    val refreshToken: String,
    val metroId: Int,
    val accessExpiresUtc: Long,
)

object Moovit {
    const val APP_ID = "moovit_2751703405"
    const val CLIENT_VERSION = "5.199.1.1804"
    private const val APP4 = "https://app4.moovitapp.com/services-app/services/"
    private const val APP5 = "https://app5.moovitapp.com/services-app/services/"

    @Volatile
    var shareLocation = true
    private val NEUTRAL = 32.0755 to 34.7755
    @Volatile
    private var metroRev: String = "1788783184120"

    private const val REV_HEADER = "Metro-Revision-Number"

    private fun withRev(headers: Map<String, String>): Map<String, String> =
        headers.filterKeys { !it.equals(REV_HEADER, ignoreCase = true) } + (REV_HEADER to metroRev)

    private fun adoptRevision(c: HttpURLConnection, code: Int): Boolean {
        if (code != 412) return false
        val fresh = c.getHeaderField(REV_HEADER)?.trim().orEmpty()
        if (fresh.isEmpty() || fresh == metroRev) return false
        metroRev = fresh
        return true
    }

    private fun post(
        base: String, path: String, body: ByteArray, headers: Map<String, String>, readMs: Int = 25000,
        revision: Boolean = true,
    ): Pair<Int, ByteArray> {
        repeat(2) { attempt ->
            val t0 = System.currentTimeMillis()
            val c = (URL(base + path).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; doOutput = true; connectTimeout = 20000; readTimeout = readMs
                for ((k, v) in if (revision) withRev(headers) else headers) setRequestProperty(k, v)
            }
            c.outputStream.use { it.write(body) }
            val code = c.responseCode
            if (!revision) c.getHeaderField(REV_HEADER)?.trim()?.takeIf { it.isNotEmpty() }?.let { metroRev = it }
            val raw = (if (code in 200..299) c.inputStream else c.errorStream)?.use { s ->
                val bytes = s.readBytes()
                if (c.contentEncoding == "gzip") GZIPInputStream(bytes.inputStream()).readBytes() else bytes
            } ?: ByteArray(0)
            uk.noammm.kav.Beta.api(path, code, System.currentTimeMillis() - t0, raw.size)
            if (attempt == 0 && (adoptRevision(c, code) || code == 412)) return@repeat
            return code to raw
        }
        return 412 to ByteArray(0)
    }

    private fun latlon(lat: Double, lon: Double) = TWriter()
        .i32Field(1, (lat * 1e6).toInt()).i32Field(2, (lon * 1e6).toInt())

    private fun locale() =
        if (uk.noammm.kav.ui.T.rtl) TWriter().strField(1, "he").strField(2, "IL").strField(3, "")
        else TWriter().strField(1, "en").strField(2, "GB").strField(3, "")
    private fun dpk() = TWriter().strField(1, "").strField(2, "").strField(3, "")

    private fun createUserBody(lat: Double, lon: Double): ByteArray = TWriter().apply {
        structField(1, latlon(lat, lon))
        structField(3, locale())
        strField(4, "Nothing Galaga"); strField(5, "15_35"); i32Field(6, 2)
        structField(7, dpk())
        strField(8, ""); strField(9, ""); boolField(10, true)
        i32Field(11, 5); i64Field(12, System.currentTimeMillis()); i32Field(13, 1)
        strField(15, UUID.randomUUID().toString().replace("-", "").substring(0, 16))
        strField(16, APP_ID)
        strField(19, UUID.randomUUID().toString())
        strField(20, UUID.randomUUID().toString().replace("-", ""))
        strField(21, "com.tranzmate")
        stop()
    }.bytes()

    private val userHeaders = mapOf(
        "Content-Type" to "application/octet", "Accept" to "application/json",
        "Accept-Encoding" to "gzip", "User-Agent" to "Dalvik/2.1.0",
        "api_key" to APP_ID, "client_version" to CLIENT_VERSION, "phone_type" to "2",
    )

    private fun sessionOf(userKey: String, metroId: Int, tokens: JSONObject): MoovitSession {
        val access = tokens.getJSONObject("1").getJSONObject("rec")
        val refresh = tokens.getJSONObject("2").getJSONObject("rec")
        return MoovitSession(
            userKey = userKey,
            accessToken = access.getJSONObject("3").getString("str"),
            accessExpiresUtc = access.getJSONObject("2").getLong("i64") / 1000,
            refreshToken = refresh.getJSONObject("3").getString("str"),
            metroId = metroId,
        )
    }

    // From upstream Kav 2.1: Moovit's CDN refuses a new user asked for with a revision header, or by
    // "ktor-client"; the answer names the current revision.
    fun register(lat: Double = NEUTRAL.first, lon: Double = NEUTRAL.second): MoovitSession {
        val (la, lo) = if (shareLocation) lat to lon else NEUTRAL
        val (code, raw) = post(APP4, "UserAuth/CreateUser", createUserBody(la, lo), userHeaders, revision = false)
        if (code != 200) throw RuntimeException("CreateUser HTTP $code")
        val rec = JSONObject(String(raw, Charsets.UTF_8)).getJSONObject("1").getJSONObject("rec")
        return sessionOf(
            rec.getJSONObject("1").getString("str"), rec.getJSONObject("3").getInt("i16"),
            rec.getJSONObject("7").getJSONObject("rec").getJSONObject("1").getJSONObject("rec"),
        )
    }

    // From upstream Kav 2.1.1: another day of access for the same user. The refresh token lasts years.
    fun renew(s: MoovitSession): MoovitSession {
        val body = TWriter().apply { strField(1, s.refreshToken); stop() }.bytes()
        val (code, raw) = post(APP4, "UserAuth/RefreshTokens", body, userHeaders, revision = false)
        if (code != 200) throw RuntimeException("RefreshTokens HTTP $code")
        return sessionOf(s.userKey, s.metroId, JSONObject(String(raw, Charsets.UTF_8)).getJSONObject("1").getJSONObject("rec"))
    }

    private fun authHeaders(s: MoovitSession) = mapOf(
        "Content-Type" to "application/octet", "Accept" to "application/octet",
        "Accept-Encoding" to "gzip", "User-Agent" to "Dalvik/2.1.0",
        "api_key" to APP_ID, "client_version" to CLIENT_VERSION, "phone_type" to "2",
        "request-sequence-id" to "1",
        "user_key" to s.userKey, "access-token" to s.accessToken,
        "Metro-Revision-Metro-Id" to s.metroId.toString(), REV_HEADER to metroRev,
    )

    data class ArrivalKey(val stopId: Int, val tripId: Long)

    class Arrival(
        val stopId: Int,
        val lineId: Int,
        val tripId: Long,
        val staticUtc: Long,
        val rtUtc: Long,
        val statisticalUtc: Long,
        val status: Int,
        val certainty: Int,
        val traffic: Int,
        val frequency: Boolean,
        val rtDropped: Boolean,
        val tracked: Boolean,
        val lat: Double = 0.0,
        val lon: Double = 0.0,
        val vehicleId: String = "",
        val sampleUtc: Long = 0,
        val vehicleStatus: Int = 0,
        val nextStopIndex: Int = -1,
        val stopIndex: Int = -1,
        val patternStops: Int = -1,
        val tripShapeId: Int = -1,
        val patternId: Int = -1,
        val platform: String = "",
        /** Where the position comes from: 1 = the bus's own GPS, 2 = placed from the timetable. */
        val locSource: Int = 0,
        /** How far the bus is along to its next stop, 0–100. */
        val toNextPct: Int = -1,
        /** Timetabled seconds from the trip's first stop to this one. */
        val fromStartSec: Int = -1,
        /**
         * Set (utc s) when a real bus dropped off Moovit's live board before reaching the stop: Kav keeps
         * its last record for a while (it most likely still comes; it just stopped reporting).
         */
        val lostAt: Long = 0,
        /** The bus report (utc s) Moovit's live time was worked out from; normally the latest one. */
        val predictedUtc: Long = 0,
    ) {
        val key get() = ArrivalKey(stopId, tripId)
        /**
         * Moovit stops predicting for a bus that leaves its route (status 2) and keeps sending the time
         * it had before, until it places the bus on the route again. Seconds its live time is behind
         * the bus by; 0 for a bus on its route. (The 63 on 13 Dec: off for 14 min, its time 9 min wrong.)
         */
        val timeBehind get() =
            if (vehicleStatus == 2 && predictedUtc > 0 && sampleUtc > predictedUtc) sampleUtc - predictedUtc else 0L
        /** That live time is too old to show as live: a short swerve off the route doesn't change it much. */
        val staleTime get() = timeBehind > 120
        /** The same record with the bus put at another point (an estimate of where it is now). */
        fun movedTo(lat: Double, lon: Double) = copyWith(lat = lat, lon = lon)
        fun markedLost(at: Long) = copyWith(lostAt = at)
        private fun copyWith(lat: Double = this.lat, lon: Double = this.lon, lostAt: Long = this.lostAt) = Arrival(
            stopId, lineId, tripId, staticUtc, rtUtc, statisticalUtc, status, certainty, traffic, frequency,
            rtDropped, tracked, lat, lon, vehicleId, sampleUtc, vehicleStatus, nextStopIndex, stopIndex,
            patternStops, tripShapeId, patternId, platform, locSource, toNextPct, fromStartSec, lostAt, predictedUtc,
        )
        /**
         * Moovit puts every timetabled trip that hasn't started on the map at its first stop, with a
         * made-up "SCHEDULED:…" vehicle. That is the timetable, not a bus.
         */
        val placeholder get() = tracked && (locSource == 2 || vehicleId.startsWith("SCHEDULED"))
        /** A real bus reporting its own position. */
        val realBus get() = hasLocation && !placeholder
        /** When the trip is timetabled to leave its first stop (utc seconds), if Moovit says. */
        val tripStartUtc get() = if (fromStartSec >= 0 && staticUtc > 0) staticUtc - fromStartSec else 0L
        fun departure(alert: Int = 0) = Departure(
            // A lost bus's old live time is stale; its time comes from Kav's estimate instead.
            tripId, staticUtc, if (lostAt > 0) 0 else rtUtc, statisticalUtc, status, certainty, traffic,
            frequency, rtDropped, vehicleStatus, alert, platform, lost = lostAt > 0,
        )
        val hasLocation get() = tracked && lat != 0.0 && lon != 0.0
        val stopsAway get() =
            if (nextStopIndex >= 0 && stopIndex >= nextStopIndex) stopIndex - nextStopIndex else -1
    }

    class ServiceAlert(
        val id: String,
        val category: Int,
        val label: String,
        val title: String,
        val body: String,
        val html: Boolean = false,
        val activeFrom: Long = 0,
        val activeTo: Long = 0,
        val url: String = "",
    )

    @Suppress("UNCHECKED_CAST")
    fun serviceAlerts(s: MoovitSession, groupIds: List<Int>): List<ServiceAlert> {
        val groups = groupIds.filter { it > 0 }.distinct()
        if (groups.isEmpty()) return emptyList()
        val digestBody = TWriter().apply { i32ListField(1, groups); stop() }.bytes()
        val (digestCode, digestRaw) =
            post(APP5, "V4/ServiceAlert/LineGroupsServiceAlerts", digestBody, authHeaders(s))
        if (digestCode != 200) throw java.io.IOException("LineGroupsServiceAlerts HTTP $digestCode")
        val digests = (TReader(digestRaw).readStruct()[1] as? List<*>).orEmpty()
        val ids = LinkedHashSet<String>()
        val labels = LinkedHashMap<String, Pair<Int, String>>()
        for (d in digests) {
            val line = d as? Map<Int, Any?> ?: continue
            val status = line[2] as? Map<Int, Any?>
            val category = (status?.get(1) as? Int) ?: 0
            val label = (status?.get(2) as? String).orEmpty()
            for (id in (line[1] as? List<*>).orEmpty()) {
                val key = id as? String ?: continue
                ids.add(key)
                labels[key] = category to label
            }
        }
        if (ids.isEmpty()) return emptyList()
        val detailBody = TWriter().apply {
            listField(1, TType.STRING, ids.toList()) { w, v -> w.str(v) }
            stop()
        }.bytes()
        val (code, raw) = post(APP5, "V4/ServiceAlert/ServiceAlertsById", detailBody, authHeaders(s))
        if (code != 200) throw java.io.IOException("ServiceAlertsById HTTP $code")
        return (TReader(raw).readStruct()[1] as? List<*>).orEmpty().mapNotNull { entry ->
            val a = entry as? Map<Int, Any?> ?: return@mapNotNull null
            val id = (a[1] as? String).orEmpty()
            val status = a[3] as? Map<Int, Any?>
            val fallback = labels[id]
            ServiceAlert(
                id = id,
                category = (status?.get(1) as? Int) ?: fallback?.first ?: 0,
                label = (status?.get(2) as? String)?.ifBlank { null } ?: fallback?.second.orEmpty(),
                title = (a[8] as? String).orEmpty(),
                body = ((a[9] as? Map<Int, Any?>)?.get(1) as? String).orEmpty(),
                html = (a[9] as? Map<Int, Any?>)?.get(2) == 1,
                activeFrom = ((a[6] as? Long) ?: 0L) / 1000,
                activeTo = ((a[7] as? Long) ?: 0L) / 1000,
                url = (a[10] as? String).orEmpty(),
            )
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun stopArrivals(s: MoovitSession, stopIds: List<Int>): Pair<Map<ArrivalKey, Arrival>, Int> {
        if (stopIds.isEmpty()) return emptyMap<ArrivalKey, Arrival>() to 20
        val body = TWriter().apply {
            i32ListField(1, stopIds)
            structField(2, arrivalsConf())
            stop()
        }.bytes()
        val (code, raw) = post(APP5, "V4/StopsArrivals", body, authHeaders(s))
        return parseStopArrivals(code, raw)
    }

    /** Kav Beta: Moovit's last raw record per arrival, all fields, for the log. */
    val rawArrivals = java.util.concurrent.ConcurrentHashMap<ArrivalKey, String>()

    @Suppress("UNCHECKED_CAST")
    internal fun parseStopArrivals(code: Int, raw: ByteArray): Pair<Map<ArrivalKey, Arrival>, Int> {
        if (code != 200) throw java.io.IOException("StopsArrivals HTTP $code")
        val out = LinkedHashMap<ArrivalKey, Arrival>()
        var poll = 20
        val rd = TReader(raw)
        while (rd.hasMore()) {
            val resp = rd.readStruct()
            if (resp.isEmpty()) break
            val stopId = (resp[1] as? Int) ?: -1
            (resp[5] as? Int)?.let { poll = it }
            val lineArrivals = resp[3] as? List<Any?> ?: continue
            for (la in lineArrivals) {
                val lm = la as? Map<Int, Any?> ?: continue
                val lineId = (lm[1] as? Int) ?: -1
                val arrivals = lm[2] as? List<Any?> ?: continue
                for (a in arrivals) {
                    val am = a as? Map<Int, Any?> ?: continue
                    val tripId = (am[2] as? Long) ?: continue
                    val v = am[11] as? Map<Int, Any?>
                    val ll = v?.get(1) as? Map<Int, Any?>
                    val prog = v?.get(2) as? Map<Int, Any?>
                    if (uk.noammm.kav.Beta.on) {
                        if (rawArrivals.size > 800) rawArrivals.clear()
                        rawArrivals[ArrivalKey(stopId, tripId)] = am.toString()
                    }
                    out[ArrivalKey(stopId, tripId)] = Arrival(
                        stopId = stopId, lineId = lineId, tripId = tripId,
                        staticUtc = ((am[3] as? Long) ?: 0L) / 1000,
                        rtUtc = ((am[4] as? Long) ?: 0L) / 1000,
                        statisticalUtc = ((am[17] as? Long) ?: 0L) / 1000,
                        status = (am[5] as? Int) ?: 0,
                        certainty = (am[18] as? Int) ?: 0,
                        traffic = (am[19] as? Int) ?: 0,
                        frequency = am[9] != null,
                        rtDropped = am[4] == null && am[20] == true,
                        tracked = v != null,
                        lat = ((ll?.get(1) as? Int) ?: 0) / 1e6,
                        lon = ((ll?.get(2) as? Int) ?: 0) / 1e6,
                        vehicleId = (v?.get(3) as? String).orEmpty(),
                        sampleUtc = ((v?.get(4) as? Long) ?: 0L) / 1000,
                        vehicleStatus = (v?.get(5) as? Int) ?: 0,
                        nextStopIndex = (prog?.get(1) as? Int) ?: -1,
                        stopIndex = (am[12] as? Int) ?: -1,
                        patternStops = (am[13] as? Int) ?: -1,
                        tripShapeId = (am[15] as? Int) ?: -1,
                        patternId = (am[1] as? Int) ?: -1,
                        platform = (am[6] as? String).orEmpty(),
                        locSource = (v?.get(6) as? Int) ?: 0,
                        toNextPct = (prog?.get(2) as? Int) ?: -1,
                        fromStartSec = (am[10] as? Int) ?: -1,
                        predictedUtc = (((am[14] as? Map<Int, Any?>)?.get(1) as? Long) ?: 0L) / 1000,
                    )
                }
            }
        }
        return out to poll
    }

    internal fun arrivalsConf() = TWriter()
        .boolField(2, false).boolField(3, false).boolField(4, true).boolField(5, true).boolField(6, false)

    private const val APP4CDN = "https://app4cdn.moovitapp.com/services-app/services/"

    private fun get(base: String, path: String, headers: Map<String, String>): Pair<Int, ByteArray> {
        repeat(2) { attempt ->
            val t0 = System.currentTimeMillis()
            val url = path.replace(Regex("metro_revision=\\d+"), "metro_revision=$metroRev")
            val c = (URL(base + url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"; connectTimeout = 20000; readTimeout = 25000
                for ((k, v) in withRev(headers)) setRequestProperty(k, v)
            }
            val code = c.responseCode
            val raw = (if (code in 200..299) c.inputStream else c.errorStream)?.use { st ->
                val b = st.readBytes(); if (c.contentEncoding == "gzip") GZIPInputStream(b.inputStream()).readBytes() else b
            } ?: ByteArray(0)
            uk.noammm.kav.Beta.api(path, code, System.currentTimeMillis() - t0, raw.size)
            if (attempt == 0 && (adoptRevision(c, code) || code == 412)) return@repeat
            return code to raw
        }
        return 412 to ByteArray(0)
    }

    class Stop(val id: Int, val lat: Double, val lon: Double, val name: String)

    class LineInfo(
        val groupId: Int,
        val number: String,
        val agencyId: Int,
        val origin: String,
        val destination: String,
        val caption: String,
    )

    class StopInfo(
        val id: Int,
        val name: String,
        val code: String,
        val lat: Double = Double.NaN,
        val lon: Double = Double.NaN,
    ) {
        val point: Pair<Double, Double>? get() = validPoint(lat, lon)
    }

    private fun validPoint(lat: Double, lon: Double): Pair<Double, Double>? =
        if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) lat to lon else null

    private val lineCache = java.util.concurrent.ConcurrentHashMap<Int, LineInfo>()
    private val stopCache = java.util.concurrent.ConcurrentHashMap<Int, StopInfo>()
    private val agencyMode = java.util.concurrent.ConcurrentHashMap<Int, Int>()
    private val agencyNames = java.util.concurrent.ConcurrentHashMap<Int, String>()

    @Suppress("UNCHECKED_CAST")
    private fun entity(s: MoovitSession, type: Int, id: Int): Map<Int, Any?>? {
        val qs = "V5/Entities/Entity?entity_type=$type&entity_id=$id&metro_area_id=${s.metroId}" +
            "&metro_revision=$metroRev&protocol_version=1&resolve_references=false"
        val (code, raw) = try { get(APP4CDN, qs, authHeaders(s)) } catch (e: Exception) { return null }
        if (code != 200 || raw.size < 8) return null
        val list = try { TReader(raw).readStruct()[1] as? List<Any?> } catch (e: Exception) { null } ?: return null
        val first = list.firstOrNull() as? Map<Int, Any?> ?: return null
        return first[1] as? Map<Int, Any?>
    }

    @Suppress("UNCHECKED_CAST")
    fun lineInfo(s: MoovitSession, lineId: Int): LineInfo? {
        lineCache[lineId]?.let { return it }
        val g = entity(s, 4, lineId)?.get(8) as? Map<Int, Any?> ?: return null
        val summaries = g[6] as? List<Any?> ?: emptyList<Any?>()
        val mine = summaries.mapNotNull { it as? Map<Int, Any?> }.firstOrNull { it[1] == lineId }
        val info = LineInfo(
            groupId = (g[1] as? Int) ?: -1,
            number = (g[2] as? String).orEmpty(),
            agencyId = (g[3] as? Int) ?: -1,
            origin = (mine?.get(2) as? String).orEmpty(),
            destination = (mine?.get(3) as? String).orEmpty(),
            caption = (g[9] as? String) ?: (g[8] as? String).orEmpty(),
        )
        for (e in summaries) {
            val m = e as? Map<Int, Any?> ?: continue
            val lid = m[1] as? Int ?: continue
            lineCache[lid] = LineInfo(
                info.groupId, info.number, info.agencyId,
                (m[2] as? String).orEmpty(), (m[3] as? String).orEmpty(), info.caption,
            )
        }
        lineCache[lineId] = info
        return info
    }

    private val shapeCache = java.util.concurrent.ConcurrentHashMap<Int, List<Pair<Double, Double>>>()

    fun tripShape(s: MoovitSession, shapeId: Int): List<Pair<Double, Double>> {
        if (shapeId <= 0) return emptyList()
        shapeCache[shapeId]?.let { return it }
        val e = entity(s, 15, shapeId) ?: return emptyList()
        val pts = tripShapeOf(shapeId, e)
        if (pts.isNotEmpty()) shapeCache[shapeId] = pts
        return pts
    }

    @Suppress("UNCHECKED_CAST")
    internal fun tripShapeOf(shapeId: Int, e: Map<Int, Any?>): List<Pair<Double, Double>> {
        val rec = e[11] as? Map<Int, Any?> ?: return emptyList()
        if (rec[1] != shapeId) return emptyList()
        val pts = decodePolyline(rec[2] as? String)
        return pts.takeIf { it.size >= 2 && it.all { p -> validPoint(p.first, p.second) != null } } ?: emptyList()
    }

    fun cachedShape(shapeId: Int): List<Pair<Double, Double>> = shapeCache[shapeId] ?: emptyList()

    fun stopInfo(s: MoovitSession, stopId: Int): StopInfo? {
        stopCache[stopId]?.let { return it }
        val info = entity(s, 3, stopId)?.let { stopInfoOf(stopId, it) } ?: return null
        stopCache[stopId] = info
        return info
    }

    @Suppress("UNCHECKED_CAST")
    internal fun stopInfoOf(stopId: Int, e: Map<Int, Any?>): StopInfo? {
        val st = e[5] as? Map<Int, Any?> ?: return null
        val name = st[2] as? String ?: return null
        val ll = st[3] as? Map<Int, Any?>
        return StopInfo(
            stopId, name, (st[4] as? String).orEmpty(),
            (ll?.get(1) as? Int)?.div(1e6) ?: Double.NaN,
            (ll?.get(2) as? Int)?.div(1e6) ?: Double.NaN,
        )
    }

    @Suppress("UNCHECKED_CAST")
    fun agencyRouteType(s: MoovitSession, agencyId: Int): Int {
        agencyMode[agencyId]?.let { return it }
        val metro = entity(s, 10, s.metroId)?.get(4) as? Map<Int, Any?> ?: return 3
        val agencies = metro[3] as? List<Any?> ?: return 3
        for (a in agencies) {
            val m = a as? Map<Int, Any?> ?: continue
            val id = m[1] as? Int ?: continue
            agencyMode[id] = (m[3] as? Int) ?: 3
            (m[2] as? String)?.takeIf { it.isNotBlank() }?.let { agencyNames[id] = it }
        }
        return agencyMode[agencyId] ?: 3
    }

    fun agencyName(agencyId: Int): String? = agencyNames[agencyId]

    class Place(
        val name: String,
        val detail: String,
        val lat: Double,
        val lon: Double,
        val type: Int = 5,
        val meters: Int = -1,
    )

    private fun searchBody(
        query: String, at: Pair<Double, Double>?, metroId: Int, sections: List<Int> = listOf(2, 3, 4, 5),
    ): ByteArray =
        TWriter().apply {
            strField(1, query)
            i32Field(2, metroId)
            at?.let { structField(3, latlon(it.first, it.second)) }
            i16Field(4, 0)
            i32ListField(8, sections)
            structField(9, locale())
            stop()
        }.bytes()

    // From six letters on, Moovit's app asks Google with a key only it may use, so Kav keeps asking Moovit.
    fun searchPlaces(s: MoovitSession, query: String, at: Pair<Double, Double>?): List<Place> {
        if (query.isBlank()) return emptyList()
        val where = at?.takeIf { shareLocation }
        val h = authHeaders(s) + mapOf("Accept" to "application/json")
        val (code, raw) = post(APP5, "V4/CloudSearch/FullSearch", searchBody(query, where, s.metroId), h, readMs = 2500)
        if (code != 200) throw RuntimeException("Search HTTP $code")
        val root = JSONObject(String(raw, Charsets.UTF_8))
        val out = ArrayList<Place>()
        forEachItem(jList(root, "2")) { item ->
            val title = jStr(item, "4") ?: return@forEachItem
            val ll = jRec(item, "6") ?: return@forEachItem
            val subs = ArrayList<String>()
            forEachItem(jList(item, "5")) { t -> jStr(t, "1")?.let { subs.add(it) } }
            out.add(Place(
                name = title,
                detail = subs.joinToString(", "),
                lat = ((jInt(ll, "1") ?: 0L) / 1e6),
                lon = ((jInt(ll, "2") ?: 0L) / 1e6),
                type = (jInt(item, "1") ?: 5L).toInt(),
                meters = (jInt(item, "11") ?: -1L).toInt(),
            ))
        }
        return out.take(5)
    }

    // The timetable keys stops by GTFS code, so Moovit's own id comes from a search.
    fun searchStopId(s: MoovitSession, name: String, at: Pair<Double, Double>): Int? {
        if (name.isBlank()) return null
        val h = authHeaders(s) + mapOf("Accept" to "application/json")
        val (code, raw) = post(
            APP5, "V4/CloudSearch/FullSearch", searchBody(name, at, s.metroId, sections = listOf(1)), h, readMs = 2500,
        )
        if (code != 200) throw RuntimeException("Search HTTP $code")
        val root = JSONObject(String(raw, Charsets.UTF_8))
        var best: Int? = null
        var bestD = 120.0
        forEachItem(jList(root, "2")) { item ->
            if ((jInt(item, "1") ?: 0L).toInt() != 1) return@forEachItem
            val id = (jInt(item, "2") ?: return@forEachItem).toInt()
            val ll = jRec(item, "6") ?: return@forEachItem
            val d = Math.hypot(
                ((jInt(ll, "1") ?: 0L) / 1e6 - at.first) * 111_000,
                ((jInt(ll, "2") ?: 0L) / 1e6 - at.second) * 93_000,
            )
            if (d < bestD) { best = id; bestD = d }
        }
        return best
    }

    /**
     * Moovit's id for a stop, matched on its printed stop code. Same-named stops on opposite sides of
     * a street are metres apart, so nearest-by-name can pick the wrong direction; the code can't.
     */
    fun stopIdByCode(s: MoovitSession, name: String, code: Int, at: Pair<Double, Double>): Int? {
        if (name.isBlank()) return null
        val h = authHeaders(s) + mapOf("Accept" to "application/json")
        val (status, raw) = post(
            APP5, "V4/CloudSearch/FullSearch", searchBody(name, at, s.metroId, sections = listOf(1)), h, readMs = 4000,
        )
        if (status != 200) throw RuntimeException("Search HTTP $status")
        val root = JSONObject(String(raw, Charsets.UTF_8))
        val near = ArrayList<Pair<Int, Double>>()
        forEachItem(jList(root, "2")) { item ->
            if ((jInt(item, "1") ?: 0L).toInt() != 1) return@forEachItem
            val id = (jInt(item, "2") ?: return@forEachItem).toInt()
            val ll = jRec(item, "6") ?: return@forEachItem
            val d = Math.hypot(
                ((jInt(ll, "1") ?: 0L) / 1e6 - at.first) * 111_000,
                ((jInt(ll, "2") ?: 0L) / 1e6 - at.second) * 93_000,
            )
            if (d < 400) near.add(id to d)
        }
        near.sortBy { it.second }
        if (code > 0) for ((id, _) in near.take(6)) {
            val info = runCatching { stopInfo(s, id) }.getOrNull() ?: continue
            if (info.code.trim().trimStart('0') == code.toString().trimStart('0')) return id
        }
        return near.firstOrNull()?.first
    }

    fun stopImages(s: MoovitSession, stopId: Int): List<String> {
        val h = authHeaders(s) + mapOf("Accept" to "application/json")
        val body = TWriter().apply { i32Field(1, stopId); stop() }.bytes()
        val (code, raw) = post(APP5, "V5/StopImages/GetStopImages", body, h, readMs = 4000)
        if (code != 200) return emptyList()
        val root = JSONObject(String(raw, Charsets.UTF_8))
        val out = ArrayList<String>()
        forEachItem(jList(root, "1")) { img -> jStr(img, "1")?.let { out.add(it) } }
        return out
    }

    /** A bus this long gone from the board belongs to an "Earlier" search, not to a list that's a few minutes old. */
    private const val EARLIER_S = 15 * 60L
    /** A ride this far off isn't about the buses on the stop's live board now (see Resolved.ahead). */
    private const val AHEAD_S = 60 * 60L

    enum class LegKind { WALK, WAIT, RIDE, TAXI, BIKE, OTHER }

    enum class TimeState { STATIC, STATISTICAL, REAL_TIME, REAL_TIME_HIGH, REAL_TIME_MEDIUM, REAL_TIME_LOW, REAL_TIME_DROPPED, CANCELED, OUT_OF_SHAPE, FREQUENCY, ESTIMATED }

    data class Departure(
        val tripId: Long,
        val staticUtc: Long,
        val rtUtc: Long = 0,
        val statisticalUtc: Long = 0,
        val status: Int = 0,
        val certainty: Int = 0,
        val traffic: Int = 0,
        val frequency: Boolean = false,
        val rtDropped: Boolean = false,
        val vehicleStatus: Int = 0,
        val alert: Int = 0,
        val platform: String = "",
        /** Kav's own estimate from where a real bus is, when Moovit sends no live time (see Resolved.departures). */
        val estUtc: Long = 0,
        /** A bus that was live and stopped reporting: shown greyed, from where it was last seen. */
        val lost: Boolean = false,
    ) {
        val timeUtc get() = if (rtUtc > 0) rtUtc else if (estUtc > 0) estUtc else if (statisticalUtc > 0) statisticalUtc else staticUtc
        /** The time is Kav's estimate from the bus's position, not Moovit's prediction. */
        val estimated get() = rtUtc <= 0 && estUtc > 0

        val state: TimeState get() = when {
            status == 3 -> TimeState.CANCELED
            frequency -> TimeState.FREQUENCY
            vehicleStatus == 2 -> TimeState.OUT_OF_SHAPE
            rtUtc > 0 && vehicleStatus != 3 -> when (certainty) {
                1 -> TimeState.REAL_TIME_HIGH
                2 -> TimeState.REAL_TIME_MEDIUM
                3 -> TimeState.REAL_TIME_LOW
                else -> TimeState.REAL_TIME
            }
            estUtc > 0 -> TimeState.ESTIMATED
            rtDropped -> TimeState.REAL_TIME_DROPPED
            statisticalUtc > 0 -> TimeState.STATISTICAL
            else -> TimeState.STATIC
        }

        val live get() = state == TimeState.REAL_TIME || state == TimeState.REAL_TIME_HIGH ||
            state == TimeState.REAL_TIME_MEDIUM || state == TimeState.REAL_TIME_LOW
        val delayed get() = traffic == 2 || traffic == 3
    }

    data class Leg(
        val kind: LegKind,
        val lineId: Int = -1,
        val tripId: Long = 0,
        val dep: Long = 0,
        val arr: Long = 0,
        val stops: List<Int> = emptyList(),
        val fromStop: Int = -1,
        val toStop: Int = -1,
        val meters: Int = 0,
        val nextDeps: List<Departure> = emptyList(),
        val shortName: String = "",
        val pathway: Boolean = false,
        val fare: Int = -1,
        val currency: String = "",
        val shape: List<Pair<Double, Double>> = emptyList(),
        val alertCategory: Int = 0,
        val alertText: String = "",
        val taxiPickup: Pair<Double, Double>? = null,
        val taxiDropoff: Pair<Double, Double>? = null,
        val alternatives: List<Leg> = emptyList(),
        val alternativeLineIds: List<Int> = emptyList(),
    ) {
        val options get() = alternatives.ifEmpty { listOf(this) }
        val lineChoices get() = (options.map { it.lineId } + alternativeLineIds).distinct()
        val minutes get() = (((arr - dep) / 60).toInt()).coerceAtLeast(0)
    }

    class Itinerary(
        val guid: String,
        val group: Int,
        val legs: List<Leg>,
        val dep: Long,
        val arr: Long,
        val fare: Int = -1,
        val currency: String = "",
        val co2g: Int = -1,
        val accessible: Boolean = false,
        val tags: List<String> = emptyList(),
        val section: String = "",
        val sectionId: Int = -1,
    ) {
        val durationMin get() = ((arr - dep) / 60).toInt()
        val rides get() = legs.filter { it.kind == LegKind.RIDE }
        val lineIds get() = rides.flatMap { it.lineChoices }
        val transfers get() = (rides.size - 1).coerceAtLeast(0)
    }

    private fun jInt(o: JSONObject, k: String): Long? {
        val n = o.optJSONObject(k) ?: return null
        return when {
            n.has("i64") -> n.getLong("i64"); n.has("i32") -> n.getLong("i32")
            n.has("i16") -> n.getLong("i16"); n.has("i8") -> n.getLong("i8")
            n.has("byte") -> n.getLong("byte"); else -> null
        }
    }
    private fun jDbl(o: JSONObject, k: String): Double? = o.optJSONObject(k)?.optDouble("dbl")?.takeIf { !it.isNaN() }
    private fun jStr(o: JSONObject, k: String): String? = o.optJSONObject(k)?.optString("str")?.takeIf { it.isNotEmpty() }
    private fun jBool(o: JSONObject, k: String): Boolean = (o.optJSONObject(k)?.optInt("tf", 0) ?: 0) != 0
    private fun jRec(o: JSONObject, k: String): JSONObject? = o.optJSONObject(k)?.optJSONObject("rec")

    private fun jList(o: JSONObject, k: String): org.json.JSONArray? = o.optJSONObject(k)?.optJSONArray("lst")
    private inline fun forEachItem(arr: org.json.JSONArray?, f: (JSONObject) -> Unit) {
        if (arr == null) return
        for (i in 2 until arr.length()) arr.optJSONObject(i)?.let(f)
    }
    private fun intList(arr: org.json.JSONArray?): List<Int> {
        if (arr == null) return emptyList()
        val out = ArrayList<Int>(arr.length())
        for (i in 2 until arr.length()) {
            val v = arr.opt(i)
            if (v is Int) out.add(v) else if (v is Number) out.add(v.toInt())
        }
        return out
    }

    private fun withAlert(d: Departure, alert: Int) = Departure(
        d.tripId, d.staticUtc, d.rtUtc, d.statisticalUtc, d.status, d.certainty,
        d.traffic, d.frequency, d.rtDropped, d.vehicleStatus, alert, d.platform,
    )

    private fun departureOf(a: JSONObject): Departure? {
        val rt = jInt(a, "4")?.takeIf { it > 0 } ?: 0L
        val stat = jInt(a, "17")?.takeIf { it > 0 } ?: 0L
        val sched = jInt(a, "3")?.takeIf { it > 0 } ?: 0L
        if (rt == 0L && stat == 0L && sched == 0L) return null
        return Departure(
            tripId = jInt(a, "2") ?: 0L,
            staticUtc = sched / 1000,
            rtUtc = rt / 1000,
            statisticalUtc = stat / 1000,
            status = (jInt(a, "5") ?: 0L).toInt(),
            certainty = (jInt(a, "18") ?: 0L).toInt(),
            traffic = (jInt(a, "19") ?: 0L).toInt(),
            frequency = jInt(a, "9") != null,
            rtDropped = rt == 0L && jBool(a, "20"),
            vehicleStatus = (jRec(a, "11")?.let { v -> jInt(v, "5") } ?: 0L).toInt(),
            platform = jStr(a, "6").orEmpty(),
        )
    }

    fun decodePolyline(encoded: String?): List<Pair<Double, Double>> {
        if (encoded.isNullOrEmpty()) return emptyList()
        val out = ArrayList<Pair<Double, Double>>(encoded.length / 4)
        var i = 0; var lat = 0; var lon = 0
        while (i < encoded.length) {
            var shift = 0; var result = 0; var b: Int
            do {
                if (i >= encoded.length) return out
                b = encoded[i++].code - 63
                result = result or ((b and 0x1f) shl shift); shift += 5
            } while (b >= 0x20)
            lat += if (result and 1 != 0) (result shr 1).inv() else result shr 1
            shift = 0; result = 0
            do {
                if (i >= encoded.length) return out
                b = encoded[i++].code - 63
                result = result or ((b and 0x1f) shl shift); shift += 5
            } while (b >= 0x20)
            lon += if (result and 1 != 0) (result shr 1).inv() else result shr 1
            out.add(lat / 1e5 to lon / 1e5)
        }
        return out
    }

    private fun timeOf(o: JSONObject): Pair<Long, Long> {
        val t = jRec(o, "1") ?: return 0L to 0L
        return (jInt(t, "1") ?: 0L) / 1000 to (jInt(t, "2") ?: 0L) / 1000
    }

    private fun timeDeparture(time: JSONObject?, tripId: Long = 0, end: Boolean = false): Departure? {
        time ?: return null
        val shown = jInt(time, if (end) "2" else "1")?.takeIf { it > 0 } ?: return null
        return Departure(tripId, staticUtc = shown / 1000)
    }

    private fun rideOf(l: JSONObject): Leg {
        val (dep, arr) = timeOf(l)
        val stops = intList(jList(l, "3"))
        return Leg(
            LegKind.RIDE,
            lineId = (jInt(l, "2") ?: -1L).toInt(),
            tripId = jInt(l, "6") ?: 0L,
            dep = dep, arr = arr, stops = stops,
            nextDeps = listOfNotNull(timeDeparture(jRec(l, "1"), jInt(l, "6") ?: 0L)),
            fromStop = stops.firstOrNull() ?: -1,
            toStop = stops.lastOrNull() ?: -1,
            shortName = jStr(l, "8").orEmpty(),
            shape = decodePolyline(jRec(l, "4")?.let { jStr(it, "2") }),
            fare = (jRec(l, "5")?.let { jRec(it, "2") }?.let { jInt(it, "1") } ?: -1L).toInt(),
            currency = jRec(l, "5")?.let { jRec(it, "2") }?.let { jStr(it, "3") }.orEmpty(),
        )
    }

    private fun locationPoint(location: JSONObject?): Pair<Double, Double>? {
        val ll = location?.let { jRec(it, "3") } ?: return null
        val lat = jInt(ll, "1") ?: return null
        val lon = jInt(ll, "2") ?: return null
        return validPoint(lat / 1e6, lon / 1e6)
    }

    private fun waitOf(inner: JSONObject, multi: JSONObject? = null): Leg {
        val (dep, arr) = timeOf(inner)
        val service = jRec(inner, if (multi == null) "6" else "4")?.let { jRec(it, "2") }
        val alert = (service?.let { jInt(it, "1") } ?: 0L).toInt()
        val deps = ArrayList<Departure>()
        timeDeparture(jRec(inner, "1"), end = true)?.let { deps.add(it) }
        forEachItem(jRec(inner, if (multi == null) "5" else "3")?.let { jList(it, "2") }) {
            departureOf(it)?.let { d -> deps.add(d) }
        }
        return Leg(
            LegKind.WAIT, lineId = (jInt(inner, "2") ?: -1L).toInt(), dep = dep, arr = arr,
            fromStop = (jInt(multi ?: inner, if (multi == null) "3" else "2") ?: -1L).toInt(),
            toStop = (jInt(multi ?: inner, if (multi == null) "4" else "3") ?: -1L).toInt(),
            nextDeps = deps.map { if (alert == 0) it else withAlert(it, alert) },
            alertCategory = alert, alertText = service?.let { jStr(it, "2") }.orEmpty(),
        )
    }

    fun boardingOptions(ride: Leg, wait: Leg?): List<Pair<Leg, Leg?>> = ride.options.map { option ->
        option to wait?.options?.firstOrNull { it.lineId == option.lineId }
    }

    internal fun parseLeg(leg: JSONObject): Leg {
        val fid = leg.keys().asSequence().firstOrNull() ?: return Leg(LegKind.OTHER)
        val inner = jRec(leg, fid) ?: return Leg(LegKind.OTHER)
        val (dep, arr) = timeOf(inner)
        return when (fid.toIntOrNull()) {
            1 -> {
                val j = jRec(inner, "2")
                val to = j?.let { jRec(it, "2") }
                Leg(
                    LegKind.WALK, dep = dep, arr = arr,
                    fromStop = (j?.let { jRec(it, "1") }?.let { jInt(it, "2") } ?: -1L).toInt(),
                    toStop = (to?.let { jInt(it, "2") } ?: -1L).toInt(),
                    meters = (jRec(inner, "3")?.let { jDbl(it, "1") } ?: 0.0).toInt(),
                    shape = decodePolyline(jRec(inner, "3")?.let { jStr(it, "2") }),
                )
            }
            8 -> {
                // Kav Beta: what Moovit sends for a walk inside a station, to find the exit's name in it.
                if (uk.noammm.kav.Beta.on) android.util.Log.i("KavPathway", inner.toString().take(3000))
                Leg(
                    LegKind.WALK, dep = dep, arr = arr,
                    toStop = (jInt(inner, "2") ?: -1L).toInt(), pathway = true,
                )
            }
            2 -> waitOf(inner)
            9 -> {
                val options = ArrayList<Leg>()
                forEachItem(jList(inner, "5")) { a ->
                    options.add(waitOf(a, multi = inner))
                }
                val primary = (jInt(inner, "6") ?: 0L).toInt()
                (options.getOrNull(primary) ?: options.firstOrNull())?.copy(alternatives = options)
                    ?: Leg(LegKind.WAIT, dep = dep, arr = arr)
            }
            3 -> rideOf(inner)
            6 -> jRec(inner, "1")?.let {
                rideOf(it).copy(alternativeLineIds = intList(jList(inner, "2")))
            } ?: Leg(LegKind.OTHER, dep = dep, arr = arr)
            10 -> {
                val options = ArrayList<Leg>()
                forEachItem(jList(inner, "1")) { options.add(rideOf(it)) }
                val primary = (jInt(inner, "2") ?: 0L).toInt()
                (options.getOrNull(primary) ?: options.firstOrNull())?.copy(alternatives = options)
                    ?: Leg(LegKind.OTHER, dep = dep, arr = arr)
            }
            5 -> {
                val journey = jRec(inner, "2")
                val shape = jRec(inner, "3")
                Leg(
                    LegKind.TAXI, dep = dep, arr = arr,
                    meters = (shape?.let { jDbl(it, "1") } ?: 0.0).toInt(),
                    shape = decodePolyline(shape?.let { jStr(it, "2") }),
                    taxiPickup = locationPoint(journey?.let { jRec(it, "1") }),
                    taxiDropoff = locationPoint(journey?.let { jRec(it, "2") }),
                )
            }
            11, 12 -> {
                android.util.Log.i("KavBike", "leg $fid: " + inner.toString().take(3000))
                fun inIsrael(p: List<Pair<Double, Double>>) = p.size >= 2 &&
                    p.all { it.first in 29.0..34.0 && it.second in 34.0..36.0 }
                val shapeRec = jRec(inner, "3")?.takeIf { inIsrael(decodePolyline(jStr(it, "2"))) }
                    ?: inner.keys().asSequence().mapNotNull { k -> jRec(inner, k) }
                        .firstOrNull { inIsrael(decodePolyline(jStr(it, "2"))) }
                val journey = jRec(inner, "2")
                val ends = listOfNotNull(
                    locationPoint(journey?.let { jRec(it, "1") }), locationPoint(journey?.let { jRec(it, "2") }),
                )
                Leg(
                    LegKind.BIKE, dep = dep, arr = arr,
                    meters = (shapeRec?.let { jDbl(it, "1") } ?: 0.0).toInt(),
                    shape = decodePolyline(shapeRec?.let { jStr(it, "2") }).ifEmpty { ends },
                )
            }
            else -> Leg(LegKind.OTHER, dep = dep, arr = arr)
        }
    }

    private fun parseItinerary(it: JSONObject): Itinerary? {
        val legsArr = jList(it, "5") ?: return null
        val legs = ArrayList<Leg>()
        forEachItem(legsArr) { legs.add(parseLeg(it)) }
        if (legs.isEmpty()) return null

        val fareRec = jRec(it, "10")?.let { jRec(it, "1") }
        val emission = jRec(it, "13")
        val tags = ArrayList<String>()
        forEachItem(jList(it, "18")) { t -> jStr(t, "3")?.let { tags.add(it) } }

        val times = legs.flatMap { listOf(it.dep, it.arr) }.filter { it > 0 }
        return Itinerary(
            guid = jStr(it, "1").orEmpty(),
            group = (jInt(it, "3") ?: -1L).toInt(),
            legs = legs,
            dep = legs.firstOrNull { it.dep > 0 }?.dep ?: times.minOrNull() ?: 0,
            arr = legs.lastOrNull { it.arr > 0 }?.arr ?: times.maxOrNull() ?: 0,
            fare = (fareRec?.let { jInt(it, "1") } ?: -1L).toInt(),
            currency = fareRec?.let { jStr(it, "3") }.orEmpty(),
            co2g = (emission?.let { jInt(it, "1") } ?: -1L).toInt(),
            accessible = jBool(it, "9"),
            tags = tags,
            section = jStr(it, "14").orEmpty(),
            sectionId = (jInt(it, "2") ?: -1L).toInt(),
        )
    }

    class Section(
        val id: Int,
        val name: String,
        val maxItems: Int,
        val type: Int,
        val index: Int,
    )

    class Plan(
        val itineraries: List<Itinerary> = emptyList(),
        val sections: List<Section> = emptyList(),
    ) {
        private val byId = sections.associateBy { it.id }

        fun laidOut(): List<Itinerary> {
            if (sections.isEmpty()) return itineraries
            val seen = HashMap<Int, Int>()
            return itineraries
                .sortedBy { byId[it.sectionId]?.index ?: Int.MAX_VALUE }
                .filter {
                    val cap = byId[it.sectionId]?.maxItems ?: Int.MAX_VALUE
                    val n = (seen[it.sectionId] ?: 0) + 1
                    seen[it.sectionId] = n
                    n <= cap
                }
        }

        fun heading(it: Itinerary): String = byId[it.sectionId]?.name.orEmpty()
    }

    const val TIME_ARRIVAL = 1
    const val TIME_DEPARTURE = 2
    const val TIME_LAST = 3

    class PlannerRefusal(
        val code: Int,
        val title: String,
        val detail: String,
    ) : RuntimeException("TripPlanner refused ($code): $title")

    const val PLAN_TOO_CLOSE = 10
    const val PLAN_NO_ROUTES = 11
    const val PLAN_TOO_FAR = 2
    const val PLAN_NO_COVERAGE = 1032

    fun planItineraries(
        s: MoovitSession,
        from: Pair<Double, Double>,
        to: Pair<Double, Double>,
        whenMs: Long = 0L,
        timeType: Int = TIME_DEPARTURE,
        routeTypes: List<Int> = ALL_ROUTE_TYPES,
        skipTaxi: Boolean = false,
        pref: Int = 1,
    ): Plan {
        val body = tripPlanRequest(from, to, whenMs, timeType, routeTypes, skipTaxi, pref)
        val h = authHeaders(s) + mapOf("Accept" to "application/json")
        val (code, raw) = post(APP5, "V4/TripPlanner2/Search", body, h)
        if (code == 424) throw refusal(raw)
        if (code != 200) throw RuntimeException("TripPlanner HTTP $code")
        val out = ArrayList<Itinerary>()
        var sections = emptyList<Section>()
        val tok = org.json.JSONTokener(String(raw, Charsets.UTF_8))
        while (tok.more()) {
            val v = try { tok.nextValue() } catch (e: Exception) { break }
            val obj = v as? JSONObject ?: continue
            obj.optJSONObject("1")?.optJSONObject("rec")?.let { rec ->
                parseItinerary(rec)?.let { out.add(it) }
            }
            obj.optJSONObject("2")?.optJSONObject("rec")?.let { rec ->
                val list = ArrayList<Section>()
                var idx = 0
                forEachItem(jList(rec, "1")) { sec ->
                    list.add(
                        Section(
                            id = (jInt(sec, "2") ?: -1L).toInt(),
                            name = jStr(sec, "1").orEmpty(),
                            maxItems = (jInt(sec, "3") ?: Int.MAX_VALUE.toLong()).toInt(),
                            type = (jInt(sec, "4") ?: 0L).toInt(),
                            index = idx++,
                        ),
                    )
                }
                sections = list
            }
        }
        return Plan(out, sections)
    }

    private fun refusal(raw: ByteArray): PlannerRefusal {
        val o = try { JSONObject(String(raw, Charsets.UTF_8)) } catch (e: Exception) { null }
        return PlannerRefusal(
            code = o?.let { jInt(it, "3") }?.toInt() ?: 0,
            title = o?.let { jStr(it, "1") }.orEmpty(),
            detail = o?.let { jStr(it, "2") }.orEmpty(),
        )
    }

    class Resolved(
        val lines: Map<Int, LineInfo> = emptyMap(),
        val stops: Map<Int, StopInfo> = emptyMap(),
        val routeTypes: Map<Int, Int> = emptyMap(),
        val live: Map<ArrivalKey, Arrival> = emptyMap(),
        val shapes: Map<Int, List<Pair<Double, Double>>> = emptyMap(),
        val pollSecs: Int = 20,
        val patterns: Map<Int, List<Int>> = emptyMap(),
    ) {
        fun arrival(ride: Leg): Arrival? = live[ArrivalKey(ride.fromStop, ride.tripId)]

        /**
         * The bus has truly gone (an "Earlier" search): planned time over 2 min ago and the stop's live
         * board doesn't have it. A late bus is still on the board, so it never counts as gone.
         */
        fun gone(ride: Leg): Boolean =
            ride.dep in 1 until System.currentTimeMillis() / 1000 - 120 && liveFor(ride).none { it.tripId == ride.tripId }

        fun liveFor(ride: Leg): List<Arrival> = live.values.filter { a ->
            a.stopId == ride.fromStop && a.lineId == ride.lineId &&
                patterns[a.patternId]?.contains(ride.toStop) == true
        }.sortedBy { it.departure().timeUtc }

        fun platform(ride: Leg, wait: Leg? = null): String =
            arrival(ride)?.platform?.ifBlank { null }
                ?: departures(ride, wait).firstOrNull { it.platform.isNotBlank() }?.platform
                ?: ""

        fun departures(ride: Leg, wait: Leg?): List<Departure> {
            val boarding = wait?.options?.firstOrNull { it.lineId == ride.lineId }
            val future = boarding?.nextDeps.orEmpty().filter { it.tripId != 0L }
            val selected = future.firstOrNull { it.tripId == ride.tripId }
                ?: ride.nextDeps.firstOrNull()
                ?: boarding?.nextDeps?.firstOrNull { it.tripId == 0L }?.copy(tripId = ride.tripId)
                ?: Departure(ride.tripId, ride.dep)
            val alert = boarding?.alertCategory ?: 0
            val planned = (listOf(selected.copy(alert = alert)) + future.filter { it.tripId != ride.tripId })
                .distinctBy { it.tripId to if (it.tripId == 0L) it.timeUtc else 0L }
            val now = System.currentTimeMillis() / 1000
            val current = liveFor(ride).map { a -> a.departure(alert).let { d -> estimate(a, now)?.let { d.copy(estUtc = it) } ?: d } }
            // A ride that left long ago (searching "Earlier"): the stop's live board is about the buses
            // running now, not that one, so show the timetable times instead. But a bus that has only
            // just left (a list left open, an answer that came late) is the same search as every other
            // card's: the line's next buses are on the board, and every card boarding the line at this
            // stop must say the same about them.
            if (gone(ride) && (current.isEmpty() || earlier(ride.dep, planned, now))) return planned.sortedBy { it.timeUtc }
            if (current.isNotEmpty() && !ahead(ride, current, now)) return current
            return planned.sortedBy { it.timeUtc }
        }

        /**
         * A ride over an hour off that the live board doesn't reach yet: the buses on it have all gone by
         * then, so they aren't this ride's times. (A trip on the first 63 of the morning, 05:20, said
         * "Leaves in 1 min", live, at 23:51: that was the night's last one.)
         */
        private fun ahead(ride: Leg, board: List<Departure>, now: Long): Boolean =
            ride.dep > now + AHEAD_S && board.none { it.tripId == ride.tripId || it.timeUtc > ride.dep - EARLIER_S }

        /** This and what's known in [more], its live times winning where both have one. */
        operator fun plus(more: Resolved) = Resolved(
            lines + more.lines, stops + more.stops, routeTypes + more.routeTypes, live + more.live,
            shapes + more.shapes, pollSecs, patterns + more.patterns,
        )

        /** An "Earlier" search: the ride left a good while ago and none of the times listed with it is still ahead. */
        private fun earlier(dep: Long, planned: List<Departure>, now: Long): Boolean =
            dep < now - EARLIER_S && planned.none { it.timeUtc >= now - 60 }

        /**
         * A real bus reporting where it is, but no live time from Moovit (the card said "Live · 3 stops
         * away" next to the timetable's "1 min"): when it gets to the stop, from the distance it still has
         * to drive along its route at a typical pace, counted from when it last reported.
         */
        fun estimate(a: Arrival, now: Long): Long? {
            if (!a.realBus || (a.lostAt == 0L && a.rtUtc > 0 && !a.rtDropped) || a.sampleUtc <= 0) return null
            val shape = shapes[a.tripShapeId]?.takeIf { it.size >= 2 } ?: return null
            val stop = stops[a.stopId]?.point ?: return null
            if (uk.noammm.kav.ui.distanceToPath(a.lat, a.lon, shape) > 80) return null
            val left = uk.noammm.kav.ui.alongPath(stop.first, stop.second, shape) - uk.noammm.kav.ui.alongPath(a.lat, a.lon, shape)
            if (left < -50) return null                      // already past the stop
            return maxOf(now, a.sampleUtc + (left.coerceAtLeast(0.0) / BUS_PACE_MS).toLong())
        }

        /**
         * Where [ride]'s line ends up ("to Ashkelon"): Moovit's own name for the line's direction.
         * It gives none for trains (a "267" with nothing to say which way it goes), so then the last
         * stop of the route this trip runs, once its name is known (see learnTermini).
         */
        fun destination(ride: Leg): String? {
            lines[ride.lineId]?.destination?.ifBlank { null }?.let { return it }
            val last = terminus(ride) ?: return null
            return (stops[last] ?: knownStop(last))?.name?.ifBlank { null }
        }

        /** The last stop of the route [ride]'s trip runs: the planned trip's, else the next one of the line there. */
        fun terminus(ride: Leg): Int? {
            val a = live[ArrivalKey(ride.fromStop, ride.tripId)] ?: live[ArrivalKey(ride.toStop, ride.tripId)]
                ?: liveFor(ride).firstOrNull()
            return a?.let { patterns[it.patternId]?.lastOrNull() }?.takeIf { it > 0 && it != ride.fromStop }
        }

        fun line(id: Int): LineInfo? = lines[id]
        fun stop(id: Int): StopInfo? = stops[id]
        fun stopName(id: Int): String? = stops[id]?.name
        fun routeType(agencyId: Int): Int = routeTypes[agencyId] ?: 3
        fun agencyName(agencyId: Int): String? = Moovit.agencyName(agencyId)

    }

    /** The lines and stops [list]'s cards name: every line number, colour and stop name on them. */
    private fun namesIn(list: List<Itinerary>): Pair<Set<Int>, Set<Int>> {
        val lineIds = LinkedHashSet<Int>()
        val stopIds = LinkedHashSet<Int>()
        for (i in list) for (leg in i.legs) for (l in leg.options) {
            if (l.kind == LegKind.RIDE) lineIds.addAll(l.lineChoices.filter { it > 0 })
            if (l.kind == LegKind.WAIT || l.kind == LegKind.RIDE) {
                if (l.fromStop > 0) stopIds.add(l.fromStop)
                if (l.toStop > 0) stopIds.add(l.toStop)
            }
        }
        return lineIds to stopIds
    }

    /** Looks those up. One that fails is left out, and asked again on a later refresh (refreshLive). */
    private fun named(s: MoovitSession, lineIds: Collection<Int>, stopIds: Collection<Int>): Resolved {
        val lines = LinkedHashMap<Int, LineInfo>()
        val stops = LinkedHashMap<Int, StopInfo>()
        val types = LinkedHashMap<Int, Int>()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            val lineJobs = lineIds.map { id -> id to pool.submit<LineInfo?> { lineInfo(s, id) } }
            val stopJobs = stopIds.map { id -> id to pool.submit<StopInfo?> { stopInfo(s, id) } }
            for ((id, f) in lineJobs) runCatching { f.get() }.getOrNull()?.let { lines[id] = it }
            for ((id, f) in stopJobs) runCatching { f.get() }.getOrNull()?.let { stops[id] = it }
            val agencies = lines.values.map { it.agencyId }.distinct()
            val typeJobs = agencies.map { a -> a to pool.submit<Int> { agencyRouteType(s, a) } }
            for ((a, f) in typeJobs) types[a] = runCatching { f.get() }.getOrNull() ?: 3
        } finally {
            pool.shutdown()
        }
        return Resolved(lines, stops, types)
    }

    /**
     * Everything the cards of [list] show beyond the plan itself. [onNames] gets the line numbers and
     * stop names as soon as they're in, before the live times: until then a card's buses have no number.
     */
    fun hydrate(s: MoovitSession, list: List<Itinerary>, onNames: ((Resolved) -> Unit)? = null): Resolved {
        val (lineIds, stopIds) = namesIn(list)
        val names = named(s, lineIds, stopIds)
        onNames?.invoke(names)

        val boarding = list.flatMap { i -> i.legs.filter { it.kind == LegKind.WAIT || it.kind == LegKind.RIDE } }
            .flatMap { it.options }.map { it.fromStop }.filter { it > 0 }.distinct().take(40)
        val (live, poll) = try { stopArrivals(s, boarding) } catch (e: Exception) { emptyMap<ArrivalKey, Arrival>() to 20 }
        return Resolved(names.lines, names.stops, names.routeTypes, live, shapesFor(s, list, live), poll, patternsFor(s, list, live))
            .also { learnTermini(s, list, it) }
    }

    private val terminiAsked = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
    private val terminiPool = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "kav-termini").apply { isDaemon = true } }

    /**
     * For the lines Moovit names no destination for, looks up the name of the stop their route ends
     * at, so Resolved.destination can say it. Asked once per stop, on the side: the trip's data
     * doesn't wait for it, and the name shows on the next refresh.
     */
    private fun learnTermini(s: MoovitSession, list: List<Itinerary>, r: Resolved) {
        val rides = list.flatMap { it.rides }.flatMap { it.options }
            .filter { r.line(it.lineId)?.destination.isNullOrBlank() }.distinctBy { it.lineId to it.fromStop }
        for (ride in rides) {
            val last = r.terminus(ride) ?: continue
            if (r.stop(last) != null || stopCache.containsKey(last) || !terminiAsked.add(last)) continue
            val line = ride.shortName.ifBlank { r.line(ride.lineId)?.number.orEmpty() }
            terminiPool.execute {
                val name = runCatching { stopInfo(s, last) }.getOrNull()?.name
                if (name == null) terminiAsked.remove(last)   // ask again on a later refresh
                uk.noammm.kav.Beta.log("line_dest", "line" to line, "src" to if (name != null) "last_stop" else "failed", "name" to name)
            }
        }
    }

    /** A stop already looked up this session, without asking again. */
    fun knownStop(id: Int): StopInfo? = stopCache[id]

    internal fun trackedShapeIds(list: List<Itinerary>, live: Map<ArrivalKey, Arrival>): List<Int> =
        list.asSequence().flatMap { it.rides.asSequence() }.flatMap { it.options.asSequence() }
            .mapNotNull { live[ArrivalKey(it.fromStop, it.tripId)] }
            .filter { it.hasLocation && it.tripShapeId > 0 }
            .map { it.tripShapeId }.distinct().toList()

    private fun shapesFor(
        s: MoovitSession,
        list: List<Itinerary>,
        live: Map<ArrivalKey, Arrival>,
        previous: Map<Int, List<Pair<Double, Double>>> = emptyMap(),
    ): Map<Int, List<Pair<Double, Double>>> {
        val out = LinkedHashMap(previous.filterValues { it.size >= 2 })
        val missing = trackedShapeIds(list, live).filter { id ->
            cachedShape(id).takeIf { it.size >= 2 }?.let { out[id] = it }
            id !in out
        }
        if (missing.isEmpty()) return out
        val pool = java.util.concurrent.Executors.newFixedThreadPool(minOf(8, missing.size))
        try {
            val jobs = missing.map { id -> id to pool.submit<List<Pair<Double, Double>>> { tripShape(s, id) } }
            for ((id, job) in jobs) {
                runCatching { job.get() }.getOrNull()?.takeIf { it.size >= 2 }?.let { out[id] = it }
            }
        } finally {
            pool.shutdown()
        }
        return out
    }

    private fun patternsFor(
        s: MoovitSession,
        list: List<Itinerary>,
        live: Map<ArrivalKey, Arrival>,
        previous: Map<Int, List<Int>> = emptyMap(),
    ): Map<Int, List<Int>> {
        val requested = list.flatMap { it.rides }.flatMap { it.options }
            .map { it.lineId to it.fromStop }.toSet()
        val ids = live.values.filter { (it.lineId to it.stopId) in requested }
            .map { it.patternId }.filter { it > 0 }.distinct()
        val out = LinkedHashMap(previous)
        val missing = ids.filter { id ->
            patternCache[metroRev to id]?.let { out[id] = it }
            id !in out
        }
        if (missing.isEmpty()) return out
        val pool = java.util.concurrent.Executors.newFixedThreadPool(minOf(8, missing.size))
        try {
            val jobs = missing.map { id -> id to pool.submit<List<Int>> { tripPattern(s, id) } }
            for ((id, job) in jobs) runCatching { job.get() }.getOrNull()
                ?.takeIf { it.isNotEmpty() }?.let { out[id] = it }
        } finally {
            pool.shutdown()
        }
        return out
    }

    private val patternCache = java.util.concurrent.ConcurrentHashMap<Pair<String, Int>, List<Int>>()

    fun tripPattern(s: MoovitSession, id: Int): List<Int> {
        if (id <= 0) return emptyList()
        patternCache[metroRev to id]?.let { return it }
        val stops = entity(s, 13, id)?.let { tripPatternOf(id, it) }.orEmpty()
        if (stops.isNotEmpty()) patternCache[metroRev to id] = stops
        return stops
    }

    @Suppress("UNCHECKED_CAST")
    internal fun tripPatternOf(id: Int, entity: Map<Int, Any?>): List<Int> {
        val pattern = entity[9] as? Map<Int, Any?> ?: return emptyList()
        if (pattern[1] != id) return emptyList()
        return (pattern[2] as? List<*>)?.filterIsInstance<Int>().orEmpty()
    }

    private const val LOST_KEEP_S = 600L

    /**
     * [fresh] plus the real buses that were on [old]'s boards but have dropped off this poll before
     * reaching the stop, marked lost: kept for up to 10 minutes, and until 2 minutes past when they
     * should have got there. A bus that reports again simply comes back as itself.
     */
    fun carryLost(old: Resolved, fresh: Resolved, now: Long = System.currentTimeMillis() / 1000): Resolved {
        val trips = fresh.live.values.mapTo(HashSet()) { it.tripId }
        val live = LinkedHashMap(fresh.live)
        for ((k, a) in old.live) {
            if (k in live || a.tripId in trips) continue
            if (a.lostAt == 0L && !a.realBus) continue
            val lostAt = if (a.lostAt > 0) a.lostAt else now
            if (now - lostAt > LOST_KEEP_S) continue
            val ghost = a.markedLost(lostAt)
            val due = fresh.estimate(ghost, now) ?: old.estimate(ghost, now) ?: continue
            if (due < now - 120) continue
            live[k] = ghost
        }
        if (live.size == fresh.live.size) return fresh
        return Resolved(fresh.lines, fresh.stops, fresh.routeTypes, live, fresh.shapes, fresh.pollSecs, fresh.patterns)
    }

    fun refreshLive(s: MoovitSession, list: List<Itinerary>, prev: Resolved): Resolved {
        val legs = list.flatMap { i -> i.legs.filter { it.kind == LegKind.WAIT || it.kind == LegKind.RIDE } }.flatMap { it.options }
        // Boarding stops, plus where each ride gets off: Moovit's live prediction for your exact bus there
        // is the best "when do I arrive" there is, better than the timetable or the phone's GPS.
        val boarding = (legs.map { it.fromStop } + legs.map { it.toStop }).filter { it > 0 }.distinct().take(40)
        val (live, poll) = try { stopArrivals(s, boarding) } catch (e: Exception) { return prev }
        // A name that failed to load (a dropped connection) would otherwise stay blank as long as the list is open.
        val (lineIds, stopIds) = namesIn(list)
        val noLine = lineIds.filter { it !in prev.lines }
        val noStop = stopIds.filter { it !in prev.stops }
        val names = if (noLine.isEmpty() && noStop.isEmpty()) prev else prev + named(s, noLine, noStop)
        return Resolved(names.lines, names.stops, names.routeTypes, live, shapesFor(s, list, live, prev.shapes), poll,
            patternsFor(s, list, live, prev.patterns)).also { learnTermini(s, list, it) }
    }

    val ALL_ROUTE_TYPES = listOf(0, 1, 2, 3, 4, 5, 6, 7)

    // A bus's typical pace along its route, stops and lights included: the median Moovit's own live
    // predictions implied over 1,875 logged samples (Nov 2026), 4.8 m/s (~17 km/h).
    private const val BUS_PACE_MS = 4.8

    private fun tripPlanRequest(
        from: Pair<Double, Double>,
        to: Pair<Double, Double>,
        whenMs: Long = 0L,
        timeType: Int = TIME_DEPARTURE,
        routeTypes: List<Int> = ALL_ROUTE_TYPES,
        skipTaxi: Boolean = false,
        pref: Int = 1,
    ): ByteArray {
        fun locTarget(lat: Double, lon: Double, caption: String?, locType: Int, source: Int): TWriter {
            val inner = TWriter()
            if (caption != null) inner.strField(1, caption)
            inner.structField(3, latlon(lat, lon)); inner.i32Field(4, locType)
            return TWriter().structField(1, inner).i32Field(2, source)
        }
        return TWriter().apply {
            i32Field(1, 2)
            i64Field(2, if (whenMs > 0) whenMs else System.currentTimeMillis())
            i32Field(3, timeType)
            boolField(4, whenMs <= 0L && timeType == TIME_DEPARTURE)
            i32ListField(5, routeTypes.ifEmpty { ALL_ROUTE_TYPES })
            structField(6, locTarget(from.first, from.second, null, 9, 5))
            structField(7, locTarget(to.first, to.second, "Destination", 1, 4))
            boolField(10, skipTaxi)
            i32ListField(13, listOf(5, 1, 2, 4))
            boolField(15, true)
            structField(16, TWriter().boolField(1, false).boolField(3, false))
            // 1 is what Moovit's app sends; Kav Beta tries the others (route_variants) to see what they change.
            i32Field(17, pref)
            strField(18, "suggested_routes")
            stop()
        }.bytes()
    }
}
