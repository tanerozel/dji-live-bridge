plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val releaseSigningValues = mapOf(
    "storeFile" to providers.environmentVariable("DJI_ANDROID_KEYSTORE_PATH").orNull,
    "storePassword" to providers.environmentVariable("DJI_ANDROID_KEYSTORE_PASSWORD").orNull,
    "keyAlias" to providers.environmentVariable("DJI_ANDROID_KEY_ALIAS").orNull,
    "keyPassword" to providers.environmentVariable("DJI_ANDROID_KEY_PASSWORD").orNull,
)
// Facebook login (see FACEBOOK_SETUP.md): the Meta App ID and its Facebook Login for Business
// configuration. Both are public parts of the app; set them in ~/.gradle/gradle.properties or
// the environment.
val facebookAppId = (providers.gradleProperty("facebookAppId").orNull ?: providers.environmentVariable("FACEBOOK_APP_ID").orNull)
    .orEmpty().trim()
val facebookLoginConfigId = (providers.gradleProperty("facebookLoginConfigId").orNull ?: providers.environmentVariable("FACEBOOK_LOGIN_CONFIG_ID").orNull)
    .orEmpty().trim()
// Debug builds may use their own configuration, to try permissions that are not approved yet: Meta
// asks for those only from people with a role on the app. Falls back to the release configuration.
val facebookDebugLoginConfigId = (providers.gradleProperty("facebookDebugLoginConfigId").orNull
    ?: providers.environmentVariable("FACEBOOK_DEBUG_LOGIN_CONFIG_ID").orNull)
    .orEmpty().trim().ifEmpty { facebookLoginConfigId }
if (!facebookAppId.matches(Regex("[0-9]*")) || !facebookLoginConfigId.matches(Regex("[0-9]*")) ||
    !facebookDebugLoginConfigId.matches(Regex("[0-9]*"))
) {
    throw GradleException("facebookAppId, facebookLoginConfigId and facebookDebugLoginConfigId must be digits.")
}

// Kick login (KickConnect.kt): Kick's token endpoint always wants the client secret and the app has
// no server, so both ship inside the app. Keep them out of the repo: ~/.gradle/gradle.properties or
// the environment. Without them the "connect Kick" screen is hidden.
val kickClientId = (providers.gradleProperty("kickClientId").orNull ?: providers.environmentVariable("KICK_CLIENT_ID").orNull)
    .orEmpty().trim()
val kickClientSecret = (providers.gradleProperty("kickClientSecret").orNull ?: providers.environmentVariable("KICK_CLIENT_SECRET").orNull)
    .orEmpty().trim()
if (!kickClientId.matches(Regex("[A-Za-z0-9_-]*")) || !kickClientSecret.matches(Regex("[A-Za-z0-9_-]*"))) {
    throw GradleException("kickClientId and kickClientSecret may hold only letters, digits, '-' and '_'.")
}

val hasAnyReleaseSigningValue = releaseSigningValues.values.any { !it.isNullOrBlank() }
val hasCompleteReleaseSigning = releaseSigningValues.values.all { !it.isNullOrBlank() }

if (hasAnyReleaseSigningValue && !hasCompleteReleaseSigning) {
    throw GradleException(
        "Android release signing is incomplete. Set all DJI_ANDROID_KEYSTORE_* environment variables.",
    )
}

android {
    namespace = "com.streammydrone.app"
    buildToolsVersion = "36.1.0"
    ndkVersion = "28.2.13676358"

    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.streammydrone.app"
        minSdk = 28
        targetSdk = 36
        versionCode = 6
        versionName = "1.5"
        // Test-only, public-SDK RFCOMM control diagnostic; excluded from the release APK.
        testInstrumentationRunner = "com.streammydrone.app.hfpcontrolprobe.HfpControlProbeInstrumentation"

        ndk {
            abiFilters += "arm64-v8a"
        }

        buildConfigField("String", "FACEBOOK_APP_ID", "\"$facebookAppId\"")
        buildConfigField("String", "FACEBOOK_LOGIN_CONFIG_ID", "\"$facebookLoginConfigId\"")
        buildConfigField("String", "KICK_CLIENT_ID", "\"$kickClientId\"")
        buildConfigField("String", "KICK_CLIENT_SECRET", "\"$kickClientSecret\"")
        // Facebook's login returns to fb<App ID>://authorize; without an App ID nothing may claim "fb".
        resValue("string", "fb_login_protocol_scheme", if (facebookAppId.isEmpty()) "streammydrone-no-facebook" else "fb$facebookAppId")
    }

    signingConfigs {
        if (hasCompleteReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseSigningValues.getValue("storeFile")!!)
                storePassword = releaseSigningValues.getValue("storePassword")
                keyAlias = releaseSigningValues.getValue("keyAlias")
                keyPassword = releaseSigningValues.getValue("keyPassword")
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = true
            }
        }
    }

    buildTypes {
        // Google's OAuth verification and Meta's App Review (approved 2026-11-29) both passed, so YouTube's
        // and Facebook's "connect account" ship in every build since 1.3 (4).
        debug {
            buildConfigField("boolean", "YOUTUBE_ACCOUNT_CONNECTION", "true")
            buildConfigField("boolean", "FACEBOOK_ACCOUNT_CONNECTION", "true")
            buildConfigField("boolean", "YOUTUBE_COMMENTS", "true")
            buildConfigField("String", "FACEBOOK_LOGIN_CONFIG_ID", "\"$facebookDebugLoginConfigId\"")
        }
        release {
            buildConfigField("boolean", "YOUTUBE_ACCOUNT_CONNECTION", "true")
            buildConfigField("boolean", "FACEBOOK_ACCOUNT_CONNECTION", "true")
            // Off until Google raises the YouTube API quota: every user shares 10,000 units a day, and
            // when they run out nobody can start a YouTube broadcast (see mobile/YOUTUBE_QUOTA_REQUEST.md).
            buildConfigField("boolean", "YOUTUBE_COMMENTS", "false")
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    sourceSets["main"].jniLibs.directories.add("build/generated/rustJniLibs")

    packaging {
        jniLibs {
            // librtmp2 is statically linked into our JNI library; cargo-ndk also emits
            // the crate's standalone cdylib, which is not loaded by the app.
            excludes += "**/liblibrtmp2-*.so"
        }
    }
}

val buildRustRelay = tasks.register<Exec>("buildRustRelay") {
    group = "build"
    description = "Builds the arm64 Android RTMP relay core with cargo-ndk."
    workingDir(rootProject.projectDir)
    commandLine(
        "sh",
        rootProject.file("scripts/build-rust.sh").absolutePath,
        layout.buildDirectory.dir("generated/rustJniLibs").get().asFile.absolutePath,
    )
    inputs.files(
        rootProject.file("scripts/build-rust.sh"),
        rootProject.file("../relay-core/Cargo.toml"),
        rootProject.file("../relay-core/Cargo.lock"),
        rootProject.fileTree("../relay-core/src"),
        rootProject.fileTree("../relay-core/vendor/librtmp2/src"),
    )
    outputs.dir(layout.buildDirectory.dir("generated/rustJniLibs"))
}

tasks.named("preBuild").configure {
    dependsOn(buildRustRelay)
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.06.00")

    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    // Google Play's rating card after a good broadcast (see ReviewMoment).
    implementation("com.google.android.play:review:2.0.2")
    // Facebook's login page and broadcast pages open in a Custom Tab (no Facebook SDK).
    implementation("androidx.browser:browser:1.9.0")
    // Turns a heavy test video into what DJI Fly sends (see TestVideoConverter).
    implementation("androidx.media3:media3-common:1.11.1")
    implementation("androidx.media3:media3-effect:1.11.1")
    implementation("androidx.media3:media3-transformer:1.11.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
