plugins { id("com.android.application") }

android {
    namespace = "app.boobplayer.speedtest"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig { applicationId = "app.boobplayer.speedtest"; minSdk = 26; targetSdk = 36; versionCode = 1; versionName = "1" }
    splits { abi { isEnable = true; reset(); include("arm64-v8a", "x86_64"); isUniversalApk = false } }
    buildTypes { release { signingConfig = signingConfigs.getByName("debug") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
