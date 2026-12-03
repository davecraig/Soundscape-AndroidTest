package org.scottishtecharmy.soundscape.geoengine.mvttranslation

/**
 * A walking or cycling route relation that a way belongs to - the West Highland Way, a waymarked
 * forest trail, a National Cycle Network route. planetiler-openmaptiles writes every one of them
 * onto the transportation ways as route_1_*, route_2_* ... (see its Transportation layer), best
 * known first: international, national, regional then local networks, walking before cycling.
 *
 * Mappers have moved route names off the ways and onto these relations, which is right for OSM but
 * left the paths themselves unnamed. All of a way's routes are kept, not just the one that names it,
 * because a track can carry five local trails at once and the user will be able to pick one to
 * follow.
 *
 * [type] is the relation's route tag (hiking, foot, walking, bicycle or mtb), [networkType] its
 * network:type, [role] the way's role in it (forward/backward on a one-way route), and
 * [rootId]/[rootName] the whole route when this relation is only a section of it - "West Highland
 * Way" for "West Highland Way (Milngavie to Drymen part 1)".
 *
 * A [personal] route isn't in OSM at all: it is one of the user's saved journeys, attached to the
 * Ways it was walked along when the grid is built (see PersonalRoutes). Its [id] is the negated
 * database id of the saved Route, so it can never be taken for a relation.
 */
data class OsmRoute(
    val id: Long,
    val type: String,
    val network: String? = null,
    val networkType: String? = null,
    val ref: String? = null,
    val name: String? = null,
    val colour: String? = null,
    val osmcSymbol: String? = null,
    val role: String? = null,
    val rootId: Long? = null,
    val rootName: String? = null,
    val personal: Boolean = false,
    /**
     * For a [personal] route: whether the way carrying it is on a stretch of the saved path that
     * another path could nearly as well have been walked instead of, on a route nobody has checked -
     * see PersonalRouteIndex.attach and UncertainStretchTracker.
     */
    val uncertain: Boolean = false,
) {
    /** What the route is called: the whole route rather than the section, then its ref. */
    val displayName: String?
        get() = rootName ?: name ?: ref

    val isWalking: Boolean
        get() = type in WALKING_ROUTE_TYPES

    /**
     * Which route a user following this one is on: the whole route rather than the section, so
     * that following the West Highland Way carries on from "Milngavie to Drymen part 1" into part 2.
     */
    val followKey: Long
        get() = rootId ?: id

    /** International, national or regional - a route that is signposted as a route in its own right. */
    val isMajor: Boolean
        get() = network in MAJOR_NETWORKS

    /**
     * One stretch of a numbered junction network - the Dutch and Belgian walking and cycling
     * networks, mapped as rwn/rcn like a regional route but with only the two junction numbers for
     * a ref ("V72-V74"). Something to follow from junction to junction, not a name for the path.
     */
    val isNodeNetworkStretch: Boolean
        get() = networkType == "node_network"

    companion object {
        private val WALKING_ROUTE_TYPES = setOf("hiking", "foot", "walking")
        private val MAJOR_NETWORKS = setOf("iwn", "nwn", "rwn", "icn", "ncn", "rcn")
    }
}

/**
 * Collects the route_N_* tags of one tile feature as they are read, and builds the [OsmRoute]s
 * from them once the feature's tags are done.
 */
class OsmRouteTags {
    private val routes = HashMap<Int, HashMap<String, Any?>>()

    fun clear() = routes.clear()

    /** Takes [key] if it is one of the route_N_* tags, returning whether it was. */
    fun offer(key: String, value: Any?): Boolean {
        if (!key.startsWith("route_")) return false
        val second = key.indexOf('_', 6)
        if (second < 0) return false
        val index = key.substring(6, second).toIntOrNull() ?: return false
        routes.getOrPut(index) { HashMap() }[key.substring(second + 1)] = value
        return true
    }

    fun build(): List<OsmRoute> {
        if (routes.isEmpty()) return emptyList()
        // In route_N order, which is the order the tiles rank them in
        return routes.keys.sorted().map { routes.getValue(it) }.mapNotNull { tags ->
            val id = tags["id"].asLong() ?: return@mapNotNull null
            OsmRoute(
                id = id,
                type = tags["type"]?.toString() ?: return@mapNotNull null,
                network = tags["network"]?.toString(),
                networkType = tags["network_type"]?.toString(),
                ref = tags["ref"]?.toString(),
                name = tags["name"]?.toString(),
                colour = tags["colour"]?.toString(),
                osmcSymbol = tags["osmc_symbol"]?.toString(),
                role = tags["role"]?.toString(),
                rootId = tags["root_id"].asLong(),
                rootName = tags["root_name"]?.toString(),
            )
        }
    }

    private fun Any?.asLong(): Long? = (this as? Number)?.toLong() ?: this?.toString()?.toLongOrNull()
}

/**
 * The name an otherwise unnamed way takes from its [routes], or null if none of them names it
 * clearly enough.
 *
 * Walking routes first; cycling routes only for a cycleway, as that is how a cycleway is known and
 * Soundscape is used on foot. Then an international, national or regional route - the best one,
 * which the tiles list first. A local route only names the way when it is the only one: five
 * waymarked trails share one forest track near Aberfoyle, and calling it after any one of them
 * would tell the user it is that trail and not the other four. A stretch of a junction network
 * never names the way: its "name" is only the two junction numbers it runs between. An OSM route the
 * user is following ([followedRoute], an [OsmRoute.followKey]) comes before all of these; a saved
 * journey never names a way.
 */
fun nameFromRoutes(routes: List<OsmRoute>, isCycleway: Boolean, followedRoute: Long? = null): String? {
    // The route the user has chosen to follow names every way it is on, whichever other routes
    // share it: that's the one they're keeping to. Not a saved journey, which names nothing even
    // when followed: it's what the user called their walk, not what anyone calls the path
    if (followedRoute != null)
        routes.firstOrNull { it.followKey == followedRoute && !it.personal }?.displayName?.let { return it }
    val named = routes.filterNot { it.isNodeNetworkStretch || it.personal }
    if (named.isEmpty()) return null
    val candidates = named.filter { it.isWalking }.ifEmpty {
        if (isCycleway) named else emptyList()
    }
    candidates.firstOrNull { it.isMajor }?.displayName?.let { return it }
    return candidates.singleOrNull()?.displayName
}

/**
 * The route the user has chosen to follow - see GridState.followedRoute. [key] is the
 * [OsmRoute.followKey] of the ways on it, [name] what it's called.
 */
data class FollowedRoute(val key: Long, val name: String)

/**
 * Set on the properties of a way whose name was taken from a route it is on rather than being its
 * own - see nameFromRoutes and PersonalRouteIndex.attach.
 */
const val NAME_FROM_ROUTE = "name-from-route"

/**
 * Whether this feature's name is a route's rather than its own: "West Highland Way" on every path
 * of the West Highland Way. Such a name says which route a path is on, but not which path it is, so
 * it can't be used to tell whether two ways are the same road - a path and the one that branches
 * off it can both be on the route. See TurnDetector.
 */
val MvtFeature.nameIsFromRoute: Boolean
    get() = properties?.get(NAME_FROM_ROUTE) == true
