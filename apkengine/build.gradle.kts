import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(libs.arsclib)
    implementation(libs.apksig)
    implementation(libs.bcpkix)
    testImplementation(libs.junit)
}

// Engine tests run against the real templates, built by :shell and :shelllite.
val shellApkDir = project(":shell").layout.buildDirectory.dir("outputs/apk/release")
val liteApkDir = project(":shelllite").layout.buildDirectory.dir("outputs/apk/release")
tasks.test {
    dependsOn(":shell:assembleRelease")
    inputs.dir(shellApkDir)
    dependsOn(":shelllite:assembleRelease")
    inputs.dir(liteApkDir)
    doFirst {
        val apk = shellApkDir.get().asFile.listFiles { f -> f.extension == "apk" }!!.single()
        systemProperty("wrappli.templateApk", apk.absolutePath)
        val lite = liteApkDir.get().asFile.listFiles { f -> f.extension == "apk" }!!.single()
        systemProperty("wrappli.legacyTemplateApk", lite.absolutePath)
    }
    System.getenv("ANDROID_HOME")?.let { systemProperty("wrappli.androidHome", it) }
}
