package com.bellows.kestrel

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** One published release that this app can install: version, notes, APK url and size. */
data class UpdateInfo(val version: String, val notes: String, val apkUrl: String, val apkSizeBytes: Long)

/**
 * Talks to GitHub releases to find, describe and download app updates.
 * The install hand-off lives in MainActivity; this object only does logic, HTTP and files.
 */
object Updater {

    const val REPO = "bellows-studio/kestrel"
    private const val LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private const val USER_AGENT = "Kestrel"

    /** Strips a leading "v", splits on dots and compares each component numerically. */
    fun isNewer(remote: String, current: String): Boolean {
        fun parts(s: String): List<Int> = s.removePrefix("v").removePrefix("V")
            .split(".").map { it.toIntOrNull() ?: 0 }
        val a = parts(remote)
        val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** parses the /releases/latest JSON; null when it is not a usable update payload. */
    fun parseLatest(json: String): UpdateInfo? {
        return try {
            val root = JSONObject(json)
            if (root.has("draft") && root.optBoolean("draft") || root.optBoolean("prerelease")) return null
            val tag = root.getString("tag_name")
            val notes = root.optString("body", "")
            val assets = root.optJSONArray("assets") ?: return null
            var apkUrl: String? = null
            var apkSize = 0L
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name", "")
                val isApk = name.startsWith("Kestrel-") && name.endsWith("-arm64.apk")
                if (apkUrl == null && isApk) {
                    apkUrl = asset.getString("browser_download_url")
                    apkSize = asset.optLong("size", 0)
                }
            }
            if (apkUrl == null) { // fall back to any .apk asset
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    val name = asset.optString("name", "")
                    if (name.endsWith(".apk")) {
                        apkUrl = asset.getString("browser_download_url")
                        apkSize = asset.optLong("size", 0)
                        break
                    }
                }
            }
            val url = apkUrl ?: return null
            var version = tag.removePrefix("v").removePrefix("V")
            if (version.isBlank()) return null
            UpdateInfo(version, notes, url, apkSize)
        } catch (_: Exception) {
            null
        }
    }

    /** GETs the latest release; returns info only when it is actually newer than [currentVersion]. */
    fun checkForUpdate(currentVersion: String): UpdateInfo? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(LATEST_URL).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val info = parseLatest(body) ?: return null
            if (isNewer(info.version, currentVersion)) info else null
        } catch (_: IOException) {
            null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** Streams [url] into [target], reporting 0..100. Deletes a partial file on any failure. */
    fun download(target: File, url: String, onProgress: (Int) -> Unit): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "application/octet-stream")
            val total = conn.contentLengthLong
            if (total <= 0) throw IOException("no content length")
            var copied = 0L
            target.outputStream().use { out ->
                conn.inputStream.use { input ->
                    val buf = ByteArray(8192)
                    var lastPercent = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        copied += n
                        val percent = (copied * 100 / total).toInt().coerceIn(0, 100)
                        if (percent != lastPercent) {
                            lastPercent = percent
                            onProgress(percent)
                        }
                    }
                }
            }
            if (copied != total) throw IOException("short download")
            target.length() > 0
        } catch (_: Exception) {
            target.delete()
            false
        } finally {
            conn?.disconnect()
        }
    }
}