# TimeWalk roadmap

| Area | Current implementation | Remaining work |
| --- | --- | --- |
| Foundation | CleanroomGradle, Java 25, CleanMix, Forge configuration and network messages, a craftable watch, build CI | Test additional Cleanroom releases. Evaluate Forge-only support without adding a required dependency to Cleanroom. |
| Time Stop | World and entity tick gates, activator exemption, bounded deferred neighbors and damage, projectile modes, standard particle freeze | Verify direct machine interaction, modded projectiles, redstone edge cases, player-triggered physics and shutdown recovery in large packs. |
| Time Slow | Deterministic world clock, independent immunity, local animation progression | Check client/server phase behavior with lag and additional player movement mods. Verify non-exempt mounts and remote clients. |
| Time Speed Up | World simulation from 1.1× to 2.0× with regular player and network cadence | Profile additional world steps in larger modpacks and verify world-tick listeners and client rendering mods. |
| Rewind history | Loaded-world scope, bounded history and clear topology boundaries, first-before block deltas, changed native state records | Replace broad entity and tile NBT sampling with compact state tracking where measured. Cover lives crossing mounts, chunk boundaries and dimensions as complete transactions. |
| Rewind restoration | Sequential block, vanilla entity, tile, player inventory, queue and clock application; landing preflight and rollback attempt | Verify larger native transactions. Audit statistics, crafting grids, player death, world-saved data, RNG and transient AI. |
| Rewind visuals | Entity pose packets and interpolation | Complete historical limb animations, texture animation, reverse particles and optional audio. |
| Mod compatibility | Generic world, entity and tickable hooks for Stop and Slow. Rewind records supported single-player state with other mods installed. | Document and implement an adapter API. Audit item, fluid and energy networks before adding rewind coverage for them. Test content mods and performance mods separately. |
| Multiplayer | Server-authoritative toggles, opt-in operators, state synchronization and lease recovery | Dedicated-server and multiplayer compatibility testing. Design safe multi-player rewind authorization and voting. |
| Release | Alpha JAR and unit tests | Profile frame time, tick time, history memory and GC on real installations. Verify the scenarios in the testing matrix before calling the mod stable. |
