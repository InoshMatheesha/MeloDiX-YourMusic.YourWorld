package io.github.inoshmatheesha.melodix.core.data.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** A newer Melodix on GitHub. */
data class AppRelease(
    val version: String,
    /** The release notes, as plain text. */
    val notes: String,
    val apkUrl: String,
    val apkName: String,
    val sizeBytes: Long,
    val pageUrl: String,
    /** The notes as a short list of changes, for the Updates page (see [ReleaseHighlights]). */
    val changes: List<ReleaseChange> = emptyList(),
    /** When it came out, in ms since 1970 (0: unknown). */
    val publishedAtMs: Long = 0,
)

@Serializable
internal data class GhRelease(
    @SerialName("tag_name") val tag: String = "",
    val name: String? = null,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("html_url") val pageUrl: String = "",
    @SerialName("published_at") val publishedAt: String? = null,
    val assets: List<GhAsset> = emptyList(),
)

@Serializable
internal data class GhAsset(
    val name: String = "",
    @SerialName("browser_download_url") val url: String = "",
    val size: Long = 0,
)

/**
 * Reads the Melodix repo's GitHub Releases. Only releases with a Melodix APK count
 * (an asset named like "Melodix-3.0.1-universal.apk"); releases older than this app,
 * like the old app's 2.x ones, are never offered. The only call is to api.github.com, with no account and nothing about you.
 */
internal class GitHubReleases(
    private val client: OkHttpClient,
    private val base: HttpUrl = "https://api.github.com/".toHttpUrl(),
) {
    /** The newest release newer than [current], or null when [current] is the newest. */
    suspend fun newerThan(current: String): AppRelease? = withContext(Dispatchers.IO) {
        val url = base.newBuilder()
            .addPathSegments("repos/$REPO/releases")
            .addQueryParameter("per_page", "30")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Melodix-Android")
            .build()
        val text = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("GitHub said ${response.code}")
            response.body.string()
        }
        pick(JSON.decodeFromString<List<GhRelease>>(text), current)
    }

    companion object {
        const val REPO = "InoshMatheesha/MeloDiX-YourMusic.YourWorld"
        private val JSON = Json { ignoreUnknownKeys = true }

        /** The newest release with a Melodix APK that is newer than [current]. */
        internal fun pick(releases: List<GhRelease>, current: String): AppRelease? {
            val testBuild = Versions.isPreRelease(current)
            return releases.asSequence()
                .filter { !it.draft }
                .mapNotNull { release ->
                    val apk = pickApk(release.assets) ?: return@mapNotNull null
                    val version = Versions.clean(release.tag)
                    // Test builds are offered only to people on a test build.
                    if (!testBuild && (release.prerelease || Versions.isPreRelease(version))) return@mapNotNull null
                    AppRelease(
                        version = version,
                        notes = plainNotes(release.body.orEmpty()),
                        apkUrl = apk.url,
                        apkName = apk.name,
                        sizeBytes = apk.size,
                        pageUrl = release.pageUrl,
                        changes = ReleaseHighlights.from(release.body.orEmpty()),
                        publishedAtMs = epochMs(release.publishedAt),
                    )
                }
                .filter { Versions.isNewer(it.version, current) }
                .maxWithOrNull { a, b -> Versions.compare(a.version, b.version) }
        }

        /** GitHub's "2026-12-19T08:14:26Z", in ms since 1970 (0 when missing or unreadable). */
        internal fun epochMs(iso: String?): Long =
            iso?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L

        /** Whether a release file is a Melodix APK ("Melodix-3.0.1-universal.apk"). */
        internal fun isMelodixApk(name: String): Boolean =
            name.endsWith(".apk", ignoreCase = true) && name.startsWith("Melodix", ignoreCase = true)

        /**
         * The APK for this phone: the universal one first (this app has one APK for
         * every phone), then one made for this phone's CPU, then any Melodix APK.
         */
        internal fun pickApk(assets: List<GhAsset>, abi: String = deviceAbi()): GhAsset? {
            val apks = assets.filter { isMelodixApk(it.name) }
            return apks.firstOrNull { it.name.contains("universal", ignoreCase = true) }
                ?: apks.firstOrNull { abi.isNotEmpty() && it.name.contains(abi, ignoreCase = true) }
                ?: apks.firstOrNull()
        }

        private fun deviceAbi(): String = android.os.Build.SUPPORTED_ABIS?.firstOrNull().orEmpty()

        /** Release notes are Markdown; show them as calm plain text with bullets. */
        internal fun plainNotes(markdown: String): String = markdown
            .replace("\r\n", "\n")
            .lines()
            .joinToString("\n") { line ->
                val trimmed = line.trimStart()
                when {
                    trimmed.startsWith("#") -> trimmed.trimStart('#').trim()
                    trimmed.startsWith("- ") || trimmed.startsWith("* ") -> "• " + trimmed.substring(2).trim()
                    else -> line.trimEnd()
                }
            }
            .replace(Regex("""\*\*(.+?)\*\*"""), "$1")
            .replace(Regex("""`([^`]+)`"""), "$1")
            .replace(Regex("""\[([^\]]+)]\([^)]+\)"""), "$1")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
    }
}
