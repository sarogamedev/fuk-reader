pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositories { google(); mavenCentral() }
}
rootProject.name = "fuk-reader"
include(":engine", ":ui", ":androidApp", ":desktopApp", ":devtools")
