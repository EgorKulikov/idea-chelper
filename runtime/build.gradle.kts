// Classes that run inside the user's own JVM when a task is tested (tester, checkers, task model).
// Packaged as one self-contained jar so the plugin can put it on the classpath of any project.
plugins {
    `java-library`
}

repositories {
    mavenCentral()
}

val bundled: Configuration = configurations.create("bundled")

configurations.compileOnly {
    extendsFrom(bundled)
}

dependencies {
    bundled("com.fasterxml.jackson.core:jackson-databind:2.17.2")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

tasks.withType<JavaCompile> {
    options.release = 11
    options.encoding = "UTF-8"
}

tasks.jar {
    archiveBaseName = "chelper-runtime"
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(bundled.map { zipTree(it) }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/MANIFEST.MF", "**/module-info.class",
            "META-INF/versions/**")
    }
}
