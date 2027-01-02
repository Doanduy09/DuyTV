import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.duytv.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.duytv.app"
        minSdk = 24
        targetSdk = 34
        versionCode = 208
        versionName = "2.16.66"

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    val keystoreProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    val relStorePath = System.getenv("DUYTV_STORE_FILE") ?: keystoreProps.getProperty("storeFile")
    val relStorePass = System.getenv("DUYTV_STORE_PASSWORD") ?: keystoreProps.getProperty("storePassword")
    val relKeyAlias = System.getenv("DUYTV_KEY_ALIAS") ?: keystoreProps.getProperty("keyAlias")
    val relKeyPass = System.getenv("DUYTV_KEY_PASSWORD") ?: keystoreProps.getProperty("keyPassword")
    val hasReleaseKeystore = !relStorePath.isNullOrBlank() &&
        !relStorePass.isNullOrBlank() &&
        !relKeyAlias.isNullOrBlank() &&
        !relKeyPass.isNullOrBlank() &&
        rootProject.file(relStorePath).exists()

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file(relStorePath!!)
                storePassword = relStorePass
                keyAlias = relKeyAlias
                keyPassword = relKeyPass
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            applicationIdSuffix = ""
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

androidComponents {
    onVariants { variant ->
        variant.signingConfig.enableV1Signing.set(true)
        variant.signingConfig.enableV2Signing.set(true)
        variant.signingConfig.enableV3Signing.set(true)
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    // Jetpack Compose UI
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // TV Compose (Optimized for Android TV Leanback D-pad)
    implementation("androidx.tv:tv-foundation:1.0.0-alpha11")
    implementation("androidx.tv:tv-material:1.0.0")

    // Media3 ExoPlayer for HLS .m3u8 + MPEG-DASH .mpd + MediaSession (1.5.1 LTS: 16KB page-size safe)
    val media3Version = "1.5.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-exoplayer-hls:$media3Version")
    implementation("androidx.media3:media3-exoplayer-dash:$media3Version")
    implementation("androidx.media3:media3-effect:$media3Version")
    implementation("androidx.media3:media3-session:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-datasource-okhttp:$media3Version")

    // Foldable Hinge / Tabletop Flex Mode & Android TV Watch Next Channels
    implementation("androidx.window:window:1.3.0")
    implementation("androidx.tvprovider:tvprovider:1.0.0")

    // Jetpack Baseline Profiles (AOT pre-compilation for ~25-30% faster cold start on 2GB RAM TVs)
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")

    // Image loading
    implementation("io.coil-kt:coil-compose:2.7.0")

    // Network & JSON Parsing
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Unit Testing
    testImplementation("junit:junit:4.13.2")
}
