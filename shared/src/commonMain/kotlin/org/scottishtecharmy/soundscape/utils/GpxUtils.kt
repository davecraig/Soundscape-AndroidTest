package org.scottishtecharmy.soundscape.utils

import org.scottishtecharmy.soundscape.database.local.model.MARKER_SOURCE_JOURNEY
import org.scottishtecharmy.soundscape.database.local.model.MarkerEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteWayEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteWithMarkers
import org.scottishtecharmy.soundscape.database.local.model.encodeRouteWayGeometry
import org.scottishtecharmy.soundscape.geoengine.utils.gpx.GpxWaypoint
import org.scottishtecharmy.soundscape.geoengine.utils.gpx.parseGpx
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import org.scottishtecharmy.soundscape.logging.AppLog

private val logger = AppLog.tag("gpx")

fun parseGpxFile(input: String): RouteWithMarkers? {
    logger.d { "Parsing GPX file" }
    try {
        val parsedGpx = parseGpx(input)
        val waypoints = mutableListOf<MarkerEntity>()

        // We're parsing WayPoints and RoutePoints here. RoutePoints is the way that iOS
        // Soundscape GPX are written and is intended use. However apps like RideWithGps
        // generate WayPoints when exporting GPX and it's useful to support those if no
        // RoutePoints are found.

        parsedGpx.routes.forEach { route ->
            logger.d { "RoutePoint " + route.routeName }
            route.routePoints.forEach { waypoint ->
                waypoints.add(
                    MarkerEntity(
                        name = waypoint.name,
                        fullAddress = waypoint.desc,
                        longitude = waypoint.longitude,
                        latitude = waypoint.latitude,
                        source = waypoint.journeySource(),
                        reverseDirection = waypoint.reverseDirection(),
                    )
                )
            }
        }
        if (waypoints.isEmpty()) {
            parsedGpx.waypoints.forEach { waypoint ->
                logger.d { "WayPoint " + waypoint.name }
                waypoints.add(
                    MarkerEntity(
                        name = waypoint.name,
                        fullAddress = waypoint.desc,
                        longitude = waypoint.longitude,
                        latitude = waypoint.latitude,
                        source = waypoint.journeySource(),
                        reverseDirection = waypoint.reverseDirection(),
                    )
                )
            }
        }
        return RouteWithMarkers(
            RouteEntity(
                name = parsedGpx.metadata.name,
                description = parsedGpx.metadata.desc,
                // Only with a path to have checked - see parseGpxPath
                checked = GPX_KEYWORD_CHECKED in parsedGpx.metadata.keywords.split(' ', ',') &&
                    parsedGpx.tracks.any { it.type?.startsWith(GPX_PATH_TYPE) == true },
            ),
            waypoints
        )
    } catch (e: Exception) {
        logger.e(e) { "Exception whilst parsing GPX file" }
        e.printStackTrace()
    }

    return null
}

/**
 * The Soundscape source in a GPX <type>, or null for a file from anywhere else.
 *
 * Only our own value counts. <type> is a standard element that other tools put their own things in
 * - Garmin, OsmAnd, geocaching.com's "Geocache|Traditional Cache" - and source is what decides
 * whether a marker is the user's at all. Anything else landing there would hide the imported marker
 * from the Markers screen, the beacon list and the callouts, with nothing to say why.
 */
private fun GpxWaypoint.journeySource(): String? =
    type?.substringBefore(GPX_TYPE_SEPARATOR)?.takeIf { it == MARKER_SOURCE_JOURNEY }

/** The instruction for walking the route backwards past this waypoint - see generateGpxString. */
private fun GpxWaypoint.reverseDirection(): String? {
    if (journeySource() == null) return null
    val separator = type?.indexOf(GPX_TYPE_SEPARATOR) ?: -1
    if (separator < 0) return null
    return type?.substring(separator + GPX_TYPE_SEPARATOR.length)?.takeIf { it.isNotBlank() }
}

/**
 * How Soundscape marks a saved journey's path in GPX - see generateGpxString. Each stretch is a
 * track whose <type> is [GPX_PATH_TYPE], then its OSM id, its class and whether it's uncertain,
 * separated by [GPX_TYPE_SEPARATOR]; its name, when it has one, is the track's. A route whose path
 * has been checked has [GPX_KEYWORD_CHECKED] among its metadata's keywords. Other tools ignore all of
 * this, and show the path as tracks.
 */
const val GPX_PATH_TYPE = "soundscape-path"
const val GPX_KEYWORD_CHECKED = "soundscape-checked"

/**
 * The path a saved journey was walked along, as [generateGpxString] writes it into a GPX, with no
 * route id yet; empty for a GPX that hasn't one.
 */
fun parseGpxPath(input: String): List<RouteWayEntity> = try {
    parseGpx(input).tracks
        .filter { it.type?.startsWith(GPX_PATH_TYPE) == true }
        .mapNotNull { track ->
            val coordinates = track.trackSegments.flatMap { it.trackPoints }
                .map { LngLatAlt(it.longitude, it.latitude) }
            if (coordinates.size < 2) return@mapNotNull null
            val fields = track.type!!.split(GPX_TYPE_SEPARATOR)
            RouteWayEntity(
                routeId = 0,
                wayOrder = 0,
                osmId = fields.getOrNull(1)?.toLongOrNull() ?: 0L,
                wayClass = fields.getOrNull(2)?.takeIf { it.isNotEmpty() },
                wayName = track.trackName.takeIf { it.isNotEmpty() },
                geometry = encodeRouteWayGeometry(coordinates),
                uncertain = fields.getOrNull(3) == "1",
            )
        }
        .mapIndexed { index, way -> way.copy(wayOrder = index) }
} catch (e: Exception) {
    logger.e(e) { "Exception whilst parsing the path in a GPX file" }
    emptyList()
}
