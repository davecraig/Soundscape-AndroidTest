package org.scottishtecharmy.soundscape.geoengine.utils

import org.scottishtecharmy.soundscape.database.local.model.decodeRouteWayGeometry
import org.scottishtecharmy.soundscape.geoengine.journey.JourneyEvent
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.OsmRoute
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.Way
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.nameFromRoutes
import org.scottishtecharmy.soundscape.geoengine.utils.rulers.CheapRuler
import org.scottishtecharmy.soundscape.geojsonparser.geojson.FeatureCollection
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LineString
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How the Ways the tiles produce are matched to the stretches of a saved journey's path, as the map
 * and the way the tiles split it change underneath - see PersonalRouteIndex.
 */
class PersonalRoutesTest {

    private val origin = LngLatAlt(-4.3, 55.94)
    private val ruler = CheapRuler(origin.latitude)

    /** A point [east] and [north] metres from the origin. */
    private fun at(east: Double, north: Double): LngLatAlt =
        ruler.destination(ruler.destination(origin, north, 0.0), east, 90.0)

    private fun line(vararg points: Pair<Double, Double>) =
        LineString(*points.map { at(it.first, it.second) }.toTypedArray())

    private fun way(osmId: Long, wayClass: String, vararg points: Pair<Double, Double>, name: String? = null) =
        Way().apply {
            this.osmId = osmId
            featureValue = wayClass
            this.name = name
            geometry = line(*points)
            length = ruler.lineLength(geometry as LineString)
        }

    private fun segment(
        order: Int,
        osmId: Long,
        wayClass: String,
        vararg points: Pair<Double, Double>,
        name: String? = null,
        routeId: Long = 7,
    ) = PersonalRouteSegment(routeId, "Journey to Mugdock", order, osmId, wayClass, name, line(*points))

    private fun PersonalRouteIndex.match(way: Way) = matches(way, ruler)

    @Test
    fun theWayThatWasWalkedMatchesById() {
        val index = PersonalRouteIndex(listOf(segment(0, 1, "path", 0.0 to 0.0, 0.0 to 200.0)))
        val found = index.match(way(1, "path", 0.0 to 0.0, 0.0 to 200.0))
        assertEquals(listOf(PersonalRouteMatch.BY_ID), found.map { it.second })
    }

    @Test
    fun aWaySplitByANewJunctionMatchesOnBothSides() {
        val index = PersonalRouteIndex(listOf(segment(0, 1, "path", 0.0 to 0.0, 0.0 to 200.0)))
        assertEquals(1, index.match(way(1, "path", 0.0 to 0.0, 0.0 to 90.0)).size)
        assertEquals(1, index.match(way(1, "path", 0.0 to 90.0, 0.0 to 200.0)).size)
    }

    @Test
    fun twoStretchesJoinedIntoOneWayStillMatch() {
        val index = PersonalRouteIndex(
            listOf(
                segment(0, 1, "path", 0.0 to 0.0, 0.0 to 100.0),
                segment(1, 1, "path", 0.0 to 100.0, 0.0 to 200.0),
            )
        )
        val found = index.match(way(1, "path", 0.0 to 0.0, 0.0 to 200.0))
        assertEquals(setOf(0, 1), found.map { it.first.order }.toSet())
    }

    @Test
    fun theRestOfTheOsmWayPastWhereTheWalkTurnedOffIsNotOnIt() {
        // Walked the first 100m of OSM way 1, then turned off at the junction there. The tiles'
        // next Way along OSM way 1 runs on from that junction and has the same id.
        val index = PersonalRouteIndex(listOf(segment(0, 1, "path", 0.0 to 0.0, 0.0 to 100.0)))
        assertTrue(index.match(way(1, "path", 0.0 to 100.0, 0.0 to 250.0)).isEmpty())
    }

    @Test
    fun aPavementBesideTheRoadIsNotTheRoad() {
        val index = PersonalRouteIndex(listOf(segment(0, 1, "secondary", 0.0 to 0.0, 0.0 to 200.0)))
        assertTrue(index.match(way(2, "footway", 5.0 to 0.0, 5.0 to 200.0)).isEmpty())
    }

    @Test
    fun aParallelPathOfTheSameKindIsNotThePath() {
        val index = PersonalRouteIndex(listOf(segment(0, 1, "path", 0.0 to 0.0, 0.0 to 200.0)))
        assertTrue(index.match(way(2, "path", 12.0 to 0.0, 12.0 to 200.0)).isEmpty())
    }

    @Test
    fun anOsmEditThatChangedTheIdStillMatchesByGeometry() {
        val index = PersonalRouteIndex(listOf(segment(0, 1, "path", 0.0 to 0.0, 0.0 to 200.0)))
        val found = index.match(way(99, "path", 2.0 to 0.0, 2.0 to 120.0))
        assertEquals(listOf(PersonalRouteMatch.BY_GEOMETRY), found.map { it.second })
    }

    @Test
    fun anOsmEditThatAlsoChangedWhatTheWayIsDoesNotMatch() {
        val index = PersonalRouteIndex(listOf(segment(0, 1, "path", 0.0 to 0.0, 0.0 to 200.0)))
        assertTrue(index.match(way(99, "track", 2.0 to 0.0, 2.0 to 120.0)).isEmpty())
    }

    @Test
    fun aRetaggedWayWithItsIdStillMatches() {
        val index = PersonalRouteIndex(listOf(segment(0, 1, "path", 0.0 to 0.0, 0.0 to 200.0)))
        assertEquals(1, index.match(way(1, "track", 0.0 to 0.0, 0.0 to 200.0, name = "Drumclog Track")).size)
    }

    @Test
    fun aDifferentlyNamedWayWithANewIdDoesNotMatch() {
        val index = PersonalRouteIndex(
            listOf(segment(0, 1, "residential", 0.0 to 0.0, 0.0 to 200.0, name = "Moor Road"))
        )
        assertTrue(index.match(way(99, "residential", 0.0 to 0.0, 0.0 to 200.0, name = "Park Road")).isEmpty())
        assertEquals(1, index.match(way(99, "residential", 0.0 to 0.0, 0.0 to 200.0, name = "Moor Road")).size)
    }

    @Test
    fun attachingAddsTheJourneyAndNamesTheWayOnlyWhenItIsFollowed() {
        val index = PersonalRouteIndex(listOf(segment(0, 1, "path", 0.0 to 0.0, 0.0 to 200.0)))

        val notFollowing = way(1, "path", 0.0 to 0.0, 0.0 to 200.0)
        index.attach(FeatureCollection().apply { addFeature(notFollowing) }, followedRoute = null, ruler)
        assertEquals(listOf(-7L), notFollowing.routes.map { it.followKey })
        assertTrue(notFollowing.routes.single().personal)
        assertNull(notFollowing.name)

        val following = way(1, "path", 0.0 to 0.0, 0.0 to 200.0)
        index.attach(FeatureCollection().apply { addFeature(following) }, followedRoute = -7L, ruler)
        assertEquals("Journey to Mugdock", following.name)
    }

    @Test
    fun followingAJourneyRenamesAPathNamedAfterAnOsmRoute() {
        val index = PersonalRouteIndex(listOf(segment(0, 1, "path", 0.0 to 0.0, 0.0 to 200.0)))
        val whw = OsmRoute(16287, "hiking", network = "nwn", name = "West Highland Way")
        val path = way(1, "path", 0.0 to 0.0, 0.0 to 200.0, name = "West Highland Way").apply {
            routes = listOf(whw)
        }
        index.attach(FeatureCollection().apply { addFeature(path) }, followedRoute = -7L, ruler)
        assertEquals("Journey to Mugdock", path.name)
    }

    @Test
    fun anUncertainStretchIsMarkedOnTheWayUntilTheJourneyIsChecked() {
        val stretch = PersonalRouteSegment(7, "Journey to Mugdock", 0, 1, "path", null, line(0.0 to 0.0, 0.0 to 200.0), uncertain = true)
        val unchecked = PersonalRouteIndex(listOf(stretch))
        val onIt = way(1, "path", 0.0 to 0.0, 0.0 to 200.0)
        unchecked.attach(FeatureCollection().apply { addFeature(onIt) }, followedRoute = null, ruler)
        assertTrue(onIt.routes.single().uncertain)

        val checked = PersonalRouteIndex(listOf(stretch), checkedRoutes = setOf(7))
        val onItChecked = way(1, "path", 0.0 to 0.0, 0.0 to 200.0)
        checked.attach(FeatureCollection().apply { addFeature(onItChecked) }, followedRoute = null, ruler)
        assertEquals(false, onItChecked.routes.single().uncertain)
        assertTrue(checked.isChecked(7))
    }

    @Test
    fun aJourneyNeverNamesAPathItIsNotBeingFollowedOn() {
        val journey = personalRoute(7, "Journey to Mugdock")
        assertNull(nameFromRoutes(listOf(journey), isCycleway = false))
        assertEquals("Journey to Mugdock", nameFromRoutes(listOf(journey), isCycleway = false, followedRoute = -7L))
    }

    // --- Repairing a path the map has changed under ---

    private fun walked(osmId: Long, vararg points: Pair<Double, Double>) = JourneyEvent.WayWalked(
        location = at(points.last().first, points.last().second),
        timestampMillis = 0L,
        osmId = osmId,
        coordinates = points.map { at(it.first, it.second) },
        wayClass = "path",
        wayName = null,
        walkedMetres = 100.0,
        wayLength = 100.0,
    )

    private val realigned = listOf(
        segment(0, 1, "path", 0.0 to 0.0, 0.0 to 100.0),
        segment(1, 2, "path", 0.0 to 100.0, 0.0 to 200.0),
        segment(2, 3, "path", 0.0 to 200.0, 0.0 to 300.0),
    )

    // The path now runs 25m to the east between the two junctions
    private val detour = walked(4, 0.0 to 100.0, 25.0 to 130.0, 25.0 to 170.0, 0.0 to 200.0)

    @Test
    fun aStretchTheMapNoLongerHasIsReplacedByTheWayRoundIt() {
        val ways = planPersonalRouteRepair(
            segments = realigned,
            from = at(0.0, 90.0),
            to = at(0.0, 210.0),
            isGone = { it.osmId == 2L },
            // The stretch it left from is in the walk too, and stays as it was
            walked = listOf(walked(1, 0.0 to 0.0, 0.0 to 100.0), detour),
            ruler = ruler,
        )
        assertNotNull(ways)
        assertEquals(listOf(1L, 4L, 3L), ways.map { it.osmId })
        assertEquals(listOf(0, 1, 2), ways.map { it.wayOrder })
        assertEquals(4, decodeRouteWayGeometry(ways[1].geometry).size)
    }

    @Test
    fun walkedTheOtherWayTheRepairIsInTheSameOrder() {
        val ways = planPersonalRouteRepair(
            segments = realigned,
            from = at(0.0, 210.0),
            to = at(0.0, 90.0),
            isGone = { it.osmId == 2L },
            walked = listOf(detour),
            ruler = ruler,
        )
        assertEquals(listOf(1L, 4L, 3L), ways?.map { it.osmId })
    }

    @Test
    fun aDetourRoundAStretchThatIsStillThereChangesNothing() {
        val ways = planPersonalRouteRepair(
            segments = realigned,
            from = at(0.0, 90.0),
            to = at(0.0, 210.0),
            isGone = { false },
            walked = listOf(detour),
            ruler = ruler,
        )
        assertNull(ways)
    }

    @Test
    fun leavingAndRejoiningTheSameStretchRepairsNothing() {
        val ways = planPersonalRouteRepair(
            segments = realigned,
            from = at(0.0, 120.0),
            to = at(0.0, 180.0),
            isGone = { true },
            walked = listOf(detour),
            ruler = ruler,
        )
        assertNull(ways)
    }
}
