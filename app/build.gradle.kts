import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// ScreenScraper developer credentials live in local.properties (never committed):
//   screenscraper.devid=...  screenscraper.devpassword=...  screenscraper.softname=IMadeDis
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}
// The ScreenScraper developer login goes into the build scrambled (see shared/.../scrape/Obscured.kt):
// each value XORed with a SHA-256 keystream of "imadedis:<name>", as hex. Not encryption: it only keeps
// the login out of a plain text search of the APK / binary.
fun obscure(name: String, value: String): String {
    if (value.isEmpty()) return ""
    val pad = MessageDigest.getInstance("SHA-256").digest("imadedis:$name".toByteArray())
    return value.toByteArray(Charsets.UTF_8).mapIndexed { i, b -> "%02x".format((b.toInt() xor pad[i % pad.size].toInt()) and 0xff) }.joinToString("")
}
fun rawProp(key: String) = localProps.getProperty(key) ?: ""
fun localProp(key: String) = (localProps.getProperty(key) ?: "").replace("\\", "\\\\").replace("\"", "\\\"")

// Release signing key: outside the project (tools/make-release-key.sh makes it); its password only comes
// from IMADEDIS_KEY_PASSWORD, which tools/build-release.sh asks for. Without both the release build is unsigned.
val releaseKey = File(System.getenv("IMADEDIS_KEYS") ?: "${System.getProperty("user.home")}/.config/imadedis-release", "imadedis-release.jks")
val releaseKeyPassword: String? = System.getenv("IMADEDIS_KEY_PASSWORD")

// the licence texts every APK carries (assets/notices/): IMadeDis's GPL, third-party notices, Apache-2.0 for ZXing
val noticesDir = layout.buildDirectory.dir("generated/notices")
val copyNotices by tasks.registering(Copy::class) {
    from(rootProject.file("LICENSE")) { rename { "LICENSE.txt" } }
    from(rootProject.file("docs/notices"))
    into(noticesDir.map { it.dir("notices") })
}

android {
    namespace = "dev.imadedis"
    compileSdk = 35
    sourceSets.getByName("main").assets.srcDir(noticesDir)

    defaultConfig {
        applicationId = "dev.imadedis"
        // Retroid Pocket 6 Android version not yet confirmed with getprop; 31 = Android 12.
        minSdk = 31
        targetSdk = 35
        versionCode = providers.gradleProperty("imadedis.versionCode").get().toInt()
        versionName = providers.gradleProperty("imadedis.version").get()
        buildConfigField("String", "UPDATE_KEY", "\"${providers.gradleProperty("imadedis.updateKey").getOrElse("")}\"")
        buildConfigField("String", "SS_DEVID_X", "\"${obscure("devid", rawProp("screenscraper.devid"))}\"")
        buildConfigField("String", "SS_DEVPASSWORD_X", "\"${obscure("devpassword", rawProp("screenscraper.devpassword"))}\"")
        buildConfigField("String", "SS_SOFTNAME", "\"${localProp("screenscraper.softname").ifEmpty { "IMadeDis" }}\"")
    }

    buildFeatures { buildConfig = true }

    signingConfigs {
        if (releaseKey.isFile && releaseKeyPassword != null) create("release") {
            storeFile = releaseKey
            storePassword = releaseKeyPassword
            keyAlias = "imadedis"
            keyPassword = releaseKeyPassword
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(project(":shared"))
    // QR codes for the IMadeDis Web sign-in link (Apache-2.0)
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
    // real org.json for JVM unit tests (Android provides it on the device)
    testImplementation("org.json:json:20240303")
}

tasks.named("preBuild") { dependsOn(copyNotices) }
