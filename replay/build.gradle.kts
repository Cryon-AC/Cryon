// Trace recording format and offline replay into the core.
dependencies {
    "api"(project(":core"))
    "testImplementation"(testFixtures(project(":core")))
}

// Opt-in PredictionTraceTest folder (-Dprediction.traces=<dir>).
tasks.named<Test>("test") {
    // MarginAuditTest replays every trace many times on all cores.
    if (System.getProperty("margins.audit") != null) maxHeapSize = "4g"
    listOf(
        "simulator.update", "traces.pseudonymize", "traces.rename", "simulator.base",
        "prediction.traces", "adaptive.off", "margins.audit",
        "margins.audit.match", "margins.audit.threads", "margins.audit.out", "margins.audit.shard", "simulator.dump",
        "simulator.dump.match", "load.players", "load.visible", "load.ticks", "load.spread", "load.warmup", "load.drainThreads", "load.modern", "fuzz.world",
        "fuzz.seed", "fuzz.seeds", "fuzz.offset", "fuzz.ticks", "fuzz.memory.ticks", "fuzz.budget",
        "phase.traces", "humanfit", "humanfit.iters", "humanfit.refine", "simulator.humanSeeds", "edge.seeds"
    ).forEach { k -> System.getProperty(k)?.let { systemProperty(k, it) } }
}

// Compact text summary of one trace or a folder for fix threads (docs/TRACE-SUMMARY.md):
// ./gradlew :replay:traceSummary -Dsummary=<file.actrace|dir> [-Dsummary.check=ReachA,Timer] [-Dsummary.window=10]
tasks.register<Test>("traceSummary") {
    description = "Writes <trace>.summary.txt: flags per check and the ticks around each flag."
    val test = project.the<SourceSetContainer>()["test"]
    testClassesDirs = test.output.classesDirs
    classpath = test.runtimeClasspath
    filter { includeTestsMatching("*TraceSummaryTest") }
    listOf("summary", "summary.check", "summary.window", "summary.windows", "summary.out").forEach { k ->
        System.getProperty(k)?.let { systemProperty(k, it) }
    }
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}

// A folder of recordings (/cryon record, /cryon trace) through every check, one short report (docs/RECORDING.md):
// ./gradlew :replay:recordings -Drecordings=<folder> [-Drecordings.legit=<players>] [-Drecordings.cheat=<players>] [-Drecordings.out=<file>]
tasks.register<JavaExec>("recordings") {
    description = "Writes build/recordings-report.md: which checks flag, on whom, where, and on how much fighting."
    classpath = project.the<SourceSetContainer>()["test"].runtimeClasspath
    mainClass.set("com.rajozost.anticheat.replay.RecordingReport")
    workingDir = projectDir
    listOf("recordings", "recordings.legit", "recordings.cheat", "recordings.out").forEach { k ->
        System.getProperty(k)?.let { systemProperty(k, it) }
    }
}

// Packet fuzzer (docs/FUZZ.md), CI's own job: 300 seeds each of vanilla and chaos, the long memory runs.
// ./gradlew :replay:fuzz [-Dfuzz.seeds=300] [-Dfuzz.seed=<n>] [-Dfuzz.ticks=2400] [-Dfuzz.memory.ticks=36000]
tasks.register<Test>("fuzz") {
    description = "Writes build/fuzz-report.md; failing seeds' traces in build/fuzz/."
    val test = project.the<SourceSetContainer>()["test"]
    testClassesDirs = test.output.classesDirs
    classpath = test.runtimeClasspath
    filter { includeTestsMatching("*PacketFuzzTest") }
    systemProperty("fuzz.seeds", System.getProperty("fuzz.seeds") ?: "300")
    listOf("fuzz.seed", "fuzz.offset", "fuzz.ticks", "fuzz.memory.ticks", "fuzz.budget", "fuzz.world",
            "fuzz.fps").forEach { k ->
        System.getProperty(k)?.let { systemProperty(k, it) }
    }
    doFirst { delete(layout.buildDirectory.file("fuzz-report.md"), layout.buildDirectory.dir("fuzz")) }
    outputs.upToDateWhen { false }
}

// F6: thresholds from live telemetry (docs/TELEMETRY.md):
// ./gradlew :replay:thresholds -Dtelemetry=<folder|file.tsv> [-Dtelemetry.rate=1e-4] [-Dtelemetry.out=<file>]
tasks.register<JavaExec>("thresholds") {
    description = "Fits the legit tail of every telemetry metric and writes the level at a chosen false-positive rate."
    val main = project.the<SourceSetContainer>()["main"]
    classpath = main.runtimeClasspath
    mainClass.set("com.rajozost.anticheat.replay.telemetry.ThresholdReport")
    listOf("telemetry", "telemetry.rate", "telemetry.out").forEach { k ->
        System.getProperty(k)?.let { systemProperty(k, it) }
    }
}

// Automatic red team (docs/REDTEAM.md): searches each cheat's settings for the strongest one no check flags.
// ./gradlew :replay:redTeam [-Dredteam.dir=<folder of the private baseline>] [-Dredteam.match=<regex on the attack id>] [-Dredteam.update=true] [-Dredteam.budget=150] [-Dredteam.threads=<cores>]
tasks.register<Test>("redTeam") {
    description = "Writes build/redteam/hulkort.md: the largest undetected advantage per cheat."
    val test = project.the<SourceSetContainer>()["test"]
    testClassesDirs = test.output.classesDirs
    classpath = test.runtimeClasspath
    filter { includeTestsMatching("*RedTeamTest") }
    systemProperty("redteam", "true")
    listOf("checks.off", "redteam.dir", "redteam.match", "redteam.update", "redteam.budget", "redteam.threads").forEach { k ->
        System.getProperty(k)?.let { systemProperty(k, it) }
    }
    // Not part of the coverage report, and the probes (one shared array per class, written on every branch) make the
    // parallel searches fight over the same cache lines: 13 times slower per attack than one at a time.
    extensions.configure<JacocoTaskExtension> { isEnabled = false }
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}

// What each check catches alone: every check's violations and first flag per trace and red-team attack, as tsv in
// build/consolidation (flat.tsv: PredictionA on the traces without blocks, on a flat floor). -Dchecks.off=<ids> turns checks off first (also for redTeam), to see what their removal loses.
tasks.register<Test>("consolidation") {
    val test = project.the<SourceSetContainer>()["test"]
    testClassesDirs = test.output.classesDirs
    classpath = test.runtimeClasspath
    filter { includeTestsMatching("*ConsolidationTest*") }
    systemProperty("consolidation", "true")
    System.getProperty("checks.off")?.let { systemProperty("checks.off", it) }
    maxHeapSize = "4g"
    extensions.configure<JacocoTaskExtension> { isEnabled = false }
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}

// Cryon against GrimAC (docs/GRIM-BENCHMARK.md): the same traces and red-team attacks through our checks and a port of
// Grim's. ./gradlew :replay:grimBenchmark [-Dredteam.dir=<folder of the private baseline>] [-Dgrim.match=<regex on the attack id>] [-Dgrim.update=true]
tasks.register<Test>("grimBenchmark") {
    description = "Writes build/grim-benchmark/report.md: detection, time to detect and false flags against Grim."
    val test = project.the<SourceSetContainer>()["test"]
    testClassesDirs = test.output.classesDirs
    classpath = test.runtimeClasspath
    filter { includeTestsMatching("*GrimBenchmarkTest") }
    systemProperty("grimbench", "true")
    listOf("redteam.dir", "grim.match", "grim.update", "redteam.budget").forEach { k ->
        System.getProperty(k)?.let { systemProperty(k, it) }
    }
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}
// JMH microbenchmarks (opt-in, docs/PERFORMANCE.md): cost per check family per client tick, entity tracking.
// ./gradlew :replay:jmh --args="ReplayBench -p family=none,all,Wall"   -> replay/build/jmh-results.txt
// Compiled by `check` so they keep up with the code; only run on request.
val jmh: SourceSet by sourceSets.creating {
    compileClasspath += sourceSets["main"].output + sourceSets["test"].output + configurations["testRuntimeClasspath"]
    runtimeClasspath += output + compileClasspath
}
dependencies {
    "jmhImplementation"("org.openjdk.jmh:jmh-core:1.37")
    "jmhAnnotationProcessor"("org.openjdk.jmh:jmh-generator-annprocess:1.37")
}
tasks.named<JavaCompile>("compileJmhJava") {
    // JMH's generated sources trip -Xlint (rawtypes, cast); the benchmarks themselves are checked by review.
    options.compilerArgs.removeAll(listOf("-Xlint:all"))
}
tasks.register<JavaExec>("jmh") {
    group = "verification"
    description = "Runs the JMH benchmarks (args: JMH's own) and writes build/jmh-results.txt."
    classpath = jmh.runtimeClasspath
    mainClass.set("com.rajozost.anticheat.replay.BenchMain")
    workingDir = projectDir
}
// CI budget (.github/workflows/daily.yml, job JMH-budget): the hot paths may not get more than 10 % slower or
// allocate more than 10 % more. -Pbudget=update writes new values for the running JDK.
tasks.register<JavaExec>("jmhBudget") {
    group = "verification"
    description = "Fails if a hot path's JMH time or allocation rose more than 10 % over jmh-budget.properties."
    classpath = jmh.runtimeClasspath
    mainClass.set("com.rajozost.anticheat.replay.BenchMain")
    workingDir = projectDir
    systemProperty("budget", (project.findProperty("budget") as String?) ?: "check")
    // CI: the base commit's measurement on the same machine; time is judged only against such a file.
    (project.findProperty("budget.file") as String?)?.let { systemProperty("budget.file", it) }
    args("-wi", "3", "-w", "2", "-i", "5", "-r", "2", "-f", "2")
}
tasks.named("check") { dependsOn("jmhClasses") }
