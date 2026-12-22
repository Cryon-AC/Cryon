plugins {
    java
    jacoco
}

allprojects {
    group = "com.rajozost.anticheat"
    // The release workflow sets RELEASE_VERSION (the tag without "v", e.g. 0.2.0; docs/RELEASING.md). Otherwise CI sets
    // BUILD_NUMBER (Actions run number) and BUILD_SHA, so every downloaded jar has its own name and version,
    // e.g. 0.1.0-build42-1a2b3c4. Local builds stay 0.1.0-SNAPSHOT.
    version = System.getenv("RELEASE_VERSION")?.takeIf { it.isNotBlank() }
        ?: System.getenv("BUILD_NUMBER")?.takeIf { it.isNotBlank() }
            ?.let { n -> "0.1.0-build$n" + (System.getenv("BUILD_SHA")?.take(7)?.let { "-$it" } ?: "") }
        ?: "0.1.0-SNAPSHOT"

    repositories {
        mavenCentral()
    }
}

subprojects {
    apply(plugin = "java-library")
    apply(plugin = "jacoco")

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
        // Tests always run: their results and reports depend on env switches (SERVER_LOAD, LIVE_TEST) the build cache
        // cannot see. Compilation is still served from the cache (gradle.properties).
        outputs.cacheIf { false }
        // Load measurements (ServerLoadTest, CorpusBench) without JaCoCo: its probes are shared per class, so every
        // thread writing them would measure cache contention instead of the checks (and the serial cost is inflated).
        if (System.getenv("SERVER_LOAD") == "1" || System.getenv("CORPUS_BENCH") == "1") {
            extensions.configure<JacocoTaskExtension> { isEnabled = false }
        }
        listOf("sim.debug", "sim.seed").forEach { k -> System.getProperty(k)?.let { systemProperty(k, it) } }
        testLogging {
            events("failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
}

// Test coverage across all modules (replay tests exercise core's checks, so one aggregated report):
// ./gradlew test jacocoReport -> build/reports/jacoco/jacocoReport/{html,jacocoReport.xml}, plus a per-check-family
// summary in build/reports/jacoco/coverage-summary.md (CI adds it to the build summary).
jacoco {
    toolVersion = "0.8.12"
}

val coverageProjects = subprojects.filter { it.name != "platform-proxy" && it.name != "live-test" }

val jacocoReport by tasks.registering(JacocoReport::class) {
    description = "Aggregated JaCoCo coverage report for all modules' tests."
    coverageProjects.forEach { p ->
        mustRunAfter(p.tasks.named("test"))
        val main = p.the<SourceSetContainer>()["main"]
        sourceDirectories.from(main.allJava.srcDirs)
        classDirectories.from(main.output.classesDirs)
        executionData.from(p.layout.buildDirectory.file("jacoco/test.exec"))
    }
    executionData.setFrom(executionData.filter { it.exists() })
    reports {
        xml.required.set(true)
        html.required.set(true)
        csv.required.set(true)
    }
    doLast {
        val csv = reports.csv.outputLocation.get().asFile
        if (!csv.exists()) return@doLast
        // GROUP,PACKAGE,CLASS,INSTRUCTION_MISSED,INSTRUCTION_COVERED,BRANCH_MISSED,BRANCH_COVERED,LINE_MISSED,LINE_COVERED,...
        data class Cov(var lm: Long = 0, var lc: Long = 0, var bm: Long = 0, var bc: Long = 0)
        val pkgs = sortedMapOf<String, Cov>()
        val total = Cov()
        csv.readLines().drop(1).forEach { line ->
            val f = line.split(',')
            val c = pkgs.getOrPut(f[1]) { Cov() }
            c.bm += f[5].toLong(); c.bc += f[6].toLong(); c.lm += f[7].toLong(); c.lc += f[8].toLong()
            total.bm += f[5].toLong(); total.bc += f[6].toLong(); total.lm += f[7].toLong(); total.lc += f[8].toLong()
        }
        fun pct(m: Long, c: Long) = if (m + c == 0L) "-" else "%.1f %%".format(100.0 * c / (m + c))
        val out = StringBuilder("## Testdækning (JaCoCo)\n\n")
        out.append("Samlet: linjer ${pct(total.lm, total.lc)}, branches ${pct(total.bm, total.bc)}\n\n")
        out.append("| Pakke | Linjer | Branches | Udækkede linjer |\n|---|---:|---:|---:|\n")
        pkgs.entries.sortedBy { (_, c) -> if (c.lm + c.lc == 0L) 1.0 else c.lc.toDouble() / (c.lm + c.lc) }
            .forEach { (k, c) -> out.append("| `$k` | ${pct(c.lm, c.lc)} | ${pct(c.bm, c.bc)} | ${c.lm} |\n") }
        val md = layout.buildDirectory.file("reports/jacoco/coverage-summary.md").get().asFile
        md.parentFile.mkdirs()
        md.writeText(out.toString())
    }
}
