package org.scottishtecharmy.soundscape.geoengine.utils

import org.scottishtecharmy.soundscape.database.local.model.RouteWayEntity
import org.scottishtecharmy.soundscape.database.local.model.encodeRouteWayGeometry
import org.scottishtecharmy.soundscape.geoengine.GridState
import org.scottishtecharmy.soundscape.geoengine.TreeId
import org.scottishtecharmy.soundscape.geoengine.UserGeometry
import org.scottishtecharmy.soundscape.geoengine.callouts.FollowedRouteTracker
import org.scottishtecharmy.soundscape.geoengine.journey.HindsightMatcher
import org.scottishtecharmy.soundscape.geoengine.journey.JourneyEvent
import org.scottishtecharmy.soundscape.geoengine.journey.asWayWalked
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.FollowedRoute
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.Way
import org.scottishtecharmy.soundscape.geoengine.utils.rulers.CheapRuler
import org.scottishtecharmy.soundscape.geoengine.utils.rulers.Ruler
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LineString
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt

/**
 * The furthest a walk can go off a saved path and still be taken, on coming back to it, as having
 * walked round a stretch the map no longer has. Beyond this it was going somewhere else.
 */
const val PERSONAL_ROUTE_REPAIR_MAX_METRES = 300.0

/** A saved journey's path, to be replaced with [ways] - see [PersonalRouteRepair]. */
data class RouteWaysRepair(val routeId: Long, val ways: List<RouteWayEntity>)

/**
 * Heals a saved journey's path where the map has changed underneath it.
 *
 * When OSM realigns or deletes a path, the stretch of a saved journey that was on it stops matching
 * any Way (see PersonalRouteIndex), and someone following the journey hears that they've left it
 * and then that they're back on it, across what is really the same walk. If, while following a saved
 * journey, the user leaves it and comes back to it within [PERSONAL_ROUTE_REPAIR_MAX_METRES], and
 * every saved stretch between where they left and where they came back matches nothing in the map
 * now, the Ways they walked in between take the place of those stretches. A detour they chose
 * changes nothing, because the stretches it went round are still there.
 *
 * Which Ways they walked in between is worked out with hindsight, from the track points the journey
 * recorder holds, as saving a journey does (see [detourWays]) - not taken from the live map match,
 * which is exactly what goes wrong where a footway runs beside a road, and would write the road
 * into the saved path.
 *
 * Runs on the tree context with every location update, as JourneyRecorder does. It only works out
 * the repair; writing it to the database is the caller's.
 */
class PersonalRouteRepair {
    private val tracker = FollowedRouteTracker()
    private var routeKey: Long? = null

    // Where and when the user was last on the route, and the same for the moment they were found
    // to have left it
    private var lastOnRoute: Pair<Long, LngLatAlt>? = null
    private var leftFrom: Pair<Long, LngLatAlt>? = null
    private var offRouteMetres = 0.0
    private var lastLocation: LngLatAlt? = null

    /**
     * @param recorded what the journey recorder holds, asked for only when there is a repair to
     * make - see JourneyRecorder.snapshot
     */
    fun update(
        followed: FollowedRoute?,
        userGeometry: UserGeometry,
        gridState: GridState,
        recorded: () -> List<JourneyEvent>,
    ): RouteWaysRepair? {
        if (followed?.key != routeKey) {
            routeKey = followed?.key
            lastOnRoute = null
            leftFrom = null
            offRouteMetres = 0.0
        }
        val location = userGeometry.location
        val moved = lastLocation?.let { userGeometry.ruler.distance(it, location) } ?: 0.0
        lastLocation = location.clone()

        // Only a saved journey: an OSM relation is mended in OSM
        if (followed == null || followed.key >= 0) {
            tracker.update(followed, location, userGeometry.mapMatchedWay, userGeometry.ruler)
            return null
        }

        val way = userGeometry.mapMatchedWay
        val change = tracker.update(followed, location, way, userGeometry.ruler)
        val now = userGeometry.timestampMilliseconds
        val onRoute = way?.routes?.any { it.followKey == followed.key } == true

        if (leftFrom != null) offRouteMetres += moved
        when (change) {
            FollowedRouteTracker.Change.LEFT -> {
                leftFrom = lastOnRoute
                offRouteMetres = 0.0
            }

            FollowedRouteTracker.Change.BACK -> {
                val from = leftFrom
                leftFrom = null
                if (from != null && offRouteMetres <= PERSONAL_ROUTE_REPAIR_MAX_METRES) {
                    if (onRoute) lastOnRoute = now to location.clone()
                    val track = recorded()
                        .filterIsInstance<JourneyEvent.TrackPoint>()
                        .filter { !it.inVehicle && it.timestampMillis > from.first && it.timestampMillis <= now }
                        .map { it.location }
                    val ruler = gridState.ruler
                    val walked = detourWays(
                        listOf(from.second) + track + location,
                        gridState.getFeatureTree(TreeId.ROADS_AND_PATHS),
                        ruler,
                    ) ?: return null
                    val routeId = -followed.key
                    val ways = planPersonalRouteRepair(
                        segments = gridState.personalRoutes.segmentsOf(routeId),
                        from = from.second,
                        to = location,
                        isGone = { segment -> !isStillMapped(segment, gridState, ruler) },
                        walked = walked,
                        ruler = ruler,
                    )
                    return ways?.let { RouteWaysRepair(routeId, it) }
                }
            }

            null -> {}
        }
        if (onRoute) lastOnRoute = now to location.clone()
        return null
    }

    private fun isStillMapped(segment: PersonalRouteSegment, gridState: GridState, ruler: Ruler): Boolean {
        val coordinates = segment.line.coordinates
        val middle = coordinates[coordinates.size / 2]
        val reach = coordinates.maxOf { ruler.distance(middle, it) } + PERSONAL_ROUTE_ID_TOLERANCE_METRES
        val ways = gridState.getFeatureTree(TreeId.ROADS_AND_PATHS)
            .getNearbyCollection(middle, reach, ruler)
            .features.mapNotNull { it as? Way }
        return gridState.personalRoutes.isMatchedIn(segment, ways, ruler)
    }
}

/**
 * The Ways a walk along [points] went along, matched with hindsight against the Ways in [tree] (see
 * HindsightMatcher), or null when the match doesn't join up from end to end - in which case there's
 * no knowing what was walked, and nothing to repair with.
 */
fun detourWays(points: List<LngLatAlt>, tree: FeatureTree, ruler: CheapRuler): List<JourneyEvent.WayWalked>? {
    if (points.size < 2) return null
    val run = HindsightMatcher(tree, ruler).match(points).singleOrNull() ?: return null
    // Uncertain whatever the match made of it: it was a detour, and nobody has checked it
    return run.mapNotNull { it.way.asWayWalked(0L, uncertain = true) }.takeIf { it.isNotEmpty() }
}

/**
 * The path of a saved journey with the stretches between [from] and [to] replaced by [walked], or
 * null when there is nothing to repair: no saved stretch lies between them, one of those that do is
 * still on the map ([isGone] false - the user went round it by choice), or nothing was walked.
 *
 * [segments] are the journey's, in the order they were walked. The ones nearest [from] and [to] are
 * where the walk left and rejoined it, and are kept; it's the ones strictly between that go. The
 * walk may have rejoined it in the other direction, from a journey being walked back the other way.
 */
fun planPersonalRouteRepair(
    segments: List<PersonalRouteSegment>,
    from: LngLatAlt,
    to: LngLatAlt,
    isGone: (PersonalRouteSegment) -> Boolean,
    walked: List<JourneyEvent.WayWalked>,
    ruler: Ruler,
): List<RouteWayEntity>? {
    if (segments.isEmpty() || walked.isEmpty()) return null
    fun nearest(point: LngLatAlt) =
        segments.indices.minBy { ruler.distanceToLineString(point, segments[it].line).distance }
    val leftAt = nearest(from)
    val backAt = nearest(to)
    val first = minOf(leftAt, backAt)
    val last = maxOf(leftAt, backAt)
    if (last - first < 2) return null

    val gap = segments.subList(first + 1, last)
    if (!gap.all(isGone)) return null

    // The Ways walked include the saved stretches either side of the gap, left and rejoined along
    // the way - those are kept as they are
    val ends = listOf(segments[first], segments[last])
    val round = walked.filterNot { way ->
        val line = LineString(*way.coordinates.toTypedArray())
        ends.any { end ->
            val samples = (0..4).map { ruler.along(line, ruler.lineLength(line) * it / 4) }
            samples.count {
                ruler.distanceToLineString(it, end.line).distance <= PERSONAL_ROUTE_ID_TOLERANCE_METRES
            } >= samples.size * PERSONAL_ROUTE_ID_COVERAGE
        }
    }
    if (round.isEmpty()) return null

    // Walked the other way, the walk round the gap is in the opposite order to the path
    val walkedInOrder = if (leftAt <= backAt) round else round.reversed()
    val routeId = segments.first().routeId
    val kept = { segment: PersonalRouteSegment ->
        RouteWayEntity(
            routeId = routeId,
            wayOrder = 0,
            osmId = segment.osmId,
            wayClass = segment.wayClass,
            wayName = segment.wayName,
            geometry = encodeRouteWayGeometry(segment.line.coordinates),
            uncertain = segment.uncertain,
        )
    }
    val repaired = segments.subList(0, first + 1).map(kept) +
        walkedInOrder.map { way ->
            RouteWayEntity(
                routeId = routeId,
                wayOrder = 0,
                osmId = way.osmId,
                wayClass = way.wayClass,
                wayName = way.wayName,
                geometry = encodeRouteWayGeometry(way.coordinates),
                uncertain = way.uncertain,
            )
        } +
        segments.subList(last, segments.size).map(kept)
    return repaired.mapIndexed { index, way -> way.copy(wayOrder = index) }
}
