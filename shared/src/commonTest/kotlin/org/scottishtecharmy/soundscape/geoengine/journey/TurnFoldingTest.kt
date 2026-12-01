package org.scottishtecharmy.soundscape.geoengine.journey

import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Which pairs of turns collapseIntoPreviousTurn folds away, where the roads are only known by the
 * name of the walking route they're on.
 */
class TurnFoldingTest {

    private val degreesPerMetre = 1.0 / 111_320.0

    private fun turn(
        north: Double,
        millis: Long,
        from: String,
        to: String,
        angle: Double,
        fromIsRoute: Boolean = false,
        toIsRoute: Boolean = false,
    ) = JourneyEvent.Turn(
        LngLatAlt(0.0, north * degreesPerMetre), millis, from, to, angle,
        fromRoadIsRoute = fromIsRoute, toRoadIsRoute = toIsRoute,
    )

    @Test
    fun aDogLegAcrossARoadBetweenTwoPathsOfARouteIsKept() {
        // Off the West Highland Way onto Broadmeadow Road, and 39m on off it onto the next path of
        // the West Highland Way: two turns, not a return to the path it left
        val events = mutableListOf<JourneyEvent>(
            turn(0.0, 0L, "West Highland Way", "Broadmeadow Road", -90.0, fromIsRoute = true)
        )
        val back = turn(39.0, 30_000L, "Broadmeadow Road", "West Highland Way", 90.0, toIsRoute = true)
        assertFalse(collapseIntoPreviousTurn(events, back))
        assertEquals(1, events.size)
    }

    @Test
    fun leavingARoadAndComingStraightBackToItIsStillFolded() {
        // The same shape with a road's own name is the matcher dipping onto a side lane and back
        val events = mutableListOf<JourneyEvent>(turn(0.0, 0L, "Hope Street", "Mitchell Lane", -90.0))
        val back = turn(39.0, 30_000L, "Mitchell Lane", "Hope Street", 90.0)
        assertTrue(collapseIntoPreviousTurn(events, back))
        assertTrue(events.isEmpty())
    }
}
