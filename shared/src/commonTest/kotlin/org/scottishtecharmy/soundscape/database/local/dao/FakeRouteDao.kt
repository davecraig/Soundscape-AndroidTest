package org.scottishtecharmy.soundscape.database.local.dao

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.scottishtecharmy.soundscape.database.local.model.MarkerEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteMarkerCrossRef
import org.scottishtecharmy.soundscape.database.local.model.RouteWayEntity

/**
 * In-memory [RouteDao] for tests that need a database without having one. Shared by the advanced
 * settings tests and the archive round-trip tests, which both drive whole libraries through it.
 */
internal class FakeRouteDao : RouteDao {
    private var nextMarkerId = 1L
    private var nextRouteId = 1L

    val markersFlow = MutableStateFlow<List<MarkerEntity>>(emptyList())
    val routesFlow = MutableStateFlow<List<RouteEntity>>(emptyList())
    val crossRefs = mutableListOf<RouteMarkerCrossRef>()
    val routeWaysFlow = MutableStateFlow<List<RouteWayEntity>>(emptyList())
    private var nextRouteWayId = 1L

    override suspend fun insertMarker(marker: MarkerEntity): Long {
        val id = if (marker.markerId != 0L) marker.markerId else nextMarkerId++
        val stored = MarkerEntity(
            id, marker.name, marker.longitude, marker.latitude, marker.fullAddress,
            marker.source, marker.reverseDirection,
        )
        markersFlow.value = markersFlow.value.filterNot { it.markerId == id } + stored
        return id
    }

    override suspend fun updateMarker(marker: MarkerEntity) {
        markersFlow.value = markersFlow.value.map { if (it.markerId == marker.markerId) marker else it }
    }

    override suspend fun getMarkerById(markerId: Long): MarkerEntity? =
        markersFlow.value.find { it.markerId == markerId }

    override suspend fun getMarkerByLocation(longitude: Double, latitude: Double): MarkerEntity? =
        markersFlow.value.find {
            it.longitude == longitude && it.latitude == latitude && it.source == null
        }

    override suspend fun getAllMarkers(): List<MarkerEntity> = markersFlow.value

    override fun getAllMarkersFlow(): Flow<List<MarkerEntity>> = markersFlow

    override suspend fun getUserMarkers(): List<MarkerEntity> =
        markersFlow.value.filter { it.source == null }

    override fun getUserMarkersFlow(): Flow<List<MarkerEntity>> =
        markersFlow.map { markers -> markers.filter { it.source == null } }

    override suspend fun insertRoute(route: RouteEntity): Long {
        val id = if (route.routeId != 0L) route.routeId else nextRouteId++
        val stored = RouteEntity(id, route.name, route.description, route.checked)
        // Room's REPLACE is a delete and an insert, and the delete cascades: replacing a route
        // takes its cross references with it. Editing a route relies on that.
        if (routesFlow.value.any { it.routeId == id }) crossRefs.removeAll { it.routeId == id }
        routesFlow.value = routesFlow.value.filterNot { it.routeId == id } + stored
        return id
    }

    override suspend fun addMarkerToRoute(crossRef: RouteMarkerCrossRef) {
        // (route, marker) is the primary key, and the insert is a REPLACE.
        crossRefs.removeAll { it.routeId == crossRef.routeId && it.markerId == crossRef.markerId }
        crossRefs.add(crossRef)
    }

    override suspend fun removeMarkerFromRoute(routeId: Long, markerId: Long) {
        crossRefs.removeAll { it.routeId == routeId && it.markerId == markerId }
    }

    override suspend fun removeMarkersForRoute(routeId: Long) {
        crossRefs.removeAll { it.routeId == routeId }
    }

    override suspend fun getAllRoutes(): List<RouteEntity> = routesFlow.value

    override suspend fun getRouteById(routeId: Long): RouteEntity? =
        routesFlow.value.find { it.routeId == routeId }

    override suspend fun getMarkerCrossReference(routeId: Long): List<RouteMarkerCrossRef> =
        crossRefs.filter { it.routeId == routeId }

    override fun getAllRoutesFlow(): Flow<List<RouteEntity>> = routesFlow

    override suspend fun removeRoute(routeId: Long) {
        routesFlow.value = routesFlow.value.filterNot { it.routeId == routeId }
        crossRefs.removeAll { it.routeId == routeId }
    }

    override suspend fun setRouteChecked(routeId: Long, checked: Boolean) {
        val updated = routesFlow.value.map {
            if (it.routeId == routeId) RouteEntity(it.routeId, it.name, it.description, checked) else it
        }
        // RouteEntity.equals leaves `checked` out, so to a StateFlow the updated list equals the
        // old one and the assignment would be dropped as no change. Room has no such trouble.
        routesFlow.value = emptyList()
        routesFlow.value = updated
    }

    override suspend fun insertRouteWays(ways: List<RouteWayEntity>) {
        routeWaysFlow.value = routeWaysFlow.value + ways.map { it.copy(id = nextRouteWayId++) }
    }

    override suspend fun deleteRouteWays(routeId: Long) {
        routeWaysFlow.value = routeWaysFlow.value.filterNot { it.routeId == routeId }
    }

    override suspend fun deleteAllRouteWays() {
        routeWaysFlow.value = emptyList()
    }

    override fun getAllRouteWaysFlow(): Flow<List<RouteWayEntity>> = routeWaysFlow.map { ways ->
        ways.sortedWith(compareBy({ it.routeId }, { it.wayOrder }))
    }

    override suspend fun deleteOrphanedJourneyMarkers() {
        val inUse = crossRefs.map { it.markerId }.toSet()
        markersFlow.value = markersFlow.value.filter { it.source == null || it.markerId in inUse }
    }

    override suspend fun removeMarker(markerId: Long) {
        markersFlow.value = markersFlow.value.filterNot { it.markerId == markerId }
    }

    override suspend fun deleteAllRouteMarkerCrossRefs() {
        crossRefs.clear()
    }

    override suspend fun deleteAllMarkers() {
        markersFlow.value = emptyList()
    }

    override suspend fun deleteAllRoutes() {
        routesFlow.value = emptyList()
    }
}
