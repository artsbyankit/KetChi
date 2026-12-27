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
        release { signingConfig = ketchi.takeIf { it.storeFile!!.exists() } }
    }
    buildFeatures {
        buildConfig = true
        viewBinding = true
    }
    // One app file per kind of phone, or each phone would need room for both. Some cheaper phones run 32-bit Android
    // on a 64-bit chip. Add x86_64 here and below for emulators.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
        }
    }
    // Packed libraries make a much smaller download. Android unpacks them when it installs the app.
    packaging { jniLibs { useLegacyPackaging = true } }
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
    // Android Studio doesn't always have cargo on its PATH.
    commandLine(
        "$home/.cargo/bin/cargo", "ndk",
        "-t", "arm64-v8a", "-t", "armeabi-v7a", "-P", "30", "-o", "../app/src/main/jniLibs",
        "build", "--release", "--locked", "-p", "ketchi-android",
    )
}
tasks.named("preBuild") { dependsOn(buildRust) }
