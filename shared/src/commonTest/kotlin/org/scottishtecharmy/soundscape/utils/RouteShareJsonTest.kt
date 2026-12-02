package org.scottishtecharmy.soundscape.utils

import org.scottishtecharmy.soundscape.database.local.model.MARKER_SOURCE_JOURNEY
import org.scottishtecharmy.soundscape.database.local.model.MarkerEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteWithMarkers
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import org.scottishtecharmy.soundscape.database.local.model.encodeRouteWayGeometry
import org.scottishtecharmy.soundscape.database.local.model.RouteWayEntity
import org.scottishtecharmy.soundscape.intents.IntentParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RouteShareJsonTest {

    private fun marker(
        markerId: Long,
        name: String,
        longitude: Double,
        latitude: Double,
        fullAddress: String = "",
    ) = MarkerEntity(
        markerId = markerId,
        name = name,
        longitude = longitude,
        latitude = latitude,
        fullAddress = fullAddress,
    )

    // ----- recorded journeys -----

    /**
     * A shared journey has to arrive as a journey. Without its source every waypoint becomes one of
     * the recipient's own markers - listed among theirs, and announced whenever they pass one.
     */
    @Test
    fun aRecordedJourneySurvivesBeingSharedAndImported() {
        val route = RouteWithMarkers(
            RouteEntity(routeId = 1, name = "Journey to Milngavie", description = "14 September"),
            listOf(
                MarkerEntity(
                    markerId = 5,
                    name = "Station Road and Strathblane Road",
                    longitude = -4.31,
                    latitude = 55.94,
                    source = MARKER_SOURCE_JOURNEY,
                ),
                marker(6, "Home", -4.32, 55.95, "12 Roselea Drive"),
            ),
        )

        val imported = IntentParser.parseRouteJson(routeToShareJson(route))!!.route.markers

        assertEquals(MARKER_SOURCE_JOURNEY, imported[0].source)
        // An ordinary marker in the same route stays an ordinary marker.
        assertEquals(null, imported[1].source)
    }

    @Test
    fun aJourneySharedWhenWaypointsCarriedInstructionsStillImports() {
        // Files from before then have a reverseDirection on each turn, which is now ignored
        val json = """{"name":"R","waypoints":[{"marker":{"nickname":"A","location":{"name":"A",
            "coordinate":{"latitude":1.0,"longitude":2.0}},"estimatedAddress":"Turn left",
            "source":"journey","reverseDirection":"Turn right"},"index":0}]}"""

        val marker = IntentParser.parseRouteJson(json)!!.route.markers.single()
        assertEquals(MARKER_SOURCE_JOURNEY, marker.source)
    }

    @Test
    fun anUnrecognisedSourceCannotHideAnImportedMarker() {
        val json = """{"name":"R","waypoints":[{"marker":{"nickname":"A","location":{"name":"A",
            "coordinate":{"latitude":1.0,"longitude":2.0}},"estimatedAddress":"",
            "source":"something-else","reverseDirection":"Turn right"},"index":0}]}"""

        val marker = IntentParser.parseRouteJson(json)!!.route.markers.single()
        assertEquals(null, marker.source)
    }

    // ----- multiple markers -----

    @Test
    fun routeToShareJson_withMultipleMarkers_producesCorrectFieldsAndOrder() {
        val route = RouteWithMarkers(
            route = RouteEntity(routeId = 42, name = "Test Route", description = "A nice route"),
            markers = listOf(
                marker(markerId = 1, name = "Start", longitude = -4.25, latitude = 55.86, fullAddress = "123 Main St"),
                marker(markerId = 2, name = "End", longitude = -4.3, latitude = 55.9, fullAddress = "456 Oak Ave"),
            ),
        )

        val json = routeToShareJson(route)
        val root = Json.parseToJsonElement(json).jsonObject

        assertEquals("Test Route", root["name"]!!.jsonPrimitive.content)
        assertEquals("42", root["id"]!!.jsonPrimitive.content)
        assertEquals("A nice route", root["routeDescription"]!!.jsonPrimitive.content)

        val waypoints = root["waypoints"]!!.jsonArray
        assertEquals(2, waypoints.size)

        // First waypoint corresponds to the first marker, in list order.
        val waypoint0 = waypoints[0].jsonObject
        assertEquals(0, waypoint0["index"]!!.jsonPrimitive.int)
        assertEquals("1", waypoint0["markerId"]!!.jsonPrimitive.content)
        val marker0 = waypoint0["marker"]!!.jsonObject
        assertEquals("Start", marker0["nickname"]!!.jsonPrimitive.content)
        assertEquals("1", marker0["id"]!!.jsonPrimitive.content)
        assertEquals("123 Main St", marker0["estimatedAddress"]!!.jsonPrimitive.content)
        val location0 = marker0["location"]!!.jsonObject
        assertEquals("Start", location0["name"]!!.jsonPrimitive.content)
        val coordinate0 = location0["coordinate"]!!.jsonObject
        assertEquals(55.86, coordinate0["latitude"]!!.jsonPrimitive.double)
        assertEquals(-4.25, coordinate0["longitude"]!!.jsonPrimitive.double)

        // Second waypoint corresponds to the second marker.
        val waypoint1 = waypoints[1].jsonObject
        assertEquals(1, waypoint1["index"]!!.jsonPrimitive.int)
        assertEquals("2", waypoint1["markerId"]!!.jsonPrimitive.content)
        val marker1 = waypoint1["marker"]!!.jsonObject
        assertEquals("End", marker1["nickname"]!!.jsonPrimitive.content)
        assertEquals("2", marker1["id"]!!.jsonPrimitive.content)
        assertEquals("456 Oak Ave", marker1["estimatedAddress"]!!.jsonPrimitive.content)
        val location1 = marker1["location"]!!.jsonObject
        assertEquals("End", location1["name"]!!.jsonPrimitive.content)
        val coordinate1 = location1["coordinate"]!!.jsonObject
        assertEquals(55.9, coordinate1["latitude"]!!.jsonPrimitive.double)
        assertEquals(-4.3, coordinate1["longitude"]!!.jsonPrimitive.double)
    }

    // ----- zero markers -----

    @Test
    fun routeToShareJson_withZeroMarkers_producesEmptyWaypointsArray() {
        val route = RouteWithMarkers(
            route = RouteEntity(routeId = 7, name = "Empty Route", description = "No stops yet"),
            markers = emptyList(),
        )

        val json = routeToShareJson(route)
        val root = Json.parseToJsonElement(json).jsonObject

        assertEquals("Empty Route", root["name"]!!.jsonPrimitive.content)
        assertEquals("7", root["id"]!!.jsonPrimitive.content)
        assertTrue(root["waypoints"]!!.jsonArray.isEmpty())
    }

    // ----- characters that used to break naive string interpolation -----
    //
    // routeToShareJson now builds JSON via kotlinx.serialization's JSON DSL,
    // which escapes free-text fields (route/marker name, description,
    // address) automatically. These tests pin that a `"` or `\` in
    // user-entered text round-trips correctly instead of corrupting the
    // emitted JSON.

    @Test
    fun routeToShareJson_withDoubleQuoteInRouteName_producesValidJsonWithContentPreserved() {
        val route = RouteWithMarkers(
            route = RouteEntity(
                routeId = 1,
                name = "Alice's \"Cool\" Route",
                description = "fine",
            ),
            markers = emptyList(),
        )

        val json = routeToShareJson(route)
        val root = Json.parseToJsonElement(json).jsonObject

        assertEquals("Alice's \"Cool\" Route", root["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun routeToShareJson_withBackslashInDescription_producesValidJsonWithContentPreserved() {
        val route = RouteWithMarkers(
            route = RouteEntity(
                routeId = 1,
                name = "fine",
                description = "C:\\Users\\test",
            ),
            markers = emptyList(),
        )

        val json = routeToShareJson(route)
        val root = Json.parseToJsonElement(json).jsonObject

        assertEquals("C:\\Users\\test", root["routeDescription"]!!.jsonPrimitive.content)
    }

    // ----- a saved journey's path -----

    private val path = listOf(
        RouteWayEntity(
            routeId = 1, wayOrder = 0, osmId = 12_982_698_702L, wayClass = "footway", wayName = null,
            geometry = encodeRouteWayGeometry(listOf(LngLatAlt(-4.3144, 55.9403), LngLatAlt(-4.3146, 55.9402))),
        ),
        RouteWayEntity(
            routeId = 1, wayOrder = 1, osmId = 18_132L, wayClass = "secondary", wayName = "Woodburn Way",
            geometry = encodeRouteWayGeometry(listOf(LngLatAlt(-4.3146, 55.9402), LngLatAlt(-4.3150, 55.9400))),
            uncertain = true,
        ),
    )

    @Test
    fun aSharedJourneyKeepsItsPathAndWhetherItWasChecked() {
        val route = RouteWithMarkers(
            RouteEntity(routeId = 1, name = "Journey to Tesco", description = "", checked = true),
            listOf(marker(5, "Start", -4.3144, 55.9403), marker(6, "End", -4.3150, 55.9400)),
        )
        val imported = IntentParser.parseRouteJson(routeToShareJson(route, path))!!
        assertTrue(imported.route.route.checked)
        assertEquals(listOf(12_982_698_702L, 18_132L), imported.path.map { it.osmId })
        assertEquals(listOf(false, true), imported.path.map { it.uncertain })
        assertEquals(listOf(null, "Woodburn Way"), imported.path.map { it.wayName })
        assertEquals(path.map { it.geometry }, imported.path.map { it.geometry })
    }

    @Test
    fun aRouteSharedWithoutAPathIsntChecked() {
        // As from iOS Soundscape, or an older version of this app: nothing to have checked
        val route = RouteWithMarkers(
            RouteEntity(routeId = 1, name = "To the park", description = "", checked = true),
            listOf(marker(5, "Home", -4.3, 55.9), marker(6, "Park", -4.31, 55.91)),
        )
        val imported = IntentParser.parseRouteJson(routeToShareJson(route))!!
        assertTrue(imported.path.isEmpty())
        assertEquals(false, imported.route.route.checked)
    }
}
