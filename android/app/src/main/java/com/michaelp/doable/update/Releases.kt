package com.michaelp.doable.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A published app version: its number, where its signed APK is, and the APK's SHA-256 if GitHub gives one. */
data class AppRelease(val version: String, val apkUrl: String, val sha256: String?)

object Releases {
    /** Where new versions are published: the latest GitHub release of the public repository. */
    const val LATEST_URL = "https://api.github.com/repos/michael-pocock/Do-able/releases/latest"
    private const val DOWNLOAD_PREFIX = "https://github.com/michael-pocock/Do-able/releases/download/"

    /** Reads a GitHub "latest release" answer; null when it has no APK from this repository. */
    fun parse(text: String): AppRelease? {
        val o = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val tag = o.str("tag_name") ?: return null
        val version = tag.removePrefix("v")
        if (parts(version) == null) return null
        val asset = o["assets"]?.let { runCatching { it.jsonArray }.getOrNull() }
            ?.map { it.jsonObject }
            ?.firstOrNull { it.str("name")?.endsWith(".apk") == true } ?: return null
        val url = asset.str("browser_download_url") ?: return null
        if (!url.startsWith(DOWNLOAD_PREFIX)) return null
        val sha = asset.str("digest")?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")
        return AppRelease(version, url, sha)
    }

    /** True when [latest] is a higher x.y.z version than [current]. */
    fun isNewer(latest: String, current: String): Boolean {
        val a = parts(latest) ?: return false
        val b = parts(current.substringBefore("-")) ?: return true
        for (i in 0 until 3) if (a[i] != b[i]) return a[i] > b[i]
        return false
    }

    private fun parts(version: String): List<Int>? =
        version.split(".").takeIf { it.size == 3 }?.map { it.toIntOrNull() ?: return null }

    private fun JsonObject.str(key: String) = runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()
}
