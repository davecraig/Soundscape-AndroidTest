package org.scottishtecharmy.soundscape.geoengine.callouts

import org.scottishtecharmy.soundscape.geoengine.UserGeometry
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.FollowedRoute
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.Way
import org.scottishtecharmy.soundscape.geoengine.utils.getDestinationCoordinate
import org.scottishtecharmy.soundscape.geoengine.utils.personalRoute
import org.scottishtecharmy.soundscape.geoengine.utils.rulers.CheapRuler
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Following one of the user's saved journeys: the warnings on reaching and leaving a stretch that
 * isn't certain (UncertainStretchTracker), and whether it was followed all the way
 * (JourneyFollowProgress).
 */
class JourneyCertaintyTest {
    private val journey = FollowedRoute(-7, "Journey to Tesco")
    private val origin = LngLatAlt(-4.31, 55.94)
    private val ruler = CheapRuler(origin.latitude)

    private val certain = Way().apply { routes = listOf(personalRoute(7, "Journey to Tesco")) }
    private val uncertain = Way().apply { routes = listOf(personalRoute(7, "Journey to Tesco", uncertain = true)) }
    private val offRoute = Way()

    /** Walks north in 5m steps on [ways] in turn, returning what changed at each step. */
    private fun walk(tracker: UncertainStretchTracker, vararg ways: Way?, route: FollowedRoute? = journey) =
        ways.mapIndexed { step, way ->
            tracker.update(route, getDestinationCoordinate(origin, 0.0, step * 5.0), way, ruler)
        }

    @Test
    fun reachingAnUncertainStretchAndLeavingItAreEachSaidOnce() {
        val changes = walk(
            UncertainStretchTracker(),
            certain, certain, uncertain, uncertain, uncertain, uncertain, certain, certain, certain, certain,
        ).filterNotNull()
        assertEquals(listOf(UncertainStretchTracker.Change.ENTERED, UncertainStretchTracker.Change.CLEARED), changes)
    }

    @Test
    fun aWobbleOntoAnUncertainWayForAFewMetresSaysNothing() {
        val changes = walk(UncertainStretchTracker(), certain, certain, uncertain, certain, certain, certain)
        assertTrue(changes.all { it == null }, changes.toString())
    }

    @Test
    fun walkingOffTheRouteSaysNothingHere() {
        // That's "Leaving Journey to Tesco", from FollowedRouteTracker
        val changes = walk(UncertainStretchTracker(), certain, offRoute, offRoute, offRoute, offRoute)
        assertTrue(changes.all { it == null })
    }

    @Test
    fun anOsmRouteIsNeverUncertain() {
        val whw = FollowedRoute(16287, "West Highland Way")
        val changes = walk(UncertainStretchTracker(), uncertain, uncertain, uncertain, uncertain, route = whw)
        assertTrue(changes.all { it == null })
    }

    // --- Followed all the way --------------------------------------------------------------

    private fun JourneyFollowProgress.walk(vararg ways: Way?) {
        for ((step, way) in ways.withIndex()) {
            update(
                journey,
                UserGeometry(
                    location = getDestinationCoordinate(origin, 0.0, step * 10.0),
                    mapMatchedWay = way,
                    ruler = ruler,
                ),
            )
        }
    }

    @Test
    fun followingNearlyAllOfAJourneyWithoutLeavingItIsFollowingItAllTheWay() {
        val progress = JourneyFollowProgress()
        progress.walk(*Array(11) { certain })
        // 100m walked along a 110m path
        assertTrue(progress.followedAllOf(journey.key, 110.0))
        assertFalse(progress.followedAllOf(journey.key, 200.0))
    }

    @Test
    fun leavingAJourneyEvenOnceIsNotFollowingItAllTheWay() {
        val progress = JourneyFollowProgress()
        progress.walk(certain, certain, certain, offRoute, offRoute, offRoute, offRoute, offRoute, certain, certain, certain)
        assertFalse(progress.followedAllOf(journey.key, 60.0))
    }
}
