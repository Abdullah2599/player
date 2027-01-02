plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.boobplayer"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "app.boobplayer"
        minSdk = 26
        targetSdk = 36
        versionCode = 6
        versionName = "0.6"
    }

    // One APK per ABI: phones and 64-bit TVs (arm64), 32-bit ARM TVs (armeabi-v7a), emulator (x86_64).
    // Limit a build with -PboobAbis=armeabi-v7a (or arm64-v8a, x86_64, comma separated).
    val boobAbis = providers.gradleProperty("boobAbis").orNull
        ?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
        ?: listOf("arm64-v8a", "armeabi-v7a", "x86_64")
    splits { abi { isEnable = true; reset(); include(*boobAbis.toTypedArray()); isUniversalApk = false } }

    // Sideloaded only, so the local debug key is enough. A store release needs its own key.
    buildTypes { release { signingConfig = signingConfigs.getByName("debug") } }

    // The desktop player's shaders, used as they are
    sourceSets["main"].assets.srcDir("../../shaders")

    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.02.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
