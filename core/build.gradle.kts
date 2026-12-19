// Platform-independent anti-cheat core. Must never depend on Bukkit, NMS or a packet library.
plugins {
    `java-test-fixtures`
}

dependencies {
    "api"(project(":geometry"))
}

// The core tests are independent and CPU-bound: one JVM per core (CI runners have 2).
tasks.named<Test>("test") {
    maxParallelForks = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
}
