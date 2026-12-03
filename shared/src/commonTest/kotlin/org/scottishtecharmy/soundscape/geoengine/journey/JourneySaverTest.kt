package org.scottishtecharmy.soundscape.geoengine.journey

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.scottishtecharmy.soundscape.database.local.dao.FakeRouteDao
import org.scottishtecharmy.soundscape.database.local.model.MARKER_SOURCE_JOURNEY
import org.scottishtecharmy.soundscape.database.local.model.MarkerEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteEntity
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class JourneySaverTest {

    private val degreesPerMetre = 1.0 / 111_320.0

    private fun at(northMetres: Double) = LngLatAlt(0.0, northMetres * degreesPerMetre)

    private fun anchor(northMetres: Double, atMillis: Long) =
        JourneyEvent.Anchor(at(northMetres), atMillis, speedMps = 1.4, inVehicle = false)

    /** A kilometre walked, with a turn and a shop along the way. */
    private fun aJourney(): List<JourneyEvent> =
        (0..1000 step 100).map { anchor(it.toDouble(), it * 10L) } +
            JourneyEvent.Turn(at(400.0), 4_001L, "Beech Avenue", "Roselea Drive", -90.0) +
            JourneyEvent.Landmark(at(700.0), 7_001L, "Tesco")

    private fun saver(dao: FakeRouteDao) = JourneySaver(dao, strings = null)

    private suspend fun JourneySaver.saveNamed(
        events: List<JourneyEvent>,
        names: Map<Double, String> = emptyMap(),
    ) = save(
        events,
        nameFor = { point -> names[point.latitude] },
        dateStamp = "11 September",
    )

    @Test
    fun savesTheJourneyAsARouteWithItsWaypointsInOrder() = runTest {
        val dao = FakeRouteDao()
        val result = saver(dao).saveNamed(aJourney())

        val saved = assertIs<JourneySaveResult.Saved>(result)
        assertEquals(4, saved.waypointCount)   // start, turn, Tesco, destination
        assertTrue(saved.distanceMetres > 900.0, "distance was ${saved.distanceMetres}")

        val route = dao.getRouteWithMarkers(saved.routeId)!!
        assertEquals(
            listOf("Journey start", "Beech Avenue and Roselea Drive", "Tesco", "Destination"),
            route.markers.map { it.name },
        )
    }

    @Test
    fun namesTheRouteAfterWhereItEnded() = runTest {
        val dao = FakeRouteDao()
        val result = saver(dao).saveNamed(
            aJourney(),
            names = mapOf(at(1000.0).latitude to "Milngavie"),
        )
        assertEquals("Journey to Milngavie", assertIs<JourneySaveResult.Saved>(result).name)
    }

    @Test
    fun namesTheRouteFromWhereItStartedToWhereItEnded() = runTest {
        val result = saver(FakeRouteDao()).saveNamed(
            aJourney(),
            names = mapOf(at(0.0).latitude to "Glasgow Queen Street", at(1000.0).latitude to "Milngavie"),
        )
        assertEquals("Glasgow Queen Street to Milngavie", assertIs<JourneySaveResult.Saved>(result).name)
    }

    @Test
    fun aWalkThatEndsWhereItStartedIsNamedOnlyForWhereItEnded() = runTest {
        val result = saver(FakeRouteDao()).saveNamed(
            aJourney(),
            names = mapOf(at(0.0).latitude to "Milngavie", at(1000.0).latitude to "Milngavie"),
        )
        assertEquals("Journey to Milngavie", assertIs<JourneySaveResult.Saved>(result).name)
    }

    @Test
    fun fallsBackToTheDateWhenNothingCanBeNamed() = runTest {
        val result = saver(FakeRouteDao()).saveNamed(
            (0..1000 step 100).map { anchor(it.toDouble(), it * 10L) }
        )
        assertEquals("Journey to 11 September", assertIs<JourneySaveResult.Saved>(result).name)
    }

    @Test
    fun saysSoWhenThereIsNoJourneyToSave() = runTest {
        assertIs<JourneySaveResult.NoJourney>(saver(FakeRouteDao()).saveNamed(emptyList()))

        // Fifty metres across the road is travel, but it is not a route.
        val tooShort = (0..50 step 25).map { anchor(it.toDouble(), it * 10L) }
        assertIs<JourneySaveResult.NoJourney>(saver(FakeRouteDao()).saveNamed(tooShort))
    }

    /**
     * A walk to the nearest post box, 120m away - and measured along the track points every ten
     * metres, not between the anchors, which a walk that short has only two of, 100m apart.
     */
    @Test
    fun aShortWalkToThePostBoxCanBeSaved() = runTest {
        val walk = listOf(anchor(0.0, 0L), anchor(100.0, 70_000L)) +
            (0..120 step 10).map { JourneyEvent.TrackPoint(at(it.toDouble()), it * 700L) }
        assertIs<JourneySaveResult.Saved>(saver(FakeRouteDao()).saveNamed(walk.sortedBy { it.timestampMillis }))
    }

    // --- the requirement that shaped the design -------------------------------------------

    @Test
    fun theWaypointsNeverShowUpAmongTheUsersOwnMarkers() = runTest {
        val dao = FakeRouteDao()
        dao.insertMarker(MarkerEntity(name = "Home", longitude = 0.0, latitude = 0.5))

        saver(dao).saveNamed(aJourney())

        // The user still has exactly the one place they saved. The journey's waypoints are route
        // furniture: listing them would bury the real markers, and - because the marker tree feeds
        // the POI callouts with a 50m trigger range - walking past one off-route would announce it.
        assertEquals(listOf("Home"), dao.getUserMarkers().map { it.name })
        assertEquals(listOf("Home"), dao.getUserMarkersFlow().first().map { it.name })

        // They are in the database, though - the route needs them.
        assertTrue(dao.getAllMarkers().size > 1)
    }

    @Test
    fun twoJourneysThroughOneJunctionDoNotShareItsWaypoint() = runTest {
        val dao = FakeRouteDao()

        // Same junction, turned different ways. Reusing a marker by location - which is what
        // hand-built routes do - would make one of these recite the other's instruction.
        val leftThere = aJourney()
        val rightThere = (0..1000 step 100).map { anchor(it.toDouble(), 100_000L + it * 10L) } +
            JourneyEvent.Turn(at(400.0), 104_001L, "Beech Avenue", "Milngavie Road", 90.0)

        val first = assertIs<JourneySaveResult.Saved>(saver(dao).saveNamed(leftThere))
        val second = assertIs<JourneySaveResult.Saved>(saver(dao).saveNamed(rightThere))

        val firstNames = dao.getRouteWithMarkers(first.routeId)!!.markers.map { it.name }
        val secondNames = dao.getRouteWithMarkers(second.routeId)!!.markers.map { it.name }

        assertTrue(firstNames.any { it == "Beech Avenue and Roselea Drive" }, "got $firstNames")
        assertTrue(secondNames.any { it == "Beech Avenue and Milngavie Road" }, "got $secondNames")
    }

    @Test
    fun twoJourneysSavedTheSameDayStayTwoRoutes() = runTest {
        val dao = FakeRouteDao()
        // Identical in every way a route is compared by - RouteEntity.equals is name and
        // description only - except when they happened.
        val first = assertIs<JourneySaveResult.Saved>(saver(dao).saveNamed(aJourney()))
        val later: List<JourneyEvent> = aJourney().map {
            when (it) {
                is JourneyEvent.Anchor -> it.copy(timestampMillis = it.timestampMillis + 3_600_000L)
                is JourneyEvent.Turn -> it.copy(timestampMillis = it.timestampMillis + 3_600_000L)
                is JourneyEvent.Landmark -> it.copy(timestampMillis = it.timestampMillis + 3_600_000L)
                is JourneyEvent.Alighting -> it.copy(timestampMillis = it.timestampMillis + 3_600_000L)
                is JourneyEvent.WayWalked -> it.copy(timestampMillis = it.timestampMillis + 3_600_000L)
                is JourneyEvent.TrackPoint -> it.copy(timestampMillis = it.timestampMillis + 3_600_000L)
            }
        }
        val second = assertIs<JourneySaveResult.Saved>(saver(dao).saveNamed(later))

        assertTrue(first.routeId != second.routeId, "both saved as route ${first.routeId}")
        assertEquals(2, dao.getAllRoutes().size)
    }

    @Test
    fun theRouteIsDescribedInWordsAPersonCanRead() = runTest {
        // The description is shown under the route's name, read out by the screen reader, editable
        // and exported. It used to be "journey:1758300000000".
        val dao = FakeRouteDao()
        val saved = assertIs<JourneySaveResult.Saved>(saver(dao).saveNamed(aJourney()))
        assertEquals("11 September", dao.getRouteWithMarkers(saved.routeId)!!.route.description)
    }

    @Test
    fun deletingARecordedRouteTakesItsWaypointsWithIt() = runTest {
        // They are kept out of every list of markers, so one left behind could never be seen or
        // removed again. The user's own marker is theirs and stays.
        val dao = FakeRouteDao()
        dao.insertMarker(MarkerEntity(name = "Home", longitude = 0.0, latitude = 0.5))
        val saved = assertIs<JourneySaveResult.Saved>(saver(dao).saveNamed(aJourney()))

        dao.removeRouteAndItsWaypoints(saved.routeId)

        assertEquals(listOf("Home"), dao.getAllMarkers().map { it.name })
    }

    @Test
    fun aRecordedWaypointIsNeverMistakenForTheUsersMarkerAtTheSameSpot() = runTest {
        // A junction is a junction: the user can have saved a marker on the exact coordinates a
        // journey turned at. Everything that looks a marker up by location is asking about theirs.
        val dao = FakeRouteDao()
        saver(dao).saveNamed(aJourney())
        val junction = at(400.0)
        assertEquals(null, dao.getMarkerByLocation(junction.longitude, junction.latitude))

        val mine = dao.insertMarker(
            MarkerEntity(name = "The corner", longitude = junction.longitude, latitude = junction.latitude)
        )
        assertEquals(mine, dao.getMarkerByLocation(junction.longitude, junction.latitude)?.markerId)
    }

    @Test
    fun recordedRoutesDoNotShareWaypointsWhenImportedEither() = runTest {
        // insertRouteWithNewMarkers is the path a restore or an import takes. Two journeys through
        // one junction must not end up sharing its waypoint, which one could then edit for both.
        val source = FakeRouteDao()
        val first = assertIs<JourneySaveResult.Saved>(saver(source).saveNamed(aJourney()))
        val imported = FakeRouteDao()
        val markers = source.getRouteWithMarkers(first.routeId)!!.markers
            .map { MarkerEntity(0, it.name, it.longitude, it.latitude, it.fullAddress, it.source) }

        val a = imported.insertRouteWithNewMarkers(RouteEntity(name = "A", description = ""), markers)
        val b = imported.insertRouteWithNewMarkers(
            RouteEntity(name = "B", description = ""),
            markers.map { MarkerEntity(0, it.name + " again", it.longitude, it.latitude, it.fullAddress, it.source) },
        )

        val idsA = imported.getRouteWithMarkers(a)!!.markers.map { it.markerId }.toSet()
        val idsB = imported.getRouteWithMarkers(b)!!.markers.map { it.markerId }.toSet()
        assertTrue(idsA.intersect(idsB).isEmpty(), "routes share markers $idsA / $idsB")
    }

    @Test
    fun editingARecordedRouteKeepsItsWaypointsJourneyWaypoints() = runTest {
        // The editor hands waypoints back by id with only a name and a position. Adding one new
        // marker sends the whole route down insertRouteWithNewMarkers, which used to re-insert
        // every waypoint it couldn't find by location - replacing the row and losing its source,
        // so the junction would start announcing itself as one of the user's own markers.
        val dao = FakeRouteDao()
        val saved = assertIs<JourneySaveResult.Saved>(saver(dao).saveNamed(aJourney()))
        val before = dao.getRouteWithMarkers(saved.routeId)!!

        val handedBack = before.markers.map {
            MarkerEntity(markerId = it.markerId, name = it.name, longitude = it.longitude, latitude = it.latitude)
        } + MarkerEntity(name = "New stop", longitude = 0.2, latitude = 0.2)
        dao.insertRouteWithNewMarkers(before.route, handedBack)

        val turn = dao.getRouteWithMarkers(saved.routeId)!!.markers
            .single { it.name == "Beech Avenue and Roselea Drive" }
        assertEquals(MARKER_SOURCE_JOURNEY, turn.source)
    }

    @Test
    fun aTurnWaypointIsTheJunctionWithNoInstruction() = runTest {
        // Which way to go there is the saved path's to say, not the beacon's
        val dao = FakeRouteDao()
        val saved = assertIs<JourneySaveResult.Saved>(saver(dao).saveNamed(aJourney()))

        val turn = dao.getRouteWithMarkers(saved.routeId)!!.markers
            .single { it.name == "Beech Avenue and Roselea Drive" }
        assertEquals("", turn.fullAddress)
    }

    // --- the path walked, for following the journey afterwards ----------------------------

    private fun wayWalked(osmId: Long, fromNorth: Double, toNorth: Double, atMillis: Long, inVehicle: Boolean = false) =
        JourneyEvent.WayWalked(
            location = at(toNorth),
            timestampMillis = atMillis,
            osmId = osmId,
            coordinates = listOf(at(fromNorth), at(toNorth)),
            wayClass = "path",
            wayName = null,
            walkedMetres = toNorth - fromNorth,
            wayLength = toNorth - fromNorth,
            inVehicle = inVehicle,
        )

    @Test
    fun savesThePathWalkedWithTheRoute() = runTest {
        val dao = FakeRouteDao()
        val events = (aJourney() + listOf(
            wayWalked(1, 0.0, 400.0, 4_000L),
            // The same Way again straight after - there and back along a spur - is kept once
            wayWalked(1, 0.0, 400.0, 4_500L),
            wayWalked(2, 400.0, 700.0, 7_000L, inVehicle = true),
            wayWalked(3, 700.0, 1000.0, 9_999L),
            // Only touched: 5m of a 300m Way
            wayWalked(4, 700.0, 1000.0, 9_999L).copy(walkedMetres = 5.0),
        )).sortedBy { it.timestampMillis }

        val saved = assertIs<JourneySaveResult.Saved>(saver(dao).saveNamed(events))

        val ways = dao.getAllRouteWaysFlow().first()
        // A ride is no path to follow
        assertEquals(listOf(1L, 3L), ways.map { it.osmId })
        assertEquals(listOf(0, 1), ways.map { it.wayOrder })
        assertTrue(ways.all { it.routeId == saved.routeId })

        dao.removeRouteAndItsWaypoints(saved.routeId)
        assertTrue(dao.getAllRouteWaysFlow().first().isEmpty())
    }
}
