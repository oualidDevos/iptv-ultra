import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    id("org.jetbrains.compose") version "1.13.0"
}

val appVersion = "0.1.1"

kotlin { jvmToolchain(21) }

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:${libs.versions.coroutines.get()}")
    implementation("io.coil-kt.coil3:coil-compose:${libs.versions.coil.get()}")
    implementation("io.coil-kt.coil3:coil-network-okhttp:${libs.versions.coil.get()}")
    implementation("net.java.dev.jna:jna:5.19.1")
    testImplementation(kotlin("test"))
}

// The translations, the fonts and the test playlist are those of the Android app.
val sharedWords by tasks.registering(Sync::class) {
    from("../app/src/main/kotlin/ultra/app/Words.kt")
    into(layout.buildDirectory.dir("shared/kotlin/ultra/app"))
}
kotlin.sourceSets.main { kotlin.srcDir(sharedWords.map { layout.buildDirectory.dir("shared/kotlin").get() }) }
tasks.processResources {
    from("../app/src/main/res/font") { into("font") }
    from("../app/src/main/assets") { include("test.m3u", "sofia-sans-license.txt") }
    inputs.property("version", appVersion)
    doLast { destinationDir.resolve("version.txt").writeText(appVersion) }
}

compose.desktop.application {
    mainClass = "ultra.desktop.MainKt"
    jvmArgs += listOf("-Dfile.encoding=UTF-8", "-XX:+UseStringDeduplication", "-XX:MaxRAMPercentage=40")
    nativeDistributions {
        targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb)
        packageName = "Iptv Ultra"
        // Installers for macOS cannot start with 0, so 0.1.1 is 1.1.1 here. It has to grow, or Windows will not install over an older one.
        packageVersion = "1." + appVersion.substringAfter(".")
        description = "Iptv Ultra"
        vendor = "Iptv Ultra"
        modules("java.naming", "java.net.http", "java.sql", "jdk.crypto.ec", "jdk.unsupported", "jdk.accessibility")
        // Holds libVLC, which the workflow puts there. See README.md.
        appResourcesRootDir.set(layout.projectDirectory.dir("natives"))
        macOS {
            bundleID = "ultra.desktop"
            iconFile.set(file("icons/icon.icns"))
        }
        windows {
            iconFile.set(file("icons/icon.ico"))
            menu = true
            shortcut = true
            perUserInstall = true
            dirChooser = true
            // Lets a newer version install over an older one. Never change it.
            upgradeUuid = "6f1c0b1e-6a52-4d0e-9b9e-2f6f7f0f8a11"
        }
        linux { iconFile.set(file("icons/icon.png")) }
    }
}
