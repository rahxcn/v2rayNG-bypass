package com.v2ray.ang

import com.v2ray.ang.handler.UpdateCheckerManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BypassFlavorDefaultsTest {

    @Test
    fun defaultAllowBypass_isTrueInBypassFlavor() {
        assertTrue(BuildConfig.ALLOW_BYPASS_DEFAULT)
        assertTrue(AppConfig.DEFAULT_VPN_ALLOW_BYPASS)
        assertTrue(AppConfig.DEFAULT_VPN_EXCLUDE_SYSTEM_UIDS)
    }

    @Test
    fun updateApiUrl_pointsToBypassForkReleases() {
        val expectedBase = System.getProperty("overrideBypassUpdateApiUrl")
            ?: "https://api.github.com/repos/rahxcn/v2rayNG-bypass/releases"
        assertEquals(expectedBase, BuildConfig.UPDATE_API_URL)
        assertEquals("$expectedBase/latest", UpdateCheckerManager.resolveUpdateApiUrl(includePreRelease = false))
        assertEquals(expectedBase, UpdateCheckerManager.resolveUpdateApiUrl(includePreRelease = true))
    }
}
