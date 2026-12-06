package com.v2ray.ang.handler

import com.v2ray.ang.dto.GitHubRelease
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class UpdateCheckerManagerTest {

    private val assets = listOf(
        GitHubRelease.Asset("v2rayNG_2.4.5_arm64-v8a.apk", "https://example.com/play-arm64.apk"),
        GitHubRelease.Asset("v2rayNG_2.4.5-fdroid_arm64-v8a.apk", "https://example.com/fdroid-arm64.apk"),
        GitHubRelease.Asset("v2rayNG_2.4.5-bypass_arm64-v8a.apk", "https://example.com/bypass-arm64.apk"),
        GitHubRelease.Asset("v2rayNG_2.4.5_x86_64.apk", "https://example.com/play-x86_64.apk"),
        GitHubRelease.Asset("v2rayNG_2.4.5_x86.apk", "https://example.com/play-x86.apk")
    )

    @Test
    fun selectDownloadUrl_matchesExactFlavorAndExactAbi() {
        assertEquals(
            "https://example.com/play-arm64.apk",
            UpdateCheckerManager.selectDownloadUrl(assets, "arm64-v8a", "com.v2ray.ang")
        )
        assertEquals(
            "https://example.com/fdroid-arm64.apk",
            UpdateCheckerManager.selectDownloadUrl(assets, "arm64-v8a", "com.v2ray.ang.fdroid")
        )
        assertEquals(
            "https://example.com/bypass-arm64.apk",
            UpdateCheckerManager.selectDownloadUrl(assets, "arm64-v8a", "com.v2ray.ang.bypass")
        )
        assertEquals(
            "https://example.com/play-x86.apk",
            UpdateCheckerManager.selectDownloadUrl(assets, "x86", "com.v2ray.ang")
        )
    }

    @Test
    fun selectDownloadUrl_doesNotOfferPlayStoreApkToBypassFlavor() {
        val upstreamOnly = assets.filterNot { it.name.contains("-bypass") }

        assertThrows(IllegalStateException::class.java) {
            UpdateCheckerManager.selectDownloadUrl(upstreamOnly, "arm64-v8a", "com.v2ray.ang.bypass")
        }
    }
}
