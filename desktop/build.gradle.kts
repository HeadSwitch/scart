import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.4.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
    id("org.jetbrains.compose") version "1.12.2"
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("net.java.dev.jna:jna:5.17.0")
}

// Die gemalten Beispielbilder teilt sich der Prototyp mit den Tests der App.
sourceSets.main { resources.srcDir("../app/src/test/art") }

kotlin { jvmToolchain(21) }

compose.desktop {
    application {
        mainClass = "de.scart.pc.MainKt"
        jvmArgs += listOf("-Xmx400m", "-XX:+UseSerialGC")
        // Zum Verteilen ein JDK, das auch auf aelteren Distributionen laeuft.
        System.getenv("SCART_JDK")?.let { javaHome = it }
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.AppImage)
            packageName = "scart"
            packageVersion = "0.1.0"
            description = "Prototyp von Scart fuer den PC"
        }
    }
}
