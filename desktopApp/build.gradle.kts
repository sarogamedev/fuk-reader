import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.util.Properties

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose)
}
kotlin { jvmToolchain(17) }
dependencies {
    implementation(project(":ui"))
    implementation(compose.desktop.currentOs)
    implementation(libs.coroutines.swing)
}

// Google's client ID for installed apps, from local.properties (never committed). See docs/GOOGLE_SETUP.md.
val local = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
val oauth by tasks.registering {
    val id = local.getProperty("google.desktop.clientId", ""); val secret = local.getProperty("google.desktop.clientSecret", "")
    val out = layout.buildDirectory.dir("oauth")
    inputs.property("id", id); inputs.property("secret", secret); outputs.dir(out)
    doLast { out.get().file("oauth.properties").asFile.writeText("clientId=$id\nclientSecret=$secret\n") }
}
sourceSets.main { resources.srcDir(oauth) }

compose.desktop {
    application {
        mainClass = "app.fukreader.desktop.MainKt"
        // Homebrew's Java links to Homebrew libraries, so an app packaged with it only runs on this Mac.
        // Point packaging.jdk in local.properties at another JDK 17 (such as Amazon Corretto) to share the .dmg.
        local.getProperty("packaging.jdk")?.let { javaHome = it }
        jvmArgs("-Xmx1200m", "-XX:+UseZGC")
        if (System.getProperty("os.name").startsWith("Mac")) jvmArgs("--add-opens=java.desktop/sun.lwawt.macosx=ALL-UNNAMED")
        if (project.hasProperty("simulate")) jvmArgs("-Dfukreader.drive=http://127.0.0.1:8099")
        // Not "check": every project has a task of that name, and Gradle counts tasks as properties.
        if (project.hasProperty("measure")) jvmArgs("-Dfukreader.measure=${project.property("measure")}")
        if (project.hasProperty("line")) jvmArgs("-Dfukreader.measure.line=1")
        if (project.hasProperty("only")) jvmArgs("-Dfukreader.measure.only=${project.property("only")}")
        if (project.hasProperty("series")) jvmArgs("-Dfukreader.measure.series=${project.property("series")}")
        if (project.hasProperty("profile")) jvmArgs("-Dfukreader.profile=1")
        if (project.hasProperty("perf")) jvmArgs("-Dfukreader.perf=${project.property("perf")}", "-Xlog:gc:file=build/gc.log", "-Xlog:safepoint:file=build/safepoint.log")
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Exe) // each is made on its own system
            packageName = "FUK READER"
            packageVersion = "1.6.1"
            // crypto.ec: without it the bundled Java cannot speak TLS to Google.
            modules("java.sql", "java.naming", "java.management", "jdk.httpserver", "jdk.unsupported", "jdk.crypto.ec")
            fileAssociation("application/vnd.comicbook+zip", "cbz", "Comic Book Archive")
            fileAssociation("application/vnd.comicbook-rar", "cbr", "Comic Book Archive")
            macOS {
                bundleID = "saro.app.fukreader"
                dockName = "FU#K READER"
                iconFile.set(project.file("icon.icns"))
            }
            windows {
                iconFile.set(project.file("icon.ico"))
                perUserInstall = true; dirChooser = true; menu = true; shortcut = true
                // Never change this: it is how an installer knows the version it replaces.
                upgradeUuid = "d14b7711-ea27-4ec5-bc43-2878d7889ed3"
            }
        }
    }
}
