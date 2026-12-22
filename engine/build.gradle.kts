plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.sqldelight)
}

kotlin {
    jvmToolchain(17)
    jvm("desktop")
    androidLibrary {
        namespace = "app.fukreader.engine"
        compileSdk = libs.versions.compileSdk.get().toInt()
        minSdk = libs.versions.minSdk.get().toInt()
    }
    sourceSets {
        commonMain.dependencies {
            api(libs.coroutines.core)
            api(libs.okio)
            implementation(libs.serialization.json)
            api(libs.ktor.client.core)
            api(libs.sqldelight.runtime)
            implementation(libs.sqldelight.coroutines)
        }
        // Code shared by the two JVM-family platforms (zlib, OkHttp).
        val jvmShared by creating {
            dependsOn(commonMain.get())
            dependencies { implementation(libs.ktor.client.okhttp); implementation(libs.junrar) }
        }
        val desktopMain by getting {
            dependsOn(jvmShared)
            dependencies { implementation(libs.sqldelight.jvm); implementation(libs.jna.platform) }
        }
        androidMain {
            dependsOn(jvmShared)
            dependencies { implementation(libs.sqldelight.android) }
        }
        val desktopTest by getting {
            dependencies {
                implementation(kotlin("test-junit"))
                implementation(libs.coroutines.test)
                implementation(project(":devtools"))
            }
        }
    }
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
}

sqldelight {
    databases.create("ComicDb") { packageName.set("app.fukreader.db") }
}
