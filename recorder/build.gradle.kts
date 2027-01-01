// CryonRecorder: a plugin of its own for PaperSpigot 1.8.8 that only records fights (docs/RECORDER.md). No PacketEvents:
// it reads the server's own packets.
plugins {
    id("com.gradleup.shadow") version "8.3.9"
}

repositories {
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
}

dependencies {
    "implementation"(project(":core"))
    "implementation"(project(":replay"))
    "compileOnly"("org.spigotmc:spigot-api:1.8.8-R0.1-SNAPSHOT") { isTransitive = false }
    // The Netty of the 1.8.8 server.
    "compileOnly"("io.netty:netty-all:4.0.23.Final")
    "testImplementation"("io.netty:netty-all:4.0.23.Final")
    "testImplementation"("org.spigotmc:spigot-api:1.8.8-R0.1-SNAPSHOT") { isTransitive = false }
    "testRuntimeOnly"("org.yaml:snakeyaml:1.33")
    "testRuntimeOnly"("com.google.guava:guava:17.0")
    "testRuntimeOnly"("commons-lang:commons-lang:2.6")
}

tasks.named<Jar>("jar") {
    enabled = false
}

tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar") {
    archiveBaseName.set("CryonRecorder")
    archiveClassifier.set("")
    // Only what recording uses: none of the checks (RecorderJarTest).
    minimize()
    // Cryon on the same server has its own copy.
    relocate("com.rajozost.anticheat.core", "com.rajozost.anticheat.recorder.core")
    relocate("com.rajozost.anticheat.replay", "com.rajozost.anticheat.recorder.replay")
    relocate("com.rajozost.anticheat.geometry", "com.rajozost.anticheat.recorder.geometry")
}

tasks.named("assemble") {
    dependsOn("shadowJar")
}

tasks.named<Test>("test") {
    val jar = tasks.named<Jar>("shadowJar")
    inputs.file(jar.flatMap { it.archiveFile })
    dependsOn(jar)
    systemProperty("recorder.jar", jar.get().archiveFile.get().asFile.absolutePath)
}

tasks.named<ProcessResources>("processResources") {
    val props = mapOf("version" to project.version)
    inputs.properties(props)
    filesMatching("plugin.yml") { expand(props) }
}
