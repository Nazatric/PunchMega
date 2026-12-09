import com.android.build.OutputFile
import com.android.build.gradle.internal.api.ApkVariantOutputImpl

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}
android {
    namespace = "com.punchmega"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { applicationId = "com.punchmega"; minSdk = 29; targetSdk = 36; versionCode = 1; versionName = "1.0" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    val keystorePath = System.getenv("KEYSTORE_FILE")
    val hasKeystore = !keystorePath.isNullOrBlank() && file(keystorePath).isFile
    signingConfigs {
        create("release") {
            if (hasKeystore) {
                storeFile = file(keystorePath!!)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasKeystore) signingConfig = signingConfigs.getByName("release")
        }
    }
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a")
            isUniversalApk = true
        }
    }
    applicationVariants.all {
        val variant = this
        outputs.all {
            val output = this as ApkVariantOutputImpl
            val abi = output.getFilter(OutputFile.ABI)
            output.versionCodeOverride = variant.versionCode * 10 + when (abi) { "armeabi-v7a" -> 1; "arm64-v8a" -> 2; else -> 0 }
            if (variant.buildType.name == "release") {
                val suffix = when (abi) { "armeabi-v7a" -> "arm32"; "arm64-v8a" -> "arm64"; else -> "universal" }
                output.outputFileName = "PunchMega-v${variant.versionName}-$suffix-release.apk"
            }
        }
    }
}
dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui); implementation(libs.compose.material3); implementation(libs.compose.icons)
    implementation(libs.navigation.compose); implementation(libs.activity.compose); implementation(libs.lifecycle.viewmodel); implementation(libs.lifecycle.viewmodel.compose); implementation(libs.lifecycle.compose); implementation(libs.core.ktx)
    implementation(libs.room.runtime); implementation(libs.room.ktx); ksp(libs.room.compiler)
    implementation(libs.datastore); implementation(libs.serialization); implementation(libs.coroutines); implementation(libs.okhttp)
    testImplementation(libs.junit); testImplementation(libs.mockwebserver)
}
