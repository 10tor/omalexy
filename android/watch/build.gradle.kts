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

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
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
