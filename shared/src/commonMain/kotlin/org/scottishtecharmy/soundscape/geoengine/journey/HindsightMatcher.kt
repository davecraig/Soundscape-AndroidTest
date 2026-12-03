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
 * How much less likely the best path through a track point has to make every alternative - another
 * Way, not on the path chosen - for the point to be certain. In the log-likelihood units the match
 * scores in: 3 is a path about twenty times less likely.
 */
const val HINDSIGHT_CERTAIN_MARGIN = 3.0

/**
 * An alternative this close along its Way to where that Way meets the matched path is at the same
 * junction, not on another path - see HindsightMatcher.margins.
 */
const val HINDSIGHT_ALTERNATIVE_CLEARANCE_METRES = 10.0

/**
 * How much further than the straight line between two track points the route the match took
 * between them can be before the Ways it went along are uncertain. A walk across somewhere the map
 * has no path - a short cut over grass, a path nobody has mapped - is forced onto the paths there
 * are, the long way round. Nothing else nearby may be an alternative, so only the detour says so.
 */
const val HINDSIGHT_UNCERTAIN_DETOUR_METRES = 20.0

/**
 * Two track points either side of one junction, each no further than this from it, turned a corner
 * there rather than detoured: GPS cuts corners, the more so the sharper the turn, and the route
 * round the corner is much longer than the straight line across it. Which Ways were walked isn't in
 * doubt - one joins the other there - so it says nothing about a path the map hasn't got.
 */
const val HINDSIGHT_CORNER_METRES = 25.0

/**
 * A pavement and the road it runs beside are not two ways to go: within this of each other, and
 * running the same way to within [HINDSIGHT_ALONGSIDE_DEGREES], the one isn't an alternative to the
 * other - see HindsightMatcher.margins. GPS can't tell them apart, and either takes the user along
 * the same street. Which of the two the match chose still goes into the path.
 */
const val HINDSIGHT_ALONGSIDE_METRES = 15.0
const val HINDSIGHT_ALONGSIDE_DEGREES = 30.0

/** A Way the match filled in, near no track point, longer than this is uncertain. */
const val HINDSIGHT_UNCERTAIN_FILL_METRES = 40.0

/** A Way whose track points are on average further from it than this is uncertain. */
const val HINDSIGHT_UNCERTAIN_DISTANCE_METRES = 20.0

/**
 * One Way of a matched path: [pointIndex] is the first track point matched to it, or for a Way
 * filled in between two points, the point after it. [uncertain] says another path could nearly as
 * well have been walked here - see HindsightMatcher.match.
 */
data class MatchedWay(val way: Way, val pointIndex: Int, val uncertain: Boolean = false)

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
    private class Candidate(
        val way: Way,
        val along: Double,
        val distance: Double,
        /** Where on [way] the track point is nearest, and the way the Way runs there. */
        val point: LngLatAlt,
        val heading: Double,
    ) {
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
     * Each also says whether it is uncertain - whether the user could nearly as well have walked
     * another way there, which is what someone following the path needs warning of. That's so when:
     * - at one of its track points the best path through some candidate on a Way the match didn't
     *   choose scores within [HINDSIGHT_CERTAIN_MARGIN] of the best path of all, found by running
     *   the Viterbi search backwards as well as forwards;
     * - it was filled in, near no track point, for more than [HINDSIGHT_UNCERTAIN_FILL_METRES];
     * - the route between two track points along it is more than
     *   [HINDSIGHT_UNCERTAIN_DETOUR_METRES] longer than the straight line - see that constant -
     *   unless they're either side of the corner of a junction ([HINDSIGHT_CORNER_METRES]);
     * - or it's longer than [HINDSIGHT_UNCERTAIN_FILL_METRES] and its track points are on average
     *   more than [HINDSIGHT_UNCERTAIN_DISTANCE_METRES] from it.
     *
     * [startOn], when given, limits the first point to the Ways it accepts - for carrying on from
     * where an earlier match left off.
     */
    fun match(points: List<LngLatAlt>, startOn: ((Way) -> Boolean)? = null): List<List<MatchedWay>> {
        val runs = mutableListOf<List<MatchedWay>>()

        // The Viterbi lattice: for each point that has candidates, its candidates, their scores
        // and which candidate of the previous point each came from
        val layers = mutableListOf<Pair<Int, List<Candidate>>>()
        val scores = mutableListOf<DoubleArray>()
        val back = mutableListOf<IntArray>()
        // The straight-line distance from each layer's point to the one before - for scoring the
        // backward pass's transitions as the forward pass scored them
        val straights = mutableListOf<Double>()

        fun finishRun() {
            if (layers.isEmpty()) return
            runs.add(expand(layers, scores, back, straights))
            layers.clear()
            scores.clear()
            back.clear()
            straights.clear()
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
                straights.add(0.0)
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
                straights.add(0.0)
                continue
            }
            layers.add(index to candidates)
            scores.add(score)
            back.add(from)
            straights.add(straight)
        }
        finishRun()
        return runs
    }

    /**
     * The best path through the lattice, as connected Ways: the candidates it chose, with the Ways
     * between them along the route the transition was scored on, and how certain each Way is.
     */
    private fun expand(
        layers: List<Pair<Int, List<Candidate>>>,
        scores: List<DoubleArray>,
        back: List<IntArray>,
        straights: List<Double>,
    ): List<MatchedWay> {
        val chosen = ArrayList<Pair<Int, Candidate>>(layers.size)
        var c = scores.last().indices.maxBy { scores.last()[it] }
        for (layer in layers.indices.reversed()) {
            chosen.add(layers[layer].first to layers[layer].second[c])
            c = back[layer][c]
            if (c < 0 && layer > 0) break
        }
        chosen.reverse()

        val result = mutableListOf<MatchedWay>()
        // Whether each Way came from a candidate the match chose, rather than being filled in
        val matched = HashSet<Way>()
        fun add(way: Way, pointIndex: Int) {
            if (result.lastOrNull()?.way !== way) result.add(MatchedWay(way, pointIndex))
        }
        add(chosen.first().second.way, chosen.first().first)
        matched.add(chosen.first().second.way)
        for (i in 1 until chosen.size) {
            val (_, a) = chosen[i - 1]
            val (pointIndex, b) = chosen[i]
            val between = if (a.way !== b.way) waysBetween(a, b) else emptyList()
            for (way in between) add(way, pointIndex)
            add(b.way, pointIndex)
            matched.add(b.way)
        }
        val chain = withoutExcursions(result)
        val onPath = chain.map { it.way }.toSet()

        // The Ways along a route between two points much longer than the track between them. Only
        // points on the path count: one the match put on a Way it only went out along and back,
        // now left out, is a stray fix, and the route out to it and back is no detour of the walk's
        val detoured = HashSet<Way>()
        var previous = -1
        var walked = 0.0
        for (i in chosen.indices) {
            if (i > 0) walked += straights[i]
            val b = chosen[i].second
            if (b.way !in onPath) continue
            if (previous >= 0) {
                val a = chosen[previous].second
                val between = if (a.way !== b.way) waysBetween(a, b) else emptyList()
                val route = routeDistance(a, b, walked)
                if (route != null && route - walked > HINDSIGHT_UNCERTAIN_DETOUR_METRES &&
                    !(between.isEmpty() && isCorner(a, b))
                ) {
                    detoured.add(a.way)
                    detoured.add(b.way)
                    detoured.addAll(between)
                }
            }
            previous = i
            walked = 0.0
        }

        // How certain each Way is, from the points matched to it
        val margins = margins(layers, scores, back, straights, onPath, chosen.map { it.second })
        val pointsOn = HashMap<Way, MutableList<Pair<Double, Double>>>()
        for ((layer, entry) in chosen.withIndex()) {
            val candidate = entry.second
            pointsOn.getOrPut(candidate.way) { mutableListOf() }.add(margins[layer] to candidate.distance)
        }
        return chain.map { entry ->
            val points = pointsOn[entry.way]
            val uncertain = if (entry.way in detoured) {
                true
            } else if (points == null || entry.way !in matched) {
                entry.way.length > HINDSIGHT_UNCERTAIN_FILL_METRES
            } else {
                points.minOf { it.first } < HINDSIGHT_CERTAIN_MARGIN ||
                    // A Way no longer than a fill-in is what joins the Ways either side, however
                    // far from it the points that fell on it were
                    (entry.way.length > HINDSIGHT_UNCERTAIN_FILL_METRES &&
                        points.map { it.second }.average() > HINDSIGHT_UNCERTAIN_DISTANCE_METRES)
            }
            entry.copy(uncertain = uncertain)
        }
    }

    /**
     * For each layer, how much better the best path of all is than the best path through any
     * candidate on a Way not in [onPath] - infinite where there's no such candidate. A candidate
     * within [HINDSIGHT_ALTERNATIVE_CLEARANCE_METRES] of where its Way meets the path isn't an
     * alternative: a point at a junction is as near the first metres of every road leaving it as
     * the one walked, and that's one place, not a choice of path. Nor is one whose best path goes
     * out along its Way and back in by the same end: the track wandering off the path and coming
     * back to it - round a gate, to a viewpoint - passes near other paths without ever being a
     * choice of one. Nor is the road beside a pavement the path took, or the pavement beside a
     * road it took, at the point the path is on it ([chosen], by layer) - see
     * [HINDSIGHT_ALONGSIDE_METRES]. The forward scores give the best path up to each candidate; a backward pass,
     * scored the same way, gives the best from it to the end, and the two together the best whole
     * path through it.
     */
    private fun margins(
        layers: List<Pair<Int, List<Candidate>>>,
        forward: List<DoubleArray>,
        back: List<IntArray>,
        straights: List<Double>,
        onPath: Set<Way>,
        chosen: List<Candidate>,
    ): DoubleArray {
        val backward = Array(layers.size) { DoubleArray(layers[it].second.size) }
        // Which candidate of the next layer the best path from each candidate goes on to
        val ahead = Array(layers.size) { IntArray(layers[it].second.size) { -1 } }
        for (layer in layers.size - 2 downTo 0) {
            val here = layers[layer].second
            val next = layers[layer + 1].second
            for ((a, candidate) in here.withIndex()) {
                var best = Double.NEGATIVE_INFINITY
                for ((b, later) in next.withIndex()) {
                    if (backward[layer + 1][b] == Double.NEGATIVE_INFINITY) continue
                    val route = routeDistance(candidate, later, straights[layer + 1]) ?: continue
                    val total = -abs(route - straights[layer + 1]) / HINDSIGHT_BETA_METRES +
                        later.emission + backward[layer + 1][b]
                    if (total > best) {
                        best = total
                        ahead[layer][a] = b
                    }
                }
                backward[layer][a] = best
            }
        }
        val bestOfAll = forward.last().max()
        return DoubleArray(layers.size) { layer ->
            var bestElsewhere = Double.NEGATIVE_INFINITY
            for ((c, candidate) in layers[layer].second.withIndex()) {
                if (candidate.way in onPath || candidate.isAtPath(onPath)) continue
                if (chosen.getOrNull(layer)?.let { candidate.isAlongside(it) } == true) continue
                val through = forward[layer][c] + backward[layer][c]
                if (through <= bestElsewhere) continue
                if (isExcursion(layers, back, ahead, layer, c)) continue
                bestElsewhere = through
            }
            bestOfAll - bestElsewhere
        }
    }

    /**
     * [chain] without the Ways it only went out along and back: entered and left by the same
     * Intersection. A track point just past a junction is about as near the first metre of a side
     * road as it is to the road it's on, and going out a metre and back costs almost nothing - so
     * the match makes spikes onto side Ways at junctions, which on a route would be a turn into
     * the side road and straight back out. A Way that is a loop, starting and ending at one
     * Intersection, is walked round rather than out and back, and stays.
     */
    private fun withoutExcursions(chain: List<MatchedWay>): List<MatchedWay> {
        val result = chain.toMutableList()
        var i = 1
        while (i < result.size - 1) {
            val way = result[i].way
            val entry = way.doesIntersect(result[i - 1].way).first
            val exit = way.doesIntersect(result[i + 1].way).first
            val loop = way.intersections[WayEnd.START.id] === way.intersections[WayEnd.END.id]
            if (entry != null && entry === exit && !loop) {
                result.removeAt(i)
                // Out and back along the same Way it came from leaves that Way twice running
                if (result[i - 1].way === result[i].way) result.removeAt(i)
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
                Candidate(
                    way, distanceAlongLineString(line, nearest, ruler), nearest.distance,
                    nearest.point, nearest.heading,
                )
            }

    /**
     * Whether the best path through candidate [c] of [layer] goes into its Way and back out by the
     * same end - following the forward and backward pointers to the candidates either side on other
     * Ways, and asking which end of this one the route to and from each passes through.
     */
    private fun isExcursion(
        layers: List<Pair<Int, List<Candidate>>>,
        back: List<IntArray>,
        ahead: Array<IntArray>,
        layer: Int,
        c: Int,
    ): Boolean {
        val candidate = layers[layer].second[c]
        var before: Candidate? = null
        var l = layer
        var index = c
        while (l > 0) {
            index = back[l][index]
            l--
            if (index < 0) break
            val earlier = layers[l].second[index]
            if (earlier.way !== candidate.way) {
                before = earlier
                break
            }
        }
        var after: Candidate? = null
        l = layer
        index = c
        while (l < layers.size - 1) {
            index = ahead[l][index]
            l++
            if (index < 0) break
            val later = layers[l].second[index]
            if (later.way !== candidate.way) {
                after = later
                break
            }
        }
        if (before == null || after == null) return false
        val entry = bestEnds(before, candidate)?.second ?: return false
        val exit = bestEnds(candidate, after)?.first ?: return false
        return entry == exit
    }

    /**
     * Which end of [a]'s Way and which end of [b]'s the shortest route between them passes through,
     * or null if they aren't joined.
     */
    private fun bestEnds(a: Candidate, b: Candidate): Pair<WayEnd, WayEnd>? {
        val fromA = distancesFrom(a, Double.MAX_VALUE)
        var best: Triple<WayEnd, WayEnd, Double>? = null
        for (endA in listOf(WayEnd.START, WayEnd.END)) {
            val distances = fromA[endA.id] ?: continue
            for (endB in listOf(WayEnd.START, WayEnd.END)) {
                val intersection = b.way.intersections[endB.id] ?: continue
                val through = distances[intersection] ?: continue
                val total = a.toEnd(endA) + through + b.toEnd(endB)
                if (best == null || total < best.third) best = Triple(endA, endB, total)
            }
        }
        return best?.let { it.first to it.second }
    }

    /** Whether the candidate is within reach of where its Way meets a Way of [onPath]. */
    private fun Candidate.isAtPath(onPath: Set<Way>): Boolean =
        listOf(WayEnd.START, WayEnd.END).any { end ->
            val junction = way.intersections[end.id] ?: return@any false
            toEnd(end) < HINDSIGHT_ALTERNATIVE_CLEARANCE_METRES && junction.members.any { it in onPath }
        }

    /**
     * Whether this candidate and [other] are a pavement and the road it runs beside - see
     * [HINDSIGHT_ALONGSIDE_METRES].
     */
    private fun Candidate.isAlongside(other: Candidate): Boolean {
        if (way.isSidewalkOrCrossing() == other.way.isSidewalkOrCrossing()) return false
        if (ruler.distance(point, other.point) > HINDSIGHT_ALONGSIDE_METRES) return false
        // Either way along: a Way runs whichever way it was drawn
        val difference = abs(((heading - other.heading) % 180.0 + 180.0) % 180.0)
        return minOf(difference, 180.0 - difference) <= HINDSIGHT_ALONGSIDE_DEGREES
    }

    /**
     * Whether [a] and [b], on two Ways that meet, are each within [HINDSIGHT_CORNER_METRES] of
     * where they meet - see that constant.
     */
    private fun isCorner(a: Candidate, b: Candidate): Boolean {
        val junction = a.way.doesIntersect(b.way).first ?: return false
        fun toJunction(c: Candidate) = listOf(WayEnd.START, WayEnd.END)
            .filter { c.way.intersections[it.id] === junction }
            .minOfOrNull { c.toEnd(it) }
        val fromA = toJunction(a) ?: return false
        val fromB = toJunction(b) ?: return false
        return fromA <= HINDSIGHT_CORNER_METRES && fromB <= HINDSIGHT_CORNER_METRES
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
