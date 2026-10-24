// Platform-independent anti-cheat core. Must never depend on Bukkit, NMS or a packet library.
plugins {
    `java-test-fixtures`
}

dependencies {
    "api"(project(":geometry"))
}
