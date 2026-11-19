// AntiCheat189-Proxy: one jar for BungeeCord/Waterfall and Velocity, so BlinkG works behind a proxy.
// main (Java 8): the shared probe and the BungeeCord plugin. velocity (Java 11): the Velocity plugin.
// The Velocity API lives on repo.papermc.io, which only CI reaches; locally the Velocity part is left out unless
// -Pvelocity is given.
val withVelocity = System.getenv("CI") == "true" || project.hasProperty("velocity")

if (withVelocity) {
    repositories {
        // Only Velocity's own artifacts; everything else from Maven Central (PaperMC's mirror of e.g. Guava's
        // parent POMs does not resolve).
        maven("https://repo.papermc.io/repository/maven-public/") {
            content {
                includeGroup("com.velocitypowered")
                includeGroup("com.mojang") // brigadier
                includeGroup("net.md-5") // BungeeCord API, as a second source next to Maven Central
            }
        }
    }
}

val velocity: SourceSet? = if (withVelocity) sourceSets.create("velocity") else null

dependencies {
    "implementation"(project(":proxy-protocol"))
    // Non-transitive: only the API types this plugin touches (its netty/protocol dependencies are not needed).
    listOf("api", "event", "chat").forEach { m ->
        "compileOnly"("net.md-5:bungeecord-$m:1.21-R0.4") { isTransitive = false }
    }
    if (velocity != null) {
        "velocityCompileOnly"("com.velocitypowered:velocity-api:3.1.1")
        "velocityImplementation"(sourceSets.main.get().output)
        "velocityImplementation"(project(":proxy-protocol"))
    }
}

if (velocity != null) {
    tasks.named<JavaCompile>(velocity.compileJavaTaskName) {
        options.release.set(11)
    }
}

tasks.named<Jar>("jar") {
    archiveBaseName.set("AntiCheat189-Proxy")
    if (velocity != null) {
        from(velocity.output)
    }
    // Bundle the wire format; the proxy provides its own API.
    val protocol = project(":proxy-protocol").tasks.named<Jar>("jar")
    dependsOn(protocol)
    from(protocol.map { zipTree(it.archiveFile) })
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

val props = mapOf("version" to project.version)
tasks.named<ProcessResources>("processResources") {
    inputs.properties(props)
    filesMatching("bungee.yml") { expand(props) }
}
if (velocity != null) {
    tasks.named<ProcessResources>(velocity.processResourcesTaskName) {
        inputs.properties(props)
        filesMatching("velocity-plugin.json") { expand(props) }
    }
}
