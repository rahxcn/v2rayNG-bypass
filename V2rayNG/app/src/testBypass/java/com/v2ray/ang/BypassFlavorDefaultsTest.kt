package com.v2ray.ang

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BypassFlavorDefaultsTest {

    @Test
    fun defaultAllowBypass_isTrueInBypassFlavor() {
        assertTrue(BuildConfig.ALLOW_BYPASS_DEFAULT)
        assertTrue(AppConfig.DEFAULT_VPN_ALLOW_BYPASS)
    }
}
