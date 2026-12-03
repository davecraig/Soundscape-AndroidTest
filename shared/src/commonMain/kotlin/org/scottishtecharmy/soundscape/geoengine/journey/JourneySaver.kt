package org.scottishtecharmy.soundscape.geoengine.journey

import org.scottishtecharmy.soundscape.database.local.dao.RouteDao
import org.scottishtecharmy.soundscape.database.local.model.RouteEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteWayEntity
import org.scottishtecharmy.soundscape.database.local.model.encodeRouteWayGeometry
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import org.scottishtecharmy.soundscape.i18n.LocalizedStrings
import org.scottishtecharmy.soundscape.i18n.PluralKey
import org.scottishtecharmy.soundscape.i18n.StringKey

/**
 * What came of asking to save the last journey, so the caller can say it out loud.
 *
 * There is no silent failure here: a blind user who has just got home and asked for this needs to
 * be told either what was saved or why nothing was.
 */
sealed class JourneySaveResult {
    data class Saved(
        val routeId: Long,
        val name: String,
        val waypointCount: Int,
        val distanceMetres: Double,
        /** The last waypoint's name, so the user can tell it caught the right journey. */
        val destination: String,
        /**
         * How many stretches of the path saved could have been mistaken - see
         * HindsightMatcher.match. The journey isn't checked yet in any case.
         */
        val uncertainStretches: Int = 0,
    ) : JourneySaveResult()

    /** Nothing has been travelled since the last long stop, or since the service started. */
    data object NoJourney : JourneySaveResult()
}

/**
 * What to tell the user came of it. Said by the drawer item, the audio menu and the assistant
 * alike, so it is worded once here rather than three times where they would drift apart.
 */
fun JourneySaveResult.spokenText(strings: LocalizedStrings): String = when (this) {
    is JourneySaveResult.Saved -> strings.getPlural(
        PluralKey.JourneySaved,
        waypointCount,
        name,
        waypointCount.toString(),
    ) + " " + if (uncertainStretches > 0) {
        strings.getPlural(PluralKey.JourneySavedUncertain, uncertainStretches, uncertainStretches.toString())
    } else {
        strings.get(StringKey.JourneySavedNotChecked)
    }

    JourneySaveResult.NoJourney -> strings.get(StringKey.JourneyNothingToSave)
}

/**
 * Turns the recorded journey into a saved Route.
 *
 * The naming of places along the way happened as the journey was recorded; what is left to do here
 * is name the route itself, which needs the destination geocoded and so can only happen now.
 */
class JourneySaver(
    private val routeDao: RouteDao,
    private val strings: LocalizedStrings?,
) {

    /**
     * @param events everything the recorder holds, from JourneyRecorder.snapshot()
     * @param nameFor names a point - the platform's reverse geocoder - or returns null
     * @param endedAt where the user is now, or null to fall back to the last point recorded
     * @param dateStamp a human-readable date for the fallback route name
     * @param refine works the journey out again with hindsight before it's turned into a route -
     * see refineWithHindsight - or leaves it as it was recorded
     */
    suspend fun save(
        events: List<JourneyEvent>,
        nameFor: suspend (LngLatAlt) -> String?,
        endedAt: LngLatAlt? = null,
        dateStamp: String,
        refine: suspend (List<JourneyEvent>) -> List<JourneyEvent> = { it },
    ): JourneySaveResult {
        val journey = JourneySegmenter.lastJourney(events)?.let { refine(it) }
            ?: return JourneySaveResult.NoJourney

        val anchors = journey.filterIsInstance<JourneyEvent.Anchor>()
        val startName = nameFor(anchors.first().location)

        // Where they are standing, not the last anchor: those are laid down every hundred metres,
        // so the journey's real end is usually past the last of them - and it is the arriving that
        // the user wants a beacon on next time.
        val endLocation = endedAt ?: lastRecordedLocation(journey)
        val endName = nameFor(endLocation)

        val waypoints =
            JourneyToRoute.waypoints(journey, strings, startName, endName, endLocation)
        if (waypoints.size < 2) return JourneySaveResult.NoJourney

        val routeName = routeName(startName, endName, journey, dateStamp)
        val route = RouteEntity(
            name = routeName,
            // When it was, in words. This is shown under the route's name, read out by the screen
            // reader, editable, and exported - so it is for a person. Nothing depends on it being
            // unique: insertRouteWithJourneyMarkers never merges one route into another.
            description = dateStamp,
        )

        val ways = routeWays(journey)
        val routeId = routeDao.insertRouteWithJourneyMarkers(route, waypoints, ways)
        return JourneySaveResult.Saved(
            routeId = routeId,
            name = routeName,
            waypointCount = waypoints.size,
            distanceMetres = JourneySegmenter.travelledMetres(journey),
            destination = waypoints.last().name,
            uncertainStretches = ways.count { it.uncertain },
        )
    }

    private fun routeWays(journey: List<JourneyEvent>): List<RouteWayEntity> =
        journeyPath(journey).mapIndexed { index, way ->
            RouteWayEntity(
                routeId = 0,
                wayOrder = index,
                osmId = way.osmId,
                wayClass = way.wayClass,
                wayName = way.wayName,
                geometry = encodeRouteWayGeometry(way.coordinates),
                uncertain = way.uncertain,
            )
        }

    /**
     * "Milngavie Station to Glasgow Queen Street" where both ends could be named; otherwise
     * "Journey to Milngavie" where the destination could, then the last place passed, then the
     * date. Something recognisable matters more than something precise: this is what
     * the user will pick the route out of a list by.
     */
    private fun routeName(
        startName: String?,
        endName: String?,
        journey: List<JourneyEvent>,
        dateStamp: String,
    ): String {
        // Where from and where to, when both ends have names - unless they're the same place, a
        // walk out and back, where "X to X" says nothing
        if (startName != null && endName != null && startName != endName) {
            return strings?.get(StringKey.JourneyRouteNameFromTo, startName, endName)
                ?: "$startName to $endName"
        }
        val destination = endName
            ?: journey.filterIsInstance<JourneyEvent.Landmark>().lastOrNull()?.name
            ?: dateStamp
        return strings?.get(StringKey.JourneyRouteName, destination) ?: "Journey to $destination"
    }
}

/**
 * The path [journey] was walked along, in order, as it is saved with the route - which is what lets
 * the route be followed afterwards like a walking route, see PersonalRoutes. Only what was walked
 * along, and not ridden: a Way only touched is no part of it, and a ride is no path to follow. A Way
 * walked twice running, there and back along a spur, is kept once.
 */
fun journeyPath(journey: List<JourneyEvent>): List<JourneyEvent.WayWalked> {
    val walked = mutableListOf<JourneyEvent.WayWalked>()
    for (way in journey.filterIsInstance<JourneyEvent.WayWalked>()) {
        if (way.inVehicle || !way.walkedProperly) continue
        val previous = walked.lastOrNull()
        if (previous != null && previous.isSameWayAs(way)) continue
        walked.add(way)
    }
    return walked
}
