package org.scottishtecharmy.soundscape.geoengine.journey

import org.scottishtecharmy.soundscape.geoengine.mvttranslation.Intersection
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.Way
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.WayEnd
import org.scottishtecharmy.soundscape.geoengine.utils.FeatureTree
import org.scottishtecharmy.soundscape.geoengine.utils.dijkstraOnWaysWithLoops
import org.scottishtecharmy.soundscape.geoengine.utils.distanceAlongLineString
import org.scottishtecharmy.soundscape.geoengine.utils.getPathWays
import org.scottishtecharmy.soundscape.geoengine.utils.rulers.CheapRuler
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LineString
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import kotlin.math.abs

/** How far from a track point a Way can be and still be where the user was. */
const val HINDSIGHT_SEARCH_METRES = 30.0

/** How many of the nearest Ways are considered for each track point. */
const val HINDSIGHT_MAX_CANDIDATES = 8

/**
 * The spread of GPS error the match allows for. A fix this far from a Way is a little less likely
 * to be on it than one right on top of it; three times as far, much less.
 */
const val HINDSIGHT_SIGMA_METRES = 10.0

/**
 * How strongly a route through the network that is longer than the straight line between two track
 * points counts against it. This is what makes the match join up: getting from one Way to another
 * the network doesn't connect closely costs a detour, and the detour costs this much per metre.
 */
const val HINDSIGHT_BETA_METRES = 5.0

/**
 * How much longer than the straight line a route between two track points is searched for. Beyond
 * this the two aren't joined at all, and the match starts again.
 */
const val HINDSIGHT_DETOUR_METRES = 100.0

/**
 * Matches a track to the path network with hindsight: for every track point, which Way the user was
 * on, chosen so that the whole sequence is a route through the network that keeps close to the
 * track. A Viterbi search over a hidden Markov model, as in Newson and Krumm's "Hidden Markov Map
 * Matching Through Noise and Sparseness".
 *
 * The live matcher (MapMatchFilter) can only weigh what has happened so far, and where a footway
 * runs beside a road with the GPS between the two it picks the road. Here the rest of the walk is
 * known: if it carries on down a path that only the footway leads to, getting there from the road
 * would take a long way round, and the footway wins. That is also what makes the result join up -
 * see [match].
 *
 * Works on one grid's worth of Ways at a time, and must run on that grid's tree context: the
 * shortest-path searches leave their results on the Intersections.
 */
class HindsightMatcher(
    private val tree: FeatureTree,
    private val ruler: CheapRuler,
) {
    /** One possible position for a track point: on [way], [along] metres from its START. */
    private class Candidate(val way: Way, val along: Double, val distance: Double) {
        val emission = -0.5 * (distance / HINDSIGHT_SIGMA_METRES).let { it * it }

        /** Network distances from each end of [way], worked out the first time they're needed. */
        var fromEnds: Array<Map<Intersection, Double>?>? = null
    }

    /**
     * The Ways the user walked along, in order, for each stretch of [points] that could be followed
     * through the network - normally the whole track as one. Each Way in a stretch shares an
     * Intersection with the one before it, so the result has no gaps: wherever the match had to
     * pass along a Way that no track point was nearest to, it is filled in. The track is only split
     * where nothing in the network joins one point to the next, which is a gap in the map or the
     * GPS rather than in the walk.
     *
     * Each Way comes with the index of the first track point matched to it, for the time the user
     * was there; a Way filled in comes with the index of the point after it.
     *
     * [startOn], when given, limits the first point to the Ways it accepts - for carrying on from
     * where an earlier match left off.
     */
    fun match(points: List<LngLatAlt>, startOn: ((Way) -> Boolean)? = null): List<List<Pair<Way, Int>>> {
        val runs = mutableListOf<List<Pair<Way, Int>>>()

        // The Viterbi lattice: for each point that has candidates, its candidates, their scores
        // and which candidate of the previous point each came from
        val layers = mutableListOf<Pair<Int, List<Candidate>>>()
        val scores = mutableListOf<DoubleArray>()
        val back = mutableListOf<IntArray>()

        fun finishRun() {
            if (layers.isEmpty()) return
            runs.add(expand(layers, scores, back))
            layers.clear()
            scores.clear()
            back.clear()
        }

        for ((index, point) in points.withIndex()) {
            var candidates = candidatesFor(point)
            if (index == 0 && startOn != null) {
                candidates.filter { startOn(it.way) }.takeIf { it.isNotEmpty() }?.let { candidates = it }
            }
            // Nowhere on the network near this point - a GPS jump, or somewhere the map has no
            // path. It tells us nothing; the next point is joined to the one before.
            if (candidates.isEmpty()) continue

            if (layers.isEmpty()) {
                layers.add(index to candidates)
                scores.add(DoubleArray(candidates.size) { candidates[it].emission })
                back.add(IntArray(candidates.size) { -1 })
                continue
            }

            val (previousIndex, previous) = layers.last()
            val previousScores = scores.last()
            val straight = ruler.distance(points[previousIndex], point)
            val score = DoubleArray(candidates.size) { Double.NEGATIVE_INFINITY }
            val from = IntArray(candidates.size) { -1 }
            for ((b, candidate) in candidates.withIndex()) {
                for ((a, earlier) in previous.withIndex()) {
                    if (previousScores[a] == Double.NEGATIVE_INFINITY) continue
                    val route = routeDistance(earlier, candidate, straight) ?: continue
                    val total = previousScores[a] - abs(route - straight) / HINDSIGHT_BETA_METRES
                    if (total > score[b]) {
                        score[b] = total
                        from[b] = a
                    }
                }
                if (from[b] >= 0) score[b] += candidate.emission
            }

            if (score.all { it == Double.NEGATIVE_INFINITY }) {
                // Nothing joins this point to the last: settle what we have and start again here
                finishRun()
                layers.add(index to candidates)
                scores.add(DoubleArray(candidates.size) { candidates[it].emission })
                back.add(IntArray(candidates.size) { -1 })
                continue
            }
            layers.add(index to candidates)
            scores.add(score)
            back.add(from)
        }
        finishRun()
        return runs
    }

    /**
     * The best path through the lattice, as connected Ways: the candidates it chose, with the Ways
     * between them along the route the transition was scored on.
     */
    private fun expand(
        layers: List<Pair<Int, List<Candidate>>>,
        scores: List<DoubleArray>,
        back: List<IntArray>,
    ): List<Pair<Way, Int>> {
        val chosen = ArrayList<Pair<Int, Candidate>>(layers.size)
        var c = scores.last().indices.maxBy { scores.last()[it] }
        for (layer in layers.indices.reversed()) {
            chosen.add(layers[layer].first to layers[layer].second[c])
            c = back[layer][c]
            if (c < 0 && layer > 0) break
        }
        chosen.reverse()

        val result = mutableListOf<Pair<Way, Int>>()
        fun add(way: Way, pointIndex: Int) {
            if (result.lastOrNull()?.first !== way) result.add(way to pointIndex)
        }
        add(chosen.first().second.way, chosen.first().first)
        for (i in 1 until chosen.size) {
            val (_, a) = chosen[i - 1]
            val (pointIndex, b) = chosen[i]
            if (a.way !== b.way) {
                for (way in waysBetween(a, b)) add(way, pointIndex)
            }
            add(b.way, pointIndex)
        }
        return withoutExcursions(result)
    }

    /**
     * [chain] without the Ways it only went out along and back: entered and left by the same
     * Intersection. A track point just past a junction is about as near the first metre of a side
     * road as it is to the road it's on, and going out a metre and back costs almost nothing - so
     * the match makes spikes onto side Ways at junctions, which on a route would be a turn into
     * the side road and straight back out. A Way that is a loop, starting and ending at one
     * Intersection, is walked round rather than out and back, and stays.
     */
    private fun withoutExcursions(chain: List<Pair<Way, Int>>): List<Pair<Way, Int>> {
        val result = chain.toMutableList()
        var i = 1
        while (i < result.size - 1) {
            val way = result[i].first
            val entry = way.doesIntersect(result[i - 1].first).first
            val exit = way.doesIntersect(result[i + 1].first).first
            val loop = way.intersections[WayEnd.START.id] === way.intersections[WayEnd.END.id]
            if (entry != null && entry === exit && !loop) {
                result.removeAt(i)
                // Out and back along the same Way it came from leaves that Way twice running
                if (result[i - 1].first === result[i].first) result.removeAt(i)
                i = maxOf(1, i - 1)
                continue
            }
            i++
        }
        return result
    }

    private fun candidatesFor(point: LngLatAlt): List<Candidate> =
        tree.getNearestCollection(point, HINDSIGHT_SEARCH_METRES, HINDSIGHT_MAX_CANDIDATES, ruler)
            .features.mapNotNull { feature ->
                val way = feature as? Way ?: return@mapNotNull null
                val line = way.geometry as? LineString ?: return@mapNotNull null
                if (line.coordinates.size < 2) return@mapNotNull null
                val nearest = ruler.distanceToLineString(point, line)
                Candidate(way, distanceAlongLineString(line, nearest, ruler), nearest.distance)
            }

    /** How far it is along the candidate's Way to its [end]. */
    private fun Candidate.toEnd(end: WayEnd) = if (end == WayEnd.START) along else way.length - along

    /** Network distances from each end of [candidate]'s Way, searched no further than [limit]. */
    private fun distancesFrom(candidate: Candidate, limit: Double): Array<Map<Intersection, Double>?> {
        candidate.fromEnds?.let { return it }
        val result = arrayOfNulls<Map<Intersection, Double>>(2)
        for (end in listOf(WayEnd.START, WayEnd.END)) {
            val start = candidate.way.intersections[end.id] ?: continue
            val reached = mutableListOf<Intersection>()
            dijkstraOnWaysWithLoops(start, null, ruler, limit, reached)
            result[end.id] = reached.associateWith { it.dijkstraDistance }
        }
        candidate.fromEnds = result
        return result
    }

    /**
     * How far it is through the network from [a] to [b], or null if they aren't joined within
     * reach of [straight]. Along the Way itself when they're on the same one.
     */
    private fun routeDistance(a: Candidate, b: Candidate, straight: Double): Double? {
        if (a.way === b.way) return abs(b.along - a.along)
        val limit = straight + HINDSIGHT_DETOUR_METRES
        val fromA = distancesFrom(a, limit + a.way.length)
        var best: Double? = null
        for (endA in listOf(WayEnd.START, WayEnd.END)) {
            val distances = fromA[endA.id] ?: continue
            for (endB in listOf(WayEnd.START, WayEnd.END)) {
                val intersection = b.way.intersections[endB.id] ?: continue
                val through = distances[intersection] ?: continue
                val total = a.toEnd(endA) + through + b.toEnd(endB)
                if (best == null || total < best) best = total
            }
        }
        return best?.takeIf { it <= limit + a.way.length + b.way.length }
    }

    /** The Ways along the shortest route from [a]'s Way to [b]'s, not counting either of them. */
    private fun waysBetween(a: Candidate, b: Candidate): List<Way> {
        var best: Triple<Intersection, Intersection, Double>? = null
        val fromA = distancesFrom(a, Double.MAX_VALUE)
        for (endA in listOf(WayEnd.START, WayEnd.END)) {
            val distances = fromA[endA.id] ?: continue
            val start = a.way.intersections[endA.id] ?: continue
            for (endB in listOf(WayEnd.START, WayEnd.END)) {
                val intersection = b.way.intersections[endB.id] ?: continue
                val through = distances[intersection] ?: continue
                val total = a.toEnd(endA) + through + b.toEnd(endB)
                if (best == null || total < best.third) best = Triple(start, intersection, total)
            }
        }
        val (start, end) = best ?: return emptyList()
        if (start === end) return emptyList()
        dijkstraOnWaysWithLoops(start, end, ruler)
        return getPathWays(end).reversed().filter { it !== a.way && it !== b.way }
    }
}
