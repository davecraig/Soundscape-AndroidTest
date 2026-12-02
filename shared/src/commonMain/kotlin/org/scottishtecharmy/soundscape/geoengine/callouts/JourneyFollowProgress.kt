package org.scottishtecharmy.soundscape.geoengine.callouts

import kotlin.concurrent.Volatile
import org.scottishtecharmy.soundscape.geoengine.UserGeometry
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.FollowedRoute
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt

/**
 * How much of a saved journey has to have been walked along, without once leaving it, for following
 * it to count as having followed it all the way - see [JourneyFollowProgress]. Not all of it: the
 * ends of a journey are often a doorway or a car park, off the path.
 */
const val FOLLOWED_ALL_THE_WAY_FRACTION = 0.8

/**
 * How far a user following one of their saved journeys has walked along it, and whether they ever
 * left it - so that when they stop following it, they can be told that if it was right they can mark
 * it checked (see RouteEntity.checked). Never marks it checked itself: only the user knows whether
 * the path took them where they meant to go.
 *
 * Fed every location update on the tree context. Read from wherever following is stopped, hence the
 * volatile fields.
 */
class JourneyFollowProgress {
    private val tracker = FollowedRouteTracker()
    @Volatile private var routeKey: Long? = null
    @Volatile private var onRouteMetres = 0.0
    @Volatile private var left = false
    private var lastLocation: LngLatAlt? = null

    fun update(route: FollowedRoute?, userGeometry: UserGeometry) {
        if (route?.key != routeKey) {
            routeKey = route?.key
            onRouteMetres = 0.0
            left = false
            lastLocation = null
        }
        val location = userGeometry.location
        val moved = lastLocation?.let { userGeometry.ruler.distance(it, location) } ?: 0.0
        lastLocation = location.clone()
        if (route == null || route.key >= 0) {
            tracker.update(route, location, userGeometry.mapMatchedWay, userGeometry.ruler)
            return
        }
        val way = userGeometry.mapMatchedWay
        if (way?.routes?.any { it.followKey == route.key } == true) onRouteMetres += moved
        if (tracker.update(route, location, way, userGeometry.ruler) == FollowedRouteTracker.Change.LEFT) {
            left = true
        }
    }

    /**
     * Whether the journey with [routeKey] has been followed, since it was chosen, along at least
     * [FOLLOWED_ALL_THE_WAY_FRACTION] of its [pathMetres] without leaving it.
     */
    fun followedAllOf(routeKey: Long, pathMetres: Double): Boolean =
        routeKey == this.routeKey && !left && pathMetres > 0.0 &&
            onRouteMetres >= FOLLOWED_ALL_THE_WAY_FRACTION * pathMetres
}
