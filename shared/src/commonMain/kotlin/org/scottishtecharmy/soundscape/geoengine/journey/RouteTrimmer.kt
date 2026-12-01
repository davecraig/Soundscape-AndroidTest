package org.scottishtecharmy.soundscape.geoengine.journey

import kotlinx.coroutines.flow.first
import org.scottishtecharmy.soundscape.database.local.dao.RouteDao
import org.scottishtecharmy.soundscape.database.local.model.MARKER_SOURCE_JOURNEY
import org.scottishtecharmy.soundscape.database.local.model.MarkerEntity
import org.scottishtecharmy.soundscape.database.local.model.decodeRouteWayGeometry
import org.scottishtecharmy.soundscape.geoengine.utils.distanceAlongLineString
import org.scottishtecharmy.soundscape.geoengine.utils.rulers.Ruler
import org.scottishtecharmy.soundscape.geoengine.utils.rulers.createCheapRuler
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LineString
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt

/** Which end of a route to move - see [trimRoute]. */
enum class RouteEnd {
    START, END;

    val opposite: RouteEnd
        get() = if (this == START) END else START
}

/** What came of [trimRoute]. */
sealed class RouteTrimResult {
    /** [routeName] now starts or ends where asked, and has [waypointCount] waypoints. */
    data class Trimmed(val routeName: String, val waypointCount: Int) : RouteTrimResult()

    /** The place is too far from the route to be a point on it. */
    data class NotOnRoute(val routeName: String) : RouteTrimResult()

    /** There would be nothing left of the route: the new end is at or before its start. */
    data class TooShort(val routeName: String) : RouteTrimResult()

    data object NoRoute : RouteTrimResult()
}

/** How far from the route a place can be and still be taken as a point on it. */
const val ROUTE_TRIM_MAX_OFF_ROUTE_METRES = 50.0

/**
 * A waypoint this close to the new end, on the side being kept, goes too: it would be arrived at in
 * the same few steps as the end itself - RoutePlayer moves on from a waypoint within 12m.
 */
const val ROUTE_TRIM_CLEARANCE_METRES = 12.0

/**
 * Moves the start or the end of a saved route to [at]: drops the waypoints beyond it, makes [at]
 * the new first or last waypoint, called [name], and cuts the saved path there to match - so that
 * the path a route can be followed along (see PersonalRouteIndex) never runs on past where its
 * waypoints end.
 *
 * "Beyond" is measured along the route, not as the crow flies: along its saved path where it has
 * one, which is what makes it right for a walk that comes back past where it started, and otherwise
 * along the straight lines between its waypoints. [at] has to be on the route, within
 * [ROUTE_TRIM_MAX_OFF_ROUTE_METRES] of it. The path is cut at the stretch [at] is on, which is kept
 * whole, as every stretch of a saved path is a whole Way.
 *
 * The new waypoint is route furniture, like those of a recorded journey, so it doesn't appear among
 * the user's markers. The waypoints dropped go if they were only there for the route; a marker of
 * the user's own stays a marker.
 */
suspend fun trimRoute(
    routeDao: RouteDao,
    routeId: Long,
    at: LngLatAlt,
    end: RouteEnd,
    name: String,
): RouteTrimResult {
    val route = routeDao.getRouteWithMarkers(routeId) ?: return RouteTrimResult.NoRoute
    val routeName = route.route.name
    val ways = routeDao.getAllRouteWaysFlow().first().filter { it.routeId == routeId }.sortedBy { it.wayOrder }
    val ruler = at.createCheapRuler()

    val stretches = ways.map { decodeRouteWayGeometry(it.geometry) }
    val path = orientedPath(stretches, ruler).takeIf { it.size >= 2 }
        ?: route.markers.map { it.getLngLatAlt() }
    if (path.size < 2) return RouteTrimResult.TooShort(routeName)
    val line = LineString(*path.toTypedArray())

    val here = ruler.distanceToLineString(at, line)
    if (here.distance > ROUTE_TRIM_MAX_OFF_ROUTE_METRES) return RouteTrimResult.NotOnRoute(routeName)
    val cut = distanceAlongLineString(line, here, ruler)
    fun along(point: LngLatAlt) = distanceAlongLineString(line, ruler.distanceToLineString(point, line), ruler)

    val kept = route.markers.filter { marker ->
        val position = along(marker.getLngLatAlt())
        if (end == RouteEnd.END) position < cut - ROUTE_TRIM_CLEARANCE_METRES
        else position > cut + ROUTE_TRIM_CLEARANCE_METRES
    }
    if (kept.isEmpty()) return RouteTrimResult.TooShort(routeName)

    val keptWays = ways.zip(stretches).filter { (_, coordinates) ->
        if (coordinates.isEmpty()) return@filter false
        val positions = coordinates.map { along(it) }
        if (end == RouteEnd.END) positions.min() < cut else positions.max() > cut
    }.mapIndexed { index, (way, _) -> way.copy(id = 0, wayOrder = index) }

    val newEnd = MarkerEntity(
        name = name,
        longitude = at.longitude,
        latitude = at.latitude,
        source = MARKER_SOURCE_JOURNEY,
    )
    val newEndId = routeDao.insertMarker(newEnd)
    val stored = MarkerEntity(
        markerId = newEndId, name = name, longitude = at.longitude, latitude = at.latitude,
        source = MARKER_SOURCE_JOURNEY,
    )
    val markers = if (end == RouteEnd.END) kept + stored else listOf(stored) + kept
    // Re-inserting the route replaces its waypoint list, and clears away recorded waypoints no
    // route uses any more - as editing a route does
    routeDao.insertRouteWithExistingMarkers(route.route, markers)
    if (ways.isNotEmpty()) routeDao.replaceRouteWays(routeId, keptWays)
    return RouteTrimResult.Trimmed(routeName, markers.size)
}

/**
 * The stretches of a saved path as one line, each turned the way it was walked. Stretches are
 * stored as the map has them, which is whichever way the Way happens to run, so each is turned to
 * carry on from the end of the one before - and the first to lead into the second.
 */
private fun orientedPath(stretches: List<List<LngLatAlt>>, ruler: Ruler): List<LngLatAlt> {
    val line = mutableListOf<LngLatAlt>()
    for ((index, stretch) in stretches.withIndex()) {
        if (stretch.size < 2) continue
        val oriented = if (line.isEmpty()) {
            val next = stretches.drop(index + 1).firstOrNull { it.size >= 2 }
            if (next == null) stretch
            else {
                // Whichever end of the first stretch is nearer the second is the end it leads out of
                val nearestToNext = { p: LngLatAlt -> minOf(ruler.distance(p, next.first()), ruler.distance(p, next.last())) }
                if (nearestToNext(stretch.first()) < nearestToNext(stretch.last())) stretch.reversed() else stretch
            }
        } else {
            val from = line.last()
            if (ruler.distance(from, stretch.last()) < ruler.distance(from, stretch.first())) stretch.reversed() else stretch
        }
        if (line.isNotEmpty() && ruler.distance(line.last(), oriented.first()) < 0.5) {
            line.addAll(oriented.drop(1))
        } else {
            line.addAll(oriented)
        }
    }
    return line
}
