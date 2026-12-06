package com.v2ray.ang.handler

import com.v2ray.ang.BuildConfig
import com.v2ray.ang.dto.GitHubRelease
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class UpdateCheckerManagerTest {

    private val assets = listOf(
        GitHubRelease.Asset("v2rayNG_2.4.5_arm64-v8a.apk", "https://example.com/play-arm64.apk"),
        GitHubRelease.Asset("v2rayNG_2.4.5-fdroid_arm64-v8a.apk", "https://example.com/fdroid-arm64.apk"),
        GitHubRelease.Asset("v2rayNG_2.4.5-bypass_arm64-v8a.apk.sha256", "https://example.com/bypass-arm64.apk.sha256"),
        GitHubRelease.Asset("v2rayNG_2.4.5-bypass_arm64-v8a.apk", "https://example.com/bypass-arm64.apk"),
        GitHubRelease.Asset("v2rayNG_2.4.5_x86_64.apk", "https://example.com/play-x86_64.apk"),
        GitHubRelease.Asset("v2rayNG_2.4.5_x86.apk", "https://example.com/play-x86.apk")
    )

    @Test
    fun resolveUpdateApiUrl_usesBuildConfigUpdateApiUrl() {
        assertEquals(
            "${BuildConfig.UPDATE_API_URL}/latest",
            UpdateCheckerManager.resolveUpdateApiUrl(includePreRelease = false)
        )
        assertEquals(
            BuildConfig.UPDATE_API_URL,
            UpdateCheckerManager.resolveUpdateApiUrl(includePreRelease = true)
        )
    }

    @Test
    fun resolveUpdateApiUrl_supportsCustomBaseUrlOverride() {
        val customBase = "https://api.github.com/repos/example/custom-fork/releases"
        assertEquals(
            "$customBase/latest",
            UpdateCheckerManager.resolveUpdateApiUrl(includePreRelease = false, baseApiUrl = customBase)
        )
        assertEquals(
            customBase,
            UpdateCheckerManager.resolveUpdateApiUrl(includePreRelease = true, baseApiUrl = customBase)
        )
    }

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

    @Test
    fun selectDownloadUrl_rejectsNonHttpsDownloadUrl() {
        val insecureAssets = listOf(
            GitHubRelease.Asset("v2rayNG_2.4.5-bypass_arm64-v8a.apk", "http://example.com/bypass-arm64.apk")
        )

        assertThrows(IllegalStateException::class.java) {
            UpdateCheckerManager.selectDownloadUrl(insecureAssets, "arm64-v8a", "com.v2ray.ang.bypass")
        }
    }
}
