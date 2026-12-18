package uk.noammm.kav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uk.noammm.kav.data.Moovit
import uk.noammm.kav.data.Moovit.Leg
import uk.noammm.kav.data.Moovit.LegKind
import uk.noammm.kav.ui.MAPS_BICYCLE
import uk.noammm.kav.ui.MAPS_SCOOTER
import uk.noammm.kav.ui.mapsNavUri
import uk.noammm.kav.ui.mapsWebUri
import uk.noammm.kav.ui.selfRideEnd

/**
 * Handing a ride of your own to Google Maps (18 Dec 2026: "a button here to just start the route
 * on Google maps with a scooter"): which routes get the button, where it navigates to, and the links.
 */
class MapsHandoffTest {
    private val end = 32.0655 to 34.7703
    private val lineEnd = 32.07 to 34.78
    private fun trip(vararg legs: Leg) = Moovit.Itinerary("g", 0, legs.toList(), 0, 0)
    private val bike = Leg(LegKind.BIKE, shape = listOf(32.08 to 34.79, lineEnd))

    @Test fun aRideOfYourOwn_goesToThePlaceAskedFor() {
        assertEquals(end, selfRideEnd(trip(bike), end))
        assertEquals(end, selfRideEnd(trip(Leg(LegKind.WALK), bike, Leg(LegKind.WALK)), end))
    }

    @Test fun placeNotKnown_theEndOfTheRoutesLine() {
        assertEquals(lineEnd, selfRideEnd(trip(bike), null))
    }

    @Test fun routesWithABusOrTaxi_orOnFoot_getNoButton() {
        assertNull(selfRideEnd(trip(bike, Leg(LegKind.WAIT), Leg(LegKind.RIDE)), end))
        assertNull(selfRideEnd(trip(Leg(LegKind.TAXI)), end))
        assertNull(selfRideEnd(trip(Leg(LegKind.WALK)), end))
    }

    @Test fun theLinks() {
        assertEquals("google.navigation:q=32.0655,34.7703&mode=l", mapsNavUri(end, MAPS_SCOOTER))
        assertEquals("google.navigation:q=32.0655,34.7703&mode=b", mapsNavUri(end, MAPS_BICYCLE))
        assertEquals(
            "https://www.google.com/maps/dir/?api=1&destination=32.0655,34.7703&travelmode=two-wheeler&dir_action=navigate",
            mapsWebUri(end, MAPS_SCOOTER),
        )
        assertEquals(
            "https://www.google.com/maps/dir/?api=1&destination=32.0655,34.7703&travelmode=bicycling&dir_action=navigate",
            mapsWebUri(end, MAPS_BICYCLE),
        )
    }
}
