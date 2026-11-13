import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Version is read from version.properties (gitignored, bumped by
// scripts/bin/android-release) so release bumps don't dirty the tracked
// build.gradle.kts. See configs/agents/skills/android-build-files.
val versionProps = Properties().apply {
    val f = rootProject.file("version.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

apply(from = rootProject.file("../forge-secrets.gradle"))

fun forgeSecret(property: String, extract: String): String =
    (extra["forgeSecretLiteral"] as groovy.lang.Closure<*>).call(property, extract) as String

android {
    namespace = "com.connor.music_player"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.connor.music_player"
        minSdk = 26
        targetSdk = 35
        versionCode = (versionProps.getProperty("versionCode") ?: "1").toInt()
        versionName = versionProps.getProperty("versionName") ?: "1"
        vectorDrawables { useSupportLibrary = true }
        buildConfigField(
            "String",
            "COUCH_URL",
            "\"https://db.example.com\""
        )
        buildConfigField(
            "String",
            "COUCH_USER",
            "\"connor\""
        )
        buildConfigField(
            "String",
            "COUCH_PASSWORD",
            forgeSecret("couchPassword", """["couchdb"]["adminPassword"]""")
        )
        // api.example.com: the /music command module (endpoint
        // registration + signed-command result reports). MUSIC_PLAYER_TOKEN
        // is the module's app token, checked as the x-music-token header.
        buildConfigField(
            "String",
            "SERVER_API_BASE",
            "\"https://api.example.com\""
        )
        buildConfigField(
            "String",
            "MUSIC_PLAYER_TOKEN",
            forgeSecret("musicPlayerToken", """["music_player"]["appToken"]""")
        )
        // Public half of the command-signing keypair (generated
        // 2026-11-12). The private key lives only in sops
        // (music_player/signingKey in secrets-main.yaml) and is held by
        // the API backend; the app verifies with this constant.
        buildConfigField(
            "String",
            "COMMAND_PUBLIC_KEY_B64",
            "\"cJWi9knC9nCSTpNjjw+m21mauNNOw74bhRBQV+pF6H8=\""
        )
        // Content hash of the app source, passed by scripts/android-release
        // as -Papp.sourceHash. Baked into the APK so the release script can
        // verify the built APK matches the source it was invoked against.
        buildConfigField(
            "String",
            "SOURCE_HASH",
            "\"SRCHASH:" + providers.gradleProperty("app.sourceHash").getOrElse("dev") + "\""
        )
    }

    buildTypes {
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

    // cover-art loading
    implementation("io.coil-kt:coil-compose:2.7.0")

    implementation("androidx.work:work-runtime-ktx:2.10.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")

    // Media3 (ExoPlayer + Media session)
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    implementation("androidx.media3:media3-common:1.5.1")

    // Tag reading (title/artist/album/track/ReplayGain) for FLAC/MP3/M4A.
    // JAudiotagger is the JVM tag library: pure Java, reads Vorbis comments,
    // ID3v2 TXXX frames and MP4 freeform atoms, all unit-testable with real
    // fixture files. (Native TagLib has no maintained JVM/Android binding.)
    implementation("net.jthink:jaudiotagger:3.0.1")

    // SAF folder access: the library lives behind a user-picked document
    // tree (ACTION_OPEN_DOCUMENT_TREE), like the audiobook player.
    implementation("androidx.documentfile:documentfile:1.0.1")

    // UnifiedPush connector: receives the agent's playback commands.
    implementation("org.unifiedpush.android:connector:3.0.10")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
