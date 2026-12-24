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

// Engine tests run against the real templates, built by :shell.
val shellApks = project(":shell").layout.buildDirectory.dir("outputs/apk")
tasks.test {
    dependsOn(":shell:assembleModernRelease", ":shell:assembleLegacyRelease")
    inputs.dir(shellApks)
    doFirst {
        fun apk(flavor: String) = shellApks.get().dir("$flavor/release").asFile
            .listFiles { f -> f.extension == "apk" }!!.single().absolutePath
        systemProperty("wrappli.templateApk", apk("modern"))
        systemProperty("wrappli.legacyTemplateApk", apk("legacy"))
    }
    System.getenv("ANDROID_HOME")?.let { systemProperty("wrappli.androidHome", it) }
}
