# TimeWalk

TimeWalk is a Minecraft 1.12.2 mod for Cleanroom. It changes when the world simulates while keeping the game responsive.

## Play

Use Cleanroom 0.7.17-alpha with Java 25. Back up the world before testing. Remove any older TimeWalk JAR and put `timewalk-0.5.0-alpha.jar` in the instance's `mods` folder. The build produces an `-mcp.jar` for development. Install the JAR whose name ends at `-alpha.jar`.

Hold the Magic Pocket Watch in your main hand, or in your offhand with your main hand empty.

| Control | Behavior |
| --- | --- |
| Shift + right-click | Cycle Stop → Speed Up → Slow → Rewind. |
| Ctrl + right-click | Cycle the selected Speed Up or Slow multiplier. |
| Right-click | Activate the selected ability and multiplier. Click again with the same setting to return to normal time. |

The hotbar indicator uses yellow **ready** for the selection applied by the next right-click and green **active** for the effect currently running. A clock chime plays when the watch starts an ability or applies a new multiplier. A timed Time Stop shows its remaining seconds beside the active label.

The watch starts on Stop and remembers the last mode and both multiplier choices for each player. Open **Mods → TimeWalk → Config** to set defaults, change Slow and Rewind player immunity, or adjust Stop behavior.

| Mode | Multiplier choices |
| --- | --- |
| Time Stop | Freezes the world while the activating player stays active. |
| Time Speed Up | 1.1×, 1.2×, 1.3×, 1.4×, 1.5×, 1.6×, 1.7×, 1.8×, 1.9×, 2.0× |
| Time Slow | 0.9×, 0.8×, 0.7×, 0.6×, 0.5×, 0.4×, 0.3×, 0.2×, 0.1× |
| Time Rewind | Freezes gameplay while the hotbar shows **Preparing rewind…**. Once the history is checked, **Rewinding time (1×)** appears and playback begins. |

Rewind keeps the activating player's position and view by default. Turn off **temporalImmunity** under **Time Rewind** to rewind your movement and view. Block edits and inventories rewind with either setting.

Craft the Magic Pocket Watch with a vanilla clock, two gold ingots and two redstone dust. The model uses the 32×32 pocket-watch sprite in `src/main/resources/assets/timewalk/textures/items/temporal_watch.png`.

The host controls time in an integrated server. A dedicated server can enable level-2 operators to use Stop, Slow and Speed Up in its configuration. `/timewalk fast` toggles Speed Up. An operator or the console can type `/timewalk resume` to restore the normal simulation rate.

## Alpha coverage

Rewind can run in single-player with other mods installed. It restores recorded vanilla blocks, supported entities and tile inventories, scheduled ticks, world time, weather, dropped items and player inventory. This includes fire placement, extinguishing, the native fire spread countdowns and entity burn timers. The history covers nearby chunks that the server recently sent to the player and runs up to ten seconds or 200 frames. Distant terrain can generate during preparation and playback. TimeWalk delays unloading chunks that recent frames need. If a chunk becomes unavailable, Rewind can play the newer complete frames.

Registered modded blocks, mobs and block entities can now rewind through their normal save data. TimeWalk also records serialized player capabilities, including Simple Difficulty thirst. The [pack tests and benchmarks](docs/BENCHMARKS.md) list the combinations tested. Mods can keep other data elsewhere, so test important saves on a copy.

Close open containers and clear the cursor and crafting slots before rewinding. Shared accounts, pet records and wireless networks can change outside the recorded area. TimeWalk restarts recording at known writes to these resources. Changes to riding links, sleeping, player death, commands, missing save data and unsupported containers can also cut history short.

The default history budget is 256 MiB. A 512 MiB setting can help in dense areas when memory limits shorten the recording. Both settings keep the ten-second and 200-frame limits. Increasing the budget cannot restore a missing chunk or cross a shared transaction.

## Build

Run `./gradlew build` with JDK 25. The wrapper pins Gradle 9.8.1. The build uses CleanroomGradle and emits the installable JAR in `build/libs/`. Run `./gradlew runClient` for an isolated development instance.

[Architecture](docs/ARCHITECTURE.md) · [Testing](docs/TESTING.md) · [Benchmarks](docs/BENCHMARKS.md) · [Roadmap](ROADMAP.md) · [Changelog](CHANGELOG.md)
