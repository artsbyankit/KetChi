import java.io.File
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Phone and TV always have the same version, so everyone can see whether they belong together.
val version = Properties().apply { rootDir.resolve("version.properties").inputStream().use(::load) }

// The same key as the phone app. Whoever builds without it gets an app that is signed for testing.
val keyFolder = (System.getenv("KETCHI_KEY")?.let(::File) ?: rootDir.resolve("../KetChi-key"))
val hasKey = keyFolder.resolve("ketchi.p12").exists() && !project.hasProperty("tvTest")

android {
    namespace = "app.ketchi.tv"
    compileSdk = 36
    buildToolsVersion = "35.0.1"

    defaultConfig {
        applicationId = "app.ketchi.tv"
        // With -PtvTest it is a second app next to the real one, with its own connection.
        if (project.hasProperty("tvTest")) applicationIdSuffix = ".test"
        minSdk = 30 // Android 11
        targetSdk = 35
        versionCode = version.getProperty("code").toInt()
        versionName = version.getProperty("name")
        // Finding subtitles online needs a key from OpenSubtitles.com. It stays out of GitHub, too.
        val subtitlesKey = keyFolder.resolve("opensubtitles.txt").takeIf { it.exists() }?.readText()?.trim().orEmpty()
        val subtitlesAt = project.findProperty("subtitlesAt") as String? ?: "https://api.opensubtitles.com/api/v1"
        // Sealed with our signature, so it can't simply be read in the app's file, and doesn't open in a changed copy of KetChi.
        val signature = keyFolder.resolve("fingerprint.txt").takeIf { it.exists() }?.readText()?.trim().orEmpty()
        val pad = MessageDigest.getInstance("SHA-256").digest("subtitles $signature".toByteArray())
        val sealed = (if (project.hasProperty("subtitlesAt")) "test" else subtitlesKey).toByteArray()
            .mapIndexed { at, byte -> "%02x".format((byte.toInt() xor pad[at % pad.size].toInt()) and 0xFF) }.joinToString("")
        buildConfigField("String", "SUBTITLES_SEAL", "\"$sealed\"")
        buildConfigField("String", "SUBTITLES_AT", "\"$subtitlesAt\"")
        // For the connection from ../rust, once the TV uses it. Many TVs run 32-bit Android.
        // With -Ptv32 only those, which is half the size.
        ndk { abiFilters += if (project.hasProperty("tv32")) listOf("armeabi-v7a") else listOf("arm64-v8a", "armeabi-v7a") }
    }
    if (hasKey) signingConfigs.create("ketchi") {
        storeFile = keyFolder.resolve("ketchi.p12")
        storePassword = Properties().apply { keyFolder.resolve("key.properties").inputStream().use(::load) }.getProperty("password")
        keyAlias = "ketchi"
        keyPassword = storePassword
        enableV1Signing = true
        enableV2Signing = true
        enableV3Signing = true
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.getByName(if (hasKey) "ketchi" else "debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "keep.pro")
        }
        // A separate app, as on the phone: for trying a version beside the KetChi that is in use.
        create("trial") {
            initWith(getByName("release"))
            applicationIdSuffix = ".test"
        }
    }
    buildFeatures { buildConfig = true }
    sourceSets["main"].jniLibs.srcDir(rootDir.resolve("app/src/main/jniLibs"))
    packaging {
        jniLibs.excludes += listOf("**/libiroh.so", "**/libiroh_relay.so") // by-products, as in the phone app
        resources.excludes += listOf("kotlin/**", "META-INF/*.version", "DebugProbesKt.bin")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

// The phone app's own QR code and its one shape for play, pause and loading, read from there so that there is only one of
// each. See NOTES.md for what else should be shared.
val fromPhoneApp by tasks.registering(Sync::class) {
    from(rootDir.resolve("app/src/main/java")) { 
        include(
            listOf(
                "QrCode", "LoaderView",
                // The connection, exactly as between two phones.
                "Native", "Party", "PhoneLink", "PartnerMovie", "KeptMovie", "Pieces", "Mended", "WholeFile", "SkyColour", "MovieServer", "Planning", "Post", "Chat", "NextList", "VoiceShape", "Unfinished", "NearbySubtitles", "SubtitleFile", "Titles", "BlackBars", "Introduction", "Updates", "Ahead", "LighterCopy", "SecretNotes", "Hearts", "OnlineSubtitles", "SpokenWords",
            ).map { "app/ketchi/$it.kt" },
        )
    }
    filter { line: String -> if (line == "package app.ketchi") "$line\n\nimport app.ketchi.tv.BuildConfig\nimport app.ketchi.tv.R" else line }
    into(layout.buildDirectory.dir("from-phone-app"))
}
kotlin.sourceSets["main"].kotlin.srcDir(fromPhoneApp)
val loaderFromPhoneApp by tasks.registering(Sync::class) {
    from(rootDir.resolve("app/src/main/res")) { include("raw/loader.bin") }
    into(layout.buildDirectory.dir("res-from-phone-app"))
}
android.sourceSets["main"].res.srcDir(layout.buildDirectory.dir("res-from-phone-app"))
tasks.named("preBuild") { dependsOn(loaderFromPhoneApp, ":app:buildRust") }

// The same versions as the phone app.
dependencies {
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    // Makes a smaller copy of the movie for a partner with slow internet.
    implementation("androidx.media3:media3-transformer:1.6.1")
    implementation("androidx.media3:media3-ui:1.6.1")
    implementation("androidx.recyclerview:recyclerview:1.3.0")
}
