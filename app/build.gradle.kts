import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

fun properties(file: File) = Properties().apply { if (file.exists()) file.inputStream().use(::load) }
val version = properties(rootDir.resolve("version.properties"))
// KetChi's own key lives outside this folder, so it can't end up on GitHub.
val keyFolder = File(System.getenv("KETCHI_KEY") ?: "$rootDir/../KetChi-key")

android {
    namespace = "app.ketchi"
    compileSdk = 36
    buildToolsVersion = "35.0.1"
    ndkVersion = "27.3.13750724"

    defaultConfig {
        applicationId = "app.ketchi"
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
    }
    val ketchi = signingConfigs.create("ketchi") {
        storeFile = keyFolder.resolve("ketchi.p12")
        storePassword = properties(keyFolder.resolve("key.properties")).getProperty("password")
        keyAlias = "ketchi"
        keyPassword = storePassword
        // The older kinds are for phones whose installer still looks for them.
        enableV1Signing = true
        enableV2Signing = true
        enableV3Signing = true
    }
    buildTypes {
        // A separate app, so trying something out never touches the real one or its messages.
        debug { applicationIdSuffix = ".test" }
        release {
            signingConfig = ketchi.takeIf { it.storeFile!!.exists() }
            // Leaves out what KetChi doesn't use of its libraries.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "keep.pro")
        }
        // Just like the release, but a separate app: for trying a version on a phone whose KetChi is in use.
        create("trial") {
            initWith(getByName("release"))
            applicationIdSuffix = ".test"
        }
    }
    buildFeatures {
        buildConfig = true
        viewBinding = true
    }
    // Only for phones with 64-bit Android, which nearly all are. Add x86_64 here for emulators.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
        }
    }
    packaging {
        // Packed libraries would be a smaller download, but Android keeps an unpacked copy too: a third more space
        // on phones that are often full.
        jniLibs {
            useLegacyPackaging = false
            excludes += listOf("**/libiroh.so", "**/libiroh_relay.so") // by-products; libketchi_android.so has both inside
        }
        resources { excludes += listOf("kotlin/**", "META-INF/*.version", "DebugProbesKt.bin") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // A library brings in an old Fragment version, but this app has no fragments.
    lint { disable += "InvalidFragmentVersionForActivityResult" }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-ui:1.6.1")
    // Makes a smaller copy of the movie for a partner with slow internet.
    implementation("androidx.media3:media3-transformer:1.6.1")
    // For our version of the player's own menu.
    implementation("androidx.recyclerview:recyclerview:1.3.0")
    // Video calls. BSD licence, see THIRD_PARTY.md.
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    // Plays what Android can't. LGPL 2.1, see THIRD_PARTY.md.
    implementation("org.videolan.android:libvlc-all:3.7.8")
}

val buildRust by tasks.registering(Exec::class) {
    description = "Builds the Rust library for phones."
    workingDir = rootDir.resolve("rust")
    environment("ANDROID_NDK_HOME", android.ndkDirectory.path)
    // Otherwise the app would contain the name of whoever built it, in the paths Rust notes for errors.
    val home = System.getProperty("user.home")
    environment("CARGO_ENCODED_RUSTFLAGS", "--remap-path-prefix=$home=~\u001f--remap-path-prefix=$rootDir=ketchi")
    // -Pquick: only for newer phones and less optimised, to try something. release.sh never uses it.
    val quick = project.hasProperty("quick")
    // cargo-ndk keeps a library that is newer than its own, so a quick one would end up in a release.
    doFirst { fileTree("src/main/jniLibs") { include("**/libketchi_android.so") }.forEach { it.delete() } }
    // Android Studio doesn't always have cargo on its PATH.
    commandLine(
        "$home/.cargo/bin/cargo", "ndk",
        *(if (quick) arrayOf("-t", "arm64-v8a") else arrayOf("-t", "arm64-v8a", "-t", "armeabi-v7a")),
        "-P", "30", "-o", "../app/src/main/jniLibs",
        "build", "--profile", if (quick) "quick" else "release", "--locked", "-p", "ketchi-android",
    )
}
tasks.named("preBuild") { dependsOn(buildRust) }
