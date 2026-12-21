// Trace recording format and offline replay into the core.
dependencies {
    "api"(project(":core"))
    "testImplementation"(testFixtures(project(":core")))
}

// Opt-in ScoreboardTest: ./gradlew :replay:test --tests '*ScoreboardTest*' -Dscoreboard=<dir> -Dscoreboard.out=<file>
// Opt-in PredictionTraceTest folder (-Dprediction.traces=<dir>) and PredictionDebugTest (-Dprediction.debug=<corpus file>).
tasks.named<Test>("test") {
    // MarginAuditTest replays every trace many times on all cores.
    if (System.getProperty("margins.audit") != null) maxHeapSize = "4g"
    listOf("simulator.update", "simulator.base", "timerheadroom", "scoreboard", "scoreboard.out", "warmup", "warmup.seconds", "advantage", "advantage.out", "advantage.tol", "advantage.hits", "advantage.calmcap", "advantage.interp", "prediction.traces", "prediction.debug", "reachstats", "reachstats.out", "edgestats", "edgestats.out", "rotdump", "rotdump.out", "aimcorrection", "aimcorrection.out", "aimcorrection.sim", "rotfloat", "rotfloat.out", "rotfloat.dump", "gcdfix", "gcdfix.out", "aimreaction", "aimreaction.out", "worldstats", "worldstats.out", "packetrate", "packetrate.out", "profilestats", "profilestats.out", "clickdump", "clickdump.out", "motordump", "motordump.out", "swingdump", "swingdump.out", "trigdump", "trigdump.out", "hsdump", "hsdump.out", "vgdump", "vgdump.out", "bhdump", "bhdump.out", "sprintrepeat", "sprintrepeat.out", "wtapdump", "wtapdump.out", "attacktiming", "attacktiming.out", "packetorder", "packetorder.out", "autoblock", "autoblock.out", "answergap", "answergap.out", "highfloor", "highfloor.out", "highfloor.margin", "highfloor.factor", "highfloor.warmup", "lagsignal", "lagsignal.out", "lagsignal.warmup", "combatscore", "combatscore.out", "aimdump", "aimdump.out", "misplacestats", "misplacestats.out", "aimdump.kai", "adaptive.off", "margins.audit", "margins.audit.match", "margins.audit.threads", "margins.audit.out", "margins.audit.shard", "simulator.dump", "simulator.dump.match", "airstats", "load.players", "load.visible", "load.ticks", "load.spread", "load.warmup", "load.drainThreads", "fuzz.seed", "fuzz.seeds", "fuzz.offset", "fuzz.ticks", "fuzz.memory.ticks", "fuzz.budget", "exactreturn", "exactreturn.event", "bridge.debug", "bridge.bench", "bridge.module", "bridge.seeds", "bridge.sweep", "bridge.seed", "bridge.technique", "aimfrozen", "aimfrozen.out", "phase.traces").forEach { k -> System.getProperty(k)?.let { systemProperty(k, it) } }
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

// Packet fuzzer (docs/FUZZ.md), CI's own job: 300 seeds each of vanilla and chaos, the long memory runs.
// ./gradlew :replay:fuzz [-Dfuzz.seeds=300] [-Dfuzz.seed=<n>] [-Dfuzz.ticks=2400] [-Dfuzz.memory.ticks=24000]
tasks.register<Test>("fuzz") {
    description = "Writes build/fuzz-report.md; failing seeds' traces in build/fuzz/."
    val test = project.the<SourceSetContainer>()["test"]
    testClassesDirs = test.output.classesDirs
    classpath = test.runtimeClasspath
    filter { includeTestsMatching("*PacketFuzzTest") }
    systemProperty("fuzz.seeds", System.getProperty("fuzz.seeds") ?: "300")
    listOf("fuzz.seed", "fuzz.offset", "fuzz.ticks", "fuzz.memory.ticks", "fuzz.budget").forEach { k ->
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
// ./gradlew :replay:redTeam [-Dredteam.match=<regex on the attack id>] [-Dredteam.update=true] [-Dredteam.budget=150]
tasks.register<Test>("redTeam") {
    description = "Writes build/redteam/hulkort.md: the largest undetected advantage per cheat."
    val test = project.the<SourceSetContainer>()["test"]
    testClassesDirs = test.output.classesDirs
    classpath = test.runtimeClasspath
    filter { includeTestsMatching("*RedTeamTest") }
    systemProperty("redteam", "true")
    listOf("redteam.match", "redteam.update", "redteam.budget").forEach { k ->
        System.getProperty(k)?.let { systemProperty(k, it) }
    }
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}

// Cryon against GrimAC (docs/GRIM-BENCHMARK.md): the same traces and red-team attacks through our checks and a port of
// Grim's. ./gradlew :replay:grimBenchmark [-Dgrim.redteam=false] [-Dgrim.match=<regex on the attack id>] [-Dgrim.update=true]
tasks.register<Test>("grimBenchmark") {
    description = "Writes build/grim-benchmark/report.md: detection, time to detect and false flags against Grim."
    val test = project.the<SourceSetContainer>()["test"]
    testClassesDirs = test.output.classesDirs
    classpath = test.runtimeClasspath
    filter { includeTestsMatching("*GrimBenchmarkTest") }
    systemProperty("grimbench", "true")
    listOf("grim.redteam", "grim.match", "grim.update", "redteam.budget").forEach { k ->
        System.getProperty(k)?.let { systemProperty(k, it) }
    }
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}
