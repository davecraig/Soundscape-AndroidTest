package org.scottishtecharmy.soundscape.geoengine.journey

import org.scottishtecharmy.soundscape.geoengine.utils.rulers.CheapRuler
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A saved path is drawn from the route's first waypoint to its last, not from the far ends of the
 * whole Ways it's made of.
 */
class RoutePathTest {

    private val origin = LngLatAlt(-4.3059, 55.9474)
    private val ruler = CheapRuler(origin.latitude)

    private fun at(east: Double, north: Double): LngLatAlt =
        ruler.destination(ruler.destination(origin, north, 0.0), east, 90.0)

    private fun stretch(vararg points: LngLatAlt) = RoutePathStretch(points.toList(), uncertain = false)

    private fun assertNear(expected: LngLatAlt, actual: LngLatAlt) =
        assertTrue(ruler.distance(expected, actual) < 0.5, "$actual is not at $expected")

    @Test
    fun theFirstAndLastStretchesAreCutAtTheEnds() {
        // West along a street from halfway along it, then south down another to halfway along that.
        // The first is stored running east to west, the last north to south - as the map has them
        val path = listOf(
            stretch(at(100.0, 0.0), at(0.0, 0.0)),
            stretch(at(0.0, 0.0), at(0.0, -100.0)),
        )
        val drawn = clippedToEnds(path, at(60.0, 3.0), at(-2.0, -40.0), ruler)
        assertNear(at(60.0, 0.0), drawn[0].coordinates.first())
        assertNear(at(0.0, 0.0), drawn[0].coordinates.last())
        assertNear(at(0.0, 0.0), drawn[1].coordinates.first())
        assertNear(at(0.0, -40.0), drawn[1].coordinates.last())
    }

    @Test
    fun stretchesStoredTheOtherWayRoundAreCutAtTheRightEnd() {
        val path = listOf(
            stretch(at(0.0, 0.0), at(100.0, 0.0)),
            stretch(at(0.0, 0.0), at(-50.0, 0.0)),
            stretch(at(-150.0, 0.0), at(-50.0, 0.0)),
        )
        val drawn = clippedToEnds(path, at(30.0, 0.0), at(-80.0, 0.0), ruler)
        assertNear(at(0.0, 0.0), drawn[0].coordinates.first())
        assertNear(at(30.0, 0.0), drawn[0].coordinates.last())
        assertEquals(path[1], drawn[1])
        assertNear(at(-80.0, 0.0), drawn[2].coordinates.first())
        assertNear(at(-50.0, 0.0), drawn[2].coordinates.last())
    }

    @Test
    fun aWalkAlongOneStretchIsCutAtBothEnds() {
        val path = listOf(stretch(at(0.0, 0.0), at(50.0, 0.0), at(100.0, 0.0)))
        val drawn = clippedToEnds(path, at(80.0, 1.0), at(20.0, -1.0), ruler)
        assertEquals(1, drawn.size)
        val ends = listOf(drawn[0].coordinates.first(), drawn[0].coordinates.last())
            .sortedBy { it.longitude }
        assertNear(at(20.0, 0.0), ends[0])
        assertNear(at(80.0, 0.0), ends[1])
        assertEquals(3, drawn[0].coordinates.size)
    }

    @Test
    fun anEndFarFromThePathLeavesItWhole() {
        val path = listOf(stretch(at(0.0, 0.0), at(100.0, 0.0)), stretch(at(100.0, 0.0), at(200.0, 0.0)))
        assertEquals(path, clippedToEnds(path, at(50.0, 80.0), at(150.0, -80.0), ruler))
    }
}
