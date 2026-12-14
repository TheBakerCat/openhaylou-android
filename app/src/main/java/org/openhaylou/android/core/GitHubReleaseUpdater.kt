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
import org.openhaylou.android.domain.FirmwareFlavor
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
        val root = parseReleaseObject(fetchText(APP_RELEASE_URL)) ?: return@runCatching null
        if (root.optBoolean("draft", false)) return@runCatching null
        val tagName = root.optString("tag_name").trim()
        val remote = SemVer.parse(tagName) ?: return@runCatching null
        if (remote <= current) return@runCatching null
        parseAppReleaseFromMap(root)
    }

    fun checkFirmwareUpdate(
        telemetry: DeviceTelemetryState,
        modelId: Int? = telemetry.phonModelId,
    ): Result<FirmwareReleaseInfo?> = runCatching {
        val boardSlug = resolvePhonOtaBoardSlug(telemetry, modelId)
            ?: return@runCatching null
        val root = parseReleaseObject(fetchText(FW_RELEASE_URL)) ?: return@runCatching null
        if (root.optBoolean("draft", false)) return@runCatching null
        val tagName = root.optString("tag_name").trim()
        if (!isFirmwareUpdateAvailable(tagName, telemetry)) return@runCatching null
        val release = parseFirmwareReleaseFromMap(root, boardSlug)
            ?: return@runCatching null
        val sumsText = fetchText(release.sha256SumsUrl)
        if (parseSha256Sums(sumsText, release.assetName) == null) {
            return@runCatching null
        }
        release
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
        const val PHON_MODEL_ID_S40 = 18

        private val GENERIC_BR28_NAME_REGEX =
            Regex("(^|[^a-z0-9])(generic[-_ ]?br28|phon[-_ ]?br28|br28)([^a-z0-9]|$)")
        private val S40_NAME_REGEX =
            Regex("(^|[^a-z0-9])(phon[-_ ]?)?s40([^a-z0-9]|$)")

        fun resolvePhonOtaBoardSlug(
            modelId: Int? = null,
            modelName: String? = null,
        ): String? {
            val normalizedName = modelName
                ?.trim()
                ?.lowercase(Locale.US)
                ?.replace('_', '-')
                ?.replace(Regex("\\s+"), "-")
                .orEmpty()
            if (normalizedName.isNotEmpty()) {
                return when {
                    GENERIC_BR28_NAME_REGEX.containsMatchIn(normalizedName) -> "generic-br28"
                    S40_NAME_REGEX.containsMatchIn(normalizedName) -> "s40"
                    else -> null
                }
            }
            return when (modelId) {
                PHON_MODEL_ID_S40 -> "s40"
                else -> null
            }
        }

        fun resolvePhonOtaBoardSlug(
            telemetry: DeviceTelemetryState,
            modelId: Int? = telemetry.phonModelId,
        ): String? {
            if (telemetry.firmwareFlavor != FirmwareFlavor.Phon) return null
            if (telemetry.phonModelName.isNotBlank()) {
                return resolvePhonOtaBoardSlug(modelId = modelId, modelName = telemetry.phonModelName)
            }
            val btSlug = telemetry.localBluetoothName
                .takeIf { it.isNotBlank() }
                ?.let { resolvePhonOtaBoardSlug(modelId = null, modelName = it) }
            return btSlug ?: resolvePhonOtaBoardSlug(modelId = modelId, modelName = null)
        }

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

        internal data class ReleaseAssetEntry(
            val name: String,
            val downloadUrl: String,
            val sizeBytes: Long,
        )

        fun parseAppReleaseFromJson(json: JSONObject): AppReleaseInfo? {
            val tag = json.optString("tag_name").trim()
            if (tag.isEmpty()) return null
            val assets = json.optJSONArray("assets") ?: return null
            val parsedAssets = buildList {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    add(
                        ReleaseAssetEntry(
                            name = asset.optString("name").trim(),
                            downloadUrl = asset.optString("browser_download_url").trim(),
                            sizeBytes = asset.optLong("size", 0L),
                        )
                    )
                }
            }
            return selectAppReleaseAsset(
                tag = tag,
                title = json.optString("name").trim().ifEmpty { tag },
                releaseNotes = json.optString("body").trim(),
                publishedAt = json.optString("published_at").trim(),
                assets = parsedAssets,
            )
        }

        fun parseFirmwareReleaseJson(
            rawJson: String,
            boardSlug: String?,
        ): FirmwareReleaseInfo? {
            val root = parseReleaseObject(rawJson) ?: return null
            return parseFirmwareReleaseFromMap(root, boardSlug)
        }

        fun parseFirmwareReleaseFromJson(
            json: JSONObject,
            boardSlug: String?,
        ): FirmwareReleaseInfo? {
            val tag = json.optString("tag_name").trim()
            if (tag.isEmpty()) return null
            val assets = json.optJSONArray("assets") ?: return null
            val parsedAssets = buildList {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    add(
                        ReleaseAssetEntry(
                            name = asset.optString("name").trim(),
                            downloadUrl = asset.optString("browser_download_url").trim(),
                            sizeBytes = asset.optLong("size", 0L),
                        )
                    )
                }
            }
            return selectFirmwareReleaseAsset(
                tag = tag,
                title = json.optString("name").trim().ifEmpty { tag },
                releaseNotes = json.optString("body").trim(),
                publishedAt = json.optString("published_at").trim(),
                assets = parsedAssets,
                boardSlug = boardSlug,
            )
        }

        private fun parseAppReleaseFromMap(root: Map<String, Any?>): AppReleaseInfo? {
            val tag = root.optString("tag_name").trim()
            if (tag.isEmpty()) return null
            val assets = root.optAssetEntries() ?: return null
            return selectAppReleaseAsset(
                tag = tag,
                title = root.optString("name").trim().ifEmpty { tag },
                releaseNotes = root.optString("body").trim(),
                publishedAt = root.optString("published_at").trim(),
                assets = assets,
            )
        }

        private fun parseFirmwareReleaseFromMap(
            root: Map<String, Any?>,
            boardSlug: String?,
        ): FirmwareReleaseInfo? {
            val tag = root.optString("tag_name").trim()
            if (tag.isEmpty()) return null
            val assets = root.optAssetEntries() ?: return null
            return selectFirmwareReleaseAsset(
                tag = tag,
                title = root.optString("name").trim().ifEmpty { tag },
                releaseNotes = root.optString("body").trim(),
                publishedAt = root.optString("published_at").trim(),
                assets = assets,
                boardSlug = boardSlug,
            )
        }

        private fun selectAppReleaseAsset(
            tag: String,
            title: String,
            releaseNotes: String,
            publishedAt: String,
            assets: List<ReleaseAssetEntry>,
        ): AppReleaseInfo? {
            for (asset in assets) {
                if (asset.name.endsWith(".apk", ignoreCase = true) && asset.downloadUrl.isNotEmpty()) {
                    return AppReleaseInfo(
                        tagName = tag,
                        title = title,
                        releaseNotes = releaseNotes,
                        publishedAt = publishedAt,
                        assetName = asset.name,
                        downloadUrl = asset.downloadUrl,
                        sizeBytes = asset.sizeBytes,
                    )
                }
            }
            return null
        }

        private fun selectFirmwareReleaseAsset(
            tag: String,
            title: String,
            releaseNotes: String,
            publishedAt: String,
            assets: List<ReleaseAssetEntry>,
            boardSlug: String?,
        ): FirmwareReleaseInfo? {
            val slug = boardSlug?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
                ?: return null
            val expectedPrefix = "phon-$slug-"
            var fwAssetName = ""
            var fwAssetUrl = ""
            var fwSize = 0L
            var sumsUrl = ""
            for (asset in assets) {
                if (asset.downloadUrl.isEmpty()) continue
                if (asset.name.equals("SHA256SUMS.txt", ignoreCase = true)) {
                    sumsUrl = asset.downloadUrl
                } else if (
                    asset.name.startsWith(expectedPrefix, ignoreCase = true) &&
                    asset.name.endsWith(".phonota", ignoreCase = true) &&
                    fwAssetUrl.isEmpty()
                ) {
                    fwAssetName = asset.name
                    fwAssetUrl = asset.downloadUrl
                    fwSize = asset.sizeBytes
                }
            }
            if (fwAssetUrl.isEmpty() || sumsUrl.isEmpty()) return null
            return FirmwareReleaseInfo(
                tagName = tag,
                title = title,
                releaseNotes = releaseNotes,
                publishedAt = publishedAt,
                assetName = fwAssetName,
                downloadUrl = fwAssetUrl,
                sha256SumsUrl = sumsUrl,
                sizeBytes = fwSize,
            )
        }

        @Suppress("UNCHECKED_CAST")
        private fun parseReleaseObject(raw: String): Map<String, Any?>? =
            runCatching { SimpleJsonParser(raw).parseValue() as? Map<String, Any?> }.getOrNull()

        private fun Map<String, Any?>.optString(key: String): String =
            (this[key] as? String).orEmpty()

        private fun Map<String, Any?>.optBoolean(key: String, default: Boolean): Boolean =
            (this[key] as? Boolean) ?: default

        @Suppress("UNCHECKED_CAST")
        private fun Map<String, Any?>.optAssetEntries(): List<ReleaseAssetEntry>? {
            val arr = this["assets"] as? List<*> ?: return null
            return arr.mapNotNull { entry ->
                val obj = entry as? Map<String, Any?> ?: return@mapNotNull null
                ReleaseAssetEntry(
                    name = obj.optString("name").trim(),
                    downloadUrl = obj.optString("browser_download_url").trim(),
                    sizeBytes = (obj["size"] as? Number)?.toLong() ?: 0L,
                )
            }
        }

        private class SimpleJsonParser(private val src: String) {
            private var pos = 0

            fun parseValue(): Any? {
                skipWs()
                if (pos >= src.length) throw IllegalArgumentException("Unexpected end of JSON")
                return when (val c = src[pos]) {
                    '{' -> parseObject()
                    '[' -> parseArray()
                    '"' -> parseString()
                    't' -> parseLiteral("true", true)
                    'f' -> parseLiteral("false", false)
                    'n' -> parseLiteral("null", null)
                    '-', in '0'..'9' -> parseNumber()
                    else -> throw IllegalArgumentException("Unexpected char '$c' at $pos")
                }
            }

            private fun parseObject(): Map<String, Any?> {
                pos++ // '{'
                val map = LinkedHashMap<String, Any?>()
                skipWs()
                if (pos < src.length && src[pos] == '}') {
                    pos++
                    return map
                }
                while (true) {
                    skipWs()
                    val key = parseString()
                    skipWs()
                    if (pos >= src.length || src[pos] != ':') {
                        throw IllegalArgumentException("Expected ':' at $pos")
                    }
                    pos++
                    map[key] = parseValue()
                    skipWs()
                    if (pos >= src.length) throw IllegalArgumentException("Unterminated object")
                    when (src[pos]) {
                        ',' -> pos++
                        '}' -> {
                            pos++
                            return map
                        }
                        else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                    }
                }
            }

            private fun parseArray(): List<Any?> {
                pos++ // '['
                val list = ArrayList<Any?>()
                skipWs()
                if (pos < src.length && src[pos] == ']') {
                    pos++
                    return list
                }
                while (true) {
                    list.add(parseValue())
                    skipWs()
                    if (pos >= src.length) throw IllegalArgumentException("Unterminated array")
                    when (src[pos]) {
                        ',' -> pos++
                        ']' -> {
                            pos++
                            return list
                        }
                        else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                    }
                }
            }

            private fun parseString(): String {
                if (pos >= src.length || src[pos] != '"') {
                    throw IllegalArgumentException("Expected '\"' at $pos")
                }
                pos++
                val sb = StringBuilder()
                while (pos < src.length) {
                    val c = src[pos++]
                    when (c) {
                        '"' -> return sb.toString()
                        '\\' -> {
                            if (pos >= src.length) throw IllegalArgumentException("Unterminated escape")
                            when (val esc = src[pos++]) {
                                '"', '\\', '/' -> sb.append(esc)
                                'b' -> sb.append('\b')
                                'f' -> sb.append('\u000C')
                                'n' -> sb.append('\n')
                                'r' -> sb.append('\r')
                                't' -> sb.append('\t')
                                'u' -> {
                                    if (pos + 4 > src.length) throw IllegalArgumentException("Invalid \\u escape")
                                    val code = src.substring(pos, pos + 4).toInt(16)
                                    sb.append(code.toChar())
                                    pos += 4
                                }
                                else -> throw IllegalArgumentException("Invalid escape '\\$esc'")
                            }
                        }
                        else -> sb.append(c)
                    }
                }
                throw IllegalArgumentException("Unterminated string")
            }

            private fun parseLiteral(literal: String, value: Any?): Any? {
                if (!src.startsWith(literal, pos)) {
                    throw IllegalArgumentException("Expected '$literal' at $pos")
                }
                pos += literal.length
                return value
            }

            private fun parseNumber(): Number {
                val start = pos
                if (src[pos] == '-') pos++
                while (pos < src.length && src[pos] in '0'..'9') pos++
                var isFloat = false
                if (pos < src.length && src[pos] == '.') {
                    isFloat = true
                    pos++
                    while (pos < src.length && src[pos] in '0'..'9') pos++
                }
                if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                    isFloat = true
                    pos++
                    if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                    while (pos < src.length && src[pos] in '0'..'9') pos++
                }
                val token = src.substring(start, pos)
                return if (isFloat) token.toDouble() else token.toLong()
            }

            private fun skipWs() {
                while (pos < src.length && src[pos] in charArrayOf(' ', '\t', '\n', '\r')) {
                    pos++
                }
            }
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
