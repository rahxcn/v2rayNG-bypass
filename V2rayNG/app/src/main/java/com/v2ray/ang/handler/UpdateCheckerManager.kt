package com.v2ray.ang.handler

import android.os.Build
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.dto.CheckUpdateResult
import com.v2ray.ang.dto.GitHubRelease
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.extension.concatUrl
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object UpdateCheckerManager {
    suspend fun checkForUpdate(includePreRelease: Boolean = false): CheckUpdateResult = withContext(Dispatchers.IO) {
        val url = resolveUpdateApiUrl(includePreRelease)

        val proxyUsername = SettingsManager.getSocksUsername()
        val proxyPassword = SettingsManager.getSocksPassword()

        var response = HttpUtil.getUrlContent(
            UrlContentRequest(
                url = url,
                timeout = 5000
            )
        )
        if (response.isNullOrEmpty()) {
            val httpPort = SettingsManager.getHttpPort()
            response = HttpUtil.getUrlContent(
                UrlContentRequest(
                    url = url,
                    timeout = 5000,
                    httpPort = httpPort,
                    proxyUsername = proxyUsername,
                    proxyPassword = proxyPassword
                )
            )
                ?: throw IllegalStateException("Failed to get response")
        }

        val latestRelease = if (includePreRelease) {
            JsonUtil.fromJsonSafe(response, Array<GitHubRelease>::class.java)
                ?.firstOrNull()
                ?: throw IllegalStateException("No pre-release found")
        } else {
            JsonUtil.fromJsonSafe(response, GitHubRelease::class.java)
        }
        if (latestRelease == null) {
            return@withContext CheckUpdateResult(hasUpdate = false)
        }

        val latestVersion = latestRelease.tagName.removePrefix("v")
        LogUtil.i(
            AppConfig.TAG,
            "Found new version: $latestVersion (current: ${BuildConfig.VERSION_NAME})"
        )

        return@withContext if (compareVersions(latestVersion, BuildConfig.VERSION_NAME) > 0) {
            val downloadUrl = getDownloadUrl(latestRelease, Build.SUPPORTED_ABIS[0])
            CheckUpdateResult(
                hasUpdate = true,
                latestVersion = latestVersion,
                releaseNotes = latestRelease.body,
                downloadUrl = downloadUrl,
                isPreRelease = latestRelease.prerelease
            )
        } else {
            CheckUpdateResult(hasUpdate = false)
        }
    }

    private fun compareVersions(version1: String, version2: String): Int {
        val v1 = version1.split(".")
        val v2 = version2.split(".")

        for (i in 0 until maxOf(v1.size, v2.size)) {
            val num1 = if (i < v1.size) v1[i].toInt() else 0
            val num2 = if (i < v2.size) v2[i].toInt() else 0
            if (num1 != num2) return num1 - num2
        }
        return 0
    }

    private fun getDownloadUrl(release: GitHubRelease, abi: String): String {
        return selectDownloadUrl(release.assets, abi, BuildConfig.APPLICATION_ID)
    }

    internal fun resolveUpdateApiUrl(
        includePreRelease: Boolean,
        baseApiUrl: String = BuildConfig.UPDATE_API_URL
    ): String {
        return if (includePreRelease) {
            baseApiUrl
        } else {
            baseApiUrl.concatUrl("latest")
        }
    }

    internal fun selectDownloadUrl(
        assets: List<GitHubRelease.Asset>,
        abi: String,
        applicationId: String
    ): String {
        val fDroid = "fdroid"
        val bypass = "bypass"
        val abiSuffix = "_$abi.apk"

        val assetsByAbi = assets.filter {
            it.name.endsWith(abiSuffix, ignoreCase = true)
        }

        val asset = when {
            applicationId.contains(fDroid, ignoreCase = true) ->
                assetsByAbi.firstOrNull { it.name.contains("-$fDroid", ignoreCase = true) }
            applicationId.contains(bypass, ignoreCase = true) ->
                assetsByAbi.firstOrNull { it.name.contains("-$bypass", ignoreCase = true) }
            else ->
                assetsByAbi.firstOrNull {
                    !it.name.contains("-$fDroid", ignoreCase = true) &&
                        !it.name.contains("-$bypass", ignoreCase = true)
                }
        }

        val downloadUrl = asset?.browserDownloadUrl
            ?: throw IllegalStateException("No compatible APK found")
        if (!downloadUrl.startsWith("https://", ignoreCase = true)) {
            throw IllegalStateException("Insecure download URL")
        }
        return downloadUrl
    }
}
