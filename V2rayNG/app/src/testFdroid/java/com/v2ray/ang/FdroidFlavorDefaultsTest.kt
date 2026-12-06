package com.v2ray.ang

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class FdroidFlavorDefaultsTest {

    @Test
    fun defaultAllowBypass_isFalseInFdroidFlavor() {
        assertFalse(BuildConfig.ALLOW_BYPASS_DEFAULT)
        assertFalse(AppConfig.DEFAULT_VPN_ALLOW_BYPASS)
    }
}
