package org.scottishtecharmy.soundscape.geoengine.journey

import org.scottishtecharmy.soundscape.database.local.model.MARKER_SOURCE_JOURNEY
import org.scottishtecharmy.soundscape.database.local.model.MarkerEntity
import org.scottishtecharmy.soundscape.geoengine.utils.rulers.Ruler
import org.scottishtecharmy.soundscape.geoengine.utils.rulers.createCheapRuler
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import org.scottishtecharmy.soundscape.i18n.LocalizedStrings
import org.scottishtecharmy.soundscape.i18n.StringKey
import kotlin.math.abs

/**
 * RoutePlayer advances to the next waypoint within 12m, so two waypoints closer than this are
 * announced one after the other and immediately superseded: a burst of speech and no guidance.
 * This is the floor for a turn, which always earns a waypoint however soon it comes.
 */
const val MIN_WAYPOINT_SPACING_METRES = 25.0

/**
 * How far apart waypoints are along a stretch where the direction of travel doesn't change.
 *
 * Someone walking straight on doesn't need to be told anything every thirty metres - they need a
 * beacon far enough ahead to walk towards. Replaying a walk up Buchanan Street gave nine shop
 * fronts before the first turn; the same walk with this rule gives a handful of real landmarks.
 */
const val MIN_STRAIGHT_SPACING_METRES = 200.0

/** A landmark this close to a turn adds nothing the turn does not already say, and crowds it. */
const val LANDMARK_TURN_CLEARANCE_METRES = 30.0

/**
 * How far from where a ride ended to look for something to call that place.
 *
 * On a train nothing names the stop during the ride itself - the station callouts come off the line
 * being ridden rather than from the transit-stop builder - but the station gets announced as an
 * ordinary landmark a moment later, once the user is walking off the platform. Borrowing that name
 * beats "where you continued on foot".
 */
const val ALIGHTING_NAME_SEARCH_METRES = 200.0

/**
 * RoutePlayer says "N of M" at every waypoint. A route with two hundred of them is not guidance,
 * it is a recital - and the user is handed this without having reviewed it first.
 */
const val MAX_WAYPOINTS = 50

/** Below this a turn is a bear, above [SHARP_TURN_DEGREES] it is sharp, in between it is a turn. */
const val BEAR_TURN_DEGREES = 60.0
const val SHARP_TURN_DEGREES = 120.0

/**
 * Turns a recorded journey into the ordered list of markers that make up a Route.
 *
 * Pure: no database, no grid, no service. Everything it needs was resolved while the journey was
 * being recorded, because by now the tile grid has moved on and the Ways the road names came from
 * are gone.
 */
object JourneyToRoute {

    /**
     * A candidate waypoint, still paired with what it came from so culling can tell them apart.
     *
     * [essential] survives the spacing rule: a turn has to be marked where it is, and so does the
     * stop a ride ended at, however soon after the last waypoint either falls.
     */
    private class Candidate(
        val marker: MarkerEntity,
        val isTurn: Boolean,
        val essential: Boolean = isTurn,
    ) {
        val location: LngLatAlt get() = marker.getLngLatAlt()
    }

    /**
     * @param journey the events of one journey, oldest first, from [JourneySegmenter.lastJourney]
     * @param startName what to call the place the journey set off from, or null for a plain default
     * @param endName what to call where it finished, or null for a plain default
     * @param endLocation where the user actually is, which is where the last beacon belongs -
     * anchors are only laid down every hundred metres, so the last one can be a street behind them.
     * Without it, the last place the journey records - see [lastRecordedLocation].
     */
    fun waypoints(
        journey: List<JourneyEvent>,
        strings: LocalizedStrings?,
        startName: String? = null,
        endName: String? = null,
        endLocation: LngLatAlt? = null,
    ): List<MarkerEntity> {
        val anchors = journey.filterIsInstance<JourneyEvent.Anchor>()
        if (anchors.size < 2) return emptyList()

        val ruler = anchors.first().location.createCheapRuler()
        // Only the turns that will be in the route. One the bus took is dropped below, and a
        // landmark can't be crowding a waypoint that isn't there.
        val turnLocations = journey.filterIsInstance<JourneyEvent.Turn>()
            .filterNot { it.inVehicle }
            .map { it.location }
        val namesUsed = mutableSetOf<String>()

        // Named before the walk is walked, so the landmark whose name an alighting borrows is
        // already spoken for by the time the landmarks themselves are considered.
        val alightingNames = journey.filterIsInstance<JourneyEvent.Alighting>().associateWith {
            it.stopName ?: nameFromNearbyLandmark(it, journey, ruler)?.also(namesUsed::add)
        }

        val middle = journey.mapNotNull { event ->
            when (event) {
                is JourneyEvent.Anchor -> null

                // The path walked, which is saved alongside the waypoints rather than as them -
                // see JourneySaver
                is JourneyEvent.WayWalked -> null
                is JourneyEvent.TrackPoint -> null

                // A leg travelled at speed earns no waypoints of its own: you can't walk to a
                // landmark you were driven past, and the turns the bus took aren't yours to take.
                // All that leg leaves behind is the Alighting below.
                is JourneyEvent.Turn -> if (event.inVehicle) null else Candidate(
                    marker(
                        // The junction, not the instruction: a place reads the same whichever way
                        // the route is walked, and it says where you are rather than only what to
                        // do when you get there.
                        name = junctionName(event.fromRoad, event.toRoad, strings),
                        at = event.location,
                        direction = turnInstruction(event.signedAngleDegrees, strings),
                        // Mirrored now, while the angle is still to hand: walked the other way,
                        // this junction is a turn the other way.
                        reverseDirection = turnInstruction(-event.signedAngleDegrees, strings),
                    ),
                    isTurn = true,
                )

                is JourneyEvent.Alighting -> Candidate(
                    marker(
                        name = alightingNames[event]
                            ?: strings.orFallback(StringKey.JourneyEndOfRide, "Where you continued on foot"),
                        at = event.location,
                    ),
                    isTurn = false,
                    // The one beacon a bus or train ride leaves behind, and the point the walk on
                    // from it starts at - never spaced away.
                    essential = true,
                )

                is JourneyEvent.Landmark -> if (event.inVehicle) null else {
                    // A turn already says everything about where it is. A shop announced on the
                    // way into it is just another thing said in the same few metres.
                    val crowdsATurn = turnLocations.any {
                        ruler.distance(it, event.location) < LANDMARK_TURN_CLEARANCE_METRES
                    }
                    // One place, announced again and again as it is walked past and around. A
                    // replayed route of "Tesco, Tesco, Tesco Main entrance, Tesco" says nothing
                    // about where anyone is - see MvtTileTest.testJourneys, where exactly that
                    // came out of a real walk. The first time is where you passed it.
                    //
                    // The name is only spoken for once it is actually used. Claiming it on the way
                    // past a turn would mean a place first announced beside a junction, and dropped
                    // for crowding it, could never appear however many times it was passed again.
                    if (crowdsATurn || !namesUsed.add(event.name)) null
                    else Candidate(marker(name = event.name, at = event.location), isTurn = false)
                }
            }
        }

        // The start and the destination are the two points the user most wants, and neither is
        // likely to have been a turn, so they are added rather than found.
        val start = Candidate(
            marker(startName ?: strings.orFallback(StringKey.JourneyStart, "Journey start"),
                anchors.first().location),
            isTurn = false,
        )
        val end = Candidate(
            marker(
                endName ?: strings.orFallback(StringKey.JourneyEnd, "Destination"),
                endLocation ?: lastRecordedLocation(journey),
            ),
            isTurn = false,
        )

        return cap(spaceOut(listOf(start) + middle + listOf(end), ruler)).map { it.marker }
    }

    /**
     * Something to call the place a ride ended, borrowed from a landmark announced near it.
     *
     * The station or stop is usually named a moment after stepping off, not during the ride - see
     * [ALIGHTING_NAME_SEARCH_METRES]. The nearest one wins, so a route through a busy area doesn't
     * take the name of whatever happened to be announced first.
     */
    private fun nameFromNearbyLandmark(
        alighting: JourneyEvent.Alighting,
        journey: List<JourneyEvent>,
        ruler: Ruler,
    ): String? = journey.filterIsInstance<JourneyEvent.Landmark>()
        // Walked past, not ridden past: what went by the window a minute before the stop is not
        // the stop. Anything announced after stepping off has been re-marked as walked by now.
        .filterNot { it.inVehicle }
        .map { it to ruler.distance(alighting.location, it.location) }
        .filter { (_, distance) -> distance <= ALIGHTING_NAME_SEARCH_METRES }
        .minByOrNull { (_, distance) -> distance }
        ?.first?.name

    /**
     * Thin the waypoints out to what a person can use. The start and the destination survive
     * whatever happens, and so does anything essential - a turn has to be marked where it is, and
     * the stop a ride ended at is the only beacon that ride leaves behind. Everything else is only
     * worth a beacon once the user has walked far enough to want the next one.
     *
     * Where an essential waypoint lands on top of something that isn't, it is the other one that
     * goes: RoutePlayer advances at 12m, so the pair would be rattled through together, and the
     * instruction is the one worth hearing.
     */
    private fun spaceOut(waypoints: List<Candidate>, ruler: Ruler): List<Candidate> {
        if (waypoints.size <= 2) return waypoints

        val kept = mutableListOf(waypoints.first())
        for (candidate in waypoints.subList(1, waypoints.size - 1)) {
            val gap = ruler.distance(kept.last().location, candidate.location)
            if (candidate.essential) {
                val tooClose = gap < MIN_WAYPOINT_SPACING_METRES
                when {
                    // Two turns on one spot are two instructions nobody can act on apart, and the
                    // player would be through both before the first had finished speaking. Replaying
                    // a walk round Milngavie gave a pair 0m apart. The first stands, as it is where
                    // the manoeuvre begins.
                    tooClose && candidate.isTurn && kept.last().isTurn -> {}

                    // Landing on top of something that isn't essential: that is the one to go.
                    tooClose && kept.size > 1 && !kept.last().essential -> {
                        kept.removeAt(kept.size - 1)
                        kept.add(candidate)
                    }

                    // Otherwise it stays, however close - the end of a ride beside a turn is two
                    // different things to know, and the stop is the only beacon the ride leaves.
                    else -> kept.add(candidate)
                }
            } else if (gap >= MIN_STRAIGHT_SPACING_METRES) {
                kept.add(candidate)
            }
        }

        // The destination wins over a landmark sitting almost on top of it - but not over a turn
        // or the end of a ride, which say something the destination doesn't.
        val last = waypoints.last()
        while (kept.size > 1 && !kept.last().essential &&
            ruler.distance(kept.last().location, last.location) < MIN_WAYPOINT_SPACING_METRES
        ) {
            kept.removeAt(kept.size - 1)
        }
        kept.add(last)
        return kept
    }

    /**
     * Shed the least useful waypoints until the route is a length a person can follow. Landmarks go
     * first - a turn carries an instruction, a landmark only says where you were - and from the
     * middle outwards, since the waypoints nearest either end are the ones a user checks themselves
     * against.
     */
    private fun cap(waypoints: List<Candidate>): List<Candidate> {
        if (waypoints.size <= MAX_WAYPOINTS) return waypoints

        val middleIndices = waypoints.indices.drop(1).dropLast(1)
        val byUsefulness = middleIndices.sortedWith(
            compareBy({ waypoints[it].essential }, { abs(it - waypoints.size / 2) })
        )
        val dropping = byUsefulness.take(waypoints.size - MAX_WAYPOINTS).toSet()
        return waypoints.filterIndexed { index, _ -> index !in dropping }
    }

    private fun marker(
        name: String,
        at: LngLatAlt,
        direction: String = "",
        reverseDirection: String? = null,
    ) = MarkerEntity(
        name = name,
        longitude = at.longitude,
        latitude = at.latitude,
        // The instruction rides in the annotation, which is the marker's own free-text field -
        // shown in the route editor and exported to GPX - so RoutePlayer can speak the junction
        // and what to do at it without either needing a column of its own.
        fullAddress = direction,
        source = MARKER_SOURCE_JOURNEY,
        reverseDirection = reverseDirection,
    )

    /**
     * What to call the junction a turn was taken at: the two roads that meet there, or whichever
     * one of them has a name worth saying.
     */
    fun junctionName(fromRoad: String, toRoad: String, strings: LocalizedStrings?): String = when {
        // A sharp corner on one road is still a turn worth marking, but "Alexander Grove and
        // Alexander Grove" names it twice.
        fromRoad.isNotBlank() && fromRoad == toRoad -> fromRoad

        fromRoad.isNotBlank() && toRoad.isNotBlank() ->
            strings?.get(StringKey.JourneyJunctionOf, fromRoad, toRoad) ?: "$fromRoad and $toRoad"

        fromRoad.isNotBlank() -> fromRoad
        toRoad.isNotBlank() -> toRoad
        else -> strings.orFallback(StringKey.JourneyJunction, "Junction")
    }

    /**
     * The instruction for a turn - "Turn left", "Bear right", "Sharp left".
     *
     * No road in it: the waypoint is named after the junction, so naming a road here would say the
     * same thing twice, and the instruction then reads correctly whichever way the route is walked
     * once the sign is flipped.
     */
    fun turnInstruction(signedAngleDegrees: Double, strings: LocalizedStrings?): String {
        val left = signedAngleDegrees < 0.0
        val magnitude = abs(signedAngleDegrees)

        val (key, fallback) = when {
            magnitude < BEAR_TURN_DEGREES ->
                if (left) StringKey.JourneyBearLeft to "Bear left"
                else StringKey.JourneyBearRight to "Bear right"

            magnitude < SHARP_TURN_DEGREES ->
                if (left) StringKey.JourneyTurnLeft to "Turn left"
                else StringKey.JourneyTurnRight to "Turn right"

            else ->
                if (left) StringKey.JourneySharpLeft to "Sharp left"
                else StringKey.JourneySharpRight to "Sharp right"
        }
        return strings.orFallback(key, fallback)
    }

    private fun LocalizedStrings?.orFallback(key: StringKey, fallback: String) =
        this?.get(key) ?: fallback
}

/**
 * The last place [journey] records the user at: the latest of its track points and anchors. Track
 * points come every ten metres, anchors only every hundred, so it is usually a track point - and
 * within a few metres of where the journey really ended, rather than up to a street behind it.
 */
fun lastRecordedLocation(journey: List<JourneyEvent>): LngLatAlt =
    journey.filter { it is JourneyEvent.TrackPoint || it is JourneyEvent.Anchor }
        .maxBy { it.timestampMillis }.location
