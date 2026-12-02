package org.scottishtecharmy.soundscape.services

import org.jetbrains.compose.resources.getString
import org.scottishtecharmy.soundscape.geoengine.mvttranslation.FollowedRoute
import org.scottishtecharmy.soundscape.resources.Res
import org.scottishtecharmy.soundscape.resources.route_follow_started
import org.scottishtecharmy.soundscape.resources.route_follow_started_unchecked
import org.scottishtecharmy.soundscape.resources.route_follow_stopped
import org.scottishtecharmy.soundscape.resources.route_follow_stopped_offer_check

/**
 * What GeoEngine.followRoute found out about a change of route: whether the new one is a saved
 * journey nobody has checked, and whether the old one was a journey followed all the way - see
 * JourneyFollowProgress.
 */
data class FollowRouteChange(
    val unchecked: Boolean = false,
    val previousFollowedAllTheWay: Boolean = false,
)

/**
 * What to say when the route being followed changes from [previous] to [route] - "Following Loch
 * Ard Sculpture Trail", "Stopped following Loch Ard Sculpture Trail" - shared by the Android and
 * iOS services' followRoute.
 *
 * A saved journey nobody has checked is followed with a warning that its path may not be the one
 * walked. Stopping following one that was followed all the way says it can now be marked checked.
 */
suspend fun followRouteAnnouncement(
    previous: FollowedRoute?,
    route: FollowedRoute?,
    change: FollowRouteChange = FollowRouteChange(),
): String? = when (followRouteAnnouncementKind(previous, route, change)) {
    FollowRouteAnnouncement.STARTED_UNCHECKED -> getString(Res.string.route_follow_started_unchecked, route!!.name)
    FollowRouteAnnouncement.STARTED -> getString(Res.string.route_follow_started, route!!.name)
    FollowRouteAnnouncement.STOPPED_OFFER_CHECK -> getString(Res.string.route_follow_stopped_offer_check, previous!!.name)
    FollowRouteAnnouncement.STOPPED -> getString(Res.string.route_follow_stopped, previous!!.name)
    null -> null
}

/** Which of [followRouteAnnouncement]'s announcements to make. */
enum class FollowRouteAnnouncement { STARTED, STARTED_UNCHECKED, STOPPED, STOPPED_OFFER_CHECK }

/** Which announcement a change of route from [previous] to [route] calls for, or none. */
fun followRouteAnnouncementKind(
    previous: FollowedRoute?,
    route: FollowedRoute?,
    change: FollowRouteChange,
): FollowRouteAnnouncement? = when {
    route != null && change.unchecked -> FollowRouteAnnouncement.STARTED_UNCHECKED
    route != null -> FollowRouteAnnouncement.STARTED
    previous != null && change.previousFollowedAllTheWay -> FollowRouteAnnouncement.STOPPED_OFFER_CHECK
    previous != null -> FollowRouteAnnouncement.STOPPED
    else -> null
}
