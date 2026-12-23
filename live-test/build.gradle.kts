// Live test: a real PaperSpigot 1.8.8 server with PacketEvents and the plugin, and scripted 1.8.9 bots
// (docs/LIVE-TEST.md). Opt-in: LIVE_TEST=1 ./gradlew :live-test:test
repositories {
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
}

// The test server's helper plugin (LiveHelper: spawn on join, a slow join, respawn at spawn).
val helper = sourceSets.create("helper")

dependencies {
    "implementation"(project(":core"))
    "implementation"(testFixtures(project(":core"))) // HumanHand, and the modern client's view of other players
    "testImplementation"(project(":replay")) // reads the traces the modern server records
    "helperCompileOnly"("org.spigotmc:spigot-api:1.8.8-R0.1-SNAPSHOT") { isTransitive = false }
}

val helperJar = tasks.register<Jar>("helperJar") {
    archiveBaseName.set("LiveHelper")
    from(helper.output)
}

// The plugin jar is the shaded one (shadowJar), registered when platform-spigot18 is configured.
evaluationDependsOn(":platform-spigot18")
val pluginJar = project(":platform-spigot18").tasks.named<Jar>("shadowJar")

tasks.named<Test>("test") {
    // The server is started from the plugin jar this build makes.
    dependsOn(pluginJar, helperJar)
    inputs.file(pluginJar.flatMap { it.archiveFile })
    systemProperty("live.plugin", pluginJar.get().archiveFile.get().asFile.absolutePath)
    systemProperty("live.helper", helperJar.get().archiveFile.get().asFile.absolutePath)
    systemProperty("live.dir", layout.buildDirectory.dir("live").get().asFile.absolutePath)
    listOf("live.java", "live.modernJava", "live.cache", "live.seconds", "live.scenario", "live.keep", "live.perf.bots", "live.perf.seconds", "live.perf.baseline", "live.perf.clients", "live.perf.via", "live.lag.seconds", "live.humans.seconds", "live.humans.debug", "live.humans.blocks", "live.java17", "live.only", "live.blocks.seconds", "live.blocks.seed", "live.phase.seconds", "live.phase.seed", "live.move.seconds", "live.move.seed", "live.move.legit", "live.move.onlyLegit", "live.wall.seconds", "live.wall.seed", "live.fps", "live.serverArgs")
        .forEach { k -> System.getProperty(k)?.let { systemProperty(k, it) } }
    System.getenv("LIVE_JAVA")?.let { systemProperty("live.java", it) }
    System.getenv("LIVE_MODERN_JAVA")?.let { systemProperty("live.modernJava", it) }
    enabled = System.getenv("LIVE_TEST") == "1"
    outputs.upToDateWhen { false }
    testLogging { showStandardStreams = true }
}

// The live test drives a separate server process; JaCoCo's agent in the test JVM would only slow the bots.
tasks.withType<Test>().configureEach {
    extensions.configure<JacocoTaskExtension> { isEnabled = false }
}

// Physics oracle (docs/PHYSICS-ORACLE.md): Mojang's vanilla 1.8.8 movement code, run in the test JVM against the
// same blocks and inputs as the core's PlayerPhysics. Opt-in: ./gradlew :live-test:oracleTest [-Dlive.cache=<dir>].
// The vanilla jar is downloaded (SHA-256 checked) and renamed with Spigot's BuildData mappings; nothing of it is
// committed or shipped.
val oracle = sourceSets.create("oracle")
val specialSource by configurations.creating
val liveCache = System.getProperty("live.cache") ?: layout.buildDirectory.dir("live/cache").get().asFile.absolutePath
val vanillaMapped = file("$liveCache/oracle/vanilla-1.8.8-mapped.jar")

dependencies {
    specialSource("net.md-5:SpecialSource:1.11.4:shaded") { isTransitive = false }
    "oracleImplementation"(project(":core"))
    "oracleImplementation"(platform("org.junit:junit-bom:5.10.3"))
    "oracleImplementation"("org.junit.jupiter:junit-jupiter")
    "oracleRuntimeOnly"("org.junit.platform:junit-platform-launcher")
}

val prepareVanilla = tasks.register<JavaExec>("prepareVanilla") {
    description = "Downloads the vanilla 1.8.8 server and renames it with Spigot's mappings for the physics oracle."
    classpath = sourceSets["main"].runtimeClasspath + specialSource
    mainClass.set("com.rajozost.anticheat.live.PrepareVanilla")
    args(liveCache)
    outputs.file(vanillaMapped)
    onlyIf { !vanillaMapped.exists() }
}

dependencies {
    "oracleCompileOnly"(files(vanillaMapped) { builtBy(prepareVanilla) })
    "oracleRuntimeOnly"(files(vanillaMapped) { builtBy(prepareVanilla) })
}

// Vanilla's own sources would drown the build in warnings; the oracle's code is small.
tasks.named<JavaCompile>("compileOracleJava") {
    options.compilerArgs.removeAll(listOf("-Xlint:all"))
}

// The 1.7.10 physics oracle (docs/PHYSICS-ORACLE.md): Mojang's vanilla 1.7.10 server with the MCP 1.7.10 names,
// against PlayerPhysics with the 1.7 branch on, on the same scenarios (Scenario.java is shared).
val oracle17 = sourceSets.create("oracle17")
val vanilla17Mapped = file("$liveCache/oracle/vanilla-1.7.10-mapped.jar")

val prepareVanilla17 = tasks.register<JavaExec>("prepareVanilla17") {
    description = "Downloads the vanilla 1.7.10 server and renames it with the MCP 1.7.10 mappings for the 1.7 oracle."
    classpath = sourceSets["main"].runtimeClasspath + specialSource
    mainClass.set("com.rajozost.anticheat.live.PrepareVanilla17")
    args(liveCache)
    outputs.file(vanilla17Mapped)
    onlyIf { !vanilla17Mapped.exists() }
}

dependencies {
    "oracle17Implementation"(project(":core"))
    "oracle17Implementation"(platform("org.junit:junit-bom:5.10.3"))
    "oracle17Implementation"("org.junit.jupiter:junit-jupiter")
    "oracle17RuntimeOnly"("org.junit.platform:junit-platform-launcher")
    "oracle17CompileOnly"(files(vanilla17Mapped) { builtBy(prepareVanilla17) })
    "oracle17RuntimeOnly"(files(vanilla17Mapped) { builtBy(prepareVanilla17) })
}

tasks.named<JavaCompile>("compileOracle17Java") {
    source(file("src/oracle/java/com/rajozost/anticheat/live/oracle/Scenario.java"))
    source(file("src/oracle/java/com/rajozost/anticheat/live/oracle/States18.java"))
    options.compilerArgs.removeAll(listOf("-Xlint:all"))
}

// The vehicle oracle (docs/checks/vehicle.md): Mojang's vanilla 1.20.1 boat, horse, pig and strider with a player
// steering, against VehicleA-C. Needs Java 17. Opt-in: ./gradlew :live-test:oracle20Test
val oracle20 = sourceSets.create("oracle20")
val vanilla20Mapped = file("$liveCache/oracle/vanilla-1.20.1-mapped.jar")

val prepareVanilla20 = tasks.register<JavaExec>("prepareVanilla20") {
    description = "Downloads the vanilla 1.20.1 client and renames it with Mojang's mappings for the vehicle oracle."
    classpath = sourceSets["main"].runtimeClasspath + specialSource
    mainClass.set("com.rajozost.anticheat.live.PrepareVanilla20")
    args(liveCache)
    outputs.file(vanilla20Mapped)
    onlyIf { !vanilla20Mapped.exists() }
}
val vanilla20Libraries = fileTree("$liveCache/oracle/lib-1.20.1") {
    include("*.jar")
    builtBy(prepareVanilla20)
}

dependencies {
    "oracle20Implementation"(project(":core"))
    "oracle20Implementation"(platform("org.junit:junit-bom:5.10.3"))
    "oracle20Implementation"("org.junit.jupiter:junit-jupiter")
    "oracle20RuntimeOnly"("org.junit.platform:junit-platform-launcher")
    "oracle20Implementation"(files(vanilla20Mapped) { builtBy(prepareVanilla20) })
    "oracle20Implementation"(vanilla20Libraries)
}

tasks.named<JavaCompile>("compileOracle20Java") {
    // Test code only: 1.20.1's own classes are Java 17.
    options.release.set(17)
    options.compilerArgs.removeAll(listOf("-Xlint:all"))
}

tasks.register<Test>("oracle20Test") {
    description = "Vehicle oracle: vanilla 1.20.1 vehicles with a player steering against VehicleA-C."
    group = "verification"
    testClassesDirs = oracle20.output.classesDirs
    classpath = oracle20.runtimeClasspath
    workingDir = layout.buildDirectory.dir("oracle20").get().asFile.also { it.mkdirs() }
    listOf("oracle.seeds", "oracle.ticks").forEach { k -> System.getProperty(k)?.let { systemProperty(k, it) } }
    outputs.upToDateWhen { false }
    testLogging { showStandardStreams = true }
    extensions.configure<JacocoTaskExtension> { isEnabled = false }
}

tasks.register<Test>("oracleTest") {
    description = "Physics oracle: vanilla 1.8.8 movement against PlayerPhysics on every surface."
    group = "verification"
    testClassesDirs = oracle.output.classesDirs
    classpath = oracle.runtimeClasspath
    // Vanilla's log4j writes logs/latest.log into the working directory.
    workingDir = layout.buildDirectory.dir("oracle").get().asFile.also { it.mkdirs() }
    systemProperty("oracle.report", layout.buildDirectory.file("oracle/physics-oracle-report.md").get().asFile.absolutePath)
    systemProperty("oracle.pistonReport", layout.buildDirectory.file("oracle/piston-oracle-report.md").get().asFile.absolutePath)
    listOf("oracle.only", "oracle.seeds", "oracle.ticks", "oracle.debug", "oracle.seed").forEach { k -> System.getProperty(k)?.let { systemProperty(k, it) } }
    outputs.upToDateWhen { false }
    testLogging { showStandardStreams = true }
    extensions.configure<JacocoTaskExtension> { isEnabled = false }
}

tasks.register<Test>("oracle17Test") {
    description = "1.7.10 physics oracle: vanilla 1.7.10 movement against PlayerPhysics's 1.7 branch."
    group = "verification"
    testClassesDirs = oracle17.output.classesDirs
    classpath = oracle17.runtimeClasspath
    workingDir = layout.buildDirectory.dir("oracle17").get().asFile.also { it.mkdirs() }
    systemProperty("oracle.report", layout.buildDirectory.file("oracle/physics-oracle-1.7-report.md").get().asFile.absolutePath)
    systemProperty("oracle.pistonReport", layout.buildDirectory.file("oracle/piston-oracle-1.7-report.md").get().asFile.absolutePath)
    listOf("oracle.only", "oracle.seeds", "oracle.ticks", "oracle.debug", "oracle.seed").forEach { k -> System.getProperty(k)?.let { systemProperty(k, it) } }
    outputs.upToDateWhen { false }
    testLogging { showStandardStreams = true }
    extensions.configure<JacocoTaskExtension> { isEnabled = false }
}
