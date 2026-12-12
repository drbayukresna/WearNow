import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

val localKeystoreProps = Properties().apply {
    val propsFile = rootProject.file("keystore.properties")
    if (propsFile.exists()) {
        propsFile.inputStream().use { load(it) }
    }
}

fun resolveConfigValue(key: String): String? {
    val prop = (project.findProperty(key) as? String)?.takeIf { it.isNotBlank() }
    if (prop != null) return prop
    val env = System.getenv(key)?.takeIf { it.isNotBlank() }
    if (env != null) return env
    return localKeystoreProps.getProperty(key)?.takeIf { it.isNotBlank() }
}

val otaVersionCode = resolveConfigValue("OTA_VERSION_CODE")?.toIntOrNull() ?: 1
val otaVersionName = resolveConfigValue("OTA_VERSION_NAME") ?: "1.0.0"
val otaGithubOwner = resolveConfigValue("OTA_GITHUB_OWNER") ?: "drbayukresna"
val otaGithubRepo = resolveConfigValue("OTA_GITHUB_REPO") ?: "WearNow"

val releaseKeystorePath = resolveConfigValue("KEYSTORE_FILE")
val releaseKeystoreFile = releaseKeystorePath?.let { path ->
    val direct = file(path)
    if (direct.exists()) direct else rootProject.file(path)
}
val releaseKeystorePassword = resolveConfigValue("KEYSTORE_PASSWORD")
val releaseKeyAlias = resolveConfigValue("KEY_ALIAS")
val releaseKeyPassword = resolveConfigValue("KEY_PASSWORD")
val hasReleaseSigning = releaseKeystoreFile != null &&
    releaseKeystoreFile.exists() &&
    !releaseKeystorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()

android {
    namespace = "com.wearos.ancsbridge"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.wearos.ancsbridge"
        minSdk = 33 // Wear OS 4
        targetSdk = 35
        versionCode = otaVersionCode
        versionName = otaVersionName

        buildConfigField("String", "OTA_GITHUB_OWNER", "\"$otaGithubOwner\"")
        buildConfigField("String", "OTA_GITHUB_REPO", "\"$otaGithubRepo\"")
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        dex {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/INDEX.LIST"
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            excludes += "org/bouncycastle/pqc/**"
            excludes += "org/bouncycastle/x509/**"
        }
    }
}

dependencies {
    // WhatsApp Multi-Device Standalone Engine (Option B)
    implementation(files("libs/tether-core-release.aar"))
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.80")
    implementation("com.squareup.wire:wire-runtime:5.3.3")
    implementation("org.whispersystems:curve25519-java:0.5.0")
    implementation("org.whispersystems:signal-protocol-java:2.8.1")
    // Wear OS
    implementation("com.google.android.gms:play-services-wearable:18.2.0")

    // Compose for Wear OS
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.wear.compose:compose-material3:1.0.0-alpha29")
    implementation("androidx.wear.compose:compose-foundation:1.4.1")
    implementation("androidx.wear.compose:compose-navigation:1.4.1")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Activity + Lifecycle
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")

    // Room
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")

    // Core
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.concurrent:concurrent-futures:1.2.0")

    // Wear Tiles & ProtoLayout
    implementation("androidx.wear.tiles:tiles:1.4.1")
    implementation("androidx.wear.protolayout:protolayout:1.2.1")
    implementation("androidx.wear.protolayout:protolayout-material:1.2.1")
    implementation("androidx.wear.protolayout:protolayout-expression:1.2.1")

    // Wear Watchface Complications
    implementation("androidx.wear.watchface:watchface-complications-data-source-ktx:1.2.1")

    // QR Code
    implementation("com.google.zxing:core:3.5.3")

    // Testing
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
