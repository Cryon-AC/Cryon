// Platform-independent anti-cheat core. Must never depend on Bukkit, NMS or a packet library.
plugins {
    `java-test-fixtures`
}

dependencies {
    "api"(project(":geometry"))
}

// The core tests are independent and CPU-bound: one JVM per core (CI runners have 4).
tasks.named<Test>("test") {
    maxParallelForks = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    // CI runs the tests as two jobs (.github/workflows/build.yml, "unit"): these packages take half the time. The second
    // half is everything else, so a new test is always in one of them.
    val firstHalf = listOf("**/check/prediction/**", "**/check/lag/**", "**/check/velocity/**")
    when (val half = System.getProperty("tests.half")) {
        null -> {}
        "first" -> include(firstHalf)
        "second" -> exclude(firstHalf)
        else -> error("tests.half is first or second, not $half")
    }
}
