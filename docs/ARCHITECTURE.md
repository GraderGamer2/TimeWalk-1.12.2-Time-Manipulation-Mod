# TimeWalk architecture

## Target toolchain

CleanroomGradle 0.22.0 follows the current official template. The alpha pins Cleanroom 0.7.17-alpha and Java 25. Cleanroom supplies CleanMix and MixinExtras. The build generates an SRG refmap and reobfuscates the mod for distribution.

- [CleanroomModTemplate](https://github.com/CleanroomMC/CleanroomModTemplate)
- [CleanroomGradle](https://github.com/CleanroomMC/CleanroomGradle)
- [CleanMix](https://github.com/CleanroomMC/CleanMix)
- [Forge 1.12 SimpleImpl documentation](https://docs.minecraftforge.net/en/1.12.x/networking/simpleimpl/)

## Simulation

A server-tick event advances the simulation clock. Time Stop skips world ticks and always exempts the activator. Time Slow and Time Speed Up share an integer percentage accumulator. It schedules zero, one or two world steps per game tick. A second step advances world and entity logic and dispatches the Forge world-tick events. Player and vehicle ticks, entity tracking, networking and chunk servicing stay on the regular cadence. The client advances world updates and particles on its corresponding steps.

The watch sends one control request on each use press. The server verifies the held item, stores each player's selected mode and multipliers, and checks permissions before applying a selection to the world. The HUD shows the running effect as active and the prepared selection as ready. A timed Stop sends the countdown when the displayed second changes. The server sends the chime to the watch user on a successful activation. Rewind ends when history is exhausted, the owner activates the same setting again, or the owner disconnects.

The world queues retain scheduled ticks and block events during Stop. Direct player actions still run. Deferred neighbor updates and optional attacks have a bounded queue and run in order when simulation advances. Hitting the queue limit resumes regular simulation. The launcher and other mods' independent threads use their own clocks. Server-tick listeners outside the world phase, asynchronous machines, renderer replacements and mod-specific actions need separate testing.

## Rewind

The server watches loaded chunks across active dimensions. Chunk block edits record the first old state, even when several writes touch the same block. End-of-tick checkpoints compare loaded vanilla entity and tile state, both player inventories, the player's cursor and supported stats, world clocks, pending scheduled ticks, block events and deferred neighbor updates. The ring retains frame deltas with both sides for applying history and attempting rollback. Scheduled ticks preserve identity and queue ordering. The maximum time window and maximum frame count apply independently. Capture and retained data use conservative payload weights. The alpha does not have measured whole-JVM memory bounds.

Playback consumes one stored frame per server tick at 1×. Each step verifies world and entity dependencies, checks that required chunks are loaded, and finds a landing clear of the restored blocks. Blocks restore with ordinary drop and placement callbacks suppressed. Tile and entity state follows, then queues, world clocks and player state. Input that would mutate the world or transfer items is gated during playback. The server sends restored entity poses to interpolate on the client. Applied frames are removed from the history. Forward simulation starts a new branch from the restored state.

World, chunk and player lifecycle changes invalidate an incomplete history window. Rewind is limited to a session with one local player. The recorder accepts supported world state with other mods installed and breaks the history at unsupported modded block edits or callbacks, loaded modded entities and loaded modded block entities. Open workbenches, transient crafting slots, entity mounts, weather entities, and pending deferred damage also interrupt history. Entity AI path caches, village data, world RNG, advancement state, arbitrary mod capabilities and external I/O still need dedicated treatment. Take backups before using an alpha build on an existing world.

## Artwork

The inventory and held Magic Pocket Watch models use the supplied 32×32 transparent PNG in `assets/timewalk/textures/items/temporal_watch.png`. The activation sound is an original synthesized clock strike in `assets/timewalk/sounds/watch/chime.ogg`.
