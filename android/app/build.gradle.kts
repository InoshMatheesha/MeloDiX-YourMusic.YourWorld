import java.io.FileInputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Properties
import javax.inject.Inject

plugins {
    id("com.android.application")
}

// ---------------------------------------------------------------------------
// Versions. The Android app follows the desktop version in package.json.
// ---------------------------------------------------------------------------
val repoRoot: File = rootProject.projectDir.parentFile
val appVersion: String = Regex("\"version\"\\s*:\\s*\"([^\"]+)\"")
    .find(repoRoot.resolve("package.json").readText())!!.groupValues[1]
val appVersionCode: Int = appVersion.split('.').map { it.toInt() }
    .let { (maj, min, pat) -> maj * 10000 + min * 100 + pat }

// Native runtime pieces, each pinned by SHA-256.
val nodeMobileUrl = "https://github.com/nodejs-mobile/nodejs-mobile/releases/download/v18.20.4/nodejs-mobile-v18.20.4-android.zip"
val nodeMobileSha = "bd7321eaa1a7602fbe0bb87302df2d79d87835cf4363fbdd17c350dbb485c2af"
val ytDlpRelease = "2026.11.23"
val ytDlpUrl = "https://github.com/yt-dlp/yt-dlp/releases/download/$ytDlpRelease/yt-dlp"
val ytDlpSha = "e8665ed64d6b9172773e812f891fb707a0cb1ee8d9ef4fc1acb00cabee4c5256"
// Python 3.12, ffmpeg and QuickJS built for Android (youtubedl-android).
val toolsVersion = "0.18.1"

val supportedAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
val depsDir: File = rootProject.file(".deps")

// Release signing: signing/android.properties at the repo root (git-ignored).
val signingProps = Properties().apply {
    val f = repoRoot.resolve("signing/android.properties")
    if (f.exists()) FileInputStream(f).use { load(it) }
}

android {
    namespace = "io.github.inoshmatheesha.melodix"
    compileSdk = 37
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "io.github.inoshmatheesha.melodix"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
        buildConfigField("String", "YTDLP_VERSION", "\"$ytDlpRelease\"")

        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_shared")
                abiFilters += supportedAbis
            }
        }
    }

    buildFeatures {
        buildConfig = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        create("release") {
            if (signingProps.isNotEmpty()) {
                storeFile = repoRoot.resolve(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (signingProps.isNotEmpty()) signingConfigs.getByName("release")
                            else signingConfigs.getByName("debug")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include(*supportedAbis.toTypedArray())
            isUniversalApk = true
        }
    }

    packaging {
        jniLibs {
            // Python, ffmpeg and their archives are run and read from the
            // installed lib folder, so they must be extracted at install.
            useLegacyPackaging = true
            // Zip archives named .so (Python and ffmpeg packages): nothing to strip.
            keepDebugSymbols += listOf("**/libpython.zip.so", "**/libffmpeg.zip.so")
        }
    }

    androidResources {
        // Already-compressed or big text assets: store, don't recompress.
        noCompress += listOf("yt-dlp")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// The AARs only donate their native programs; their Kotlin code is not used.
val nativeTools: Configuration = configurations.create("nativeTools") {
    isTransitive = false
}

dependencies {
    nativeTools("io.github.junkfood02.youtubedl-android:library:$toolsVersion@aar")
    nativeTools("io.github.junkfood02.youtubedl-android:ffmpeg:$toolsVersion@aar")

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("androidx.webkit:webkit:1.18.0")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.media3:media3-session:1.11.1")
    implementation("androidx.media3:media3-common:1.11.1")
    implementation("androidx.media3:media3-datasource:1.11.1")
}

// ---------------------------------------------------------------------------
// Build-time staging tasks
// ---------------------------------------------------------------------------

/** Downloads a file once and refuses it unless the SHA-256 matches. */
abstract class FetchVerified : DefaultTask() {
    @get:Input abstract val url: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:OutputFile abstract val output: RegularFileProperty

    @TaskAction
    fun fetch() {
        val dest = output.get().asFile
        val want = sha256.get().lowercase()
        if (dest.exists() && hash(dest) == want) return
        dest.parentFile.mkdirs()
        val tmp = File(dest.path + ".part")
        logger.lifecycle("Downloading ${url.get()}")
        URI(url.get()).toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
        val got = hash(tmp)
        if (got != want) {
            tmp.delete()
            throw GradleException("Checksum mismatch for ${url.get()}: got $got, want $want")
        }
        dest.delete()
        if (!tmp.renameTo(dest)) throw GradleException("Could not move $tmp to $dest")
    }

    private fun hash(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}

/** libnode.so plus the Python / ffmpeg / QuickJS programs, laid out as jniLibs/<abi>/. */
abstract class StageNativeLibs @Inject constructor(
    private val fs: FileSystemOperations,
    private val archives: ArchiveOperations,
) : DefaultTask() {
    @get:InputFile abstract val nodeZip: RegularFileProperty
    @get:InputFiles abstract val toolAars: ConfigurableFileCollection
    @get:Input abstract val abis: ListProperty<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun stage() {
        val wanted = abis.get()
        fs.sync {
            into(outputDir)
            includeEmptyDirs = false
            from(archives.zipTree(nodeZip)) {
                include(wanted.map { "bin/$it/libnode.so" })
                eachFile { path = path.removePrefix("bin/") }
            }
            toolAars.forEach { aar ->
                from(archives.zipTree(aar)) {
                    include(wanted.map { "jni/$it/*.so" })
                    // ffprobe is never used by Melodix.
                    exclude("**/libffprobe.so")
                    eachFile { path = path.removePrefix("jni/") }
                }
            }
        }
    }
}

/**
 * The app's assets: the desktop UI (webroot) with the Android shim and phone
 * layer swapped in, the Node backend (sidecar) and the yt-dlp zipapp.
 */
abstract class StageAppAssets @Inject constructor(private val fs: FileSystemOperations) : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val webroot: DirectoryProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val androidWeb: DirectoryProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val sidecar: DirectoryProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val nodeEntry: DirectoryProperty
    @get:InputFile abstract val ytDlp: RegularFileProperty
    @get:Input abstract val ytDlpVersion: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun stage() {
        // index.html: the desktop shim is replaced by the Android one, and the
        // phone layer (mobile.css / mobile.js) loads after the desktop files.
        val swaps = linkedMapOf(
            "<script src=\"moodex-shim.js\"></script>" to "<script src=\"android/android-shim.js\"></script>",
            "<link rel=\"stylesheet\" href=\"styles.css\">" to
                "<link rel=\"stylesheet\" href=\"styles.css\">\n  <link rel=\"stylesheet\" href=\"android/mobile.css\">",
            "<script src=\"app.js\"></script>" to
                "<script src=\"app.js\"></script>\n  <script src=\"android/mobile.js\"></script>",
        )
        fs.sync {
            into(outputDir)
            from(webroot) {
                into("web")
                exclude("src/renderer/moodex-shim.js")
                filesMatching("src/renderer/index.html") {
                    filter { line: String ->
                        val key = swaps.keys.firstOrNull { line.trim() == it }
                        if (key != null) line.replace(key, swaps.getValue(key)) else line
                    }
                }
            }
            from(androidWeb) { into("web/src/renderer/android") }
            from(sidecar.dir("server")) { into("node/server"); include("*.js") }
            from(sidecar.dir("shared")) { into("node/shared"); include("*.js") }
            from(nodeEntry) { into("node"); include("*.js") }
            from(ytDlp) { into("tools") }
        }
        // The swap above is a plain text replace: fail loudly if the desktop
        // index.html ever stops matching, instead of shipping a broken page.
        val html = outputDir.get().file("web/src/renderer/index.html").asFile.readText()
        listOf("android/android-shim.js", "android/mobile.css", "android/mobile.js").forEach {
            if (!html.contains(it)) throw GradleException("index.html no longer matches the Android swap ($it)")
        }
        outputDir.get().file("tools/yt-dlp.version").asFile.writeText(ytDlpVersion.get())
    }
}

val fetchNodeMobile = tasks.register<FetchVerified>("fetchNodeMobile") {
    url.set(nodeMobileUrl)
    sha256.set(nodeMobileSha)
    output.set(depsDir.resolve("nodejs-mobile-v18.20.4-android.zip"))
}

val fetchYtDlp = tasks.register<FetchVerified>("fetchYtDlp") {
    url.set(ytDlpUrl)
    sha256.set(ytDlpSha)
    output.set(depsDir.resolve("yt-dlp-$ytDlpRelease/yt-dlp"))
}

val stageNativeLibs = tasks.register<StageNativeLibs>("stageNativeLibs") {
    nodeZip.set(fetchNodeMobile.flatMap { it.output })
    toolAars.from(nativeTools)
    abis.set(supportedAbis)
    outputDir.set(layout.buildDirectory.dir("generated/melodix/jniLibs"))
}

val stageAppAssets = tasks.register<StageAppAssets>("stageAppAssets") {
    webroot.set(repoRoot.resolve("webroot"))
    androidWeb.set(rootProject.file("web"))
    sidecar.set(repoRoot.resolve("sidecar"))
    nodeEntry.set(rootProject.file("node"))
    ytDlp.set(fetchYtDlp.flatMap { it.output })
    ytDlpVersion.set(ytDlpRelease)
    outputDir.set(layout.buildDirectory.dir("generated/melodix/assets"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(stageAppAssets, StageAppAssets::outputDir)
        variant.sources.jniLibs?.addGeneratedSourceDirectory(stageNativeLibs, StageNativeLibs::outputDir)
    }
}
