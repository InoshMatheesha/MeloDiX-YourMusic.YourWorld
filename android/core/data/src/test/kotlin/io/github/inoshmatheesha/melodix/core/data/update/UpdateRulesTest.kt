package io.github.inoshmatheesha.melodix.core.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Version order, which GitHub release is offered, and how its notes read. */
class UpdateRulesTest {

    @Test
    fun versionsCompareNumberByNumber() {
        assertTrue(Versions.isNewer("3.0.1", "3.0.0"))
        assertTrue(Versions.isNewer("3.10.0", "3.9.9"))
        assertTrue(Versions.isNewer("v3.1", "3.0.9"))
        assertEquals(0, Versions.compare("3.0", "3.0.0"))
        assertFalse(Versions.isNewer("3.0.0", "3.0.0"))
    }

    @Test
    fun testBuildsComeBeforeTheRealRelease() {
        assertTrue(Versions.isNewer("3.0.0", "3.0.0-m7"))
        assertTrue(Versions.isNewer("3.0.0-m7", "3.0.0-m6"))
        // Labels count naturally: m10 is after m9.
        assertTrue(Versions.isNewer("3.0.0-m10", "3.0.0-m9"))
        assertTrue(Versions.isPreRelease("3.0.0-m6"))
        assertFalse(Versions.isPreRelease("3.0.0"))
    }

    @Test
    fun theDebugEndingIsIgnored() {
        assertEquals("3.0.0-m6", Versions.clean("3.0.0-m6-debug"))
        // Android releases have their own tags, apart from the desktop app's.
        assertEquals("3.0.0", Versions.clean("android-v3.0.0"))
        assertEquals("3.0.1", Versions.clean("v3.0.1"))
        assertEquals(0, Versions.compare("3.0.0-m6-debug", "3.0.0-m6"))
    }

    private fun release(tag: String, apk: String? = "Melodix-$tag-universal.apk", pre: Boolean = false, draft: Boolean = false) = GhRelease(
        tag = "v$tag",
        body = "## New\n- Thing",
        draft = draft,
        prerelease = pre,
        pageUrl = "https://github.com/x/$tag",
        assets = listOfNotNull(
            GhAsset("Melodix-$tag-Setup.exe", "https://dl/exe", 1),
            apk?.let { GhAsset(it, "https://dl/$it", 20_000_000) },
        ),
    )

    @Test
    fun onlyNewerReleasesWithAnApkAreOffered() {
        // The old app's releases (2.x) are older; a desktop-only release has no APK.
        val releases = listOf(release("2.1.13"), release("3.0.1"), release("3.0.2", apk = null))
        val picked = GitHubReleases.pick(releases, "3.0.0")
        assertEquals("3.0.1", picked?.version)
        assertEquals("Melodix-3.0.1-universal.apk", picked?.apkName)
        assertEquals("https://dl/Melodix-3.0.1-universal.apk", picked?.apkUrl)
        assertEquals(20_000_000L, picked?.sizeBytes)
    }

    @Test
    fun theNewestNewerReleaseWinsAndDraftsAreSkipped() {
        val releases = listOf(release("3.0.1"), release("3.0.3", draft = true), release("3.0.2"))
        assertEquals("3.0.2", GitHubReleases.pick(releases, "3.0.0")?.version)
        assertNull(GitHubReleases.pick(releases, "3.0.2"))
    }

    @Test
    fun testBuildsAreOnlyOfferedToTestBuilds() {
        val releases = listOf(release("3.0.0-m8", pre = true))
        assertNull(GitHubReleases.pick(releases, "2.9.0"))
        assertEquals("3.0.0-m8", GitHubReleases.pick(releases, "3.0.0-m7")?.version)
        // Someone on a test build also gets the real release.
        assertEquals("3.0.0", GitHubReleases.pick(listOf(release("3.0.0")), "3.0.0-m7")?.version)
    }

    @Test
    fun apkNames() {
        assertTrue(GitHubReleases.isMelodixApk("Melodix-3.0.0-universal.apk"))
        assertTrue(GitHubReleases.isMelodixApk("melodix-3.0.0-m8.APK"))
        assertFalse(GitHubReleases.isMelodixApk("Melodix-3.0.0-Setup.exe"))
        assertFalse(GitHubReleases.isMelodixApk("Melodix-3.0.0-universal.apk.sha256"))
        assertFalse(GitHubReleases.isMelodixApk("SomethingElse-3.0.0.apk"))
    }

    @Test
    fun theUniversalApkIsPreferredThenThisPhonesCpu() {
        fun apk(name: String) = GhAsset(name, "https://dl/$name", 1)
        val all = listOf(apk("Melodix-3.0.1-arm64-v8a.apk"), apk("Melodix-3.0.1-universal.apk"), apk("Melodix-3.0.1-x86_64.apk"))
        assertEquals("Melodix-3.0.1-universal.apk", GitHubReleases.pickApk(all, "arm64-v8a")?.name)
        val splits = all.filterNot { it.name.contains("universal") }
        assertEquals("Melodix-3.0.1-x86_64.apk", GitHubReleases.pickApk(splits, "x86_64")?.name)
        assertEquals("Melodix-3.0.1-arm64-v8a.apk", GitHubReleases.pickApk(splits, "")?.name)
    }

    @Test
    fun releaseNotesBecomePlainText() {
        val notes = "## What's new\r\n\r\n- **Settings** page\r\n* `Crossfade` up to 12 s\r\n\r\n\r\n\r\nSee [the site](https://x.y)."
        assertEquals("What's new\n\n• Settings page\n• Crossfade up to 12 s\n\nSee the site.", GitHubReleases.plainNotes(notes))
    }
}
