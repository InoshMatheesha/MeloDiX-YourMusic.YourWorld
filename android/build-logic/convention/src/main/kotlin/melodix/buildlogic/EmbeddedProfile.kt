package melodix.buildlogic

import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import java.util.zip.ZipFile
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.register

/**
 * Puts the Baseline Profile where Android itself looks for it: Android 15 and newer read
 * assets/art-profile/baseline.prof from an APK while installing it, and compile the code it
 * names there and then. Melodix does not come from the Play Store (which would send the
 * profile along), so without this it runs uncompiled after every install and update, until
 * the phone has been idle on a charger: that is when pages stutter.
 *
 * Android 14 and older ignore the file by themselves. There the updater in Settings takes it out of
 * the APK and hands it to the installer (DexMetadata.kt in feature:settings).
 */
internal fun Project.embedBaselineProfile(vararg buildTypes: String) {
    extensions.configure<ApplicationAndroidComponentsExtension> {
        onVariants { variant ->
            if (variant.buildType !in buildTypes) return@onVariants
            val name = variant.name.replaceFirstChar(Char::uppercase)
            val embed = tasks.register<EmbedBaselineProfileTask>("embed${name}BaselineProfile") {
                // Made from the finished dex files, for exactly this APK.
                val compile = "compile${name}ArtProfile"
                dependsOn(compile)
                compiled.from(provider { tasks.named(compile).get().outputs.files })
            }
            variant.sources.assets?.addGeneratedSourceDirectory(embed, EmbedBaselineProfileTask::assets)
        }
    }
}

/** Takes the profile for Android 12+ out of the .dm file the Android plugin makes. */
@CacheableTask
abstract class EmbedBaselineProfileTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val compiled: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val assets: DirectoryProperty

    @TaskAction
    fun embed() {
        val profile = compiled.asFileTree.files.filter { it.extension == "dm" }.firstNotNullOfOrNull { dm ->
            ZipFile(dm).use { zip ->
                zip.getEntry("primary.prof")
                    ?.let { entry -> zip.getInputStream(entry).use { it.readBytes() } }
                    ?.takeIf { it.decodeToString(0, HEADER.length) == HEADER }
            }
        } ?: throw GradleException(
            "No Baseline Profile for Android 12+ in $path's input: the Android Gradle plugin changed how it makes them. " +
                "Without it Melodix runs uncompiled after every install (see EmbeddedProfile.kt).",
        )
        val out = assets.get().asFile.resolve("art-profile/baseline.prof")
        out.parentFile.mkdirs()
        out.writeBytes(profile)
    }

    private companion object {
        /** The profile format that Android 12 and newer read. */
        const val HEADER = "pro\u0000015\u0000"
    }
}
