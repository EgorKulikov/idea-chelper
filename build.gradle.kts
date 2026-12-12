import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    id("java")
    kotlin("jvm") version "2.4.10"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "net.egork"
// the publishing workflow gives the version of the tag it runs for
version = providers.gradleProperty("chelperVersion").getOrElse("5.0.0")

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    implementation(project(":runtime"))
    compileOnly("com.fasterxml.jackson.core:jackson-databind:2.17.2")
    implementation("org.json:json:20240303")
    implementation(files("lib/cojac.jar"))

    intellijPlatform {
        intellijIdea("2026.3")
        bundledPlugin("com.intellij.java")
        bundledPlugin("org.jetbrains.kotlin")
        testFramework(TestFrameworkType.Platform)
        testFramework(TestFrameworkType.Plugin.Java)
        pluginVerifier()
    }
    testImplementation("junit:junit:4.13.2")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

kotlin {
    jvmToolchain(25)
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    options.compilerArgs.add("-Xlint:deprecation,removal")
}

intellijPlatform {
    // the sandbox IDE needs a file system with Unix sockets; pass -PchelperSandbox=<dir> when the checkout
    // is on a Windows drive mounted into WSL
    providers.gradleProperty("chelperSandbox").orNull?.let { sandboxContainer.set(file(it)) }
    pluginConfiguration {
        ideaVersion {
            sinceBuild = "263"
            untilBuild = provider { null }
        }
    }
    // ./gradlew publishPlugin, see .github/workflows/publish.yml: the token of JetBrains Marketplace, and the
    // channel, "beta" for one that only those who added the beta repository get; without it, "default", a release
    publishing {
        token = providers.environmentVariable("PUBLISH_TOKEN").filter { it.isNotBlank() }
        // the upload is made once for every channel named: with none named there would be none
        channels = providers.gradleProperty("chelperChannel").map { listOf(it) }.orElse(listOf("default"))
    }
    // signed when the certificate is given (Base64 of the files, as the Marketplace documentation has it)
    signing {
        // a secret that is not set arrives as an empty text: that is no certificate, and nothing is signed
        fun given(name: String) = providers.environmentVariable(name).filter { it.isNotBlank() }
        certificateChain = given("CERTIFICATE_CHAIN")
        privateKey = given("PRIVATE_KEY")
        password = given("PRIVATE_KEY_PASSWORD")
    }
    pluginVerification {
        // what the Marketplace refuses, and what breaks a plugin for certain. Not COMPATIBILITY_PROBLEMS: in
        // RustRover the verifier reports the Java classes the Java-only actions use (the Java plugin is an
        // optional dependency, and those actions are only reached in a project that has it)
        failureLevel = listOf(
            org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask.FailureLevel.INTERNAL_API_USAGES,
            org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask.FailureLevel.NON_EXTENDABLE_API_USAGES,
            org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask.FailureLevel.OVERRIDE_ONLY_API_USAGES,
            org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask.FailureLevel.MISSING_DEPENDENCIES,
            org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask.FailureLevel.INVALID_PLUGIN,
        )
        ides {
            create(org.jetbrains.intellij.platform.gradle.IntelliJPlatformType.IntellijIdea, "2026.3")
            // no Java plugin there: the Rust side has to work on the platform alone
            create(org.jetbrains.intellij.platform.gradle.IntelliJPlatformType.RustRover, "2026.3")
        }
    }
}

tasks.test {
    // the Kotlin library the inliner test runs against; see KotlinInlinerTest
    systemProperty("chelper.test.library", providers.gradleProperty("chelperTestLibrary").getOrElse("../kotlin/src/main/kotlin"))
    systemProperty("chelper.test.output", layout.buildDirectory.dir("inlined").get().asFile.path)
    // RustTaskTest: a real rust-competitive-helper workspace to take templates from, and where to copy the result
    providers.gradleProperty("chelperTestRustWorkspace").orNull?.let { systemProperty("chelper.test.rustWorkspace", it) }
    providers.gradleProperty("chelperTestRustOutput").orNull?.let { systemProperty("chelper.test.rustOutput", it) }
    // with a real workspace: a directory for cargo to build in, which makes the test compile what it archives
    providers.gradleProperty("chelperTestRustCargo").orNull?.let { systemProperty("chelper.test.rustCargo", it) }
    // not the real port: an IDE with the plugin may be running on this machine
    systemProperty("chelper.port", "42437")
    outputs.upToDateWhen { false }
}
