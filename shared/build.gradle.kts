import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Code shared by every IMadeDis platform: the Android app (jvm), the BaseOS build (linuxArm64) and
// the desktop Linux build (linuxX64); native code both Linux builds share is in linuxMain. Only common Kotlin here: no java.*, no android.*.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

kotlin {
    jvm { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
    linuxArm64 {
        // optimised tests too, for timing on the device
        binaries.test(listOf(org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType.RELEASE))
    }
    // the desktop Linux build (Steam Deck, Fedora): x86-64; linuxMain holds the native code both share
    linuxX64 {
        // Kotlin/Native links libcrypt, libutil, libresolv ... whether used or not; libcrypt.so.1 is
        // missing on Fedora 45 (and not certain on SteamOS): keep only the libraries actually used
        binaries.all { linkerOpts("-Wl,--as-needed") }
    }
    sourceSets {
        all { languageSettings.optIn("kotlinx.cinterop.ExperimentalForeignApi") }
        commonTest.dependencies { implementation(kotlin("test")) }
        jvmTest.dependencies { implementation("com.google.zxing:core:3.5.3") } // reads our QR codes back
    }
}
