package org.scottishtecharmy.soundscape.geoengine.journey

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.scottishtecharmy.soundscape.database.local.dao.FakeRouteDao
import org.scottishtecharmy.soundscape.database.local.model.MARKER_SOURCE_JOURNEY
import org.scottishtecharmy.soundscape.database.local.model.MarkerEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteWayEntity
import org.scottishtecharmy.soundscape.database.local.model.encodeRouteWayGeometry
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Moving the start or end of a saved route, its waypoints and saved path together - see trimRoute. */
class RouteTrimmerTest {

    private val degreesPerMetre = 1.0 / 111_320.0
    private fun north(metres: Double, east: Double = 0.0) =
        LngLatAlt(east * degreesPerMetre / 0.56, 55.94 + metres * degreesPerMetre)

    private fun waypoint(name: String, metres: Double, source: String? = MARKER_SOURCE_JOURNEY) =
        MarkerEntity(name = name, longitude = north(metres).longitude, latitude = north(metres).latitude, source = source)

    /**
     * A recorded journey 300m due north: three stretches of path of 100m - the middle one stored
     * running south, as the map can have it - and waypoints at the start, 150m, 280m and the end.
     */
    private suspend fun journey(dao: FakeRouteDao): Long {
        val markers = listOf(
            waypoint("Journey start", 0.0),
            waypoint("Turn", 150.0),
            waypoint("Shop", 280.0),
            waypoint("Destination", 300.0),
        )
        val ways = listOf(
            listOf(north(0.0), north(100.0)),
            listOf(north(200.0), north(100.0)),
            listOf(north(200.0), north(300.0)),
        ).mapIndexed { index, coordinates ->
            RouteWayEntity(
                routeId = 0, wayOrder = index, osmId = index + 1L, wayClass = "path", wayName = null,
                geometry = encodeRouteWayGeometry(coordinates),
                // The middle stretch is uncertain, which trimming has to keep
                uncertain = index == 1,
            )
        }
        return dao.insertRouteWithJourneyMarkers(RouteEntity(name = "Journey to Tesco", description = ""), markers, ways)
    }

    private suspend fun FakeRouteDao.names(routeId: Long) = getRouteWithMarkers(routeId)!!.markers.map { it.name }
    private suspend fun FakeRouteDao.wayIds(routeId: Long) =
        getAllRouteWaysFlow().first().filter { it.routeId == routeId }.sortedBy { it.wayOrder }.map { it.osmId }

    @Test
    fun endingARouteEarlyDropsTheWaypointsAndPathAfterIt() = runTest {
        val dao = FakeRouteDao()
        val id = journey(dao)
        val result = trimRoute(dao, id, north(190.0, east = 3.0), RouteEnd.END, "Tesco Main entrance")
        assertEquals(RouteTrimResult.Trimmed("Journey to Tesco", 3), result)
        assertEquals(listOf("Journey start", "Turn", "Tesco Main entrance"), dao.names(id))
        assertEquals(listOf(1L, 2L), dao.wayIds(id))
        // The waypoints dropped were only there for the route, so they're gone altogether
        assertTrue(dao.markersFlow.value.none { it.name == "Shop" || it.name == "Destination" })
    }

    @Test
    fun startingARouteLaterDropsTheWaypointsAndPathBeforeIt() = runTest {
        val dao = FakeRouteDao()
        val id = journey(dao)
        trimRoute(dao, id, north(120.0), RouteEnd.START, "Station Road")
        assertEquals(listOf("Station Road", "Turn", "Shop", "Destination"), dao.names(id))
        assertEquals(listOf(2L, 3L), dao.wayIds(id))
        assertEquals(listOf(0, 1), dao.getAllRouteWaysFlow().first().filter { it.routeId == id }.map { it.wayOrder })
        assertEquals(listOf(true, false), dao.getAllRouteWaysFlow().first().filter { it.routeId == id }.map { it.uncertain })
    }

    @Test
    fun aWaypointRightBesideTheNewEndGoesWithWhatsCut() = runTest {
        val dao = FakeRouteDao()
        val id = journey(dao)
        // The turn at 150m would be arrived at in the same few steps as an end at 155m
        trimRoute(dao, id, north(155.0), RouteEnd.END, "Here")
        assertEquals(listOf("Journey start", "Here"), dao.names(id))
    }

    @Test
    fun somewhereOffTheRouteChangesNothing() = runTest {
        val dao = FakeRouteDao()
        val id = journey(dao)
        val result = trimRoute(dao, id, north(150.0, east = 200.0), RouteEnd.END, "Elsewhere")
        assertIs<RouteTrimResult.NotOnRoute>(result)
        assertEquals(listOf("Journey start", "Turn", "Shop", "Destination"), dao.names(id))
        assertEquals(listOf(1L, 2L, 3L), dao.wayIds(id))
    }

    @Test
    fun endingItAtItsStartLeavesNothingAndChangesNothing() = runTest {
        val dao = FakeRouteDao()
        val id = journey(dao)
        assertIs<RouteTrimResult.TooShort>(trimRoute(dao, id, north(5.0), RouteEnd.END, "Here"))
        assertEquals(4, dao.names(id).size)
    }

    @Test
    fun aRouteBuiltByHandIsTrimmedAlongItsWaypointsAndKeepsTheUsersMarkers() = runTest {
        val dao = FakeRouteDao()
        val markers = listOf(
            waypoint("Home", 0.0, source = null),
            waypoint("Library", 150.0, source = null),
            waypoint("Park", 300.0, source = null),
        ).map { it to dao.insertMarker(it) }.map { (marker, id) ->
            MarkerEntity(id, marker.name, marker.longitude, marker.latitude)
        }
        val id = dao.insertRouteWithExistingMarkers(RouteEntity(name = "To the park", description = ""), markers)
        trimRoute(dao, id, north(200.0), RouteEnd.END, "Gate")
        assertEquals(listOf("Home", "Library", "Gate"), dao.names(id))
        // The park is still one of the user's own markers, just not on this route
        assertTrue(dao.getUserMarkers().any { it.name == "Park" })
        assertTrue(dao.getUserMarkers().none { it.name == "Gate" })
    }
}
