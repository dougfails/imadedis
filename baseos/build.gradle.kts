import java.security.MessageDigest
import java.util.Properties
// IMadeDis for BaseOS (Anbernic H700 handhelds; first target the RG SP). A glibc AArch64 program
// that BaseOS starts as System/frontend. Draws with EGL + GLES2 on the Mali fbdev driver, reads
// controls from /dev/input, all loaded with dlopen (nothing to link against at build time).
plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

// ScreenScraper developer login from local.properties (gitignored), as the Android build does:
// written into a generated source under build/, never into the repository.
// The ScreenScraper developer login goes into the build scrambled (see shared/.../scrape/Obscured.kt):
// each value XORed with a SHA-256 keystream of "imadedis:<name>", as hex. Not encryption: it only keeps
// the login out of a plain text search of the APK / binary.
fun obscure(name: String, value: String): String {
    if (value.isEmpty()) return ""
    val pad = MessageDigest.getInstance("SHA-256").digest("imadedis:$name".toByteArray())
    return value.toByteArray(Charsets.UTF_8).mapIndexed { i, b -> "%02x".format((b.toInt() xor pad[i % pad.size].toInt()) and 0xff) }.joinToString("")
}
val genDir = layout.buildDirectory.dir("generated/buildconfig")
val buildConfig by tasks.registering {
    val props = rootProject.file("local.properties")
    inputs.files(listOf(props).filter { it.exists() })
    val version = providers.gradleProperty("imadedis.version").get()
    val updateKey = providers.gradleProperty("imadedis.updateKey").getOrElse("")
    inputs.property("version", version)
    inputs.property("updateKey", updateKey)
    outputs.dir(genDir)
    doLast {
        val p = Properties().apply { if (props.exists()) props.inputStream().use { load(it) } }
        fun q(k: String, d: String = "") = (p.getProperty(k) ?: d).replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")
        val f = genDir.get().file("dev/imadedis/baseos/BuildConfig.kt").asFile
        f.parentFile.mkdirs()
        f.writeText("package dev.imadedis.baseos\n\ninternal object BuildConfig {\n" +
            "    const val SS_DEVID_X = \"${obscure("devid", p.getProperty("screenscraper.devid") ?: "")}\"\n" +
            "    const val SS_DEVPASSWORD_X = \"${obscure("devpassword", p.getProperty("screenscraper.devpassword") ?: "")}\"\n" +
            "    const val SS_SOFTNAME = \"${q("screenscraper.softname", "IMadeDis")}\"\n" +
            "    const val VERSION = \"$version\"\n" +
            "    const val UPDATE_KEY = \"$updateKey\"\n}\n")
    }
}

kotlin {
    applyDefaultHierarchyTemplate() // linuxMain = the code both Linux builds share
    linuxArm64 {
        binaries.executable {
            baseName = "frontend"
            entryPoint = "dev.imadedis.baseos.main"
        }
        // FreeType: headers and a link-time library in native/freetype; BaseOS's own libfreetype.so.6 at run time
        val ft = project.file("native/freetype")
        compilations.getByName("main").cinterops.create("freetype") { includeDirs(ft.resolve("include")) }
        binaries.all { linkerOpts("-L${ft.resolve("lib")}", "-lfreetype", "-Wl,--allow-shlib-undefined") }
    }
    // The desktop Linux build (Steam Deck, Fedora; packaged as an AppImage): the same front end on SDL2.
    // FreeType links against the build machine's libfreetype.so.6 (run time: the system's / the AppImage's).
    linuxX64 {
        binaries.executable {
            baseName = "imadedis"
            entryPoint = "dev.imadedis.baseos.main"
        }
        val ft = project.file("native/freetype")
        compilations.getByName("main").cinterops.create("freetype") { includeDirs(ft.resolve("include")) }
        // FFmpeg (screensaver videos): our slim build in desktop/lib, found beside the program (lib/) or in the AppImage (../lib)
        val ff = project.file("native/ffmpeg")
        compilations.getByName("main").cinterops.create("ffmpeg") { defFile(ff.resolve("ffmpeg.def")); includeDirs(ff.resolve("include")) }
        val dlib = rootProject.file("desktop/lib")
        binaries.all { linkerOpts("-L/usr/lib64", "-l:libfreetype.so.6", "-L$dlib", "-l:libavformat.so.62", "-l:libavcodec.so.62",
            "-l:libswscale.so.9", "-l:libswresample.so.6", "-l:libavutil.so.60", "-Wl,-rpath,\$ORIGIN/lib:\$ORIGIN/../lib",
            "-Wl,--allow-shlib-undefined", "-Wl,--as-needed") }
    }
    sourceSets {
        all { languageSettings.optIn("kotlinx.cinterop.ExperimentalForeignApi") }
        // the front end both Linux builds share (linuxMain); BaseOS-only and desktop-only parts per target
        val linuxMain by getting {
            kotlin.srcDir(buildConfig.map { genDir.get() })
            dependencies { implementation(project(":shared")) }
        }
    }
}
