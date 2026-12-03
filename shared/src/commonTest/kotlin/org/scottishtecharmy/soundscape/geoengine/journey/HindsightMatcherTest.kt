package org.scottishtecharmy.soundscape.geoengine.journey

import org.scottishtecharmy.soundscape.geoengine.mvttranslation.Intersection
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.Way
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.WayEnd
import org.scottishtecharmy.soundscape.geoengine.utils.FeatureTree
import org.scottishtecharmy.soundscape.geoengine.utils.detourWays
import org.scottishtecharmy.soundscape.geoengine.utils.rulers.CheapRuler
import org.scottishtecharmy.soundscape.geojsonparser.geojson.FeatureCollection
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LineString
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The hindsight match on a small hand-built network shaped like the bottom of Buchanan Street in
 * Milngavie, where WalkToTesco-samsung.gpx was matched live to Woodburn Way: a road and a footway
 * leave one junction a few degrees apart, the GPS runs between them nearer the road, and only the
 * footway leads on to the path the walk then goes down.
 */
class HindsightMatcherTest {

    private val origin = LngLatAlt(-4.3134, 55.9418)
    private val ruler = CheapRuler(origin.latitude)

    private fun at(east: Double, north: Double): LngLatAlt =
        ruler.destination(ruler.destination(origin, north, 0.0), east, 90.0)

    private fun node(east: Double, north: Double) = Intersection().apply { location = at(east, north) }

    private val ways = mutableListOf<Way>()

    private fun way(name: String, from: Intersection, to: Intersection, osmId: Long): Way {
        val way = Way().apply {
            this.name = name
            this.osmId = osmId
            featureValue = "footway"
            geometry = LineString(from.location.clone(), to.location.clone())
            length = ruler.distance(from.location, to.location)
            intersections[WayEnd.START.id] = from
            intersections[WayEnd.END.id] = to
        }
        from.members.add(way)
        to.members.add(way)
        ways.add(way)
        return way
    }

    private val north = node(0.0, 80.0)
    private val junction = node(0.0, 0.0)
    private val roadEnd = node(-130.0, -20.0)
    private val pathTop = node(-110.0, -40.0)
    private val pathBottom = node(-115.0, -150.0)

    private val buchananStreet = way("Buchanan Street", north, junction, 1)
    private val woodburnWay = way("Woodburn Way", junction, roadEnd, 2)
    private val footway = way("footway", junction, pathTop, 3)
    private val southPath = way("south path", pathTop, pathBottom, 4)
    // A side road off the junction, a few metres of which the track passes close to
    private val sideRoad = way("side road", junction, node(-8.0, 25.0), 5)

    private fun matcher() = HindsightMatcher(
        FeatureTree(FeatureCollection().apply { ways.forEach { addFeature(it) } }),
        ruler,
    )

    /** Down Buchanan Street to the junction, then [west] metres west between the road and the footway. */
    private fun track(west: Double, then: List<LngLatAlt> = emptyList()): List<LngLatAlt> {
        val points = mutableListOf<LngLatAlt>()
        for (n in 70 downTo 0 step 10) points.add(at(0.0, n.toDouble()))
        var x = 10.0
        while (x <= west) {
            // The road's line and the footway's at this distance west; the GPS a third of the way
            // from the road to the footway
            val road = -20.0 * x / 130.0
            val path = -40.0 * x / 110.0
            points.add(at(-x, road + (path - road) / 3))
            x += 10.0
        }
        return points + then
    }

    private fun names(points: List<LngLatAlt>) = matcher().match(points).map { run -> run.map { it.way.name } }

    @Test
    fun theFootwayIsWhatLeadsToWhereTheWalkWent() {
        val down = (50..150 step 10).map { at(-110.0 - it / 30.0, -it.toDouble()) }
        assertEquals(
            listOf(listOf("Buchanan Street", "footway", "south path")),
            names(track(100.0, down)),
        )
    }

    @Test
    fun withoutTheWalkOnTheRoadItsTheRoad() {
        val along = (110..130 step 10).map { at(-it.toDouble(), -20.0 * it / 130.0) }
        assertEquals(listOf(listOf("Buchanan Street", "Woodburn Way")), names(track(100.0, along)))
    }

    @Test
    fun aRouteBetweenPointsOnWaysNotNearAnyPointIsFilledIn() {
        // The track jumps from Buchanan Street straight to the south path: the footway between
        // them, near no point, is still part of the route
        val points = listOf(at(0.0, 60.0), at(0.0, 30.0), at(-112.0, -60.0), at(-113.0, -90.0))
        assertEquals(listOf(listOf("Buchanan Street", "footway", "south path")), names(points))
    }

    @Test
    fun aSpikeOntoASideRoadAtAJunctionIsNotPartOfTheRoute() {
        // A point a couple of metres onto the side road as the walk passes the junction
        val points = listOf(at(0.0, 40.0), at(0.0, 20.0), at(-1.5, 4.0), at(-20.0, -6.0), at(-40.0, -12.0))
        val route = names(points).single()
        assertEquals(false, "side road" in route, route.toString())
    }

    @Test
    fun pointsThatNothingJoinsSplitTheMatch() {
        // A point far from anything joined, then back: two runs, the first ending where the
        // second can't be reached from
        val island = Intersection().apply { location = at(400.0, 400.0) }
        way("island path", island, Intersection().apply { location = at(400.0, 450.0) }, 9)
        val points = listOf(at(0.0, 60.0), at(0.0, 40.0), at(400.0, 410.0), at(400.0, 430.0))
        assertEquals(listOf(listOf("Buchanan Street"), listOf("island path")), names(points))
    }

    @Test
    fun aRepairIsMadeFromWhatWasWalkedNotWhatTheGpsWasNearest() {
        // The walk round a lost stretch of a saved journey, as PersonalRouteRepair has it: the
        // track between the road and the footway, then down the path only the footway leads to
        val down = (50..150 step 10).map { at(-110.0 - it / 30.0, -it.toDouble()) }
        val walked = detourWays(
            track(100.0, down),
            FeatureTree(FeatureCollection().apply { ways.forEach { addFeature(it) } }),
            ruler,
        )
        assertEquals(listOf(1L, 3L, 4L), walked?.map { it.osmId })
    }

    @Test
    fun aDetourThatDoesntJoinUpRepairsNothing() {
        val island = Intersection().apply { location = at(400.0, 400.0) }
        way("island path", island, Intersection().apply { location = at(400.0, 450.0) }, 9)
        val points = listOf(at(0.0, 60.0), at(0.0, 40.0), at(400.0, 410.0), at(400.0, 430.0))
        assertEquals(
            null,
            detourWays(points, FeatureTree(FeatureCollection().apply { ways.forEach { addFeature(it) } }), ruler),
        )
    }

    // --- How certain the match is ---------------------------------------------------------

    private fun uncertainty(points: List<LngLatAlt>) =
        matcher().match(points).flatten().associate { it.way.name to it.uncertain }

    @Test
    fun theFootwayIsCertainWhenNothingElseLeadsWhereTheWalkWent() {
        // The GPS was nearer the road, but only the footway reaches the south path: no doubt
        val down = (50..150 step 10).map { at(-110.0 - it / 30.0, -it.toDouble()) }
        val certainty = uncertainty(track(100.0, down))
        assertEquals(false, certainty["footway"])
        assertEquals(false, certainty["south path"])
    }

    @Test
    fun twoParallelPathsToTheSamePlaceWithTheGpsBetweenThemAreUncertain() {
        // A second way from the junction to the top of the south path, running 10m beside the
        // footway: walked with the GPS halfway between, either could have been the one
        val corner = node(-55.0, -30.0)
        way("other footway", junction, corner, 5)
        way("other footway", corner, pathTop, 6)
        // South of the footway, towards the other one
        val between = (10..100 step 10).map { x ->
            val footway = -40.0 * x / 110.0
            at(-x.toDouble(), footway - 4.0)
        }
        val down = (50..150 step 10).map { at(-110.0 - it / 30.0, -it.toDouble()) }
        val chain = matcher().match(listOf(at(0.0, 30.0), at(0.0, 10.0)) + between + down).flatten()
        val walked = chain.first { it.way.name == "footway" || it.way.name == "other footway" }
        assertEquals(true, walked.uncertain, chain.map { "${it.way.name} ${it.uncertain}" }.toString())
        assertEquals(false, chain.last().uncertain)
    }

    @Test
    fun aLongWayNoPointWasNearIsUncertain() {
        // The track jumps from Buchanan Street to the south path: the footway between is filled in,
        // and over 40m long, so nobody saw it walked
        val points = listOf(at(0.0, 60.0), at(0.0, 30.0), at(-112.0, -60.0), at(-113.0, -90.0))
        assertEquals(true, uncertainty(points)["footway"])
    }

    /** A matcher over [extra] Ways alone, built with [way] like the rest. */
    private fun matcherOf(extra: List<Way>) = HindsightMatcher(
        FeatureTree(FeatureCollection().apply { extra.forEach { addFeature(it) } }),
        ruler,
    )

    @Test
    fun aShortCutWhereNoPathIsMappedMakesThePathsItWasForcedOntoUncertain() {
        // A V of paths, and the walk straight across its mouth where nothing is mapped - as between
        // waypoints 6 and 8 of mugdock-whw.gpx. The match has to go down one arm and up the other
        // and nothing else nearby could be an alternative, so only the detour says it's unsure.
        ways.clear()
        val east = node(80.0, 200.0)
        val left = node(0.0, 200.0)
        val apex = node(-30.0, 160.0)
        val right = node(-60.0, 200.0)
        val west = node(-160.0, 200.0)
        way("approach", east, left, 11)
        way("down", left, apex, 12)
        way("up", apex, right, 13)
        way("on", right, west, 14)
        val across = (70 downTo -150 step 10).map { at(it.toDouble(), 200.0) }
        val chain = matcherOf(ways.toList()).match(across).flatten()
        val certainty = chain.associate { it.way.name to it.uncertain }
        assertEquals(true, certainty["down"], chain.map { "${it.way.name} ${it.uncertain}" }.toString())
        assertEquals(true, certainty["up"])
        assertEquals(false, certainty["approach"])
        assertEquals(false, certainty["on"])
    }

    @Test
    fun wanderingOffThePathAndBackNearAnotherIsNotUncertain() {
        // Along a path, with a loop off it to the south and back - as at stretch 47 of
        // mugdock-whw.gpx - near a side path the walk never took further
        ways.clear()
        val east = node(150.0, 300.0)
        val junction = node(0.0, 300.0)
        val west = node(-150.0, 300.0)
        way("main east", east, junction, 21)
        way("main west", junction, west, 22)
        way("side path", junction, node(-60.0, 220.0), 23)
        val walk = (140 downTo 30 step 10).map { at(it.toDouble(), 300.0) } +
            listOf(at(20.0, 290.0), at(10.0, 280.0), at(0.0, 275.0), at(-10.0, 275.0), at(-15.0, 285.0), at(-15.0, 295.0)) +
            (-20 downTo -140 step 10).map { at(it.toDouble(), 300.0) }
        val chain = matcherOf(ways.toList()).match(walk).flatten()
        assertEquals(listOf("main east", "main west"), chain.map { it.way.name })
        assertTrue(chain.none { it.uncertain }, chain.map { "${it.way.name} ${it.uncertain}" }.toString())
    }

    @Test
    fun cuttingTheCornerOfASharpTurnIsNotUncertain() {
        // Up one road and back sharply down another from the same junction, as from Middleton Drive
        // into Campsie Drive: the GPS cuts the corner, so the route round it is three times the
        // straight line across it - but one road joins the other there, so there's nothing in doubt
        ways.clear()
        val start = node(0.0, 0.0)
        val corner = node(0.0, 100.0)
        val end = node(40.0, 30.0)
        way("up", start, corner, 31)
        way("back down", corner, end, 32)
        val legDirectionEast = 40.0 / ruler.distance(corner.location, end.location)
        val legDirectionNorth = -70.0 / ruler.distance(corner.location, end.location)
        val walk = (10..85 step 15).map { at(0.0, it.toDouble()) } +
            (20..80 step 15).map { at(legDirectionEast * it, 100.0 + legDirectionNorth * it) }
        val chain = matcherOf(ways.toList()).match(walk).flatten()
        assertEquals(listOf("up", "back down"), chain.map { it.way.name })
        assertTrue(chain.none { it.uncertain }, chain.map { "${it.way.name} ${it.uncertain}" }.toString())
    }

    @Test
    fun aPavementIsNotUncertainForTheRoadBesideIt() {
        // A road with its pavement 6m to the south, joined at both ends, and the walk along between
        // them nearer the pavement - as along Park Road. Either takes the user along the
        // same street, so the road is no alternative to the pavement.
        ways.clear()
        val west = node(-100.0, 0.0)
        val junction = node(0.0, 0.0)
        val roadEnd = node(150.0, 0.0)
        val pavementStart = node(0.0, -6.0)
        val pavementEnd = node(150.0, -6.0)
        way("approach", west, junction, 41)
        way("road", junction, roadEnd, 42).apply { featureValue = "tertiary" }
        way("crossing", junction, pavementStart, 43)
            .apply { properties = hashMapOf("footway" to "crossing") }
        way("pavement", pavementStart, pavementEnd, 44)
            .apply { properties = hashMapOf("footway" to "sidewalk") }
        way("link", pavementEnd, roadEnd, 45)
            .apply { properties = hashMapOf("footway" to "crossing") }
        val walk = (-90..-10 step 10).map { at(it.toDouble(), 0.0) } +
            (10..140 step 10).map { at(it.toDouble(), -4.5) }
        val chain = matcherOf(ways.toList()).match(walk).flatten()
        assertTrue("pavement" in chain.map { it.way.name }, chain.map { it.way.name }.toString())
        assertTrue(chain.none { it.uncertain }, chain.map { "${it.way.name} ${it.uncertain}" }.toString())
    }
}
