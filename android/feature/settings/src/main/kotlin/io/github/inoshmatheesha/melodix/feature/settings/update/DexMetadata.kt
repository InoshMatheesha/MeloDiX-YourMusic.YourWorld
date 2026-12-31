package io.github.inoshmatheesha.melodix.feature.settings.update

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * The "dex metadata" (.dm) that goes to Android's installer next to an update: it names the
 * code to compile while installing (the APK's own Baseline Profile). Without it an update
 * runs uncompiled, and pages stutter, until the phone has been idle on a charger.
 */
internal object DexMetadata {

    /**
     * The .dm for [apk] on Android [sdk], or null when there is nothing to pass on: Android 8
     * does not take one, Android 15 and newer read the profile from the APK themselves, and
     * an APK without a (readable) profile installs the way it always did.
     */
    fun of(apk: File, sdk: Int): ByteArray? {
        val (profile, header) = when (sdk) {
            in 28..30 -> "assets/dexopt/baseline.prof" to "pro\u0000010\u0000"
            in 31..34 -> "assets/art-profile/baseline.prof" to "pro\u0000015\u0000"
            else -> return null
        }
        return runCatching {
            ZipFile(apk).use { zip ->
                fun read(name: String) = zip.getEntry(name)?.let { entry -> zip.getInputStream(entry).use { it.readBytes() } }
                val prof = read(profile)?.takeIf { it.decodeToString(0, minOf(header.length, it.size)) == header }
                    ?: return null
                val bytes = ByteArrayOutputStream()
                ZipOutputStream(bytes).use { out ->
                    out.putNextEntry(ZipEntry("primary.prof"))
                    out.write(prof)
                    read("assets/dexopt/baseline.profm")?.let {
                        out.putNextEntry(ZipEntry("primary.profm"))
                        out.write(it)
                    }
                }
                bytes.toByteArray()
            }
        }.getOrNull()
    }
}
