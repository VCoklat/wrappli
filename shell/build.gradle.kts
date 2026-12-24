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
        // 29 (Android 10). -Pwrappli.minSdk=28 only for a local test build on an Android 9 TV; never released.
        minSdk = (findProperty("wrappli.minSdk") as String?)?.toInt() ?: 28
        targetSdk = 36
        versionCode = 1
        versionName = "1"
    }

    // Two templates: "modern" is what Wrappli installs on the phone it runs on; "legacy" is the one
    // "Save APK for Android 5" writes, for an older device (libraries held at their last minSdk 21 release).
    flavorDimensions += "android"
    productFlavors {
        create("modern") { dimension = "android" }
        create("legacy") {
            dimension = "android"
            minSdk = 21
        }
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
        // For the legacy template: java.util classes that Android 5 to 7 do not have (also used by jsoup).
        isCoreLibraryDesugaringEnabled = true
    }

    // The Android 9 test build has Android 10-only calls left (local/tv-minsdk28-lint.txt).
    // CI runs `lintLegacyRelease -Pwrappli.newApiGate` so that nothing newer than Android 5 slips in unguarded.
    lint {
        checkReleaseBuilds = false
        val gate = findProperty("wrappli.newApiGate") != null
        abortOnError = gate
        if (gate) { checkOnly += "NewApi"; textReport = true }
    }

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
    "modernImplementation"(libs.webkit)
    "legacyImplementation"(libs.webkit.legacy)
    coreLibraryDesugaring(libs.desugar)
}
