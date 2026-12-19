// Live test: a real PaperSpigot 1.8.8 server with PacketEvents and the plugin, and scripted 1.8.9 bots
// (docs/LIVE-TEST.md). Opt-in: LIVE_TEST=1 ./gradlew :live-test:test
repositories {
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
}

// The test server's helper plugin (LiveHelper: spawn on join, a slow join, respawn at spawn).
val helper = sourceSets.create("helper")

dependencies {
    "implementation"(project(":core"))
    "helperCompileOnly"("org.spigotmc:spigot-api:1.8.8-R0.1-SNAPSHOT") { isTransitive = false }
}

val helperJar = tasks.register<Jar>("helperJar") {
    archiveBaseName.set("LiveHelper")
    from(helper.output)
}

val pluginJar = project(":platform-spigot18").tasks.named<Jar>("jar")

tasks.named<Test>("test") {
    // The server is started from the plugin jar this build makes.
    dependsOn(pluginJar, helperJar)
    inputs.file(pluginJar.flatMap { it.archiveFile })
    systemProperty("live.plugin", pluginJar.get().archiveFile.get().asFile.absolutePath)
    systemProperty("live.helper", helperJar.get().archiveFile.get().asFile.absolutePath)
    systemProperty("live.dir", layout.buildDirectory.dir("live").get().asFile.absolutePath)
    listOf("live.java", "live.cache", "live.seconds", "live.scenario", "live.keep", "live.perf.bots", "live.perf.seconds", "live.perf.baseline", "live.only", "live.fps", "live.serverArgs")
        .forEach { k -> System.getProperty(k)?.let { systemProperty(k, it) } }
    System.getenv("LIVE_JAVA")?.let { systemProperty("live.java", it) }
    enabled = System.getenv("LIVE_TEST") == "1"
    outputs.upToDateWhen { false }
    testLogging { showStandardStreams = true }
}

// The live test drives a separate server process; JaCoCo's agent in the test JVM would only slow the bots.
tasks.withType<Test>().configureEach {
    extensions.configure<JacocoTaskExtension> { isEnabled = false }
}
