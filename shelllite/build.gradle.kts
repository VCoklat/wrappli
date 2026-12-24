// The template for "Save APK for Android 5": a small app of its own, separate from :shell, so that
// Android 5 costs nothing to the Android 9+ template. Framework classes only (no AndroidX).
plugins {
    alias(libs.plugins.android.application)
}

android {
    // Class names live under this namespace and are never rewritten.
    namespace = "net.wzmn.wrappli.lite"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        // The same placeholder as :shell: the on-device engine rewrites it per app.
        applicationId = "net.wzmn.wrappli.template"
        minSdk = 21
        // 34: no forced edge-to-edge (35+), which a plain framework activity would have to handle.
        targetSdk = 34
        versionCode = 1
        versionName = "1"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Left unsigned: the manager signs each generated app on the device.
            signingConfig = null
            vcsInfo.include = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // `:shelllite:lintRelease` (CI) fails on a call Android 5 does not have.
    lint {
        checkReleaseBuilds = false
        abortOnError = true
        checkOnly += "NewApi"
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    implementation(project(":webmanifest"))
}
