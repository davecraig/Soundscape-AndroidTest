package org.scottishtecharmy.soundscape.screens.markers_routes.screens.routedetailsscreen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FirstPage
import androidx.compose.material.icons.filled.LastPage
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.scottishtecharmy.soundscape.components.EnabledFunction
import org.scottishtecharmy.soundscape.components.LocationItem
import org.scottishtecharmy.soundscape.components.LocationItemDecoration
import org.scottishtecharmy.soundscape.database.local.model.MarkerEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteEntity
import org.scottishtecharmy.soundscape.database.local.model.RouteWithMarkers
import org.scottishtecharmy.soundscape.geoengine.journey.RoutePath
import org.scottishtecharmy.soundscape.geojsonparser.geojson.LngLatAlt
import org.scottishtecharmy.soundscape.preferences.PreferenceDefaults
import org.scottishtecharmy.soundscape.preferences.PreferenceKeys
import org.scottishtecharmy.soundscape.preferences.PreferencesProvider
import org.scottishtecharmy.soundscape.preferences.rememberBooleanPreference
import org.scottishtecharmy.soundscape.resources.Res
import org.scottishtecharmy.soundscape.resources.behavior_experiences_route_nav_title
import org.scottishtecharmy.soundscape.resources.menu_route_end_here
import org.scottishtecharmy.soundscape.resources.menu_route_start_here
import org.scottishtecharmy.soundscape.resources.route_detail_action_edit
import org.scottishtecharmy.soundscape.resources.route_detail_action_edit_hint
import org.scottishtecharmy.soundscape.resources.route_detail_action_end_here_hint
import org.scottishtecharmy.soundscape.resources.route_detail_action_share_hint
import org.scottishtecharmy.soundscape.resources.route_detail_action_start_here_hint
import org.scottishtecharmy.soundscape.resources.route_detail_action_start_route
import org.scottishtecharmy.soundscape.resources.route_detail_action_start_route_hint
import org.scottishtecharmy.soundscape.resources.route_detail_action_start_route_reverse
import org.scottishtecharmy.soundscape.resources.route_detail_action_start_route_reverse_hint
import org.scottishtecharmy.soundscape.resources.route_detail_action_stop_route
import org.scottishtecharmy.soundscape.resources.route_detail_action_stop_route_hint
import org.scottishtecharmy.soundscape.resources.route_detail_checked
import org.scottishtecharmy.soundscape.resources.route_detail_not_checked
import org.scottishtecharmy.soundscape.resources.route_detail_uncertain_stretches
import org.scottishtecharmy.soundscape.resources.route_detail_uncertain_stretches_no_map
import org.scottishtecharmy.soundscape.resources.route_not_found
import org.scottishtecharmy.soundscape.resources.share_title
import org.scottishtecharmy.soundscape.resources.waypoint_title
import org.scottishtecharmy.soundscape.screens.home.data.LocationDescription
import org.scottishtecharmy.soundscape.screens.home.home.FullScreenMapFab
import org.scottishtecharmy.soundscape.screens.home.home.rememberFullScreenableMap
import org.scottishtecharmy.soundscape.screens.markers_routes.components.CustomAppBar
import org.scottishtecharmy.soundscape.screens.markers_routes.components.IconWithTextButton
import org.scottishtecharmy.soundscape.ui.theme.smallPadding
import org.scottishtecharmy.soundscape.ui.theme.spacing

@Composable
fun SharedRouteDetailsScreen(
    routeName: String,
    routeDescription: String,
    waypoints: List<LocationDescription>,
    isRoutePlaying: Boolean,
    userLocation: LngLatAlt?,
    heading: Float,
    preferencesProvider: PreferencesProvider? = null,
    onNavigateUp: () -> Unit,
    onStartRoute: () -> Unit,
    onStartRouteInReverse: () -> Unit,
    onStopRoute: () -> Unit,
    onEditRoute: () -> Unit,
    // While it plays, make the route start or end where the user is standing - see trimRoute
    onStartRouteHere: (() -> Unit)? = null,
    // The path a saved journey was walked along and whether it's been checked - see RoutePath.
    // Null for a route made by hand, which has neither.
    routePath: RoutePath? = null,
    onCheckedChange: ((Boolean) -> Unit)? = null,
    onEndRouteHere: (() -> Unit)? = null,
    onShareRoute: (() -> Unit)? = null,
    /**
     * Opens the location details for a waypoint. The original iOS app allowed this too, though
     * it greyed out most of the actions there; a waypoint here is an ordinary marker, so its
     * details screen is fully functional. Null leaves the rows unclickable.
     */
    onSelectWaypoint: ((LocationDescription) -> Unit)? = null,
) {
    val showMap by rememberBooleanPreference(
        preferencesProvider,
        PreferenceKeys.SHOW_MAP,
        PreferenceDefaults.SHOW_MAP,
    )
    val routeWithMarkers = remember(waypoints, routeName, routeDescription) {
        RouteWithMarkers(
            route = RouteEntity(name = routeName, description = routeDescription),
            markers = waypoints.map { wp ->
                MarkerEntity(
                    name = wp.name,
                    longitude = wp.location.longitude,
                    latitude = wp.location.latitude,
                )
            }
        )
    }

    // Centre on the route's start, falling back to where we are if the route has no waypoints -
    // an empty LngLatAlt() would put the map out in the Atlantic at 0,0.
    val firstWaypoint = waypoints.firstOrNull()?.location ?: userLocation ?: LngLatAlt()
    val map = rememberFullScreenableMap(
        mapCenter = firstWaypoint,
        userLocation = userLocation,
        userSymbolRotation = heading,
        beaconLocation = null,
        routeData = routeWithMarkers,
        routePath = routePath?.stretches,
    )
    val fullscreenMap = map.fullscreen
    var mapInteracting by remember { mutableStateOf(false) }
    val contentScrollState = rememberScrollState()

    Scaffold(
        topBar = {
            CustomAppBar(
                title = stringResource(Res.string.behavior_experiences_route_nav_title),
                onNavigateUp = onNavigateUp,
            )
        },
        floatingActionButton = {
            if (showMap) FullScreenMapFab(fullscreenMap)
        }
    ) { innerPadding ->
        // Full screen is the same content with everything but the map left out - see
        // FullScreenableMap for why the map has to stay where it is.
        val fullscreen = fullscreenMap.value && showMap
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (waypoints.isEmpty() && routeName.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(stringResource(Res.string.route_not_found))
                }
            } else {
                Column(
                    modifier = if (fullscreen) {
                        Modifier.fillMaxSize()
                    } else {
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surface)
                            .smallPadding()
                            .verticalScroll(contentScrollState, enabled = !mapInteracting)
                    }
                ) {
                    // The Column's own padding is all the space it needs above it
                    if (!fullscreen) Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = spacing.small),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = routeName,
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (routeDescription.isNotEmpty()) {
                                Text(
                                    text = routeDescription,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            if (routePath != null) {
                                JourneyCheckedRow(routePath, onCheckedChange, showMap)
                            }
                        }
                    }
                    if (!fullscreen) Column(modifier = Modifier.smallPadding()) {
                        if (isRoutePlaying) {
                            IconWithTextButton(
                                modifier = Modifier.fillMaxWidth().testTag("routeDetailsStopButton"),
                                icon = Icons.Default.Stop,
                                textModifier = Modifier.padding(horizontal = spacing.extraSmall),
                                text = stringResource(Res.string.route_detail_action_stop_route),
                                talkbackHint = stringResource(Res.string.route_detail_action_stop_route_hint),
                                color = MaterialTheme.colorScheme.onSurface
                            ) {
                                onStopRoute()
                            }
                            if (onStartRouteHere != null) {
                                IconWithTextButton(
                                    modifier = Modifier.fillMaxWidth().testTag("routeDetailsStartHereButton"),
                                    icon = Icons.Default.FirstPage,
                                    textModifier = Modifier.padding(horizontal = spacing.extraSmall),
                                    text = stringResource(Res.string.menu_route_start_here),
                                    talkbackHint = stringResource(Res.string.route_detail_action_start_here_hint),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    // Says what came of it
                                    startsSpeech = true,
                                ) {
                                    onStartRouteHere()
                                }
                            }
                            if (onEndRouteHere != null) {
                                IconWithTextButton(
                                    modifier = Modifier.fillMaxWidth().testTag("routeDetailsEndHereButton"),
                                    icon = Icons.Default.LastPage,
                                    textModifier = Modifier.padding(horizontal = spacing.extraSmall),
                                    text = stringResource(Res.string.menu_route_end_here),
                                    talkbackHint = stringResource(Res.string.route_detail_action_end_here_hint),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    startsSpeech = true,
                                ) {
                                    onEndRouteHere()
                                }
                            }
                        } else {
                            IconWithTextButton(
                                modifier = Modifier.fillMaxWidth(),
                                buttonTestTag = "routeDetailsStartButton",
                                icon = Icons.Default.PlayArrow,
                                textModifier = Modifier.padding(horizontal = spacing.extraSmall),
                                talkbackHint = stringResource(Res.string.route_detail_action_start_route_hint),
                                text = stringResource(Res.string.route_detail_action_start_route),
                                color = MaterialTheme.colorScheme.onSurface,
                                // Speaks the first waypoint's beacon-set text and starts its beacon.
                                startsSpeech = true,
                            ) {
                                onStartRoute()
                            }
                            IconWithTextButton(
                                modifier = Modifier.fillMaxWidth(),
                                buttonTestTag = "routeDetailsStartReverseButton",
                                icon = Icons.Default.SwapVert,
                                textModifier = Modifier.padding(horizontal = spacing.extraSmall),
                                talkbackHint = stringResource(Res.string.route_detail_action_start_route_reverse_hint),
                                text = stringResource(Res.string.route_detail_action_start_route_reverse),
                                color = MaterialTheme.colorScheme.onSurface,
                                // Same, walking the waypoints in reverse.
                                startsSpeech = true,
                            ) {
                                onStartRouteInReverse()
                            }
                        }
                        IconWithTextButton(
                            modifier = Modifier.fillMaxWidth()
                                .defaultMinSize(minHeight = spacing.targetSize)
                                .testTag("routeDetailsEditButton"),
                            icon = Icons.Default.Edit,
                            textModifier = Modifier.padding(horizontal = spacing.extraSmall),
                            text = stringResource(Res.string.route_detail_action_edit),
                            talkbackHint = stringResource(Res.string.route_detail_action_edit_hint),
                            color = MaterialTheme.colorScheme.onSurface
                        ) {
                            onEditRoute()
                        }
                        if (onShareRoute != null) {
                            IconWithTextButton(
                                modifier = Modifier.fillMaxWidth().testTag("routeDetailsShareButton"),
                                icon = Icons.Default.Share,
                                textModifier = Modifier.padding(horizontal = spacing.extraSmall),
                                text = stringResource(Res.string.share_title),
                                talkbackHint = stringResource(Res.string.route_detail_action_share_hint),
                                color = MaterialTheme.colorScheme.onSurface
                            ) {
                                onShareRoute()
                            }
                        }
                    }
                    if (showMap) {
                        map.Content(
                            modifier = if (fullscreen) Modifier.fillMaxSize()
                            else Modifier.fillMaxWidth().weight(1f).smallPadding(),
                            onInteractionChanged = { mapInteracting = it },
                        )
                    }
                    if (!fullscreen) Spacer(modifier = Modifier.size(spacing.medium))

                    if (!fullscreen) LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(spacing.tiny),
                        modifier = Modifier.weight(2f)
                    ) {
                        itemsIndexed(waypoints) { index, waypoint ->
                            // Pass the waypoint itself rather than a copy: it carries the
                            // marker's databaseId, which the details screen needs to offer
                            // "Edit marker" rather than "Save as marker".
                            LocationItem(
                                item = waypoint,
                                decoration = LocationItemDecoration(
                                    location = false,
                                    index = index,
                                    indexDescription = stringResource(Res.string.waypoint_title),
                                    details = EnabledFunction(
                                        enabled = onSelectWaypoint != null,
                                        functionLocation = { onSelectWaypoint?.invoke(it) },
                                    ),
                                ),
                                userLocation = userLocation
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Whether a saved journey has been checked, and the switch to say so. Until it's on, one short line
 * under it says the path may not be the one walked, and how many stretches are uncertain - drawn
 * dashed on the map, when there is one, for someone checking it there. See RouteEntity.checked.
 */
@Composable
private fun JourneyCheckedRow(
    routePath: RoutePath,
    onCheckedChange: ((Boolean) -> Unit)?,
    showMap: Boolean,
) {
    val caveat = if (routePath.checked) null else buildString {
        append(stringResource(Res.string.route_detail_not_checked))
        if (routePath.uncertainStretches > 0) {
            append(". ")
            append(
                pluralStringResource(
                    // There's no map to see them dashed on when the user has turned it off
                    if (showMap) Res.plurals.route_detail_uncertain_stretches
                    else Res.plurals.route_detail_uncertain_stretches_no_map,
                    routePath.uncertainStretches,
                    routePath.uncertainStretches,
                )
            )
        }
    }
    val label: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier = modifier) {
            if (onCheckedChange != null) {
                Text(
                    text = stringResource(Res.string.route_detail_checked),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (caveat != null) {
                Text(
                    text = caveat,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    if (onCheckedChange == null) {
        label(Modifier.padding(top = spacing.extraSmall))
        return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("routeDetailsChecked")
            // The row is the control, for one touch target and one thing for a screen reader to
            // say - the caveat included
            .toggleable(
                value = routePath.checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = spacing.extraSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        label(Modifier.weight(1f).padding(end = spacing.small))
        Switch(checked = routePath.checked, onCheckedChange = null)
    }
}
