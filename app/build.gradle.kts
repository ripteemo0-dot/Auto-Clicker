plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.imageclicker"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.imageclicker"
        minSdk = 29
        targetSdk = 35
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1 // naik otomatis tiap build
        versionName = "1.0"
        ndk { abiFilters += listOf("arm64-v8a") } // hanya arm64 supaya APK kecil
    }
    // tanda tangan tetap: tanpa ini tiap build GitHub pakai kunci acak, jadi update gagal "bentrok"
    signingConfigs {
        create("fixed") {
            storeFile = file("fixed.keystore")
            storeType = "pkcs12"
            storePassword = "imageclicker"
            keyAlias = "imageclicker"
            keyPassword = "imageclicker"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("fixed") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("org.opencv:opencv:4.9.0")
}
