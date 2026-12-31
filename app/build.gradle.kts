plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

// update.ps1 zaehlt sie hoch: Scart und Android nehmen nur eine hoehere Nummer als Update an.
val number = providers.fileContents(rootProject.layout.projectDirectory.file("version.txt")).asText.get().trim().toInt()

android {
    namespace = "de.scart.tv"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        // Bleibt beim alten Namen: Mit einer neuen Kennung waere es fuer Android eine andere App, ohne Login und Verlauf.
        applicationId = "de.lumen.tv"
        minSdk = 25
        targetSdk = 34
        versionCode = number
        versionName = "1.$number"
        // Ein Zugang zu Google Drive, der dieser Fassung beiliegt. Er steht nur in den Gradle-Einstellungen des Rechners, der baut, nie im Repo:
        //   scart.google.id=...apps.googleusercontent.com
        //   scart.google.secret=...
        // Ohne ihn legt jeder seinen eigenen an, durch die Einrichtung fuehrt Scart.
        for ((field, name) in listOf("GOOGLE_ID" to "scart.google.id", "GOOGLE_SECRET" to "scart.google.secret"))
            buildConfigField("String", field, "\"${providers.gradleProperty(name).getOrElse("")}\"")
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    }
    buildTypes {
        // Mit -Pscart.probe laesst sich eine zweite App neben die eingerichtete stellen, um den ersten Start am Geraet anzusehen.
        debug { if (providers.gradleProperty("scart.probe").isPresent) applicationIdSuffix = ".probe" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Mit dem lokalen Schluessel aus .tools signiert, der nie ins Repo kommt.
            signingConfig = signingConfigs.getByName("debug")
            vcsInfo { include = false }
        }
    }
    // Sonst steckt in der App eine Liste, die nur Google entschluesseln kann.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    // Werkzeuge fuer Geraete mit Root, liegen dem WireGuard-Baustein bei. Scart benutzt nur libwg-go.so.
    packaging { jniLibs { excludes += listOf("**/libwg.so", "**/libwg-quick.so") } }
    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "1g"
                it.systemProperty("robolectric.graphicsMode", "NATIVE")
                it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
                it.systemProperty("roborazzi.test.record", "true")
                providers.gradleProperty("scart.preview").orNull?.let { mode ->
                    it.systemProperty("scart.preview", mode)
                    it.outputs.upToDateWhen { false }
                    it.testLogging.showStandardStreams = true
                }
                it.testLogging.events("failed")
                it.testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                it.testLogging.showStackTraces = false
            }
        }
    }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.2")
    implementation("androidx.media3:media3-ui:1.11.2")
    implementation("androidx.media3:media3-datasource-okhttp:1.11.2")
    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    ksp("androidx.room:room-compiler:2.8.5")
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")

    implementation("com.google.zxing:core:3.5.4")
    implementation("com.wireguard.android:tunnel:1.0.20260102")
    // Nur der Java-Teil. Den eigentlichen Baustein laedt TorrentPart erst, wenn jemand Torrents einschaltet.
    implementation("org.libtorrent4j:libtorrent4j:2.1.0-39")

    testImplementation(bom)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.84.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.84.0")
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.5.1")
    // Derselbe Baustein fuer den PC, damit die Tests echte Torrents laden.
    testImplementation("org.libtorrent4j:libtorrent4j-linux:2.1.0-39")
    testImplementation("org.libtorrent4j:libtorrent4j-windows:2.1.0-39")
}
