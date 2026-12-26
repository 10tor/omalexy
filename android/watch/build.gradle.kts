plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.omalexy.watchbridge"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.omalexy.watchbridge"
        minSdk = 26
        targetSdk = 27
        versionCode = 1
        versionName = "0.1.0"
    }

    lint {
        // Watch Bridge is sideloaded (not distributed on Google Play); targetSdk=27 is intentional.
        disable += "ExpiredTargetSdkVersion"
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
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
}
