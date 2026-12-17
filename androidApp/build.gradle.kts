import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose)
}
kotlin { jvmToolchain(17) }

val local = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    namespace = "app.fukreader"
    compileSdk = libs.versions.compileSdk.get().toInt()
    signingConfigs {
        local.getProperty("release.storeFile")?.let { path ->
            create("own") { storeFile = rootProject.file(path); storePassword = local.getProperty("release.storePassword"); keyAlias = local.getProperty("release.keyAlias"); keyPassword = local.getProperty("release.keyPassword") }
        }
    }
    defaultConfig {
        applicationId = "app.fukreader"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.compileSdk.get().toInt()
        versionCode = 1
        versionName = "1.0.0"
        // "-Psimulate" builds an app that reads from the simulated Drive on this computer (devtools serve).
        val simulate = project.hasProperty("simulate")
        buildConfigField("String", "SIMULATED_DRIVE", if (simulate) "\"http://10.0.2.2:8099\"" else "\"\"")
        manifestPlaceholders["cleartext"] = simulate.toString()
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Your own key if local.properties names one, else this computer's debug key: fine for sideloading.
            signingConfig = signingConfigs.findByName("own") ?: signingConfigs.getByName("debug")
        }
    }
    buildFeatures { buildConfig = true }
}
dependencies {
    implementation(project(":ui"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.work)
    implementation(libs.play.auth)
    implementation(libs.okio)
    implementation(libs.sqldelight.android)
    implementation(libs.coroutines.android)
    implementation(libs.coroutines.play)
}
