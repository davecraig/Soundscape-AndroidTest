package org.scottishtecharmy.soundscape.geoengine.journey

import kotlinx.coroutines.flow.first
import org.scottishtecharmy.soundscape.database.local.dao.RouteDao
import org.scottishtecharmy.soundscape.database.local.model.decodeRouteWayGeometry
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt

/** One stretch of a route's saved path, for drawing it - see RouteWayEntity. */
data class RoutePathStretch(val coordinates: List<LngLatAlt>, val uncertain: Boolean)

/**
 * The path a route was saved with, and whether someone has checked it - what the route screen
 * shows, so that the user, or someone sighted helping them, can check it against the map: see
 * RouteEntity.checked. [uncertainStretches] are drawn apart from the rest.
 */
data class RoutePath(val checked: Boolean, val stretches: List<RoutePathStretch>) {
    val uncertainStretches: Int
        get() = stretches.count { it.uncertain }
}

/** [routeId]'s saved path, or null for a route that hasn't one - a route made by hand. */
suspend fun loadRoutePath(routeDao: RouteDao, routeId: Long): RoutePath? {
    val route = routeDao.getRouteById(routeId) ?: return null
    val stretches = routeDao.getAllRouteWaysFlow().first()
        .filter { it.routeId == routeId }
        .sortedBy { it.wayOrder }
        .map { RoutePathStretch(decodeRouteWayGeometry(it.geometry), it.uncertain) }
        .filter { it.coordinates.size >= 2 }
    if (stretches.isEmpty()) return null
    return RoutePath(route.checked, stretches)
}
