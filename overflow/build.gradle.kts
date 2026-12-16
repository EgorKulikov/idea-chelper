// The check for integer overflow of a Java task: an agent that is given to the JVM of a test run
// (-javaagent) and rewrites the classes of the solution as they are loaded. One self-contained jar, the
// library that reads and writes classes inside it, out of the way of the program.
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
    bundled("org.ow2.asm:asm:9.11.1")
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
    archiveBaseName = "chelper-overflow"
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest {
        attributes("Premain-Class" to "net.egork.chelper.overflow.Agent")
    }
    // the licence of the library goes where the library goes
    from("licences") {
        into("META-INF/licences")
    }
    // What rewrites the classes, and the library it is built on, are in a directory of the jar that
    // only the loader of the agent looks into, see Agent: the program that is run, which has this jar on
    // its class path, sees the agent and the checks and nothing else
    eachFile {
        if (path.startsWith("net/egork/chelper/overflow/Rewriter")) {
            path = "apart/$path"
        }
    }
    from(bundled.map { zipTree(it) }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/MANIFEST.MF", "**/module-info.class",
            "META-INF/versions/**")
        into("apart")
    }
}
