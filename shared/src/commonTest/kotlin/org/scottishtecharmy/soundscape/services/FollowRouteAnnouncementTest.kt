package org.scottishtecharmy.soundscape.services

import org.scottishtecharmy.soundscape.geoengine.mvttranslation.FollowedRoute
import kotlin.test.Test
import kotlin.test.assertEquals

/** Which announcement starting and stopping following a route makes - see followRouteAnnouncement. */
class FollowRouteAnnouncementTest {
    private val journey = FollowedRoute(-7, "Journey to Tesco")

    @Test
    fun followingAJourneyNobodyHasCheckedSaysSo() {
        assertEquals(
            FollowRouteAnnouncement.STARTED_UNCHECKED,
            followRouteAnnouncementKind(null, journey, FollowRouteChange(unchecked = true)),
        )
        assertEquals(FollowRouteAnnouncement.STARTED, followRouteAnnouncementKind(null, journey, FollowRouteChange()))
    }

    @Test
    fun stoppingAfterFollowingAJourneyAllTheWayOffersToMarkItChecked() {
        assertEquals(
            FollowRouteAnnouncement.STOPPED_OFFER_CHECK,
            followRouteAnnouncementKind(journey, null, FollowRouteChange(previousFollowedAllTheWay = true)),
        )
        assertEquals(FollowRouteAnnouncement.STOPPED, followRouteAnnouncementKind(journey, null, FollowRouteChange()))
    }
}
