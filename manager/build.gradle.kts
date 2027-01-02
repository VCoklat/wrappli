import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val managerMinSdk = (findProperty("wrappli.minSdk") as String?)?.toInt() ?: 28

android {
    namespace = "net.wzmn.wrappli.manager"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "net.wzmn.wrappli"
        // 28 (Android 9) by default; -Pwrappli.minSdk=22 for the Android 5.1+ build.
        minSdk = managerMinSdk
        targetSdk = 36
        versionCode = 59
        // Only for test builds: a newer number, so a launcher that keeps old icons draws them again.
        (findProperty("wrappli.versionCode") as String?)?.let { versionCode = it.toInt() }
        versionName = "0.1.14"
        (findProperty("wrappli.versionName") as String?)?.let { versionName = it }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            // (Not in :shell: what the engine looks up by name in the template would go.)
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            vcsInfo.include = false
            // Release signing comes from keystore.properties (git-ignored), see docs/RELEASING.md.
            signingConfig = releaseSigning()
        }
        // The release build (R8 and all), as a separate app signed with the debug key, to check on
        // a phone that shrinking broke nothing, next to the installed manager.
        create("smoke") {
            initWith(getByName("release"))
            applicationIdSuffix = ".smoke"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = managerMinSdk < 26
    }

    buildFeatures { compose = true }

    androidResources {
        // The libraries bring their texts in 80 languages; the app has these.
        localeFilters += listOf("en", "ar", "de", "es", "fa", "fr", "hi", "in", "it", "iw", "ja", "ko", "nl", "pl", "pt", "ru", "tr", "uk", "vi", "zh-rCN", "zh-rTW")
        // Android 13+ lists the app's languages in its per-app language setting.
        generateLocaleConfig = true
    }

    packaging {
        resources {
            // Several jars carry these; they are not needed at runtime.
            excludes += listOf(
                "META-INF/versions/*/OSGI-INF/MANIFEST.MF", "META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA",
                // Duplicate license files of several jars. TODO: show third-party licenses in an About screen.
                "META-INF/LICENSE*", "META-INF/NOTICE*",
                // ARSCLib's copies of Android's own resource tables, to look up names. The engine writes by number.
                "frameworks/**", "arsclib.properties",
            )
        }
    }

    // The Android 9 test build has Android 10-only calls left (local/tv-minsdk28-lint.txt).
    // Pass -Pwrappli.checkApi=true (used by CI) to enforce zero unguarded NewApi calls.
    lint {
        if (findProperty("wrappli.checkApi") == "true") {
            checkOnly += "NewApi"
            error += "NewApi"
            abortOnError = true
            checkReleaseBuilds = true
        } else {
            checkReleaseBuilds = false
            abortOnError = false
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

/**
 * Signing config from the properties file named by `WRAPPLI_KEYSTORE`, else `keystore.properties`
 * in the project; null (unsigned release) when there is none. `storeFile` is relative to that file.
 */
fun releaseSigning(): com.android.build.api.dsl.ApkSigningConfig? {
    val f = System.getenv("WRAPPLI_KEYSTORE")?.let(::File) ?: rootProject.file("keystore.properties")
    if (!f.exists()) return null
    val p = Properties().apply { f.inputStream().use { load(it) } }
    return android.signingConfigs.create("release") {
        storeFile = f.absoluteFile.parentFile.resolve(p.getProperty("storeFile"))
        storePassword = p.getProperty("storePassword")
        keyAlias = p.getProperty("keyAlias")
        keyPassword = p.getProperty("keyPassword")
        // Android 5.1 and 6 only verify APK Signature Scheme v1; Android 7+ uses v2/v3.
        enableV1Signing = managerMinSdk < 24
        enableV2Signing = true
        enableV3Signing = true
    }
}

/** Puts the release build of a template module into manager's assets under [assetName]. */
abstract class CopyShellTemplate : DefaultTask() {
    @get:InputDirectory abstract val apkDir: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Input abstract val assetName: Property<String>

    @TaskAction fun copy() {
        val apk = apkDir.get().asFile.listFiles { f -> f.extension == "apk" }!!.single()
        val out = outputDir.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        apk.copyTo(File(out, assetName.get()))
    }
}

val copyShellTemplate = tasks.register<CopyShellTemplate>("copyShellTemplate") {
    dependsOn(":shell:assembleRelease")
    apkDir.set(project(":shell").layout.buildDirectory.dir("outputs/apk/release"))
    assetName.set("template.apk")
}

// The small template behind "Save APK for Android 5" (and native builds on Android 5.1-8).
val copyLiteTemplate = tasks.register<CopyShellTemplate>("copyLiteTemplate") {
    dependsOn(":shelllite:assembleRelease")
    apkDir.set(project(":shelllite").layout.buildDirectory.dir("outputs/apk/release"))
    assetName.set("template-legacy.apk")
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(copyShellTemplate, CopyShellTemplate::outputDir)
        variant.sources.assets?.addGeneratedSourceDirectory(copyLiteTemplate, CopyShellTemplate::outputDir)
    }
}

dependencies {
    if (managerMinSdk < 26) coreLibraryDesugaring(libs.desugar.jdk.libs.nio)
    implementation(project(":apkengine"))
    implementation(project(":webmanifest"))
    if (managerMinSdk < 24) {
        implementation(platform(libs.compose.bom.legacy))
        implementation(libs.activity.compose.legacy)
    } else {
        implementation(platform(libs.compose.bom))
        implementation(libs.activity.compose)
    }
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.profileinstaller)
    implementation(libs.coroutines.android)
    implementation(libs.xz)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    // The newer one needs Android 7.
    implementation(if (managerMinSdk < 24) libs.webkit.legacy else libs.webkit)
    testImplementation(libs.junit)
}
