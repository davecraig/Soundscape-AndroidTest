package org.scottishtecharmy.soundscape.geoengine.utils

import org.scottishtecharmy.soundscape.database.local.model.RouteEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteWayEntity
import org.scottishtecharmy.soundscape.database.local.model.decodeRouteWayGeometry
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.NAME_FROM_ROUTE
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.OsmRoute
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.Way
import org.scottishtecharmy.soundscape.geoengine.utils.rulers.Ruler
import org.scottishtecharmy.soundscape.geojsonparser.geojson.FeatureCollection
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LineString
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import org.scottishtecharmy.soundscape.logging.AppLog
import kotlin.math.floor

private val logger = AppLog.tag("PersonalRoutes")

/** How often along a Way it's checked against a saved path. */
const val PERSONAL_ROUTE_SAMPLE_METRES = 5.0

/**
 * A Way with the OSM id of a stretch of a saved path is on the path when this much of it lies within
 * [PERSONAL_ROUTE_ID_TOLERANCE_METRES] of that stretch. Loose, because the id already says it's the
 * same path: this only has to tell the stretch that was walked from the rest of a long OSM way, the
 * continuation past a junction the walk turned off at, which lies nowhere near it.
 */
const val PERSONAL_ROUTE_ID_TOLERANCE_METRES = 15.0
const val PERSONAL_ROUTE_ID_COVERAGE = 0.6

/**
 * A Way with none of the path's OSM ids is on it only when this much of it lies within
 * [PERSONAL_ROUTE_GEOMETRY_TOLERANCE_METRES], and it is the same class of way with the same name.
 * Tight, because without the id a pavement beside the road, or a path along the far side of a
 * hedge, could otherwise pass for it. This is what keeps a saved path when an OSM edit splits or
 * merges the way it was on and gives part of it a new id.
 */
const val PERSONAL_ROUTE_GEOMETRY_TOLERANCE_METRES = 8.0
const val PERSONAL_ROUTE_GEOMETRY_COVERAGE = 0.8

/** The grid cells segments are filed under for the geometry match, about 100m on a side. */
private const val CELL_DEGREES = 0.001

/** How a Way was found to be on a saved path - see [PersonalRouteIndex.matches]. */
enum class PersonalRouteMatch { BY_ID, BY_GEOMETRY }

/**
 * One stretch of a saved path: a Way as the tiles had it when the journey was walked. See
 * RouteWayEntity.
 */
class PersonalRouteSegment(
    val routeId: Long,
    val routeName: String,
    val order: Int,
    val osmId: Long,
    val wayClass: String?,
    val wayName: String?,
    val line: LineString,
    /** As saved - see RouteWayEntity.uncertain. Whether it still counts depends on the route being checked. */
    val uncertain: Boolean = false,
) {
    /** The route as a Way carries it, alongside the OSM relations it's on. */
    val route = personalRoute(routeId, routeName)
}

/** A saved journey as an [OsmRoute] - see [OsmRoute.personal]. */
fun personalRoute(routeId: Long, name: String, uncertain: Boolean = false) =
    OsmRoute(id = -routeId, type = "foot", name = name, personal = true, uncertain = uncertain)

/**
 * The paths of the user's saved journeys, for attaching them to the Ways they were walked along as
 * the tiles are read - which is what lets a saved journey be offered and followed afterwards like a
 * walking route relation. See [attach].
 *
 * A relation lists whole OSM ways, but a Way is only the stretch of one between two junctions, and
 * the tiles may split the same path differently next time - a new junction, a different tile edge.
 * So which Ways are on the path is decided by geometry: the OSM id only finds candidates quickly,
 * and when an OSM edit has changed the id, [PersonalRouteSegment.wayClass] and
 * [PersonalRouteSegment.wayName] stand in for it. A stretch the map no longer has at all simply
 * doesn't match, leaving a gap the user walks across as they would a gap in a relation; see
 * PersonalRouteRepair for how that heals.
 *
 * Immutable: a change to the saved routes makes a new index, which GridState takes as a reason to
 * rebuild the grid.
 */
class PersonalRouteIndex(
    val segments: List<PersonalRouteSegment>,
    /** The routes someone has checked - see RouteEntity.checked. */
    private val checkedRoutes: Set<Long> = emptySet(),
) {

    private val byOsmId = segments.groupBy { it.osmId }
    private val byCell = HashMap<Long, MutableList<PersonalRouteSegment>>()

    init {
        for (segment in segments) {
            for (cell in cellsCovering(segment.line.coordinates)) {
                byCell.getOrPut(cell) { mutableListOf() }.add(segment)
            }
        }
    }

    val isEmpty: Boolean
        get() = segments.isEmpty()

    /** Whether someone has checked [routeId]'s path - see RouteEntity.checked. */
    fun isChecked(routeId: Long): Boolean = routeId in checkedRoutes

    /** How long [routeId]'s saved path is, in metres. */
    fun pathMetres(routeId: Long, ruler: Ruler): Double =
        segments.filter { it.routeId == routeId }.sumOf { ruler.lineLength(it.line) }

    /** Whether [segment] still counts as uncertain: it was saved so, and its route isn't checked. */
    fun isUncertain(segment: PersonalRouteSegment): Boolean =
        segment.uncertain && segment.routeId !in checkedRoutes

    /** The segments of one route, in the order they were walked. */
    fun segmentsOf(routeId: Long): List<PersonalRouteSegment> =
        segments.filter { it.routeId == routeId }.sortedBy { it.order }

    /**
     * The saved stretches [way] lies along, and how each was recognised.
     *
     * Coverage is measured against all of one route's candidate stretches together, not each on its
     * own: when the tiles join two saved stretches into one Way, neither covers much of it alone. A
     * stretch counts as matched when the Way passes along it at all.
     */
    fun matches(way: Way, ruler: Ruler): List<Pair<PersonalRouteSegment, PersonalRouteMatch>> {
        val line = way.geometry as? LineString ?: return emptyList()
        if (line.coordinates.size < 2) return emptyList()

        // Which saved stretches could possibly be on this Way, before measuring anything: this runs
        // on every Way of every tile once any journey has been saved, and almost none are near one
        val byId = if (way.osmId != 0L) byOsmId[way.osmId].orEmpty() else emptyList()
        val name = way.name
        val nearby = cellsCovering(line.coordinates)
            .flatMap { byCell[it].orEmpty() }
            .distinct()
            .filter { segment ->
                (segment.osmId != way.osmId) &&
                    (segment.wayClass == way.featureValue) &&
                    (segment.wayName == null || name == null || segment.wayName == name)
            }
        if (byId.isEmpty() && nearby.isEmpty()) return emptyList()

        val samples = samplesAlong(line, ruler)
        val result = mutableListOf<Pair<PersonalRouteSegment, PersonalRouteMatch>>()
        for ((_, group) in byId.groupBy { it.routeId }) {
            val touched = covered(group, samples, PERSONAL_ROUTE_ID_TOLERANCE_METRES, PERSONAL_ROUTE_ID_COVERAGE, ruler)
            touched.forEach { result.add(it to PersonalRouteMatch.BY_ID) }
        }
        // By geometry only for a route the id didn't already find on this Way
        val byGeometry = nearby.filter { segment -> result.none { it.first.routeId == segment.routeId } }
        for ((_, group) in byGeometry.groupBy { it.routeId }) {
            val touched = covered(
                group, samples, PERSONAL_ROUTE_GEOMETRY_TOLERANCE_METRES, PERSONAL_ROUTE_GEOMETRY_COVERAGE, ruler
            )
            touched.forEach { result.add(it to PersonalRouteMatch.BY_GEOMETRY) }
        }
        return result
    }

    /**
     * Adds the saved journeys each Way in [ways] was walked along to its routes, and names it after
     * the one being followed ([followedRoute], an [OsmRoute.followKey]) - as nameFromRoutes does for
     * a relation, which can't be done as the tile is read because it's only now, with the tile split
     * into Ways, that it's known which stretches are on it. A name the Way only had from an OSM route
     * gives way to it too: the followed route is the one the user is keeping to. A pavement keeps the
     * name of the road it runs beside.
     */
    fun attach(
        ways: FeatureCollection,
        followedRoute: Long?,
        ruler: Ruler,
        // The tile's corners, north-west then south-east, for logging how much of each saved path
        // in it still matches the map
        tileBounds: Pair<LngLatAlt, LngLatAlt>? = null,
    ) {
        if (isEmpty) return
        val matchedBy = HashMap<PersonalRouteSegment, PersonalRouteMatch>()
        for (feature in ways.features) {
            val way = feature as? Way ?: continue
            val found = matches(way, ruler)
            for ((segment, how) in found) {
                if (matchedBy[segment] != PersonalRouteMatch.BY_ID) matchedBy[segment] = how
            }
            // Uncertain on this Way if any stretch of the route it lies along is
            val routes = found.groupBy { it.first.routeId }.map { (_, matches) ->
                val segment = matches.first().first
                personalRoute(segment.routeId, segment.routeName, matches.any { isUncertain(it.first) })
            }
            if (routes.isEmpty()) continue
            way.routes = way.routes + routes
            val followed = routes.firstOrNull { it.followKey == followedRoute } ?: continue
            if (way.isPavementOrCrossing()) continue
            val name = way.name
            val nameFromOsmRoute = way.routes.any { !it.personal && it.displayName == name }
            if (name == null || nameFromOsmRoute) {
                way.name = followed.displayName
                val properties = way.properties ?: HashMap<String, Any?>().also { way.properties = it }
                properties[NAME_FROM_ROUTE] = true
            }
        }
        if (tileBounds != null) logMatches(tileBounds, matchedBy)
    }

    /**
     * How the saved stretches in a tile matched: by id, by geometry after an OSM edit changed the
     * id, or not at all - the map no longer has them. This is the measure of how quickly saved
     * journeys go out of date.
     */
    private fun logMatches(
        tileBounds: Pair<LngLatAlt, LngLatAlt>,
        matchedBy: Map<PersonalRouteSegment, PersonalRouteMatch>,
    ) {
        val (northWest, southEast) = tileBounds
        val inTile = segments.filter { segment ->
            val middle = segment.line.coordinates[segment.line.coordinates.size / 2]
            middle.longitude in northWest.longitude..southEast.longitude &&
                middle.latitude in southEast.latitude..northWest.latitude
        }
        if (inTile.isEmpty()) return
        val byId = inTile.count { matchedBy[it] == PersonalRouteMatch.BY_ID }
        val byGeometry = inTile.count { matchedBy[it] == PersonalRouteMatch.BY_GEOMETRY }
        logger.d {
            "Saved journey stretches in tile: ${inTile.size}, $byId by id, $byGeometry by geometry, " +
                "${inTile.size - byId - byGeometry} unmatched"
        }
    }

    /**
     * Whether [segment] has any Way on it in [ways] - for telling a stretch the map no longer has
     * from one the user merely didn't walk this time.
     */
    fun isMatchedIn(segment: PersonalRouteSegment, ways: Iterable<Way>, ruler: Ruler): Boolean =
        ways.any { way -> matches(way, ruler).any { it.first === segment } }

    private fun samplesAlong(line: LineString, ruler: Ruler): List<LngLatAlt> {
        val length = ruler.lineLength(line)
        val samples = mutableListOf<LngLatAlt>()
        var distance = 0.0
        while (distance < length) {
            samples.add(ruler.along(line, distance))
            distance += PERSONAL_ROUTE_SAMPLE_METRES
        }
        samples.add(line.coordinates.last())
        return samples
    }

    /**
     * The stretches of [group] the samples lie along, if at least [coverage] of the samples are
     * within [tolerance] of one of them, otherwise none.
     */
    private fun covered(
        group: List<PersonalRouteSegment>,
        samples: List<LngLatAlt>,
        tolerance: Double,
        coverage: Double,
        ruler: Ruler,
    ): List<PersonalRouteSegment> {
        val touched = HashSet<PersonalRouteSegment>()
        var near = 0
        for (sample in samples) {
            val closest = group.filter { ruler.distanceToLineString(sample, it.line).distance <= tolerance }
            if (closest.isNotEmpty()) near++
            touched.addAll(closest)
        }
        if (near < coverage * samples.size) return emptyList()
        return group.filter { it in touched }
    }

    private fun cellsCovering(coordinates: List<LngLatAlt>): Set<Long> {
        if (coordinates.isEmpty()) return emptySet()
        // Widened by a cell either way, so a Way just across a cell edge from its segment is found
        val minX = cell(coordinates.minOf { it.longitude }) - 1
        val maxX = cell(coordinates.maxOf { it.longitude }) + 1
        val minY = cell(coordinates.minOf { it.latitude }) - 1
        val maxY = cell(coordinates.maxOf { it.latitude }) + 1
        val cells = HashSet<Long>()
        for (x in minX..maxX) for (y in minY..maxY) cells.add((x.toLong() shl 32) xor (y.toLong() and 0xffffffffL))
        return cells
    }

    private fun cell(degrees: Double): Int = floor(degrees / CELL_DEGREES).toInt()

    companion object {
        val EMPTY = PersonalRouteIndex(emptyList())

        /** From the database: the saved routes, for their names, and the paths they were walked along. */
        fun from(routes: List<RouteEntity>, ways: List<RouteWayEntity>): PersonalRouteIndex {
            val names = routes.associate { it.routeId to it.name }
            val checked = routes.filter { it.checked }.map { it.routeId }.toSet()
            return PersonalRouteIndex(
                segments = ways.mapNotNull { way ->
                    val name = names[way.routeId] ?: return@mapNotNull null
                    val coordinates = decodeRouteWayGeometry(way.geometry)
                    if (coordinates.size < 2) return@mapNotNull null
                    PersonalRouteSegment(
                        routeId = way.routeId,
                        routeName = name,
                        order = way.wayOrder,
                        osmId = way.osmId,
                        wayClass = way.wayClass,
                        wayName = way.wayName,
                        line = LineString(*coordinates.toTypedArray()),
                        uncertain = way.uncertain,
                    )
                },
                checkedRoutes = checked,
            )
        }
    }
}

private fun Way.isPavementOrCrossing(): Boolean =
    properties?.get("footway")?.toString().let { (it == "sidewalk") || (it == "crossing") }
