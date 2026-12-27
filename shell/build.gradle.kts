plugins {
    alias(libs.plugins.android.application)
}

android {
    // Android 13+ lists the app's languages in its per-app language setting.
    androidResources { generateLocaleConfig = true }
    // Class names live under this namespace and are never rewritten.
    namespace = "net.wzmn.wrappli.shell"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        // Placeholder package. The on-device engine rewrites every manifest value that starts
        // with it, so it must not be a prefix of the namespace above.
        applicationId = "net.wzmn.wrappli.template"
        // 28 (Android 9) minimum for the full template; Android 5.1-8 uses :shelllite (template-legacy.apk).
        minSdk = ((findProperty("wrappli.minSdk") as String?)?.toInt() ?: 28).coerceAtLeast(28)
        targetSdk = 36
        versionCode = 1
        versionName = "1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Left unsigned: the manager re-signs each generated app on the device.
            signingConfig = null
            vcsInfo.include = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The Android 9 test build has Android 10-only calls left (local/tv-minsdk28-lint.txt).
    lint { checkReleaseBuilds = false; abortOnError = false }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    implementation(project(":webmanifest"))
    // Installs src/main/baseline-prof.txt on phones where the app was sideloaded.
    implementation(libs.profileinstaller)
    // Android's standard pull-to-refresh.
    implementation(libs.swiperefresh)
    // Client hints (navigator.userAgentData, Sec-CH-UA): the "Android WebView" brand -> Chromium.
    implementation(libs.webkit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}
