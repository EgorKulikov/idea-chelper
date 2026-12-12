// The walk of ../e2e/scenario.json in the real IDEs: RustRover with a Rust project, CLion with a C++ one,
// PyCharm with a Python one, each started with the plugin by JetBrains' IDE Starter and driven by its Driver.
// A build of its own, which takes the plugin as the zip the root build makes:
//
//   ./gradlew buildPlugin                                    (in the root project)
//   ./gradlew -p smoke test                                  (all three, one after another)
//   ./gradlew -p smoke test --tests '*SmokeTest.rustroverRust'      (or pycharmPython, clionCpp)
//
// It needs a display (DISPLAY, :0 if not set), cargo, cmake with a C++ compiler and python3 on the PATH, and
// the network: the IDEs are downloaded on the first run, and start a trial licence by themselves. Each check
// prints a line starting with [smoke]; the log of the IDE is where the line "IDE log at" says.
plugins {
    kotlin("jvm") version "2.4.10"
}

// The build of the IDE Starter and Driver libraries; they are published per IDE build.
val starterVersion = providers.gradleProperty("starterVersion").getOrElse("263.7307.200")

repositories {
    mavenCentral()
    maven("https://www.jetbrains.com/intellij-repository/releases")
    maven("https://cache-redirector.jetbrains.com/intellij-dependencies")
}

dependencies {
    testImplementation("com.jetbrains.intellij.tools:ide-starter-squashed:$starterVersion")
    testImplementation("com.jetbrains.intellij.tools:ide-starter-junit5:$starterVersion")
    testImplementation("com.jetbrains.intellij.tools:ide-starter-driver:$starterVersion")
    testImplementation("com.jetbrains.intellij.tools:ide-starter-product-rustrover:$starterVersion")
    testImplementation("com.jetbrains.intellij.tools:ide-starter-product-clion:$starterVersion")
    testImplementation("com.jetbrains.intellij.tools:ide-starter-product-pycharm:$starterVersion")
    testImplementation("com.jetbrains.intellij.driver:driver-client:$starterVersion")
    testImplementation("com.jetbrains.intellij.driver:driver-sdk:$starterVersion")
    testImplementation("com.jetbrains.intellij.driver:driver-model:$starterVersion")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    // the Starter and the Driver are built for this one
    jvmToolchain(25)
}

// -PchelperPlugin=<zip>: the plugin to test; the root build makes it with buildPlugin
// without it, the newest zip the root build has made: its name has the version in it, which changes
val pluginZip = providers.gradleProperty("chelperPlugin").orNull
    ?: file("../build/distributions").listFiles { candidate -> candidate.name.endsWith(".zip") }
        ?.maxByOrNull { it.lastModified() }?.path
    ?: "../build/distributions/chelper.zip"
// -PsmokeWork=<dir>: where the IDEs are downloaded to and run, and the projects are made. Not on a Windows
// drive mounted into WSL: an IDE needs a file system with Unix sockets, and a fast one
val smokeWork = providers.gradleProperty("smokeWork").getOrElse(System.getProperty("user.home") + "/.cache/chelper-smoke")

tasks.test {
    useJUnitPlatform()
    inputs.file(pluginZip)
    inputs.file("../e2e/scenario.json")
    systemProperty("chelper.plugin", file(pluginZip).absolutePath)
    systemProperty("chelper.scenario", file("../e2e/scenario.json").absolutePath)
    systemProperty("chelper.smoke.work", file(smokeWork).absolutePath)
    // -PideVersion=2026.3 or -PideBuild=263.7307.200: the IDEs to run; the latest release if neither is given
    providers.gradleProperty("ideVersion").orNull?.let { systemProperty("chelper.smoke.ide.version", it) }
    providers.gradleProperty("ideBuild").orNull?.let { systemProperty("chelper.smoke.ide.build", it) }
    // the Starter uses the file system layer of the platform, which reaches into the JDK
    jvmArgs(
        "--add-exports=java.base/sun.nio.fs=ALL-UNNAMED",
        "--add-opens=java.base/sun.nio.fs=ALL-UNNAMED",
        "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
        "--add-opens=java.base/java.nio=ALL-UNNAMED",
        "--add-opens=java.base/java.nio.file=ALL-UNNAMED",
        "--add-opens=java.base/java.io=ALL-UNNAMED",
        "--add-opens=java.base/java.lang=ALL-UNNAMED",
        "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
        "--add-opens=java.base/java.util=ALL-UNNAMED",
        "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED",
        "--add-opens=java.base/java.net=ALL-UNNAMED",
        "--add-opens=java.base/java.text=ALL-UNNAMED",
        "--add-opens=java.base/java.time=ALL-UNNAMED",
    )
    // an IDE is a window: it needs a display
    environment("DISPLAY", System.getenv("DISPLAY") ?: ":0")
    outputs.upToDateWhen { false }
    testLogging {
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        events("passed", "failed", "skipped")
    }
}
