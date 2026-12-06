package com.v2ray.ang

import com.v2ray.ang.handler.UpdateCheckerManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class PlaystoreFlavorDefaultsTest {

    @Test
    fun defaultAllowBypass_isFalseInPlaystoreFlavor() {
        assertFalse(BuildConfig.ALLOW_BYPASS_DEFAULT)
        assertFalse(AppConfig.DEFAULT_VPN_ALLOW_BYPASS)
        assertFalse(AppConfig.DEFAULT_VPN_EXCLUDE_SYSTEM_UIDS)
    }

    @Test
    fun updateApiUrl_pointsToUpstreamReleases() {
        assertEquals(AppConfig.APP_API_URL, BuildConfig.UPDATE_API_URL)
        assertEquals(
            "${AppConfig.APP_API_URL}/latest",
            UpdateCheckerManager.resolveUpdateApiUrl(includePreRelease = false)
        )
    }
}
