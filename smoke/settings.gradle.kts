// A build of its own: it takes the plugin as a zip that is already built and never touches the root build.
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

rootProject.name = "chelper-smoke"
