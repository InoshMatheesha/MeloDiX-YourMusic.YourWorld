package io.github.inoshmatheesha.melodix.feature.settings.update

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class DexMetadataTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val forAndroid9 = "pro\u0000010\u0000nine".toByteArray()
    private val forAndroid12 = "pro\u0000015\u0000twelve".toByteArray()
    private val meta = "prm\u0000002\u0000meta".toByteArray()

    private fun apk(vararg files: Pair<String, ByteArray>): File = folder.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            files.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes) }
        }
    }

    private fun entries(dm: ByteArray?): Map<String, ByteArray> = ZipInputStream(ByteArrayInputStream(dm!!)).use { zip ->
        generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes() }
    }

    private val melodix by lazy {
        apk(
            "classes.dex" to byteArrayOf(1),
            "assets/dexopt/baseline.prof" to forAndroid9,
            "assets/dexopt/baseline.profm" to meta,
            "assets/art-profile/baseline.prof" to forAndroid12,
        )
    }

    @Test
    fun `each Android gets the profile format it reads`() {
        for (sdk in 28..30) assertArrayEquals(forAndroid9, entries(DexMetadata.of(melodix, sdk))["primary.prof"])
        for (sdk in 31..34) assertArrayEquals(forAndroid12, entries(DexMetadata.of(melodix, sdk))["primary.prof"])
        assertArrayEquals(meta, entries(DexMetadata.of(melodix, 28))["primary.profm"])
        assertEquals(2, entries(DexMetadata.of(melodix, 28)).size)
    }

    @Test
    fun `nothing for Android 8, or for Android 15 and newer, which read the APK themselves`() {
        for (sdk in listOf(26, 27, 35, 36, 40)) assertNull(DexMetadata.of(melodix, sdk))
    }

    @Test
    fun `an update without a usable profile installs without one`() {
        assertNull(DexMetadata.of(apk("classes.dex" to byteArrayOf(1)), 28))
        assertNull(DexMetadata.of(apk("assets/dexopt/baseline.prof" to byteArrayOf(1, 2)), 28))
        assertNull(DexMetadata.of(apk("assets/dexopt/baseline.prof" to forAndroid12), 28))
        assertNull(DexMetadata.of(folder.newFile().apply { writeText("not a zip") }, 28))
        assertNull(DexMetadata.of(File(folder.root, "missing.apk"), 28))
    }
}
