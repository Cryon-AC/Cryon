# API for other plugins

Hear what Cryon does, stop it, and tell Cryon about moves it cannot know. Everything is in the package
`com.rajozost.anticheat.api`; nothing else in the jar is meant for other plugins and may change in any build.

## Setup

Compile against the Cryon jar (Gradle: `compileOnly(files("libs/Cryon-<version>.jar"))`), never put it in your own jar, and
name Cryon in your `plugin.yml`:

```yaml
softdepend: [Cryon]
```

```java
if (Bukkit.getPluginManager().isPluginEnabled("Cryon")) {
    CryonApi cryon = Bukkit.getServicesManager().load(CryonApi.class);
}
```

## Events

Ordinary Bukkit events, always on the main thread.

| Event | When | Can be cancelled |
|---|---|---|
| `CryonFlagEvent` | A rule failed a player: check, rule, evidence, ping, and whether it is confirmed. | No |
| `CryonSetbackEvent` | Before a player is teleported back: check and target. | Yes: the player stays |
| `CryonBanEvent` | Before a player is banned, at once or by a ban wave: check and reason. | Yes: no ban |

With [`watch-only`](CONFIG.md#watch-only) on, only `CryonFlagEvent` is called: Cryon sets nobody back and bans nobody.

A single flag that is not confirmed may come from a legit player; act on `isConfirmed()` only. A cheat can flag many times
a second, so limit your own messages.

```java
@EventHandler
public void onFlag(CryonFlagEvent event) {
    if (event.isConfirmed()) {
        getLogger().info(event.getPlayerName() + " failed " + event.getCheck() + ": " + event.getDetail());
    }
}
```

Dropped hits have no event: Cryon decides on them before the server has seen the packet. Use an exemption.

## Exemptions

Call `exempt` right before your plugin does something with the player that a check cannot know:

```java
cryon.exempt(player, "Movement", 40); // two seconds
```

- One check, one player, 1 to 1200 ticks. Cryon adds what the player's connection needs to deliver the moves.
- The check then judges nothing: no flag, no setback, no dropped hit. The other checks go on.
- Not needed for `setVelocity`, teleports, potion effects, walk speed or flight: Cryon follows what the server sends.
- Keep it short and name only the check that is wrong: a cheater is exempt too.

Which check to name: [CHECKS.md](CHECKS.md). `Movement` covers speed, flight, jumps and knockback, `Reach` and `Hitbox` hits from
afar, `BlockBreak` and `Scaffold` blocks broken or placed by an ability.

## Reading

| Method | Gives |
|---|---|
| `getConfirmedFlags(player, "Reach")` | Confirmed flags of the check since the player joined. |
| `getPing(player)` | Ping in milliseconds as Cryon measures it, -1 if unknown. |
| `getChecks()` | The names of all checks. |

These methods and `exempt` may be called from any thread. An unknown check name throws `IllegalArgumentException`.
