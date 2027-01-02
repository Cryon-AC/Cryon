// Live test: a real PaperSpigot 1.8.8 server with PacketEvents and the plugin, and scripted 1.8.9 bots
// (docs/LIVE-TEST.md). Opt-in: LIVE_TEST=1 ./gradlew :live-test:test
repositories {
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
}

// The plugin jar is the shaded one (shadowJar), registered when platform-spigot18 is configured.
evaluationDependsOn(":platform-spigot18")
val pluginJar = project(":platform-spigot18").tasks.named<Jar>("shadowJar")

evaluationDependsOn(":recorder")
val recorderJar = project(":recorder").tasks.named<Jar>("shadowJar")

// The test server's helper plugin (LiveHelper: spawn on join, a slow join, respawn at spawn).
val helper = sourceSets.create("helper")

dependencies {
    "implementation"(project(":core"))
    "implementation"(testFixtures(project(":core"))) // HumanHand, and the modern client's view of other players
    "implementation"(project(":replay")) // reads the traces the server records
    "helperCompileOnly"("org.spigotmc:spigot-api:1.8.8-R0.1-SNAPSHOT") { isTransitive = false }
    "helperCompileOnly"(files(pluginJar)) // Cryon's API as another plugin gets it (docs/API.md)
}

val helperJar = tasks.register<Jar>("helperJar") {
    archiveBaseName.set("LiveHelper")
    from(helper.output)
}

tasks.named<Test>("test") {
    // A dozen modern clients hold the world around them.
    maxHeapSize = "1g"
    // The server is started from the plugin jar this build makes.
    dependsOn(pluginJar, helperJar, recorderJar)
    inputs.file(pluginJar.flatMap { it.archiveFile })
    systemProperty("live.plugin", pluginJar.get().archiveFile.get().asFile.absolutePath)
    systemProperty("live.recorder", recorderJar.get().archiveFile.get().asFile.absolutePath)
    systemProperty("live.helper", helperJar.get().archiveFile.get().asFile.absolutePath)
    systemProperty("live.dir", layout.buildDirectory.dir("live").get().asFile.absolutePath)
    listOf("live.java", "live.modernJava", "live.modern", "live.server", "live.client", "live.cache", "live.seconds", "live.scenario", "live.keep", "live.perf.bots", "live.perf.seconds", "live.perf.baseline", "live.perf.clients", "live.perf.via", "live.lag.seconds", "live.soak.bots", "live.soak.seconds", "live.soak.phases", "live.soak.dump", "live.soak.reloads", "live.soak.everyAddress", "live.recorder.phases", "live.lateSwords", "live.lasthit.client", "live.trigger.client", "live.trigger.seconds", "live.humans.seconds", "live.humans.seed", "live.humans.debug", "live.humans.blocks", "live.java17", "live.only", "live.blocks.seconds", "live.blocks.seed", "live.phase.seconds", "live.phase.seed", "live.move.seconds", "live.move.seed", "live.flight.seconds", "live.flight.seed", "live.wall.seconds", "live.wall.seed", "live.pvp.seconds", "live.fps", "live.serverArgs", "live.rough.ways", "live.stops", "live.velocity", "live.crash.plain", "live.xray", "live.xray.seconds", "live.crash.modern")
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
    "oracleImplementation"(sourceSets["main"].output)
    "oracleImplementation"(platform("org.junit:junit-bom:5.10.3"))
    "oracleImplementation"("org.junit.jupiter:junit-jupiter")
    "oracleImplementation"("org.ow2.asm:asm-tree:9.8")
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

// The client oracle (docs/PHYSICS-ORACLE.md): Mojang's own 1.20.6 to 26.x clients, loaded without a window, against the
// engine on the blocks the modern server's reader makes of their registry. One JVM per release (Java 21, or 25).
val client = sourceSets.create("client")
val modernEngine = project(":platform-spigot18").extensions.getByType<SourceSetContainer>()["modern"].output

dependencies {
    "clientImplementation"(project(":core"))
    "clientImplementation"(testFixtures(project(":core"))) // the packets of AutoTotemB's look-alike totem
    "clientImplementation"(sourceSets["main"].output)
    "clientImplementation"(project(":replay"))
    "clientImplementation"("org.ow2.asm:asm-commons:9.8")
    "clientImplementation"(platform("org.junit:junit-bom:5.10.3"))
    "clientImplementation"("org.junit.jupiter:junit-jupiter")
    "clientRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    "clientRuntimeOnly"(modernEngine)
}

tasks.named<JavaCompile>("compileClientJava") {
    options.release.set(17)
    // sun.misc.Unsafe, to make a client's objects without its window.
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
    source(file("src/oracle/java/com/rajozost/anticheat/live/oracle/MobVariant.java"))
    source(file("src/oracle/java/com/rajozost/anticheat/live/oracle/MobBoxes.java"))
    options.compilerArgs.removeAll(listOf("-Xlint:all"))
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
    systemProperty("oracle.jars", "$liveCache/oracle")
    listOf("oracle.modernJava", "oracle.only", "oracle.seeds", "oracle.ticks", "oracle.debug", "oracle.seed").forEach { k -> System.getProperty(k)?.let { systemProperty(k, it) } }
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

tasks.register<Test>("clientOracleTest") {
    description = "Client oracle: Mojang's 1.20.6 to 26.x clients against PlayerPhysics on a modern server's blocks."
    group = "verification"
    testClassesDirs = client.output.classesDirs
    classpath = client.runtimeClasspath
    filter { includeTestsMatching("*OracleTest") }
    systemProperty("oracle.report", layout.buildDirectory.file("oracle/client-oracle-report.md").get().asFile.absolutePath)
    systemProperty("oracle.work", layout.buildDirectory.dir("oracle/client").get().asFile.absolutePath)
    systemProperty("oracle.jars", "$liveCache/oracle")
    listOf("oracle.java21", "oracle.java25", "oracle.releases", "oracle.only", "oracle.seeds", "oracle.ticks", "oracle.seed", "oracle.first",
        "oracle.lateSneaks", "oracle.ridesOnly")
        .forEach { k -> System.getProperty(k)?.let { systemProperty(k, it) } }
    outputs.upToDateWhen { false }
    testLogging { showStandardStreams = true }
    extensions.configure<JacocoTaskExtension> { isEnabled = false }
}

// The real game (docs/LIVE-TEST.md): the same clients with their window, on a real server with Cryon. What the window
// needs beyond the server's libraries, as Mojang's 1.21.11 has it, and 26.4.1.
val gameWindow by configurations.creating { isTransitive = false }
val gameWindow26 by configurations.creating { isTransitive = false }

dependencies {
    listOf("lwjgl", "lwjgl-freetype", "lwjgl-glfw", "lwjgl-jemalloc", "lwjgl-openal", "lwjgl-opengl", "lwjgl-stb", "lwjgl-tinyfd").forEach {
        gameWindow("org.lwjgl:$it:3.3.3")
        gameWindow("org.lwjgl:$it:3.3.3:natives-linux")
    }
    listOf("lwjgl", "lwjgl-freetype", "lwjgl-jemalloc", "lwjgl-openal", "lwjgl-opengl", "lwjgl-sdl", "lwjgl-shaderc", "lwjgl-spvc", "lwjgl-stb",
        "lwjgl-vma", "lwjgl-vulkan").forEach {
        gameWindow26("org.lwjgl:$it:3.4.3")
        if (it != "lwjgl-vulkan") {
            gameWindow26("org.lwjgl:$it:3.4.3:natives-linux")
        }
    }
    gameWindow26("com.ibm.icu:icu4j:78.3")
    gameWindow26("commons-codec:commons-codec:1.19.0")
    gameWindow26("org.apache.commons:commons-compress:1.28.0")
    gameWindow26("org.jcraft:jorbis:0.0.17")
    gameWindow("com.ibm.icu:icu4j:77.1")
    gameWindow("commons-codec:commons-codec:1.19.0")
    gameWindow("org.apache.commons:commons-compress:1.28.0")
    gameWindow("org.jcraft:jorbis:0.0.17")
}

tasks.register<Test>("gameTest") {
    description = "Mojang's own game plays on Paper with Cryon and is never flagged (needs xvfb-run and Mesa)."
    group = "verification"
    testClassesDirs = client.output.classesDirs
    classpath = client.runtimeClasspath
    filter { includeTestsMatching("*LiveGameTest") }
    dependsOn(pluginJar, helperJar, recorderJar)
    systemProperty("live.plugin", pluginJar.get().archiveFile.get().asFile.absolutePath)
    systemProperty("live.helper", helperJar.get().archiveFile.get().asFile.absolutePath)
    systemProperty("live.dir", layout.buildDirectory.dir("live").get().asFile.absolutePath)
    systemProperty("oracle.jars", "$liveCache/oracle")
    val window = if (System.getProperty("live.client", "").startsWith("26.")) gameWindow26 else gameWindow
    inputs.files(window)
    doFirst { systemProperty("game.window", window.asPath) }
    listOf("oracle.java21", "oracle.java25", "live.modernJava", "live.server", "live.client", "live.cache", "game.minutes", "game.seed", "game.floor",
        "player.only", "player.only.GameNear", "player.only.GameFar", "player.slot", "player.kit",
        "player.kit.GameNear", "player.kit.GameFar")
        .forEach { k -> System.getProperty(k)?.let { systemProperty(k, it) } }
    outputs.upToDateWhen { false }
    testLogging { showStandardStreams = true }
    extensions.configure<JacocoTaskExtension> { isEnabled = false }
}
