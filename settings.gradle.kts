pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "Galvanizer"
include(":galvanizer-bar", ":galvanizer-bar-demo", ":galvanizer-core", ":galvanizer-mapper-slm", ":galvanizer-android", ":galvanizer-sample")
