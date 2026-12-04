# TimeWalk

TimeWalk is a Minecraft 1.12.2 mod for Cleanroom. It changes when the world simulates while keeping the game responsive.

## Play

Use Cleanroom 0.7.17-alpha with Java 25. Put `timewalk-0.4.6-alpha.jar` in the instance's `mods` folder. The build produces an `-mcp.jar` for development. Install the JAR whose name ends at `-alpha.jar`.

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

Modded mobs, modded block entities and unsupported modded block changes in the recorded area can interrupt capture. Vanilla mobs can rewind together while their riding relationships stay the same. Mount changes, player riding or sleeping, death, commands and incomplete transactions can reset the timeline. Client particles can freeze and slow. Reverse particles, reverse audio, modded storage networks and Forge-only support are development targets.

## Build

Run `./gradlew build` with JDK 25. The wrapper pins Gradle 9.8.1. The build uses CleanroomGradle and emits the installable JAR in `build/libs/`. Run `./gradlew runClient` for an isolated development instance.

[Architecture](docs/ARCHITECTURE.md) · [Testing](docs/TESTING.md) · [Roadmap](ROADMAP.md) · [Changelog](CHANGELOG.md)
