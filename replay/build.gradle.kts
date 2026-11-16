// Trace recording format and offline replay into the core.
dependencies {
    "api"(project(":core"))
    "testImplementation"(testFixtures(project(":core")))
}

// Opt-in ScoreboardTest: ./gradlew :replay:test --tests '*ScoreboardTest*' -Dscoreboard=<dir> -Dscoreboard.out=<file>
tasks.named<Test>("test") {
    listOf("scoreboard", "scoreboard.out").forEach { k -> System.getProperty(k)?.let { systemProperty(k, it) } }
}
