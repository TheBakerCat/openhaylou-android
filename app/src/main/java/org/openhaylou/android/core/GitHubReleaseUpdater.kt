/*
 * Copyright (c) 2026 Oleg Mishlanov
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.openhaylou.android.core

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import org.json.JSONObject
import org.openhaylou.android.domain.DeviceTelemetryState
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

enum class UpdateCheckInterval(
    val storageKey: String,
    val label: String,
    val minElapsedMs: Long?,
) {
    OnLaunch("on_launch", "On launch", 0L),
    Daily("daily", "Daily", 24L * 60L * 60L * 1000L),
    Weekly("weekly", "Weekly", 7L * 24L * 60L * 60L * 1000L),
    ManualOnly("manual_only", "Manual only", null),
    Off("off", "Off", null),
    ;

    companion object {
        fun fromStorageKey(raw: String?): UpdateCheckInterval =
            entries.firstOrNull { it.storageKey == raw } ?: Daily
    }
}

data class AppReleaseInfo(
    val tagName: String,
    val title: String,
    val releaseNotes: String,
    val publishedAt: String,
    val assetName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
)

data class FirmwareReleaseInfo(
    val tagName: String,
    val title: String,
    val releaseNotes: String,
    val publishedAt: String,
    val assetName: String,
    val downloadUrl: String,
    val sha256SumsUrl: String,
    val sizeBytes: Long,
)

enum class UpdateInstallTarget(val label: String) {
    AppOnly("App only"),
    FirmwareOnly("Firmware only"),
    Both("Firmware + App"),
}

data class UpdateAvailabilityState(
    val checkInterval: UpdateCheckInterval = UpdateCheckInterval.Daily,
    val isChecking: Boolean = false,
    val isInstalling: Boolean = false,
    val installStatus: String = "",
    val lastCheckedAtMs: Long = 0L,
    val lastError: String? = null,
    val appUpdate: AppReleaseInfo? = null,
    val firmwareUpdate: FirmwareReleaseInfo? = null,
    val dismissedPairKey: String = "",
) {
    val hasAnyUpdate: Boolean
        get() = appUpdate != null || firmwareUpdate != null

    val currentPairKey: String
        get() = "${appUpdate?.tagName.orEmpty()}|${firmwareUpdate?.tagName.orEmpty()}"

    val shouldShowBanner: Boolean
        get() = hasAnyUpdate && currentPairKey != dismissedPairKey
}

data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: String? = null,
) : Comparable<SemVer> {

    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        if (preRelease == null && other.preRelease == null) return 0
        if (preRelease == null) return 1 // Release > pre-release per SemVer 2.0.0
        if (other.preRelease == null) return -1
        return comparePreRelease(preRelease, other.preRelease)
    }

    private fun comparePreRelease(a: String, b: String): Int {
        val partsA = a.split('.')
        val partsB = b.split('.')
        val n = minOf(partsA.size, partsB.size)
        for (i in 0 until n) {
            val pa = partsA[i]
            val pb = partsB[i]
            val na = pa.toIntOrNull()
            val nb = pb.toIntOrNull()
            val cmp = when {
                na != null && nb != null -> na.compareTo(nb)
                na != null -> -1 // Numeric identifiers have lower precedence than non-numeric
                nb != null -> 1
                else -> pa.compareTo(pb)
            }
            if (cmp != 0) return cmp
        }
        return partsA.size.compareTo(partsB.size)
    }

    companion object {
        fun parse(raw: String?): SemVer? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim().removePrefix("v").removePrefix("V").substringBefore('+')
            if (trimmed.isEmpty()) return null
            val dashIdx = trimmed.indexOf('-')
            val corePart = if (dashIdx >= 0) trimmed.substring(0, dashIdx) else trimmed
            val prePart = if (dashIdx >= 0) trimmed.substring(dashIdx + 1).takeIf { it.isNotEmpty() } else null
            val nums = corePart.split('.')
            if (nums.isEmpty() || nums.size > 3) return null
            val major = nums.getOrNull(0)?.toIntOrNull() ?: return null
            val minor = nums.getOrNull(1)?.toIntOrNull() ?: 0
            val patch = nums.getOrNull(2)?.toIntOrNull() ?: 0
            if (major < 0 || minor < 0 || patch < 0) return null
            return SemVer(major, minor, patch, prePart)
        }
    }
}

class GitHubReleaseUpdater(
    private val fetchText: (String) -> String = ::httpGetText,
    private val fetchBytes: (String) -> ByteArray = ::httpGetBytes,
) {

    fun checkAppUpdate(currentVersionName: String): Result<AppReleaseInfo?> = runCatching {
        val current = SemVer.parse(currentVersionName)
            ?: return@runCatching null
        val json = JSONObject(fetchText(APP_RELEASE_URL))
        if (json.optBoolean("draft", false)) return@runCatching null
        val tagName = json.optString("tag_name").trim()
        val remote = SemVer.parse(tagName) ?: return@runCatching null
        if (remote <= current) return@runCatching null
        parseAppReleaseFromJson(json)
    }

    fun checkFirmwareUpdate(telemetry: DeviceTelemetryState): Result<FirmwareReleaseInfo?> = runCatching {
        val json = JSONObject(fetchText(FW_RELEASE_URL))
        if (json.optBoolean("draft", false)) return@runCatching null
        val tagName = json.optString("tag_name").trim()
        if (!isFirmwareUpdateAvailable(tagName, telemetry)) return@runCatching null
        parseFirmwareReleaseFromJson(json)
    }

    fun downloadAndVerifyFirmware(release: FirmwareReleaseInfo): Result<ByteArray> = runCatching {
        val sumsText = fetchText(release.sha256SumsUrl)
        val expectedHex = parseSha256Sums(sumsText, release.assetName)
            ?: throw SecurityException("SHA256SUMS.txt missing digest for ${release.assetName}")
        val bytes = fetchBytes(release.downloadUrl)
        if (!verifySha256(bytes, expectedHex)) {
            throw SecurityException("SHA-256 checksum mismatch for ${release.assetName}")
        }
        bytes
    }

    fun downloadApkToCache(context: Context, release: AppReleaseInfo): Result<File> = runCatching {
        val bytes = fetchBytes(release.downloadUrl)
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        updatesDir.listFiles()?.forEach { old ->
            if (old.isFile && old.name.endsWith(".apk", ignoreCase = true)) {
                old.delete()
            }
        }
        val safeName = release.assetName
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "openhaylou-update.apk" }
        val target = File(updatesDir, safeName)
        target.writeBytes(bytes)
        target
    }

    fun launchApkInstaller(context: Context, apkFile: File): Result<Unit> = runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    companion object {
        const val APP_RELEASE_URL =
            "https://api.github.com/repos/TheBakerCat/openhaylou-android/releases/latest"
        const val FW_RELEASE_URL =
            "https://api.github.com/repos/TheBakerCat/phon-fw/releases/latest"

        fun isFirmwareUpdateAvailable(
            remoteTag: String,
            telemetry: DeviceTelemetryState,
        ): Boolean {
            val remote = SemVer.parse(remoteTag) ?: return false
            return if (telemetry.phonHasBuildInfo) {
                val current = SemVer(
                    major = telemetry.phonBuildMajor,
                    minor = telemetry.phonBuildMinor,
                    patch = telemetry.phonBuildPatch,
                    preRelease = if (telemetry.phonBuildIsRelease) {
                        null
                    } else {
                        telemetry.phonBuildStr.ifBlank { "dev" }
                    },
                )
                remote > current
            } else {
                val current = SemVer.parse(telemetry.firmwareVersion) ?: return false
                remote > current
            }
        }

        fun parseAppReleaseFromJson(json: JSONObject): AppReleaseInfo? {
            val tag = json.optString("tag_name").trim()
            if (tag.isEmpty()) return null
            val assets = json.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name").trim()
                val url = asset.optString("browser_download_url").trim()
                if (name.endsWith(".apk", ignoreCase = true) && url.isNotEmpty()) {
                    return AppReleaseInfo(
                        tagName = tag,
                        title = json.optString("name").trim().ifEmpty { tag },
                        releaseNotes = json.optString("body").trim(),
                        publishedAt = json.optString("published_at").trim(),
                        assetName = name,
                        downloadUrl = url,
                        sizeBytes = asset.optLong("size", 0L),
                    )
                }
            }
            return null
        }

        fun parseFirmwareReleaseFromJson(json: JSONObject): FirmwareReleaseInfo? {
            val tag = json.optString("tag_name").trim()
            if (tag.isEmpty()) return null
            val assets = json.optJSONArray("assets") ?: return null
            var fwAssetName = ""
            var fwAssetUrl = ""
            var fwSize = 0L
            var sumsUrl = ""
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name").trim()
                val url = asset.optString("browser_download_url").trim()
                if (url.isEmpty()) continue
                if (name.equals("SHA256SUMS.txt", ignoreCase = true)) {
                    sumsUrl = url
                } else if (
                    name.startsWith("phon-s40-", ignoreCase = true) &&
                    name.endsWith(".phonota", ignoreCase = true) &&
                    fwAssetUrl.isEmpty()
                ) {
                    fwAssetName = name
                    fwAssetUrl = url
                    fwSize = asset.optLong("size", 0L)
                }
            }
            if (fwAssetUrl.isEmpty() || sumsUrl.isEmpty()) return null
            return FirmwareReleaseInfo(
                tagName = tag,
                title = json.optString("name").trim().ifEmpty { tag },
                releaseNotes = json.optString("body").trim(),
                publishedAt = json.optString("published_at").trim(),
                assetName = fwAssetName,
                downloadUrl = fwAssetUrl,
                sha256SumsUrl = sumsUrl,
                sizeBytes = fwSize,
            )
        }

        fun parseSha256Sums(text: String, targetFileName: String): String? {
            val hexRegex = Regex("^([0-9a-fA-F]{64})\\s+\\*?(.+)$")
            val bsdRegex = Regex("^SHA256\\s*\\((.+)\\)\\s*=\\s*([0-9a-fA-F]{64})$")
            val targetBase = targetFileName.substringAfterLast('/')
            for (rawLine in text.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith('#')) continue
                val stdMatch = hexRegex.matchEntire(line)
                if (stdMatch != null) {
                    val digest = stdMatch.groupValues[1].lowercase(Locale.US)
                    val entryFile = stdMatch.groupValues[2].trim().removePrefix("./").substringAfterLast('/')
                    if (entryFile == targetBase) {
                        return digest
                    }
                    continue
                }
                val bsdMatch = bsdRegex.matchEntire(line)
                if (bsdMatch != null) {
                    val entryFile = bsdMatch.groupValues[1].trim().removePrefix("./").substringAfterLast('/')
                    if (entryFile == targetBase) {
                        return bsdMatch.groupValues[2].lowercase(Locale.US)
                    }
                }
            }
            return null
        }

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xFF
                sb.append(HEX_CHARS[v ushr 4])
                sb.append(HEX_CHARS[v and 0x0F])
            }
            return sb.toString()
        }

        fun verifySha256(bytes: ByteArray, expectedHex: String): Boolean {
            val normalized = expectedHex.trim().lowercase(Locale.US)
            if (normalized.length != 64 || !normalized.all { it in '0'..'9' || it in 'a'..'f' }) {
                return false
            }
            return sha256Hex(bytes) == normalized
        }

        private val HEX_CHARS = "0123456789abcdef".toCharArray()

        private fun httpGetText(url: String): String =
            String(httpGetBytes(url), Charsets.UTF_8)

        private fun httpGetBytes(url: String): ByteArray {
            var currentUrl = url
            var redirects = 0
            while (true) {
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    requestMethod = "GET"
                    connectTimeout = 12_000
                    readTimeout = 45_000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "OpenHaylou-Android")
                }
                try {
                    val code = conn.responseCode
                    if (code in 300..399) {
                        val next = conn.getHeaderField("Location")
                            ?: throw IOException("Redirect without Location header ($code)")
                        if (++redirects > 5) throw IOException("Too many redirects")
                        currentUrl = next
                        continue
                    }
                    if (code !in 200..299) {
                        val err = conn.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
                        throw IOException("HTTP $code from GitHub${if (err.isNotBlank()) ": ${err.take(120)}" else ""}")
                    }
                    return conn.inputStream.use { it.readBytes() }
                } finally {
                    conn.disconnect()
                }
            }
        }
    }
}
