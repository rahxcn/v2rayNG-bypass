package com.v2ray.ang.service

import android.net.VpnService
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

class CoreVpnServiceAllowBypassTest {

    @Test
    fun applyAllowBypass_whenEnabled_callsBuilderAllowBypass() {
        val builder = mock<VpnService.Builder>()

        val applied = CoreVpnService.applyAllowBypass(builder, allowBypass = true)

        assertTrue(applied)
        verify(builder).allowBypass()
    }

    @Test
    fun applyAllowBypass_whenDisabled_doesNotCallBuilderAllowBypass() {
        val builder = mock<VpnService.Builder>()

        val applied = CoreVpnService.applyAllowBypass(builder, allowBypass = false)

        assertFalse(applied)
        verify(builder, never()).allowBypass()
    }
}
