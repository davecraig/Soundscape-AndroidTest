package org.scottishtecharmy.soundscape.geoengine.journey

import kotlinx.coroutines.CloseableCoroutineDispatcher
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.withContext
import org.scottishtecharmy.soundscape.geoengine.GridState
import org.scottishtecharmy.soundscape.geoengine.TreeId
import org.scottishtecharmy.soundscape.geoengine.UserGeometry
import org.scottishtecharmy.soundscape.geoengine.callouts.CalloutPoiSelection
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.Way
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.WayEnd
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LineString
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import org.scottishtecharmy.soundscape.i18n.LocalizedStrings
import org.scottishtecharmy.soundscape.logging.AppLog

private val logger = AppLog.tag("HindsightJourney")

/**
 * A tree context for the grid a journey is matched again on - see [refineWithHindsight]. Named so
 * that GridState's check that its trees are only used on a tree context passes: on Android that
 * check is the thread's name, which has to start "TreeContext".
 */
@OptIn(ExperimentalCoroutinesApi::class, DelicateCoroutinesApi::class)
fun newHindsightTreeContext(): CloseableCoroutineDispatcher = newSingleThreadContext("TreeContextHindsight")

/**
 * How many track points either side of where the grid moves are matched twice, so that the match
 * on the far side carries on from a settled point on the near side rather than starting cold - see
 * [refineWithHindsight]. About a hundred metres.
 */
const val HINDSIGHT_OVERLAP_POINTS = 10

/** A gap in the track longer than this splits a walk in two: the GPS was lost, or the app stopped. */
const val HINDSIGHT_TRACK_GAP_MILLIS = 120_000L

/**
 * The sharpest turn believed on a path matched with hindsight: any, since the chain can't flip
 * direction the way the live match can - see TurnDetector's maxTurnDegrees. Above 180 so that a
 * turn of exactly 180 passes the comparison too.
 */
const val HINDSIGHT_MAX_TURN_DEGREES = 181.0

/** How far apart the positions are that a matched path is walked again at for its turns. */
const val HINDSIGHT_REWALK_METRES = 5.0

/**
 * [journey] with what was walked worked out again with hindsight: the path it was walked along and
 * the turns along it, from a match of the whole track against the path network (see
 * HindsightMatcher), in place of the guesses the live map matcher made as it went. Or null when
 * there is nothing to do it with - no track points, or no map to match against - in which case the
 * journey is saved as it was recorded.
 *
 * The point is that the result joins up. Live, a footway beside a road can be matched to the road,
 * leaving the stretches saved with the route in pieces and a junction with no turn at it. Matched
 * again knowing where the walk went next, the path is one connected chain of Ways, so a turn can be
 * worked out at every junction along it - by walking the chain through the same TurnDetector the
 * live recording uses, so the same rules decide what is a turn and what it's called.
 *
 * Only what was walked is redone. Landmarks keep the places they were announced at, and a ride
 * keeps its Alighting.
 *
 * [grid] is a GridState of its own, not the live one: it is moved along the journey to load the map
 * wherever the walk went, and must not have anything else using it.
 */
suspend fun refineWithHindsight(
    journey: List<JourneyEvent>,
    grid: GridState,
    strings: LocalizedStrings?,
    selection: CalloutPoiSelection,
): List<JourneyEvent>? {
    val runs = walkedRuns(journey)
    if (runs.isEmpty()) return null

    val turns = mutableListOf<JourneyEvent>()
    val path = mutableListOf<JourneyEvent.WayWalked>()
    for (run in runs) {
        val matched = matchRun(run, grid, strings, selection) ?: return null
        turns.addAll(matched.first)
        path.addAll(matched.second)
    }
    logger.d { "Hindsight: ${path.size} stretches, ${turns.size} turns from ${runs.size} walks" }

    // The whole walked path is rebuilt, so none of the live one is kept: a stretch is recorded
    // when it's left, which can be after the last track point of a run. The live turns go where
    // there's a run to replace them.
    val spans = runs.map { it.first().timestampMillis..it.last().timestampMillis }
    fun walkedInARun(event: JourneyEvent) = spans.any { event.timestampMillis in it }
    val kept = journey.filterNot { event ->
        when (event) {
            is JourneyEvent.Turn -> !event.inVehicle && walkedInARun(event)
            is JourneyEvent.WayWalked -> !event.inVehicle
            else -> false
        }
    }
    return (kept + turns + path).sortedBy { it.timestampMillis }
}

/** The walked stretches of the track, split by rides and by gaps in it. */
private fun walkedRuns(journey: List<JourneyEvent>): List<List<JourneyEvent.TrackPoint>> {
    val runs = mutableListOf<List<JourneyEvent.TrackPoint>>()
    var current = mutableListOf<JourneyEvent.TrackPoint>()
    fun finish() {
        if (current.size >= 2) runs.add(current)
        current = mutableListOf()
    }
    for (point in journey.filterIsInstance<JourneyEvent.TrackPoint>()) {
        if (point.inVehicle) {
            finish()
            continue
        }
        val previous = current.lastOrNull()
        if (previous != null && point.timestampMillis - previous.timestampMillis > HINDSIGHT_TRACK_GAP_MILLIS) {
            finish()
        }
        current.add(point)
    }
    finish()
    return runs
}

/**
 * Which stretch of which OSM way a Way is - for recognising it again in another grid, where the
 * same stretch is a different Way object.
 */
private data class StretchKey(val osmId: Long, val first: LngLatAlt, val last: LngLatAlt) {
    fun matches(way: Way): Boolean {
        val coordinates = (way.geometry as? LineString)?.coordinates ?: return false
        return way.osmId == osmId && coordinates.firstOrNull() == first && coordinates.lastOrNull() == last
    }

    companion object {
        fun of(way: Way): StretchKey? {
            val coordinates = (way.geometry as? LineString)?.coordinates ?: return null
            if (coordinates.isEmpty()) return null
            return StretchKey(way.osmId, coordinates.first(), coordinates.last())
        }
    }
}

/**
 * Matches one walked run, moving [grid] along it as it goes. The grid only holds a few tiles, so a
 * long walk is matched a grid at a time. Where it moves on, the match on the new grid starts
 * [HINDSIGHT_OVERLAP_POINTS] back, on the Way the old one had settled on there, so the two halves
 * meet on the same stretch of path.
 *
 * Returns the turns and the path, or null if the map couldn't be loaded.
 */
private suspend fun matchRun(
    run: List<JourneyEvent.TrackPoint>,
    grid: GridState,
    strings: LocalizedStrings?,
    selection: CalloutPoiSelection,
): Pair<List<JourneyEvent>, List<JourneyEvent.WayWalked>>? {
    val turns = mutableListOf<JourneyEvent>()
    val path = mutableListOf<JourneyEvent.WayWalked>()
    // No cap on how sharp a turn can be: see TurnDetector's maxTurnDegrees
    val turnDetector = TurnDetector(maxTurnDegrees = HINDSIGHT_MAX_TURN_DEGREES)
    var start = 0
    var carryOn: StretchKey? = null
    var previousEnd = -1

    while (start < run.size) {
        grid.locationUpdate(run[start].location, selection, strings)
        if (!grid.isLocationWithinGrid(run[start].location)) {
            logger.d { "Hindsight: no map at ${run[start].location}" }
            return null
        }
        var end = start
        while (end < run.size && grid.isLocationWithinGrid(run[end].location)) end++
        // The grid didn't move far enough to get any further than last time: overlapping again
        // would get nowhere, so this chunk is settled all the way to its end, and the next starts
        // beyond it, where the grid has to move. Skipping the overlap instead would leave the
        // points in it matched by neither.
        val stuck = end <= previousEnd
        previousEnd = maxOf(previousEnd, end)

        val last = end >= run.size
        val cut = if (last || stuck) end - start else maxOf(1, end - start - HINDSIGHT_OVERLAP_POINTS)
        val chunk = run.subList(start, end)
        val key = carryOn
        val nextCarryOn = withContext(grid.treeContext) {
            val matcher = HindsightMatcher(grid.getFeatureTree(TreeId.ROADS_AND_PATHS), grid.ruler)
            val stretches = matcher.match(
                chunk.map { it.location },
                startOn = key?.let { k -> { way: Way -> k.matches(way) } },
            )
            var settled: StretchKey? = null
            for ((index, stretch) in stretches.withIndex()) {
                // The part of the chunk that is settled: up to the overlap with the next one, which
                // the next grid matches again
                val committed = stretch.filter { it.pointIndex < cut }
                if (committed.isEmpty()) continue
                // Each stretch after the first was cut off from the one before: nothing in the
                // network joined them, so neither does the turn detection
                if (index > 0) turnDetector.reset()
                rewalk(committed, chunk, grid, strings, turnDetector, turns, path)
                if (!last && index == stretches.lastIndex) {
                    // The Way the next grid's match starts from, so it carries on along it
                    val atCut = stretch.lastOrNull { it.pointIndex <= cut } ?: committed.last()
                    settled = StretchKey.of(atCut.way)
                }
            }
            settled
        }
        if (last) break
        carryOn = nextCarryOn
        start += cut
    }
    return turns to path
}

/**
 * Walks the matched [ways] again, as though the user were walking along them, to find the turns
 * along the path and record each stretch of it. [chunk] gives the times.
 */
private fun rewalk(
    ways: List<MatchedWay>,
    chunk: List<JourneyEvent.TrackPoint>,
    grid: GridState,
    strings: LocalizedStrings?,
    turnDetector: TurnDetector,
    turns: MutableList<JourneyEvent>,
    path: MutableList<JourneyEvent.WayWalked>,
) {
    val ruler = grid.ruler
    for ((index, entry) in ways.withIndex()) {
        val (way, pointIndex, uncertain) = entry
        val line = way.geometry as? LineString ?: continue
        if (line.coordinates.size < 2) continue
        val startMillis = chunk[pointIndex.coerceIn(chunk.indices)].timestampMillis
        val endMillis = ways.getOrNull(index + 1)?.pointIndex?.let { chunk[it.coerceIn(chunk.indices)].timestampMillis }
            ?: chunk.last().timestampMillis

        // Which way along it: from the end it shares with the Way before, or towards the end it
        // shares with the Way after
        val previous = ways.getOrNull(index - 1)?.way
        val next = ways.getOrNull(index + 1)?.way
        val forwards = when {
            previous != null -> way.intersections[WayEnd.START.id]?.let { it === way.doesIntersect(previous).first } ?: true
            next != null -> way.intersections[WayEnd.END.id]?.let { it === way.doesIntersect(next).first } ?: true
            else -> true
        }

        val length = ruler.lineLength(line)
        val steps = maxOf(1, (length / HINDSIGHT_REWALK_METRES).toInt())
        for (step in 0..steps) {
            val along = length * step / steps
            val at = ruler.along(line, if (forwards) along else length - along)
            val millis = startMillis + (endMillis - startMillis) * step / (steps + 1)
            val geometry = UserGeometry(
                location = at,
                speed = 1.4,
                mapMatchedWay = way,
                ruler = ruler,
                timestampMilliseconds = millis,
            )
            turnDetector.update(geometry, grid, strings)?.let { turn ->
                if (!collapseIntoPreviousTurn(turns, turn, HINDSIGHT_MAX_TURN_DEGREES)) turns.add(turn)
            }
        }

        way.asWayWalked(startMillis, uncertain)?.let { path.add(it) }
    }
}

/**
 * This Way as a stretch of a saved path, walked along all its length - which is how a hindsight
 * match has it. Null for one with no OSM id: the zero-length Way that stitches tiles together.
 */
internal fun Way.asWayWalked(timestampMillis: Long, uncertain: Boolean = false): JourneyEvent.WayWalked? {
    if (osmId == 0L) return null
    val line = geometry as? LineString ?: return null
    if (line.coordinates.size < 2) return null
    return JourneyEvent.WayWalked(
        location = line.coordinates.first().clone(),
        timestampMillis = timestampMillis,
        osmId = osmId,
        coordinates = line.coordinates.map { it.clone() },
        wayClass = featureValue,
        // Not a name it has only from one of the user's own saved journeys - see JourneyRecorder
        wayName = name?.takeIf { name -> routes.none { it.personal && it.name == name } },
        walkedMetres = length,
        wayLength = length,
        uncertain = uncertain,
    )
}
