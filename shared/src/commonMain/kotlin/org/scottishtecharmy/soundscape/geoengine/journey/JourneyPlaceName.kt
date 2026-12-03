package org.scottishtecharmy.soundscape.geoengine.journey

import org.scottishtecharmy.soundscape.geoengine.GridState
import org.scottishtecharmy.soundscape.geoengine.TreeId
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.MvtFeature
import org.scottishtecharmy.soundscape.geoengine.utils.getDistanceToFeature
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import org.scottishtecharmy.soundscape.geojsonparser.geojson.MultiPolygon
import org.scottishtecharmy.soundscape.geojsonparser.geojson.Polygon

/** How near a station a journey can start or end and be named after it. */
const val JOURNEY_STATION_NAME_METRES = 40.0

/**
 * What to call a place a journey starts or ends at, when the map has something better than an
 * address for it: the station it's at, or the named building or area it's inside - "Glasgow Queen
 * Street" rather than "10 West George Street". Null when there's nothing, and the geocoder's address
 * is used instead. Must be called within the grid's treeContext, and only for a location within it:
 * outside it there's nothing to find, and a near miss at the edge would be no better.
 *
 * Only what the point is inside, apart from stations: a journey ending on the pavement of a street
 * with a campus on one side and a college on the other is nearer to whichever the GPS happened to
 * favour, and naming the wrong one is worse than giving the address. A station is the exception
 * because people arrive at its entrances, outside it, and a GPS fix rarely puts them inside.
 */
fun journeyPlaceName(grid: GridState, location: LngLatAlt): String? {
    val station = grid.getFeatureTree(TreeId.TRANSIT_STOPS)
        .getNearestCollection(location, JOURNEY_STATION_NAME_METRES, 20, grid.ruler)
        .mapNotNull { it as? MvtFeature }
        // Bus stops are highway=bus_stop, and a stop on the street isn't where anyone was going
        .filter { !it.name.isNullOrBlank() && it.featureType != "highway" }
        .minByOrNull { getDistanceToFeature(location, it, grid.ruler).distance }
    if (station != null) return station.name

    // The most particular of what it's inside: a building on a campus, not the campus
    return grid.getFeatureTree(TreeId.POIS).getContainingPolygons(location)
        .mapNotNull { it as? MvtFeature }
        .filter { !it.name.isNullOrBlank() }
        .minByOrNull { it.boundingArea() }
        ?.name
}

/** The area of the feature's bounding box, in square degrees - only for comparing two features. */
private fun MvtFeature.boundingArea(): Double {
    val points = when (val geometry = geometry) {
        is Polygon -> geometry.coordinates.flatten()
        is MultiPolygon -> geometry.coordinates.flatten().flatten()
        else -> return Double.MAX_VALUE
    }
    if (points.isEmpty()) return Double.MAX_VALUE
    return (points.maxOf { it.longitude } - points.minOf { it.longitude }) *
        (points.maxOf { it.latitude } - points.minOf { it.latitude })
}

/** How far from a journey's end a place can be and still be the one at the address found for it. */
const val JOURNEY_ADDRESS_PLACE_METRES = 30.0

/**
 * The named place at [address] - the geocoder's answer for [location] - when the map has one there:
 * "Bread Meats Bread" for "65 Saint Vincent Street". Only a place whose own house number and street
 * match the address counts, not just the nearest, as a city street has a dozen named places within
 * a few doors; and null when two differently named places share the address, as there's no telling
 * which. Must be called within the grid's treeContext.
 */
fun journeyAddressPlaceName(grid: GridState, location: LngLatAlt, address: String): String? {
    val addressWords = words(address)
    val names = grid.getFeatureTree(TreeId.POIS)
        .getNearestCollection(location, JOURNEY_ADDRESS_PLACE_METRES, 50, grid.ruler)
        .mapNotNull { it as? MvtFeature }
        .filter { place ->
            val name = place.name
            val number = place.housenumber
            val street = place.street
            !name.isNullOrBlank() && !number.isNullOrBlank() && !street.isNullOrBlank() &&
                words(number).let { it.isNotEmpty() && addressWords.containsAll(it) } &&
                isStreetIn(words(street), addressWords)
        }
        .mapNotNull { it.name }
        .distinct()
    return names.singleOrNull()
}

private fun words(text: String) =
    text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

/**
 * Whether [street]'s words appear in order among [address]'s, a word standing for a longer one it
 * abbreviates - "St Vincent Street" in "65 Saint Vincent Street".
 */
private fun isStreetIn(street: List<String>, address: List<String>): Boolean {
    if (street.isEmpty()) return false
    for (start in address.indices) {
        if (start + street.size > address.size) break
        if (street.indices.all { abbreviates(street[it], address[start + it]) }) return true
    }
    return false
}

/** "st" for "saint", "rd" for "road", "ave" for "avenue": the same first letter, then the rest in order. */
private fun abbreviates(short: String, long: String): Boolean {
    if (short == long) return true
    if (short.length >= long.length || short.first() != long.first()) return false
    var at = 0
    for (c in long) if (at < short.length && short[at] == c) at++
    return at == short.length
}
