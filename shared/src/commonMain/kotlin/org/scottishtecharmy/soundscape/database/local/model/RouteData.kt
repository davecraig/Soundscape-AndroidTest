package org.scottishtecharmy.soundscape.database.local.model

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Junction
import androidx.room.PrimaryKey
import androidx.room.Relation
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt

@Entity(
    tableName = "routes"
)
class RouteEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "route_id")
    val routeId: Long = 0,

    var name: String,
    val description: String,
    /**
     * Whether someone has checked that the path saved with this route - see RouteWayEntity - is
     * the one walked. Until it is, following the route warns that it hasn't been, and warns again
     * at each stretch where another path could nearly as well have been walked. Only a person can
     * say: from the route screen, on following it all the way, or as the sender of a route shared
     * already checked.
     */
    @ColumnInfo(defaultValue = "0")
    val checked: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RouteEntity) return false
        return (name == other.name) && (description == other.description)
    }
}

@Entity(
    tableName = "route_marker_cross_ref",
    primaryKeys = ["route_id", "marker_id"],
    indices = [
        Index(value = ["route_id"]),
        Index(value = ["marker_id"])
    ],
    foreignKeys = [
        ForeignKey(
            entity = RouteEntity::class,
            parentColumns = ["route_id"],
            childColumns = ["route_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = MarkerEntity::class,
            parentColumns = ["marker_id"],
            childColumns = ["marker_id"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class RouteMarkerCrossRef(
    @ColumnInfo(name = "route_id")
    val routeId: Long,
    @ColumnInfo(name = "marker_id")
    val markerId: Long,
    @ColumnInfo(name = "marker_order")
    val markerOrder: Int? = null
)

/**
 * One stretch of path walked on a route recorded from a journey: a map Way, as the tiles had it when
 * it was walked. Together they are what lets the route be followed afterwards like a walking route
 * relation - see PersonalRoutes.
 *
 * A relation lists whole OSM ways, but a Way is only the stretch of one between two junctions, so
 * [osmId] alone would claim the whole of a long path when only part of it was walked. [geometry]
 * is what decides which Ways are on the route; [osmId] only finds candidates quickly, and
 * [wayClass] and [wayName] let a stretch be recognised by geometry alone once an OSM edit has given
 * it a new id. See [encodeRouteWayGeometry] for the format of [geometry].
 *
 * No foreign key on [routeId]: editing a route re-inserts its row, and a cascade would take the path
 * with it. RouteDao.removeRouteAndItsWaypoints deletes these explicitly instead.
 */
@Entity(
    tableName = "route_ways",
    indices = [Index(value = ["route_id"])],
)
data class RouteWayEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "route_id")
    val routeId: Long,
    @ColumnInfo(name = "way_order")
    val wayOrder: Int,
    @ColumnInfo(name = "osm_id")
    val osmId: Long,
    @ColumnInfo(name = "way_class")
    val wayClass: String?,
    @ColumnInfo(name = "way_name")
    val wayName: String?,
    val geometry: String,
    /** Whether another path could nearly as well have been walked here - see HindsightMatcher.match. */
    @ColumnInfo(defaultValue = "0")
    val uncertain: Boolean = false,
)

/** "lng,lat;lng,lat;..." to a metre or so, which is all a path's position is ever known to. */
fun encodeRouteWayGeometry(coordinates: List<LngLatAlt>): String =
    coordinates.joinToString(";") { "${roundTo6(it.longitude)},${roundTo6(it.latitude)}" }

/** The inverse of [encodeRouteWayGeometry], skipping anything that doesn't parse. */
fun decodeRouteWayGeometry(geometry: String): List<LngLatAlt> =
    geometry.split(';').mapNotNull { pair ->
        val comma = pair.indexOf(',')
        if (comma < 0) return@mapNotNull null
        val longitude = pair.substring(0, comma).toDoubleOrNull() ?: return@mapNotNull null
        val latitude = pair.substring(comma + 1).toDoubleOrNull() ?: return@mapNotNull null
        LngLatAlt(longitude, latitude)
    }

private fun roundTo6(value: Double): Double = kotlin.math.round(value * 1e6) / 1e6

data class RouteWithMarkers(
    @Embedded
    val route: RouteEntity,

    @Relation(
        parentColumn = "route_id",
        entityColumn = "marker_id",
        associateBy = Junction(
            value = RouteMarkerCrossRef::class,
            parentColumn = "route_id",
            entityColumn = "marker_id"
        )
    )
    var markers: List<MarkerEntity>
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RouteWithMarkers) return false
        return (route == other.route) && (markers == other.markers)
    }
}
