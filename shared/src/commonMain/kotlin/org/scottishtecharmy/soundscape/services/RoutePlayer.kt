package org.scottishtecharmy.soundscape.services

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.scottishtecharmy.soundscape.audio.AudioType
import org.scottishtecharmy.soundscape.database.local.dao.RouteDao
import org.scottishtecharmy.soundscape.database.local.dao.getRouteWays
import org.scottishtecharmy.soundscape.database.local.model.MarkerEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteWithMarkers
import org.scottishtecharmy.soundscape.geoengine.formatDistanceAndDirection
import org.scottishtecharmy.soundscape.geoengine.journey.RouteEnd
import org.scottishtecharmy.soundscape.geoengine.journey.RouteTrimResult
import org.scottishtecharmy.soundscape.geoengine.journey.trimRoute
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.FollowedRoute
import org.scottishtecharmy.soundscape.geoengine.utils.distance
import org.scottishtecharmy.soundscape.geoengine.utils.rulers.createCheapRuler
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import org.scottishtecharmy.soundscape.i18n.ComposeLocalizedStrings
import org.scottishtecharmy.soundscape.resources.Res
import org.scottishtecharmy.soundscape.resources.behavior_scavenger_hunt_callout_next_flag
import org.scottishtecharmy.soundscape.resources.behavior_scavenger_hunt_callout_next_flag_short_route
import org.scottishtecharmy.soundscape.resources.journey_end
import org.scottishtecharmy.soundscape.resources.journey_start
import org.scottishtecharmy.soundscape.resources.route_end_completed_accessibility
import org.scottishtecharmy.soundscape.resources.route_reverse_name
import org.scottishtecharmy.soundscape.resources.route_trim_no_route
import org.scottishtecharmy.soundscape.resources.route_trim_not_on_route
import org.scottishtecharmy.soundscape.resources.route_trim_too_short
import org.scottishtecharmy.soundscape.resources.route_trimmed_end
import org.scottishtecharmy.soundscape.resources.route_trimmed_start
import org.scottishtecharmy.soundscape.services.mediacontrol.MediaControllableService
import org.scottishtecharmy.soundscape.utils.Analytics

class RoutePlayer(
    val service: MediaControllableService,
    private val routeDao: RouteDao,
    private val analytics: Analytics? = null,
) {
    private var currentRouteData: RouteWithMarkers? = null
    private var currentMarker = -1
    // Whether the route is being played backwards - see trimHere
    private var reversePlayback = false
    private val coroutineScope = CoroutineScope(Job())
    private var locationMonitoringJob: Job? = null
    private var transitionJob: Job? = null
    // Transitions run one at a time, in the order they were asked for. A cancelled transition
    // that had already started runs to completion before the next, so the last waypoint chosen
    // is always the one whose beacon ends up playing.
    private val transitionDispatcher = Dispatchers.Default.limitedParallelism(1)

    // Flow to return current route data
    private val _currentRouteFlow = MutableStateFlow(RoutePlayerState())
    var currentRouteFlow: StateFlow<RoutePlayerState> = _currentRouteFlow

    /**
     * startBeacon creates a temporary route with a single waypoint and starts playing it. This
     * means that the same UI code can be used to control the beacon as for a real route.
     * @param beaconLocation The location to place the beacon at
     * @param beaconName The name of the beacon
     */
    fun startBeacon(beaconLocation: LngLatAlt, beaconName: String) {
        // A beacon replaces the route that was playing, and with it the journey being followed
        followJourney(null)
        currentMarker = 0
        analytics?.logEvent("startBeacon", null)
        reversePlayback = false

        // If the beacon start point is more than 30m away, then we can have it as a destination
        // and track our distance to it. Note that this is separate from RoutePlayerState.beaconOnly
        // below, which says that this playback is a beacon rather than a route regardless of how
        // far away it is - the UI uses that to hide the route-only controls.
        val currentLocation = service.filteredLocationFlow.value
        var trackDistance = false
        if (currentLocation != null) {
            val distance =
                beaconLocation.createCheapRuler().distance(
                    LngLatAlt(currentLocation.longitude, currentLocation.latitude),
                    beaconLocation
                )
            if (distance > 30.0)
                trackDistance = true
        }

        val marker = MarkerEntity(
            name = beaconName,
            longitude = beaconLocation.longitude,
            latitude = beaconLocation.latitude,
        )
        val waypoints = listOf(marker)

        currentRouteData = RouteWithMarkers(
            RouteEntity(0, beaconName, ""),
            waypoints
        )
        _currentRouteFlow.update {
            it.copy(
                routeData = currentRouteData,
                currentWaypoint = currentMarker,
                beaconOnly = true
            )
        }
        // A mute only lasts for the playback it was made in: a new beacon always starts audible
        service.unmuteBeacon()
        play()

        if (trackDistance) {
            // We want to describe how far we are and a route completion
            startMonitoringLocation()
        }
    }

    /** startRoute starts playback of a route from the database.
     * @param routeId The id of the route to play
     * @param reverse If true, play the route in reverse order (from last waypoint to first)
     * @param startWaypoint The waypoint index to resume playback at, e.g. when restoring a route
     * that was in progress before sleep mode was entered
     */
    fun startRoute(routeId: Long, reverse: Boolean = false, startWaypoint: Int = 0) {
        analytics?.logEvent(if (reverse) "startRouteReverse" else "startRoute", null)
        coroutineScope.launch {
            val route = routeDao.getRouteWithMarkers(routeId) ?: return@launch
            // A route with no waypoints has nothing to play
            if (route.markers.isEmpty()) return@launch
            val routeData = if (reverse) {
                val reverseName = getString(Res.string.route_reverse_name, route.route.name)
                RouteWithMarkers(
                    RouteEntity(route.route.routeId, reverseName, route.route.description),
                    route.markers.reversed()
                )
            } else {
                route
            }
            currentRouteData = routeData
            reversePlayback = reverse
            currentMarker = startWaypoint.coerceIn(0, routeData.markers.size - 1)
            // A saved journey with a path is followed along it while it plays - the waypoint
            // beacons say where to head, the path which way to go at each junction. Before the
            // first waypoint is announced, as announcing following clears the speech queue.
            val hasPath = routeDao.getRouteWays(routeId).isNotEmpty()
            followJourney(if (hasPath) FollowedRoute(-routeId, route.route.name) else null)
            _currentRouteFlow.update {
                it.copy(
                    routeData = currentRouteData,
                    currentWaypoint = currentMarker,
                    beaconOnly = false,
                    reverse = reverse
                )
            }
            // A mute only lasts for the playback it was made in: a new route always starts audible
            service.unmuteBeacon()
            play()
        }
        startMonitoringLocation()
    }

    /**
     * Follows [journey], or stops following the saved journey being followed when it's null. An
     * OSM walking route the user chose in Places Nearby is theirs to stop, not the route player's.
     */
    private fun followJourney(journey: FollowedRoute?) {
        val followed = service.followedRouteFlow.value
        if (journey != null) service.followRoute(journey)
        else if (followed != null && followed.key < 0) service.followRoute(null)
    }

    fun stopMonitoringLocation() {
        locationMonitoringJob?.cancel()
    }

    fun startMonitoringLocation() {
        locationMonitoringJob?.cancel()
        locationMonitoringJob = coroutineScope.launch {
            // Observe location updates from the service
            service.filteredLocationFlow.collect { value ->
                if (value != null) {
                    currentRouteData?.let { route ->
                        if (currentMarker < route.markers.size) {
                            val location = route.markers[currentMarker].getLngLatAlt()
                            val distanceToWaypoint = distance(
                                location.latitude,
                                location.longitude,
                                value.latitude,
                                value.longitude
                            )
                            if (distanceToWaypoint < 12.0) {
                                if ((currentMarker + 1) < route.markers.size) {
                                    // We're within 12m of the marker, move on to the next one
                                    moveToNext(false)
                                } else {
                                    // We've reached the end of the route. Stop following
                                    // the journey first: saying so clears the speech queue,
                                    // which would cut off the end of route announcement.
                                    followJourney(null)
                                    val endOfRouteText = getString(
                                        Res.string.route_end_completed_accessibility,
                                        route.route.name
                                    )
                                    service.speakText(
                                        endOfRouteText,
                                        AudioType.STANDARD
                                    )

                                    // Stop the beacon
                                    logPlayback("complete")
                                    endPlayback()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun createBeaconAtWaypoint(index: Int, userInitiated: Boolean) {
        currentRouteData?.let { route ->
            if (index < route.markers.size) {
                val location = route.markers[index].getLngLatAlt()

                val currentLocation = service.filteredLocationFlow.value
                if (currentLocation != null) {
                    val distance =
                        location.createCheapRuler().distance(
                            LngLatAlt(currentLocation.longitude, currentLocation.latitude),
                            location
                        )
                    val beaconSetText =
                        if (route.markers.size > 1) {
                            kotlinx.coroutines.runBlocking {
                                getString(
                                    Res.string.behavior_scavenger_hunt_callout_next_flag,
                                    route.markers[index].name,
                                    formatDistanceAndDirection(
                                        distance,
                                        null,
                                        ComposeLocalizedStrings()
                                    ),
                                    (index + 1).toString(),
                                    (route.markers.size).toString()
                                )
                            }
                        } else {
                            kotlinx.coroutines.runBlocking {
                                getString(
                                    Res.string.behavior_scavenger_hunt_callout_next_flag_short_route,
                                    route.markers[index].name,
                                    formatDistanceAndDirection(
                                        distance,
                                        null,
                                        ComposeLocalizedStrings()
                                    )
                                )
                            }
                        }
                    if (userInitiated) service.clearTextToSpeechQueue()
                    service.speakText(
                        beaconSetText,
                        AudioType.LOCALIZED, location.latitude, location.longitude, 0.0
                    )
                }

                service.createBeacon(location, false)
            }
        }
    }

    private fun logPlayback(action: String) {
        analytics?.logEvent("routePlayback", mapOf("action" to action))
    }

    /** Stops the route or beacon at the user's request. */
    fun stopRoute() {
        logPlayback("stop")
        endPlayback()
    }

    private fun endPlayback() {
        transitionJob?.cancel()
        currentRouteData?.route?.routeId?.let { routeId ->
            if (routeId != 0L && service.followedRouteFlow.value?.key == -routeId) followJourney(null)
        }
        service.destroyBeacon()
        _currentRouteFlow.update {
            it.copy(
                routeData = null,
                currentWaypoint = 0
            )
        }
        currentRouteData = null
        stopMonitoringLocation()
    }

    fun play() {
        createBeaconAtWaypoint(currentMarker, true)
    }

    fun moveToNext(userInitiated: Boolean): Boolean {
        currentRouteData?.let { route ->
            if (route.markers.size > 1) {
                if ((currentMarker + 1) < route.markers.size) {
                    currentMarker++
                    _currentRouteFlow.update { it.copy(currentWaypoint = currentMarker) }
                    if (userInitiated) logPlayback("skipNext")
                    transitionToWaypoint(currentMarker, userInitiated)
                    return true
                }
            }
        }
        return false
    }

    fun moveToPrevious(userInitiated: Boolean): Boolean {
        currentRouteData?.let { route ->
            if (route.markers.size > 1) {
                if (currentMarker > 0) {
                    currentMarker--
                    _currentRouteFlow.update { it.copy(currentWaypoint = currentMarker) }
                    if (userInitiated) logPlayback("skipPrevious")
                    transitionToWaypoint(currentMarker, userInitiated)
                    return true
                }
            }
        }
        return false
    }

    /**
     * Move the beacon to another waypoint. Creating the beacon audio can block on the audio
     * engine (WAV decode, native lock), so it's dispatched off the caller's thread - callers of
     * moveToNext()/moveToPrevious() rely on their Boolean return being available immediately.
     */
    private fun transitionToWaypoint(waypoint: Int, userInitiated: Boolean) {
        transitionJob?.cancel()
        transitionJob = coroutineScope.launch(transitionDispatcher) {
            createBeaconAtWaypoint(waypoint, userInitiated)
        }
    }

    /**
     * Moves the [end] of the route playing - as it is being played, so the start of a route played
     * in reverse is its end - to [at], where the user is, and says what came of it. See trimRoute.
     *
     * Ending it here finishes it, since this is where it now ends. Starting it here carries on
     * playing it from the waypoint after the new start.
     *
     * @param at where the user is, or null if that isn't known - which can't be on the route
     * @param nameFor names the new end, as saving a journey names its ends, or returns null
     */
    suspend fun trimHere(
        end: RouteEnd,
        at: LngLatAlt?,
        nameFor: suspend (LngLatAlt) -> String?,
    ): String {
        val route = currentRouteData ?: return getString(Res.string.route_trim_no_route)
        if (at == null) return getString(Res.string.route_trim_not_on_route, route.route.name)
        val routeId = route.route.routeId
        val reverse = reversePlayback
        val stored = if (reverse) end.opposite else end
        val name = nameFor(at)
            ?: getString(if (stored == RouteEnd.END) Res.string.journey_end else Res.string.journey_start)
        return when (val result = trimRoute(routeDao, routeId, at, stored, name)) {
            is RouteTrimResult.Trimmed -> {
                logPlayback(if (end == RouteEnd.END) "endHere" else "startHere")
                if (end == RouteEnd.END) {
                    endPlayback()
                    getString(Res.string.route_trimmed_end, result.routeName)
                } else {
                    startRoute(routeId, reverse, startWaypoint = 1)
                    getString(Res.string.route_trimmed_start, result.routeName)
                }
            }
            is RouteTrimResult.NotOnRoute -> getString(Res.string.route_trim_not_on_route, result.routeName)
            is RouteTrimResult.TooShort -> getString(Res.string.route_trim_too_short, result.routeName)
            RouteTrimResult.NoRoute -> getString(Res.string.route_trim_no_route)
        }
    }

    fun isPlaying(): Boolean {
        return (currentRouteData != null)
    }

    /**
     * The name of the waypoint the beacon is currently on - for a beacon rather than a route,
     * the name it was started with. Null when nothing is playing.
     */
    fun currentWaypointName(): String? {
        val route = currentRouteData ?: return null
        return route.markers.getOrNull(currentMarker)?.name ?: route.route.name
    }

    override fun toString(): String {
        currentRouteData?.let { route ->
            var state = ""
            state += "Route : ${route.route.name}\n"
            for ((index, waypoint) in route.markers.withIndex()) {
                state += "  ${waypoint.name} at ${waypoint.latitude},${waypoint.longitude}"
                state += if (index == currentMarker) {
                    " <current>\n"
                } else {
                    "\n"
                }
            }

            return state
        }
        return "No current route set."
    }
}
