plugins {
    id("com.android.application") version "8.5.2"
    id("org.jetbrains.kotlin.android") version "2.0.20"
}

android {
    namespace = "qr.lab"
    compileSdk = 34
    defaultConfig {
        applicationId = "in.aryanapparels.pisfloor.scanlab"
        minSdk = 24
        targetSdk = 34
        versionCode = 2
        versionName = "1.1-lab"
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    }
    flavorDimensions += "edition"
    productFlavors {
        create("community") {
            dimension = "edition"
            applicationIdSuffix = ".community"
            resValue("string", "app_name", "ScanLab")
        }
        create("full") {
            dimension = "edition"
            resValue("string", "app_name", "PIS QR Lab")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    "fullImplementation"("com.microsoft.onnxruntime:onnxruntime-android:1.23.2")
    implementation("com.github.jenly1314.WeChatQRCode:opencv:2.4.0")
    runtimeOnly("com.github.jenly1314.WeChatQRCode:opencv-armv7a:2.4.0")
    runtimeOnly("com.github.jenly1314.WeChatQRCode:opencv-armv64:2.4.0")
    "fullImplementation"("com.dynamsoft:barcodereaderbundle:11.6.5000") {
        exclude(group = "androidx.camera")
    }
}
