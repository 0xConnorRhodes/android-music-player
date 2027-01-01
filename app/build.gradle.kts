import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Version is read from version.properties (tracked, bumped by the
// release script) so release bumps don't dirty this build file.
val versionProps = Properties().apply {
    val f = rootProject.file("version.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

// Machine-local build configuration (never tracked; template:
// local.properties.example at the repo root). It lives at
// ~/.config/music-player/local.properties so every checkout and
// worktree on the machine shares one file. The build fails without
// it rather than silently running on placeholder values.
val machineConfig = Properties().apply {
    val f = File(System.getProperty("user.home"), ".config/music-player/local.properties")
    if (!f.isFile) {
        throw GradleException(
            "Missing machine-local build config: ${f.path}\n" +
                "Copy local.properties.example to that path and fill in real values."
        )
    }
    f.inputStream().use { load(it) }
}
fun machineConfigPath(key: String): File {
    val raw = machineConfig.getProperty(key)
        ?: throw GradleException(
            "Machine-local build config is missing required key: $key\n" +
                "See local.properties.example at the repo root."
        )
    val expanded = if (raw.startsWith("~")) {
        File(System.getProperty("user.home"), raw.drop(1).trimStart('/'))
    } else {
        File(raw)
    }
    if (!expanded.isFile) {
        throw GradleException(
            "Machine-local build config key $key points at a file that " +
                "does not exist: ${expanded.path}"
        )
    }
    return expanded
}
val debugKeystore = machineConfigPath("musicplayer.debugKeystore")

android {
    namespace = "com.connor.music_player"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.connor.music_player"
        minSdk = 24
        targetSdk = 35
        versionCode = (versionProps.getProperty("versionCode") ?: "1").toInt()
        versionName = versionProps.getProperty("versionName") ?: "1"
        vectorDrawables { useSupportLibrary = true }
        // No credentials are baked into the build: the CouchDB sync
        // connection is entered on device in Settings (see
        // SettingsStore), and nothing here names a server.
        // External play requests arrive as standard media
        // play-from-search intents into .media.PlayFromSearchActivity.
        // No gadget or launcher protocol is involved.
        // Content hash of the app source, passed by scripts/android-release
        // as -Papp.sourceHash. Baked into the APK so the release script can
        // verify the built APK matches the source it was invoked against.
        buildConfigField(
            "String",
            "SOURCE_HASH",
            "\"SRCHASH:" + providers.gradleProperty("app.sourceHash").getOrElse("dev") + "\""
        )
    }

    signingConfigs {
        // Explicit debug signing from the machine-local config, so the
        // keystore (the install identity) is never a silent default.
        getByName("debug") {
            storeFile = debugKeystore
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures { compose = true; buildConfig = true }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }
}

// Conscrypt ships Android native code: on the JVM it would shadow
// Robolectric's bundled JVM conscrypt and every unit test fails to
// load a JNI lib that does not exist there. Unit tests never exercise
// the provider (the API 29+ gate in Tls.install keeps Robolectric's
// emulated API 35 away from it), so keep it off the test classpath.
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }
    .configureEach {
        exclude(group = "org.conscrypt", module = "conscrypt-android")
    }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")

    // HTTP: direct CouchDB sync + command-backend registration/reports
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Bundled modern TLS for Android 7-9 (the platform stack there cannot
    // negotiate current ECDSA server certificates, and its root store
    // misses the current generation of roots): the provider is installed
    // at app startup and paired with the bundled CA roots; see data/Tls.kt
    // and docs/bundled-tls-roots.md.
    implementation("org.conscrypt:conscrypt-android:2.10.0")

    // cover-art loading
    implementation("io.coil-kt:coil-compose:2.7.0")

    implementation("androidx.work:work-runtime-ktx:2.10.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.animation:animation-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")

    // Media3 (ExoPlayer + Media session)
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    implementation("androidx.media3:media3-common:1.5.1")
    // Bundled FLAC decoder (libflac) as a fallback renderer: some
    // devices ship no platform FLAC decoder at all (the MediaPad codec
    // list has a FLAC encoder only), and without a decoder Media3
    // leaves FLAC tracks unselected and plays them silently. Media3
    // does not publish this module to Maven; the AAR is built from
    // the Media3 1.5.1 tag (see app/libs/README.md).
    implementation(files("libs/media3-decoder-flac-1.5.1.aar"))

    // Tag reading (title/artist/album/track/ReplayGain) for FLAC/MP3/M4A.
    // JAudiotagger is the JVM tag library: pure Java, reads Vorbis comments,
    // ID3v2 TXXX frames and MP4 freeform atoms, all unit-testable with real
    // fixture files. (Native TagLib has no maintained JVM/Android binding.)
    implementation("net.jthink:jaudiotagger:3.0.1")

    // Search matching + scoring (sublime-fuzzy): the Kotlin Multiplatform
    // fuzzy matcher behind Android Password Store's search. Resolves its
    // jvm variant via Gradle module metadata.
    implementation("com.github.android-password-store:sublime-fuzzy:2.3.4")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Media test fixtures are a never-tracked class; they are synthesized
// locally by scripts/bin/generate-test-fixtures.py (ffmpeg) if missing.
val generateTestFixtures = tasks.register<Exec>("generateTestFixtures") {
  workingDir = rootProject.projectDir
  commandLine("python3", "scripts/bin/generate-test-fixtures.py")
}
tasks.withType<Test>().configureEach { dependsOn(generateTestFixtures) }
