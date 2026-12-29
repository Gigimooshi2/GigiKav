package uk.noammm.kav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uk.noammm.kav.data.BusArchive
import uk.noammm.kav.ui.LastBus
import uk.noammm.kav.ui.LastBuses
import uk.noammm.kav.ui.Lang
import uk.noammm.kav.ui.Pass
import uk.noammm.kav.ui.T
import uk.noammm.kav.ui.Went
import uk.noammm.kav.ui.lastBusText
import uk.noammm.kav.ui.passBy
import uk.noammm.kav.ui.passOf
import uk.noammm.kav.ui.stopOn
import uk.noammm.kav.ui.yours
import java.time.OffsetDateTime
import kotlin.math.abs

/** When the last bus got to the stop: from what buses reported, and never more than that says. */
class LastBusTest {
    // Two buses of line 8 on 29 Dec 2026, as the public record has them, and 4 km of the line's route.
    // The 13:00 left the route, went round 550 m away and missed four stops; the 13:10 kept to it.
    private val route = line(
        "32.11392,34.80135 32.11383,34.80143 32.11337,34.80048 32.11311,34.79719 32.11287,34.79599 32.11269,34.79188 " +
            "32.11243,34.78991 32.11187,34.78930 32.11076,34.78912 32.11008,34.78892 32.10477,34.78851 32.10424,34.78860 " +
            "32.10409,34.78857 32.10365,34.78875 32.10187,34.78914 32.10105,34.78923 32.10091,34.78936 32.09875,34.78303 " +
            "32.09876,34.78225 32.09716,34.77592 32.09647,34.77603",
    )
    private val detoured = reports(
        "13:07:01,32.11760,34.80146 13:07:46,32.11387,34.80139 13:08:50,32.11327,34.79816 13:10:08,32.11256,34.79769 " +
            "13:11:04,32.11212,34.79773 13:12:04,32.11149,34.79789 13:13:06,32.11093,34.79812 13:14:34,32.10691,34.79413 " +
            "13:16:04,32.10468,34.79450 13:19:59,32.10302,34.78972 13:21:55,32.10071,34.78943 13:24:23,32.09865,34.78164 " +
            "13:26:13,32.09709,34.77597 13:26:32,32.09657,34.77609",
    )
    private val asPlanned = reports(
        "13:12:52,32.11758,34.80145 13:14:04,32.11339,34.80050 13:14:44,32.11311,34.79719 13:20:10,32.10982,34.78888 " +
            "13:21:17,32.10475,34.78850 13:21:35,32.10402,34.78860 13:23:24,32.10080,34.78939 13:25:04,32.09861,34.78171 " +
            "13:28:23,32.09716,34.77590 13:29:00,32.09645,34.77602",
    )
    private val before = 32.11310 to 34.79716
    private val missed = listOf(32.11270 to 34.79194, 32.11174 to 34.78925, 32.10994 to 34.78890, 32.10395 to 34.78863)
    private val later = 32.10100 to 34.78929
    private val evening = at("16:00:00")

    @Before fun english() { T.lang = Lang.EN }

    @Test fun `a bus on its route got to each stop, one after the other`() {
        val times = (listOf(before) + missed + later).map { pass(asPlanned, it) }
        assertTrue(times.all { it.went == Went.HERE })
        assertEquals(times.map { it.at }, times.map { it.at }.sorted())
        near("13:14:42", times.first(), 15); near("13:23:20", times.last(), 25)
    }

    @Test fun `a detoured bus did not get to the stops it missed`() {
        for (stop in missed) assertEquals(Went.ELSEWHERE, pass(detoured, stop).went)
        val back = pass(detoured, later)
        assertEquals(Went.HERE, back.went); near("13:21:45", back, 30)
    }

    @Test fun `a far-off report doesn't make a bus that stood at the stop a detoured one`() {
        val wild = asPlanned + reports("13:20:30,32.10982,34.79588")
        assertEquals(Went.HERE, pass(wild, missed[2]).went)
    }

    @Test fun `a bus on its way in isn't taken for one on its way out`() {
        // The 374 of 23:00 on 29 Dec 2026: the route goes out along the road it came in by, and for ten minutes
        // the bus was put on the way out, past a stop it only got to at 23:20.
        val route = line(
            "31.64266,35.24598 31.64454,35.24292 31.64856,35.24507 31.64932,35.24561 31.65009,35.24916 31.64947,35.25027 " +
                "31.64790,35.25144 31.64722,35.25127 31.64865,35.25124 31.65008,35.24924 31.65043,35.24811 31.65073,35.24705 " +
                "31.65487,35.24643 31.65607,35.24643 31.65431,35.25126 31.65329,35.25217 31.65014,35.25264 31.64791,35.25332 " +
                "31.64968,35.25274 31.65377,35.25201 31.65627,35.24677 31.65961,35.23898 31.66123,35.23697 31.66420,35.23463 " +
                "31.66444,35.23425 31.66622,35.23434 31.66751,35.22912 31.66487,35.22763 31.66131,35.22651 31.66092,35.22620 " +
                "31.65765,35.22460 31.65719,35.22414 31.65373,35.22396 31.65282,35.22725 31.65323,35.22698 31.65567,35.22681 " +
                "31.65664,35.22986 31.65637,35.23047 31.65580,35.23016 31.65506,35.23072 31.65233,35.22974 31.65267,35.22612 " +
                "31.65628,35.22364 31.66005,35.22572 31.66773,35.22961 31.66931,35.23860 31.67817,35.25016 31.68115,35.25198 " +
                "31.68693,35.24957",
        )
        val bus = reports(
            "21:01:23,31.64459,35.24279 21:02:07,31.64767,35.24384 21:03:17,31.65020,35.24887 21:03:55,31.64807,35.25145 21:06:20,31.65044,35.24813 21:07:10,31.65254,35.24616 " +
                "21:08:19,31.65461,35.25064 21:09:04,31.65137,35.25206 21:10:12,31.65459,35.25070 21:10:48,31.65626,35.24684 21:12:02,31.65962,35.23892 21:12:46,31.66413,35.23485 " +
                "21:14:00,31.66795,35.23063 21:14:49,31.66180,35.22631 21:16:08,31.65670,35.22387 21:16:45,31.65361,35.22410 21:18:23,31.65624,35.22732 21:18:48,31.65660,35.22979 " +
                "21:20:18,31.65233,35.23086 21:20:59,31.65243,35.22720 21:22:33,31.65760,35.22470 21:23:08,31.66100,35.22634",
            start = "21:00:00",
        )
        val stop = 31.65233 to 35.22980
        val at = stopOn(route, stop, emptyList())
        for (n in 1..bus.size) {
            val told = passOf(bus.take(n), route, at, bus[n - 1].at + 60)
            if (bus[n - 1].at < at("21:19:30")) assertEquals("after ${n} reports", Went.COMING, told.went)
        }
        near("21:20:30", passOf(bus, route, at, evening + 6 * 3600), 60)
    }

    // A straight road, a kilometre and a bit each way.
    private val road = (0..20).map { 32.0 + it * 0.0010 to 34.80 }
    private fun up(m: Double, time: String, side: Double = 0.0) = BusArchive.Report(7, 0, 32.0 + m / 111_320, 34.80 + side / 94_400, at(time))

    @Test fun `between two reports it is the moment it drew level`() {
        near("10:00:30", passOf(listOf(up(500.0, "10:00:00"), up(1500.0, "10:01:00")), road, 1020.0, evening), 2)
    }

    @Test fun `reports far apart give about when, or nothing`() {
        val about = passOf(listOf(up(300.0, "10:00:00"), up(1900.0, "10:05:00")), road, 1000.0, evening)
        assertEquals(Went.HERE, about.went); assertTrue(about.rough)
        assertEquals(Went.UNKNOWN, passOf(listOf(up(300.0, "10:00:00"), up(1900.0, "10:20:00")), road, 1000.0, evening).went)
    }

    @Test fun `a bus not there yet, or gone quiet before the stop, never got here`() {
        val short = listOf(up(300.0, "10:00:00"), up(700.0, "10:01:00"))
        assertEquals(Went.COMING, passOf(short, road, 1000.0, at("10:03:00")).went)
        assertEquals(Went.UNKNOWN, passOf(short, road, 1000.0, evening).went)
        assertEquals(Went.UNKNOWN, passOf(listOf(up(1500.0, "10:00:00"), up(1900.0, "10:01:00")), road, 1000.0, evening).went)
    }

    @Test fun `a bus that left the route just before the stop took another road, one that gave up far back says nothing`() {
        val left = listOf(up(300.0, "10:00:00"), up(500.0, "10:01:00", 300.0), up(900.0, "10:02:00", 600.0))
        assertEquals(Went.ELSEWHERE, passOf(left, road, 1000.0, evening).went)
        val long = (0..60).map { 32.0 + it * 0.0010 to 34.80 }
        assertEquals(Went.UNKNOWN, passOf(left, long, 5000.0, evening).went)
    }

    @Test fun `at the first stop it is when it left, not when it stood there`() {
        val p = passOf(listOf(up(5.0, "10:00:00"), up(8.0, "10:09:00"), up(400.0, "10:10:00")), road, 0.0, evening)
        assertEquals(Went.HERE, p.went); near("10:09:05", p, 6)
    }

    @Test fun `a road taken twice, the stop's own side counts`() {
        val back = road + road.reversed().map { it.first to it.second + 0.0001 }
        val stop = 32.0 + 1000 / 111_320.0 to 34.80
        assertTrue(stopOn(back, stop, road.drop(9)) < 1100)
        assertTrue(stopOn(back, stop, road.reversed().drop(11)) > 3000)
    }

    @Test fun `with no route to go by, only a bus whose reports lead by the stop, your way`() {
        val onward = road.drop(9)
        val stop = 32.0 + 1000 / 111_320.0 to 34.80
        near("10:00:30", passBy(listOf(up(500.0, "10:00:00"), up(1500.0, "10:01:00")), stop, onward, evening), 2)
        assertEquals(Went.UNKNOWN, passBy(listOf(up(500.0, "10:00:00", 300.0), up(1500.0, "10:01:00", 300.0)), stop, onward, evening).went)
        assertEquals(Went.UNKNOWN, passBy(listOf(up(1500.0, "10:00:00"), up(500.0, "10:01:00")), stop, onward, evening).went)
    }

    @Test fun `of two directions at one stop, the one you wait for`() {
        // The 374 at stop 63519: both ways come by.
        fun plan(ref: Int, way: String, vararg t: String) = t.map { BusArchive.Planned(0, ref, at("$it:20"), "x", way) }
        val both = plan(27858, "1", "14:30", "15:30", "16:30") + plan(27859, "2", "14:41", "16:11", "17:41")
        fun refs(l: List<BusArchive.Planned>?) = l?.map { it.lineRef }?.toSet()
        assertEquals(setOf(27859), refs(yours(both, "x", listOf(at("16:11:00"), at("17:41:00")))))
        assertEquals(setOf(27858), refs(yours(both, null, listOf(at("16:30:00")))))
        // Can't tell: no answer rather than the other way's bus.
        assertNull(yours(both, "x", emptyList())); assertNull(yours(both, "x", listOf(at("16:20:00"))))
        // Only one way stops here: no need to tell. A branch going the same way counts too.
        assertEquals(setOf(27858), refs(yours(plan(27858, "1", "14:30"), "y", emptyList())))
        assertEquals(setOf(1, 2), refs(yours(plan(1, "1", "16:00") + plan(2, "1", "16:20"), "x", listOf(at("16:00:00"), at("16:20:00")))))
    }

    @Test fun `the record's answers`() {
        val p = BusArchive.parsePlanned(
            """[{"gtfs_ride_id":2,"arrival_time":"2026-12-29T15:16:00+00:00","pickup_type":0,"gtfs_route__line_ref":16076,"gtfs_route__agency_name":"דן"},
                {"gtfs_ride_id":1,"arrival_time":"2026-12-29T15:00:59+00:00","pickup_type":0,"gtfs_route__line_ref":16076,"gtfs_route__agency_name":"דן"},
                {"gtfs_ride_id":3,"arrival_time":"2026-12-29T15:20:00+00:00","pickup_type":1,"gtfs_route__line_ref":9,"gtfs_route__agency_name":"דן"},
                {"gtfs_ride_id":4,"arrival_time":null,"pickup_type":0,"gtfs_route__line_ref":9,"gtfs_route__agency_name":"דן"}]""",
        )
        assertEquals(listOf(1L, 2L), p.map { it.ride }); assertEquals(at("15:00:59"), p[0].at); assertEquals(16076, p[0].lineRef)
        val r = BusArchive.parseReports(
            """[{"recorded_at_time":"2026-12-29T13:04:38+00:00","lon":34.792988,"lat":32.067337,"siri_ride__id":158350522,"siri_ride__scheduled_start_time":"2026-12-29T12:10:00+00:00"},
                {"recorded_at_time":"2026-12-29T13:05:38+00:00","lon":0,"lat":0,"siri_ride__id":158350522,"siri_ride__scheduled_start_time":null}]""",
        ).single()
        assertEquals(at("13:04:38"), r.at); assertEquals(at("12:10:00"), r.start)
        // The minute still being read in isn't in the record yet.
        assertEquals(at("21:13:00"), BusArchive.parseUntil(
            """[{"snapshot_id":"2026/12/29/21/14","etl_status":"loading"},{"snapshot_id":"2026/12/29/21/13","etl_status":"loaded"}]"""))
    }

    @Test fun `what isn't known is said, and a planned time is never a bus`() {
        val now = at("20:53:00")
        fun said(b: LastBus) = lastBusText(LastBuses.Found(b), "8", now)
        fun clock(t: String) = java.text.SimpleDateFormat("HH:mm").format(java.util.Date(at(t) * 1000))
        assertEquals("Last 8 was here ${clock("20:41:30")}, 11 min ago" to null, said(LastBus(at("20:41:30"), until = now)))
        assertEquals("Last 8 was here about ${clock("20:41:30")}, 11 min ago", said(LastBus(at("20:41:30"), rough = true, until = now)).first)
        val (none, why) = said(LastBus(null, missing = listOf(at("20:30:00")), until = at("20:40:00"), since = now - 4 * 3600))
        assertEquals("No 8 recorded here in the last 4 hours", none)
        assertTrue(why!!.startsWith("The one planned for ${clock("20:30:00")} has no live record here"))
        assertTrue(why.endsWith("The record only reaches ${clock("20:40:00")}"))
        assertNull(lastBusText(LastBuses.Failed, "8", now).second)
    }

    private fun pass(of: List<BusArchive.Report>, stop: Pair<Double, Double>): Pass = passOf(of, route, stopOn(route, stop, emptyList()), evening)
    private fun near(time: String, p: Pass, within: Int) = assertTrue("${p.went} ${p.at - at(time)} s off", p.went == Went.HERE && abs(p.at - at(time)) <= within)
    private fun at(time: String) = OffsetDateTime.parse("2026-12-29T$time+00:00").toEpochSecond()
    private fun line(s: String) = s.split(" ").map { p -> p.split(",").let { it[0].toDouble() to it[1].toDouble() } }
    private fun reports(s: String, start: String? = null) = s.split(" ").map { p -> p.split(",").let { BusArchive.Report(1, start?.let(::at) ?: 0, it[1].toDouble(), it[2].toDouble(), at(it[0])) } }
}
