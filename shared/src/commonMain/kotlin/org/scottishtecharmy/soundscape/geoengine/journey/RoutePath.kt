package org.scottishtecharmy.soundscape.geoengine.journey

import kotlinx.coroutines.flow.first
import org.scottishtecharmy.soundscape.database.local.dao.RouteDao
import org.scottishtecharmy.soundscape.database.local.model.decodeRouteWayGeometry
import org.scottishtecharmy.soundscape.geoengine.utils.rulers.Ruler
import org.scottishtecharmy.soundscape.geoengine.utils.rulers.createCheapRuler
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LineString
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

/**
 * [routeId]'s saved path, or null for a route that hasn't one - a route made by hand. It's drawn
 * from the route's first waypoint to its last - see [clippedToEnds].
 */
suspend fun loadRoutePath(routeDao: RouteDao, routeId: Long): RoutePath? {
    val route = routeDao.getRouteWithMarkers(routeId) ?: return null
    val stretches = routeDao.getAllRouteWaysFlow().first()
        .filter { it.routeId == routeId }
        .sortedBy { it.wayOrder }
        .map { RoutePathStretch(decodeRouteWayGeometry(it.geometry), it.uncertain) }
        .filter { it.coordinates.size >= 2 }
    if (stretches.isEmpty()) return null
    val start = route.markers.firstOrNull()?.getLngLatAlt()
    val end = route.markers.lastOrNull()?.getLngLatAlt()
    val drawn = if (start != null && end != null) clippedToEnds(stretches, start, end, start.createCheapRuler()) else stretches
    return RoutePath(route.route.checked, drawn)
}

/** How far from its end stretch a route's first or last waypoint can be and still cut it. */
const val ROUTE_PATH_CLIP_MAX_METRES = 50.0

/**
 * [stretches] with the first cut back to where [start] is along it, and the last to where [end]
 * is. A saved path is made of whole Ways (see asWayWalked), so a walk that set off from halfway
 * along a street would otherwise be drawn from the street's far end. Only for drawing: following a
 * journey matches its stretches to the map's Ways, which needs them whole.
 */
fun clippedToEnds(
    stretches: List<RoutePathStretch>,
    start: LngLatAlt,
    end: LngLatAlt,
    ruler: Ruler,
): List<RoutePathStretch> {
    if (stretches.isEmpty()) return stretches
    val result = stretches.toMutableList()
    if (result.size == 1) {
        val only = result[0].coordinates
        // From wherever start is to wherever end is, which ever way the Way runs
        val from = cutAt(only, start, ruler) ?: return result
        val to = cutAt(only, end, ruler) ?: return result
        val forwards = (from.first < to.first) || (from.first == to.first && from.second <= to.second)
        val (a, b) = if (forwards) from to to else to to from
        val sliced = listOf(a.third) + only.subList(a.first + 1, b.first + 1) + listOf(b.third)
        if (sliced.size >= 2) result[0] = result[0].copy(coordinates = sliced)
        return result
    }
    // The first stretch is left at the end nearer the second, the last entered at the end nearer
    // the one before
    val first = result.first().coordinates
    val second = result[1].coordinates
    val firstExitsAtEnd = nearer(first.last(), first.first(), second, ruler)
    cutAt(first, start, ruler)?.let { (index, _, point) ->
        val kept = if (firstExitsAtEnd) listOf(point) + first.subList(index + 1, first.size)
        else first.subList(0, index + 1) + listOf(point)
        if (kept.size >= 2) result[0] = result.first().copy(coordinates = kept)
    }
    val last = result.last().coordinates
    val beforeLast = result[result.size - 2].coordinates
    val lastEntersAtStart = nearer(last.first(), last.last(), beforeLast, ruler)
    cutAt(last, end, ruler)?.let { (index, _, point) ->
        val kept = if (lastEntersAtStart) last.subList(0, index + 1) + listOf(point)
        else listOf(point) + last.subList(index + 1, last.size)
        if (kept.size >= 2) result[result.lastIndex] = result.last().copy(coordinates = kept)
    }
    return result
}

/** Whether [a] is nearer than [b] to either end of [other]. */
private fun nearer(a: LngLatAlt, b: LngLatAlt, other: List<LngLatAlt>, ruler: Ruler): Boolean {
    fun gap(p: LngLatAlt) = minOf(ruler.distance(p, other.first()), ruler.distance(p, other.last()))
    return gap(a) <= gap(b)
}

/**
 * Where [point] is along [line]: the index of the segment it's on, how far along that segment, and
 * the point itself on the line - or null if it's too far from the line to cut it.
 */
private fun cutAt(line: List<LngLatAlt>, point: LngLatAlt, ruler: Ruler): Triple<Int, Double, LngLatAlt>? {
    val nearest = ruler.distanceToLineString(point, LineString(*line.toTypedArray()))
    if (nearest.index < 0 || nearest.distance > ROUTE_PATH_CLIP_MAX_METRES) return null
    val fraction = if (nearest.positionAlongLine.isNaN()) 0.0 else nearest.positionAlongLine - nearest.index
    return Triple(nearest.index.coerceIn(0, line.size - 2), fraction, nearest.point)
}
