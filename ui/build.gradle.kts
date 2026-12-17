plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose)
    alias(libs.plugins.android.kmp.library)
}

kotlin {
    jvmToolchain(17)
    jvm("desktop")
    androidLibrary {
        namespace = "app.fukreader.ui"
        compileSdk = libs.versions.compileSdk.get().toInt()
        minSdk = libs.versions.minSdk.get().toInt()
        androidResources.enable = true
    }
    sourceSets {
        commonMain.dependencies {
            api(project(":engine"))
            api(compose.runtime)
            api(compose.foundation)
            api(compose.animation)
            api(compose.ui)
            implementation(compose.components.resources)
        }
        androidMain.dependencies { implementation(libs.androidx.activity.compose) }
        val desktopMain by getting { dependencies { implementation(compose.desktop.currentOs) } }
        val desktopTest by getting {
            dependencies {
                implementation(kotlin("test-junit"))
                implementation(project(":devtools"))
                implementation(libs.sqldelight.jvm)
                implementation(libs.ktor.client.okhttp)
            }
        }
    }
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
}

compose.resources { packageOfResClass = "app.fukreader.ui.res" }
