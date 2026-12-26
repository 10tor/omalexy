plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.omalexy.companion"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.omalexy.companion"
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    val releaseKeystorePath = System.getenv("OMALEXY_KEYSTORE_PATH")
    val releaseKeystorePassword = System.getenv("OMALEXY_KEYSTORE_PASSWORD")
    val releaseKeyAlias = System.getenv("OMALEXY_KEY_ALIAS")
    val releaseKeyPassword = System.getenv("OMALEXY_KEY_PASSWORD")
    val signingValues = listOf(releaseKeystorePath, releaseKeystorePassword, releaseKeyAlias, releaseKeyPassword)
    val anySigningSet = signingValues.any { !it.isNullOrBlank() }
    val hasReleaseSigning = signingValues.all { !it.isNullOrBlank() }
    if (anySigningSet && !hasReleaseSigning) {
        throw GradleException(
            "Incomplete release signing config: set all of OMALEXY_KEYSTORE_PATH, OMALEXY_KEYSTORE_PASSWORD, OMALEXY_KEY_ALIAS, and OMALEXY_KEY_PASSWORD."
        )
    }
    val releaseKeystoreFile = releaseKeystorePath?.takeIf { hasReleaseSigning }?.let { file(it) }
    if (releaseKeystoreFile != null && !releaseKeystoreFile.isFile) {
        throw GradleException("OMALEXY_KEYSTORE_PATH does not point to an existing file: ${releaseKeystoreFile.path}")
    }

    signingConfigs {
        if (releaseKeystoreFile != null) {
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
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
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
        viewBinding = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
}
