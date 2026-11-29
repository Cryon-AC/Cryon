# Credits

Sources the plugin's checks are based on. When code is copied from another project it is listed here with its
license; the plugin is released under the GPL when it is released.

| Check / module | Source | License | What |
|---|---|---|---|
| Interact (A-D) | Minecraft 1.8.9 client behaviour (`EntityRenderer.getMouseOver`, `PlayerControllerMP`) | – | Model only, own implementation; no code copied. |
| PredictionA sine tables (`FastMath`, `ModernFastMath`) | GrimAC `utils/math/LegacyFastMath.java` and `OptifineFastMath.java` ([GrimAnticheat/Grim](https://github.com/GrimAnticheat/Grim)), reproducing OptiFine's `MathHelper` | GPL-3.0 | Tables and lookups taken as they are: the 1.8 table (half a step in, right angles exact) and the newer one (no half step, entries rounded to 8 decimals, cosine a quarter table on), which Lunar uses. The predictor's choice between them is our own. |
| BadPacketsK (post) | GrimAC `checks/impl/misc/Post.java` ([GrimAnticheat/Grim](https://github.com/GrimAnticheat/Grim)) | GPL-3.0 | Idea and packet list: an action packet between the tick's flying packet and the next transaction answer is "post". Ported to our packet model (`PlayerContext.postActionThisTick`, snapshot of acknowledged transaction and teleport answers at the action); 1.9+/ViaVersion branches dropped (1.8.9 only), attacks left to KillAuraA, teleport/respawn and camera exemptions added. |
| AutoClickerE | Vulcan, Karhu, Intave (public descriptions of their AutoClicker checks: deviation, kurtosis, skewness, outliers) | – (closed source, no code) | Idea only. Measured that at 1.8.9 tick resolution only the outlier count separates; own implementation. |
| KillAuraJ (interact AutoBlock) | GrimAC's BadPackets checks on `INTERACT_AT` (hit vector inside the hitbox) ([GrimAnticheat/Grim](https://github.com/GrimAnticheat/Grim)) | GPL-3.0 | Idea only, no code copied. Own, stricter model from the 1.8.9 client: the point must lie on the surface of the expanded box (not just inside it), INTERACT_AT and INTERACT must come as a pair, and no right click while an item is in use or in a release tick. |
| KillAuraI (triggerbot) | Common premium-anticheat idea (click only on target); GrimAC has no such check | – | Own design and implementation: exact miss from C0A without C02, crosshair exits from our own look-ray model. |
