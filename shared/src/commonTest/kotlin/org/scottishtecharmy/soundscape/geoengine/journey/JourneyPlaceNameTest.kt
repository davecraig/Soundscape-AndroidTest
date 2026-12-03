package org.scottishtecharmy.soundscape.geoengine.journey

import org.scottishtecharmy.soundscape.geoengine.GridState
import org.scottishtecharmy.soundscape.geoengine.TreeId
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.MvtFeature
import org.scottishtecharmy.soundscape.geoengine.utils.FeatureTree
import org.scottishtecharmy.soundscape.geoengine.utils.getDestinationCoordinate
import org.scottishtecharmy.soundscape.geoengine.utils.rulers.CheapRuler
import org.scottishtecharmy.soundscape.geojsonparser.geojson.FeatureCollection
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import org.scottishtecharmy.soundscape.geojsonparser.geojson.Point
import org.scottishtecharmy.soundscape.geojsonparser.geojson.Polygon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What a saved journey's ends are called when the map has more than an address for them. */
class JourneyPlaceNameTest {
    private val origin = LngLatAlt(-4.25, 55.86)
    private val ruler = CheapRuler(origin.latitude)

    private fun at(east: Double, north: Double) =
        getDestinationCoordinate(getDestinationCoordinate(origin, 90.0, east), 0.0, north)

    /** A square [half] metres either side of [east], [north]. */
    private fun area(name: String, east: Double, north: Double, half: Double, type: String = "building") =
        MvtFeature().apply {
            this.name = name
            featureType = type
            geometry = Polygon(
                arrayListOf(
                    at(east - half, north - half), at(east + half, north - half),
                    at(east + half, north + half), at(east - half, north + half),
                    at(east - half, north - half),
                )
            )
        }

    private fun point(name: String, east: Double, north: Double, type: String) = MvtFeature().apply {
        this.name = name
        featureType = type
        geometry = Point(at(east, north))
    }

    private fun grid(pois: List<MvtFeature> = emptyList(), transit: List<MvtFeature> = emptyList()) =
        GridState().apply {
            validateContext = false
            ruler = this@JourneyPlaceNameTest.ruler
            featureTrees[TreeId.POIS.id] = FeatureTree(FeatureCollection().apply { pois.forEach { addFeature(it) } })
            featureTrees[TreeId.TRANSIT_STOPS.id] = FeatureTree(FeatureCollection().apply { transit.forEach { addFeature(it) } })
        }

    @Test
    fun aStationNearbyNamesIt() {
        // Arriving at an entrance, outside the building
        val grid = grid(transit = listOf(area("Glasgow Queen Street", 0.0, 60.0, 25.0)))
        assertEquals("Glasgow Queen Street", journeyPlaceName(grid, at(0.0, 0.0)))
    }

    @Test
    fun aBusStopDoesNot() {
        val grid = grid(transit = listOf(point("West George Street / Queen Street Station", 5.0, 0.0, "highway")))
        assertNull(journeyPlaceName(grid, at(0.0, 0.0)))
    }

    @Test
    fun theMostParticularPlaceItIsInsideNamesIt() {
        val grid = grid(
            pois = listOf(
                area("University of Strathclyde", 0.0, 0.0, 300.0, type = "college"),
                area("James Weir Building", 10.0, 0.0, 30.0),
            )
        )
        assertEquals("James Weir Building", journeyPlaceName(grid, at(0.0, 0.0)))
    }

    @Test
    fun aPlaceItIsOnlyNearDoesNot() {
        // On a street between two: the GPS could put it either side
        val grid = grid(pois = listOf(area("City of Glasgow College", 0.0, 30.0, 20.0, type = "college")))
        assertNull(journeyPlaceName(grid, at(0.0, 0.0)))
    }

    // --- the place at the address ----------------------------------------------------------

    private fun shop(name: String, east: Double, number: String?, street: String?) =
        point(name, east, 0.0, "restaurant").apply {
            housenumber = number
            this.street = street
        }

    @Test
    fun thePlaceWhoseAddressItIsNamesIt() {
        // Not the nearest: All Bar One is closer, but it's number 72
        val grid = grid(
            pois = listOf(
                shop("All Bar One", 5.0, "72", "St Vincent Street"),
                shop("Bread Meats Bread", 11.0, "65", "St Vincent Street"),
                shop("Five Guys", 19.0, "57", "St Vincent Street"),
            )
        )
        assertEquals("Bread Meats Bread", journeyAddressPlaceName(grid, at(0.0, 0.0), "65 Saint Vincent Street"))
    }

    @Test
    fun theSameNumberOnAnotherStreetDoesNot() {
        val grid = grid(pois = listOf(shop("Greggs", 5.0, "65", "West Nile Street")))
        assertNull(journeyAddressPlaceName(grid, at(0.0, 0.0), "65 Saint Vincent Street"))
    }

    @Test
    fun twoPlacesAtOneAddressNameNeither() {
        val grid = grid(
            pois = listOf(
                shop("Costa", 5.0, "65", "St Vincent Street"),
                shop("Bread Meats Bread", 11.0, "65", "St Vincent Street"),
            )
        )
        assertNull(journeyAddressPlaceName(grid, at(0.0, 0.0), "65 Saint Vincent Street"))
    }

    @Test
    fun aPlaceWithNoAddressOfItsOwnDoesNot() {
        val grid = grid(pois = listOf(shop("TSB", 5.0, null, null)))
        assertNull(journeyAddressPlaceName(grid, at(0.0, 0.0), "65 Saint Vincent Street"))
    }
}
