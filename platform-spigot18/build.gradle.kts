// Bukkit plugin for PaperSpigot 1.8.8: PacketEvents -> core bridge, transaction pings, lifecycle, commands.
repositories {
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
    maven("https://repo.codemc.io/repository/maven-releases/")
}

dependencies {
    "implementation"(project(":core"))
    "implementation"(project(":replay"))
    "implementation"(project(":proxy-protocol"))
    // Non-transitive: its bungeecord-chat 1.8-SNAPSHOT dependency is no longer published, and nothing here uses it.
    "compileOnly"("org.spigotmc:spigot-api:1.8.8-R0.1-SNAPSHOT") { isTransitive = false }
    // Installed on the server as its own plugin (PacketEvents 2.14.0 supports 1.8.8 and Java 8).
    // Only the API classes are needed to compile; the plugin brings its own runtime dependencies.
    "compileOnly"("com.github.retrooper:packetevents-api:2.14.0") { isTransitive = false }
}

tasks.named<Jar>("jar") {
    archiveBaseName.set("AntiCheat189")
    // Bundle our own modules; Bukkit and PacketEvents are provided by the server.
    dependsOn(configurations.named("runtimeClasspath"))
    from(configurations.named("runtimeClasspath").map { cp -> cp.map { if (it.isDirectory) it else zipTree(it) } })
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

tasks.named<ProcessResources>("processResources") {
    val props = mapOf("version" to project.version)
    inputs.properties(props)
    filesMatching("plugin.yml") { expand(props) }
}

dependencies {
    // Tests read config.yml with the same YAML library Bukkit bundles, and load the menu's Material constants.
    "testImplementation"("org.yaml:snakeyaml:1.33")
    "testImplementation"("org.spigotmc:spigot-api:1.8.8-R0.1-SNAPSHOT") { isTransitive = false }
    "testRuntimeOnly"("com.google.guava:guava:17.0")
    // Bukkit's YamlConfiguration (CheckFileValuesTest) needs commons-lang, which the server bundles.
    "testRuntimeOnly"("commons-lang:commons-lang:2.6")
}
