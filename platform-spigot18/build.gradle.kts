// Bukkit plugin for PaperSpigot 1.8.8: PacketEvents -> core bridge, transaction pings, lifecycle, commands.
plugins {
    id("com.gradleup.shadow") version "8.3.9"
}

repositories {
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
    maven("https://repo.codemc.io/repository/maven-releases/")
}

dependencies {
    "implementation"(project(":core"))
    "implementation"(project(":replay"))
    // Non-transitive: its bungeecord-chat 1.8-SNAPSHOT dependency is no longer published, and nothing here uses it.
    "compileOnly"("org.spigotmc:spigot-api:1.8.8-R0.1-SNAPSHOT") { isTransitive = false }
    // Shaded and relocated into the plugin jar (like Grim), so servers need no separate PacketEvents plugin and another
    // plugin's PacketEvents never meets ours. PacketEvents 2.15.1 supports 1.8.8 and Java 8; it brings Adventure.
    "implementation"("com.github.retrooper:packetevents-spigot:2.15.1")
}

// The modern engine (docs/design/multi-server-version.md): Java 17, compiled against the oldest modern Bukkit API it
// may use (ServerApiGuardTest also holds it to the newest). Only a modern server (Java 21+) ever loads these classes;
// they reach the plugin jar next to the Java 8 ones.
val modern: SourceSet = sourceSets.create("modern")
configurations[modern.implementationConfigurationName].extendsFrom(configurations["implementation"])
dependencies {
    "modernImplementation"(sourceSets.main.get().output)
    "modernCompileOnly"("org.spigotmc:spigot-api:1.17.1-R0.1-SNAPSHOT") { isTransitive = false }
    // Tests run on Java 17+ (CI: JDK 17), so ServerEnginesTest loads the engine as a modern server does.
    "testRuntimeOnly"(modern.output)
}
tasks.named<JavaCompile>(modern.compileJavaTaskName) {
    options.release.set(17)
}

// The plugin jar is the shaded one; the plain jar would lack PacketEvents and must never be installed.
tasks.named<Jar>("jar") {
    enabled = false
}

tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar") {
    archiveBaseName.set("Cryon")
    archiveClassifier.set("")
    from(modern.output)
    val shaded = "com.rajozost.anticheat.libs"
    relocate("com.github.retrooper.packetevents", "$shaded.packetevents.api")
    relocate("io.github.retrooper.packetevents", "$shaded.packetevents.impl")
    relocate("net.kyori", "$shaded.kyori")
    // PacketEvents' own plugin.yml and entry point: the jar has exactly one plugin, ours.
    exclude("io/github/retrooper/packetevents/PacketEventsPlugin*")
    exclude("META-INF/maven/**", "META-INF/versions/**", "META-INF/*.kotlin_module")
    // Ours comes first (project output before dependencies); PacketEvents' plugin.yml is dropped as a duplicate.
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

tasks.named("assemble") {
    dependsOn("shadowJar")
}

tasks.named<ProcessResources>("processResources") {
    val props = mapOf("version" to project.version)
    inputs.properties(props)
    filesMatching("plugin.yml") { expand(props) }
}

// ModernBridgeFuzzTest plays the packet fuzzer's client (replay's tests, docs/FUZZ.md) through the modern bridges.
evaluationDependsOn(":replay")
dependencies {
    "testImplementation"(rootProject.project(":replay").the<SourceSetContainer>()["test"].output)
    "testImplementation"(testFixtures(project(":core")))
    // Tests read config.yml with the same YAML library Bukkit bundles, and load the menu's Material constants.
    "testImplementation"("org.yaml:snakeyaml:1.33")
    "testImplementation"("org.spigotmc:spigot-api:1.8.8-R0.1-SNAPSHOT") { isTransitive = false }
    "testRuntimeOnly"("com.google.guava:guava:17.0")
    // Bukkit's YamlConfiguration (CheckFileValuesTest) needs commons-lang, which the server bundles.
    "testRuntimeOnly"("commons-lang:commons-lang:2.6")
    // ViaInputTapTest runs on the Netty the 1.8.8 server bundles (the code compiles against PacketEvents' 4.1).
    "testRuntimeOnly"("io.netty:netty-all:4.0.23.Final")
}

// ServerApiGuardTest: the Bukkit API of the oldest and the newest modern server Cryon is designed for
// (docs/design/multi-server-version.md), read as class files only. Two configurations: one would resolve both to the
// newest. -Dserverapi.update=true rewrites src/test/resources/server-api/legacy-only.tsv.
val serverApiOldest by configurations.creating { isTransitive = false }
val serverApiNewest by configurations.creating { isTransitive = false }

dependencies {
    "testImplementation"("org.ow2.asm:asm:9.11.1")
    // PacketEvents' item tables need it (NumericItemIdsTest); every server brings its own.
    "testRuntimeOnly"("com.google.code.gson:gson:2.10.1")
    serverApiOldest("org.spigotmc:spigot-api:1.17.1-R0.1-SNAPSHOT")
    serverApiNewest("org.spigotmc:spigot-api:26.4.1-R0.1-SNAPSHOT")
}

// CodeRulesTest reads the sources with the compiler's own parser, which Java 8's API does not have.
tasks.compileTestJava {
    options.release.set(17)
}

tasks.named<Test>("test") {
    // The sources CodeRulesTest holds to the code rules.
    inputs.files(listOf("geometry", "core", "replay", "platform-spigot18", "recorder").map { rootProject.fileTree("$it/src") {
        include("main/java/**", "modern/java/**")
    } }).withPropertyName("ruledSources").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(serverApiOldest, serverApiNewest).withPropertyName("serverApis").withNormalizer(ClasspathNormalizer::class)
    // The modern engine's classes, which the guard reads as files with no exemption.
    inputs.files(modern.output.classesDirs).withPropertyName("modernClasses").withNormalizer(ClasspathNormalizer::class)
    val oldest = serverApiOldest
    val newest = serverApiNewest
    val modernClasses = modern.output.classesDirs
    doFirst {
        systemProperty("serverapi.oldest", oldest.singleFile.absolutePath)
        systemProperty("serverapi.newest", newest.singleFile.absolutePath)
        systemProperty("serverapi.modern", modernClasses.files.joinToString(File.pathSeparator))
    }
    System.getProperty("coderules.update")?.let { systemProperty("coderules.update", it) }
    System.getProperty("serverapi.update")?.let { systemProperty("serverapi.update", it) }
    System.getProperty("bridge.fuzz.seeds")?.let { systemProperty("bridge.fuzz.seeds", it) }
    System.getProperty("pvp.fuzz.seeds")?.let { systemProperty("pvp.fuzz.seeds", it) }
}
