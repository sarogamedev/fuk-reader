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
        applicationId = "saro.app.fukreader"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.compileSdk.get().toInt()
        versionCode = 11
        versionName = "1.6.1"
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
// Android compiles an installed app ahead of time only if it finds a profile. The standard build puts one where Google Play
// and the profile installer look, which helps a day later at best. Android 15, and 14 with updates, also reads this path at install,
// so an app installed from a file starts out compiled.
abstract class InstallProfile : DefaultTask() {
    @get:InputFiles abstract val rules: ConfigurableFileCollection
    @get:InputFiles abstract val dex: ConfigurableFileCollection
    @get:OutputDirectory abstract val out: DirectoryProperty
    @TaskAction fun write() {
        val text = rules.asFileTree.files.single { it.name == "baseline-prof.txt" }
        val profile = com.android.tools.profgen.HumanReadableProfile(text, com.android.tools.profgen.Diagnostics { }) ?: throw GradleException("The compile profile could not be read")
        val files = dex.asFileTree.files.filter { it.extension == "dex" }.sortedBy { it.name }.map { com.android.tools.profgen.DexFile(it) }
        val target = out.get().file("art-profile/baseline.prof").asFile.apply { parentFile.mkdirs() }
        target.outputStream().use { com.android.tools.profgen.ArtProfile(profile, com.android.tools.profgen.ObfuscationMap.Empty, files).save(it, com.android.tools.profgen.ArtProfileSerializer.V0_1_5_S) }
    }
}
androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    val task = tasks.register<InstallProfile>("installProfile") {
        dependsOn("compileReleaseArtProfile", "minifyReleaseWithR8")
        rules.from(layout.buildDirectory.dir("intermediates/combined_art_profile/release")); dex.from(layout.buildDirectory.dir("intermediates/dex/release/minifyReleaseWithR8"))
    }
    variant.sources.assets?.addGeneratedSourceDirectory(task, InstallProfile::out)
}

dependencies {
    implementation(project(":ui"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.work)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.play.auth)
    implementation(libs.okio)
    implementation(libs.sqldelight.android)
    implementation(libs.coroutines.android)
    implementation(libs.coroutines.play)
}
