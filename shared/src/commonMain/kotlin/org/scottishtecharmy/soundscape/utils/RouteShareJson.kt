package org.scottishtecharmy.soundscape.utils

import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.scottishtecharmy.soundscape.database.local.model.RouteWayEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteWithMarkers

/**
 * Serializes a route into the JSON format used for cross-platform sharing
 * (matches the iOS Soundscape route export shape).
 *
 * Built via kotlinx.serialization's JSON DSL rather than raw string
 * templates so free-text fields (route/marker name, description, address)
 * are properly escaped - a `"` or `\` in one of those used to produce
 * invalid, unparseable JSON.
 */
/**
 * Keys Soundscape adds to each marker of a shared route, beyond what iOS Soundscape's format has.
 * A reader that doesn't know them ignores them; see MarkerEntity for what they carry.
 */
const val ROUTE_JSON_SOURCE = "source"
const val ROUTE_JSON_REVERSE_DIRECTION = "reverseDirection"

/**
 * Keys Soundscape adds to a shared route for a saved journey: the path it was walked along, so the
 * recipient can follow it too, and whether the sender had checked that path - see RouteWayEntity
 * and RouteEntity.checked. Each stretch of [ROUTE_JSON_PATH] carries the keys below it.
 */
const val ROUTE_JSON_PATH = "path"
const val ROUTE_JSON_CHECKED = "checked"
const val ROUTE_JSON_PATH_OSM_ID = "osmId"
const val ROUTE_JSON_PATH_CLASS = "class"
const val ROUTE_JSON_PATH_NAME = "name"
const val ROUTE_JSON_PATH_UNCERTAIN = "uncertain"
const val ROUTE_JSON_PATH_GEOMETRY = "geometry"

fun routeToShareJson(route: RouteWithMarkers, path: List<RouteWayEntity> = emptyList()): String {
    val json = buildJsonObject {
        put("name", route.route.name)
        put("id", route.route.routeId.toString())
        put("routeDescription", route.route.description)
        if (path.isNotEmpty()) {
            put(ROUTE_JSON_CHECKED, route.route.checked)
            putJsonArray(ROUTE_JSON_PATH) {
                for (way in path) {
                    addJsonObject {
                        // As a string, as the waypoints' ids are: an OSM id can be past what a
                        // JSON number reader keeps exactly
                        put(ROUTE_JSON_PATH_OSM_ID, way.osmId.toString())
                        way.wayClass?.let { put(ROUTE_JSON_PATH_CLASS, it) }
                        way.wayName?.let { put(ROUTE_JSON_PATH_NAME, it) }
                        put(ROUTE_JSON_PATH_UNCERTAIN, way.uncertain)
                        put(ROUTE_JSON_PATH_GEOMETRY, way.geometry)
                    }
                }
            }
        }
        putJsonArray("waypoints") {
            route.markers.forEachIndexed { index, marker ->
                addJsonObject {
                    putJsonObject("marker") {
                        put("nickname", marker.name)
                        putJsonObject("location") {
                            put("name", marker.name)
                            putJsonObject("coordinate") {
                                put("latitude", marker.latitude)
                                put("longitude", marker.longitude)
                            }
                        }
                        put("estimatedAddress", marker.fullAddress)
                        // Without these a shared journey arrives as thirty ordinary markers: listed
                        // among the recipient's own, announced whenever they pass one, each with
                        // "Turn left" for an address and no instruction in either direction.
                        marker.source?.let { put(ROUTE_JSON_SOURCE, it) }
                        marker.reverseDirection?.let { put(ROUTE_JSON_REVERSE_DIRECTION, it) }
                        put("id", marker.markerId.toString())
                    }
                    put("index", index)
                    put("markerId", marker.markerId.toString())
                }
            }
        }
    }
    return json.toString()
}
