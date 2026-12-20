pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "OmniFiles"
include(
    ":app",
    ":core:fs", ":core:jobs", ":core:net", ":core:ui", ":core:vault",
    ":feature:archive", ":feature:browser", ":feature:cleaner", ":feature:home", ":feature:office", ":feature:security", ":feature:tools", ":feature:vault", ":feature:viewer",
)
