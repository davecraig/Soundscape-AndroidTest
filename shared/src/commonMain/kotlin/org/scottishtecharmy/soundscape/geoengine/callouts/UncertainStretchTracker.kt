package org.scottishtecharmy.soundscape.geoengine.callouts

import org.scottishtecharmy.soundscape.geoengine.mvttranslation.FollowedRoute
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.Way
import org.scottishtecharmy.soundscape.geoengine.utils.rulers.Ruler
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt

/**
 * How far along a stretch of a followed journey the user walks before being told it has become
 * uncertain, or certain again: enough that the map matcher wobbling across the join doesn't say so
 * twice.
 */
const val UNCERTAIN_STRETCH_METRES = 10.0

/**
 * When to tell a user following one of their saved journeys that the path it follows has become
 * uncertain - "Journey to Tesco isn't certain from here" - and when it is certain again.
 *
 * A saved journey's path was matched with hindsight from GPS that can be poor, and where another
 * path could nearly as well have been walked the stretch is saved as uncertain (see
 * HindsightMatcher.match). Until someone has checked the journey, the user hears about each such
 * stretch as they reach it, rather than being told which arm to take as though it were sure.
 * Uncertainty reaches the Ways as OsmRoute.uncertain, which PersonalRouteIndex.attach sets only on
 * routes nobody has checked - so a checked journey never says anything here.
 *
 * Only the Ways on the route count. Walking off it is FollowedRouteTracker's to say, and coming
 * back onto an uncertain stretch is said once the user has walked [UNCERTAIN_STRETCH_METRES] along
 * it. Choosing another route starts again.
 */
class UncertainStretchTracker {
    enum class Change { ENTERED, CLEARED }

    private var routeKey: Long? = null
    private var inUncertain = false
    private var towardsChange = 0.0
    private var lastLocation: LngLatAlt? = null

    fun update(route: FollowedRoute?, location: LngLatAlt, matchedWay: Way?, ruler: Ruler): Change? {
        if (route?.key != routeKey) {
            routeKey = route?.key
            inUncertain = false
            towardsChange = 0.0
            lastLocation = null
        }
        val moved = lastLocation?.let { ruler.distance(it, location) } ?: 0.0
        lastLocation = location
        // Only a saved journey has uncertain stretches: an OSM route is as mapped
        if (route == null || route.key >= 0) return null

        val onRoute = matchedWay?.routes?.firstOrNull { it.followKey == route.key }
        if (onRoute == null) {
            towardsChange = 0.0
            return null
        }
        if (onRoute.uncertain == inUncertain) {
            towardsChange = 0.0
            return null
        }
        towardsChange += moved
        if (towardsChange < UNCERTAIN_STRETCH_METRES) return null
        towardsChange = 0.0
        inUncertain = onRoute.uncertain
        return if (inUncertain) Change.ENTERED else Change.CLEARED
    }
}
