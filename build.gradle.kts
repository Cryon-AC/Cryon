plugins {
    java
}

allprojects {
    group = "com.rajozost.anticheat"
    // CI sets BUILD_NUMBER (Actions run number) and BUILD_SHA, so every downloaded jar has its own name and version,
    // e.g. 0.1.0-build42-1a2b3c4. Local builds stay 0.1.0-SNAPSHOT.
    version = System.getenv("BUILD_NUMBER")?.takeIf { it.isNotBlank() }
        ?.let { n -> "0.1.0-build$n" + (System.getenv("BUILD_SHA")?.take(7)?.let { "-$it" } ?: "") }
        ?: "0.1.0-SNAPSHOT"

    repositories {
        mavenCentral()
    }
}

subprojects {
    apply(plugin = "java-library")

    // Production servers run Java 8 (1.8.0_412), so every module is compiled to Java 8 bytecode.
    tasks.withType<JavaCompile>().configureEach {
        options.release.set(8)
        options.encoding = "UTF-8"
        options.compilerArgs.addAll(listOf("-Xlint:all", "-Xlint:-options"))
    }

    dependencies {
        "testImplementation"(platform("org.junit:junit-bom:5.10.3"))
        "testImplementation"("org.junit.jupiter:junit-jupiter")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    // GPL-3.0: every jar carries the license text.
    tasks.withType<Jar>().configureEach {
        from(rootProject.file("LICENSE"))
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        listOf("sim.debug", "sim.seed").forEach { k -> System.getProperty(k)?.let { systemProperty(k, it) } }
        testLogging {
            events("failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
}
