package uk.noammm.kav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.noammm.kav.data.LimeParking
import uk.noammm.kav.data.Moovit.Leg
import uk.noammm.kav.data.Moovit.LegKind
import uk.noammm.kav.ui.parkingMarks
import uk.noammm.kav.ui.rideEnd
import uk.noammm.kav.ui.rideParking

/**
 * Lime's parking feed (GBFS), read as the format's own documents lay it out: 2.x, which Lime's
 * address says it serves, and 3.0, whose names and rule words differ. Lime's server can't be
 * reached from where Kav is built, so these are the format's shapes, not a copy of Lime's file.
 */
class LimeParkingTest {
    // Around Allenby Street, Tel Aviv. GeoJSON points are [lon, lat].
    private fun square(lat: Double, lon: Double, half: Double) =
        "[[[${lon - half},${lat - half}],[${lon + half},${lat - half}],[${lon + half},${lat + half}],[${lon - half},${lat + half}],[${lon - half},${lat - half}]]]"

    private val stations2 = """{"last_updated":1797671000,"ttl":60,"version":"2.2","data":{"stations":[
        {"station_id":"a1","name":"Allenby 16","lat":32.0730,"lon":34.7660,"is_virtual_station":true,"capacity":8},
        {"station_id":"a2","name":"Ben Yehuda 2","lat":32.0745,"lon":34.7672},
        {"station_id":"far","name":"Haifa","lat":32.8,"lon":35.0},
        {"station_id":"bad","name":"nowhere","lat":0,"lon":0}]}}"""

    private val zones2 = """{"last_updated":1797671000,"ttl":60,"version":"2.2","data":{"geofencing_zones":{"type":"FeatureCollection","features":[
        {"type":"Feature","geometry":{"type":"MultiPolygon","coordinates":[${square(32.0700, 34.7650, 0.001)}]},
         "properties":{"name":"Beach","rules":[{"vehicle_type_id":["1"],"ride_allowed":false,"ride_through_allowed":true}]}},
        {"type":"Feature","geometry":{"type":"Polygon","coordinates":${square(32.0800, 34.7700, 0.001)}},
         "properties":{"name":"Market","rules":[{"ride_allowed":false,"ride_through_allowed":false}]}},
        {"type":"Feature","geometry":{"type":"MultiPolygon","coordinates":[${square(32.0760, 34.7680, 0.001)}]},
         "properties":{"name":"Slow","rules":[{"ride_allowed":true,"ride_through_allowed":true,"maximum_speed_kph":10}]}},
        {"type":"Feature","geometry":{"type":"MultiPolygon","coordinates":[${square(32.0800, 34.7800, 0.06)}]},
         "properties":{"name":"The whole city","rules":[{"ride_allowed":false,"ride_through_allowed":true}]}}
    ]}}}"""

    @Test fun spots_asGbfs2ListsThem() {
        val spots = LimeParking.parseSpots(stations2)
        assertEquals(listOf("a1", "a2", "far"), spots.map { it.id })
        assertEquals("Allenby 16", spots[0].name)
        assertEquals(32.0730, spots[0].lat, 1e-9); assertEquals(34.7660, spots[0].lon, 1e-9)
    }

    @Test fun spots_asGbfs3NamesThem() {
        val json = """{"version":"3.0","data":{"stations":[
            {"station_id":"x","name":[{"text":"אלנבי 16","language":"he"},{"text":"Allenby 16","language":"en"}],"lat":32.073,"lon":34.766}]}}"""
        assertEquals("אלנבי 16", LimeParking.parseSpots(json).single().name)
    }

    @Test fun zones_onlyWhereARideCantEnd_andNotTheWholeCity() {
        val zones = LimeParking.parseZones(zones2)
        assertEquals(2, zones.size)
        val data = LimeParking.Data(emptyList(), zones)
        assertTrue(data.noParkingAt(32.0700, 34.7650))      // the beach
        assertTrue(data.noParkingAt(32.0800, 34.7700))      // the market: no riding at all
        assertFalse(data.noParkingAt(32.0760, 34.7680))     // only slow
        assertFalse(data.noParkingAt(32.0730, 34.7660))     // an ordinary street
    }

    @Test fun zones_asGbfs3WordsTheRule() {
        val json = """{"version":"3.0","data":{"geofencing_zones":{"type":"FeatureCollection","features":[
            {"type":"Feature","geometry":{"type":"MultiPolygon","coordinates":[${square(32.07, 34.765, 0.001)}]},
             "properties":{"name":[{"text":"Beach","language":"en"}],"rules":[{"vehicle_type_ids":["1"],"ride_start_allowed":true,"ride_end_allowed":false,"ride_through_allowed":true}]}},
            {"type":"Feature","geometry":{"type":"MultiPolygon","coordinates":[${square(32.09, 34.775, 0.001)}]},
             "properties":{"rules":[{"ride_start_allowed":true,"ride_end_allowed":true,"ride_through_allowed":true,"station_parking":true}]}}
        ]},"global_rules":[]}}"""
        assertEquals(1, LimeParking.parseZones(json).size)
    }

    @Test fun feeds_byName_bothLayouts() {
        val v2 = """{"version":"2.2","data":{"en":{"feeds":[
            {"name":"station_information","url":"https://data.lime.bike/x/station_information"},
            {"name":"geofencing_zones","url":"https://data.lime.bike/x/geofencing_zones"},
            {"name":"plain","url":"http://not-secure.example/x"}]}}}"""
        assertEquals("https://data.lime.bike/x/station_information", LimeParking.parseFeeds(v2)["station_information"])
        assertEquals(setOf("station_information", "geofencing_zones"), LimeParking.parseFeeds(v2).keys)
        val v3 = """{"version":"3.0","data":{"feeds":[{"name":"station_information","url":"https://data.lime.bike/y/si.json"}]}}"""
        assertEquals("https://data.lime.bike/y/si.json", LimeParking.parseFeeds(v3)["station_information"])
    }

    @Test fun aRide_whatsAroundIt_andTheSpotNearestItsEnd() {
        val all = LimeParking.Data(LimeParking.parseSpots(stations2), LimeParking.parseZones(zones2))
        val ride = Leg(LegKind.BIKE, shape = listOf(32.0700 to 34.7600, 32.0731 to 34.7661))
        val p = rideParking(all, listOf(Leg(LegKind.WALK), ride, Leg(LegKind.WALK, shape = listOf(32.0731 to 34.7661, 32.0733 to 34.7663))))!!
        assertEquals(32.0731 to 34.7661, p.end)
        assertEquals("a1", p.nearest!!.first.id)
        assertTrue(p.nearest!!.second < 20)
        assertEquals(setOf("a1", "a2"), p.around.spots.map { it.id }.toSet())   // not Haifa
        assertEquals(1, p.around.zones.size)                                    // the beach, not the far market
        assertFalse(p.endInNoParking)
        // On the map: every spot once with a sign, the nearest to the end last (on top) and in the larger one.
        val signs = parkingMarks(p)
        assertEquals(p.around.spots.map { it.lat to it.lon }.toSet(), signs.map { it.lat to it.lon }.toSet())
        assertEquals(p.around.spots.size, signs.size)
        assertEquals(32.0730 to 34.7660, signs.last().let { it.lat to it.lon })
        assertFalse(signs.last().icon in signs.dropLast(1).map { it.icon })
        assertEquals(emptyList<Any>(), parkingMarks(null))
    }

    @Test fun noRidingOfYourOwn_orOutsideLimesArea_nothing() {
        val all = LimeParking.Data(LimeParking.parseSpots(stations2), emptyList())
        assertNull(rideEnd(listOf(Leg(LegKind.WALK), Leg(LegKind.RIDE))))
        assertNull(rideParking(all, listOf(Leg(LegKind.RIDE, shape = listOf(32.07 to 34.76, 32.08 to 34.77)))))
        // Jerusalem: Lime's Tel Aviv spots say nothing about it.
        assertNull(rideParking(all, listOf(Leg(LegKind.BIKE, shape = listOf(31.77 to 35.21, 31.78 to 35.22)))))
    }
}
