# TimeWalk

TimeWalk is a Minecraft 1.12.2 mod for Cleanroom. It changes when the world simulates while keeping the game responsive. This repository contains the first alpha.

## Play

Use Cleanroom 0.7.17-alpha with Java 25. Put `timewalk-0.1.0-alpha.jar` in the instance's `mods` folder. The build produces an `-mcp.jar` for development. Install the JAR whose name ends at `-alpha.jar`.

| Control | Behavior |
| --- | --- |
| G | Toggle Time Stop. The activating player always remains active. |
| H | Toggle Time Slow. The default world speed is 25%. |
| Hold J | Play back recorded history, up to ten seconds. Release to resume. |
| Right-click Temporal Watch | Toggle Time Stop. |
| Sneak and right-click Temporal Watch | Toggle Time Slow. |

Rebind the keys in **Options → Controls → TimeWalk**. Open **Mods → TimeWalk → Config** to adjust Slow and Rewind immunity, playback speed, and Stop behavior. Craft the Temporal Watch with a vanilla clock, two gold ingots and two redstone dust. Its 32×32 pocket-watch texture is temporary and can be replaced at `src/main/resources/assets/timewalk/textures/items/temporal_watch.png`.

The host controls time in an integrated server. A dedicated server can enable level-2 operators to use Stop and Slow in its configuration. An operator or the console can type `/timewalk resume` to restore the normal simulation rate.

## Alpha coverage

Rewind is enabled in single-player with Cleanroom's audited base loader set. It restores recorded blocks, supported vanilla entities and tile inventories, scheduled ticks, world time, weather, dropped items and player inventory. Mounts, player death, commands and incomplete history can reset the usable timeline. Client particles can freeze and slow. Reverse particles, reverse audio, modded storage networks and Forge-only support are development targets.

## Build

Run `./gradlew build` with JDK 25. The wrapper pins Gradle 9.8.1. The build uses CleanroomGradle and emits the installable JAR in `build/libs/`. Run `./gradlew runClient` for an isolated development instance.

[Architecture](docs/ARCHITECTURE.md) · [Testing](docs/TESTING.md) · [Roadmap](ROADMAP.md) · [Changelog](CHANGELOG.md)
